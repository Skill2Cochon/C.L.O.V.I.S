"""Boîte d'envoi serveur -> app (lot 1.17, notes internes §1) : tâches que l'app vient prendre par sondage long.

Le serveur n'appelle jamais l'app. Une tâche : `reply` (répondre par l'action de la notification), `save_image`
(écrire une capture dans la galerie) ou `delete_image` (l'effacer). Anti-double envoi : ids `o<n>` uniques pour ce
`boot`, prise atomique (409 la seconde fois), un seul état terminal (409 ensuite), une tâche non prise en TAKE_S est
annulée et ne se prend plus. Tout reste en mémoire : un redémarrage du serveur perd la boîte (limite connue).

Journaux : id, type, statut, paquet ; jamais le texte, ni les clés de notification (le tag WhatsApp contient un numéro).
"""
import logging
import re
import secrets
import threading
import time
from dataclasses import dataclass, replace
from typing import Callable

log = logging.getLogger("clovis.outbox")

TAKE_S = 8.0            # tâche non prise dans ce délai : annulée (`not_taken`)
RESULT_S = 12.0         # prise sans résultat dans ce délai : `unknown` (jamais de repli après)
EXPIRY_S = 3 * 3600     # durée de vie d'une tâche et d'une réponse retenue
WATCHER_ALIVE_S = 60.0  # l'app a sondé la boîte depuis moins de ce délai : elle est là
MAX_KEYS = 8
MAX_TEXT = 1000
MAX_JOBS = 200
MAX_HELD = 50
JOB_ID = re.compile(r"o[0-9]{1,9}")
KINDS = ("reply", "save_image", "delete_image", "listen_undo")
UNDO_TYPES = ("timer", "alarm")
APP_STATUSES = frozenset({"sent", "no_action", "gone", "saved", "deleted", "error"})
NOT_TAKEN, UNKNOWN, DISABLED = "not_taken", "unknown", "disabled"   # statuts internes, jamais envoyés
SCHEDULED, QUEUED, TAKEN, DONE, CANCELLED = "scheduled", "queued", "taken", "done", "cancelled"


@dataclass(frozen=True)
class Job:
    id: str
    kind: str
    created_at: float
    state: str
    package: str = ""
    keys: tuple[str, ...] = ()
    text: str = ""
    name: str = ""
    image: bytes | None = None
    size: int = 0
    not_before: float = 0.0
    status: str = ""
    undo_type: str = ""      # listen_undo : « timer » ou « alarm » (1.48 L5)


def _number(job_id: str) -> int:
    return int(job_id[1:])


