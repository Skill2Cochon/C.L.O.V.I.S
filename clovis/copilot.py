"""Copilote proactif : dossiers (messages privés, appels manqués) et leur machine à états.

Un dossier naît d'une notification ou d'un appel manqué, se remplit pendant un temps de calme (COLLECTING), est
analysé une fois (ANALYZING, fil dédié), puis attend la parole de l'utilisateur (READY) jusqu'à sa livraison.
Journaux : identifiants, états et compteurs seulement, jamais de nom, de numéro ni de texte.
"""
from __future__ import annotations

import collections
import dataclasses
import hashlib
import json
import logging
import os
import re
import secrets
import threading
import time
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import TYPE_CHECKING, Callable

from . import copilot_rules, copilot_triage, journal, notif_levels, notif_triage, people, phone, policy, reply_route, self_accounts

if TYPE_CHECKING:  # pragma: no cover
    from .copilot_analysis import Analysis

log = logging.getLogger("clovis")

QUIET_S = 20
PUSH_QUIET_S = 6               # calme d'un dossier dont le dernier texte est venu par poussée (§5.3)
MAX_PUSHES = 200               # file des poussées en attente : la plus ancienne part
MAX_CONTEXT = 10
MAX_NOTE_REFS = 100
NO_DEADLINE_S = 1e9
CALL_APP = "Téléphone"
DEFAULT_APP_LABEL = "Messagerie"
COLLECT_POLL_S = 5
EXPIRY_S = 3 * 3600
FINAL_KEEP_S = 600
MAX_TEXTS = 10
MAX_CHARS = 1500
CONTACTS_TTL_S = 600
CONTACTS_RETRY_S = 300
JOB_IDLE_WAIT_S = 5.0          # fil d'analyse au repos : attente sur la condition (tout ce qui l'intéresse la notifie)
CONTACTS_FORCE_MIN_S = 60      # expéditeur absent du carnet en cache : au plus une relecture forcée par minute
CALL_LOG_MIN_S = 60
MISSING_PASSES = 2
MAX_FINGERPRINTS = 50
DIALER_PACKAGES = frozenset({"com.google.android.dialer", "com.android.server.telecom"})
STATE_FILE_NAME = "copilot.json"
MASKED_DIGITS = 6
KEY_DIGITS = 9


class State(str, Enum):
    COLLECTING = "collecting"
    ANALYZING = "analyzing"
    READY = "ready"
    DELIVERED = "delivered"
    CANCELLED = "cancelled"
    IGNORED = "ignored"
    EXPIRED = "expired"


FINAL_STATES = frozenset({State.DELIVERED, State.CANCELLED, State.IGNORED, State.EXPIRED})
PREPARING_STATES = frozenset({State.COLLECTING, State.ANALYZING})


@dataclass(frozen=True)
class Briefing:
    id: str
    kind: str                    # "message" | "call"
    conv_key: str
    notif_keys: frozenset[str]
    package: str
    sender: str
    digits: str                  # 9 derniers chiffres, sinon ""
    number: str                  # numéro complet : EN MÉMOIRE seulement
    missing: int
    withheld: bool
    texts: tuple[str, ...]
    missed: int
    first_at: float
    last_at: float
    call_at: float
    state: State
    dirty: bool
    analysis: "Analysis | None"
    rev: int
    final_at: float
    weak_keys: frozenset[str] = frozenset()   # clés venant d'un résumé WhatsApp à tag vide (partagées par tout WhatsApp)
    context: tuple[str, ...] = ()             # poussée : lignes de contexte (« Vous : … »), jamais traitées comme nouvelles
    quiet_s: float = QUIET_S                  # calme avant l'analyse : PUSH_QUIET_S si le dernier texte est une poussée
    ready_at: float = 0.0                     # heure à laquelle le dossier est devenu prêt (age_s)
    digits_source: str = ""                   # provenance de `digits` : appel, sms (adresse lue), deduit (nom affiché)


REPLY_KEYS_MAX = 8


def reply_keys(briefing: Briefing, newest: str = "") -> tuple[str, ...]:
    """Clés FORTES du dossier pour la réponse par la notification (lot 1.17), `newest` d'abord, au plus 8. Une clé de
    résumé WhatsApp à tag vide (faible, commune à tout WhatsApp) n'y est jamais : elle viserait un autre contact."""
    strong = briefing.notif_keys - briefing.weak_keys
    ordered = ([newest] if newest in strong else []) + sorted(strong - {newest})
    return tuple(ordered[:REPLY_KEYS_MAX])


def _default_label(package: str) -> str:
    return copilot_rules.APP_LABELS.get(package) or package.rsplit(".", 1)[-1].capitalize()


def _spawn(job: Callable[[], None]) -> None:
    threading.Thread(target=job, daemon=True, name="clovis-contacts").start()


def _call_time(entry: dict) -> float | None:
    """Heure d'une entrée du journal d'appels (« AAAA-MM-JJ HH:MM:SS » local, ou millisecondes), None si illisible."""
    value = entry.get("date")
    if isinstance(value, bool):
        return None
    if isinstance(value, (int, float)):
        return value / 1000.0 if value > 1e11 else float(value)
    text = str(value or "").strip()
    if text.isdigit():
        number = int(text)
        return number / 1000.0 if number > 1e11 else float(number)
    try:
        return time.mktime(time.strptime(text, "%Y-%m-%d %H:%M:%S"))
    except (ValueError, OverflowError):
        return None


def _duration_s(value: object) -> int:
    text = str(value or "").strip()
    if text.isdigit():
        return int(text)
    parts = text.split(":")
    if all(part.isdigit() for part in parts) and parts:
        total = 0
        for part in parts:
            total = total * 60 + int(part)
        return total
    return 0


def _fingerprint(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:16]


def _digits(number: str) -> str:
    return re.sub(r"\D", "", number or "")


MIN_EXTENSION = 12
SMS_CHECK_LIMIT = 50     # SMS relus pour confirmer l'adresse d'un dossier Google Messages (fiche « Moi »)
SMS_PREFIX_MIN = 20      # un texte de notification coupé ne vaut que s'il fait au moins 20 caractères


def _sms_match(briefing: Briefing, entries: list[dict]) -> bool:
    """Vrai si chaque texte du dossier est le corps (ou, s'il est assez long, le début du corps) d'un SMS REÇU dont
    l'adresse donnée par le système finit par les chiffres du dossier."""
    bodies = []
    for entry in entries if isinstance(entries, list) else []:
        if not isinstance(entry, dict) or str(entry.get("type") or "").lower() != "inbox":
            continue
        address = _digits(str(entry.get("address") or entry.get("number") or ""))
        if len(address) >= MASKED_DIGITS and address[-KEY_DIGITS:] == briefing.digits:
            bodies.append(copilot_rules.norm_text(str(entry.get("body") or "")))
    return bool(briefing.texts) and all(
        any(text == body or (len(text) >= SMS_PREFIX_MIN and body.startswith(text)) for body in bodies)
        for text in briefing.texts)


