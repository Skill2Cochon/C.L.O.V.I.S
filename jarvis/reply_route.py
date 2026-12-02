"""Canal automatique de « réponds à X » (lot 1.17, notes internes §2) : règle pure et index des messages reçus.

`choose_channel` : 1. la personne (nom simple égal au nom complet ou au premier mot, sinon le seul nom à ratio ≥ 0,80 ;
deux personnes possibles = une question) ; 2. le canal de son dernier message entrant de moins de `hours` heures ;
3. sinon le canal le plus récent de people.json ; 4. sinon une question. Une appli nommée par l'utilisateur gagne toujours.
`RecentIndex` ne garde jamais de texte : id de personne, nom, paquet, clés de notification, heure, numéro.
"""
import collections
import difflib
import re
import threading
from dataclasses import dataclass
from typing import Mapping

from . import copilot_rules, people, policy

SMS_PACKAGE = copilot_rules.GOOGLE_MESSAGES
MAX_PEOPLE = 200
MAX_PACKAGES = 6          # canaux retenus par personne dans l'index
FUZZY_RATIO = 0.80
ASK_CHANNEL = "Par SMS ou par WhatsApp ?"
PHONE_LABEL = "telephone"
# Mots dits par l'utilisateur -> paquet (« sur Telegram », « par SMS »). Comparés après policy.plain_name.
APP_WORDS = {
    **{policy.plain_name(label): package for package, label in copilot_rules.APP_LABELS.items()},
    "sms": SMS_PACKAGE, "texto": SMS_PACKAGE, "message": SMS_PACKAGE, "messages": SMS_PACKAGE,
    PHONE_LABEL: SMS_PACKAGE, "whats app": "com.whatsapp", "mail": copilot_rules.GMAIL,
    "courriel": copilot_rules.GMAIL,
}


@dataclass(frozen=True)
class RecentEntry:
    person_id: str
    name: str
    package: str
    keys: tuple[str, ...]
    at: float
    number: str = ""


@dataclass(frozen=True)
class ReplyTarget:
    """Destinataire choisi ; `question` non vide = une seule question à poser, rien d'autre n'est choisi."""

    name: str = ""
    person_id: str = ""
    package: str = ""
    keys: tuple[str, ...] = ()
    number: str = ""
    via: str = ""          # "app" | "recent" | "people" | "briefing" | ""
    question: str = ""


class RecentIndex:
    """Derniers messages ENTRANTS par personne (mémoire, 200 personnes, jamais de texte)."""

    def __init__(self) -> None:
        self._guard = threading.Lock()
        self._people: collections.OrderedDict[str, dict[str, RecentEntry]] = collections.OrderedDict()

    def note(self, entry: RecentEntry) -> None:
        with self._guard:
            channels = dict(self._people.pop(entry.person_id, {}))
            channels[entry.package] = entry
            if len(channels) > MAX_PACKAGES:
                channels = dict(sorted(channels.items(), key=lambda item: item[1].at)[-MAX_PACKAGES:])
            self._people[entry.person_id] = channels
            while len(self._people) > MAX_PEOPLE:
                self._people.popitem(last=False)

    def entries(self) -> tuple[RecentEntry, ...]:
        """Le dernier message de chaque personne, du plus récent au plus ancien."""
        with self._guard:
            latest = [max(channels.values(), key=lambda e: e.at) for channels in self._people.values() if channels]
        return tuple(sorted(latest, key=lambda e: e.at, reverse=True))

    def of(self, person_ids: frozenset[str] | set[str]) -> tuple[RecentEntry, ...]:
        """Tous les canaux connus de ces ids, du plus récent au plus ancien."""
        with self._guard:
            found = [e for pid in person_ids for e in self._people.get(pid, {}).values()]
        return tuple(sorted(found, key=lambda e: e.at, reverse=True))


def app_package(app: str) -> str | None:
    """Paquet d'une appli nommée par l'utilisateur (« WhatsApp », « par SMS », « com.whatsapp ») ; None si inconnue."""
    raw = (app or "").strip()
    if raw in copilot_rules.APP_LABELS:
        return raw
    plain = policy.plain_name(raw)
    for prefix in ("par ", "sur ", "via ", "dans ", "en "):
        if plain.startswith(prefix):
            plain = plain[len(prefix):]
    return APP_WORDS.get(plain)


@dataclass(frozen=True)
class _Candidate:
    plain: str
    name: str
    ids: frozenset[str]
    number: str
    book_numbers: frozenset[str] = frozenset()   # numéros du carnet sous CE nom complet (9 derniers chiffres)


def _digits9(number: str) -> str:
    digits = re.sub(r"\D", "", number or "")
    return digits[-9:] if len(digits) >= 6 else ""


def _candidates(recent: RecentIndex, book: list[dict] | None) -> dict[str, _Candidate]:
    """Personnes connues, regroupées par nom simple (index des messages reçus, puis carnet). Deux fiches du carnet au
    même nom complet restent visibles par `book_numbers` : plusieurs numéros = personne ambiguë (une question)."""
    found: dict[str, _Candidate] = {}

    def add(name: str, person_id: str, number: str, from_book: bool) -> None:
        plain = policy.plain_name(name)
        if not plain:
            return
        old = found.get(plain) or _Candidate(plain, name, frozenset(), "")
        short = _digits9(number) if from_book else ""
        found[plain] = _Candidate(plain, old.name, old.ids | {person_id}, old.number or number,
                                  old.book_numbers | ({short} if short else set()))

    for entry in recent.entries():
        add(entry.name, entry.person_id, entry.number, False)
    for contact in book or []:
        name = str(contact.get("name") or "").strip() if isinstance(contact, dict) else ""
        if name:
            add(name, people.resolve(name, "", "", book).id, str(contact.get("number") or ""), True)
    return found


