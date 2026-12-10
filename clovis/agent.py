"""Le « cerveau » de Clovis : boucle outil par outil, bornée et interruptible.

Le modèle propose une action ; `policy` décide si elle est permise ; `phone` l'exécute.
"""
import logging
import secrets
import threading
import time
from typing import Callable

from . import (access_claim, agent_access, agent_briefing, agent_budget, agent_cards, agent_drive, agent_intro, agent_loop, agent_media,
               agent_provenance, agent_queue, agent_reminders, agent_reply, agent_self, agent_style, attachments, copilot_rules, journal, llm, notes, own_requests, phone,
               policy, trace)
from .memory import (BRIEFING_USER_PREFIX, INTERRUPTED, Exchange, Gesture, Memory, _flatten_tool_history,
                     _since_last_user, _text_of, briefing_turns, clean_reply, compact_turn, gestures_note,
                     merge_same_roles, notes_in_context, reduce_turn, repair_history, strip_private, third_party_reply,
                     third_party_text)
# Réparation et compactage de l'historique : clovis/memory.py (repair_history, _flatten_tool_history… sont
# importés ci-dessus et restent accessibles comme agent.repair_history).
# Ré-exports : ces noms ont quitté ce fichier lors de la découpe ; les tests, le serveur et les modules
# voisins les lisent toujours sur `agent` (agent.TOOLS, agent.NO_ANSWER, agent.ActiveBriefing…).
from .agent_prompt import (DAYS_FR, HISTORY_LIMIT, MONTHS_FR, ORDER_PROPERTIES, RECALL_TOOL, SYSTEM_PROMPT, TOOLS,
                           _tool, current_context, system_prompt)  # noqa: F401
from .agent_text import (CONTACT_CUTOFF, CONTACT_RESULTS, INVITATION_MARKERS, LIST_ITEM, QUOTE_RUN_WORDS, SENTENCE_END,
                         TEXT_ARG_TOOLS, UNLOGGED_TEXT, UNLOGGED_TEXT_TOOLS, _args_text, _find_contacts, _is_invitation,
                         _is_tool_history_error, _parsed_args, _plain, _strip_closers, _with_markers, _word_runs,
                         expects_answer, follow_up_expected, repeats_quote)  # noqa: F401
from .agent_briefing import (ActiveBriefing, BODY_END_FRACTION, BRIEFING_ALLOW_S, BRIEFING_CONTEXT_S, BRIEFING_MARK,
                             BRIEFING_SECTION, GROUP_EVENT, GROUP_TOP, NAME_LIKE, NAV_LABELS, SENDER_MAX_CHARS,
                             TIME_LIKE, TOP_FRACTION, _looks_like_sender_header, conversation_header)  # noqa: F401
from .agent_queue import (ABANDON_ALL, ABANDON_NO_REPLY, ABANDON_REPLACED, CANCEL_ALL_SPOKEN, CARD_PROMPT_SPOKEN,
                          NO_ANSWER_SPOKEN, QUEUE_FULL_SPOKEN, QUEUE_MAX, QUEUE_TEXT_MAX, QueuedRequest, SOURCES,
                          STOPPED_SPOKEN)  # noqa: F401
from .agent_cards import NO_ANSWER, REFUSED  # noqa: F401
from .agent_tools import THIRD_PARTY_PACKAGES  # noqa: F401
from .agent_loop import CONTINUATION_S, Continuation, NOT_RUN, NOT_RUN_LOOP, TurnBudget  # noqa: F401

log = logging.getLogger("clovis.agent")

# Plafond dur de l'attente d'une carte ; le délai réel est le réglage `wait_timeout_s` (60 s par défaut).
CONFIRM_TIMEOUT_S = 300
IMAGE_REMOVED_NOTE = "[image jointe précédemment : retirée]"


_DRAFT_CONFIRM_WORDS = frozenset({
    "oui", "ouais", "ok", "okay", "daccord", "d accord", "c est bon", "cest bon", "bon",
    "parfait", "envoie", "envoi", "vas y", "vasy", "nickel", "top", "super", "valide",
    "yes", "yeah", "yep", "send", "send it", "go ahead", "looks good", "sounds good", "perfect",
})


