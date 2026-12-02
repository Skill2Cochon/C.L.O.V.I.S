"""1.52 : musique, guidage, minuteur et alarme, volume relatif (contrat § 3 à § 8).

Outils du modèle : `media` (now, play, pause, next, previous, search) et `place` (guidage Maps), offerts SEULEMENT en
moteur app et seulement si le hello de l'app annonce `/v1/media` (media) ou `/v1/maps` (place) : une app ancienne ne les
voit pas, le prompt reste celui d'avant. `device` reste un seul outil : `device_extra` prend ses actions neuves
(volume_up, volume_down, timer, alarm) pour `agent_tools.device`.

Gardes : `policy.intent_guard` (un tour du copilote ne lance rien ; requête bornée à 200 caractères) et
`policy.volume_floor` (sonnerie et alarme jamais à zéro en silence). Aucune carte d'accord : ces gestes se défont, SAUF
(1.76) `media search` et `place` : la requête sort vers une autre appli, donc la porte de provenance (`agent._gate`) s'y
applique quand du contenu de tiers a été lu sans que la demande dicte la requête.
Journaux : jamais de titre, de lieu, de recherche ni d'étiquette (`disk_args`, `status` du journal inchangé).
"""
from __future__ import annotations

import logging
import threading
import time
from typing import TYPE_CHECKING

from . import agent_notifs, fragment_guard, media_phrases, phone, phone_bridge, policy

if TYPE_CHECKING:
    from .agent import Agent

log = logging.getLogger("jarvis.media")
STATE_TIMEOUT_S = 1.5   # délai de la lecture de la session avant une phrase prise sans modèle (contrat § 6)
MEDIA_PATH, MAPS_PATH = "/v1/media", "/v1/maps"
MEDIA_KEY_PATH = "/v1/media/key"   # 1.61 : touche Lecture, annoncée par le hello d'une app 1.61
MEDIA_ACTIONS = ("now", "play", "pause", "next", "previous", "search")
MAPS_MODES = ("d", "w", "b", "l")
TOOL_NAMES = ("media", "place")
PRIVATE_ARG_TOOLS = frozenset({"media", "place", "device"})   # arguments réduits avant tout journal
LABEL_MAX = 40
STEP_STREAMS = {"music": "média", "ring": "sonnerie", "alarm": "alarme"}
KNOWN_APPS = {   # nom dit par l'utilisateur (normalisé) -> paquet ; un nom de paquet passe tel quel
    "youtube music": policy.DEFAULT_MEDIA_APP, "yt music": policy.DEFAULT_MEDIA_APP, "ytmusic": policy.DEFAULT_MEDIA_APP,
    "spotify": "com.spotify.music", "deezer": "deezer.android.app",
}

TOOL_MEDIA = {"type": "function", "function": {
    "name": "media",
    "description": "Musique en cours ou à lancer (toute app ; search lance une recherche).",
    "parameters": {"type": "object", "properties": {
        "action": {"type": "string", "enum": list(MEDIA_ACTIONS)},
        "query": {"type": "string", "description": "Ce que l'utilisateur veut écouter"},
        "app": {"type": "string", "description": "App de musique, vide = réglage"},
    }, "required": ["action"]}}}
TOOL_PLACE = {"type": "function", "function": {
    "name": "place",
    "description": "Guidage vers un lieu dans Maps.",
    "parameters": {"type": "object", "properties": {
        "query": {"type": "string", "description": "Lieu, tel que dit"},
        "mode": {"type": "string", "enum": list(MAPS_MODES), "description": "Vide = réglage"},
    }, "required": ["query"]}}}

REFUSALS = {
    "copilote": ("Refusé : un message ou un dossier du copilote ne lance ni musique, ni minuteur, ni guidage. "
                 "Dis-le en une phrase."),
    "lu": ("Refusé : ce tour a lu un texte d'un tiers ; redemande le guidage, la musique ou l'alarme dans un nouveau "
           "tour."),
    "bad_query": "Erreur : la demande doit compter de 1 à 200 caractères, sans caractère de contrôle.",
}
CONTROL_DONE = {"play": "Lecture reprise.", "pause": "Mise en pause.", "next": "Morceau suivant.",
                "previous": "Morceau précédent."}
