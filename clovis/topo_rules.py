"""1.51 : règles pures du topo audio du matin (aucune E/S, aucune horloge lue ici).

Contrat : notes internes. Décisions de l'utilisateur (28/11/2026) : l'alarme n'est pas touchée ; le topo part au premier
déverrouillage de la journée ; R2 lecture seule au premier déverrouillage ; R3 jamais le topo de la veille ; R4 une
seule lecture automatique par topo, rejouable à la demande.

Rien d'un nom de fichier du Drive ni d'un contenu ne passe par ces fonctions, hors le motif `topo-AAAA-MM-JJ`.
"""
from __future__ import annotations

import json
import re
from dataclasses import dataclass
from datetime import date as Date, datetime, time as Time, timedelta
from typing import NamedTuple

from . import policy

NAME_RE = r"^topo-(\d{4}-\d{2}-\d{2})\.(mp3|json)$"
TOPO_ID_RE = r"b7[0-9]{8}"   # `b7` + AAAAMMJJ : ne croise ni les rappels (b8…) ni le PC (b9…)

CARD_MAX_BYTES = 4096
CARD_KEYS = frozenset({"date", "fabriqué_à", "sha256", "octets", "durée_s"})   # accents tels quels, aucune clé de plus
OCTETS_MIN, OCTETS_MAX = 100_000, 41_943_040
DUREE_MIN, DUREE_MAX = 30, 1200   # secondes : un « Briefing » NotebookLM dure 1 à 3 minutes (107 s le 29/11)
SHA_RE = re.compile(r"^[0-9a-f]{64}$")
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")

WINDOW_START, WINDOW_END = Time(7, 0), Time(12, 0)   # plage de relève et de lecture automatique (heure locale)
MADE_AFTER = Time(4, 0)                              # R3 : fabriqué à 04 h 00 ou après, le jour même
FUTURE_SLACK = timedelta(minutes=10)
UNLOCK_WINDOW_S = 90.0                               # relève aboutie dans les 90 s d'un déverrouillage
CLOCK_SLACK = timedelta(minutes=5)

RINGERS = ("normal", "vibreur", "silencieux")
TRIGGERS = ("deverrouillage", "releve")


@dataclass(frozen=True)
class Card:
    """Fiche validée d'un topo : toutes ses valeurs ont été revérifiées."""

    date: str
    made_at: datetime        # fabriqué_à, avec son décalage
    sha256: str
    octets: int
    duree_s: int

    def to_dict(self) -> dict:
        return {"date": self.date, "fabriqué_à": self.made_at.isoformat(), "sha256": self.sha256,
                "octets": self.octets, "durée_s": self.duree_s}

    @staticmethod
    def from_dict(value: object) -> "Card | None":
        """Relit une fiche gardée dans l'état (jamais une valeur douteuse : None)."""
        if not isinstance(value, dict):
            return None
        try:
            made = datetime.fromisoformat(str(value["fabriqué_à"]))
            card = Card(str(value["date"]), made, str(value["sha256"]), int(value["octets"]), int(value["durée_s"]))
        except (KeyError, ValueError, TypeError):
            return None
        return card if made.tzinfo is not None and SHA_RE.fullmatch(card.sha256) and DATE_RE.fullmatch(card.date) else None


class Decision(NamedTuple):
    action: str   # play | propose | notify | none
    reason: str


def _real_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def parse_card(raw: bytes, date: str) -> "Card | str":
    """Fiche JSON -> `Card`, ou la raison du refus : champs, date, fabrication, empreinte, taille, duree."""
    if not isinstance(raw, (bytes, bytearray)) or len(raw) > CARD_MAX_BYTES:
        return "champs"
    try:
        value = json.loads(bytes(raw).decode("utf-8-sig"))   # un BOM de tête (PowerShell 5.1) est toléré, un seul
    except (ValueError, UnicodeDecodeError, RecursionError):   # fiche piégée très imbriquée = « champs »
        return "champs"
    if not isinstance(value, dict) or set(value) != CARD_KEYS:
        return "champs"
    card_date, made, sha, octets, duree = (value["date"], value["fabriqué_à"], value["sha256"], value["octets"],
                                           value["durée_s"])
    if not isinstance(card_date, str) or not DATE_RE.fullmatch(card_date) or card_date != date:
        return "date"
    try:
        Date.fromisoformat(card_date)
    except ValueError:
        return "date"
    if not isinstance(made, str):
        return "fabrication"
    try:
        made_at = datetime.fromisoformat(made)
    except ValueError:
        return "fabrication"
    if made_at.tzinfo is None or made_at.utcoffset() is None or made_at.date().isoformat() != card_date:
        return "fabrication"
    if not isinstance(sha, str) or not SHA_RE.fullmatch(sha):
        return "empreinte"
    if not _real_int(octets) or not OCTETS_MIN <= octets <= OCTETS_MAX:
        return "taille"
    if not _real_int(duree) or not DUREE_MIN <= duree <= DUREE_MAX:
        return "duree"
    return Card(card_date, made_at, sha, octets, duree)


