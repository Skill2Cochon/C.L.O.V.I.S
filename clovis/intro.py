"""Second accueil (cahier notes internes, sections 4 et 8) : règles PURES des cartes de présentation.

Aucun disque, aucun réseau, aucune horloge, aucun texte gardé. Le ledger est un dict de forme fixe (voir `empty`) ; chaque
fonction qui le « change » en rend une COPIE. Les mots d'une demande ne servent qu'à juger un déclencheur : ils ne sont
jamais écrits. Le ledger ne contient que des identifiants de fonctions, des états, des dates et des compteurs.
"""
from __future__ import annotations

import datetime
from dataclasses import dataclass, field

from . import policy

INTRO_PER_DAY = 2           # cartes de présentation par jour civil local, comptées à l'affichage
EVENING_HOUR = 18
NIGHT_HOUR = 20
PENDING_TTL_S = 900         # carte en attente jamais montrée : passe dans `held` (la page, elle, attend 10 minutes)
HELD_MAX = 8
REDUCED_LATER_MAX = 2
VOICE_TODAY_MAX = 2
PARLE_WAKE_MAX = 2

# Les 22 ids de la table 4.2, dans l'ordre de priorité d'un tour (`pc` n'a pas de carte).
IDS = ("notifications", "accessibility", "contacts", "calls_sms", "battery", "assistant_role", "voiceprint", "parle",
       "speaker_check", "voice", "appearance", "dictation", "google", "drive", "topo", "routines", "mute_listen", "style",
       "confirm", "notes", "media", "notif_levels")
# Cartes d'accès (1.24) : levées par `agent_access`, jamais par ce module (hors le repli `notifications`, 1b).
ACCESS_IDS = ("notifications", "accessibility", "contacts", "calls_sms")
# Ids d'accès d'`access.py` derrière chaque ligne d'accès (`AccessDesk.note_never`).
ACCESS_BEHIND = {"notifications": ("notifications",), "accessibility": ("accessibility", "restricted"),
                 "contacts": ("contacts",), "calls_sms": ("call", "call_log", "sms_read", "sms_send")}
# Ids qu'un utilisateur déjà installé connaît : `done` d'office à la migration (E-D10).
INSTALLED_DONE = ("confirm", "notes", "media", "style", "notif_levels", "topo", "appearance", "voice")
# Ids dont l'état dépend de l'empreinte de la voix (app remise à zéro) : repassent `todo` si la page dit « pas fait ».
VOICE_STATE_IDS = ("voiceprint", "parle", "speaker_check", "voice", "dictation")

STATES = ("todo", "later", "parked", "never", "done")
CHOICES = ("later", "never", "done", "reopen")

# Sujets dits (4.3) : fixes par id, sans aucun contenu privé.
SUBJECTS = {
    "notifications": "l'annonce de vos messages", "battery": "la batterie", "assistant_role": "l'appui long",
    "voiceprint": "apprendre votre voix", "parle": "le mot parle", "speaker_check": "reconnaître votre voix",
    "appearance": "mon apparence", "dictation": "la dictée", "google": "Google", "drive": "le Drive",
    "topo": "le topo du matin", "routines": "les routines", "mute_listen": "l'écoute muette",
    "style": "votre style d'écriture", "confirm": "les cartes d'accord", "notes": "les notes", "media": "la musique",
    "notif_levels": "les notifications des applis",
}

# Mots et phrases (normalisés par `policy.normalize_words`, cherchés dans la phrase entourée d'espaces).
GOOGLE_WORDS = ("mail", "mails", "courrier", "gmail", "agenda", "calendrier", "rendez vous", "tache", "taches")
DRIVE_WORDS = ("drive",)
ROUTINE_PHRASES = ("tous les jours", "chaque matin", "chaque soir", "chaque jour", "chaque semaine", "chaque fois que",
                   "toutes les semaines", "quand je branche")
MUTE_PHRASES = ("prends des notes", "note ce qu on dit", "transcris", "ecoute la conversation", "ecoute muette",
                "ecoute la reunion", "ecoute cette reunion", "ecoute ma reunion", "ecoute silencieuse")   # 1.71 : la réunion
