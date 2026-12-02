"""1.41 f : « Clovis t'appelle », côté serveur. Le PC PRÉVIENT l'utilisateur, il ne fait rien faire.

Route `POST /api/pc/call {id, text, priority, pc_name, age_s}` (éteinte : réglages `pc_link` ET `pc_call` à `on`), file
en mémoire seulement : AUCUN texte ni nom du PC sur disque, dans le journal, la mémoire ou l'historique (marqueurs
seulement). Le message est publié comme un dossier `message` d'id `b9` + 8 chiffres, derrière les dossiers et rappels,
un seul à la fois. Journal (`clovis.pc`) : nombres et raisons en vocabulaire fermé, jamais le texte.

Vocabulaire des refus : invalide, lien, code, eveil (400) ; expire (410) ; plage (403) ; doublon (409) ; file, plafond (429).
"""
from __future__ import annotations

import hashlib
import hmac
import logging
import re
import threading
import time
import unicodedata
from collections import OrderedDict, deque
from dataclasses import dataclass
from typing import TYPE_CHECKING, Callable, NamedTuple

from . import fragment_guard, policy
from .agent_prompt import HISTORY_LIMIT
from .memory import Exchange, clean_reply, repair_history

if TYPE_CHECKING:
    from .agent import Agent

log = logging.getLogger("clovis.pc")

RANK_RE = re.compile(r"b9[0-9]{8}")             # ne croise ni les dossiers (« b<n> »), ni les rappels (« b8… »)
ID_RE = re.compile(r"[A-Za-z0-9_-]{1,64}")
NONCE_RE = re.compile(r"[A-Za-z0-9_-]{8,128}")
TEXT_MAX = 160
NAME_MAX = 40
AGE_MAX = 10 ** 7
PRIORITY_MAX = 5
TTL_S = 1800                 # 30 minutes
TTL_PRIORITY_MAX_S = 7200    # 2 heures en priorité 5
QUEUE_MAX = 3
PER_HOUR = 6
HOUR_S = 3600
SEEN_MAX = 1024
HOURS = (8, 22)              # plage fixe, de 8 h à 22 h (22 h exclu)
GUARD_S = 60
ANSWER_ON_PC = "Répondez sur le PC."
USER_MARK = "(message du PC, dit par le serveur)"
SAID_MARK = "[message du PC dit, %d car.]"
SOURCE = "pc"
STATUS = {"invalide": 400, "lien": 400, "code": 400, "eveil": 400, "expire": 410, "plage": 403, "doublon": 409,
          "file": 429, "plafond": 429}

_LINK = re.compile(r"://|www\.|clovis-lien|mailto|\S@\S|[a-z0-9]\.(?:com|net|org|be|fr|io|app|me|ly|co|eu|ch|de|uk|us|info"
                   r"|xyz|link|gl)\b", re.IGNORECASE)
_DIGIT_GAP = re.compile(r"(?<=\d)[\s,;.\-]{1,3}(?=\d)")   # « 12, 34, 56 » : jusqu'à 3 séparateurs entre deux chiffres
_SIX_DIGITS = re.compile(r"\d{6}")
_NUMBER_WORDS = frozenset({"zero", "un", "une", "deux", "trois", "quatre", "cinq", "six", "sept", "huit", "neuf", "dix"})
_ADDRESS = {policy.ADDRESS_MONSIEUR: "Monsieur", policy.ADDRESS_MADAME: "Madame"}


@dataclass(frozen=True)
class Clean:
    """Un appel dont tous les champs sont revalidés."""

    pc_id: str
    text: str
    priority: int
    pc_name: str
    age_s: int


class Outcome(NamedTuple):
    status: int
    reason: str = ""
    rank: str = ""


def refused(reason: str) -> None:
    log.info("pc : refus (%s)", reason)


