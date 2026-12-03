"""1.53 : règles PURES des routines (validation, phrases, conditions, choix « contenu ou nombres »). Aucune lecture de
fichier, aucun réseau. Contrat : notes internes § A.

Une routine : {"id","nom","livree","actif","declencheur":{"type":"phrase","phrases":[…]},
"conditions":{"heures":["HH:MM","HH:MM"],"jours":[1..7],"une_fois_par_jour":bool},"actions":[{"type":…}]}.
"""
from __future__ import annotations

import re
from datetime import datetime

from . import agent_pending, media_phrases, policy, topo_rules

VERSION = 1
MAX_ROUTINES, MAX_ACTIONS, MAX_PHRASES = 20, 8, 6
PHRASE_MIN, PHRASE_MAX, NAME_MAX, SAY_MAX = 2, 40, 30, 200
FILE_MAX_BYTES = 64 * 1024
EVENT_TRIGGERS = ("deverrouillage_jour", "chargeur", "audio")   # 1.57 : signaux de l'app
TRIGGERS = ("phrase",) + EVENT_TRIGGERS
LATER_TRIGGERS = ("heure",)       # toujours refusé à la validation
CHARGER_STATES = ("branche", "debranche")
AUDIO_KINDS = ("casque", "bluetooth", "tous")
AUDIO_STATES = ("connecte", "deconnecte")
PRIVATE_ACTIONS = ("topo", "agenda_jour")
SPOKEN_ACTIONS = ("saluer", "dire", "topo", "agenda_jour")
CALM_REASONS = ("appel", "sonnerie", "ne-pas-deranger")
HHMM = re.compile(r"^([01]\d|2[0-3]):[0-5]\d$")
ID_RE = re.compile(r"^r[1-9]\d{0,3}$")

STREAMS = ("music", "ring", "alarm")
LEVEL_MAX = 100
TIMER_MIN, TIMER_MAX, LABEL_MAX = 10, 86400, 30
MUSIC_GESTURES = ("lecture", "pause")

# Liste fermée : type -> paramètres permis (nom -> vérificateur). Tout le reste est refusé.
ALLOWED_ACTIONS = ("saluer", "dire", "topo", "agenda_jour", "musique", "volume", "lampe", "minuteur")
FORBIDDEN_ACTIONS = ("sms", "send_sms", "appel", "call", "reponse", "reply_message", "capture", "screenshot", "tap",
                     "geste", "saisie", "type_text", "lien", "link", "ouvrir_app", "open_app", "paiement", "pay",
                     "routine", "outil", "tool", "messages_attente", "ne_pas_deranger", "recherche")
RESERVED_WORDS = frozenset({"oui", "non", "stop", "arrete", "annule", "parle", "ok", "d accord",
                            "yes", "no", "cancel", "speak"})
_LEAD = ("hey",)


# ---------------------------------------------------------------- phrases
def phrase_key(text: object, name: object = "jarvis") -> tuple[str, ...]:
    """Mots normalisés d'une phrase entière, sans « hey » ni nom de l'assistant en tête, sans nom en fin."""
    words = policy.normalize_words(str(text or ""))
    own = tuple(policy.normalize_words(str(name or ""))) or ("jarvis",)
    size = len(own)
    while words:
        if words[0] in _LEAD:
            words = words[1:]
        elif tuple(words[:size]) == own:
            words = words[size:]
        else:
            break
    while len(words) >= size and tuple(words[-size:]) == own:
        words = words[:-size]
    return tuple(words)


_LAUNCH_HEADS = (("lance", "la", "routine"), ("run", "the", "routine"), ("start", "the", "routine"),
                 ("launch", "the", "routine"), ("run", "routine"), ("start", "routine"), ("launch", "routine"))
_LAUNCH_VERBS = frozenset({"run", "start", "launch"})
_LAUNCH_ARTICLES = frozenset({"the", "my"})


def launch_key(text: object, name: object = "jarvis") -> tuple[str, ...] | None:
    """« lance la routine <nom> » ou « run the <nom> routine » / « run routine <nom> » -> mots du nom ; None sinon."""
    key = phrase_key(text, name)
    for head in _LAUNCH_HEADS:
        if len(key) > len(head) and key[:len(head)] == head:
            return key[len(head):]
    if len(key) >= 3 and key[0] in _LAUNCH_VERBS and key[-1] == "routine":
        inner = key[2:-1] if key[1] in _LAUNCH_ARTICLES else key[1:-1]
        if inner:
            return inner
    return None