NOTES_WRITES = frozenset({"write_note", "add_item", "check", "uncheck", "remove_item"})
SEND_TOOLS = frozenset({"reply_message", "send_sms"})


def padded(text: str) -> str:
    """Phrase normalisée entourée d'espaces : « bonjour à tous » -> « bonjour a tous »."""
    return " " + " ".join(policy.normalize_words(text or "")) + " "


def has_any(phrase: str, patterns: tuple[str, ...]) -> bool:
    return any(" %s " % pattern in phrase for pattern in patterns)


# 1.71 : état de l'écoute muette d'après les réglages (lu ici : le garde-fou de `test_listen` interdit la clé dans `agent*.py`).
LISTEN_ALLUMEE, LISTEN_BOUTON, LISTEN_ETEINTE = "allumee", "bouton", "eteinte"
START_BUTTON_ONLY = "bouton"   # valeur du réglage de démarrage sans départ à la voix


def listen_mode(config: object) -> str:
    """`allumee` (écoute allumée, démarrage bouton et voix), `bouton` (allumée, bouton seul) ou `eteinte` (tout le reste)."""
    if policy.setting(config, "mute_listen") != "on":
        return LISTEN_ETEINTE
    return LISTEN_BOUTON if policy.setting(config, "mute_listen_start") == START_BUTTON_ONLY else LISTEN_ALLUMEE


# ---------------------------------------------------------------- le ledger

def empty(today: str, migrated: bool) -> dict:
    """Ledger neuf. Migré (utilisateur déjà installé) : replis fixes coupés et les 8 ids d'information `done`."""
    items = {item: {"state": "done" if migrated and item in INSTALLED_DONE else "todo", "until": "", "shown": 0}
             for item in IDS}
    return {"version": 1, "first_day": today, "migrated": migrated, "items": items, "day": today, "shown_today": 0,
            "access_today": False, "voice_today": 0, "pending": None, "held": [], "parle_wake": 0, "reduced_later": 0}


def _int(value: object, low: int, high: int) -> int:
    return value if type(value) is int and low <= value <= high else low


def _date(value: object) -> str:
    try:
        datetime.date.fromisoformat(str(value))
    except ValueError:
        return ""
    return str(value)


def normalize(raw: object, today: str) -> dict | None:
    """Ledger validé depuis un JSON lu ; None si la forme est inconnue. Les ids inconnus sont retirés, les bornes
    imposées, aucune valeur libre n'est conservée."""
    if not isinstance(raw, dict) or raw.get("version") != 1 or not isinstance(raw.get("items"), dict):
        return None
    first_day = _date(raw.get("first_day"))
    if not first_day:
        return None
    base = empty(first_day, bool(raw.get("migrated") is True))
    items = {}
    for item in IDS:
        row = raw["items"].get(item)
        row = row if isinstance(row, dict) else {}
        state = row.get("state") if row.get("state") in STATES else base["items"][item]["state"]
        items[item] = {"state": state, "until": _date(row.get("until")) if row.get("until") else "",
                       "shown": _int(row.get("shown"), 0, 99)}
    pending = raw.get("pending")
    if not (isinstance(pending, dict) and pending.get("id") in IDS and isinstance(pending.get("voice"), bool)
            and type(pending.get("exchange")) is int and isinstance(pending.get("at"), (int, float))
            and not isinstance(pending.get("at"), bool)):
        pending = None
    else:
        pending = {"id": pending["id"], "voice": pending["voice"], "at": float(pending["at"]),
                   "exchange": max(0, pending["exchange"])}
    held = []
    for entry in raw.get("held") if isinstance(raw.get("held"), list) else []:
        if entry in IDS and entry not in held:
            held.append(entry)
    return {**base, "items": items, "day": _date(raw.get("day")) or today,
            "shown_today": _int(raw.get("shown_today"), 0, INTRO_PER_DAY), "access_today": raw.get("access_today") is True,
            "voice_today": _int(raw.get("voice_today"), 0, VOICE_TODAY_MAX), "pending": pending,
            "held": held[:HELD_MAX], "parle_wake": _int(raw.get("parle_wake"), 0, PARLE_WAKE_MAX),
            "reduced_later": _int(raw.get("reduced_later"), 0, REDUCED_LATER_MAX)}