STATE_FR = {"playing": "En lecture", "paused": "En pause", "stopped": "À l'arrêt"}
NOTHING_PLAYS = "Rien ne joue."
SEARCH_ASKED = "J'ai demandé la lecture. Si rien ne démarre, dites-le."
SEARCH_OPENED = ("Recherche ouverte dans l'app de musique. Si rien ne démarre seul, dis : « J'ai ouvert la recherche, "
                 "appuyez sur un titre. »")
KEY_SENT = "J'ai envoyé Lecture à la dernière app de musique. Si rien ne démarre, dis-le."
SEARCH_UNSEEN = "J'ai demandé la recherche à l'app de musique ; je ne l'ai pas vue s'ouvrir."
MAPS_UNSEEN = "J'ai demandé le guidage à Maps ; je ne l'ai pas vu s'ouvrir."
MAPS_LOST_MODE = ("Maps n'est pas installé : j'ai ouvert une recherche du lieu, sans le mode de déplacement. Dis-le en "
                  "une phrase.")


# ---------------------------------------------------------------- offre

def announced() -> frozenset[str]:
    """Chemins annoncés par le dernier hello valable de l'app (cache de 10 s) ; vide si le pont ne répond pas."""
    hello = phone_bridge.hello(fresh=False)
    return hello.routes if hello is not None else frozenset()


def _offered(path: str) -> bool:
    return phone.backend() == policy.PHONE_APP and path in announced()


def offered_media(agent: "Agent") -> bool:
    return _offered(MEDIA_PATH)


def offered_place(agent: "Agent") -> bool:
    return _offered(MAPS_PATH)


def tools(agent: "Agent") -> list[dict]:
    """Les deux outils, chacun seulement si l'app le sert. Un seul appel au hello (cache) par appel au modèle."""
    if phone.backend() != policy.PHONE_APP:
        return []
    paths = announced()
    return [*([TOOL_MEDIA] if MEDIA_PATH in paths else []), *([TOOL_PLACE] if MAPS_PATH in paths else [])]


# ---------------------------------------------------------------- journaux

def disk_args(name: str, args: object) -> dict:
    """Arguments d'un geste pour tout journal : l'action (media), le mode (place), jamais une recherche, un lieu ni une
    étiquette. `device` garde ses arguments sauf `label`."""
    data = args if isinstance(args, dict) else {}
    if name == "media":
        return {"action": data.get("action") if data.get("action") in MEDIA_ACTIONS else "inconnue"}
    if name == "place":
        return {"mode": data.get("mode") if data.get("mode") in MAPS_MODES else ""}
    return {key: value for key, value in data.items() if key != "label"}


# ---------------------------------------------------------------- gardes

def _refusal(agent: "Agent", tool: str, args: dict) -> str | None:
    code = policy.intent_guard(tool, args, agent._briefing_alive(), read_turn(agent))
    return REFUSALS.get(code) if code else None


ACTS_ONLY = frozenset({"volume", "volume_up", "volume_down", "torch_on", "torch_off", "timer", "alarm"})


def reads_nothing(name: str, args: dict) -> bool:
    """Geste de la 1.52 qui ne rend aucun contenu venu d'un tiers (guidage, commande de musique, recherche, volume,
    lampe, minuteur, alarme) : il ne marque pas le tour « a lu », sinon « règle un minuteur et mets du jazz » se
    refuserait lui-même. `media now` (titre) et `device battery|copy` restent des lectures."""
    if name == "place":
        return True
    if name == "media":
        return args.get("action") in MEDIA_ACTIONS and args.get("action") != "now"
    return name == "device" and args.get("action") in ACTS_ONLY


def read_turn(agent: "Agent") -> bool:
    """Ce tour a lu un texte de tiers ou un contenu (notification, écran, titre de morceau) : il ne lance rien."""
    return bool(getattr(agent, "_third_party", False) or getattr(agent, "_read_data", False))


# ---------------------------------------------------------------- media

