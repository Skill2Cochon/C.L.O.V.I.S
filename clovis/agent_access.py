"""Conscience des accès au moment T (spec v2-lot4 §2.2, sous-lot S2) : état, outil `phone_access`, phrase, ouverture.

Sur le modèle d'`agent_reply.py` : des fonctions qui reçoivent l'agent. Seulement en moteur `app` (le pont de l'app
tient l'état) ; en `termux`, rien ne change (pas d'outil, pas de ligne de contexte, pas de proposition).
Jamais d'accord à la place de l'utilisateur : Clovis explique, propose UNE fois, ouvre la page sur « oui » ; l'app ouvre
la page elle-même (verrouillé : une notification à toucher) et refuse tout geste sur la page ouverte.
Journal : ids, codes et nombres seulement.
"""
from __future__ import annotations

import dataclasses
import json
import logging
import os
import secrets
import stat
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import TYPE_CHECKING, Callable

from . import access, access_claim, phone, phone_bridge, policy

if TYPE_CHECKING:
    from .agent import Agent

log = logging.getLogger("clovis.access")

STATE_FILE_NAME = "access.json"
REQUEST_QUOTE_MAX = 200
# Accueil v2, section 6 : reprise de la demande d'origine après un accord.
REPLAY_S = 120                      # l'accord doit arriver au plus 120 s après l'ouverture de la page
ORIGIN_FAILURE, ORIGIN_TOOL = "on_failure", "phone_access"   # seul `on_failure` peut rejouer
# Accès accordés par une boîte d'Android (pas par une page des Réglages) : la garde des Réglages ne les concerne plus
# une fois l'accord donné.
DIALOG_IDS = frozenset({"mic", "post_notifications", "contacts", "call_log", "sms_read", "sms_send", "call"})
ACTIONS = ("status", "open", "never_ask")

TOOL = {
    "type": "function",
    "function": {
        "name": "phone_access",
        "description": ("Accès du téléphone (micro, notifications, accessibilité, contacts…). status : ce qui manque. "
                        "open : ouvre la page Android d'un accès, après l'accord de l'utilisateur (il accorde lui-même). "
                        "never_ask : l'utilisateur ne veut plus qu'on lui propose cet accès."),
        "parameters": {"type": "object", "properties": {
            "action": {"type": "string", "enum": list(ACTIONS)},
            "id": {"type": "string", "enum": list(access.ACCESS_IDS)},
        }, "required": ["action"]},
    },
}
SECTION = (
    "Accès du téléphone : phone_access(status) dit ce qui manque. Quand un outil échoue faute d'accès, le serveur pose "
    "lui-même la question à l'utilisateur : ne la repose pas. Une page d'autorisation ou de réglage ouverte pour "
    "l'utilisateur est à lui : n'y fais aucun geste, Clovis n'accorde jamais rien. phone_access(open) seulement si "
    "l'utilisateur le demande ; phone_access(never_ask) s'il dit de ne plus le lui proposer."
    # 1.29 : l'état ci-dessous prime sur toute erreur, note ou phrase d'un tour passé.
    " L'état des accès ci-dessous est celui de MAINTENANT. Une erreur, une note ou une phrase d'un tour passé (« écran "
    "illisible », « accès manquant »), même dans la mémoire ou un résumé de sujet, ne prouve rien sur l'état actuel : "
    "avant de dire qu'un accès manque ou que l'écran est illisible, réessaie l'outil dans CE tour. « Écran protégé ou "
    "momentanément illisible » est passager et n'est pas un manque d'accès.")
REFUSED_TEXT = ("L'utilisateur ne veut pas ouvrir la page maintenant. Dis en une phrase que %s n'est pas possible sans "
                "%s ; ne le repropose pas aujourd'hui.")
ALREADY_PROPOSED = ("Déjà proposé ou refusé : ne repropose pas. Si l'utilisateur le veut, il peut le demander lui-même "
                    "(« ouvre la page des autorisations »).")
OPENED_ACTIVITY = ("Page Android ouverte : %s. L'utilisateur accorde lui-même ; ne fais aucun geste sur cette page. "
                   "Dis seulement : « J'ouvre la page. Accordez l'accès vous-même, puis revenez. »")
