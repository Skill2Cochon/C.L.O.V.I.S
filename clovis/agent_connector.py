"""1.62 partie C : connecteur Google par défaut, écran seulement quand l'utilisateur le demande à la voix.

`screen_allowed(agent)` est pur sur l'état de l'agent. Le connecteur (outils `calendar` et `tasks`) reste le chemin par
défaut ; l'écran (Agenda, Tasks) n'est permis que si TOUTES ces conditions sont vraies : demande de l'utilisateur par la
voix ou la page, téléphone déverrouillé (inconnu = verrouillé), moteur app, ni dossier copilote ni écoute muette, et un
verbe de création ou de modification dans la demande du tour, sans négation. Tout ce qui naît en arrière-plan reste au
connecteur. Les gardes (`open_app_guard`, `calendar_create_guard`, `tasks_add_guard`) vivent ici ; `agent_tools` les
appelle avant le pont.

État du tour (`_conn_state`, lié à `agent._exchange`) : écran tenté, première création refusée, lecture déjà faite au
début du tour, identifiants de tâches lus. Aucun texte de l'utilisateur ou d'un tiers n'y est gardé ; aucun journal.
"""
from __future__ import annotations

import difflib
from datetime import datetime, timedelta
from typing import TYPE_CHECKING, Callable

from . import agent_calendar, agent_tasks, phone, policy

if TYPE_CHECKING:  # pragma: no cover
    from .agent import Agent

CALENDAR_PACKAGE = "com.google.android.calendar"
TASKS_PACKAGE = "com.google.android.apps.tasks"   # nom du paquet : non vérifié sur le téléphone d'essai
SCREEN_SOURCES = frozenset({"voix", "page"})
# L'écran d'Agenda / Tasks n'est préféré au connecteur que si l'utilisateur demande explicitement de voir/ouvrir l'appli.
EXPLICIT_SCREEN_WORDS = frozenset({
    "ecran", "affiche", "afficher", "montre", "montrer", "ouvre", "ouvrir",
    "screen", "show", "open", "display",
})
# « rendez-vous » seul n'est PAS un verbe : « qu'ai-je comme rendez-vous ? » est une lecture (C3).
SCREEN_VERBS = frozenset({
    "ajoute", "ajouter", "cree", "creer", "mets", "mettre", "programme", "programmer", "deplace", "deplacer",
    "change", "changer", "decale", "decaler", "planifie", "planifier", "modifie", "modifier", "reporte", "reporter"})
AGENDA_WORDS = frozenset({"agenda", "calendar", "calendrier"})
TASKS_WORDS = frozenset({"tasks", "taches", "tache"})
KIND_WORDS = {"calendar": AGENDA_WORDS, "tasks": TASKS_WORDS}

SCREEN_WANTED = {"calendar": "Refusé : l'utilisateur veut le voir à l'écran ; ouvre Agenda.",
                 "tasks": "Refusé : l'utilisateur veut le voir à l'écran ; ouvre Tâches."}
USE_TOOL = "Refusé : utilise l'outil %s pour créer."
ALREADY = {"calendar": "Il est déjà dans l'agenda.", "tasks": "Elle est déjà dans la liste."}
DEDUPE_MINUTES = 15
FUZZY_RATIO = 0.6   # même seuil que `agent_tools.open_app`
LINE_START = "Agenda"
TIME_FORMAT = "%Y-%m-%dT%H:%M"


class TurnState:
    """Ce qui se passe dans UN tour : fabriqué au premier besoin, jeté au tour suivant (`_exchange` change)."""

    def __init__(self, exchange: object, read_at_start: bool) -> None:
        self.exchange = exchange
        self.read_at_start = read_at_start
        self.external_read = bool(read_at_start)
        self.tasks_listed = False
        self.tried: set[str] = set()      # `calendar` / `tasks` : l'écran de l'app a été ouvert dans ce tour
        self.refused: set[str] = set()    # première création refusée « à l'écran »
        self.listed: set[str] = set()     # identifiants de tâches lus dans ce tour (`done`)