def _line(value: object, longest: int) -> str | None:
    """Texte d'une ligne : 1 à `longest` caractères après nettoyage des bords, aucun caractère de contrôle."""
    if not isinstance(value, str):
        return None
    text = value.strip()
    if not 1 <= len(text) <= longest or any(unicodedata.category(c) in ("Cc", "Cf") for c in text):
        return None
    return text


_OTHER_ASSISTANTS = (("ok", "google"), ("okay", "google"), ("hey", "google"), ("he", "google"), ("alexa",),
                     ("siri",), ("bixby",))


def _close(word: str, target: str) -> bool:
    """Distance d'édition <= 2 (variantes « jarviss », « jarvice »)."""
    if abs(len(word) - len(target)) > 2:
        return False
    previous = list(range(len(target) + 1))
    for i, a in enumerate(word, 1):
        row = [i]
        for j, b in enumerate(target, 1):
            row.append(min(previous[j] + 1, row[j - 1] + 1, previous[j - 1] + (a != b)))
        previous = row
    return previous[-1] <= 2


def _spelled(words: list[str]) -> str:
    """Les lettres épelées une à une, collées (« J A R V I S » -> « jarvis »)."""
    runs, run = [], ""
    for word in words + [""]:
        if len(word) == 1:
            run += word
        else:
            runs.append(run)
            run = ""
    return " ".join(r for r in runs if len(r) >= 3)


def _wake_word(text: str, name: str) -> bool:
    words = policy.normalize_words(text)
    targets = {"jarvis"} | set(policy.normalize_words(name))
    if set(words) & targets or any(t in _spelled(words).split() for t in targets):
        return True
    if any(len(t) >= 6 and _close(w, t) for w in words for t in targets):   # « jarviss », « jarvice »
        return True
    return any(tuple(words[i:i + len(seq)]) == seq for seq in _OTHER_ASSISTANTS for i in range(len(words)))


def _spelled_code(text: str) -> bool:
    """6 chiffres écrits en lettres de suite (« un deux trois quatre cinq six »)."""
    run = 0
    for word in policy.normalize_words(text):
        run = run + 1 if word in _NUMBER_WORDS else 0
        if run >= 6:
            return True
    return False


def validate(body: object, name: str = "Jarvis") -> tuple[Clean | None, str]:
    """(appel, "") ou (None, raison) : ni lien, ni 6 chiffres de suite (même séparés), ni mot d'éveil, bornes des champs."""
    if not isinstance(body, dict):
        return None, "invalide"
    pc_id, priority, age = body.get("id"), body.get("priority"), body.get("age_s")
    text, pc_name = _line(body.get("text"), TEXT_MAX), _line(body.get("pc_name"), NAME_MAX)
    if (not isinstance(pc_id, str) or not ID_RE.fullmatch(pc_id) or text is None or pc_name is None
            or type(priority) is not int or not 1 <= priority <= PRIORITY_MAX
            or type(age) is not int or not 0 <= age <= AGE_MAX):
        return None, "invalide"
    for field in (text, pc_name):
        if _LINK.search(field):
            return None, "lien"
        if _SIX_DIGITS.search(_DIGIT_GAP.sub("", field)) or _spelled_code(field):
            return None, "code"
        if _wake_word(field, name):
            return None, "eveil"
    return Clean(pc_id, text, priority, pc_name, age), ""


_BARE_NO = frozenset({("non",), ("non", "merci")})


def bare_answer(text: object) -> bool:
    """Vrai pour un « oui » ou un « non » NU : accord exact (`YES_PHRASES`, `bare_agreement`) ou refus sans suite. Une
    demande qui commence par un mot de refus (« arrête la musique », « non appelle Paul ») n'en est pas une."""
    if not isinstance(text, str):
        return False
    return (policy.spoken_verdict(text) is True or policy.bare_agreement(text)
            or tuple(policy.normalize_words(text)) in _BARE_NO)


