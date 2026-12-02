"""Fiche « Moi » : les comptes et alias de l'utilisateur, pour qu'ils ne soient plus pris pour un inconnu.

Sa seconde messagerie, son autre numéro.

Un compte entre dans « Moi » par DEUX voies seulement, jamais par le modèle, un écran ou une notification (règles R1 et
R3 de notes internes) : la page de réglages (`via` « page »), ou le code sur une demande dite
par l'utilisateur (`agent_self`, `via` « voix »). Clé forte seulement : un compte est reconnu par ses numéros (9 derniers
chiffres), jamais par un nom affiché, qu'un tiers peut copier ; un compte sans numéro est refusé (« faible »).

Ce module a deux parties : le magasin `SelfAccounts` (fichier `~/.jarvis/self.json`, 600, écriture atomique) et la
fonction pure `parse_claim` qui lit la phrase de l'utilisateur. Le fichier garde des empreintes de hachage et une
étiquette neutralisée (le nom affiché, donc lisible). Une empreinte n'est pas un secret : un numéro ou un nom se
retrouve en les essayant un par un. La vraie protection est le droit 600 du fichier.
"""
from __future__ import annotations

import hashlib
import json
import logging
import re
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from . import notes, privacy

log = logging.getLogger("jarvis.self")

FILE_NAME = "self.json"
ACCOUNTS_MAX = 8
LABEL_MAX = 40
FILE_MAX = 64 * 1024
VIAS = ("page", "voix")
CLAIM_EXTRA_MAX = 2   # mots qui comptent autorisés en dehors de la formule et du nom
NUMBER_DIGITS = 9     # clé forte : les 9 derniers chiffres d'un numéro
NUMBERS_MAX = 4       # numéros gardés par compte
# Provenance des chiffres d'un dossier du copilote. Seuls les chiffres lus par le code dans une source sûre valent pour
# « Moi » : le journal d'appels, ou l'adresse d'un SMS reçu lue dans le système. Des chiffres déduits du nom affiché
# d'une notification (nom en forme de numéro, ou nom égal à une fiche du carnet) se copient : jamais « Moi ».
DIGITS_CALL = "appel"
DIGITS_SMS = "sms"
DIGITS_DEDUCED = "deduit"
SAFE_DIGITS_SOURCES = frozenset({DIGITS_CALL, DIGITS_SMS})
_HEX32 = re.compile(r"[0-9a-f]{32}")
_FILLERS = frozenset({"hey", "jarvis", "ah", "oh", "ben", "bah", "euh", "alors", "en", "fait", "mais"})
# Fins de phrase reconnues (mots normalisés, sans accents) : « compte » ou « numéro » toujours dit (« moi » seul ne
# suffit pas : c'est une réponse ordinaire à « Êtes-vous présent ? »).
_TAILS = (("mon", "autre", "compte"), ("mon", "deuxieme", "compte"), ("mon", "second", "compte"),
          ("mon", "autre", "numero"), ("mon", "deuxieme", "numero"), ("mon", "second", "numero"))


@dataclass(frozen=True)
class Claim:
    """Ce que la demande affirme : `name` (mots du nom dit, "" si aucun) et `explicit` (la phrase dit « compte » ou
    « numéro », ou nomme quelqu'un : une réponse est due même si rien n'est trouvé)."""
    name: str
    explicit: bool


def parse_claim(request: object) -> Claim | None:
    """« c'est (mon autre compte | mon deuxième compte | mon autre numéro) » ou « <nom> (c'est | est) mon autre
    compte », phrase entière ; une négation, ou plus de 2 mots qui comptent en dehors de la formule et du nom, rend None.
    Les mots d'accord (« oui », « ok ») ne sont jamais pris pour un nom."""
    ws = notes.words(request)
    if not ws or notes.NEGATIONS.intersection(ws):
        return None
    start = 0
    while start < len(ws) and ws[start] in _FILLERS:
        start += 1
    rest = ws[start:]
    tail = next((t for t in _TAILS if len(rest) >= len(t) and tuple(rest[-len(t):]) == t), None)
    if tail is None:
        return None
    body = rest[:len(rest) - len(tail)]
    if body[-2:] == ["c", "est"]:
        name_words = body[:-2]
    elif body[-1:] == ["est"] and len(body) > 1:
        name_words = body[:-1]
    else:
        return None
    name_words = [w for w in name_words if w not in _AGREEMENT]
    named = [w for w in name_words if w not in notes.LINK_WORDS]
    if len(named) > CLAIM_EXTRA_MAX:
        return None
    return Claim(" ".join(name_words), True)


_AGREEMENT = frozenset({"oui", "ouais", "ok", "okay", "d", "accord", "voila"})