def _is_known(seen: "collections.OrderedDict[str, tuple[str, str]]", norm: str, origin: str) -> bool:
    """Texte déjà vu : même empreinte ; texte du sondage préfixe d'un texte vu (le sondage tronque) ; texte qui
    prolonge un long texte vu par l'AUTRE source (sujet poussé puis sujet + extrait au sondage, et l'inverse) ; texte
    du sondage égal (ou préfixe) aux textes poussés joints (Telegram joint plusieurs messages en un)."""
    if _fingerprint(norm) in seen:
        return True
    for text, source in seen.values():
        if origin == "poll" and text.startswith(norm):
            return True
        if source != origin and len(text) >= MIN_EXTENSION and norm.startswith(text):
            return True
    return origin == "poll" and _joins_pushed(seen, norm)


def _joins_pushed(seen: "collections.OrderedDict[str, tuple[str, str]]", norm: str) -> bool:
    """Vrai si `norm` est la suite (ou le début de la suite) d'au moins deux textes poussés consécutifs, joints par
    une espace."""
    pushed = [text for text, source in seen.values() if source == "push"]
    for start, first in enumerate(pushed):
        joined = first
        for text in pushed[start + 1:]:
            joined = joined + " " + text
            if len(joined) >= len(norm):   # au-delà, joindre plus ne change plus le début comparé
                if joined.startswith(norm) and len(norm) > len(first):
                    return True
                break
    return False


def _merge_context(old: tuple[str, ...], new: tuple[str, ...]) -> tuple[str, ...]:
    """Lignes de contexte sans doublon, les plus récentes d'abord retenues (au plus MAX_CONTEXT)."""
    merged = list(old)
    merged.extend(line for line in new if line not in merged)
    return tuple(merged[-MAX_CONTEXT:])