def hello_proof(key: str, nonce: object) -> str | None:
    """HMAC-SHA256(clé, n) en hexadécimal minuscule, ou None si `n` n'est pas une chaîne de 8 à 128 caractères sûrs."""
    if not isinstance(nonce, str) or not NONCE_RE.fullmatch(nonce):
        return None
    return hmac.new(key.encode("utf-8"), nonce.encode("utf-8"), hashlib.sha256).hexdigest()


class PcCalls:
    """File des appels du PC, en mémoire : 3 au plus, 6 acceptés par heure, un id déjà vu = doublon."""

    def __init__(self, get_config: Callable[[], dict], clock: Callable[[], float] = time.time) -> None:
        self._get_config, self._clock = get_config, clock
        self._lock = threading.Lock()
        self._entries: list[dict] = []
        self._seen: OrderedDict[str, float] = OrderedDict()
        self._accepted: deque[float] = deque()
        self._counter = 0
        self.said_at = 0.0

    def enabled(self) -> bool:
        try:
            config = self._get_config()
        except Exception as error:   # configuration illisible : fonction coupée
            log.warning("pc : configuration illisible (%s)", type(error).__name__)
            return False
        config = config if isinstance(config, dict) else {}
        return policy.setting(config, "pc_link") == "on" and policy.setting(config, "pc_call") == "on"

    def accept(self, call: Clean) -> Outcome:
        now = self._clock()
        remaining = (TTL_PRIORITY_MAX_S if call.priority == PRIORITY_MAX else TTL_S) - call.age_s
        with self._lock:
            self._drop_expired(now)
            reason = self._gate(call, now, remaining)
            if reason:
                refused(reason)
                return Outcome(STATUS[reason], reason)
            self._counter = self._counter % 99999999 + 1
            rank = "b9%08d" % self._counter
            self._entries.append({"id": rank, "pc_id": call.pc_id, "text": call.text, "name": call.pc_name,
                                  "priority": call.priority, "received": now, "expires": now + remaining})
            self._seen[call.pc_id] = now
            while len(self._seen) > SEEN_MAX:
                self._seen.popitem(last=False)
            self._accepted.append(now)
        log.info("pc : appel accepté (%d car., priorité %d)", len(call.text), call.priority)
        return Outcome(202, "", rank)

    def _gate(self, call: Clean, now: float, remaining: int) -> str:
        while self._accepted and now - self._accepted[0] >= HOUR_S:
            self._accepted.popleft()
        if remaining <= 0:
            return "expire"
        if not HOURS[0] <= time.localtime(now).tm_hour < HOURS[1]:
            return "plage"
        if call.pc_id in self._seen:
            return "doublon"
        if len(self._entries) >= QUEUE_MAX:
            return "file"
        return "plafond" if len(self._accepted) >= PER_HOUR else ""

    def _drop_expired(self, now: float) -> None:
        alive = [e for e in self._entries if now < e["expires"]]
        for _ in range(len(self._entries) - len(alive)):
            log.info("pc : expiré")
        self._entries = alive

    def count(self) -> int:
        with self._lock:
            self._drop_expired(self._clock())
            return len(self._entries)

    def rows(self) -> list[dict]:
        """Le plus ancien appel prêt, sous la forme d'un dossier `message` (jamais le texte ni le nom) ; [] si éteint."""
        if not self.enabled():
            return []
        now = self._clock()
        with self._lock:
            self._drop_expired(now)
            oldest = self._entries[0] if self._entries else None
        return [] if oldest is None else [{"id": oldest["id"], "kind": "message", "rev": 1,
                                           "age_s": int(max(0.0, now - oldest["received"]))}]

    def get(self, rank: str) -> dict | None:
        with self._lock:
            self._drop_expired(self._clock())
            return next((dict(e) for e in self._entries if e["id"] == rank), None)

    def finish(self, rank: str) -> dict | None:
        """Retire l'appel (dit) ; None s'il n'existe plus ou a expiré. Un seul « dit » au total."""
        with self._lock:
            self._drop_expired(self._clock())
            entry = next((e for e in self._entries if e["id"] == rank), None)
            if entry is not None:
                self._entries.remove(entry)
            return entry

    def clear(self) -> None:
        """File vidée (réglage coupé) ; les ids déjà vus restent connus."""
        with self._lock:
            self._entries = []

    def note_said(self, moment: float) -> None:
        self.said_at = float(moment)

    def guard_active(self, now: float, replied_at: float) -> bool:
        """Vrai dans les 60 s qui suivent un message du PC dit, tant que Clovis n'a rien dit d'autre depuis : un « oui »
        ou un « non » nu ne répond alors pas à Clovis, il reçoit « Répondez sur le PC. »."""
        return self.said_at > 0 and 0 <= now - self.said_at < GUARD_S and float(replied_at or 0.0) <= self.said_at