def media(agent: "Agent", args: dict) -> str:
    action = str(args.get("action") or "")
    if action not in MEDIA_ACTIONS:
        return "Erreur : action inconnue."
    if action == "now":
        return _now(agent)
    if action != "search":
        try:
            phone.media_control(action)
        except phone.PhoneError as error:
            # 1.61 : « reprends » sans session : la touche Lecture, seulement pour `play`, seulement après un 409
            # `no_media`, seulement si le hello l'annonce. Sinon l'erreur reste dite telle quelle (« Rien ne joue. »).
            if action == "play" and getattr(error, "code", "") == "no_media" and MEDIA_KEY_PATH in announced():
                phone.media_key()
                return KEY_SENT
            raise
        return CONTROL_DONE[action]
    refusal = _refusal(agent, "media", args)
    if refusal:
        return refusal
    package = _package_of(str(args.get("app") or ""), agent._get_config())
    if package is None:
        return "Erreur : app de musique inconnue (YouTube Music, Spotify, Deezer, ou son nom de paquet)."
    query = str(args["query"]).strip()
    # 1.76 : la requête part vers l'appli de musique : porte de provenance (carte si du contenu de tiers a été lu).
    refusal = agent._gate(None, "Chercher en musique : « %s »" % query, "media", None, None, args,
                          disk_summary="Chercher en musique : « [requête, %d car.] »" % len(query))
    if refusal:
        return refusal
    answer = phone.media_search(query, package)
    # Voie session : playFromSearch peut être ignoré par l'app (contrat § 14, point 6) : une demande, pas un fait.
    if isinstance(answer, dict) and answer.get("via") == "session":
        return SEARCH_ASKED
    # 1.61 : voies intent et default : « ouverte » seulement si l'app l'a vue s'ouvrir (champ `confirmed`).
    return SEARCH_OPENED if _confirmed(answer) else SEARCH_UNSEEN


def _now(agent: "Agent") -> str:
    state = phone.media_state()
    if not isinstance(state, dict) or not state.get("active") or state.get("state") in (None, "none"):
        return NOTHING_PLAYS
    agent._third_party = True   # un titre vient d'une app : la réponse n'est pas gardée en clair sur disque
    title, artist, app = (str(state.get(key) or "").strip() for key in ("title", "artist", "app"))
    text = "%s : %s" % (STATE_FR.get(str(state.get("state")), "En lecture"), title or "titre inconnu")
    return text + (" de %s" % artist if artist else "") + (" (%s)." % app if app else ".")


def _package_of(app: str, config: object) -> str | None:
    if not app.strip():
        return str(policy.setting(config, "media_app"))
    known = KNOWN_APPS.get(" ".join(policy.normalize_words(app)))
    if known:
        return known
    return app.strip() if policy.is_package_name(app.strip()) else None


# ---------------------------------------------------------------- place

def place(agent: "Agent", args: dict) -> str:
    refusal = _refusal(agent, "place", args)
    if refusal:
        return refusal
    wanted = args.get("mode")
    mode = wanted if wanted in MAPS_MODES else str(policy.setting(agent._get_config(), "maps_mode"))
    query = str(args["query"]).strip()
    refusal = agent._gate(None, "Guidage vers « %s »" % query, "place", None, None, args,   # 1.76 : porte de provenance
                          disk_summary="Guidage vers « [requête, %d car.] »" % len(query))
    if refusal:
        return refusal
    answer = phone.maps(query, mode)
    if not (isinstance(answer, dict) and answer.get("via") == "maps"):
        return MAPS_LOST_MODE
    return "Guidage lancé." if _confirmed(answer) else MAPS_UNSEEN   # 1.61 : jamais « lancé » sans preuve


# ---------------------------------------------------------------- device : volume relatif, minuteur, alarme

def device_extra(args: dict, config: object = None, copilot_turn: bool = False, read: bool = False) -> str | None:
    """Actions neuves de `device` : volume_up, volume_down (lecture des niveaux puis écriture absolue, bornée, garde du
    zéro), timer, alarm. None si l'action n'est pas de celles-ci (la branche d'origine continue)."""
    action = str(args.get("action") or "")
    if action in ("volume_up", "volume_down"):
        return _volume_step(action == "volume_up", str(args.get("stream") or "music"), config)
    if action in ("timer", "alarm"):
        code = policy.intent_guard("device", args, copilot_turn, read)
        if code:
            return REFUSALS[code]
        return _clock(action, args, config)
    return None


