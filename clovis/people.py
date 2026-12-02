"""Croisement par personne (cahier 1.15 §6, décision 9) : identité d'un correspondant et notes par personne.

`~/.clovis/people.json` : {"version": 1, "people": {id: {"name", "numbers", "channels": {libellé: heure}, "notes":
[{"t", "channel", "summary", "outcome"}]}}}. Jamais le texte reçu : seulement le résumé de l'analyse, masqué par
`privacy.redact`. Les numéros du fichier sont les 9 derniers chiffres des contacts du carnet.

Identité : un contact du carnet (trouvé par numéro ou par nom) donne id = "c:" + sha256(nom simple)[:16] ; toutes les
entrées de même nom simple sont la même personne (deux contacts de nom identique fusionnent). Hors carnet :
"app|nom simple" (pas de croisement possible) ; un expéditeur numérique n'entre jamais dans l'id en clair.

Ce module n'importe ni `copilot` ni `copilot_analysis` (ils l'importent). L'écriture se fait dans le fil d'analyse,
jamais dans une requête HTTP (c'est `Copilot.flush_notes` qui l'appelle).
"""
import copy
import hashlib
import json
import logging
import re
import threading
import time
from pathlib import Path
from typing import Callable, NamedTuple

from . import copilot_rules, policy, privacy

log = logging.getLogger("clovis.people")

MAX_NOTES = 12
MAX_PEOPLE = 500
SUMMARY_MAX = 300
NAME_MAX = 60
SEARCH_MAX = 8
KEY_DIGITS = 9
MIN_DIGITS = 6
OUTCOMES = frozenset({"repondu", "livre", "sans_suite", "annule"})
OUTCOME_LABELS = {"repondu": "répondu", "livre": "livré", "sans_suite": "sans suite", "annule": "annulé"}
_NUMERIC = re.compile(r"[+\d\s().-]+")
UNKNOWN_NUMBER = "numéro inconnu"
MASKED_NUMBER = "numéro masqué"
TIME_FORMAT = "%Y-%m-%dT%H:%M:%S"


class Identity(NamedTuple):
    id: str
    name: str
    numbers: tuple[str, ...]
    known: bool


def _digits9(number: object) -> str:
    return re.sub(r"\D", "", str(number or ""))[-KEY_DIGITS:]


def _plain(sender: str) -> str:
    return policy.plain_name(copilot_rules.plain_title(sender or ""))


def _is_number(text: str) -> bool:
    return bool(_NUMERIC.fullmatch(text.strip())) and len(re.sub(r"\D", "", text)) >= MIN_DIGITS


def _book_entries(book: list[dict] | None) -> list[tuple[str, str, str]]:
    """(nom, nom simple, 9 derniers chiffres) de chaque entrée nommée du carnet."""
    return [(str(c.get("name")).strip(), policy.plain_name(str(c.get("name"))), _digits9(c.get("number")))
            for c in (book or []) if isinstance(c, dict) and str(c.get("name") or "").strip()]


def _find_contact(entries: list[tuple[str, str, str]], plain: str, digits: str) -> tuple[str, str] | None:
    if len(digits) >= MIN_DIGITS:
        for name, simple, number in entries:
            if number == digits:
                return name, simple
    if plain:
        for name, simple, _ in entries:
            if simple == plain:
                return name, simple
    return None


def _wanted_digits(sender: str, digits: str) -> str:
    """9 derniers chiffres du numéro connu, sinon ceux d'un expéditeur numérique, sinon ""."""
    if len(re.sub(r"\D", "", digits or "")) >= MIN_DIGITS:
        return _digits9(digits)
    return _digits9(sender) if _is_number(sender or "") else ""


def resolve(sender: str, digits: str, package: str, book: list[dict] | None) -> Identity:
    """Identité d'un correspondant : `sender` (titre affiché ou nom du journal d'appels), `digits` (numéro connu)."""
    entries = _book_entries(book)
    plain = "" if _is_number(sender or "") else _plain(sender)
    found = _find_contact(entries, plain, _wanted_digits(sender, digits))
    if found:
        name, simple = found
        numbers = tuple(sorted({n for _, s, n in entries if s == simple and len(n) >= MIN_DIGITS}))
        return Identity("c:" + hashlib.sha256(simple.encode("utf-8")).hexdigest()[:16], name[:NAME_MAX], numbers, True)
    app = package or "tel"
    if plain:
        return Identity("%s|%s" % (app, plain), privacy.neutral(sender, 40), (), False)
    seed = _wanted_digits(sender, digits) or "?"
    return Identity("%s|n%s" % (app, hashlib.sha256(seed.encode("utf-8")).hexdigest()[:12]), UNKNOWN_NUMBER, (), False)