def roll_day(ledger: dict, today: str) -> dict:
    """Changement de jour civil : les compteurs du jour repartent de zéro."""
    if ledger["day"] == today:
        return ledger
    return {**ledger, "day": today, "shown_today": 0, "access_today": False, "voice_today": 0}


def _with_item(ledger: dict, item: str, **changes: object) -> dict:
    return {**ledger, "items": {**ledger["items"], item: {**ledger["items"][item], **changes}}}


def item_state(ledger: dict, item: str) -> str:
    return ledger["items"][item]["state"]


def eligible(ledger: dict, item: str, today: str) -> bool:
    """Une carte peut se déclencher : `todo` jamais montrée, ou `later` revenue à son jour (une seule fois)."""
    row = ledger["items"].get(item)
    if row is None:
        return False
    if row["state"] == "todo":
        return row["shown"] == 0
    return row["state"] == "later" and bool(row["until"]) and row["until"] <= today


def room(ledger: dict) -> bool:
    """Reste-t-il une place pour une carte de présentation aujourd'hui (deux au plus, une si une carte d'accès a paru) ?"""
    limit = 1 if ledger["access_today"] else INTRO_PER_DAY
    return ledger["shown_today"] < limit


def days_since_first(ledger: dict, today: str) -> int:
    """Jour 1 = jour où l'accueil s'est terminé."""
    try:
        return (datetime.date.fromisoformat(today) - datetime.date.fromisoformat(ledger["first_day"])).days + 1
    except ValueError:
        return 0


def items_view(ledger: dict) -> list[dict]:
    return [{"id": item, "state": ledger["items"][item]["state"]} for item in IDS]


# ---------------------------------------------------------------- transitions

def propose(ledger: dict, item: str, voice: bool, exchange: int, now: float) -> dict:
    """Pose la carte en attente (une seule à la fois) ; `held` perd l'entrée si elle y était à titre de signal."""
    return {**ledger, "pending": {"id": item, "voice": bool(voice), "at": float(now), "exchange": max(0, int(exchange))}}


def hold(ledger: dict, item: str) -> dict:
    """Mise de côté pour le moment (b) : jamais deux fois, bornée."""
    if item in ledger["held"] or item not in IDS:
        return ledger
    return {**ledger, "held": [*ledger["held"], item][-HELD_MAX:]}


def _unheld(ledger: dict, item: str) -> dict:
    return {**ledger, "held": [entry for entry in ledger["held"] if entry != item]}


def settle_pending(ledger: dict, now: float) -> dict:
    """Une carte en attente depuis plus de PENDING_TTL_S passe dans `held` (présentée à la prochaine ouverture)."""
    pending = ledger["pending"]
    if pending is None or now - pending["at"] <= PENDING_TTL_S:
        return ledger
    return hold({**ledger, "pending": None}, pending["id"])


def mark_shown(ledger: dict, item: str) -> tuple[dict, str]:
    """`POST /api/intro/shown` : ("ok" | "conflit" | "plafond", ledger). 409 si ce n'est pas la carte en attente ; au
    plafond du jour la carte va dans `held`, sans être comptée."""
    pending = ledger["pending"]
    if pending is None or pending["id"] != item:
        return ledger, "conflit"
    if not room(ledger):
        return hold({**ledger, "pending": None}, item), "plafond"
    row = ledger["items"][item]
    changes = {"until": ""} if row["state"] == "later" else {}   # 1.61 : la carte revenue ne revient pas une 2e fois
    shown = _with_item({**ledger, "pending": None, "shown_today": ledger["shown_today"] + 1}, item,
                       shown=min(row["shown"] + 1, 99), **changes)
    return _unheld(shown, item), "ok"