# ---------------------------------------------------------------- dire un appel

def _address(config: dict) -> str:
    return _ADDRESS.get(policy.read_setting("address_form", config.get("address_form")), "")


def locked_phrase(config: dict, subject: str) -> str:
    """« Monsieur, <sujet>. Déverrouillez puis dites « Hey Jarvis, parle ». » : aucun nom, aucun texte (U21)."""
    word = _address(config)
    body = "%s. Déverrouillez puis dites « Hey Jarvis, parle »." % subject
    text = (word + ", " + body) if word else body[0].upper() + body[1:]
    return policy.with_name(text, policy.setting(config, "assistant_name"), policy.setting(config, "wake_form"))


def spoken(entry: dict, config: dict) -> str:
    word = _address(config)
    body = "message de %s : %s. %s" % (entry["name"], entry["text"].rstrip(" ."), ANSWER_ON_PC)
    return (word + ", " + body) if word else body[0].upper() + body[1:]


def deliver(agent: "Agent", store: PcCalls, entry: dict, locked: bool) -> int:
    """Dit l'appel : 202, 409 (agent occupé, l'appel reste prêt) ou 404 (disparu). Verrouillé, ou verrou inconnu :
    phrase fixe sans nom ni texte, l'appel reste prêt (livrable par « Hey Jarvis, parle »). Jamais d'écoute de suite :
    `expects_answer` est faux et `pc_call` vaut vrai. Texte, nom : mémoire vive de la file seulement."""
    config = agent._get_config()
    with agent._state_lock:
        if agent._starting or agent._awaiting_confirmation or not agent._busy.acquire(blocking=False):
            return 409
        try:
            if locked:
                text = locked_phrase(config, "votre PC veut vous parler")
                log.info("pc : annoncé verrouillé")
            else:
                said = store.finish(entry["id"])
                if said is None:
                    return 404
                text = clean_reply(spoken(said, config))
                _remember(agent, text)
                log.info("pc : émis")
            agent._emit("reply", {"text": text, "expects_answer": False, "pc_call": True})
        finally:
            agent._busy.release()
        agent._emit("idle", {})
    fragment_guard.note_said(agent, False)
    if not locked:
        store.note_said(agent._replied_at)
    return 202


def _remember(agent: "Agent", text: str) -> None:
    """Historique, journal et mémoire : un marqueur, jamais le texte ni le nom du PC."""
    marker = SAID_MARK % len(text)
    try:
        exchange = agent._new_exchange_id()
        user = {"role": "user", "content": USER_MARK, "_turn": exchange}
        reply = {"role": "assistant", "content": marker, "_turn": exchange}
        agent._history = repair_history([*agent._history, user, reply], HISTORY_LIMIT)
        if agent._journal is not None:
            agent._journal.write("reponse", {"turn": exchange, "text": marker, "expects_answer": False}, src=SOURCE)
        if agent._memory is not None:
            agent._memory.end_turn(agent._history, Exchange(exchange, SOURCE, agent._clock(), USER_MARK, marker, False))
    except Exception as error:   # le message a été dit : la mémoire ne doit pas le défaire
        log.error("pc : mémoire de la livraison en échec (%s)", type(error).__name__)