def display_name(sender: str, kind: str, digits: str, book: list[dict] | None) -> str:
    """Nom du carnet, sinon le titre affiché neutralisé (≤ 40) ; jamais un numéro."""
    number = _is_number(sender or "")
    found = _find_contact(_book_entries(book), "" if number else _plain(sender), _wanted_digits(sender, digits))
    if found:
        return found[0][:NAME_MAX]
    if number or not (sender or "").strip():
        return UNKNOWN_NUMBER if (kind != "call" or digits or number) else MASKED_NUMBER
    return privacy.neutral(sender, 40)


def _iso(moment: float) -> str:
    return time.strftime(TIME_FORMAT, time.localtime(moment))


def parse_t(stamp: object) -> float | None:
    """Heure (secondes) d'une valeur `t` du fichier, None si illisible."""
    try:
        return time.mktime(time.strptime(str(stamp), TIME_FORMAT))
    except (ValueError, OverflowError):
        return None


def _last_activity(entry: dict) -> float:
    stamps = [*(entry.get("channels") or {}).values(), *(n.get("t") for n in entry.get("notes") or [])]
    return max((parse_t(s) or 0.0 for s in stamps), default=0.0)


class People:
    def __init__(self, path: Path, get_config: Callable[[], dict], clock: Callable[[], float] = time.time) -> None:
        self._path = Path(path)
        self._config = get_config
        self._clock = clock
        self._lock = threading.Lock()
        self._data: dict | None = None

    # ------------------------------------------------------------ disque
    def _load(self) -> dict:
        if self._data is None:
            try:
                raw = json.loads(self._path.read_text(encoding="utf-8"))
                people = raw.get("people") if isinstance(raw, dict) else None
            except (OSError, ValueError):
                people = None
            self._data = {"version": 1, "people": people if isinstance(people, dict) else {}}
        return self._data

    def _save(self, data: dict) -> bool:
        try:
            privacy.write_atomic(self._path, json.dumps(data, ensure_ascii=False, indent=1))
            return True
        except OSError as error:
            log.warning("personnes : fichier non écrit (%s)", type(error).__name__)
            return False

    def _crossing(self) -> bool:
        return policy.setting(self._config(), "copilot_cross") == "on"

    # ------------------------------------------------------------ notes
    def _horizon(self) -> float:
        """Heure en deçà de laquelle une note est trop vieille (`memory_days`)."""
        return self._clock() - policy.setting(self._config(), "memory_days") * 86400

    @staticmethod
    def _fresh(notes: object, horizon: float) -> list[dict]:
        return [n for n in notes or [] if isinstance(n, dict) and (parse_t(n.get("t")) or 0.0) >= horizon]

    def _prune(self, data: dict) -> None:
        horizon = self._horizon()
        for person_id, entry in list(data["people"].items()):
            kept = self._fresh(entry.get("notes"), horizon)
            data["people"][person_id] = {**entry, "notes": kept[-MAX_NOTES:]}
            channels = (entry.get("channels") or {}).values() if isinstance(entry.get("channels"), dict) else ()
            if not kept and not any((parse_t(stamp) or 0.0) >= horizon for stamp in channels):
                del data["people"][person_id]
        extra = len(data["people"]) - MAX_PEOPLE
        if extra > 0:
            oldest = sorted(data["people"], key=lambda pid: _last_activity(data["people"][pid]))[:extra]
            for person_id in oldest:
                del data["people"][person_id]

    def add_note(self, identity: Identity, channel: str, summary: str, outcome: str) -> str | None:
        """Ajoute une note (résumé masqué, jamais le texte reçu). Rend son heure `t`, None si rien n'est écrit.
        Le canal « listen » (écoute muette) est refusé en dur."""
        if str(channel).startswith("listen"):
            log.warning("personnes : refusé (écoute)")
            return None
        if outcome not in OUTCOMES or not self._crossing():
            return None
        stamp = _iso(self._clock())
        text = " ".join(privacy.redact(summary).split())[:SUMMARY_MAX]
        with self._lock:
            data = copy.deepcopy(self._load())
            entry = data["people"].get(identity.id) or {"name": identity.name, "numbers": [], "channels": {}, "notes": []}
            note = {"t": stamp, "channel": channel[:40], "summary": text, "outcome": outcome}
            entry = {"name": identity.name, "numbers": list(identity.numbers),
                     "channels": {**entry.get("channels", {}), channel[:40]: stamp},
                     "notes": [*entry.get("notes", []), note][-MAX_NOTES:]}
            data["people"][identity.id] = entry
            self._prune(data)
            if self._save(data):
                self._data = data
                return stamp
        return None

    def touch_channel(self, identity: Identity, channel: str) -> bool:
        """Lot 1.17 : un envoi réussi par `channel` (libellé d'appli) date ce canal pour la personne. Jamais de texte.
        Rien n'est écrit si le croisement par personne (`copilot_cross`) est coupé."""
        if not self._crossing() or not channel:
            return False
        stamp = _iso(self._clock())
        with self._lock:
            data = copy.deepcopy(self._load())
            entry = data["people"].get(identity.id) or {"name": identity.name, "numbers": [], "channels": {}, "notes": []}
            data["people"][identity.id] = {**entry, "name": identity.name or entry.get("name", ""),
                                           "channels": {**(entry.get("channels") or {}), channel[:40]: stamp}}
            if self._save(data):
                self._data = data
                return True
        return False

    def channels_map(self) -> dict[str, dict[str, str]]:
        """{id de personne: {libellé de canal: heure ISO}} (copie), pour le canal automatique de « réponds à X »."""
        with self._lock:
            return {pid: dict(entry.get("channels") or {}) for pid, entry in self._load()["people"].items()
                    if isinstance(entry, dict) and isinstance(entry.get("channels"), dict)}

    def candidates(self, limit: int = 20) -> list[tuple[str, str]]:
        """(id, nom) des personnes nommées de la fiche, les plus récentes d'abord : propositions de la page « Moi »."""
        with self._lock:
            entries = [(pid, e) for pid, e in self._load()["people"].items() if isinstance(e, dict)]
        named = [(pid, e) for pid, e in entries if str(e.get("name") or "").strip()
                 and e.get("name") not in (UNKNOWN_NUMBER, MASKED_NUMBER)]
        named.sort(key=lambda item: _last_activity(item[1]), reverse=True)
        return [(pid, str(e["name"])[:NAME_MAX]) for pid, e in named[:max(0, limit)]]

    def numbers_of(self, person_id: str) -> tuple[str, ...]:
        """Numéros (9 derniers chiffres) d'une fiche, venus du carnet ; () pour une fiche connue par son seul nom."""
        with self._lock:
            entry = self._load()["people"].get(person_id)
        numbers = entry.get("numbers") if isinstance(entry, dict) else None
        return tuple(str(n) for n in numbers if isinstance(n, str) and len(n) >= KEY_DIGITS) if isinstance(
            numbers, list) else ()

    def set_outcome(self, person_id: str, stamp: str, outcome: str) -> bool:
        if outcome not in OUTCOMES:
            return False
        with self._lock:
            data = copy.deepcopy(self._load())
            entry = data["people"].get(person_id)
            notes = [n for n in (entry or {}).get("notes", []) if n.get("t") == stamp]
            if not notes:
                return False
            notes[-1]["outcome"] = outcome
            if self._save(data):
                self._data = data
                return True
        return False

    def purge(self) -> bool:
        """Maintenance (fil de 6 h) : notes plus vieilles que `memory_days` et personnes en trop effacées du disque,
        même sans nouvelle note. Vrai si le fichier a été réécrit ; rien n'est créé s'il n'existe pas."""
        with self._lock:
            current = self._load()
            data = copy.deepcopy(current)
            self._prune(data)
            if data == current or not self._save(data):
                return False
            self._data = data
            return True

    # ------------------------------------------------------------ lecture
    def get(self, person_id: str) -> dict | None:
        """Copie de la fiche avec ses notes encore valables (`memory_days`) ; None si aucune ne l'est plus."""
        horizon = self._horizon()
        with self._lock:
            entry = self._load()["people"].get(person_id)
            notes = self._fresh(entry.get("notes"), horizon) if isinstance(entry, dict) else []
            return {**copy.deepcopy(entry), "notes": copy.deepcopy(notes)} if notes else None

    def search(self, query: str) -> list[str]:
        """Au plus 8 lignes datées (notes par personne encore valables) dont le nom ou le résumé contient un mot de
        `query`."""
        words = set(policy.normalize_words(query or ""))
        if not words or not self._crossing():
            return []
        horizon = self._horizon()
        found = []
        with self._lock:
            for entry in self._load()["people"].values():
                for note in self._fresh(entry.get("notes"), horizon):
                    haystack = set(policy.normalize_words("%s %s" % (entry.get("name"), note.get("summary"))))
                    if words & haystack:
                        found.append((parse_t(note.get("t")) or 0.0, entry, note))
        found.sort(key=lambda item: item[0], reverse=True)
        return [self._line(when, entry, note) for when, entry, note in found[:SEARCH_MAX]]

    @staticmethod
    def _line(when: float, entry: dict, note: dict) -> str:
        day = time.strftime("%d/%m", time.localtime(when))
        return "%s %s — %s : %s (%s)" % (day, note.get("channel"), entry.get("name"), note.get("summary"),
                                         OUTCOME_LABELS.get(str(note.get("outcome")), note.get("outcome")))