def _is_draft_confirmation(text: str, history: list[dict]) -> bool:
    """Vrai si l'utilisateur vient de valider un brouillon que Clovis venait de lui proposer sans contenu tiers."""
    norm = " ".join(policy.normalize_words(text or ""))
    if not norm or (norm not in _DRAFT_CONFIRM_WORDS and len(norm.split()) > 5):
        return False
    if norm not in _DRAFT_CONFIRM_WORDS and not any(w in norm.split() for w in ("oui", "ok", "envoie", "bon", "yes", "send")):
        return False
    last_assistant = next((m for m in reversed(history) if m.get("role") == "assistant"), None)
    if not last_assistant or last_assistant.get(agent_provenance.TIERS):
        return False
    content = str(last_assistant.get("content") or "").strip()
    if not content.endswith("?"):
        return False
    low = content.lower()
    return any(k in low for k in (
        "j'envoie", "je l'envoie", "envoyer", "propose", "ça te va", "c'est bon", "convient", "modifier",
        "send it", "should i send", "looks good", "want me to send", "draft",
    ))


class Agent:
    """Une conversation Clovis. Une seule demande s'exécute à la fois."""

    def __init__(self, get_config: Callable[[], dict], emit: Callable[[str, dict], None],
                 clock: Callable[[], float] = time.time, memory: Memory | None = None,
                 journal_obj: journal.Journal | None = None, desk: "agent_reply.ReplyDesk | None" = None,
                 access_desk: "agent_access.AccessDesk | None" = None,
                 notes_store: "notes.NotesStore | None" = None,
                 save_config: "Callable[[dict], dict] | None" = None) -> None:
        self._clock = clock
        self.desk = desk if desk is not None else agent_reply.ReplyDesk(clock)  # lot 1.17 : boîte d'envoi…
        # Lot 4 (S2) : état des accès, limite des propositions, pages ouvertes par Clovis.
        self.access = access_desk if access_desk is not None else agent_access.AccessDesk(clock)
        self._approved: agent_reply.ApprovedSend | None = None
        self._capture: agent_reply.CaptureShare | None = None
        self._memory = memory
        self._journal = journal_obj
        self._notes = notes_store  # lot L4 : notes et listes (None = outil absent)
        self._notes_read = False  # ce tour a lu ou écrit une note : sa réponse n'est pas écrite sur disque
        self._from_user = True  # faux pour une demande créée par le serveur : aucune note ne s'écrit
        self._read_data = False  # lot L4 : ce tour a lu un contenu (écran, message, note…) : rien n'est effacé
        self._notes_wrote = False  # lot L4 : ce tour a écrit une note : sa demande n'est écrite que sous un marqueur
        self._drive_in_history = False  # 1.54 : un tour qui a lu le Drive est encore dans l'historique (carte d'envoi forcée)
        self._note_outcome = ""  # dernière écriture de note du tour : "", "ok" ou la raison du refus (garde `note_claim`)
        self._reminders = None  # lot S1 (partie B) : magasin des rappels datés (`Reminders`, posé par le serveur) ; None = absent
        self._reminder_said = 0  # lot S1 : caractères de rappels dits en tête de ce tour (réponse écrite en marqueur sur disque)
        self.self_accounts = None  # fiche « Moi » (`SelfAccounts`, posée par le serveur) ; None = absente
        self._self_ask: tuple | None = None  # question de `agent_self` : (id, libellé, heure, numéros)
        self._pending_info: Callable[[], tuple[int, int]] | None = None  # dossiers prêts : (nombre, âge du plus ancien)
        self._asked_at = 0.0  # instant de la ligne `demande` du tour (fichier du journal à réécrire)
        self._own_requests: tuple = ()  # 1.31 : demandes de l'utilisateur des 3 dernières minutes (mémoire vive)
        self._turn = 0
        self._trace = trace.TurnTrace()  # 1.28 : durées du tour (nombres et noms d'outils seulement)
        self._parts = trace.GestureParts()  # lot L3 : lecture, attente et relecture du geste en cours
        self._briefing: ActiveBriefing | None = None
        self._starting = False
        self._state_lock = threading.Lock()
        self._last_typed_clear = False
        self._get_config = get_config
        self._save_config = save_config
        self._raw_emit = emit
        self._emit = self._emit_tracked
        self.waker: object | None = None
        self._work_rev = 0
        self._work_tool = ""
        self._history: list[dict] = memory.load_history() if memory is not None else []
        self._screen: phone.Screen | None = None
        self._busy = threading.Lock()
        self._stop = threading.Event()
        self._confirm_event = threading.Event()
        self._confirm_lock = threading.Lock()
        self._confirm_answer = False
        self._confirm_id = 0
        self._awaiting_confirmation = False
        self._last_typed = ""
        self._request_text = ""
        self._retried_turn = False
        self._claim_retried = False  # 1.29 : une seule relance de la garde par demande
        self._boot, self._exchanges = secrets.token_hex(3), 0
        self._exchange, self._source, self._asked, self._continues = "", "page", "", ""
        self._gestures: tuple[Gesture, ...] = ()
        self._records: tuple[policy.ActionRecord, ...] = ()
        self._said, self._asks = "", False
        self._budget: TurnBudget | None = None
        self._continuation: Continuation | None = None
        self._on_briefing_reply: Callable[[str], None] | None = None
        self._sent_in: str | None = None  # paquet d'un appui sur « Envoyer » pendant l'action en cours
        self._third_party = False  # ce tour a lu des messages de tiers (voir THIRD_PARTY_PACKAGES)
        self._browser_read = False  # 1.90 : ce tour a lu une page web dans un navigateur
        # 1.76 : porte de provenance (agent_provenance) : posés par le CODE, remis à zéro à chaque tour (`_begin_turn`).
        self._screen_read, self._attachment_read, self._recalled = False, False, False  # écran (tout paquet), pièce jointe, mémoire relue
        self._read_senders: frozenset[str] = frozenset()  # titres (noms simples) des notifications rendues ce tour
        self._typed_in = ""  # paquet où `type_text` a écrit `_last_typed`
        # Relecture C4 / H1 : par paquet, texte tapé par le modèle et pas encore envoyé ni effacé (`agent_provenance.Pending`) ;
        # garde d'un tour à l'autre, retiré au premier geste d'envoi dans ce paquet (agent_provenance.note_typed / note_sent).
        self._unsent_typed: dict[str, object] = {}
        self._memory_tiers = False  # relecture H3 : le bloc mémoire de ce tour contient un sujet né de tiers
        self._quoted: tuple[str, ...] = ()  # textes (mémoire vive) des tours encore dans l'historique qui ont cité un tiers
        self._carried = False  # ce tour a tapé, envoyé ou copié un texte alors qu'un tour cité est encore là
        self._queue: tuple[QueuedRequest, ...] = ()  # demandes en attente (sous _state_lock)
        self._thread_state = threading.local()  # `in_queue` : fil de la file (« idle » émis par `_next_queued`)
        self._abandon = ""  # raison d'abandon de la demande en cours (ABANDON_*), "" sinon
        # Accueil v2 : second accueil (`IntroStore`, posé par le serveur ; None = absent) et signaux du tour.
        self.intro = None
        self.requests = 0  # compteur de demandes du serveur (`note_request`) : la reprise après accord exige la même valeur
        self._cards_shown, self._access_cards, self._style_rewrote = 0, 0, False
        self._attached, self._is_replay, self._replay_marker = False, False, ""
        self._draft_confirmed = False

    # ------------------------------------------------------------ pilotage

    @property
    def busy(self) -> bool:
        return self._busy.locked() or self._starting

    @property
    def memory(self) -> Memory | None:
        """Mémoire des sujets (étape S2 : `agent.memory.set_people_search(...)` pour recall)."""
        return self._memory

    def set_briefing_reply_hook(self, hook: Callable[[str], None] | None) -> None:
        """Étape S2 (décision 9) : `hook(briefing_id)` est appelé quand l'agent EXÉCUTE un envoi ou un appel vers le
        destinataire du dossier vivant (même numéro, ou appui sur « Envoyer » dans l'appli du dossier)."""
        self._on_briefing_reply = hook

    @property
    def queue_size(self) -> int:
        """Nombre de demandes en file derrière la demande en cours (GET /api/events : "queue")."""
        return len(self._queue)

    def submit(self, text: str, attachment_ids: tuple[str, ...] | list[str] = (), source: str = "page") -> None:
        return agent_queue.submit(self, text, attachment_ids, source)

    def _drain(self, first: QueuedRequest) -> None:
        return agent_queue.drain(self, first)

    # ------------------------------------------------------------ lot 1.17 : réponses retenues

    def queued_request(self, text: str, disk_text: str, data: str = "") -> QueuedRequest:
        """Demande créée par le serveur (envoi par l'écran d'une réponse retenue acceptée). `data` : le texte retenu,
        donné au modèle comme donnée du message (jamais dans `text`, seule source d'un ordre explicite)."""
        return QueuedRequest(text, (), "page", policy.PRIORITY_NORMAL, self._clock(), disk_text, data)

    def offer_held_replies(self) -> bool:
        return agent_queue.offer_held_replies(self)

    def _system_drain(self) -> None:
        return agent_queue.system_drain(self)

    def _next_queued(self) -> QueuedRequest | None:
        return agent_queue.next_queued(self)

    def _settle_stop(self) -> None:
        return agent_queue.settle_stop(self)

    def deliver_briefing(self, active: ActiveBriefing, speech: str) -> bool:
        return agent_briefing.deliver(self, active, speech)

    def note_request(self) -> None:
        """Une demande, un STOP ou une livraison du copilote vient d'arriver (accueil v2, section 6, garde 3)."""
        self.requests += 1

    def stop(self) -> None:
        self.access.clear_replay()  # accueil v2 : plus rien à rejouer
        self._stop.set()
        self._confirm_answer = False
        self._confirm_event.set()
        self.bump_work("")

    def bump_work(self, tool: str | None = None) -> None:
        """2.15 : incrémente la révision d'activité et réveille `/api/wait` sans attendre la fin du sondage long."""
        if tool is not None:
            self._work_tool = tool
        self._work_rev += 1
        poke = getattr(self.waker, "poke", None)
        if callable(poke):
            poke()

    def work_state(self) -> dict:
        """2.15 : instantané léger d'activité pour l'overlay et la barre d'état Android."""
        busy = bool(self.busy)
        return {"rev": self._work_rev, "busy": busy, "awaiting": bool(self.awaiting_confirmation),
                "tool": self._work_tool if busy else ""}

    def _emit_tracked(self, kind: str, data: dict) -> None:
        self._raw_emit(kind, data)
        if kind == "step":
            self.bump_work(str((data or {}).get("tool") or ""))
        elif kind in ("user", "confirm", "idle"):
            self.bump_work("")

    def answer_confirmation(self, confirm_id: int, accepted: bool) -> bool:
        return agent_cards.answer_confirmation(self, confirm_id, accepted)

    @property
    def confirm_id(self) -> int:
        """Numéro de la dernière carte d'accord émise."""
        return self._confirm_id

    def reset(self) -> None:
        """« Nouvelle conversation » : sujets ouverts mis de côté, historique vidé (si libre), résumés gardés."""
        self._briefing = None  # le contexte d'un dossier s'efface toujours, même si l'agent est occupé
        self._continuation = None
        self.access.clear_replay()  # accueil v2 : « Nouvelle conversation » annule toute reprise
        self.requests += 1  # 1.61 : idem pendant l'ouverture d'une page
        busy = self.busy
        if not busy:
            self._history = []
        if self._memory is not None:
            self._memory.reset(clear_history=not busy)
        own_requests.forget(self)

    @staticmethod
    def _without_old_images(history: list[dict]) -> list[dict]:
        """Copie de l'historique où les images des anciens messages sont remplacées par une note (économie de jetons)."""
        def clean(message: dict) -> dict:
            content = message.get("content")
            if message.get("role") != "user" or not isinstance(content, list):
                return message
            parts = [{"type": "text", "text": IMAGE_REMOVED_NOTE} if part.get("type") == "image_url" else part
                     for part in content]
            return {**message, "content": parts}
        return [clean(message) for message in history]

    def handle(self, text: str, attachment_ids: tuple[str, ...] | list[str] = (), source: str = "page",
               disk_text: str = "", data: str = "") -> None:
        """Traite une demande de l'utilisateur. Appelée dans un fil dédié. `disk_text` : texte écrit au journal et à la
        mémoire à la place de la demande (demande créée par le serveur, qui contient une réponse dictée). `data` (1.76) :
        texte exact à taper, ajouté au message en bloc de données ; jamais écrit sur disque, jamais la demande.
        Dans le fil de la file (`_drain`, `_system_drain`), « idle » est émis par `_next_queued`, état à jour."""
        acquired = self._busy.acquire(blocking=False)  # `_starting` : remis à faux par le fil de la file
        if not acquired:
            self._emit("error", {"text": "Je termine d'abord la demande en cours."})
            return
        self.bump_work("")
        self._turn += 1
        started = time.perf_counter()
        self._trace = trace.TurnTrace()
        # `_stop` / `_abandon` ne sont PAS remis à zéro ici : un ordre d'arrêt arrivé avant ce départ vaut pour cette
        # demande. Ils le sont hors demande, sous `_state_lock` (`_settle_stop`).
        self._retried_turn = False
        self._claim_retried = False
        self._request_text = text  # seule source valable d'un ordre explicite : jamais l'écran (« oui » : rien d'hérité)
        self._draft_confirmed = _is_draft_confirmation(text, self._history)
        agent_intro.begin_turn(self, text, bool(attachment_ids))  # accueil v2 : signaux du tour, reprise reconnue
        self._from_user = not disk_text  # lot L4 : une demande créée par le serveur n'écrit aucune note
        self._last_typed_clear = False
        self._last_typed = ""  # le résumé d'une carte ne cite que ce qui a été écrit pendant CETTE demande
        try:
            self._begin_turn(text, source)
            found = []
            for attachment_id in attachment_ids:
                try:
                    found = [*found, attachments.load(attachment_id)]
                except attachments.UnknownAttachment:
                    log.warning("pièce jointe introuvable : %s", attachment_id)
            content = attachments.to_content_parts(text, found)
            if data:
                content = agent_queue.with_data(content, data)
            user = {"role": "user", "content": content, "_turn": self._exchange,
                    **({"_files": [item.name for item in found]} if found else {}),
                    **({agent_provenance.TIERS: True} if found else {}),   # 1.76 : dès sa création
                    **({"_disk_text": disk_text or text} if data else {})}   # le texte retenu n'est jamais écrit
            self._read_data = self._read_data or bool(found)  # lot L4 : une pièce jointe est un contenu lu
            self._attachment_read = bool(found)
            self._asked = disk_text or _with_markers(text, found)
            self._asked_at = self._clock()
            self._log("demande", text=self._asked)
            self._history = repair_history([*self._without_old_images(self._history), user], HISTORY_LIMIT)
            if not (agent_self.intercept(self) or agent_drive.intercept(self)):  # le code répond lui-même, sans le modèle
                self._run()
        except llm.LLMError as error:
            self._fail(str(error))
        except Exception:  # dernier rempart : ne jamais laisser le fil mourir en silence
            log.exception("échec de la demande")
            self._fail("Erreur interne de Clovis. Détail dans le journal.")
        finally:
            try:  # 1.28 : une ligne de durées par tour, jamais de texte
                trace.log.info(self._trace.line(trace.safe_turn_id(getattr(self, "_exchange", "")),
                                                trace.ms_since(started)))
            except Exception as error:
                log.warning("trace : %s", type(error).__name__)
            own_requests.record(self, text)  # 1.31 : texte brut d'une demande de l'utilisateur, jamais `disk_text`
            self._finish_turn()
            agent_queue.end_turn_extras(self)
            with self._state_lock:
                self._settle_stop()
            self._busy.release()
            self.bump_work("")
            if not getattr(self._thread_state, "in_queue", False):
                self._emit("idle", {})

    # ------------------------------------------------------------ tour : début, fin, journal

    def _new_exchange_id(self) -> str:
        """Id d'échange "<boot>-<n>" (journal, étiquette `_turn`) ; distinct de `_turn` (cartes du copilote)."""
        if self._memory is not None:
            return self._memory.next_turn_id()
        self._exchanges += 1
        return "%s-%d" % (self._boot, self._exchanges)

    def _begin_turn(self, text: str, source: str) -> None:
        self._exchange = self._new_exchange_id()
        self._source = source if source in SOURCES else "page"
        self._asked, self._gestures, self._records, self._said, self._asks = text, (), (), "", False
        self._third_party, self._carried, self._notes_read = False, False, False
        self._browser_read = False   # 1.90 : page web lue
        self._screen_read, self._attachment_read, self._recalled = False, False, False   # 1.76 : porte de provenance
        self._read_senders, self._typed_in, self._memory_tiers = frozenset(), "", False
        self._read_data, self._notes_wrote, self._note_outcome = False, False, ""
        self._drive_in_history = any(m.get("_drive") for m in self._history)   # la réponse d'un tour « Drive » reste
        self._reminder_said = 0
        agent_briefing.drop_dead(self)
        self._apply_removals()
        # Un tour encore dans l'historique a cité un tiers : ce tour peut le transférer sans relire l'écran.
        self._quoted = tuple(_text_of(m.get("content")) for m in self._history if isinstance(m.get("_disk_text"), str))
        resumed = agent_loop.take_continuation(self, text)
        self._continues = resumed.turn if resumed else ""
        klass, start = (resumed.klass, resumed.start) if resumed else policy.budget_class(text)
        self._budget = self._new_budget(klass, start)

    def _briefing_alive(self) -> bool:
        active = self._briefing
        return active is not None and self._clock() - active.delivered_at < BRIEFING_CONTEXT_S

    def _apply_removals(self) -> None:
        """Retire de l'historique les tours des sujets fermés par le gardien (sauf le dossier copilote vivant)."""
        if self._memory is None:
            return
        self._memory.housekeeping()
        active = self._briefing
        alive = self._briefing_alive()
        applicable = self._memory.pending_removals() - ({active.exchange_id} if alive and active else set())
        if applicable:
            self._history = [m for m in self._history if m.get("_turn") not in applicable]
        self._memory.ack_removals(applicable)

    def _new_budget(self, klass: str, start: int) -> TurnBudget:
        return agent_loop.new_budget(self, klass, start)

    def _finish_turn(self) -> None:
        """Compactage du tour (réponse + note des gestes), puis mémoire et gardien ; jamais d'exception."""
        try:
            text = self._said or INTERRUPTED
            note = gestures_note(self._gestures)
            self._history = compact_turn(self._history, self._exchange, text, note,
                                         self._reply_marked(text) or self._notes_read)
            if agent_drive.marked(self):   # 1.54 : la réponse garde un drapeau privé tant qu'elle est dans l'historique
                self._history = agent_drive.flag_history(self._history, self._exchange)
            if agent_provenance.exposed(self):   # 1.76 : lecture directe ou dossier : demande et réponse marquées
                self._history = agent_provenance.flag_history(self._history, self._exchange)
            if self._notes_wrote:  # lot L4 : la demande dictée garde son texte en mémoire vive, un marqueur sur disque
                self._history = [{**m, "_disk_text": self._asked}
                                 if m.get("_turn") == self._exchange and m.get("role") == "user" else m
                                 for m in self._history]
            if self._memory is not None:
                self._memory.end_turn(self._history, Exchange(self._exchange, self._source, self._clock(), self._asked,
                                                              self._reply_for_disk(text), self._asks, note,
                                                              self._continues, agent_provenance.exposed(self)))
        except Exception as error:  # la fin de tour ne doit jamais empêcher de libérer l'agent
            log.error("fin de tour en échec (%s)", type(error).__name__)
            exchange = self._exchange   # les messages bruts du tour (résultats d'outil, Drive compris) ne survivent pas
            self._history = [m for m in self._history if m.get("_turn") != exchange or m.get("role") == "user"]
        agent_intro.after_turn(self)  # accueil v2 : au plus une carte de présentation (jamais d'exception)

    def _log(self, kind: str, **fields: object) -> None:
        if self._journal is not None:
            self._journal.write(kind, {"turn": self._exchange, **fields}, src=self._source)

    def _mask_request(self, marker: str) -> None:
        """Lot L4 : la demande de ce tour a écrit une note ; sur disque (journal déjà écrit, mémoire, gardien), elle
        devient `marker`. La demande en mémoire vive (`_request_text`) ne change pas."""
        self._asked, self._notes_wrote = marker, True
        if self._journal is not None:
            self._journal.mask_turn("demande", self._exchange, marker, (self._asked_at,))

    def _texts_marked(self) -> bool:
        """Vrai si un texte tapé, envoyé ou copié peut venir d'un tiers : ce tour en a lu, ou un tour encore dans
        l'historique en a cité (« transfère-le à Sam » sans relire l'écran)."""
        return self._third_party or bool(self._quoted)

    def _reply_marked(self, text: str) -> bool:
        """Vrai si la réponse peut citer un tiers : ce tour en a lu, ou un tour cité est encore dans l'historique et ce
        tour a fait suivre un texte, ou sa réponse en reprend une suite de mots. Une réponse sans rapport reste lisible."""
        return self._third_party or (bool(self._quoted) and (self._carried or repeats_quote(text, self._quoted)))

    def _reply_for_disk(self, text: str) -> str:
        """Réponse telle qu'écrite au journal et à la mémoire : un marqueur si elle peut citer des messages de tiers."""
        if self._reply_marked(text):
            return third_party_reply(text)
        if self._reminder_said:   # lot S1 : un rappel dit en tête ; jamais son texte sur disque
            return agent_reminders.reply_mark(text)
        return notes.reply_for_disk(text) if self._notes_read else text   # lot L4 : jamais le contenu d'une note

    def _text_for_disk(self, text: str) -> str:
        """Texte tapé, envoyé ou copié, tel qu'écrit au journal : un marqueur s'il peut venir d'un tiers."""
        return third_party_text(text) if self._texts_marked() else text

    def _args_for_disk(self, name: str, args: dict) -> dict:
        if name == policy.ESTIMATE_TOOL:
            return agent_budget.disk_args(args)   # l'entier validé ou « invalide », jamais la valeur brute
        if name == notes.TOOL_NAME:
            return notes.public_args(args)   # l'action seulement, jamais un nom ni un contenu
        if name == agent_style.TOOL_NAME:
            return agent_style.public_args(args)   # 1.35 : idem
        if name in ("media", "place"):
            return agent_media.disk_args(name, args)   # 1.52 : l'action ou le mode seulement, jamais une recherche ni un lieu
        if name == "device":
            args = agent_media.disk_args(name, args)   # 1.52 : jamais l'étiquette d'un minuteur ou d'une alarme
        if name in UNLOGGED_TEXT_TOOLS:
            return {**{k: v for k, v in args.items() if k != "order_quote"}, "text": UNLOGGED_TEXT}
        if name in TEXT_ARG_TOOLS and isinstance(args.get("text"), str) and self._texts_marked():
            return {**args, "text": third_party_text(args["text"])}
        return args

    def _say(self, text: str, expects: bool, quiet: bool = False) -> None:
        """Réponse finale (ou d'arrêt) du tour : nettoyée de toute note interne, puis émise, journalisée, retenue.
        `quiet` (1.66) : réponse écrite dans le fil seulement, ni lue ni suivie d'une écoute."""
        text = clean_reply(text)
        self._emit("reply", {"text": text, "expects_answer": expects, **({"quiet": True} if quiet else {})})
        self._said, self._asks = text, expects_answer(text)
        self._log("reponse", text=self._reply_for_disk(text), expects_answer=expects)

    def _fail(self, text: str) -> None:
        self._emit("error", {"text": text})
        self._said, self._asks = text, False
        self._log("erreur", text=text)

    # ------------------------------------------------------------ boucle

    def _tools(self) -> list[dict]:
        return agent_loop.tools(self)

    def _run(self) -> None:
        return agent_loop.run(self)

    # ------------------------------------------------------------ budget d'actions et anti-boucle (§7)

    def _budget_line(self, reason: str) -> None:
        return agent_loop.budget_line(self, reason)

    def _confirm(self, reason: str, summary: str, disk_summary: str | None = None) -> str | None:
        return agent_cards.confirm(self, reason, summary, disk_summary)

    def _gate(self, reason: str | None, summary: str, tool: str, package: str | None,
              label: str | None, args: dict, screen_text: str | None = None,
              disk_summary: str | None = None) -> str | None:
        return agent_cards.gate(self, reason, summary, tool, package, label, args, screen_text, disk_summary)

    def _wait_timeout(self) -> float:
        """Délai d'une carte sans réponse : réglage `wait_timeout_s`, jamais au-delà de CONFIRM_TIMEOUT_S."""
        return min(CONFIRM_TIMEOUT_S, policy.setting(self._get_config(), "wait_timeout_s"))

    def _follow_up_mode(self) -> str:
        """Mode d'écoute de suite courant, relu dans la configuration à chaque réponse."""
        return policy.follow_up_mode(self._get_config().get("follow_up_mode"))

    def _home_country(self) -> str:
        """Indicatif du pays de l'utilisateur (réglage `home_country`), relu dans la configuration à chaque geste."""
        return policy.setting(self._get_config(), "home_country")

    def _confirm_mode(self) -> str:
        """Mode de cartes d'accord courant, relu dans la configuration à chaque geste."""
        return policy.confirm_mode(self._get_config().get("confirm_mode"))

    @property
    def awaiting_confirmation(self) -> bool:
        """Vrai pendant qu'une carte d'accord attend la réponse de l'utilisateur."""
        return self._awaiting_confirmation

    def answer_pending(self, accepted: bool) -> bool:
        """Répond à la carte d'accord en attente (réponse donnée à la voix ou au clavier)."""
        return self.answer_confirmation(self._confirm_id, accepted)