def check_entry(card: Card, mp3_entry: object) -> str:
    """Contrôle de l'entrée Drive du MP3 AVANT tout téléchargement : "" ou `taille` / `empreinte`."""
    if not isinstance(mp3_entry, dict):
        return "taille"
    size = mp3_entry.get("size")
    if not isinstance(size, (str, int)) or isinstance(size, bool) or not str(size).isdigit() or int(size) != card.octets:
        return "taille"
    checksum = mp3_entry.get("sha256Checksum")
    if checksum is not None and (not isinstance(checksum, str) or checksum.lower() != card.sha256):
        return "empreinte"
    return ""


def bounds(card: Card) -> str:
    """"" si les octets et la durée de la fiche sont dans les bornes, sinon `taille` ou `duree` (adoption d'un topo fabriqué ici)."""
    if not _real_int(card.octets) or not OCTETS_MIN <= card.octets <= OCTETS_MAX:
        return "taille"
    if not _real_int(card.duree_s) or not DUREE_MIN <= card.duree_s <= DUREE_MAX:
        return "duree"
    return ""


def admit(card: Card, now_local: datetime, auto_played: "set[str] | frozenset[str]") -> str:
    """R3 : "" si le topo peut être joué ce matin, sinon veille, trop_tot, futur, deja_joue, apres_midi."""
    if card.date != now_local.date().isoformat():
        return "veille"
    made_local = card.made_at.astimezone(now_local.tzinfo)
    if made_local < datetime.combine(now_local.date(), MADE_AFTER, tzinfo=now_local.tzinfo):
        return "trop_tot"
    if made_local > now_local + FUTURE_SLACK:
        return "futur"
    if card.sha256 in auto_played:
        return "deja_joue"
    if now_local.time() >= WINDOW_END:
        return "apres_midi"
    return ""


def in_window(now_local: datetime) -> bool:
    """Plage de relève et de lecture automatique : 07:00 inclus, 12:00 exclu."""
    return WINDOW_START <= now_local.time() < WINDOW_END


def clock_ok(now_local: datetime, server_now: datetime) -> bool:
    """Heure donnée par l'app : avec décalage, à 5 minutes de l'horloge du serveur au plus."""
    return now_local.tzinfo is not None and abs(now_local - server_now) <= CLOCK_SLACK


def decide(trigger: str, facts: dict, day: "dict | None", settings: dict, now_local: datetime,
           unlock_at: "float | None", now_mono: float) -> Decision:
    """Décision unique `play | propose | notify | none` et sa raison, dans l'ordre fixe du contrat (§1).

    `day` : {"card": Card|None, "ready": bool (MP3 reçu), "auto_played": ensemble des empreintes déjà jouées seules,
    "proposed_sha", "notified_sha"} ou None. `settings` : topo_mode, topo_quiet_ask, topo_vibrate, copilot ("on"/"off"),
    connected, has_drive. `facts` : ringer, dnd, call, music, volume_zero, copilot_quiet (valeurs déjà validées)."""
    if settings.get("topo_mode") != "on":
        return Decision("none", "off")
    if not settings.get("connected"):
        return Decision("none", "non_relie")
    if not settings.get("has_drive"):
        return Decision("none", "drive_scope")
    card = day.get("card") if day else None
    if card is None or not day.get("ready"):
        return Decision("none", "absent")
    reason = admit(card, now_local, day.get("auto_played") or frozenset())
    if reason:
        return Decision("none", reason)
    if trigger == "releve" and (unlock_at is None or now_mono - unlock_at > UNLOCK_WINDOW_S):
        return Decision("none", "hors_delai")
    action, why = _by_facts(facts, settings)
    if action in ("propose", "notify") and card.sha256 in (day.get("proposed_sha"), day.get("notified_sha")):
        return Decision("none", "deja_propose")
    if action:
        return Decision(action, why)
    return Decision("play", "deverrouillage" if trigger == "deverrouillage" else "releve_90s")