def is_reserved(text: str) -> bool:
    """Phrases qui gardent leur sens ailleurs : oui, non, stop…, celles du topo et des verdicts d'accord."""
    key = phrase_key(text)
    if not key:
        return True
    if " ".join(key) in RESERVED_WORDS or (len(key) == 1 and key[0] in RESERVED_WORDS):
        return True
    if topo_rules.phrase(text, True) is not None or topo_rules.phrase(text, False) is not None:
        return True
    if topo_rules.greeting(text) and key != ("bonjour",):
        return True   # « salut » : servi par le topo (« bonjour » est r1, voir `routines._match`)
    if agent_pending.is_parle_like(text) or media_phrases.phrase(text) is not None:
        return True   # « parle-moi », « suivant », « allume la lampe » : phrases sans modèle de la 1.52
    return policy.spoken_verdict(text) is not None


def mentions_wake_name(text: str, name: object) -> bool:
    words = policy.normalize_words(str(text or ""))
    own = tuple(policy.normalize_words(str(name or ""))) or ("jarvis",)
    size = len(own)
    return any(tuple(words[i:i + size]) == own for i in range(len(words) - size + 1))


# ---------------------------------------------------------------- conditions
def _minutes(value: str) -> int:
    return int(value[:2]) * 60 + int(value[3:])


def conditions_ok(conditions: dict, now: datetime, done_today: bool) -> str:
    """"" si la routine peut tourner, sinon la raison : `jour`, `heure`, `deja_fait`."""
    days = conditions.get("jours") or []
    if days and now.isoweekday() not in days:
        return "jour"
    hours = conditions.get("heures")
    if hours:
        start, end, current = _minutes(hours[0]), _minutes(hours[1]), now.hour * 60 + now.minute
        inside = start <= current <= end if start <= end else (current >= start or current <= end)
        if not inside:
            return "heure"
    if conditions.get("une_fois_par_jour") and done_today:
        return "deja_fait"
    return ""


def hello(now: datetime, form: object) -> str:
    word = "Bonsoir" if now.hour >= 18 else "Bonjour"
    return word + ("" if form == policy.ADDRESS_NONE else " " + str(form).capitalize()) + "."


# ---------------------------------------------------------------- contenu privé
def content_allowed(trigger: str, private_setting: object, phone_locked: bool, gate_blocked: bool) -> bool:
    """Contenu (titres) lu à voix haute ? Seulement pour un déclencheur `phrase`, si `routines_private` = contenu, et si le
    téléphone est déverrouillé. Verrouillé : des nombres seulement, sans exception (contrat A5), quelle que soit la garde
    du topo ou la voix reconnue. `gate_blocked` reste en paramètre pour l'appelant."""
    return trigger == "phrase" and private_setting == "contenu" and not phone_locked


def agenda_phrase(titles: list[tuple[str, str]], count: int, with_content: bool) -> str:
    """Phrase fixe de l'agenda du jour. `titles` : (heure « HH:MM » ou "", titre) ; utilisé seulement avec le contenu."""
    if count <= 0:
        return "Aucun rendez-vous aujourd'hui."
    plural = "rendez-vous"   # invariable
    if not with_content:
        return "%d %s aujourd'hui." % (count, plural)
    parts = []
    for hour, title in titles[:5]:
        parts.append("%s à %s" % (title, hour.replace(":", " h ")) if hour else title)
    return "Aujourd'hui, %d %s : %s." % (count, plural, ", ".join(parts))


# ---------------------------------------------------------------- validation
def _err(message: str, field: str) -> tuple[None, dict]:
    return None, {"error": message, "champ": field}