class Copilot:
    def __init__(self, get_config: Callable[[], dict], emit: Callable[[str, dict], None], state_file: Path,
                 clock: Callable[[], float] = time.time,
                 launcher: Callable[[Callable[[], None]], None] = _spawn,
                 people_store: people.People | None = None,
                 recent_index: reply_route.RecentIndex | None = None) -> None:
        self.boot = secrets.token_hex(4)
        self.people = people_store
        self.self_accounts = None   # fiche « Moi » (posée par le serveur) : aucune note par personne pour ses comptes
        self._recent = recent_index   # lot 1.17 : dernier message ENTRANT par personne (canal de « réponds à X »)
        self._started = clock()
        self._pushes: collections.deque[dict] = collections.deque(maxlen=MAX_PUSHES)
        self._push_lock = threading.Lock()
        self._push_event = threading.Event()
        self._notes: collections.deque[tuple] = collections.deque()
        self._note_refs: collections.OrderedDict[str, tuple[str, str]] = collections.OrderedDict()
        self._get_config = get_config
        self._emit = emit
        self._state_file = Path(state_file)
        self._clock = clock
        self._launcher = launcher
        self._refreshing = False
        self._cond = threading.Condition()
        self._briefings: dict[str, Briefing] = {}
        self._queue: collections.deque[str] = collections.deque()
        self._rev = 0
        self._counter = 0
        self._seen: dict[str, collections.OrderedDict] = {}
        self._prev_keys: frozenset[str] = frozenset()
        self._prev_raw = False   # le sondage précédent avait une liste COMPLÈTE non vide (avant filtre d'application)
        self._snapshot: tuple[copilot_rules.Incoming, ...] = ()
        self._contacts: list[dict] | None = None
        self._contacts_at = float("-inf")
        self._contacts_forced_at = float("-inf")   # dernière fois que le cache a été déclaré périmé (poussée)
        self._contacts_ok = False
        self.push_only = False      # 1.48 L3 : accès aux notifications accordé = aucun sondage derrière la poussée
        self._read_seq = 0         # numéro de départ de chaque lecture du carnet (la plus récente gagne)
        self._data_seq = 0          # lecture dont vient le cache actuel
        self._status_seq = 0        # lecture dont viennent _contacts_ok / _contacts_at
        self._dialer_keys: frozenset[str] = frozenset()
        self._last_call_read: float | None = None
        self._call_mark: float | None = self._load_mark()
        # 1.48 : posés par le serveur (registre, économiseur, Google) ; sans eux, comportement de la 1.47.
        self.ledger = None
        self.power = None
        self.waker = None
        self.tally = notif_triage.Tally()
        self.google_connected: Callable[[], bool] = lambda: False
        self.gmail_trigger: Callable[[], None] | None = None
        self.label_of: Callable[[str], str] = _default_label
        self._held: collections.deque[dict] = collections.deque(maxlen=copilot_triage.HELD_MAX)

    # ------------------------------------------------------------ réglage, fichier d'état
    def enabled(self) -> bool:
        return policy.copilot_mode(self._get_config().get("copilot")) == policy.COPILOT_ON

    def _load_mark(self) -> float | None:
        try:
            value = json.loads(self._state_file.read_text(encoding="utf-8")).get("call_mark")
        except (OSError, ValueError, AttributeError):
            return None
        return float(value) if isinstance(value, (int, float)) and not isinstance(value, bool) else None

    def _save_mark(self, mark: float) -> None:
        temporary = self._state_file.with_suffix(".tmp")
        try:
            self._state_file.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
            temporary.write_text(json.dumps({"call_mark": mark}), encoding="utf-8")
            os.chmod(temporary, 0o600)
            temporary.replace(self._state_file)
        except OSError as error:
            log.warning("copilote : repère d'appels non écrit (%s)", type(error).__name__)

    # ------------------------------------------------------------ contacts (cache partagé avec l'enquête)
    def contacts(self) -> list[dict] | None:
        """Carnet d'adresses en cache (None si illisible). À appeler HORS du verrou.

        Pendant une relecture en fil, le cache existant est rendu tel quel ; sans cache (carnet jamais lu), on lit."""
        with self._cond:
            ttl = CONTACTS_TTL_S if self._contacts_ok else CONTACTS_RETRY_S
            if (self._refreshing and self._contacts is not None) or self._clock() - self._contacts_at < ttl:
                return self._contacts
            self._read_seq += 1
            ticket = self._read_seq
        try:
            loaded: list[dict] | None = phone.contacts()
        except (phone.PhoneError, OSError, ValueError):
            loaded = None
        self._store_contacts(ticket, loaded)
        return loaded

    def _store_contacts(self, ticket: int, loaded: list[dict] | None) -> None:
        """Range le résultat d'une lecture : la lecture démarrée le plus récemment gagne, un échec n'efface jamais
        un cache valide."""
        with self._cond:
            if loaded is not None and ticket > self._data_seq:
                self._contacts, self._data_seq = loaded, ticket
            if ticket > self._status_seq:
                self._contacts_ok, self._contacts_at, self._status_seq = loaded is not None, self._clock(), ticket

    def cached_contacts(self) -> list[dict]:
        """Cache des contacts tel quel, même périmé ; n'appelle JAMAIS le téléphone (liste vide s'il n'y a rien)."""
        return list(self._contacts or [])

    def _expire_contacts(self) -> None:
        """Déclare le cache périmé (au plus une fois par minute) : le sondage suivant relit le carnet au lieu de juger
        avec l'ancien. N'appelle jamais le téléphone (la poussée reste sans Termux)."""
        with self._cond:
            now = self._clock()
            if now - self._contacts_forced_at < CONTACTS_FORCE_MIN_S:
                return
            self._contacts_forced_at, self._contacts_at = now, float("-inf")

    def defer_for_book(self, payload: dict, forced: bool) -> bool:
        """Poussée seule (aucun sondage ensuite) : relit le carnet dans un fil à part puis remet la poussée en file,
        UNE fois (`_book_retry`). Faux hors poussée seule, ou si une relecture forcée a eu lieu depuis moins d'une minute
        (l'appelant juge alors avec le cache, sans perdre la poussée)."""
        if not self.push_only or payload.get("_book_retry"):
            return False
        with self._cond:
            if forced:
                if self._clock() - self._contacts_forced_at < CONTACTS_FORCE_MIN_S:
                    return False
                self._contacts_forced_at = self._clock()

        def job() -> None:
            try:
                self._refresh_contacts()
            finally:
                self.queue_push({**payload, "_book_retry": True})

        try:
            self._launcher(job)
        except Exception as error:   # lanceur en échec : la poussée est rejouée avec le cache tel quel
            log.warning("copilote : relecture du carnet non lancée (%s)", type(error).__name__)
            self.queue_push({**payload, "_book_retry": True})
        return True

    @staticmethod
    def _maybe_new_contact(sender: str, names: frozenset[str]) -> bool:
        """Expéditeur à lettres absent du carnet en cache : peut-être un contact ajouté depuis la dernière lecture."""
        spaced = " ".join(policy.normalize_words(sender))
        return bool(re.search(r"[a-z]", spaced)) and spaced not in names and sender not in names

    def _refresh_contacts_if_due(self) -> None:
        """Veille : lance (sans attendre) la relecture du carnet quand un dossier est vivant et le cache périmé.

        La lecture tourne dans un fil à part, une seule à la fois ; une erreur garde l'ancien cache (nouvel essai
        après CONTACTS_RETRY_S)."""
        ttl = CONTACTS_TTL_S if self._contacts_ok else CONTACTS_RETRY_S
        if self._clock() - self._contacts_at < ttl or not self.enabled():
            return
        with self._cond:
            if self._refreshing or not any(b.state not in FINAL_STATES for b in self._briefings.values()):
                return
            self._refreshing = True
        try:
            self._launcher(self._refresh_contacts)
        except Exception as error:  # le lanceur ne doit jamais faire tomber la veille
            log.warning("copilote : relecture du carnet non lancée (%s)", type(error).__name__)
            with self._cond:
                self._refreshing = False

    def _refresh_contacts(self) -> None:
        with self._cond:
            self._read_seq += 1
            ticket = self._read_seq
        loaded: list[dict] | None = None
        try:
            loaded = phone.contacts()
        except (phone.PhoneError, OSError, ValueError) as error:
            log.warning("copilote : carnet non relu (%s)", type(error).__name__)
        except Exception as error:  # fil détaché : rien ne doit y mourir en laissant le drapeau levé
            log.error("copilote : carnet non relu (%s)", type(error).__name__)
        finally:
            self._store_contacts(ticket, loaded)
            with self._cond:
                self._refreshing = False

    def _has_live(self) -> bool:
        with self._cond:
            return any(b.state not in FINAL_STATES for b in self._briefings.values())

    def contact_names(self) -> frozenset[str] | None:
        return self._contact_names()

    def _contact_names(self) -> frozenset[str] | None:
        return self._names_of(self.contacts())

    def cached_names(self) -> frozenset[str] | None:
        """Noms du carnet en cache ; None si le carnet n'a jamais été lu. N'appelle JAMAIS le téléphone."""
        with self._cond:
            book = None if self._contacts is None else list(self._contacts)
        return self._names_of(book)

    @staticmethod
    def _names_of(book: list[dict] | None) -> frozenset[str] | None:
        if book is None:
            return None
        return frozenset(policy.plain_name(str(c.get("name"))) for c in book if c.get("name"))

    def _contact_number(self, sender: str) -> str:
        return self._number_from(self.contacts() or [], sender)

    @staticmethod
    def _number_from(book: list[dict], sender: str) -> str:
        """Numéro complet d'un expéditeur qui est un numéro, ou d'un contact unique à un seul numéro."""
        if re.fullmatch(r"[+\d\s().-]+", sender) and len(_digits(sender)) >= MASKED_DIGITS:
            return sender.strip()
        wanted = policy.plain_name(sender)
        numbers = {}
        matches = 0
        for contact in book:
            if wanted and policy.plain_name(str(contact.get("name") or "")) == wanted:
                matches += 1
                digits = _digits(str(contact.get("number") or ""))
                if digits:
                    numbers[digits[-KEY_DIGITS:]] = str(contact.get("number")).strip()
        return next(iter(numbers.values())) if matches == 1 and len(numbers) == 1 else ""

    # ------------------------------------------------------------ provenance des chiffres (fiche « Moi »)
    def confirm_sms(self, briefing: Briefing) -> Briefing:
        """Fil d'analyse seulement (lance Termux). Un dossier Google Messages dont le numéro est déduit du titre passe
        en source « sms » si CHAQUE texte du dossier est un SMS reçu dont l'adresse, lue dans le système, porte ces
        chiffres. Vérifié seulement si ce numéro est dans « Moi ». Sinon, ou en cas d'échec : dossier inchangé."""
        if not self._wants_sms_check(briefing):
            return briefing
        try:
            entries = phone.sms_list(SMS_CHECK_LIMIT)
        except (phone.PhoneError, OSError, ValueError) as error:
            log.info("copilote : SMS illisibles pour la fiche Moi (%s)", type(error).__name__)
            return briefing
        if not _sms_match(briefing, entries):
            return briefing
        with self._cond:
            current = self._briefings.get(briefing.id)
            if current is None or current.texts != briefing.texts or current.digits != briefing.digits:
                return briefing
            log.info("copilote : dossier %s, numéro confirmé par le SMS reçu", briefing.id)
            return self._put(current, digits_source=self_accounts.DIGITS_SMS)

    def _wants_sms_check(self, briefing: Briefing) -> bool:
        if (briefing.kind != "message" or briefing.package != copilot_rules.GOOGLE_MESSAGES or not briefing.digits
                or briefing.digits_source != self_accounts.DIGITS_DEDUCED or self.self_accounts is None):
            return False
        try:
            return bool(self.self_accounts.contains_number(briefing.digits))
        except Exception as error:  # le fichier « Moi » illisible : rien à vérifier
            log.warning("copilote : fiche Moi illisible (%s)", type(error).__name__)
            return False

    # ------------------------------------------------------------ transitions (verrou tenu)
    def _touch(self) -> int:
        self._rev += 1
        self._cond.notify_all()
        if self.waker is not None:
            self.waker.poke()   # 1.48 : le canal d'attente unique se réveille
        return self._rev

    @property
    def rev(self) -> int:
        with self._cond:
            return self._rev

    def _put(self, briefing: Briefing, **changes: object) -> Briefing:
        updated = dataclasses.replace(briefing, **changes)
        self._briefings[updated.id] = updated
        return updated

    def _finish(self, briefing: Briefing, state: State, record: bool = True) -> Briefing:
        """Passe le dossier à un état final. `record` : écrit l'événement `copilote` et met la note en file ; faux pour
        une remise (écrite par record_delivered quand elle a réussi) et pour clear() (copilote coupé : rien)."""
        updated = self._put(briefing, state=state, final_at=self._clock())
        self._touch()
        log.info("copilote : dossier %s %s", briefing.id, state.value)
        if record:
            self._record_final(briefing, state)
        return updated

    # ------------------------------------------------------------ journal et notes par personne
    def _app_label(self, briefing: Briefing) -> str:
        if briefing.kind == "call":
            return CALL_APP
        return copilot_rules.APP_LABELS.get(briefing.package, DEFAULT_APP_LABEL)

    def _person(self, briefing: Briefing) -> str:
        return people.display_name(briefing.sender, briefing.kind, briefing.digits,
                                   None if self._contacts is None else list(self._contacts))

    @staticmethod
    def _from_mail(briefing: Briefing) -> bool:
        """Dossier venu de `gmail.sync` (clé `gmail|…`) : cahier L6, « données de mails : jamais dans un journal »."""
        return any(str(key).startswith("gmail|") for key in briefing.notif_keys)

    def _journal(self, event: str, briefing: Briefing, summary: str = "") -> None:
        if self._from_mail(briefing):
            return
        journal.copilot_event(event, self._app_label(briefing), self._person(briefing), summary)

    def _queue_note(self, briefing: Briefing, outcome: str) -> None:
        """Note par personne (résumé de l'analyse seulement) : écrite plus tard par flush_notes, jamais ici."""
        analysis = briefing.analysis
        if self.people is None or analysis is None or getattr(analysis, "ignore", False):
            return
        self._notes.append(("add", briefing.id, briefing.kind, briefing.sender, briefing.digits, briefing.package,
                            self._app_label(briefing), str(getattr(analysis, "summary", "")), outcome,
                            briefing.digits_source))
        self._cond.notify_all()

    def _record_final(self, briefing: Briefing, state: State) -> None:
        copilot_triage.on_final(self, briefing, state)   # 1.48 : le registre suit (aucun texte)
        if briefing.kind == copilot_triage.NOTICE_KIND or self._from_mail(briefing):   # avis ou mail : ni journal ni note
            return
        summary = str(getattr(briefing.analysis, "summary", "")) if briefing.analysis is not None else ""
        if state is State.EXPIRED:
            self._journal("expire", briefing, summary)
            self._queue_note(briefing, "sans_suite")
        elif state is State.CANCELLED:
            self._journal("annule", briefing, summary)
            self._queue_note(briefing, "annule")
        elif state is State.IGNORED:
            self._journal("annule", briefing, summary)

    def record_delivered(self, briefing: Briefing) -> None:
        """La remise à voix haute a réussi : événement `livre` et note `livre` (écrite par le fil d'analyse)."""
        analysis = briefing.analysis
        copilot_triage.on_delivered(self, briefing)   # 1.48 : l'entrée du registre passe `dite`
        if briefing.kind == copilot_triage.NOTICE_KIND or self._from_mail(briefing):
            return
        self._journal("livre", briefing, str(getattr(analysis, "summary", "")) if analysis is not None else "")
        with self._cond:
            self._queue_note(briefing, "livre")

    def mark_replied(self, briefing_id: str) -> None:
        """Hook de l'agent : il a exécuté un envoi ou un appel vers le destinataire du dossier livré -> `repondu`."""
        if self.people is None:
            return
        with self._cond:
            self._notes.append(("outcome", briefing_id, "repondu"))
            self._cond.notify_all()

    def flush_notes(self) -> None:
        """Écrit les notes en attente dans people.json. Appelé par le fil d'analyse, jamais par une requête HTTP."""
        while True:
            with self._cond:
                if not self._notes:
                    return
                op = self._notes.popleft()
            if self.people is None:
                continue
            try:
                self._write_note(op)
            except Exception as error:  # une note perdue ne doit jamais arrêter l'analyse
                log.error("copilote : note non écrite (%s)", type(error).__name__)

    def _write_note(self, op: tuple) -> None:
        if op[0] == "outcome":
            ref = self._note_refs.get(op[1])
            if ref is not None:
                self.people.set_outcome(ref[0], ref[1], op[2])
            return
        _, briefing_id, kind, sender, digits, package, channel, summary, outcome, source = op
        book = self.cached_contacts()
        identity = people.resolve(sender, digits, package, book or None)
        if (source in self_accounts.SAFE_DIGITS_SOURCES and self.self_accounts is not None
                and self.self_accounts.contains_number(digits)):   # numéro de source sûre seulement
            return
        stamp = self.people.add_note(identity, channel, summary, outcome)
        if stamp is not None:
            self._note_refs[briefing_id] = (identity.id, stamp)
            while len(self._note_refs) > MAX_NOTE_REFS:
                self._note_refs.popitem(last=False)

    def _live(self, conv_key: str) -> Briefing | None:
        return next((b for b in self._briefings.values()
                     if b.conv_key == conv_key and b.state not in FINAL_STATES), None)

    def _new_id(self) -> str:
        self._counter += 1
        return "b%d" % self._counter

    def _add_text(self, existing: Briefing, texts: tuple[str, ...], missed_delta: int = 0,
                  call_at: float = 0.0, keys: frozenset[str] = frozenset(),
                  weak: frozenset[str] = frozenset(), quiet_s: float | None = None,
                  context: tuple[str, ...] = ()) -> Briefing:
        """Nouveau contenu dans un dossier vivant : COLLECTING, ou drapeau `dirty` pendant l'analyse.

        `quiet_s` : calme avant l'analyse (None = inchangé) ; `context` : lignes de contexte d'une poussée."""
        merged = list(existing.texts) + list(texts)
        merged = merged[-MAX_TEXTS:]
        while len(merged) > 1 and sum(len(t) for t in merged) > MAX_CHARS:
            merged.pop(0)
        changes: dict = dict(texts=tuple(merged), notif_keys=existing.notif_keys | keys,
                             weak_keys=existing.weak_keys | weak,
                             missed=existing.missed + missed_delta, call_at=max(existing.call_at, call_at),
                             last_at=self._clock(), missing=0,
                             context=_merge_context(existing.context, context))
        if quiet_s is not None:
            changes["quiet_s"] = quiet_s
        if texts and existing.digits_source == self_accounts.DIGITS_SMS:   # texte neuf : l'adresse est à revérifier
            changes["digits_source"] = self_accounts.DIGITS_DEDUCED
        if existing.state is State.ANALYZING:
            changes["dirty"] = True
        else:
            changes.update(state=State.COLLECTING, analysis=None, ready_at=0.0)
        updated = self._put(existing, **changes)
        self._touch()
        return updated

    # ------------------------------------------------------------ notifications
    def handles(self, item: dict, items: list[dict] | None = None) -> bool:
        """Vrai si le copilote prend cette notification en charge (clé `copilot` de l'événement).

        `items` : la liste complète du passage, pour traiter comme observe_notifications le résumé à tag vide
        (pris en charge s'il est seul, ou s'il a une sœur à tag rempli de même paquet/id qui l'est)."""
        config = self._get_config()
        if policy.copilot_mode(config.get("copilot")) != policy.COPILOT_ON:
            return False
        apps = copilot_rules.watched_apps(config)
        pair = (item.get("packageName"), item.get("id"))
        siblings = [i for i in (items or []) if i is not item and (i.get("packageName"), i.get("id")) == pair
                    and str(i.get("tag") or "").strip()]
        if siblings and not str(item.get("tag") or "").strip():
            return any(self._handles_one(sibling, apps, False) for sibling in siblings)
        return self._handles_one(item, apps, not siblings)

    def _handles_one(self, item: dict, apps: frozenset[str], allow_untagged: bool) -> bool:
        incoming = copilot_rules.classify(item, apps, allow_untagged)
        if incoming is None:
            return False
        names = self._contact_names() if incoming.package in copilot_rules.NAME_CHECKED else None
        return self._allowed(incoming, names) and not self._sensitive(incoming, names)

    @staticmethod
    def _allowed(incoming: copilot_rules.Incoming, names: frozenset[str] | None) -> bool:
        """Courriel : seulement un expéditeur du carnet (carnet illisible = rien). Les autres applis : toujours."""
        if incoming.package != copilot_rules.GMAIL:
            return True
        return names is not None and policy.plain_name(incoming.sender) in names

    def messaging(self, item: dict) -> bool:
        """Champ `messaging` d'un événement `notification` (appli de messagerie surveillée, message non sensible)."""
        package = str(item.get("packageName") or "")
        names = self._contact_names() if package in copilot_rules.NAME_CHECKED else None
        return copilot_rules.messaging_item(self._get_config(), item, names)

    @staticmethod
    def _sensitive(incoming: copilot_rules.Incoming, names: frozenset[str] | None) -> bool:
        parts = [incoming.sender, *incoming.texts, "\n".join(incoming.texts)]
        return any(policy.looks_sensitive_message(incoming.sender, text, incoming.package, names) for text in parts)

    def observe_notifications(self, items: list[dict], first_pass: bool, raw_empty: bool | None = None) -> None:
        """`raw_empty` : la liste du téléphone était vide avant tout filtre d'application (None = `items` est la liste
        complète). Une liste filtrée vide mais une liste complète non vide (la notification de Clovis) n'est pas suspecte."""
        config = self._get_config()
        enabled = policy.copilot_mode(config.get("copilot")) == policy.COPILOT_ON
        keys = frozenset(str(i.get("key") or "%s:%s" % (i.get("packageName"), i.get("id"))) for i in items)
        shown = {str(i.get("key") or "%s:%s" % (i.get("packageName"), i.get("id"))):
                 copilot_rules.plain_title(str(i.get("title") or "").strip())
                 for i in items if i.get("packageName") in copilot_rules.WHATSAPP_PACKAGES
                 and not str(i.get("tag") or "").strip()}
        raw_vide = (not items) if raw_empty is None else raw_empty
        if raw_vide and (self._prev_keys or self._prev_raw):
            log.info("copilote : liste vide suspecte, ignorée")
            return
        apps = copilot_rules.watched_apps(config)
        tagged = {(i.get("packageName"), i.get("id")) for i in items if str(i.get("tag") or "").strip()}
        incomings = []
        for item in items:
            alone = (item.get("packageName"), item.get("id")) not in tagged
            incoming, rule = copilot_rules.evaluate(item, apps, allow_untagged=alone)
            if rule:
                log.info("copilote : exclu (groupe %s, %s)", rule, item.get("packageName"))
            if incoming:
                incomings.append(incoming)
        names = None
        if any(i.package in copilot_rules.NAME_CHECKED for i in incomings):
            names = self._contact_names()
        numbers = {i.conv_key: self._contact_number(i.sender) for i in incomings
                   if i.package == copilot_rules.GOOGLE_MESSAGES}
        with self._cond:
            self._prev_keys = keys
            self._prev_raw = not raw_vide
            if not enabled:
                self._snapshot = ()
                for incoming in incomings:
                    self._new_texts(incoming)
                return
            visible = []
            for incoming in incomings:
                if not self._allowed(incoming, names):
                    continue
                sensitive = self._sensitive(incoming, names)
                self._adopt(incoming)
                fresh = self._new_texts(incoming)
                if not sensitive:
                    visible.append(incoming)
                if first_pass or not fresh:
                    self._refresh_keys(incoming)
                    continue
                self._apply(incoming, fresh, sensitive, numbers.get(incoming.conv_key, ""), names)
            self._snapshot = tuple(visible)
            if not first_pass:
                self._check_missing(keys, shown)

    def _adopt(self, incoming: copilot_rules.Incoming) -> None:
        """Une conversation à tag rempli reprend le dossier (et les textes déjà vus) d'un résumé seul de même titre."""
        if incoming.weak or incoming.package not in copilot_rules.WHATSAPP_PACKAGES:
            return
        if self._live(incoming.conv_key):
            return
        old_key = copilot_rules.title_key(incoming.package, incoming.sender)
        legacy = self._live(old_key)
        if (legacy and legacy.package == incoming.package and legacy.sender == incoming.sender
                and legacy.notif_keys <= legacy.weak_keys):
            self._put(legacy, conv_key=incoming.conv_key)
        if old_key in self._seen and incoming.conv_key not in self._seen:
            self._seen[incoming.conv_key] = self._seen.pop(old_key)

    def _new_texts(self, incoming: copilot_rules.Incoming, origin: str = "poll") -> tuple[str, ...]:
        """Textes vraiment nouveaux de la conversation. Même calcul pour le sondage et la poussée : texte normalisé
        (`norm_text`) puis empreinte. Un texte égal à un texte déjà vu, ou préfixe de celui-ci (le sondage tronque),
        n'est pas nouveau ; une poussée n'est pas nouvelle non plus si elle prolonge un long texte déjà vu au sondage."""
        seen = self._seen.setdefault(incoming.conv_key, collections.OrderedDict())
        fresh = []
        for text in incoming.texts:
            norm = copilot_rules.norm_text(text)
            if norm and not _is_known(seen, norm, origin):
                fresh.append(norm)
                seen[_fingerprint(norm)] = (norm, origin)
        self._trim(seen)
        return tuple(fresh)

    def _remember(self, incoming: copilot_rules.Incoming, origin: str) -> None:
        """Inscrit parmi les textes vus toutes les lignes d'une poussée (soi-même, anciennes, contexte)."""
        seen = self._seen.setdefault(incoming.conv_key, collections.OrderedDict())
        for text in incoming.seen:
            seen.setdefault(_fingerprint(text), (text, origin))
        self._trim(seen)

    @staticmethod
    def _trim(seen: collections.OrderedDict) -> None:
        while len(seen) > MAX_FINGERPRINTS:
            seen.popitem(last=False)

    def _refresh_keys(self, incoming: copilot_rules.Incoming) -> None:
        live = self._live(incoming.conv_key)
        if live and incoming.notif_key not in live.notif_keys:
            weak = {incoming.notif_key} if incoming.weak else set()
            self._put(live, notif_keys=live.notif_keys | {incoming.notif_key}, weak_keys=live.weak_keys | weak)

    def _apply(self, incoming: copilot_rules.Incoming, fresh: tuple[str, ...], sensitive: bool, number: str,
               names: frozenset[str] | None, quiet_s: float | None = None) -> None:
        """Texte nouveau d'une conversation : dossier existant complété, ou dossier créé. `quiet_s` : calme de ce
        texte (PUSH_QUIET_S pour une poussée, QUIET_S pour le sondage)."""
        live = self._live(incoming.conv_key)
        quiet = QUIET_S if quiet_s is None else quiet_s
        if sensitive:
            log.info("copilote : filtré (sensible, %s)", incoming.package)
            if live:
                self._finish(live, State.CANCELLED)
            return
        keys = frozenset({incoming.notif_key})
        if live:
            updated = self._add_text(live, fresh, keys=keys, weak=keys if incoming.weak else frozenset(),
                                     quiet_s=quiet, context=incoming.context)
            joined = "\n".join(updated.texts)
            if policy.looks_sensitive_message(updated.sender, joined, updated.package, names):
                log.info("copilote : filtré (sensible, %s)", updated.package)
                self._finish(updated, State.CANCELLED)
                return
            self._note_recent(updated, incoming.notif_key)
            copilot_triage.ledger_for_briefing(self, incoming, updated.id)
            return
        now = self._clock()
        briefing = Briefing(
            id=self._new_id(), kind="message", conv_key=incoming.conv_key, notif_keys=keys,
            package=incoming.package, sender=incoming.sender, digits=_digits(number)[-KEY_DIGITS:], number=number,
            digits_source=self_accounts.DIGITS_DEDUCED if _digits(number) else "",   # titre de notification : jamais sûr
            missing=0, withheld=False, texts=fresh[-MAX_TEXTS:], missed=0, first_at=now, last_at=now, call_at=0.0,
            state=State.COLLECTING, dirty=False, analysis=None, rev=0, final_at=0.0,
            weak_keys=keys if incoming.weak else frozenset(), context=_merge_context((), incoming.context),
            quiet_s=quiet,
        )
        self._briefings[briefing.id] = briefing
        self._touch()
        log.info("copilote : dossier %s créé (message, %s)", briefing.id, briefing.package)
        self._journal("recu", briefing)
        self._note_recent(briefing, incoming.notif_key)
        self.tally.note_model()
        copilot_triage.ledger_for_briefing(self, incoming, briefing.id)

    def _note_recent(self, briefing: Briefing, newest_key: str) -> None:
        """Index des messages reçus (lot 1.17) : personne, nom, paquet, clés fortes (la plus récente d'abord), heure,
        numéro. Jamais de texte ; jamais d'exception vers la veille."""
        if self._recent is None:
            return
        try:
            identity = people.resolve(briefing.sender, briefing.digits, briefing.package,
                                      self.cached_contacts() or None)
            self._recent.note(reply_route.RecentEntry(identity.id, identity.name, briefing.package,
                                                      reply_keys(briefing, newest_key), self._clock(),
                                                      briefing.number))
        except Exception as error:
            log.error("copilote : index des messages reçus en échec (%s)", type(error).__name__)

    @staticmethod
    def _still_shown(briefing: Briefing, keys: frozenset[str], shown: dict[str, str]) -> bool:
        """Au moins une clé du dossier est encore affichée. Dès qu'une clé à tag rempli est connue, les clés de résumé
        (communes à tout WhatsApp) ne comptent plus ; sinon une clé de résumé ne compte que sous le même titre."""
        strong = briefing.notif_keys - briefing.weak_keys
        if strong:
            return bool(strong & keys)
        return any(key in keys and shown.get(key) == briefing.sender for key in briefing.notif_keys)

    def _check_missing(self, keys: frozenset[str], shown: dict[str, str]) -> None:
        for briefing in list(self._briefings.values()):
            if briefing.kind != "message" or briefing.state in FINAL_STATES or not briefing.notif_keys:
                continue
            if self._still_shown(briefing, keys, shown):
                if briefing.missing:
                    self._put(briefing, missing=0)
            elif briefing.missing + 1 >= MISSING_PASSES:
                self._finish(briefing, State.CANCELLED)
            else:
                self._put(briefing, missing=briefing.missing + 1)

    # ------------------------------------------------------------ appels
    def wants_call_log(self, items: list[dict]) -> bool:
        keys = frozenset(str(i.get("key") or "%s:%s" % (i.get("packageName"), i.get("id")))
                         for i in items if i.get("packageName") in DIALER_PACKAGES)
        now = self._clock()
        with self._cond:
            changed = keys != self._dialer_keys
            self._dialer_keys = keys
            due = self._last_call_read is None or now - self._last_call_read >= CALL_LOG_MIN_S
            if changed or due:
                self._last_call_read = now
                return True
        return False

    def observe_calls(self, entries: list[dict]) -> None:
        enabled = self.enabled()
        parsed = sorted(((t, e) for e in entries if isinstance(e, dict)
                         for t in [_call_time(e)] if t is not None), key=lambda pair: pair[0])
        now = self._clock()
        with self._cond:
            mark = self._call_mark
            newest = max((t for t, _ in parsed), default=0.0)
            if mark is not None and enabled:
                for when, entry in parsed:
                    self._call_entry(when, entry, mark, now)
            self._call_mark = newest if mark is None else max(mark, newest)
            changed = self._call_mark != mark
            current = self._call_mark
        if changed:
            self._save_mark(current)

    def _call_entry(self, when: float, entry: dict, mark: float, now: float) -> None:
        kind = str(entry.get("type") or "").upper()
        raw = str(entry.get("phone_number") or "")
        digits = _digits(raw)
        masked = len(digits) < MASKED_DIGITS
        key = "call|" + hashlib.sha256((("" if masked else digits[-KEY_DIGITS:])).encode()).hexdigest()[:16]
        live = self._live(key)
        if kind == "MISSED":
            if when <= mark or now - when > EXPIRY_S:
                return
            if live:
                self._add_text(live, (), missed_delta=1, call_at=when)
                return
            name = str(entry.get("name") or "").strip()
            name = "" if masked or name.upper() == "UNKNOWN" or _digits(name) == digits else name[:120]
            briefing = Briefing(
                id=self._new_id(), kind="call", conv_key=key, notif_keys=frozenset(), package="", sender=name,
                digits="" if masked else digits[-KEY_DIGITS:], number="" if masked else raw, missing=0,
                digits_source="" if masked else self_accounts.DIGITS_CALL,
                withheld=False, texts=(), missed=1, first_at=now, last_at=now, call_at=when,
                state=State.COLLECTING, dirty=False, analysis=None, rev=0, final_at=0.0,
            )
            self._briefings[briefing.id] = briefing
            self._touch()
            log.info("copilote : dossier %s créé (appel)", briefing.id)
            self._journal("recu", briefing)
        elif live and when > live.call_at and (kind == "OUTGOING" or (kind == "INCOMING" and _duration_s(
                entry.get("duration")) > 0)):
            self._finish(live, State.CANCELLED)

    # ------------------------------------------------------------ poussée (POST /api/copilot/notify)
    # Le gestionnaire HTTP ne fait que `queue_push` (valider, mettre en file, réveiller) : jamais Termux, jamais de
    # fichier, jamais d'événement. La veille (`watch_notifications`) appelle `process_pushes` dans son propre fil.
    def queue_push(self, payload: dict) -> None:
        with self._push_lock:
            self._pushes.append(payload)
        self._push_event.set()

    def wake(self) -> None:
        """Réveille la veille (relecture demandée, changement d'accès) sans poussée."""
        self._push_event.set()

    def wait_push(self, timeout: float) -> bool:
        """Attend une poussée (ou le délai). Vrai si une poussée a réveillé l'attente."""
        woke = self._push_event.wait(max(0.0, timeout))
        self._push_event.clear()   # avant de vider la file : une poussée arrivée ensuite réveillera la prochaine attente
        return woke

    def quiet_deadline_s(self) -> float:
        """Secondes avant la prochaine fin de calme d'un dossier en collecte (0 si dépassée, très grand s'il n'y en a pas)."""
        now = self._clock()
        with self._cond:
            waits = [b.last_at + b.quiet_s - now for b in self._briefings.values() if b.state is State.COLLECTING]
        return max(0.0, min(waits)) if waits else NO_DEADLINE_S

    def mark_call_read(self) -> None:
        """Le journal d'appels vient d'être lu hors cadence (événement `call`) : la cadence repart d'ici."""
        with self._cond:
            self._last_call_read = self._clock()

    def process_pushes(self) -> bool:
        """Traite les poussées en attente. Vrai si l'une d'elles est un événement `call` (lire le journal d'appels)."""
        call = False
        while True:
            with self._push_lock:
                if not self._pushes:
                    return call
                payload = self._pushes.popleft()
            try:
                call = self._handle_push(payload) or call
            except Exception as error:  # une poussée mal formée ne doit pas arrêter la veille
                log.error("copilote : poussée en échec (%s)", type(error).__name__)

    def _handle_push(self, payload: dict) -> bool:
        if not self.enabled():
            return False
        event = payload.get("event")
        if event == "call":
            return True
        if event == "removed":
            self._push_removed(payload)
        elif event == "posted":
            self._push_posted(payload)
        return False

    def _push_posted(self, payload: dict) -> None:
        """1.48 : niveau, tri et registre AVANT tout dossier (`copilot_triage`) ; l'ancien chemin des messageries y est
        gardé tel quel (`copilot_triage.model_path`)."""
        copilot_triage.push_posted(self, payload)

    # ------------------------------------------------------------ 1.48 : registre, économiseur, Google
    def all_known(self, incoming: copilot_rules.Incoming) -> bool:
        """Vrai si CHAQUE texte de la poussée est déjà connu de sa conversation (doublon), sans rien inscrire."""
        with self._cond:
            seen = self._seen.get(incoming.conv_key)
            if not seen:
                return False
            return all(copilot_rules.norm_text(text) and _is_known(seen, copilot_rules.norm_text(text), "push")
                       for text in incoming.texts)

    def hold(self, payload: dict) -> None:
        """Économiseur actif : la poussée attend (mémoire seulement, 50 au plus), reprise à la sortie de l'économiseur."""
        with self._push_lock:
            self._held.append(payload)

    def release_held(self) -> int:
        """Sortie de l'économiseur : les poussées retenues repartent dans la file ; rien d'autre n'est refait."""
        with self._push_lock:
            held, self._held = list(self._held), collections.deque(maxlen=copilot_triage.HELD_MAX)
        for payload in held:
            self.queue_push({**payload, "_replay": True})
        return len(held)

    def queue_mail(self, item: object) -> None:
        copilot_triage.queue_mail(self, item)

    def queue_mail_notice(self, item: object, key: str, level: str) -> None:
        copilot_triage.queue_mail_notice(self, item, key, level)

    def request_gmail_sync(self) -> None:
        trigger = self.gmail_trigger
        if trigger is not None:
            trigger()

    def _push_removed(self, payload: dict) -> None:
        """Une clé FORTE retirée annule le dossier si aucune autre clé forte ne reste ; une clé faible n'annule rien."""
        key, package = payload["key"], payload["package"]
        with self._cond:
            for briefing in list(self._briefings.values()):
                strong = briefing.notif_keys - briefing.weak_keys
                if briefing.state in FINAL_STATES or briefing.package != package or key not in strong:
                    continue
                if strong - {key}:
                    self._put(briefing, notif_keys=briefing.notif_keys - {key})
                else:
                    self._finish(briefing, State.CANCELLED)

    # ------------------------------------------------------------ cycle de vie
    def tick(self) -> None:
        self._refresh_contacts_if_due()
        copilot_triage.tick_reminders(self)   # 1.48 : rappels d'accusé (`important`), jamais pendant l'économiseur
        now = self._clock()
        saver = self.power is not None and self.power.saver
        with self._cond:
            for briefing in list(self._briefings.values()):
                if briefing.state in FINAL_STATES:
                    if now - briefing.final_at >= FINAL_KEEP_S and not (
                            briefing.state is State.DELIVERED and copilot_triage.awaiting_ack(self, briefing)):
                        del self._briefings[briefing.id]
                elif now - briefing.first_at >= EXPIRY_S:
                    self._finish(briefing, State.EXPIRED)
                elif briefing.state is State.COLLECTING and now - briefing.last_at >= briefing.quiet_s:
                    if saver and not copilot_triage.is_important(self, briefing):
                        continue   # économiseur actif : les analyses non `important` attendent la sortie
                    self._put(briefing, state=State.ANALYZING)
                    self._queue.append(briefing.id)
                    self._touch()

    def snapshot(self) -> tuple[copilot_rules.Incoming, ...]:
        with self._cond:
            current = self._snapshot
        names = self._contact_names() if any(i.package in copilot_rules.NAME_CHECKED for i in current) else None
        return tuple(i for i in current if not policy.is_blocked(i.package) and self._allowed(i, names)
                     and not self._sensitive(i, names))

    def next_job(self, stop: threading.Event) -> Briefing | None:
        """Prochain dossier à analyser. Ce fil écrit aussi les notes par personne en attente (jamais une requête)."""
        while not stop.is_set():
            self.flush_notes()
            with self._cond:
                while self._queue:
                    briefing = self._briefings.get(self._queue.popleft())
                    if briefing and briefing.state is State.ANALYZING:
                        return briefing
                if not self._notes:
                    self._cond.wait(JOB_IDLE_WAIT_S)   # `_touch` et `_notes.append` notifient : plus de réveil toutes les 0,5 s
        return None

    def finish_job(self, briefing_id: str, analysis: "Analysis") -> None:
        ready = None
        with self._cond:
            briefing = self._briefings.get(briefing_id)
            if briefing is None or briefing.state is not State.ANALYZING:
                return
            if briefing.dirty:
                self._put(briefing, state=State.COLLECTING, last_at=self._clock(), dirty=False)
                self._touch()
            elif analysis.ignore:
                self._finish(briefing, State.IGNORED)
            else:
                rev = self._touch()
                updated = self._put(briefing, state=State.READY, analysis=analysis, rev=rev, ready_at=self._clock())
                ready = {"id": briefing.id, "kind": briefing.kind}
                log.info("copilote : dossier %s prêt (%s, rev %d)", briefing.id, briefing.kind, rev)
                self._journal("pret", updated, str(getattr(analysis, "summary", "")))
        if ready:
            self._emit("copilot", ready)

    # ------------------------------------------------------------ lecture par l'app
    def bump(self) -> None:
        """Réveille le long sondage (un rappel daté vient d'arriver à échéance : `server` l'ajoute à la liste)."""
        with self._cond:
            self._touch()

    def pending(self, since: int, wait_s: float) -> dict:
        deadline = time.monotonic() + max(0.0, wait_s)
        with self._cond:
            while self._rev <= since:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                self._cond.wait(remaining)
            on = self.enabled()
            config = self._get_config()
            self._drop_unhandled(config)   # 1.69 : une appli décochée entre-temps ne fait plus rien annoncer
            now = self._clock()
            ordered = sorted((b for b in self._briefings.values() if b.state is State.READY),
                             key=lambda b: (b.first_at, int(b.id[1:])))
            return {
                "boot": self.boot, "rev": self._rev, "enabled": on,
                "preparing": sum(b.state in PREPARING_STATES for b in self._briefings.values()) if on else 0,
                "ready": [{"id": b.id, "kind": b.kind, "rev": b.rev, "age_s": int(max(0.0, now - b.ready_at)),
                           "important": copilot_triage.is_important(self, b)}   # 1.48 : l'app en économiseur ne parle que pour eux
                          for b in ordered] if on else [],
                "apps": sorted(copilot_rules.watched_apps(config)),
                "ask_window_s": policy.setting(config, "copilot_ask_window_s"),
            }

    def take_for_delivery(self, briefing_id: str) -> Briefing | None:
        with self._cond:
            self._drop_unhandled(self._get_config())   # 1.69 : appli décochée = écarté en silence, rien n'est remis
            briefing = self._briefings.get(briefing_id)
            if briefing is None or briefing.state is not State.READY:
                return None
            self._finish(briefing, State.DELIVERED, record=False)   # record_delivered l'écrira si la remise réussit
            return briefing

    def restore(self, briefing: Briefing) -> None:
        with self._cond:
            current = self._briefings.get(briefing.id)
            if current is not None and current.state is State.DELIVERED:
                self._put(current, state=State.READY, final_at=0.0, rev=self._touch())

    def others_ready(self, excluding: str) -> int:
        with self._cond:
            return sum(b.state is State.READY and b.id != excluding for b in self._briefings.values())

    def collecting(self) -> bool:
        with self._cond:
            return any(b.state in PREPARING_STATES for b in self._briefings.values())

    def state_of(self, briefing_id: str) -> str:
        with self._cond:
            briefing = self._briefings.get(briefing_id)
        if briefing is None:
            return "none"
        if briefing.state in PREPARING_STATES:
            return "preparing"
        return "ready" if briefing.state is State.READY else "none"

    def _drop_unhandled(self, config: dict) -> int:
        """Annule, sans rien écrire ni dire, les dossiers non finis d'une appli que Clovis ne gère plus (verrou tenu).
        Les dossiers sans paquet (appels) ne dépendent d'aucune appli. Rend le nombre annulé (seul chiffre journalisé)."""
        dropped = [b for b in self._briefings.values()
                   if b.state not in FINAL_STATES and b.package and not notif_levels.handled(config, b.package)]
        for briefing in dropped:
            self._finish(briefing, State.CANCELLED, record=False)
            copilot_triage.on_final(self, briefing, State.CANCELLED)   # registre seulement : ni journal, ni note, ni événement
        if dropped:
            log.info("copilote : %d dossiers annulés (application décochée)", len(dropped))
        return len(dropped)

    def drop_packages(self, packages: "set[str] | frozenset[str]") -> int:
        """Réglage `notif_levels` changé : les dossiers non finis de ces paquets (passés à `ignore`) sont annulés sans
        rien dire. Rend le nombre annulé."""
        if not packages:
            return 0
        with self._cond:
            dropped = [b for b in self._briefings.values() if b.state not in FINAL_STATES and b.package and b.package in packages]
            for briefing in dropped:
                self._finish(briefing, State.CANCELLED, record=False)
                copilot_triage.on_final(self, briefing, State.CANCELLED)   # registre seulement, comme ci-dessus
            if dropped:
                log.info("copilote : %d dossiers annulés (application décochée)", len(dropped))
            return len(dropped)

    def clear(self) -> None:
        with self._cond:
            for briefing in list(self._briefings.values()):
                if briefing.state not in FINAL_STATES:
                    self._finish(briefing, State.CANCELLED, record=False)   # copilote coupé : rien n'est écrit
            self._queue.clear()