def note_external_read(agent: "Agent") -> None:
    """Marque qu'un outil externe à `tasks` (écran, mail, notification, Drive, web) a lu du contenu dans ce tour."""
    state(agent).external_read = True


def tasks_self_read_only(agent: "Agent") -> bool:
    """Vrai si les seuls contenus lus dans ce tour proviennent de `tasks(list/lists)` (ne doit jamais bloquer `tasks add`)."""
    from . import agent_drive
    turn = state(agent)
    return (turn.tasks_listed
            and not turn.external_read
            and not getattr(agent, "_screen_read", False)
            and not getattr(agent, "_attachment_read", False)
            and not getattr(agent, "_recalled", False)
            and not getattr(agent, "_browser_read", False)
            and not agent_drive.marked(agent))


def state(agent: "Agent") -> TurnState:
    current = getattr(agent, "_conn_state", None)
    if current is None or current.exchange != agent._exchange:
        current = TurnState(agent._exchange, bool(agent._read_data))
        agent._conn_state = current
    return current


def has_verb(words: list[str], verbs: frozenset[str]) -> bool:
    """Un verbe de la liste fermée, jamais nié ni différé (même négation que `policy.explicit_order`)."""
    for index, word in enumerate(words):
        if word in verbs and not policy._is_negated(words, index):
            return True
    return False


def request_words(agent: "Agent") -> list[str]:
    return policy.normalize_words(str(getattr(agent, "_request_text", "") or ""))


def asks_creation(agent: "Agent") -> bool:
    return has_verb(request_words(agent), SCREEN_VERBS)


def screen_allowed(agent: "Agent") -> bool:
    if not (agent._from_user and getattr(agent, "_source", "") in SCREEN_SOURCES):
        return False
    if agent.desk.lock.locked is not False:   # inconnu = verrouillé
        return False
    if phone.backend() != policy.PHONE_APP:
        return False
    listening: Callable[[], bool] | None = getattr(agent, "_listening", None)
    if agent._briefing_alive() or (callable(listening) and listening()):
        return False
    words = request_words(agent)
    if not EXPLICIT_SCREEN_WORDS.intersection(words):
        return False
    return has_verb(words, SCREEN_VERBS)


def system_extra(agent: "Agent") -> str:
    """Ligne C5 (200 caractères au plus), une seule des deux variantes ; rien sans l'outil `calendar`."""
    if not agent_calendar.offered(agent):
        return ""
    state(agent)   # fige « lu au début du tour » avant tout geste
    both = agent_tasks.offered(agent)
    if screen_allowed(agent):
        how = "ouvre Agenda%s et fais-le à l'écran, l'utilisateur l'a demandé" % (" (ou Tâches)" if both else "")
    else:
        how = "avec calendar%s, jamais à l'écran" % (" ou tasks" if both else "")
    return "\n\n%s : lire avec calendar%s. Créer ou modifier : %s." % (LINE_START, " ou tasks" if both else "", how)


def _kind_of(wanted: str) -> str | None:
    """Agenda ou Tâches d'après le nom demandé : mot exact, sinon mot proche (`open_app` choisit par ressemblance,
    seuil 0,6 : « Agend » ouvre Agenda, la garde doit le voir aussi)."""
    words = set(policy.normalize_words(wanted))
    exact = next((kind for kind, names in KIND_WORDS.items() if names & words), None)
    if exact:
        return exact
    for kind, names in KIND_WORDS.items():
        if any(difflib.SequenceMatcher(None, word, name).ratio() >= FUZZY_RATIO for word in words for name in names):
            return kind
    return None


def _offered(agent: "Agent", kind: str) -> bool:
    return agent_calendar.offered(agent) if kind == "calendar" else agent_tasks.offered(agent)


