"""Écoute muette (1.36) : séances en mémoire vive et bureau (start, text, ping, stop, abort, result, decide, notes).

Le texte d'une tranche vit ici, masqué à l'arrivée, le temps de la séance ; il est vidé dès l'analyse finie (réussie
ou non) et perdu au redémarrage du serveur. N'importe que `policy`, `privacy`, `providers`, `llm`, `listen_analysis`,
`listen_notes` : jamais `journal`, `memory`, `people`, `agent` ni `copilot_analysis` (test_listen_isolation).
Journaux : nombres, types et causes seulement, jamais un mot entendu, ni le message d'erreur du fournisseur.
Chaque méthode publique rend `(statut HTTP, charge utile)`.
"""
from __future__ import annotations

import logging
import math
import secrets
import threading
import time
from typing import Protocol
from dataclasses import dataclass, field
from typing import Callable

from . import listen_analysis as analysis
from .i18n import lang_of
from . import listen_notes, llm, llm_failover, own_line, policy, providers

log = logging.getLogger("clovis.listen")

HEARINGS = ("both", "self_likely", "self_only")
CALL_SOURCES = ("appel_mixte", "appel_vous")
MAX_TEXT_CHARS = 4000
BUFFER_CHARS = 200_000
IDLE_EXPIRY_S = 120
RESULT_LIFE_S = 24 * 3600
MAX_HELD = 20
MAX_MARGIN_S = 60
SWEEP_S = 15.0
MIN_WORDS, MIN_SECONDS = 30, 60
CALL_MIN_WORDS, CALL_MIN_SECONDS = 6, 10   # 1.46 : dès qu'une tranche d'appel a été reçue ; la pièce garde 30 et 60
CALL_NOTE = "Je n'ai entendu que ta voix pendant l'appel."
MSG_SHORT = "Conversation trop courte : rien à proposer."
MSG_SHORT_CALL = "Appel trop court : rien à proposer."
MSG_NOTHING = "Rien à proposer."
MSG_FAILED = "Analyse en échec : rien n'a été gardé."
MSG_NO_KEY = "Aucune clé pour %s : ajoutez-la dans Réglages → Modèle, ou choisissez un autre modèle pour l'écoute."
# Champ `code` du résultat : vide s'il y a au moins une proposition, sinon la cause fixe du résultat vide.
CODE_SHORT, CODE_NOTHING, CODE_FAILED, CODE_NO_KEY = "trop_court", "rien", "echec", "sans_cle"
NOTICE_LATE = "Délai déjà passé."   # rappel « in_minutes » accepté trop tard : aucune action, cette phrase fixe
NOTICE_PAST = "Rendez-vous déjà passé."   # agenda accepté après son heure : rien n'est créé, cette phrase fixe
UNDO_S = 60                               # 1.48 L5 : une action d'office s'annule pendant 60 secondes
AUTO_KINDS = ("note", "liste", "rappel", "agenda")   # envoyer, payer, supprimer, mail : jamais d'office
OWN_TITLE_CHARS = 120                     # 1.69 A1 : titre d'une ligne du fil, tel que la carte le montre, coupé net
UNDONE_LINE, ALL_UNDONE_LINE, PARTLY_UNDONE_LINE = "Annulé.", "Tout est annulé.", "Annulation incomplète."
Reply = tuple[int, dict]


class Agenda(Protocol):
    """Port vers l'agenda Google (posé par le serveur) : l'écoute n'importe ni `gcal` ni `google_auth`."""

    def connected(self) -> bool: ...
    def create(self, title: str, start: str, minutes: int) -> dict: ...
    def delete(self, event_id: str) -> bool: ...


@dataclass
class ListenSession:
    id: str
    started: float
    last_seen: float
    segments: list = field(default_factory=list)       # (t_ms, source, texte masqué)
    last_seq: dict = field(default_factory=dict)
    slices: dict = field(default_factory=dict)         # tranches reçues par étiquette, même entièrement masquées
    chars: int = 0
    dropped: int = 0
    masks: int = 0
    not_kept: int = 0
    cancelled: bool = False
    opened_wall: float = 0.0                           # heure murale à l'ouverture : sert au reste d'un minuteur
    quote_ms: tuple = ()                               # par proposition : t_ms de la tranche qui porte sa citation