def _by_facts(facts: dict, settings: dict) -> tuple[str, str]:
    """('notify'|'propose', raison) selon l'état du téléphone, ou ('', '') si la lecture est permise."""
    if facts.get("call"):
        return "notify", "appel"
    if facts.get("music"):
        return "notify", "musique"
    if facts.get("volume_zero"):
        return "notify", "volume0"
    ringer = facts.get("ringer")
    quiet_reason = ("sonnerie" if ringer == "silencieux" else "ne-pas-deranger" if facts.get("dnd")
                    else "vibreur" if ringer == "vibreur" and settings.get("topo_vibrate") == "demande" else "")
    if not quiet_reason:
        return "", ""
    can_ask = (settings.get("topo_quiet_ask") == "oui" and not facts.get("copilot_quiet")
               and settings.get("copilot") == "on")
    return ("propose" if can_ask else "notify"), quiet_reason


PLAY_PHRASES = frozenset({("mon", "topo"), ("lis", "mon", "topo"), ("joue", "mon", "topo"), ("mets", "mon", "topo"),
                          ("reprends", "mon", "topo"), ("le", "topo"),
                          ("my", "briefing"), ("play", "my", "briefing"), ("read", "my", "briefing"),
                          ("resume", "my", "briefing"), ("morning", "briefing"), ("my", "morning", "briefing"),
                          ("play", "the", "briefing"), ("the", "briefing")})
STOP_PHRASES = frozenset({("stop",), ("arrete",), ("arrete", "le", "topo"), ("stop", "le", "topo"), ("pause",),
                          ("stop", "the", "briefing"), ("stop", "my", "briefing"), ("pause", "the", "briefing")})
_LEAD = frozenset({"hey", "jarvis"})

# 29/11/2026 : phrases tolérantes. La dictée déforme « topo » : une phrase COURTE qui le contient, ou l'une de ses
# déformations, vaut « lire le topo ». Un mot d'arrêt l'emporte (arrêt si un topo est actif, sinon la phrase part au modèle).
SHORT_MAX_WORDS = 6
TOPO_WORDS = frozenset({"topo", "topos", "topot", "topau", "topeau", "briefing", "briefings"})
SPLIT_TOPO = ("to", "po")   # « to po » dicté en deux mots
LOOSE_TOP = frozenset({("mon", "top"), ("le", "top")})   # « top » : seulement quand c'est TOUTE la phrase
STOP_WORDS = frozenset({"stop", "stoppe", "stoppes", "stoppez", "arrete", "arretes", "arretez", "pause", "coupe", "coupes",
                        "coupez", "eteins", "eteignez", "ferme", "fermes", "fermez", "mute", "cancel"})   # 1.61 : éteins / ferme = arrêt
# 1.61 : un verbe de reprise l'emporte sur le seul mot « pause » (« reprends le topo après la pause » n'est pas un arrêt)
RESUME_WORDS = frozenset({"reprends", "reprenez", "relance", "relances", "relancez", "remets", "remettez", "enleve", "enleves",
                          "enlevez", "resume", "unpause", "continue"})
PAUSE_ONLY = frozenset({"pause"})
QUESTION = frozenset({("quoi", "un"), ("quoi", "le"), ("is", "a")})   # « c'est quoi un topo » / « what is a briefing » : une question
# 1.61 : verbes d'une AUTRE demande (message, note, recherche, question) : « envoie le topo à Paul » ne lance pas la lecture
OTHER_REQUEST = frozenset({"envoie", "envoies", "envoyer", "envoyez", "reponds", "repondre", "repondez", "ecris", "ecrire",
                           "ecrivez", "ajoute", "ajoutes", "ajouter", "ajoutez", "cherche", "cherches", "chercher", "cherchez",
                           "note", "notes", "noter", "notez", "partage", "partages", "transmets", "transfere",
                           "supprime", "supprimes", "efface", "efface", "appelle", "rappelle",
                           "send", "reply", "write", "add", "search", "share", "forward", "delete", "remove", "call", "remind"})