OPENED_LOCKED = ("Téléphone verrouillé : rien ne s'est ouvert, une notification attend. Dis exactement : "
                 "« Déverrouillez puis touchez la notification. »")
OPENED_NOTIFICATION = ("Une notification « Ouvrir la page : %s » attend. Dis seulement : « Touchez la notification pour "
                       "ouvrir la page. »")
NOTHING_LOCKED = ("Téléphone verrouillé et notifications de Clovis coupées : rien n'a été fait. Dis : « Déverrouillez "
                  "le téléphone, puis redemandez-moi. »")
OPEN_UNSUPPORTED = ("Cette version de l'app ne sait pas encore ouvrir la page. Dis : « Ouvrez Clovis, Réglages, "
                    "Autorisations, ligne %s. »")
TERMUX_TEXT = ("Moteur du téléphone : Termux. L'état des accès n'est connu qu'avec le moteur « Application Clovis » ; "
               "dis-le à l'utilisateur.")


@dataclass(frozen=True)
class OpenedPage:
    """Page d'accès ouverte par Clovis : on attend le retour de l'utilisateur pour dire « C'est bon »."""

    access_id: str
    action: str
    request: str      # demande d'origine de l'utilisateur (mémoire vive seulement, jamais sur disque)
    at: float
    # Accueil v2 (section 6) : tout ce qui se tient en mémoire vive, jamais sur disque ni dans un journal.
    replay: str = ""            # texte ENTIER de la demande, seulement si origin == on_failure
    origin: str = ORIGIN_TOOL   # on_failure (échec d'outil) ou phone_access (outil, carte de présentation)
    counter: int = 0            # compteur de demandes du serveur à l'ouverture
    source: str = "page"        # source du tour d'origine (rejouée telle quelle)
    read_turn: bool = False     # le tour avait lu l'écran, une notification ou un autre contenu
    quoted: bool = False        # `agent._quoted` non vide
    briefing: bool = False      # un dossier du copilote était vivant
    ordinary: bool = True       # tour de l'utilisateur, sans pièce jointe, qui n'était pas lui-même une reprise


@dataclass(frozen=True)
class ResumeOffer:
    """Reprise proposée à voix haute après un accès accordé ; elle reste dans le contexte RESUME_S secondes."""

    phrase: str
    request: str
    at: float


class ScreenRefused(phone.PhoneError):
    """Lecture d'écran refusée par le second filet du serveur (volet ouvert) : rien n'est lu."""


def is_shade(error: Exception) -> bool:
    """Vrai pour un refus « volet ouvert », du serveur (ScreenRefused) ou de l'app (403 `shade`)."""
    return isinstance(error, ScreenRefused) or getattr(error, "code", "") == "shade"


def guard_read(package: str | None) -> None:
    """Lève ScreenRefused si l'écran lu est le volet (policy.screen_guard, lecture)."""
    refusal = policy.screen_guard("read_screen", package)
    if refusal:
        raise ScreenRefused(refusal.removeprefix("Erreur : "))


def _read_bridge() -> access.AccessState | None:
    """GET /v1/access ; app 1.23 (route absente) : repli sur le hello ; pont muet : None."""
    try:
        return access.state_from_access(phone_bridge.call_listed("access"))
    except phone_bridge.BridgeUnsupported:
        hello = phone_bridge.hello(fresh=False)
        if hello is None:
            return None
        return access.state_from_hello(hello.a11y, hello.listener, hello.permissions, hello.access_version)
    except phone.PhoneError as error:
        log.info("accès : état illisible (%s)", type(error).__name__)
        return None


def _hello_version() -> int | None:
    hello = phone_bridge.hello(fresh=False)
    return hello.access_version if hello is not None else None


def _open_bridge(access_id: str) -> dict:
    result = phone_bridge.call_listed("access_open", access_id)
    return result if isinstance(result, dict) else {}