class Outbox:
    def __init__(self, clock: Callable[[], float] = time.time, lock_state: "DeviceLock | None" = None) -> None:
        self.boot = secrets.token_hex(4)
        self._clock = clock
        self._lock_state = lock_state
        self._cond = threading.Condition()
        self._jobs: dict[str, Job] = {}
        self._counter = 0
        self._rev = 0
        self._polled_at = float("-inf")
        self._open_waits = 0
        self.waker = None   # 1.48 : `notif_wait.Waker` du canal d'attente unique (posé par le serveur)

    # ------------------------------------------------------------ ajout
    def add_reply(self, package: str, keys: tuple[str, ...] | list[str], text: str) -> str:
        cleaned = tuple(k for k in keys if isinstance(k, str) and k)[:MAX_KEYS]
        return self._add("reply", QUEUED, package=str(package), keys=cleaned, text=str(text)[:MAX_TEXT])

    def add_save_image(self, image: bytes, name: str) -> str:
        return self._add("save_image", QUEUED, name=name, image=bytes(image), size=len(image))

    def add_listen_undo(self, undo_type: str) -> str:
        """1.48 L5 : l'app annule un minuteur ou une alarme lancés d'office (ACTION_DISMISS_TIMER / ACTION_DISMISS_ALARM)."""
        return self._add("listen_undo", QUEUED, undo_type=undo_type if undo_type in UNDO_TYPES else "timer")

    def add_delete_image(self, name: str, not_before: float = 0.0) -> str:
        state = SCHEDULED if not_before > self._clock() else QUEUED
        return self._add("delete_image", state, name=name, not_before=not_before)

    def _add(self, kind: str, state: str, **fields: object) -> str:
        with self._cond:
            self._purge()
            self._counter += 1
            job = Job("o%d" % self._counter, kind, self._clock(), state, **fields)
            self._jobs = {**self._jobs, job.id: job}
            if state == QUEUED:
                self._bump()
            self._cond.notify_all()
        log.info("boîte d'envoi : tâche %s (%s%s)", job.id, kind, ", " + job.package if job.package else "")
        return job.id

    def _put(self, job: Job, **changes: object) -> Job:
        updated = replace(job, **changes)
        self._jobs = {**self._jobs, job.id: updated}
        return updated

    def _purge(self) -> None:
        """Sous le verrou : tâches de plus de EXPIRY_S retirées, au plus MAX_JOBS gardées."""
        horizon = self._clock() - EXPIRY_S
        kept = {i: j for i, j in self._jobs.items() if j.created_at >= horizon}
        if len(kept) > MAX_JOBS:
            kept = dict(sorted(kept.items(), key=lambda item: _number(item[0]))[-MAX_JOBS:])
        self._jobs = kept

    def _bump(self) -> None:
        """Sous le verrou : la révision change, le canal d'attente unique se réveille."""
        self._rev += 1
        if self.waker is not None:
            self.waker.poke()

    @property
    def rev(self) -> int:
        with self._cond:
            self._promote()   # une tâche planifiée échue passe en file (et change la révision)
            return self._rev

    def next_due_s(self) -> float | None:
        """Secondes avant la prochaine tâche planifiée (None s'il n'y en a pas) : l'attente unique s'y réveille."""
        with self._cond:
            nearest = None
            now = self._clock()
            for job in self._jobs.values():
                if job.state == SCHEDULED:
                    delay = max(0.0, job.not_before - now)
                    nearest = delay if nearest is None else min(nearest, delay)
            return nearest

    def promote_due(self) -> None:
        with self._cond:
            self._promote()

    def watch_begin(self) -> None:
        """Une attente `/api/wait` s'ouvre : l'app est là tant qu'elle dure (`watcher_alive`)."""
        with self._cond:
            self._open_waits += 1
            self._polled_at = self._clock()

    def watch_end(self) -> None:
        with self._cond:
            self._open_waits = max(0, self._open_waits - 1)
            self._polled_at = self._clock()

    def _promote(self) -> float | None:
        """Sous le verrou : tâches planifiées échues -> en file. Rend le délai avant la prochaine échéance."""
        now, nearest = self._clock(), None
        for job in list(self._jobs.values()):
            if job.state != SCHEDULED:
                continue
            if job.not_before <= now:
                self._put(job, state=QUEUED)
                self._bump()
            else:
                delay = job.not_before - now
                nearest = delay if nearest is None else min(nearest, delay)
        return nearest

    # ------------------------------------------------------------ côté app
    def jobs(self, since: int, wait: float) -> dict:
        """GET /api/outbox : attend (au plus `wait` s) que `rev` change si `since` vaut `rev`, puis rend les tâches
        en file."""
        deadline = time.monotonic() + max(0.0, wait)
        with self._cond:
            self._polled_at = self._clock()
            while True:
                due = self._promote()
                left = deadline - time.monotonic()
                if self._rev != since or left <= 0:
                    break
                self._cond.wait(min(left, due if due is not None else left, 1.0))
            queued = sorted((j for j in self._jobs.values() if j.state == QUEUED), key=lambda j: _number(j.id))
            return {"boot": self.boot, "rev": self._rev, "jobs": [{"id": j.id, "kind": j.kind} for j in queued]}

    def take(self, job_id: str) -> tuple[int, dict]:
        """POST /api/outbox/take : 200 (contenu de la tâche), 404 inconnue ou expirée, 409 déjà prise."""
        with self._cond:
            self._promote()
            job = self._jobs.get(job_id)
            if job is None or job.state in (CANCELLED, SCHEDULED):
                return 404, {"error": "tâche inconnue ou expirée"}
            if job.state != QUEUED:
                return 409, {"error": "tâche déjà prise"}
            job = self._put(job, state=TAKEN)   # `rev` ne bouge pas : seule une tâche ajoutée le change
            self._cond.notify_all()
        log.info("boîte d'envoi : tâche %s prise", job_id)
        if job.kind == "reply":
            return 200, {"id": job.id, "kind": "reply", "package": job.package, "keys": list(job.keys),
                         "text": job.text}
        if job.kind == "listen_undo":
            return 200, {"id": job.id, "kind": "listen_undo", "type": job.undo_type}
        if job.kind == "save_image":
            return 200, {"id": job.id, "kind": "save_image", "name": job.name, "size": job.size}
        return 200, {"id": job.id, "kind": "delete_image", "name": job.name}

    def file(self, job_id: str) -> bytes | None:
        """GET /api/outbox/file : l'image d'une tâche save_image prise et sans résultat, sinon None."""
        with self._cond:
            job = self._jobs.get(job_id)
            if job is None or job.kind != "save_image" or job.state != TAKEN:
                return None
            return job.image

    def result(self, job_id: object, status: object, locked: object) -> tuple[int, dict]:
        """POST /api/outbox/result : 200, 400 corps invalide, 404 inconnue, 409 déjà terminée (ou jamais prise)."""
        if (not isinstance(job_id, str) or not JOB_ID.fullmatch(job_id) or status not in APP_STATUSES
                or not isinstance(locked, bool)):
            return 400, {"error": "corps invalide"}
        with self._cond:
            job = self._jobs.get(job_id)
            if job is None:
                return 404, {"error": "tâche inconnue"}
            if job.state != TAKEN:
                return 409, {"error": "tâche déjà terminée"}
            self._put(job, state=DONE, status=str(status), image=None)
            self._cond.notify_all()
        if self._lock_state is not None:
            self._lock_state.update(locked)
        log.info("boîte d'envoi : tâche %s terminée (%s, %s)", job_id, status, "verrouillé" if locked else "déverrouillé")
        return 200, {"ok": True}

    # ------------------------------------------------------------ côté serveur
    def watcher_alive(self) -> bool:
        """Vrai si l'app a sondé la boîte depuis moins de WATCHER_ALIVE_S (app 1.17 présente)."""
        with self._cond:
            return self._open_waits > 0 or self._clock() - self._polled_at < WATCHER_ALIVE_S

    def wait_outcome(self, job_id: str) -> str:
        """Attend la prise (TAKE_S, sinon annulée : `not_taken`) puis le résultat (RESULT_S, sinon `unknown`)."""
        take_deadline = time.monotonic() + TAKE_S
        with self._cond:
            while True:
                job = self._jobs.get(job_id)
                if job is None:
                    return NOT_TAKEN
                if job.state not in (QUEUED, SCHEDULED):
                    break
                left = take_deadline - time.monotonic()
                if left <= 0:
                    self._put(job, state=CANCELLED, status=NOT_TAKEN, image=None)
                    self._bump()
                    self._cond.notify_all()
                    log.info("boîte d'envoi : tâche %s non prise, annulée", job_id)
                    return NOT_TAKEN
                self._cond.wait(min(left, 1.0))
            result_deadline = time.monotonic() + RESULT_S
            while True:
                job = self._jobs.get(job_id)
                if job is None:
                    return UNKNOWN
                if job.state == DONE:
                    return job.status
                if job.state == CANCELLED:
                    return job.status or NOT_TAKEN
                left = result_deadline - time.monotonic()
                if left <= 0:
                    self._put(job, image=None)   # l'image ne reste jamais en mémoire au-delà de l'attente
                    log.info("boîte d'envoi : tâche %s sans résultat", job_id)
                    return UNKNOWN
                self._cond.wait(min(left, 1.0))

    def pending_jobs(self) -> tuple[Job, ...]:
        """Tâches planifiées ou en file (copies sans image), par ordre de création."""
        with self._cond:
            jobs = [replace(j, image=None) for j in self._jobs.values() if j.state in (SCHEDULED, QUEUED)]
        return tuple(sorted(jobs, key=lambda j: _number(j.id)))