def _same_name_question(person: _Candidate) -> str:
    ends = sorted(n[-4:] for n in person.book_numbers)
    return "Vous avez plusieurs contacts %s : lequel (numéro finissant par %s) ?" % (person.name, " ou ".join(ends))


def _ambiguous(person: _Candidate, number: str) -> bool:
    """Vrai si le carnet a plusieurs numéros sous ce nom complet et que `number` (celui qui a écrit) n'en désigne
    aucun : la réponse pourrait partir chez l'autre personne."""
    return len(person.book_numbers) > 1 and _digits9(number) not in person.book_numbers


def _match(wanted: str, candidates: dict[str, _Candidate]) -> list[_Candidate]:
    exact = [c for c in candidates.values() if wanted in (c.plain, c.plain.split()[0])]
    if exact:
        return exact
    scored = []
    for candidate in candidates.values():
        ratio = max(difflib.SequenceMatcher(None, wanted, candidate.plain).ratio(),
                    difflib.SequenceMatcher(None, wanted, candidate.plain.split()[0]).ratio())
        if ratio >= FUZZY_RATIO:
            scored.append(candidate)
    return scored


def _fresh(entries: tuple[RecentEntry, ...], now: float, hours: int) -> tuple[RecentEntry, ...]:
    return tuple(e for e in entries if now - e.at < hours * 3600)


def _people_package(channels: Mapping[str, str] | None) -> str | None:
    """Paquet du canal le plus récent de people.json (`channels` : libellé -> heure ISO, triable)."""
    for label, _ in sorted((channels or {}).items(), key=lambda item: str(item[1]), reverse=True):
        package = APP_WORDS.get(policy.plain_name(label))
        if package:
            return package
    return None


def _wire_number(package: str, message_number: str, book_number: str) -> str:
    """Numéro de la cible (relecture 2, M2-bis) : celui DU MESSAGE reçu ; le numéro du carnet ne le remplace que par SMS
    et dans les messageries où le nom affiché vient du carnet. Ailleurs (Telegram…), un nom d'expéditeur qui ressemble à
    un contact ne prend jamais le numéro de ce contact : la cible reste inconnue."""
    return message_number or (book_number if package in policy.BOOK_NAME_PACKAGES else "")


def _pick_person(matches: list[_Candidate]) -> _Candidate | None:
    """Une seule personne, sinon None : deux personnes possibles = UNE question (spec §2.1), même si une seule a
    écrit récemment (l'envoi peut partir sans carte en `sur_demande` : pas de choix silencieux)."""
    return matches[0] if len(matches) == 1 else None


def choose_channel(name: str, app: str, recent: RecentIndex, people_channels: Mapping[str, Mapping[str, str]],
                   book: list[dict] | None, now: float, hours: int, auto: bool = True) -> ReplyTarget:
    """Destinataire et canal de « réponds à <name> » (voir l'en-tête du module). `auto` = réglage
    `reply_auto_channel` : faux, les étapes 2 et 3 sont sautées (question)."""
    wanted = policy.plain_name(name or "")
    if not wanted:
        return ReplyTarget(question="À qui dois-je répondre ?")
    matches = _match(wanted, _candidates(recent, book))
    if not matches:
        return ReplyTarget(question="Je ne trouve pas %s : quel est son nom complet ?" % name.strip()[:40])
    person = _pick_person(matches)
    if person is None:
        first, second = matches[0], matches[1]
        return ReplyTarget(question="%s ou %s ?" % (first.name, second.name))
    entries = recent.of(person.ids)
    fresh = _fresh(entries, now, hours)
    number = person.number
    base = dict(name=person.name, person_id=sorted(person.ids)[0], number=number)
    if (app or "").strip():
        package = app_package(app)
        if package is None:
            return ReplyTarget(question=ASK_CHANNEL)
        same = next((e for e in fresh if e.package == package), None)
        if _ambiguous(person, same.number if same else ""):
            return ReplyTarget(question=_same_name_question(person))
        return ReplyTarget(**{**base, "number": _wire_number(package, same.number if same else "", number)},
                           package=package, keys=same.keys if same else (), via="app")
    if not auto:
        return ReplyTarget(question=ASK_CHANNEL)
    if fresh:
        latest = fresh[0]
        if _ambiguous(person, latest.number):
            return ReplyTarget(question=_same_name_question(person))
        return ReplyTarget(**{**base, "number": _wire_number(latest.package, latest.number, number)},
                           package=latest.package, keys=latest.keys, via="recent")
    if _ambiguous(person, ""):
        return ReplyTarget(question=_same_name_question(person))
    for person_id in sorted(person.ids):
        package = _people_package(people_channels.get(person_id))
        if package:
            return ReplyTarget(**{**base, "number": _wire_number(package, "", number)}, package=package, via="people")
    return ReplyTarget(question=ASK_CHANNEL)
