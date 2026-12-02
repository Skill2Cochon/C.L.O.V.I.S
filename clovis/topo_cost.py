"""Topo autonome § 19.3 et 19.6 (7) : prix datés et plafonds d'argent de la voix payante, persistés.

Même esprit que `topo_quota` : un seul exemplaire par fichier (`shared`), fichier d'état à part en 0600 écrit d'un bloc
(`privacy.write_atomic`), réservation AVANT la requête (une requête partie reste comptée), fichier illisible ou écriture
impossible = plafond atteint, date future (horloge reculée) = prudence. Tout est compté en micro-dollars (entiers).

Plafonds : 0,60 $ par jour et 12 $ par mois. `settle` corrige la réservation sur le coût réel ; il vise le JOUR et le MOIS
où la réservation a été faite (à cheval sur minuit, le compteur du nouveau jour n'est pas touché). Le fichier ne contient
que deux dates et deux nombres : jamais un texte, un nom ou une clé. Journal : rien.
"""
from __future__ import annotations

import json
import re
import threading
import time
from dataclasses import dataclass
from datetime import date as Date
from pathlib import Path
from typing import Callable

from . import privacy

DAY_CAP = 600_000          # 0,60 $
MONTH_CAP = 12_000_000     # 12 $
MARGIN_PERCENT = 130       # réservation = estimation + 30 %
TOKENS_PER_SECOND = 25     # audio
TOKENS_PER_WORD = 2        # texte français, estimé
FILE_NAME = "topo-auto-cout.json"
_MONTH_RE = re.compile(r"^\d{4}-\d{2}$")
_SHARED: dict[str, "CostBook"] = {}
_SHARED_LOCK = threading.Lock()


@dataclass(frozen=True)
class Price:
    """Micro-dollars par million de jetons (9 $/M = 9_000_000)."""
    audio: int
    text: int


PRICE_2026 = Price(audio=9_000_000, text=500_000)
PRICE_2027 = Price(audio=18_000_000, text=1_000_000)   # dès le 01/01/2027


def price(today: Date) -> Price:
    return PRICE_2027 if today >= Date(2027, 1, 1) else PRICE_2026


