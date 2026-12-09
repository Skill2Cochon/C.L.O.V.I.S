"""Topo autonome (version A) : plafond d'appels au modèle par JOUR RÉEL LOCAL, unique au serveur, persisté.

Le propriétaire paie chaque appel : 40 par jour au plus, quel que soit le topo demandé (la date du topo n'y change rien), quel
que soit le nombre de fabricants créés (reconnexion Google) ou de redémarrages du serveur. Le compteur vit dans un petit fichier
d'état à part, dans le dossier du bureau topo (`TopoDesk.dir`) : `{"date": "AAAA-MM-JJ", "n": nombre}`, 0600, écriture atomique
(`privacy.write_atomic`, comme les autres fichiers d'état). Rien d'autre n'y est écrit : ni texte, ni nom.

`reserve()` se fait AVANT l'appel : un appel qui échoue reste compté (il a pu être facturé). Fichier illisible ou écriture
impossible = plafond considéré atteint pour aujourd'hui ; le lendemain, la date change et le compte repart de zéro. Un
appel du topo = une tentative chez un seul fournisseur (voir `topo_extract.ask` : pas de secours), donc un appel compté
= un appel facturable. Journal : jamais un nombre d'appels ni un contenu.
"""
from __future__ import annotations

import json
import logging
import threading
import time
from datetime import date as Date
from pathlib import Path
from typing import Callable

from . import privacy

log = logging.getLogger("clovis.topo")

DAY_CAP = 40
MANUAL_GRANT = 16
MANUAL_MAX_GRANTS = 4
FILE_NAME = "topo-auto-jour.json"
_SHARED: dict[str, "DayQuota"] = {}
_SHARED_LOCK = threading.Lock()


class DayQuota:
    """Un exemplaire par fichier. `path` None = en mémoire seulement (essais). Sûr entre fils."""

    def __init__(self, path: Path | None, clock: Callable[[], float] = time.time, cap: int = DAY_CAP) -> None:
        self._path, self._clock, self._cap = path, clock, cap
        self._lock = threading.Lock()
        self._memory: tuple[str, int] = ("", 0)
        self._blocked = ""   # jour pour lequel l'écriture a échoué : plafond atteint, seulement en mémoire
        self._manual_grants: tuple[str, int] = ("", 0)

    def _today(self) -> str:
        return Date.fromtimestamp(self._clock()).isoformat()

    def _read(self, today: str) -> int | None:
        """Nombre d'appels déjà faits aujourd'hui ; None si le fichier est illisible."""
        if self._path is None:
            return self._memory[1] if self._memory[0] == today else 0
        try:
            raw = self._path.read_text(encoding="utf-8")
        except FileNotFoundError:
            return 0
        except (OSError, ValueError):
            return None
        try:
            data = json.loads(raw)
            day, count = data["date"], data["n"]
            if set(data) != {"date", "n"} or not isinstance(day, str) or type(count) is not int or count < 0:
                return None
            Date.fromisoformat(day)
        except (ValueError, TypeError, KeyError):
            return None
        if day < today:
            return 0
        return count if day == today else self._cap   # une date future (horloge reculée) : prudence

    def _write(self, today: str, count: int) -> bool:
        if self._path is None:
            self._memory = (today, count)
            return True
        try:
            privacy.write_atomic(self._path, json.dumps({"date": today, "n": count}))
        except OSError:
            return False
        return True

    def used(self) -> int:
        """Appels comptés aujourd'hui (le plafond si le fichier est illisible)."""
        with self._lock:
            today = self._today()
            count = self._read(today)
            return self._cap if count is None or self._blocked == today else count

    def remaining(self) -> int:
        """Appels encore disponibles aujourd'hui sur le plafond courant."""
        return max(0, self._cap - self.used())

    def grant_manual(self, extra: int = MANUAL_GRANT) -> bool:
        """Accorde une marge d'appels pour une relance manuelle depuis l'interface, bornée à `MANUAL_MAX_GRANTS` fois/jour."""
        need = max(1, min(self._cap, int(extra)))
        with self._lock:
            today = self._today()
            if self._blocked == today:
                return False
            count = self._read(today)
            if count is None:
                return False
            if self._cap - count >= need:
                return True
            grants = self._manual_grants[1] if self._manual_grants[0] == today else 0
            if grants >= MANUAL_MAX_GRANTS:
                return False
            if not self._write(today, max(0, self._cap - need)):
                return False
            self._manual_grants = (today, grants + 1)
            return True

    def reserve(self) -> bool:
        """Réserve un appel. Faux = plafond atteint, fichier illisible ou écriture impossible (aucun appel ne doit partir)."""
        with self._lock:
            today = self._today()
            if self._blocked == today:
                return False
            count = self._read(today)
            if count is None:
                log.warning("topo auto : compteur du jour illisible, plafond considéré atteint")
                if not self._write(today, self._cap):
                    self._blocked = today
                return False
            if count >= self._cap:
                return False
            if not self._write(today, count + 1):
                self._blocked = today
                log.warning("topo auto : compteur du jour impossible à écrire, plafond considéré atteint")
                return False
            return True


def shared(directory: Path, clock: Callable[[], float] = time.time) -> DayQuota:
    """Le compteur unique du serveur pour ce dossier (un seul exemplaire par dossier, quel que soit le fabricant)."""
    key = str(Path(directory).resolve())
    with _SHARED_LOCK:
        if key not in _SHARED:
            _SHARED[key] = DayQuota(Path(directory) / FILE_NAME, clock)
        return _SHARED[key]