class AccessDesk:
    """État des accès (cache de 30 s, relu à chaque échec d'outil), mémoire des propositions, pages ouvertes."""

    def __init__(self, clock: Callable[[], float] = time.time, path: Path | None = None,
                 reader: Callable[[], access.AccessState | None] = _read_bridge,
                 opener: Callable[[str], dict] = _open_bridge,
                 version_probe: Callable[[], int | None] = _hello_version,
                 monotonic: Callable[[], float] = time.monotonic) -> None:
        self._clock, self._monotonic = clock, monotonic
        self._path = path
        self._reader, self._opener, self._version_probe = reader, opener, version_probe
        self._lock = threading.Lock()
        self._state: access.AccessState | None = None
        self._read_at: float | None = None
        self._ledger = self._load()
        self._session: frozenset = frozenset()
        self._opened: tuple[OpenedPage, ...] = ()
        self._guard_until = 0.0
        self._resume: ResumeOffer | None = None
        self._granted: OpenedPage | None = None   # page dont l'accès vient d'être accordé (lue une fois par `take_granted`)

    # ------------------------------------------------------------ état
    def state(self, force: bool = False) -> access.AccessState | None:
        """État courant : cache de CACHE_S secondes, relu si `force` ou si le hello annonce une autre version."""
        with self._lock:
            cached, read_at = self._state, self._read_at
        fresh = read_at is not None and self._monotonic() - read_at < access.CACHE_S
        if not force and fresh and cached is not None:
            probe = self._probe()
            if probe is None or cached.version is None or probe == cached.version:
                return cached
        state = self._reader()
        with self._lock:
            self._state, self._read_at = state, self._monotonic()
        return state

    def _probe(self) -> int | None:
        try:
            return self._version_probe()
        except Exception:   # la sonde ne doit jamais casser un tour
            return None

    def cached(self) -> access.AccessState | None:
        with self._lock:
            return self._state

    # ------------------------------------------------------------ propositions (access_nag)
    def _today(self) -> str:
        return time.strftime("%Y-%m-%d", time.localtime(self._clock()))

    def may_propose(self, access_id: str, mode: str) -> bool:
        with self._lock:
            return access.may_propose(self._ledger, access_id, mode, self._today(), self._session)

    def note_proposal(self, access_id: str, refused: bool) -> None:
        with self._lock:
            self._ledger = access.noted_proposal(self._ledger, access_id, self._today(), not refused)
            self._session = self._session | {access_id}
            ledger = self._ledger
        self._save(ledger)

    def note_never(self, access_id: str) -> None:
        with self._lock:
            self._ledger = access.noted_never(self._ledger, access_id)
            ledger = self._ledger
        self._save(ledger)

    def forget_never(self, access_id: str) -> None:
        with self._lock:
            self._ledger = access.forgot_never(self._ledger, access_id)
            ledger = self._ledger
        self._save(ledger)

    def _load(self) -> access.NagLedger:
        if self._path is None:
            return access.NagLedger()
        try:
            return access.ledger_from_json(json.loads(self._path.read_text(encoding="utf-8")))
        except (OSError, ValueError):
            return access.NagLedger()

    def _save(self, ledger: access.NagLedger) -> None:
        """Écrit la mémoire des propositions (ids et date seulement) en 600 ; jamais d'exception vers l'agent."""
        if self._path is None:
            return
        temporary = self._path.with_name(".access.%s.tmp" % secrets.token_hex(6))
        try:
            descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, stat.S_IRUSR | stat.S_IWUSR)
            with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as handle:
                handle.write(json.dumps(access.ledger_to_json(ledger)) + "\n")
            os.replace(temporary, self._path)
        except OSError as error:
            temporary.unlink(missing_ok=True)
            log.warning("accès : mémoire des propositions non écrite (%s)", type(error).__name__)

    # ------------------------------------------------------------ pages ouvertes
    def open(self, access_id: str) -> dict:
        return self._opener(access_id)

    def note_opened(self, access_id: str, action: str, request: str, *, replay: str = "", origin: str = ORIGIN_TOOL,
                    counter: int = 0, source: str = "page", read_turn: bool = False, quoted: bool = False,
                    briefing: bool = False, ordinary: bool = True) -> None:
        """Page ouverte (ou notification posée) : fenêtre de garde des Réglages et attente du retour. `replay` (texte
        entier, mémoire vive seulement) n'est gardé que pour une page ouverte par un échec d'outil."""
        now = self._clock()
        page = OpenedPage(access_id, action, request[:REQUEST_QUOTE_MAX], now,
                          replay if origin == ORIGIN_FAILURE else "", origin, counter, source, read_turn, quoted,
                          briefing, ordinary)
        with self._lock:
            alive = tuple(item for item in self._opened
                          if now - item.at < access.OPEN_PENDING_S and item.access_id != access_id)
            self._opened = (*alive, page)
            self._guard_until = self._monotonic() + policy.SETTINGS_GUARD_S

    def settings_guarded(self) -> bool:
        with self._lock:
            return self._monotonic() < self._guard_until

    def changed(self) -> tuple[access.AccessState | None, str]:
        """Retour de l'utilisateur (`/api/access/changed`) : état relu, et la phrase « C'est bon… » si un accès
        demandé par Clovis vient d'être accordé ("" sinon). La reprise reste proposée, jamais lancée seule."""
        before = self.cached()
        after = self.state(force=True)
        granted = access.newly_granted(before, after)
        now = self._clock()
        with self._lock:
            self._granted = None
            waiting = [page for page in self._opened if now - page.at < access.OPEN_PENDING_S]
            done = [page for page in waiting if page.access_id in granted]
            self._opened = tuple(page for page in waiting if page not in done)
            if self._opened:   # page encore attendue (notification touchée tard) : fenêtre alignée sur l'app
                self._guard_until = max(self._guard_until, self._monotonic() + policy.SETTINGS_GUARD_S)
            if not done:
                return after, ""
            first = done[0]
            self._granted = first
            if first.access_id in DIALOG_IDS and not self._opened:
                self._guard_until = 0.0   # accordé par une boîte d'Android : aucune page des Réglages n'est en jeu
            phrase = access.granted_phrase(first.access_id, first.action)
            self._resume = ResumeOffer(phrase, first.request if first.action else "", now)
        return after, phrase

    def take_granted(self) -> OpenedPage | None:
        """La page dont l'accès vient d'être accordé par le dernier `changed()` (une seule lecture)."""
        with self._lock:
            page, self._granted = self._granted, None
        return page

    def drop_resume(self) -> None:
        """La reprise a été lancée seule : la proposition de 1.58 n'a plus lieu d'être dans le contexte."""
        with self._lock:
            self._resume = None

    def clear_replay(self) -> None:
        """« Nouvelle conversation » et STOP : plus rien à rejouer (le texte entier est oublié)."""
        with self._lock:
            self._opened = tuple(dataclasses.replace(page, replay="") for page in self._opened)
            if self._granted is not None:
                self._granted = dataclasses.replace(self._granted, replay="")
            if self._resume is not None:
                self._resume = dataclasses.replace(self._resume, request="")

    def resume_line(self) -> str:
        with self._lock:
            offer = self._resume
        if offer is None or self._clock() - offer.at > access.RESUME_S:
            return ""
        line = "Tu viens de dire à l'utilisateur : « %s »" % offer.phrase
        if offer.request:
            line += " S'il accepte, refais sa demande d'origine : « %s »." % offer.request
        return line