def decide(ledger: dict, item: str, choice: str, today: str) -> dict:
    """`POST /api/intro/decide`. « Plus tard » : revient une fois, le lendemain au plus tôt ; le second la range.
    « Non merci » : éteinte. « reopen » (Rallumer) : remise en `todo`, sans carte ouverte."""
    pending = ledger["pending"]
    ledger = {**ledger, "pending": None if pending and pending["id"] == item else pending}
    ledger = _unheld(ledger, item)
    if choice == "later":
        if item_state(ledger, item) == "later":
            return _with_item(ledger, item, state="parked", until="")
        tomorrow = (datetime.date.fromisoformat(today) + datetime.timedelta(days=1)).isoformat()
        return _with_item(ledger, item, state="later", until=tomorrow)
    if choice == "never":
        return _with_item(ledger, item, state="never", until="")
    if choice == "done":
        return _with_item(ledger, item, state="done", until="")
    return _with_item(ledger, item, state="todo", until="", shown=0)


def ask_voice(ledger: dict, today: str) -> tuple[dict, bool]:
    """`POST /api/intro/ask {"id": "voice"}` : le lien « Changer ma voix » n'est permis qu'une fois ; il ne compte pas dans
    les deux cartes par jour."""
    if not eligible(ledger, "voice", today):
        return ledger, False
    return _with_item(ledger, "voice", shown=1), True


def reset_reduced(ledger: dict) -> dict:
    """« Rejouer l'accueil » remet le compteur de « Pas maintenant » à 0."""
    return {**ledger, "reduced_later": 0}


def reduced_later(ledger: dict) -> dict:
    """« Pas maintenant » de l'accueil réduit : borné à 2."""
    return {**ledger, "reduced_later": min(ledger["reduced_later"] + 1, REDUCED_LATER_MAX)}


def note_access_card(ledger: dict) -> dict:
    """Une carte d'accès vient d'être montrée : une seule présentation au plus ce jour-là (E-D11)."""
    return {**ledger, "access_today": True}


def reset_voice_state(ledger: dict, undone: tuple[str, ...]) -> dict:
    """App remise à zéro : les ids de la voix dont la page dit « pas fait » repassent `todo` (jamais `never`)."""
    for item in undone:
        if item in VOICE_STATE_IDS and item_state(ledger, item) in ("done", "later", "parked"):
            ledger = _with_item(ledger, item, state="todo", until="", shown=0)
    return ledger


# ---------------------------------------------------------------- déclencheurs

@dataclass(frozen=True)
class Facts:
    """État du serveur au moment de juger (lu dans la configuration et dans l'état de Google)."""

    listen_mode: str = "continuous"
    google_linked: bool = False
    drive_granted: bool = False
    topo_on: bool = True
    routines_on: bool = True
    mute_listen: bool = False
    mute_listen_auto: bool = False
    media_default: bool = True
    hour: int = 12


@dataclass(frozen=True)
class Turn:
    """Signaux d'un tour : outils, cartes, source, mots de la demande (mémoire vive seulement)."""

    source: str = "page"
    phrase: str = " "
    tools_called: frozenset = field(default_factory=frozenset)
    tools_ok: frozenset = field(default_factory=frozenset)
    notes_written: bool = False
    plain_card: bool = False
    style_rewrote: bool = False


def facts_from(config: dict, google_status: dict, hour: int) -> Facts:
    """`Facts` d'après la configuration validée et l'état de Google (portées accordées) ; aucun accès disque ni réseau."""
    services = google_status.get("services") if isinstance(google_status.get("services"), dict) else {}
    return Facts(
        listen_mode=policy.setting(config, "listen_mode"), google_linked=bool(google_status.get("connected")),
        drive_granted=bool(services.get("drive")), topo_on=policy.setting(config, "topo_mode") == "on",
        routines_on=policy.setting(config, "routines_mode") == "on",
        mute_listen=policy.setting(config, "mute_listen") == "on",
        mute_listen_auto=policy.setting(config, "mute_listen_auto") == "on",
        media_default=policy.setting(config, "media_app") == policy.DEFAULT_MEDIA_APP, hour=hour)