def key_of(identity_id: str) -> str:
    """Clé opaque d'un compte pour la page : 32 caractères de hachage de l'identifiant de `people.resolve`."""
    return hashlib.sha256(str(identity_id).encode("utf-8")).hexdigest()[:32]


def number_key(number: object) -> str:
    """Empreinte d'un numéro (9 derniers chiffres) ; "" s'il en a moins : ce n'est pas une clé forte."""
    digits = re.sub(r"\D", "", str(number or ""))[-NUMBER_DIGITS:]
    if len(digits) < NUMBER_DIGITS:
        return ""
    return hashlib.sha256(("n|" + digits).encode("utf-8")).hexdigest()[:32]


def number_keys(numbers: object) -> tuple[str, ...]:
    """Empreintes distinctes des numéros forts de `numbers` (au plus NUMBERS_MAX)."""
    keys = []
    for number in numbers or ():
        key = number_key(number)
        if key and key not in keys:
            keys.append(key)
    return tuple(keys[:NUMBERS_MAX])


class SelfAccounts:
    """Les comptes de l'utilisateur, sur disque. Chaque écriture relit le fichier et le réécrit d'un bloc."""

    def __init__(self, path: Path, clock: Callable[[], float] = time.time) -> None:
        self._path = Path(path)
        self._clock = clock
        self._lock = threading.Lock()

    def _load(self) -> list[dict] | None:
        """Entrées du fichier ([] s'il n'existe pas) ; None s'il est illisible ou trop gros (jamais réécrit)."""
        try:
            if not self._path.exists():
                return []
            if self._path.stat().st_size > FILE_MAX:
                return None
            raw = json.loads(self._path.read_text(encoding="utf-8"))
        except (OSError, ValueError, UnicodeDecodeError) as error:
            log.warning("moi : fichier illisible (%s)", type(error).__name__)
            return None
        items = raw.get("accounts") if isinstance(raw, dict) else None
        if not isinstance(items, list):
            return None
        return [{"key": str(i["key"]), "label": str(i.get("label") or "")[:LABEL_MAX],
                 "added": str(i.get("added") or ""), "via": i.get("via") if i.get("via") in VIAS else "page",
                 "numbers": [n for n in i.get("numbers") or [] if isinstance(n, str) and _HEX32.fullmatch(n)]
                 [:NUMBERS_MAX]}
                for i in items if isinstance(i, dict) and isinstance(i.get("key"), str)]

    def _save(self, accounts: list[dict]) -> bool:
        try:
            privacy.write_atomic(self._path, json.dumps({"version": 1, "accounts": accounts}, ensure_ascii=False,
                                                        indent=1))
            return True
        except OSError as error:
            log.warning("moi : fichier non écrit (%s)", type(error).__name__)
            return False

    def entries(self) -> list[dict]:
        return list(self._load() or [])

    def contains(self, identity_id: str) -> bool:
        """Vrai si la fiche de cet identifiant (page) est déjà dans « Moi »."""
        key = key_of(identity_id)
        return any(a["key"] == key for a in self._load() or [])

    def contains_number(self, number: object) -> bool:
        """Vrai si ce numéro (9 derniers chiffres) est l'un de ceux déclarés dans « Moi ». Seule voie de
        reconnaissance : un nom affiché ne compte jamais (un tiers peut le copier)."""
        wanted = number_key(number)
        return bool(wanted) and any(wanted in a["numbers"] for a in self._load() or [])

    def add(self, identity_id: str, label: str, via: str, numbers: tuple[str, ...] = ()) -> str:
        """"ok", "faible" (aucun numéro de 9 chiffres), "deja", "plein", "fichier" (illisible) ou "ecriture"."""
        key, keys = key_of(identity_id), number_keys(numbers)
        if not keys:
            return "faible"
        with self._lock:
            accounts = self._load()
            if accounts is None:
                return "fichier"
            if any(a["key"] == key or set(keys) & set(a["numbers"]) for a in accounts):
                return "deja"
            if len(accounts) >= ACCOUNTS_MAX:
                return "plein"
            entry = {"key": key, "label": privacy.neutral(label, LABEL_MAX) or "compte",
                     "added": time.strftime("%Y-%m-%dT%H:%M:%S", time.localtime(self._clock())),
                     "via": via if via in VIAS else "page", "numbers": list(keys)}
            return "ok" if self._save([*accounts, entry]) else "ecriture"

    def remove(self, key: str) -> bool:
        with self._lock:
            accounts = self._load()
            if accounts is None or not any(a["key"] == key for a in accounts):
                return False
            return self._save([a for a in accounts if a["key"] != key])