NOT_A_REQUEST = frozenset({"pas", "jamais", "sans", "ne", "n",                       # « je ne veux pas mon topo »
                           "demain", "hier", "semaine", "dernier", "derniere", "precedent", "precedente",
                           "not", "don", "dont", "never", "without", "tomorrow", "yesterday", "last", "previous", "week"})


def _strip_lead(words: list[str], name: object) -> list[str]:
    own = tuple(policy.normalize_words(str(name or ""))) or ("jarvis",)
    while words:
        if words[0] in _LEAD:
            words = words[1:]
        elif tuple(words[:len(own)]) == own:
            words = words[len(own):]
        else:
            break
    return words


def _mentions_topo(words: tuple[str, ...]) -> bool:
    return any(w in TOPO_WORDS for w in words) or any(words[i:i + 2] == SPLIT_TOPO for i in range(len(words) - 1))


def phrase(text: object, active: bool = False, name: object = "jarvis") -> "str | None":
    """`play`, `stop` ou None, après « hey » ou le nom en tête. Les formules exactes d'abord ; sinon une phrase de
    6 mots au plus qui contient « topo » (ou sa déformation de dictée) : `play`, ou `stop` si elle porte un mot d'arrêt.
    `stop` n'est pris que si un topo est en lecture ou en pause (`active`), sinon None : « stop » garde alors son sens
    habituel. Une négation, un autre jour (« demain », « d'hier ») ou une phrase longue vont au modèle (None)."""
    key = tuple(_strip_lead(policy.normalize_words(str(text or "")), name))
    if key in PLAY_PHRASES:
        return "play"
    if key in STOP_PHRASES:
        return "stop" if active else None
    if not key or len(key) > SHORT_MAX_WORDS:
        return None
    if key in LOOSE_TOP:
        return "play"
    if not _mentions_topo(key) or any(word in NOT_A_REQUEST or word in OTHER_REQUEST for word in key):
        return None
    if any(key[i:i + 2] in QUESTION for i in range(len(key) - 1)):
        return None
    stops = {word for word in key if word in STOP_WORDS}
    if stops and not (stops <= PAUSE_ONLY and any(word in RESUME_WORDS for word in key)):
        return "stop" if active else None
    return "play"


def left_reason(text: object, active: bool = False, name: object = "jarvis") -> "str | None":
    """1.71 (journal) : pourquoi une phrase qui parle du topo n'a PAS été prise par `phrase` : `longue`, `negation`,
    `autre_demande`, `question` ou `arret_inactif`. None si la règle l'a prise, ou si la phrase ne parle pas du topo.
    Fonction pure : jamais le texte, seulement la raison (même ordre de tests que `phrase`)."""
    key = tuple(_strip_lead(policy.normalize_words(str(text or "")), name))
    if not key or not _mentions_topo(key) or phrase(text, active, name) is not None:
        return None
    if len(key) > SHORT_MAX_WORDS:
        return "longue"
    if any(word in NOT_A_REQUEST for word in key):
        return "negation"
    if any(word in OTHER_REQUEST for word in key):
        return "autre_demande"
    if any(key[i:i + 2] in QUESTION for i in range(len(key) - 1)):
        return "question"
    return "arret_inactif" if any(word in STOP_WORDS for word in key) else None


GREETING_PHRASES = frozenset({("bonjour",), ("salut",), ("good", "morning"), ("morning",), ("hello",), ("hi",)})


def stop_phrase(text: object, name: object = "jarvis") -> bool:
    """« stop », « arrête le topo »… (sans tenir compte d'une lecture en cours)."""
    return phrase(text, True, name) == "stop"


def greeting(text: object, name: object = "jarvis") -> bool:
    """1.51 (28/11) : « bonjour », « salut » : la phrase ENTIÈRE, après « hey » / le nom de l'assistant en tête et le nom en
    fin. Une phrase plus longue (« bonjour, envoie un message à… ») n'en est pas une. `name` : le nom réglé (`assistant_name`)."""
    words = policy.normalize_words(str(text or ""))
    own = tuple(policy.normalize_words(str(name or ""))) or ("jarvis",)
    size = len(own)
    while words:
        if words[0] == "hey":
            words = words[1:]
        elif tuple(words[:size]) == own:
            words = words[size:]
        else:
            break
    while len(words) >= size and tuple(words[-size:]) == own:
        words = words[:-size]
    return tuple(words) in GREETING_PHRASES
