"""Topo autonome (version A) : preuve d'historique d'une lettre d'information, par Gmail, en GET seulement.

Une lettre d'information n'est reconnue que si Gmail confirme, pour l'adresse EXACTE de l'expéditeur : (1) au moins 3 messages
reçus avant aujourd'hui, sur 3 jours locaux différents (q `from:<adresse> older_than:1d`, puis la date de chaque message lu en
métadonnées) ; (2) aucun message envoyé à cette adresse (q `in:sent to:<adresse>`). L'adresse est validée par un motif strict
AVANT d'entrer dans une requête (aucun opérateur Gmail ne peut s'y glisser). Une condition illisible, une erreur Gmail, un
plafond atteint : faux. Plafond : 2 listes par candidate (6 candidates : 12 listes) et, pour la date des messages, au plus
`DAYS_READ` lectures de métadonnées par adresse. Journal : rien.
"""
from __future__ import annotations

import re
import urllib.parse
from datetime import date as Date, datetime
from typing import Callable

from . import gmail
from .google_auth import GoogleError

DAYS_NEEDED = 3
DAYS_READ = 4            # messages lus en métadonnées pour en tirer 3 jours distincts
LISTS_PER_CANDIDATE = 2
ADDRESS = re.compile(r"[A-Za-z0-9][A-Za-z0-9._+-]{0,63}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,62})(?:\.[A-Za-z0-9-]{1,63}){1,4}")
ADDRESS_MAX = 120
Get = Callable[[str, list[tuple[str, str]], tuple[int, ...]], tuple[int, dict]]   # (chemin, requête, statuts permis) -> (statut, JSON)


def address_of(sender: str) -> str | None:
    """Adresse mail STRICTEMENT valide de l'en-tête From (en minuscules), ou None."""
    text = sender.strip()
    found = re.search(r"<([^<>]*)>\s*$", text)
    candidate = (found.group(1) if found else text).strip()
    if len(candidate) > ADDRESS_MAX or not ADDRESS.fullmatch(candidate):
        return None
    return candidate.lower()


class History:
    """Preuves d'une collecte : un exemplaire par lecture des mails. `requests` compte les requêtes réellement faites."""

    def __init__(self, get: Get, today: Date, max_lists: int) -> None:
        self._get, self._today, self._max_lists = get, today, max_lists
        self._cache: dict[str, bool] = {}
        self.lists = 0
        self.requests = 0

    def _list(self, q: str, size: int) -> list[str]:
        self.lists += 1
        self.requests += 1
        _, listing = self._get("/messages", [("q", q), ("maxResults", str(size))], ())
        rows = listing.get("messages")
        if rows is None:
            return []
        if not isinstance(rows, list):
            raise ValueError("liste illisible")
        return [str(row["id"]) for row in rows if isinstance(row, dict) and row.get("id")]

    def _day(self, message: dict) -> Date | None:
        try:
            return datetime.fromtimestamp(int(message["internalDate"]) / 1000).date()
        except (KeyError, TypeError, ValueError, OverflowError, OSError):
            return None

    def _enough_days(self, address: str, ids: list[str]) -> bool:
        days: set[Date] = set()
        for mid in ids[:DAYS_READ]:
            self.requests += 1
            status, message = self._get(f"/messages/{urllib.parse.quote(mid, safe='')}",
                                        [("format", "metadata"), ("metadataHeaders", "From")], (404,))
            if status == 404:
                continue
            day = self._day(message)
            if address_of(gmail.item(message, "perso").sender) == address and day is not None and day < self._today:
                days.add(day)
            if len(days) >= DAYS_NEEDED:
                return True
        return False

    def _prove(self, address: str) -> bool:
        ids = self._list(f"from:{address} older_than:1d", DAYS_READ)
        if len(ids) < DAYS_NEEDED or not self._enough_days(address, ids):
            return False
        return not self._list(f"in:sent to:{address}", 1)

    def is_known_letter(self, sender: str) -> bool:
        """Vrai seulement si TOUTES les preuves sont lues et bonnes. Jamais d'exception."""
        address = address_of(sender)
        if address is None:
            return False
        if address in self._cache:
            return self._cache[address]
        if self.lists + LISTS_PER_CANDIDATE > self._max_lists:
            return False
        try:
            proven = self._prove(address)
        except (GoogleError, ValueError, TypeError, KeyError, AttributeError):
            proven = False
        self._cache[address] = proven
        return proven