def open_app_guard(agent: "Agent", wanted: str) -> str | None:
    """C6 : ouvrir Agenda ou Tâches pour créer. Refus fixe si l'écran n'est pas permis ; sinon l'essai est noté."""
    kind = _kind_of(wanted)
    if kind is None or not _offered(agent, kind):
        return None
    if not agent._from_user:   # C4 : ce qui naît en arrière-plan ne passe jamais par l'écran
        return USE_TOOL % kind
    creating = asks_creation(agent) or (kind == "tasks" and agent_tasks.ordered(request_words(agent), agent_tasks.ADD_VERBS))
    if not creating:
        return None
    if not screen_allowed(agent):
        return USE_TOOL % kind
    state(agent).tried.add(kind)
    return None


def _normal(text: object) -> str:
    return " ".join(policy.normalize_words(str(text or "")))


def first_screen_guard(agent: "Agent", kind: str) -> str | None:
    """C6, second volet : écran permis et pas encore tenté : la première création est refusée, une fois par tour."""
    turn = state(agent)
    if kind in turn.tried or kind in turn.refused or not screen_allowed(agent):
        return None
    turn.refused.add(kind)
    return SCREEN_WANTED[kind]


def fallback_trusted(agent: "Agent", kind: str) -> bool:
    """C7 : la création de repli après un essai d'écran survit à la lecture de CET écran (`_read_data`), jamais à une
    lecture de tiers (`_third_party`) ni à une lecture faite avant le premier appel au modèle (pièce jointe)."""
    turn = state(agent)
    return kind in turn.tried and not agent._third_party and not turn.read_at_start


def event_exists(rows: list[dict], title: str, start: str) -> bool:
    """Un événement de même titre normalisé (casse, accents, espaces) commence à ±15 min de `start`."""
    wanted = _normal(title)
    try:
        moment = datetime.strptime(start, TIME_FORMAT)
    except ValueError:
        return False
    for row in rows:
        try:
            other = datetime.strptime(str(row.get("start", "")), TIME_FORMAT)
        except ValueError:
            continue
        if _normal(row.get("title")) == wanted and abs(other - moment) <= timedelta(minutes=DEDUPE_MINUTES):
            return True
    return False


def calendar_create_guard(agent: "Agent", args: dict) -> str | None:
    """Avant `calendar create` : refus « à l'écran » (une fois), puis anti-doublon si l'écran a été tenté."""
    if agent_calendar.refusal(agent, relaxed=fallback_trusted(agent, "calendar")):
        return None   # le refus de l'outil parle de lui-même (système, copilote, lecture)
    stop = first_screen_guard(agent, "calendar")
    if stop:
        return stop
    if "calendar" not in state(agent).tried:
        return None
    start, title = args.get("start"), args.get("title")
    if not isinstance(start, str) or not agent_calendar.ISO_LOCAL.fullmatch(start) or not isinstance(title, str):
        return None
    begin = datetime.strptime(start, TIME_FORMAT) - timedelta(minutes=DEDUPE_MINUTES)
    try:
        rows = agent._google.list_events(begin.strftime(TIME_FORMAT), 1, agent_calendar.LIST_MAX)
    except Exception:   # liste illisible : la création décide, avec ses propres erreurs
        return None
    return ALREADY["calendar"] if event_exists(rows, title, start) else None


def tasks_add_guard(agent: "Agent", args: dict) -> str | None:
    if agent_tasks.refusal(agent, "add", relaxed=fallback_trusted(agent, "tasks")):
        return None
    stop = first_screen_guard(agent, "tasks")
    if stop:
        return stop
    if "tasks" not in state(agent).tried:
        return None
    title = args.get("title")
    if not isinstance(title, str):
        return None
    try:
        rows = agent._google.tasks_list(agent_tasks.LIST_MAX)
    except Exception:
        return None
    return ALREADY["tasks"] if any(_normal(row.get("title")) == _normal(title) for row in rows) else None