class DeviceLock:
    """Dernier état connu du verrouillage, envoyé par l'app (/api/device/lock et chaque résultat). None = inconnu."""

    def __init__(self, clock: Callable[[], float] = time.time) -> None:
        self._clock = clock
        self._guard = threading.Lock()
        self._locked: bool | None = None
        self._at = 0.0

    def update(self, locked: bool) -> None:
        with self._guard:
            self._locked, self._at = bool(locked), self._clock()

    def stamp(self) -> float:
        """Instant à noter AVANT une lecture d'écran : voir `lift`."""
        return self._clock()

    def lift(self, since: float) -> bool:
        """Lève le verrou après une lecture d'écran commencée à `since`, sauf si l'app a posté un état plus récent
        pendant la lecture (le dernier POST de l'app gagne : écran éteint pendant la lecture = reste verrouillé)."""
        with self._guard:
            if self._locked is True and self._at <= since:
                self._locked, self._at = False, self._clock()
                return True
            return False

    def confirm_unlocked(self, since: float) -> bool:
        """Comme `lift`, mais un état inconnu (`None`) se lève aussi (1.58, vérification du topo par l'écran)."""
        with self._guard:
            if self._locked is not False and self._at <= since:
                self._locked, self._at = False, self._clock()
                return True
            return False

    @property
    def locked(self) -> bool | None:
        with self._guard:
            return self._locked

    @property
    def assumed_locked(self) -> bool:
        """1.41 a : seul un `False` reçu de l'app vaut « déverrouillé » ; inconnu (`None`) vaut verrouillé."""
        return self.locked is not False