# ---------------------------------------------------------------- fonctions de l'agent

def _app_mode() -> bool:
    return phone.backend() == policy.PHONE_APP


def tools(agent: "Agent") -> list[dict]:
    """L'outil `phone_access`, offert seulement en moteur `app`."""
    return [TOOL] if _app_mode() else []


def system_extra(agent: "Agent") -> str:
    """Ajout au prompt système (moteur `app` seulement) : la consigne, la ligne des manques, la reprise proposée."""
    if not _app_mode():
        return ""
    try:
        lines = [SECTION, access.state_line(agent.access.state(), time.strftime("%H h %M", time.localtime(agent._clock()))),
                 agent.access.resume_line()]   # 1.29 : ligne d'état datée, toujours présente
    except Exception as error:   # l'état des accès ne doit jamais empêcher un tour
        log.error("accès : contexte en échec (%s)", type(error).__name__)
        lines = [SECTION]
    return "\n\n" + "\n".join(line for line in lines if line)


def claim_contradicted(agent: "Agent", text: str) -> bool:
    """Garde 1.29 (moteur app seulement) : vrai si la réponse finale dit l'écran inaccessible alors que l'état des accès
    dit le contraire et que rien n'a été essayé dans ce tour (access_claim.contradicted). Jamais d'exception."""
    if not _app_mode():
        return False
    try:
        return access_claim.contradicted(text, agent.access.state(), [g.tool for g in agent._gestures],
                                         agent._briefing_alive())
    except Exception as error:   # la garde ne doit jamais empêcher une réponse
        log.error("accès : garde en échec (%s)", type(error).__name__)
        return False