def _turn_trigger(item: str, turn: Turn, facts: Facts, ledger: dict) -> bool:
    voice = turn.source == "voix"
    if item == "voiceprint":
        return voice
    if item == "dictation":
        return voice and (ledger["voice_today"] >= 2 or bool(turn.tools_called & SEND_TOOLS))
    if item == "google":
        return has_any(turn.phrase, GOOGLE_WORDS) and not facts.google_linked
    if item == "drive":
        return has_any(turn.phrase, DRIVE_WORDS) and not facts.drive_granted
    if item == "routines":
        return (facts.routines_on and has_any(turn.phrase, ROUTINE_PHRASES) and "routine" not in turn.tools_called)
    if item == "mute_listen":
        return has_any(turn.phrase, MUTE_PHRASES) and not facts.mute_listen and not facts.mute_listen_auto
    if item == "style":
        return turn.style_rewrote
    if item == "confirm":
        return turn.plain_card
    if item == "notes":
        return turn.notes_written
    if item == "media":
        return "media" in turn.tools_ok and facts.media_default
    return False


def fixed_fallbacks(ledger: dict, facts: Facts, today: str) -> list[str]:
    """Replis fixes (pas de signal aujourd'hui), dans l'ordre : battery, voiceprint, notifications (1b), assistant_role,
    appearance. Valent À PARTIR de leur jour ; coupés pour un utilisateur déjà installé (`migrated`)."""
    if ledger["migrated"]:
        return []
    day = days_since_first(ledger, today)
    wanted = []
    if day >= 1 and facts.hour >= NIGHT_HOUR and facts.listen_mode == "continuous":
        wanted.append("battery")
    if day >= 1 and facts.hour >= EVENING_HOUR:
        wanted.extend(("voiceprint", "notifications"))
    if day >= 3:
        wanted.append("assistant_role")
    if day >= 2:
        wanted.append("appearance")
    order = ("battery", "voiceprint", "notifications", "assistant_role", "appearance")
    return [item for item in order if item in wanted]


def judge_turn(ledger: dict, turn: Turn, facts: Facts, today: str) -> str | None:
    """Moment (a), fin d'un tour : la première carte de la table 4.2 dont le déclencheur vaut, sinon (demande à la voix
    seulement) un repli fixe. Une seule par demande. Rien si le plafond du jour est atteint ou si une carte attend."""
    if ledger["pending"] is not None or not room(ledger):
        return None
    for item in IDS:
        if item in ACCESS_IDS or not eligible(ledger, item, today):
            continue
        if _turn_trigger(item, turn, facts, ledger):
            return item
    if turn.source == "voix":
        for item in fixed_fallbacks(ledger, facts, today):
            if eligible(ledger, item, today):
                return item
    return None


def judge_bonjour(ledger: dict, facts: Facts, today: str) -> str | None:
    """Moment (c), « bonjour » seul pris par le topo (F-D7) : `drive` sans Drive, sinon `topo` avant midi avec le Drive."""
    if ledger["pending"] is not None or not room(ledger):
        return None
    if not facts.drive_granted:
        return "drive" if eligible(ledger, "drive", today) else None
    if facts.topo_on and facts.hour < 12 and eligible(ledger, "topo", today):
        return "topo"
    return None


def judge_open(ledger: dict, facts: Facts, today: str) -> tuple[str | None, dict]:
    """Moment (b), ouverture de la page : la carte en attente, sinon une entrée de `held`, sinon un repli fixe ; UNE au plus.
    Rend (id, ledger) : le ledger a perdu les entrées de `held` devenues inutiles (éteintes, faites)."""
    held = [item for item in ledger["held"] if ledger["items"][item]["state"] not in ("never", "done", "parked")]
    ledger = {**ledger, "held": held}
    if ledger["pending"] is not None or not room(ledger):
        return None, ledger
    for item in held:
        if eligible(ledger, item, today):
            return item, ledger
    for item in fixed_fallbacks(ledger, facts, today):
        if eligible(ledger, item, today):
            return item, ledger
    return None, ledger


def spoken_line(item: str, address_word: str) -> str:
    """Phrase dite (4.3) : « Je vous ai mis une carte à l'écran, Monsieur : la batterie. » ; sans mot d'adresse, sans
    virgule. Aucune question, aucun contenu privé."""
    subject = SUBJECTS.get(item, "")
    if not subject:
        return ""
    head = "Je vous ai mis une carte à l'écran" + (", %s" % address_word if address_word else "")
    return "%s : %s." % (head, subject)