@dataclass
class Held:
    """Résultat gardé jusqu'à décision ou 24 h : résumé et propositions validées, jamais le texte entendu."""
    created: float
    payload: dict | None = None
    decided: set = field(default_factory=set)
    session: ListenSession | None = None
    total: int = 0            # propositions du résultat (le texte, lui, est effacé à la dernière décision)
    cleared: bool = False
    read: bool = False        # résultat déjà rendu une fois : la ligne de journal ne s'écrit qu'une fois
    undo: dict = field(default_factory=dict)   # 1.48 : index -> action d'office (type, ids, heure, annulée) : jamais un texte


def _int(value: object, low: int = 0) -> bool:
    return type(value) is int and value >= low


class ListenDesk:
    def __init__(self, get_config: Callable[[], dict], notes: listen_notes.ListenNotes | None = None,
                 emit: Callable[[str, dict], object] | None = None, context: Callable[[], str] | None = None,
                 clock: Callable[[], float] = time.monotonic, run: Callable[[Callable], object] | None = None,
                 sweep_s: float = SWEEP_S, wall: Callable[[], float] = time.time, agenda: Agenda | None = None,
                 undo_job: Callable[[str], object] | None = None):
        self._agenda = agenda          # 1.48 : agenda Google (None : repli par une carte, `Intent.ACTION_INSERT` côté app)
        self._undo_job = undo_job      # 1.48 : tâche `listen_undo` de la boîte d'envoi (minuteur, alarme)
        self._config, self._notes = get_config, notes or listen_notes.ListenNotes()
        self._emit, self._context, self._clock = emit, context, clock
        self._wall = wall   # heure murale : l'horloge monotone peut s'arrêter quand le téléphone dort
        self._run = run or (lambda job: threading.Thread(target=job, daemon=True, name="clovis-listen").start())
        self._cond = threading.Condition()
        self._open: ListenSession | None = None
        self._held: dict[str, Held] = {}
        self._sweep_s, self._stop, self._timer = sweep_s, threading.Event(), None

    # ------------------------------------------------------------ utilitaires
    def _settings(self) -> dict:
        try:
            config = self._config()
        except Exception as error:   # configuration illisible : réglages par défaut (écoute coupée)
            log.warning("écoute : configuration illisible (%s)", type(error).__name__)
            config = {}
        return config if isinstance(config, dict) else {}

    def _say(self, session: str, state: str, count: int = 0) -> None:
        if self._emit:
            self._emit("listen", {"session": session, "state": state, "count": count})

    def _sweep_locked(self) -> None:
        """Séance muette depuis 120 s : effacée sans analyse. Au-delà de la durée maximale (+ 60 s) : close comme par
        `stop`. Résultats de plus de 24 h : oubliés."""
        now, session = self._clock(), self._open
        if session and now - session.last_seen > IDLE_EXPIRY_S:
            session.segments.clear()
            self._open = None
            log.info("écoute : séance expirée, effacée sans analyse")
            self._say(session.id, "cancelled")
        elif session and now - session.started > policy.setting(self._settings(), "mute_listen_max_min") * 60 + MAX_MARGIN_S:
            self._close_locked(session, "duree")
        for key in [k for k, v in self._held.items() if now - v.created > RESULT_LIFE_S]:
            self._discard_locked(key)

    def _discard_locked(self, key: str) -> None:
        held = self._held.pop(key, None)
        if held and held.session and held.payload is None:
            held.session.cancelled = True   # analyse en cours : rien ne sera gardé ni rendu

    def _close_locked(self, session: ListenSession, reason: str) -> None:
        """Ferme la séance et lance l'analyse de ce qui a été entendu (stop, ou durée maximale)."""
        self._open = None
        while len(self._held) >= MAX_HELD:
            self._discard_locked(next(iter(self._held)))
        self._held[session.id] = Held(self._clock(), session=session)
        log.info("écoute : arrêt (%s), %d segments, tranches %s", reason, len(session.segments), dict(session.slices))
        self._say(session.id, "closing", len(session.segments))
        self._run(lambda: self._finish(session))
        self._ensure_timer_locked()

    def _ensure_timer_locked(self) -> None:
        """Minuteur démon : balaie séances et résultats expirés sans attendre une requête ; s'arrête seul à vide."""
        if self._sweep_s <= 0 or self._timer is not None or self._stop.is_set():
            return
        self._timer = threading.Thread(target=self._sweep_loop, daemon=True, name="clovis-listen-sweep")
        self._timer.start()

    def _sweep_loop(self) -> None:
        while not self._stop.wait(self._sweep_s):
            with self._cond:
                self._sweep_locked()
                if not self._open and not self._held:
                    self._timer = None
                    return

    def close(self) -> None:
        """Arrête le minuteur (arrêt du serveur, fin des tests). Les séances en mémoire restent telles quelles."""
        self._stop.set()
        timer = self._timer
        if timer is not None and timer is not threading.current_thread():
            timer.join(2.0)

    def _live(self, body: dict) -> tuple[ListenSession | None, Reply | None]:
        self._sweep_locked()
        key = body.get("session")
        if not isinstance(key, str):
            return None, (400, {"error": "session invalide"})
        if self._open and self._open.id == key:
            return self._open, None
        return None, ((409, {"error": "fermee"}) if key in self._held else (404, {"error": "inconnue"}))

    def _off(self, config: dict) -> Reply | None:
        """Réglage coupé en cours de séance : la séance est abandonnée comme par `abort`."""
        if policy.setting(config, "mute_listen") == "on":
            return None
        self.abort()
        return 403, {"error": "ecoute_coupee"}

    @staticmethod
    def _refused(reply: Reply) -> Reply:
        """Tranche refusée : le statut et la cause FIXE choisie par le code, jamais une valeur reçue."""
        log.info("écoute : tranche refusée (%d, %s)", reply[0], reply[1]["error"])
        return reply

    # ------------------------------------------------------------ séance
    def state(self) -> Reply:
        config = self._settings()
        with self._cond:
            self._sweep_locked()
            current = self._open.id if self._open else ""
        return 200, {
            "enabled": policy.setting(config, "mute_listen") == "on", "session": current,
            "apps": policy.setting(config, "mute_listen_apps"), "start": policy.setting(config, "mute_listen_start"),
            "beep": policy.setting(config, "mute_listen_beep") == "on",
            "auto": policy.setting(config, "mute_listen_auto") == "on",
            "llm_provider": policy.setting(config, "mute_listen_llm_provider"),
            "llm_model": policy.setting(config, "mute_listen_llm_model"),
            "keep": policy.setting(config, "mute_listen_keep"),
            "max_min": policy.setting(config, "mute_listen_max_min"),
            "silence_min": policy.setting(config, "mute_listen_silence_min")}

    def start(self) -> Reply:
        if policy.setting(self._settings(), "mute_listen") != "on":
            return 403, {"error": "ecoute_coupee"}
        with self._cond:
            self._sweep_locked()
            if self._open:
                return 409, {"error": "deja"}
            now = self._clock()
            self._open = ListenSession(secrets.token_hex(8), now, now, opened_wall=self._wall())
            key = self._open.id
            self._ensure_timer_locked()
        log.info("écoute : séance ouverte")
        self._say(key, "open")
        return 200, {"session": key}

    def ping(self, body: dict) -> Reply:
        off = self._off(self._settings())
        if off:
            return off
        with self._cond:
            session, error = self._live(body)
            if error:
                return error
            session.last_seen = self._clock()
        return 200, {"ok": True}

    def text(self, body: dict) -> Reply:
        seq, t_ms, source, text = body.get("seq"), body.get("t_ms"), body.get("source"), body.get("text")
        hearing = body.get("hearing")
        off = self._off(self._settings())
        if off:
            return self._refused(off)
        if source not in analysis.SOURCES or not _int(seq) or not _int(t_ms):
            return self._refused((400, {"error": "tranche invalide"}))
        if not isinstance(text, str) or not text.strip() or len(text) > MAX_TEXT_CHARS:
            return self._refused((400, {"error": "texte invalide"}))
        if source in CALL_SOURCES and hearing not in HEARINGS:
            return self._refused((400, {"error": "hearing invalide"}))
        if (source == "appel_mixte" and hearing != "both") or (source == "appel_vous" and hearing == "both"):
            return self._refused((400, {"error": "hearing incoherent"}))
        with self._cond:
            session, error = self._live(body)
            if error and error[0] == 409:
                log.info("écoute : tranche après l'arrêt (%s, n° %d)", source, seq)
                return error
            if error:
                return self._refused(error)
            session.last_seen = self._clock()
            if seq <= session.last_seq.get(source, -1):
                log.info("écoute : tranche en double (%s, n° %d)", source, seq)
                return 200, {"ok": True, "duplicate": True}
            session.last_seq[source] = seq
            session.slices[source] = session.slices.get(source, 0) + 1
            masked = analysis.mask_sentences(text)
            session.dropped, session.masks = session.dropped + masked.dropped, session.masks + masked.masks
            if masked.text and session.chars + len(masked.text) > BUFFER_CHARS:
                session.not_kept += 1
            elif masked.text:
                session.segments.append((t_ms, source, masked.text))
                session.chars += len(masked.text)
        log.info("écoute : tranche %s, %d caractères, %d phrases retirées", source, len(text), masked.dropped)
        return 200, {"ok": True}

    def abort(self) -> Reply:
        with self._cond:
            session, self._open = self._open, None
            if session:
                session.segments.clear()
            running = [k for k, v in self._held.items() if v.payload is None]
            for key in running:   # analyse déjà lancée : l'utilisateur a annulé, rien n'est gardé ni rendu
                self._discard_locked(key)
        if session:
            log.info("écoute : séance interrompue, effacée sans analyse")
            self._say(session.id, "cancelled")
        for key in running:
            log.info("écoute : analyse en cours annulée")
            self._say(key, "cancelled")
        return 200, {"aborted": (1 if session else 0) + len(running)}

    def stop(self, body: dict) -> Reply:
        with self._cond:
            session, error = self._live(body)
            if error:
                return (202, {"state": "closing"}) if error[0] == 409 else error
            self._close_locked(session, "stop")
        return 202, {"state": "closing"}

    # ------------------------------------------------------------ analyse
    def _finish(self, session: ListenSession) -> None:
        try:
            payload = self._analyze(session)
        except Exception as error:   # dernier rempart : la séance est vidée quoi qu'il arrive
            log.error("écoute : analyse en échec (%s)", type(error).__name__)
            payload = self._payload(session, message=MSG_FAILED, code=CODE_FAILED)
        session.segments.clear()
        with self._cond:
            held = self._held.get(session.id)
            if session.cancelled or held is None:
                self._cond.notify_all()
                return
            held.payload, held.total = payload, len(payload["proposals"])
            self._cond.notify_all()
        log.info("écoute : résultat prêt (%d propositions)", len(payload["proposals"]))
        self._say(session.id, "done", len(payload["proposals"]))

    def _payload(self, session: ListenSession, summary: str = "", message: str = "",
                 verdict: analysis.Verdict | None = None, code: str = "") -> dict:
        calls = [n for source, n in session.slices.items() if source in CALL_SOURCES and n]
        only_you = bool(calls) and not session.slices.get("appel_mixte")
        auto = self._auto_allowed(session)
        proposals = [{"index": i, **p, "auto": self._is_auto(p, auto)}
                     for i, p in enumerate(verdict.proposals)] if verdict else []
        return {"session": session.id, "state": "done", "summary": summary, "message": message, "code": code,
                "proposals": proposals, "call_note": CALL_NOTE if only_you else "",
                "not_kept": session.not_kept, "dropped_sentences": session.dropped, "masked_values": session.masks,
                "dated_reminders": verdict.dated_reminders if verdict else 0,
                "masked_in_proposals": bool(verdict and verdict.masked_in_proposals)}

    def _auto_allowed(self, session: ListenSession) -> bool:
        """1.48 L5 : d'office seulement si `listen_auto_actions` = safe ET la séance a une tranche d'appel et AUCUNE
        tranche `appel_vous` (donc `hearing = both`, haut-parleur)."""
        if policy.setting(self._settings(), "listen_auto_actions") != "safe":
            return False
        return any(session.slices.get(s) for s in CALL_SOURCES) and not session.slices.get("appel_vous")

    def _is_auto(self, proposal: dict, allowed: bool) -> bool:
        if not allowed or proposal["kind"] not in AUTO_KINDS:
            return False
        return proposal["kind"] != "agenda" or self._google_on()

    def is_open(self) -> bool:
        """1.62 C2 (d) : une séance d'écoute muette est ouverte (l'agent ne passe alors jamais à l'écran)."""
        with self._cond:
            return self._open is not None

    def _google_on(self) -> bool:
        """Google relié ET portée `calendar` accordée (1.62 C4) ; sinon l'action est rendue à l'app (fiche d'insertion).
        Un agenda sans `has_scope` (ancien, simulé) garde son comportement d'avant."""
        try:
            if self._agenda is None or not self._agenda.connected():
                return False
            has_scope = getattr(self._agenda, "has_scope", None)
            return bool(has_scope("calendar")) if callable(has_scope) else True
        except Exception:   # un agenda illisible : pas d'agenda d'office
            return False

    def _too_short(self, session: ListenSession) -> dict | None:
        """Résultat « trop court », ou None. Seuils : 6 mots et 10 s dès qu'une tranche d'appel a été reçue (même
        entièrement masquée) ; sinon 30 mots et 60 s (pièce)."""
        in_call = any(session.slices.get(source) for source in CALL_SOURCES)
        min_words, min_seconds = (CALL_MIN_WORDS, CALL_MIN_SECONDS) if in_call else (MIN_WORDS, MIN_SECONDS)
        words = sum(analysis.word_count(text) for _, _, text in session.segments)
        seconds = self._clock() - session.started
        if words >= min_words and seconds >= min_seconds:
            return None
        log.info("écoute : analyse non lancée (trop court : %d mots, %d s ; seuils %d mots, %d s)",
                 words, int(seconds), min_words, min_seconds)
        return self._payload(session, message=MSG_SHORT_CALL if in_call else MSG_SHORT, code=CODE_SHORT)

    def _analyze(self, session: ListenSession) -> dict:
        config = self._settings()
        if session.cancelled:
            return self._payload(session, message=MSG_FAILED, code=CODE_FAILED)
        if policy.setting(config, "mute_listen") != "on":   # réglage éteint avant l'arrêt : rien ne part au modèle
            log.info("écoute : analyse non lancée (écoute coupée)")
            return self._payload(session, message=MSG_FAILED, code=CODE_FAILED)
        short = self._too_short(session)
        if short:
            return short
        provider = policy.setting(config, "mute_listen_llm_provider")
        spec = providers.get(provider)
        chosen = llm_failover.chosen_config(   # 1.62 (B9) : secours seulement si ce fournisseur est le principal
            config, provider, policy.setting(config, "mute_listen_llm_model") or spec.default_model)
        if not llm.key_of(chosen):
            log.info("écoute : analyse non lancée (aucune clé)")
            return self._payload(session, message=MSG_NO_KEY % spec.label, code=CODE_NO_KEY)
        messages = analysis.build_messages(session.segments, self._context() if self._context else "",
                                           secrets.token_hex(4), language=lang_of(config),
                                           minutes=max(1, round((self._clock() - session.started) / 60)))
        launched = self._clock()
        log.info("écoute : analyse lancée (%d segments, %d caractères)", len(session.segments), session.chars)
        try:
            raw = llm.chat_json_config(chosen, messages, max_tokens=900)
        except Exception as error:   # jamais le message : le fournisseur y met le début de son corps d'erreur
            code = getattr(error, "code", None)
            log.error("écoute : appel au modèle en échec (%s%s)", type(error).__name__,
                      ", HTTP %d" % code if type(code) is int else "")
            return self._payload(session, message=MSG_FAILED, code=CODE_FAILED)
        verdict = analysis.validate(raw, analysis.transcript_of(session.segments), session.segments)
        if verdict is None:
            log.warning("écoute : réponse du modèle refusée (format)")
            return self._payload(session, message=MSG_FAILED, code=CODE_FAILED)
        log.info("écoute : analyse finie en %d ms (%d candidates, %d gardées)",
                 round((self._clock() - launched) * 1000), verdict.seen, len(verdict.proposals))
        if verdict.rejected:   # 1.47 : pourquoi (codes fixes et nombres, jamais un mot entendu)
            log.info("écoute : candidates écartées (%s)", ", ".join(
                "%s %d" % (code, verdict.rejected.count(code)) for code in sorted(set(verdict.rejected))))
        if policy.setting(config, "mute_listen_keep") == "resume_7j" and verdict.summary:
            with self._cond:
                if not session.cancelled:
                    self._keep_summary(verdict.summary, session.id)
        session.quote_ms = verdict.quote_ms   # des nombres : gardés après l'effacement du texte
        empty = not verdict.proposals   # analyse réussie sans proposition : dit en clair, avec son code
        return self._payload(session, summary=verdict.summary, verdict=verdict,
                             message=MSG_NOTHING if empty else "", code=CODE_NOTHING if empty else "")

    def _keep_summary(self, summary: str, session: str = "") -> None:
        try:
            self._notes.add_summary(summary, session)
        except OSError as error:
            log.warning("écoute : résumé non gardé (%s)", type(error).__name__)

    # ------------------------------------------------------------ résultat et décision
    def result(self, query: dict, wait_s: float = 0.0) -> Reply:
        key = query.get("session")
        deadline = self._clock() + wait_s
        with self._cond:
            while True:
                self._sweep_locked()
                held = self._held.get(key) if isinstance(key, str) else None
                if held is None:
                    if self._open and self._open.id == key:
                        return 202, {"state": "open"}
                    return 404, {"error": "inconnue"}
                if held.payload is not None:
                    if not held.read:
                        held.read = True
                        log.info("écoute : résultat lu par l'app")
                    return 200, held.payload
                remaining = deadline - self._clock()
                if remaining <= 0:
                    return 202, {"state": "closing"}
                self._cond.wait(min(remaining, 1.0))

    def decide(self, body: dict) -> Reply:
        key, index, accepted = body.get("session"), body.get("index"), body.get("accepted")
        auto = body.get("auto", False)
        if not isinstance(key, str) or not isinstance(accepted, bool) or not isinstance(auto, bool):
            return 400, {"error": "décision invalide"}
        with self._cond:
            self._sweep_locked()
            held = self._held.get(key)
            if held is None or held.payload is None:
                return 404, {"error": "inconnue"}
            proposals = held.payload["proposals"]
            if not _int(index) or index >= held.total:
                return 400, {"error": "index invalide"}
            if index in held.decided or held.cleared:   # effacé : tout a été décidé pendant qu'une écriture échouait
                return 409, {"error": "deja"}
            if auto and not proposals[index].get("auto"):   # 1.48 : l'office n'est permis qu'à une proposition `auto`
                return 409, {"error": "pas_d_office"}
            held.decided.add(index)
            proposal = proposals[index]
            elapsed = self._elapsed(held.session, index)
        outcome = (200, {"done": True}) if not accepted else self._accept(proposal, elapsed, key)
        with self._cond:
            if outcome[0] != 200:
                held.decided.discard(index)
            elif len(held.decided) >= held.total and not held.cleared:
                held.payload = self._cleared(held.payload)   # tout est décidé : plus de texte en mémoire
                held.cleared = True
            if outcome[0] == 200 and auto and accepted:
                held.undo[index] = self._undo_entry(proposal, outcome[1])
        if outcome[0] == 200:
            log.info("écoute : décision n° %d, %s, type %s, %d s rendues, %d s écoulées", index + 1,
                     "acceptée" if accepted else "refusée", proposal["kind"],
                     outcome[1].get("action", {}).get("seconds", 0), elapsed)
            if auto and accepted:
                log.info("écoute : action d'office n° %d, type %s", index + 1, proposal["kind"])
                self._own_auto_line(proposal, outcome[1])
                outcome = (200, {**outcome[1], "undo_until_ms": int((self._wall() + UNDO_S) * 1000)})
        return outcome

    # ------------------------------------------------------------ lignes du fil (1.69 A1, A2)
    def _own(self, text: str) -> None:
        """Une ligne « Clovis a agi de lui-même » dans le fil (bus du serveur). Jamais au journal."""
        if self._emit:
            own_line.emit(self._emit, text)

    def _own_auto_line(self, proposal: dict, result: dict) -> None:
        """Une ligne par action d'office que le SERVEUR a faite lui-même et qui a réussi, avec le titre déjà montré sur
        la carte (une ligne, 120 caractères) : note, liste, agenda (seulement si la création a rendu un identifiant).
        Minuteur et alarme sont lancés par l'app, qui écrit sa propre ligne après le lancement (source `listen_auto`)."""
        if "notice" in result:
            return
        kind = proposal["kind"]
        if kind in ("note", "liste"):
            head = "Note rangée"
        elif kind == "agenda" and "id" in result:
            head = "Rendez-vous ajouté à l'agenda"
        else:
            return
        title = " ".join(str(proposal.get("title") or "").split())[:OWN_TITLE_CHARS]
        self._own("%s : %s" % (head, title) if title else head + ".")

    # ------------------------------------------------------------ annulation d'une action d'office (1.48 L5)
    def _undo_entry(self, proposal: dict, result: dict) -> dict:
        """Ce qu'il faut pour défaire l'action : un type et des identifiants, jamais un titre ni un texte."""
        kind, action = proposal["kind"], result.get("action") or {}
        entry = {"kind": kind, "at": self._wall(), "undone": False, "id": str(result.get("id") or ""), "type": ""}
        if kind == "rappel":
            entry["type"] = action.get("type", "") if action.get("type") in ("timer", "alarm") else ""
        return entry

    def undo(self, body: dict, via: str = "bouton") -> Reply:
        """POST /api/listen/undo : 200 `{"done": true}`, 404 inconnue, 409 déjà, 410 trop tard (après 60 s).
        Par le bouton, une ligne « Annulé. » dans le fil (par la voix, `say_fixed` l'écrit déjà)."""
        key, index = body.get("session"), body.get("index")
        if not isinstance(key, str) or not _int(index):
            return 400, {"error": "annulation invalide"}
        status, payload, entry = self._undo_one(key, index)
        if status == 200:
            log.info("écoute : annulation n° %d, type %s (%s)", index + 1, entry["kind"], via)
            if via == "bouton":
                self._own(UNDONE_LINE)
        return status, payload

    def _undo_one(self, key: str, index: int) -> tuple[int, dict, dict | None]:
        """Défait une action d'office (clé et rang valides) : (statut, charge utile, entrée)."""
        with self._cond:
            held = self._held.get(key)
            entry = held.undo.get(index) if held else None
            if entry is None:
                return 404, {"error": "inconnue"}, None
            if entry["undone"]:
                return 409, {"error": "deja"}, entry
            if self._wall() - entry["at"] > UNDO_S:
                return 410, {"error": "trop_tard"}, entry
            entry["undone"] = True
        status = self._undo_effect(entry)
        if status != 200:
            with self._cond:
                entry["undone"] = False   # l'effacement a échoué : l'utilisateur peut réessayer
            return status, {"error": "ecriture" if status == 500 else "google"}, entry
        return 200, {"done": True}, entry

    def undo_session(self, key: object, via: str = "bouton") -> Reply:
        """Annule TOUTES les actions d'office vivantes (non annulées, moins de 60 s) d'une séance, et continue si l'une
        échoue. 200 `{"done", "count", "failed"}` si au moins une est défaite ; sinon le statut de la 1re erreur
        (404 s'il n'y en a aucune de vivante). Un seul journal (nombres), jamais un titre."""
        if not isinstance(key, str):
            return 400, {"error": "annulation invalide"}
        with self._cond:
            held = self._held.get(key)
            now = self._wall()
            live = sorted(index for index, entry in held.undo.items()
                          if not entry["undone"] and now - entry["at"] <= UNDO_S) if held else []
        if not live:
            return 404, {"error": "inconnue"}
        count, failed, first_error = 0, 0, None
        for index in live:
            status, payload, _ = self._undo_one(key, index)
            if status == 200:
                count += 1
            elif status in (500, 502):
                failed += 1
                first_error = first_error or (status, payload)
            else:   # 409 / 410 : défaite ou expirée entre-temps, rien à compter
                first_error = first_error or (status, payload)
        log.info("écoute : annulation de %d actions (%d en échec) (%s)", count, failed, via)
        if count == 0:
            return first_error or (404, {"error": "inconnue"})
        if via == "bouton":
            self._own(ALL_UNDONE_LINE if failed == 0 else PARTLY_UNDONE_LINE)
        return 200, {"done": True, "count": count, "failed": failed}

    def _undo_effect(self, entry: dict) -> int:
        kind = entry["kind"]
        try:
            if kind in ("note", "liste"):
                self._notes.delete(entry["id"])
            elif kind == "agenda" and entry["id"] and self._agenda is not None:
                self._agenda.delete(entry["id"])
            elif kind == "rappel" and entry["type"] and self._undo_job is not None:
                self._undo_job(entry["type"])
        except OSError as error:
            log.error("écoute : annulation non écrite (%s)", type(error).__name__)
            return 500
        except Exception as error:   # agenda : le code seulement
            log.error("écoute : annulation en échec (%s)", type(error).__name__)
            return 502
        return 200

    def undo_latest(self, via: str = "voix") -> Reply | None:
        """« annule » dit à voix haute : TOUTES les actions d'office vivantes (moins de 60 s) de la séance de l'action la
        plus récente ; None s'il n'y en a aucune."""
        with self._cond:
            now = self._wall()
            live = [(entry["at"], key) for key, held in self._held.items() for entry in held.undo.values()
                    if not entry["undone"] and now - entry["at"] <= UNDO_S]
        if not live:
            return None
        return self.undo_session(max(live)[1], via)

    @staticmethod
    def _cleared(payload: dict) -> dict:
        return {**payload, "summary": "", "message": "", "proposals": []}

    def _elapsed(self, session: ListenSession | None, index: int) -> int:
        """Secondes écoulées, à l'heure murale, depuis le début de la tranche qui porte la citation, arrondies au-dessus
        (le minuteur ne sonne jamais tard). Tranche inconnue : 0 (aucune déduction, comme avant la 1.46)."""
        t_ms = session.quote_ms[index] if session and index < len(session.quote_ms) else None
        return 0 if t_ms is None else math.ceil(self._wall() - session.opened_wall - t_ms / 1000)

    @staticmethod
    def _left(total: int, elapsed: int, label: str) -> dict:
        """Reste d'un délai annoncé, entre 0 et la durée annoncée (heure du téléphone reculée : pas plus qu'annoncé).
        Reste nul : aucune action, une phrase fixe. `minutes` (arrondi, 1 au moins) sert une app qui ne lit pas `seconds`."""
        left = min(total, max(0, total - elapsed))
        if left <= 0:
            return {"done": True, "notice": NOTICE_LATE}
        return {"action": {"type": "timer", "minutes": max(1, (left + 30) // 60), "seconds": left, "label": label}}

    def _accept_agenda(self, proposal: dict) -> Reply:
        """Agenda : événement Google si le compte est relié ; sinon une action `calendar` (carte, intent d'insertion)."""
        when, minutes = proposal["time"], proposal["minutes"]
        start = "%sT%s" % (when["date"], when["at"])
        try:
            begin = time.mktime(time.strptime(start, "%Y-%m-%dT%H:%M"))
        except (ValueError, OverflowError):
            return 400, {"error": "heure invalide"}
        if begin < self._wall() - 60:
            return 200, {"done": True, "notice": NOTICE_PAST}
        if self._google_on():
            try:
                return 200, {"done": True, **{"id": str(self._agenda.create(proposal["title"], start, minutes)["id"])}}
            except Exception as error:   # le code seulement ; l'utilisateur peut réessayer
                log.error("écoute : agenda en échec (%s)", str(getattr(error, "code", type(error).__name__)))
                return 502, {"error": "google"}
        return 200, {"action": {"type": "calendar", "title": proposal["title"], "begin_ms": int(begin * 1000),
                                "end_ms": int((begin + minutes * 60) * 1000)}}

    def _accept(self, proposal: dict, elapsed: int = 0, session: str = "") -> Reply:
        kind, title = proposal["kind"], proposal["title"]
        if kind == "agenda":
            return self._accept_agenda(proposal)
        if kind in ("note", "liste"):
            try:
                return 200, {"done": True, "id": self._notes.add(kind, title, proposal["items"], session)}
            except OSError as error:
                log.error("écoute : note non rangée (%s)", type(error).__name__)
                return 500, {"error": "ecriture"}
        if kind == "rappel":
            when = proposal["time"]
            if "in_minutes" in when:
                return 200, self._left(when["in_minutes"] * 60, elapsed, title)
            hour, minute = when["at"].split(":")
            return 200, {"action": {"type": "alarm", "hour": int(hour), "minute": int(minute), "label": title}}
        return 200, {"action": {"type": "mail", "subject": title, "body": proposal["body"]}}

    # ------------------------------------------------------------ notes rangées
    def notes(self, session: str | None = None) -> Reply:
        if session is None:
            return 200, {"notes": self._notes.list()}
        if not isinstance(session, str) or not listen_notes.SESSION_RE.fullmatch(session):
            return 400, {"error": "session invalide"}
        try:
            found = self._notes.list(session=session, strict=True)
        except OSError as error:   # le type seulement : jamais le chemin ni le message
            log.error("écoute : notes illisibles (%s)", self._why(error))
            return 503, {"error": "illisible"}
        log.info("écoute : notes relues (séance, %d entrées)", len(found))
        return 200, {"notes": found, "keep": policy.setting(self._settings(), "mute_listen_keep")}

    @staticmethod
    def _why(error: OSError) -> str:
        """Code fixe d'une lecture illisible (json, disque, forme) ; toute autre erreur : son type. Jamais un chemin."""
        code = error.args[0] if error.args else None
        if isinstance(error, listen_notes.Unreadable) and code in listen_notes.UNREADABLE_CODES:
            return code
        return type(error).__name__

    def delete_note(self, body: dict) -> Reply:
        note_id = body.get("id")
        if not isinstance(note_id, str):
            return 400, {"error": "identifiant invalide"}
        try:
            return (200, {"ok": True}) if self._notes.delete(note_id) else (404, {"error": "inconnue"})
        except OSError as error:
            log.error("écoute : note non effacée (%s)", type(error).__name__)
            return 500, {"error": "ecriture"}