def _action(raw: object, index: int, name: object) -> tuple["dict | None", "dict | None"]:
    field = "actions[%d]" % index
    if not isinstance(raw, dict) or not isinstance(raw.get("type"), str):
        return _err("action invalide", field)
    kind = raw["type"]
    if kind in FORBIDDEN_ACTIONS:
        return _err("action interdite", field)
    if kind not in ALLOWED_ACTIONS:
        return _err("action inconnue", field)
    extra = {key for key in raw if key != "type"}
    if kind in ("saluer", "topo", "agenda_jour"):
        return ({"type": kind}, None) if not extra else _err("paramètre inconnu", field)
    if kind == "dire":
        text = raw.get("texte")
        if extra - {"texte"} or not isinstance(text, str):
            return _err("texte requis", field)
        text = " ".join(text.split())
        if not text or len(text) > SAY_MAX:
            return _err("texte de 1 à %d caractères" % SAY_MAX, field)
        if mentions_wake_name(text, name):
            return _err("le texte ne doit pas contenir le nom d'éveil", field)
        return {"type": kind, "texte": text}, None
    if kind == "musique":
        gesture = raw.get("geste")
        if extra - {"geste"} or gesture not in MUSIC_GESTURES:
            return _err("geste permis : lecture ou pause", field)
        return {"type": kind, "geste": gesture}, None
    if kind == "volume":
        stream, level = raw.get("flux"), raw.get("niveau")
        if extra - {"flux", "niveau"} or stream not in STREAMS or type(level) is not int or not 0 <= level <= LEVEL_MAX:
            return _err("flux (music, ring, alarm) et niveau de 0 à %d" % LEVEL_MAX, field)
        return {"type": kind, "flux": stream, "niveau": level}, None
    if kind == "lampe":
        if extra - {"etat"} or raw.get("etat") not in ("on", "off"):
            return _err("état on ou off", field)
        return {"type": kind, "etat": raw["etat"]}, None
    seconds, label = raw.get("secondes"), raw.get("libelle", "")
    if (extra - {"secondes", "libelle"} or type(seconds) is not int or not TIMER_MIN <= seconds <= TIMER_MAX
            or not isinstance(label, str) or len(label) > LABEL_MAX):
        return _err("secondes de %d à %d, libellé de %d caractères au plus" % (TIMER_MIN, TIMER_MAX, LABEL_MAX), field)
    return {"type": "minuteur", "secondes": seconds, "libelle": " ".join(label.split())}, None


def _event_trigger(raw: dict, kind: str) -> tuple["dict | None", "dict | None"]:
    """1.57 : déclencheur d'événement. `phrases` reste toujours présent et vide (tout le code existant le lit)."""
    allowed = {"type", "phrases"} | ({"etat"} if kind == "chargeur" else {"etat", "genre"} if kind == "audio" else set())
    if set(raw) - allowed or raw.get("phrases", []) != []:
        return _err("déclencheur invalide", "declencheur")
    if kind == "deverrouillage_jour":
        return {"type": kind, "phrases": []}, None
    if kind == "chargeur":
        state = raw.get("etat", "branche")
        if state not in CHARGER_STATES:
            return _err("état : branche ou debranche", "declencheur")
        return {"type": kind, "etat": state, "phrases": []}, None
    state, genre = raw.get("etat", "connecte"), raw.get("genre", "tous")
    if state not in AUDIO_STATES or genre not in AUDIO_KINDS:
        return _err("audio : genre casque, bluetooth ou tous ; état connecte ou deconnecte", "declencheur")
    return {"type": kind, "genre": genre, "etat": state, "phrases": []}, None


def _trigger(raw: object) -> tuple["dict | None", "dict | None"]:
    if not isinstance(raw, dict) or not isinstance(raw.get("type"), str):
        return _err("déclencheur invalide", "declencheur")
    kind = raw.get("type")
    if kind in LATER_TRIGGERS:
        return _err("déclencheur pas encore disponible", "declencheur.type")
    if kind not in TRIGGERS:
        return _err("type de déclencheur inconnu", "declencheur.type")
    if kind != "phrase":
        return _event_trigger(raw, kind)
    if set(raw) - {"type", "phrases"}:
        return _err("déclencheur invalide", "declencheur")
    phrases = raw.get("phrases")
    if not isinstance(phrases, list) or not 1 <= len(phrases) <= MAX_PHRASES:
        return _err("1 à %d phrases" % MAX_PHRASES, "declencheur.phrases")
    clean: list[str] = []
    for item in phrases:
        text = " ".join(item.split()) if isinstance(item, str) else ""
        if not PHRASE_MIN <= len(text) <= PHRASE_MAX:
            return _err("phrase de %d à %d caractères" % (PHRASE_MIN, PHRASE_MAX), "declencheur.phrases")
        if is_reserved(text):
            return _err("phrase réservée", "declencheur.phrases")
        if phrase_key(text) in [phrase_key(other) for other in clean]:
            return _err("phrase en double", "declencheur.phrases")
        clean.append(text)
    return {"type": "phrase", "phrases": clean}, None