def _ceil_div(a: int, b: int) -> int:
    return -(-a // b)


def tokens_cost(audio_tokens: int, text_tokens: int, today: Date) -> int:
    """Micro-dollars d'après des jetons."""
    p = price(today)
    return _ceil_div(max(0, int(audio_tokens)) * p.audio + max(0, int(text_tokens)) * p.text, 1_000_000)


def estimate(words: int, seconds: float, today: Date) -> int:
    """Micro-dollars estimés (sans marge) : 25 jetons audio par seconde, 2 jetons de texte par mot."""
    return tokens_cost(int(round(max(0.0, float(seconds)) * TOKENS_PER_SECOND)), max(0, int(words)) * TOKENS_PER_WORD, today)


def padded(micro: int) -> int:
    """Montant réservé : l'estimation majorée de 30 %."""
    return _ceil_div(max(0, int(micro)) * MARGIN_PERCENT, 100)


class CostBook:
    """Un exemplaire par fichier. `path` None = en mémoire seulement (essais). Sûr entre fils."""

    def __init__(self, path: Path | None, clock: Callable[[], float] = time.time) -> None:
        self._path, self._clock = path, clock
        self._lock = threading.Lock()
        self._memory: dict | None = None
        self._pending: list[tuple[str, str, int]] = []   # (jour, mois, montant) réservés, pas encore réglés
        self._blocked = ""

    # -- Lecture et écriture de l'état -----------------------------------------------------------------------------

    def _now(self) -> tuple[str, str]:
        day = Date.fromtimestamp(self._clock()).isoformat()
        return day, day[:7]

    def _raw(self) -> dict | None:
        """État stocké ({"jour","j","mois","m"}), {} s'il n'y en a pas, None s'il est illisible."""
        if self._path is None:
            return dict(self._memory) if self._memory else {}
        try:
            text = self._path.read_text(encoding="utf-8")
        except FileNotFoundError:
            return {}
        except (OSError, ValueError):
            return None
        try:
            data = json.loads(text)
            if not isinstance(data, dict) or set(data) != {"jour", "j", "mois", "m"}:
                return None
            if type(data["j"]) is not int or type(data["m"]) is not int or data["j"] < 0 or data["m"] < 0:
                return None
            if not isinstance(data["jour"], str) or not isinstance(data["mois"], str) or not _MONTH_RE.match(data["mois"]):
                return None
            Date.fromisoformat(data["jour"])
            Date.fromisoformat(data["mois"] + "-01")
        except (ValueError, TypeError):
            return None
        return data

    def _store(self, data: dict) -> bool:
        if self._path is None:
            self._memory = dict(data)
            return True
        try:
            privacy.write_atomic(self._path, json.dumps(data))
        except OSError:
            return False
        return True

    def _view(self, raw: dict, day: str, month: str) -> tuple[int, int]:
        """(jour, mois) en micro-dollars pour `day` : zéro si la date a changé, plafond si elle est dans le futur."""
        if not raw:
            return 0, 0
        spent_day = raw["j"] if raw["jour"] == day else (DAY_CAP if raw["jour"] > day else 0)
        spent_month = raw["m"] if raw["mois"] == month else (MONTH_CAP if raw["mois"] > month else 0)
        return spent_day, spent_month

    # -- API -------------------------------------------------------------------------------------------------------

    def price(self, today: Date) -> Price:
        return price(today)

    def estimate(self, words: int, seconds: float, today: Date) -> int:
        return estimate(words, seconds, today)

    def spent(self) -> tuple[int, int]:
        """(jour, mois) déjà comptés, en micro-dollars ; les plafonds si l'état est illisible ou bloqué."""
        with self._lock:
            day, month = self._now()
            raw = self._raw()
            if raw is None or self._blocked == day:
                return DAY_CAP, MONTH_CAP
            return self._view(raw, day, month)

    def reserve(self, micro_dollars: int) -> bool:
        """Réserve `micro_dollars` AVANT une requête. Faux = plafond (jour ou mois), état illisible ou écriture impossible."""
        amount = max(0, int(micro_dollars))
        with self._lock:
            day, month = self._now()
            if self._blocked == day:
                return False
            raw = self._raw()
            if raw is None:
                self._store({"jour": day, "j": DAY_CAP, "mois": month, "m": MONTH_CAP})   # plafond marqué, se referme seul
                self._blocked = day
                return False
            spent_day, spent_month = self._view(raw, day, month)
            if spent_day + amount > DAY_CAP or spent_month + amount > MONTH_CAP:
                return False
            if not self._store({"jour": day, "j": spent_day + amount, "mois": month, "m": spent_month + amount}):
                self._blocked = day
                return False
            self._pending.append((day, month, amount))
            return True

    def settle(self, reserved: int, real: int) -> None:
        """Remplace la réservation par le coût réel, sur le jour et le mois de la réservation (jamais ceux d'aujourd'hui)."""
        reserved, real = max(0, int(reserved)), max(0, int(real))
        with self._lock:
            now_day, now_month = self._now()
            res_day, res_month = now_day, now_month
            for index, (d, m, amount) in enumerate(self._pending):
                if amount == reserved:
                    res_day, res_month = d, m
                    del self._pending[index]
                    break
            raw = self._raw()
            if not raw or self._blocked == now_day:
                return
            delta = real - reserved
            if raw["jour"] == res_day:
                raw["j"] = max(0, raw["j"] + delta)
            if raw["mois"] == res_month:
                raw["m"] = max(0, raw["m"] + delta)
            if not self._store(raw):
                self._blocked = now_day


def shared(directory: Path, clock: Callable[[], float] = time.time) -> CostBook:
    """Le livre unique du serveur pour ce dossier."""
    key = str(Path(directory).resolve())
    with _SHARED_LOCK:
        if key not in _SHARED:
            _SHARED[key] = CostBook(Path(directory) / FILE_NAME, clock)
        return _SHARED[key]