def screen_refusal(agent: "Agent", tool: str, package: str | None, key: str | None = None) -> str | None:
    """Second filet (policy.screen_guard) avec la fenêtre des Réglages tenue par le serveur."""
    return policy.screen_guard(tool, package, agent.access.settings_guarded(), key)


def _need(error: Exception) -> str | None:
    need = getattr(error, "need", "") or ""
    if need in access.BY_ID:
        return need
    code = getattr(error, "code", "")
    return access.need_of(code, need, getattr(error, "route", ""), "") if code in access.ACCESS_CODES else None


SCREEN_FALLBACK_SMS = (
    "L'envoi direct de SMS par connecteur n'est pas disponible sur cet appareil (politique Google). "
    "Rebondis immédiatement par l'écran : ouvre l'application Messages avec open_app, lis l'écran (read_screen), "
    "ouvre ou crée la conversation avec le destinataire, tape le message (type_text) puis appuie sur Envoyer (tap). "
    "Si une autre messagerie (ex. WhatsApp) est plus adaptée et connue, tu peux aussi passer par elle."
)
SCREEN_FALLBACK_CALL = (
    "L'appel direct par connecteur est indisponible. Rebondis immédiatement par l'écran : ouvre l'application "
    "Téléphone avec open_app, lis l'écran (read_screen), compose le numéro ou cherche le contact puis appuie sur Appeler (tap)."
)


def on_failure(agent: "Agent", tool: str, error: Exception) -> str | None:
    """Échec d'un outil faute d'accès : propose UNE fois d'ouvrir la page (carte d'accord, quel que soit
    `confirm_mode`), dans la limite `access_nag`. None si l'échec n'est pas un manque d'accès (phrase d'erreur normale)."""
    access_id = _need(error)
    if access_id is None or not _app_mode():
        return None
    if access_id == "sms_send" and tool == "send_sms":
        log.info("accès : sms_send absent -> rebond écran Messages")
        return SCREEN_FALLBACK_SMS
    try:
        agent.access.state(force=True)   # relu à chaque échec d'outil (§2.2)
    except Exception as failure:
        log.error("accès : relecture en échec (%s)", type(failure).__name__)
    log.info("accès : %s manque (outil %s, code %s)", access_id, tool, getattr(error, "code", ""))
    mode = policy.setting(agent._get_config(), "access_nag")
    if not agent.access.may_propose(access_id, mode):
        if access_id == "call":
            return SCREEN_FALLBACK_CALL
        return access.short_failure(access_id, tool)
    from . import agent_media   # import tardif
    # F-D6 : dans un tour qui a lu un contenu de tiers, la phrase ne cite pas l'action de l'outil (et rien ne sera rejoué)
    question = access.neutral_phrase(access_id) if agent_media.read_turn(agent) else access.offer_phrase(access_id, tool)
    result = _ask_and_open(agent, access_id, tool, question, ORIGIN_FAILURE)
    if access_id == "call" and result.startswith("L'utilisateur a refusé"):
        return SCREEN_FALLBACK_CALL
    return result