# ---------------------------------------------------------------- événements (1.57)
def event_key(trigger: dict) -> "tuple[str, str, str] | None":
    """(type, état, genre) d'un déclencheur d'événement ; None pour une phrase."""
    kind = trigger.get("type")
    if kind not in EVENT_TRIGGERS:
        return None
    return kind, str(trigger.get("etat", "")), str(trigger.get("genre", ""))


def event_matches(trigger: dict, signal: dict) -> bool:
    """Le signal de l'app déclenche-t-il cette routine ? `genre = tous` couvre casque et bluetooth."""
    kind = trigger.get("type")
    if kind not in EVENT_TRIGGERS or kind != signal.get("type"):
        return False
    if kind == "deverrouillage_jour":
        return True
    if trigger.get("etat") != signal.get("etat"):
        return False
    return kind == "chargeur" or trigger.get("genre") in ("tous", signal.get("genre"))


_LABELS = {("chargeur", "branche"): "chargeur branché", ("chargeur", "debranche"): "chargeur débranché"}
_AUDIO_NAMES = {"casque": "casque", "bluetooth": "écouteurs Bluetooth", "tous": "appareil audio"}


def trigger_label(trigger: dict) -> str:
    """Libellé en clair d'un déclencheur (« chargeur branché », « casque connecté »)."""
    kind = trigger.get("type")
    if kind == "chargeur":
        return _LABELS.get((kind, trigger.get("etat")), "chargeur")
    if kind == "audio":
        word = "connecté" if trigger.get("etat") == "connecte" else "déconnecté"
        plural = "s" if trigger.get("genre") == "bluetooth" else ""
        return "%s %s%s" % (_AUDIO_NAMES.get(trigger.get("genre"), "appareil audio"), word, plural)
    if kind == "deverrouillage_jour":
        return "premier déverrouillage du jour"
    return "phrase"


def signal_body(raw: object) -> tuple["dict | None", "dict | None"]:
    """Corps de `POST /api/routines/signal` : types, états et raisons de listes fermées, aucune chaîne libre."""
    if not isinstance(raw, dict) or set(raw) - {"type", "etat", "genre", "sortie_privee", "calme", "decalage_min"}:
        return _err("signal invalide", "signal")
    kind = raw.get("type")
    if kind not in EVENT_TRIGGERS:
        return _err("type de signal inconnu", "type")
    state, genre = raw.get("etat", ""), raw.get("genre", "")
    if kind == "chargeur" and state not in CHARGER_STATES:
        return _err("état : branche ou debranche", "etat")
    if kind == "audio" and (state not in AUDIO_STATES or genre not in ("casque", "bluetooth")):
        return _err("audio : état connecte ou deconnecte, genre casque ou bluetooth", "etat")
    if kind == "deverrouillage_jour" and state != "":
        return _err("pas d'état pour le déverrouillage", "etat")
    if kind != "audio" and genre != "":
        return _err("genre : audio seulement", "genre")
    private, calm = raw.get("sortie_privee", False), raw.get("calme", "")
    if type(private) is not bool:
        return _err("sortie_privee : booléen", "sortie_privee")
    if calm != "" and calm not in CALM_REASONS:
        return _err("calme : raison connue ou vide", "calme")
    offset = raw.get("decalage_min")
    if "decalage_min" in raw and (type(offset) is not int or not -840 <= offset <= 840):
        return _err("decalage_min : minutes entières de -840 à 840", "decalage_min")
    clean = {"type": kind, "etat": state, "genre": genre, "sortie_privee": private, "calme": calm}
    return (clean | {"decalage_min": offset} if "decalage_min" in raw else clean), None