def kept_note(stream: str, target: int) -> str:
    """Après un réglage : "" si le niveau relu vaut la cible (ou ne se lit pas), sinon la phrase. Android peut ignorer un
    réglage sans erreur (Ne pas déranger) : Jarvis ne dit plus « réglé » sans avoir relu le niveau."""
    try:
        entry = phone.volume_levels().get(stream)
    except Exception:  # noqa: BLE001 (relecture impossible : la réponse d'avant reste)
        return ""
    level = entry.get("level") if isinstance(entry, dict) else None
    if type(level) is not int or level == target:
        return ""
    return "Android a gardé le volume à %d (Ne pas déranger ?)." % level


def _volume_step(up: bool, stream: str, config: object) -> str:
    name = STEP_STREAMS.get(stream)
    if name is None:
        return "Erreur : le volume relatif ne marche que pour music, ring et alarm."
    entry = phone.volume_levels().get(stream)
    level, high = (entry.get("level"), entry.get("max")) if isinstance(entry, dict) else (None, None)
    if type(level) is not int or type(high) is not int or high < 1:
        return "Erreur : niveau de volume illisible."
    step = int(policy.setting(config, "volume_step"))
    target = min(high, level + step) if up else max(0, level - step)
    if target == level:
        return "Le volume %s est déjà au %s." % (name, "maximum" if up else "minimum")
    target, phrase = policy.volume_floor(stream, target, config)
    if target != level:
        phone.set_volume(stream, target)
        kept = kept_note(stream, target)
        if kept:
            return kept + (" " + phrase if phrase else "")
    return ("Volume %s : %d sur %d." % (name, target, high)) + (" " + phrase if phrase else "")


def _confirmed(answer: object) -> bool:
    """1.61 : la réponse de l'app porte `confirmed: "oui"` (champ facultatif ; absent, « inconnu » ou autre = faux)."""
    return isinstance(answer, dict) and answer.get("confirmed") == "oui"


def _clock(kind: str, args: dict, config: object) -> str:
    """Phrase honnête (1.61) : « réglée » seulement avec la preuve de l'app ; sinon « J'ai demandé… ». Le minuteur n'est
    jamais confirmable. Sans `skip_ui`, l'Horloge s'ouvre et attend une validation."""
    skip_ui = policy.setting(config, "clock_skip_ui") == "on"
    label = str(args.get("label") or "")[:LABEL_MAX]
    if kind == "timer":
        seconds = int(args["seconds"])
        phone.clock("timer", seconds=seconds, label=label, skip_ui=skip_ui)
        what = "un minuteur de %s" % _duration(seconds)
        return ("J'ai demandé à l'Horloge %s." % what) if skip_ui else (
            "L'Horloge s'ouvre avec %s : il reste à valider." % what)
    hour, minute = int(args["hour"]), int(args.get("minute") or 0)
    answer = phone.clock("alarm", hour=hour, minute=minute, label=label, skip_ui=skip_ui)
    at = "%02d h %02d" % (hour, minute)
    if not skip_ui:
        return "L'Horloge s'ouvre avec une alarme à %s : il reste à valider." % at
    if _confirmed(answer):
        return "Alarme réglée à %s." % at
    return "J'ai demandé à l'Horloge une alarme à %s ; je n'ai pas pu vérifier qu'elle est posée." % at


def _duration(seconds: int) -> str:
    hours, rest = divmod(max(0, seconds), 3600)
    minutes, secs = divmod(rest, 60)
    return " ".join(part for part in ("%d h" % hours if hours else "", "%d min" % minutes if minutes else "",
                                      "%d s" % secs if secs else "") if part) or "0 s"


# ---------------------------------------------------------------- phrases courtes prises sans modèle (contrat § 6)

VOICE_REPLIES = {"pause": "Pause.", "play": "Lecture.", "next": "Suivant.", "previous": "Précédent.",
                 "torch_on": "Lampe allumée.", "torch_off": "Lampe éteinte."}