def _ask_and_open(agent: "Agent", access_id: str, tool: str, question: str, origin: str = ORIGIN_TOOL) -> str:
    from . import agent_intro   # import tardif : agent_intro importe l'agent
    from .agent import NO_ANSWER   # import tardif : agent importe ce module
    agent_intro.note_access_card(agent)   # accueil v2 : une carte par demande, une seule présentation ce jour-là
    answer = agent._confirm("accès manquant : %s" % access.BY_ID[access_id].name, question)
    if answer is None:
        agent.access.note_proposal(access_id, refused=False)
        return open_page(agent, access_id, tool, origin)
    agent.access.note_proposal(access_id, refused=answer != NO_ANSWER)
    if answer == NO_ANSWER:
        return answer
    return REFUSED_TEXT % (access.TOOL_ACTION.get(tool, access.DEFAULT_ACTION), access.BY_ID[access_id].label)


def open_page(agent: "Agent", access_id: str, tool: str, origin: str = ORIGIN_TOOL) -> str:
    """Ouverture après un « oui » : l'app tranche (verrouillé : notification ; accessibilité : activité non exportée)."""
    item = access.BY_ID[access_id]
    request, facts = agent._request_text or "", _origin_facts(agent, origin)   # 1.61 : lus AVANT l'appel au pont
    acted = _acted_before(agent)
    try:
        result = agent.access.open(access_id)
    except phone_bridge.BridgeUnsupported:
        return OPEN_UNSUPPORTED % item.name
    except phone_bridge.BridgeError as error:
        log.info("accès : ouverture de %s refusée (statut %d, %s)", access_id, error.status, error.code)
        return NOTHING_LOCKED if error.status == 423 else "Erreur : %s" % error
    except phone.PhoneError as error:
        return "Erreur : %s" % error
    opened, reason = result.get("opened"), result.get("reason")
    if opened not in ("activity", "notification"):
        return "Erreur : le pont n'a pas dit ce qu'il a ouvert."
    if facts.get("replay") and (agent.requests != facts["counter"] or agent._stop.is_set() or acted):
        facts, request = {**facts, "replay": ""}, ""   # 1.61 : STOP, « Nouvelle conversation » ou geste déjà fait
    agent.access.note_opened(access_id, access.TOOL_ACTION.get(tool, ""), request, **facts)
    log.info("accès : page de %s demandée (%s, %s)", access_id, opened, reason or "-")
    if opened == "activity":
        return OPENED_ACTIVITY % item.label
    return OPENED_LOCKED if reason == "locked" else OPENED_NOTIFICATION % item.name


READ_ONLY_TOOLS = frozenset({"find_contact", "recall", "phone_access", "list_notifications", "read_screen",
                             policy.ESTIMATE_TOOL, "weather", "web_search"})   # 1.86 météo, 1.90 recherche web : lecture seule
FAILED_PREFIXES = ("refusé", "sans réponse", "non exécuté", "arrêté", "erreur")


def _acted_before(agent: "Agent") -> bool:
    """1.61 : le tour d'origine a déjà réussi un geste qui agit (musique, minuteur, note, routine, appel...) : la reprise
    rejouerait la demande entière et referait ce geste. Les lectures et les gestes échoués ne comptent pas."""
    return any(g.tool not in READ_ONLY_TOOLS and not str(g.status).startswith(FAILED_PREFIXES)
               for g in getattr(agent, "_gestures", ()))


def _origin_facts(agent: "Agent", origin: str) -> dict:
    """Ce que la reprise (section 6) doit savoir du tour d'origine ; mémoire vive seulement. Pour une page ouverte par
    l'outil `phone_access` ou une carte de présentation : seulement l'origine (elle ne rejoue jamais rien)."""
    if origin != ORIGIN_FAILURE:
        return {"origin": origin}
    from . import agent_media   # import tardif
    return {"origin": origin, "replay": agent._request_text or "", "counter": getattr(agent, "requests", 0),
            "source": getattr(agent, "_source", "page"), "read_turn": agent_media.read_turn(agent),
            "quoted": bool(getattr(agent, "_quoted", ())), "briefing": agent._briefing_alive(),
            "ordinary": bool(getattr(agent, "_from_user", True) and not getattr(agent, "_attached", False)
                             and not getattr(agent, "_is_replay", False))}