def _conditions(raw: object) -> tuple["dict | None", "dict | None"]:
    if raw is None:
        raw = {}
    if not isinstance(raw, dict) or set(raw) - {"heures", "jours", "une_fois_par_jour"}:
        return _err("conditions invalides", "conditions")
    hours = raw.get("heures")
    if hours is not None and not (isinstance(hours, list) and len(hours) == 2
                                  and all(isinstance(h, str) and HHMM.match(h) for h in hours)):
        return _err("heures : [HH:MM, HH:MM]", "conditions.heures")
    days = raw.get("jours", [1, 2, 3, 4, 5, 6, 7])
    if (not isinstance(days, list) or not days or any(type(d) is not int or not 1 <= d <= 7 for d in days)
            or len(set(days)) != len(days)):
        return _err("jours : entiers de 1 à 7", "conditions.jours")
    once = raw.get("une_fois_par_jour", False)
    if type(once) is not bool:
        return _err("une_fois_par_jour : booléen", "conditions.une_fois_par_jour")
    return {"heures": list(hours) if hours else None, "jours": sorted(days), "une_fois_par_jour": once}, None


def validate(raw: object, name: object = "jarvis") -> tuple["dict | None", "dict | None"]:
    """(routine propre, None) ou (None, {"error", "champ"}). `id` et `livree` sont gardés tels quels si valides ; le
    serveur décide ensuite (il n'accorde jamais `livree` à une routine neuve)."""
    if not isinstance(raw, dict) or set(raw) - {"id", "nom", "livree", "actif", "declencheur", "conditions", "actions"}:
        return _err("routine invalide", "routine")
    ident = raw.get("id", "")
    if ident != "" and (not isinstance(ident, str) or not ID_RE.match(ident)):
        return _err("identifiant invalide", "id")
    nom = raw.get("nom")
    nom = " ".join(nom.split()) if isinstance(nom, str) else ""
    if not nom or len(nom) > NAME_MAX:
        return _err("nom de 1 à %d caractères" % NAME_MAX, "nom")
    if type(raw.get("actif", False)) is not bool:
        return _err("actif : booléen", "actif")
    trigger, error = _trigger(raw.get("declencheur"))
    if error:
        return None, error
    conditions, error = _conditions(raw.get("conditions"))
    if error:
        return None, error
    actions = raw.get("actions")
    if not isinstance(actions, list) or not 1 <= len(actions) <= MAX_ACTIONS:
        return _err("1 à %d actions" % MAX_ACTIONS, "actions")
    clean = []
    for index, item in enumerate(actions):
        value, error = _action(item, index, name)
        if error:
            return None, error
        clean.append(value)
    if trigger["type"] == "deverrouillage_jour" and any(item.get("type") == "topo" for item in clean):
        return _err("le topo est déjà lu au premier déverrouillage", "actions")
    return {"id": ident, "nom": nom, "livree": raw.get("livree") is True, "actif": raw.get("actif", False),
            "declencheur": trigger, "conditions": conditions, "actions": clean}, None


def defaults() -> list[dict]:
    """Routines livrées. r1 reprend le « bonjour » de la 1.51 (salut puis topo, à toute heure : « Bonsoir » le soir)."""
    full_week = [1, 2, 3, 4, 5, 6, 7]
    return [
        {"id": "r1", "nom": "bonjour", "livree": True, "actif": True,
         "declencheur": {"type": "phrase", "phrases": ["bonjour"]},
         "conditions": {"heures": None, "jours": list(full_week), "une_fois_par_jour": False},
         "actions": [{"type": "saluer"}, {"type": "topo"}]},
        {"id": "r2", "nom": "bonne nuit", "livree": True, "actif": False,
         "declencheur": {"type": "phrase", "phrases": ["bonne nuit"]},
         "conditions": {"heures": None, "jours": list(full_week), "une_fois_par_jour": False},
         "actions": [{"type": "dire", "texte": "Bonne nuit."}, {"type": "volume", "flux": "music", "niveau": 0},
                     {"type": "lampe", "etat": "off"}]},
        {"id": "r3", "nom": "je pars", "livree": True, "actif": False,
         "declencheur": {"type": "phrase", "phrases": ["je pars"]},
         "conditions": {"heures": None, "jours": list(full_week), "une_fois_par_jour": False},
         "actions": [{"type": "agenda_jour"}]},
    ]


def is_pristine_r1(routine: object) -> bool:
    """Vrai si r1 est exactement la routine livrée (hors `actif`) : le « bonjour » de la 1.51 la sert alors tel quel."""
    base = defaults()[0]
    return (isinstance(routine, dict) and routine.get("id") == "r1" and routine.get("livree") is True
            and all(routine.get(key) == base[key] for key in ("nom", "declencheur", "conditions", "actions")))