@dataclass(frozen=True)
class HeldReply:
    """Réponse dictée qui n'a pas pu partir (téléphone verrouillé) : mémoire seulement, jamais sur disque."""

    id: str
    person_id: str
    name: str
    package: str
    keys: tuple[str, ...]
    text: str
    quote: str
    at: float
    number: str = ""


class HeldReplies:
    """Une réponse retenue par personne (la nouvelle remplace l'ancienne), EXPIRY_S de vie."""

    def __init__(self, clock: Callable[[], float] = time.time) -> None:
        self._clock = clock
        self._guard = threading.Lock()
        self._items: tuple[HeldReply, ...] = ()

    def hold(self, reply: HeldReply) -> bool:
        """Retient `reply` ; vrai si elle remplace une réponse retenue pour la même personne."""
        with self._guard:
            replaced = any(item.person_id == reply.person_id for item in self._items)
            kept = tuple(item for item in self._items if item.person_id != reply.person_id)
            self._items = (*kept, reply)[-MAX_HELD:]
        return replaced

    def pending(self) -> tuple[HeldReply, ...]:
        horizon = self._clock() - EXPIRY_S
        with self._guard:
            return tuple(item for item in self._items if item.at >= horizon)

    def take(self, held_id: str) -> HeldReply | None:
        """Retire la réponse de la mémoire (avant tout envoi) et la rend ; None si elle n'y est plus."""
        with self._guard:
            found = next((item for item in self._items if item.id == held_id), None)
            self._items = tuple(item for item in self._items if item.id != held_id)
        return found

    def expired(self) -> tuple[HeldReply, ...]:
        """Retire et rend les réponses expirées (à annoncer : « … n'a pas été envoyée »)."""
        horizon = self._clock() - EXPIRY_S
        with self._guard:
            old = tuple(item for item in self._items if item.at < horizon)
            self._items = tuple(item for item in self._items if item.at >= horizon)
        return old