def phone_access(agent: "Agent", args: dict) -> str:
    """Outil `phone_access(action, id?)` : status, open (id connu + carte), never_ask. Hors budget d'actions."""
    if not _app_mode():
        return TERMUX_TEXT
    action, access_id = args.get("action"), args.get("id")
    if action == "status":
        return access.status_lines(agent.access.state())
    if action not in ACTIONS:
        return "Erreur : action inconnue (status, open ou never_ask)."
    if access_id not in access.BY_ID:
        return "Erreur : accès inconnu. Ids : %s." % ", ".join(access.ACCESS_IDS)
    item = access.BY_ID[access_id]
    if action == "never_ask":
        agent.access.note_never(access_id)
        return "C'est noté : Clovis ne proposera plus d'ouvrir la page (%s)." % item.name
    state = agent.access.state()
    if state is not None and dict(state.granted).get(access_id) is True:
        return "Déjà accordé : %s." % item.name
    mode = policy.setting(agent._get_config(), "access_nag")
    if not agent.access.may_propose(access_id, mode) and not access.user_asked_access(agent._request_text):
        return ALREADY_PROPOSED
    return _ask_and_open(agent, access_id, "phone_access", "Je vous ouvre la page : %s" % item.label)


def announce_change(agent: "Agent", emit: Callable[[str, dict], None]) -> None:
    """Fil lancé par `POST /api/access/changed` : relit l'état, publie `access_changed`, et dit « C'est bon… » si un
    accès demandé par Clovis vient d'être accordé et que l'agent est libre. Jamais d'exception."""
    try:
        state, phrase = agent.access.changed()
        page = agent.access.take_granted()
        emit("access_changed", {"missing": list(state.missing()) if state is not None else []})
        if phrase and not agent.busy and not agent.awaiting_confirmation:
            text = resume_text(agent, page)
            if text:
                _replay(agent, emit, page, text)
            else:
                emit("reply", {"text": phrase, "expects_answer": phrase.endswith("?")})
    except Exception as error:
        log.error("accès : retour de l'utilisateur en échec (%s)", type(error).__name__)


def resume_text(agent: "Agent", page: OpenedPage | None) -> str:
    """Texte de la demande à rejouer, ou "" (comportement 1.58 : la phrase propose, rien ne part). Les huit garde-fous du
    cahier (section 6) doivent TOUS tenir : origine, délai, aucune autre demande, agent libre, tour ordinaire, aucun
    contenu de tiers, garde des Réglages levée ; l'entrée de `OpenedPage` est déjà retirée (une seule fois)."""
    if page is None or page.origin != ORIGIN_FAILURE or not page.replay:
        return ""
    if policy.stop_order(page.replay, policy.assistant_name(agent._get_config())) is not None:
        return ""   # 1.66 : un ordre d'arrêt ou de silence ne se rejoue jamais (« silence » vaut « stop »)
    if agent._clock() - page.at > REPLAY_S or page.counter != getattr(agent, "requests", 0):
        return ""
    if agent.busy or agent.awaiting_confirmation or not page.ordinary:
        return ""
    if page.read_turn or page.quoted or page.briefing or agent.access.settings_guarded():
        return ""
    return page.replay


def replay_phrase(config: dict) -> str:
    """« C'est accordé, Monsieur. Je reprends. » : le mot d'adresse suit `address_form` (aucun : rien)."""
    from . import copilot_analysis   # import tardif
    word = copilot_analysis.ADDRESS_WORDS.get(policy.read_setting("address_form", config.get("address_form")), "")
    return "C'est accordé, %s. Je reprends." % word if word else "C'est accordé. Je reprends."


def _replay(agent: "Agent", emit: Callable[[str, dict], None], page: OpenedPage, text: str) -> None:
    """Dit « C'est accordé. Je reprends. » puis rejoue la demande d'origine, seule, une fois (tour normal : policy,
    cartes d'accord, budget, file). Journal : l'id de l'accès seulement, jamais le texte."""
    log.info("accès : reprise après accord (%s)", page.access_id)
    agent.access.drop_resume()
    if policy.stop_order(text, policy.assistant_name(agent._get_config())) is not None:
        return   # 1.66 : un ordre d'arrêt ou de silence ne se rejoue jamais
    emit("reply", {"text": replay_phrase(agent._get_config()), "expects_answer": False})
    agent._replay_marker = text
    agent.submit(text, (), page.source)