VOICE_FAILED = "Je n'ai pas pu."


def _left(reason: str) -> bool:
    log.info("média : phrase laissée au modèle (%s)", reason)
    return False


def _read_session() -> tuple[dict | None, str]:
    """(état, raison) : `GET /v1/media` avec un délai ; lecture seule, donc sans risque si le modèle reprend la main."""
    box: dict = {}

    def work() -> None:
        try:
            box["state"] = phone.media_state()
        except Exception as error:   # le pont en échec ne casse pas la voix : le modèle décide
            box["error"] = type(error).__name__

    thread = threading.Thread(target=work, name="jarvis-media-state", daemon=True)
    thread.start()
    thread.join(STATE_TIMEOUT_S)
    if thread.is_alive():
        return None, "delai"
    state = box.get("state")
    return (state, "") if isinstance(state, dict) and "error" not in box else (None, "pont")


def _say(agent: "Agent", text: str, spoken: str) -> None:
    if not agent_notifs.say_fixed(agent, text, spoken):   # l'agent s'est occupé entre-temps : le geste est fait, on le dit
        agent._emit("user", {"text": text, "attachments": []})
        agent._emit("reply", {"text": spoken, "expects_answer": False})
        agent._emit("idle", {})


def by_voice(agent: "Agent", text: str, config: object, topo_playing: bool) -> bool:
    """Prend « suivant », « pause », « monte le son », « allume la lampe »… sans modèle. Vrai si la phrase est prise
    (geste fait, réponse dite) ; faux : elle suit son chemin vers le modèle, et rien n'a été fait.

    Conditions : réglage `media_phrases`, ni tour en cours ni carte d'accord. Musique et volume : seulement si une session
    joue (`paused` permis pour play et previous), jamais pendant un topo ; lampe : toujours. Journal : l'action, oui ou non,
    des millisecondes, une raison ; jamais un titre."""
    if policy.setting(config, "media_phrases") != "on":
        return False
    action = media_phrases.phrase(text, policy.assistant_name(config))
    if action is None:
        return False
    started = time.perf_counter()
    if agent.busy:
        return _left("occupe")
    if agent.awaiting_confirmation:
        return _left("carte")
    session = False
    if action in media_phrases.MUSIC_ACTIONS:
        if topo_playing:
            return _left("topo")
        if _is_an_answer(agent):
            return _left("question")   # « passe » peut répondre à une question ou à un dossier du copilote
        state, reason = _read_session()
        if state is None:
            return _left(reason)
        allowed = ("playing", "paused") if action in media_phrases.PAUSED_OK else ("playing",)
        if state.get("active") is not True or state.get("state") not in allowed:
            return _left("aucune_session")
        session = True
    spoken = _do_voice(action, config)
    log.info("média : phrase %s sans modèle (session %s, %d ms)", action, "oui" if session else "non",
             round((time.perf_counter() - started) * 1000))
    _say(agent, text, spoken)
    return True


def _is_an_answer(agent: "Agent") -> bool:
    """Un dossier du copilote est vivant, ou Jarvis a posé une question il y a moins de FOLLOW_WINDOW_S (même calcul que
    `server._greeting_is_an_answer`) : une phrase courte est alors peut-être une réponse, le modèle décide."""
    if agent._briefing_alive():
        return True
    asked = float(getattr(agent, "_question_at", 0.0) or 0.0)
    return asked > 0 and 0 <= agent._clock() - asked <= fragment_guard.FOLLOW_WINDOW_S


def _do_voice(action: str, config: object) -> str:
    """Le geste, puis la phrase très courte. Un échec du geste est dit tel quel : le modèle ne le rejoue pas."""
    try:
        if action in media_phrases.LAMP_ACTIONS:
            phone.torch(action == "torch_on")
        elif action in ("volume_up", "volume_down"):
            answer = _volume_step(action == "volume_up", "music", config)
            return VOICE_FAILED if answer.startswith("Erreur") else answer
        else:
            phone.media_control(action)
    except phone.PhoneError:
        return VOICE_FAILED
    return VOICE_REPLIES[action]
