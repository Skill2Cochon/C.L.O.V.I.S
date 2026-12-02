"""Ledger du second accueil : `~/.jarvis/intro.json` (droits 600, écriture atomique, 8 Kio au plus).

Ne contient que des identifiants de fonctions, des états, des dates et des compteurs (voir `intro.empty`) : jamais un
texte de demande, un nom, un numéro ou un paquet. Fichier absent chez un utilisateur déjà installé : créé à la première
lecture avec `migrated = true` ; fichier illisible ou de forme inconnue : repart vide (`migrated` vrai), une ligne au journal.
Tant que l'accueil n'est pas fini (`onboarding_done` off) et que le fichier n'existe pas, le ledger reste virtuel (jamais
écrit) : `start_fresh` le crée, non migré, à la fin de l'accueil.
"""
from __future__ import annotations

import json
import logging
import threading
import time
from pathlib import Path
from typing import Any, Callable

from . import intro, privacy

log = logging.getLogger("jarvis.intro")

FILE_NAME = "intro.json"
MAX_BYTES = 8 * 1024


class IntroStore:
    """Un ledger sur disque, sous verrou. `mutate` applique une fonction pure `(ledger, today) -> (ledger, résultat)`."""

    def __init__(self, path: Path, config: Callable[[], dict], clock: Callable[[], float] = time.time) -> None:
        self._path = path
        self._config = config
        self._clock = clock
        self._lock = threading.Lock()
        self._cache: dict | None = None
        self._virtual = False

    # ------------------------------------------------------------ jour et état de l'accueil
    def today(self) -> str:
        return time.strftime("%Y-%m-%d", time.localtime(self._clock()))

    def now(self) -> float:
        return self._clock()

    def onboarding_done(self) -> bool:
        return self._config().get("onboarding_done") == "on"

    # ------------------------------------------------------------ lecture
    def _read(self) -> dict | None:
        try:
            data = self._path.read_bytes()
        except FileNotFoundError:
            return None
        except OSError as error:
            log.warning("accueil : ledger illisible (%s)", type(error).__name__)
            return {}
        if len(data) > MAX_BYTES:
            return {}
        try:
            ledger = intro.normalize(json.loads(data.decode("utf-8")), self.today())
        except (ValueError, UnicodeDecodeError):
            return {}
        return ledger if ledger is not None else {}

    def _load(self) -> dict:
        """Ledger courant (sous verrou). Absent : migré si l'accueil est fini (créé), sinon virtuel et vide."""
        if self._cache is not None and not (self._virtual and self.onboarding_done()):
            return self._cache   # un ledger virtuel est relu dès que l'accueil est fini
        today = self.today()
        found = self._read()
        if found is None:
            migrated = self.onboarding_done()
            ledger = intro.empty(today, migrated=True)
            self._cache, self._virtual = ledger, not migrated
            if migrated:
                self._write(ledger)
            return ledger
        if found == {}:
            log.warning("accueil : ledger illisible, remis à zéro")
            ledger = intro.empty(today, migrated=True)
            self._cache, self._virtual = ledger, False
            self._write(ledger)
            return ledger
        self._cache, self._virtual = found, False
        return found

    def _write(self, ledger: dict) -> None:
        text = json.dumps(ledger, separators=(",", ":"), ensure_ascii=False) + "\n"
        if len(text.encode("utf-8")) > MAX_BYTES:   # ne peut pas arriver (22 ids) ; dernier filet
            ledger = {**ledger, "held": []}
            text = json.dumps(ledger, separators=(",", ":"), ensure_ascii=False) + "\n"
        try:
            privacy.write_atomic(self._path, text)
        except OSError as error:
            log.warning("accueil : ledger non écrit (%s)", type(error).__name__)

    # ------------------------------------------------------------ API
    def snapshot(self) -> dict:
        """Copie du ledger du jour (compteurs du jour remis à zéro si le jour a changé, sans écrire)."""
        with self._lock:
            return intro.roll_day(self._load(), self.today())

    def mutate(self, change: Callable[[dict, str], tuple[dict, Any]]) -> Any:
        """Applique `change(ledger, today)` ; écrit si le ledger a changé (jamais s'il est virtuel). Rend le résultat."""
        with self._lock:
            today = self.today()
            current = intro.roll_day(self._load(), today)
            updated, result = change(current, today)
            if updated != self._cache:
                self._cache = updated
                if not self._virtual:
                    self._write(updated)
            return result

    def start_fresh(self) -> bool:
        """Fin de l'accueil d'une installation neuve : crée le ledger non migré s'il n'existe pas. Vrai si créé."""
        with self._lock:
            if self._path.exists() or (self._cache is not None and not self._virtual):
                return False
            ledger = intro.empty(self.today(), migrated=False)
            self._cache, self._virtual = ledger, False
            self._write(ledger)
            return True

    def reload(self) -> None:
        """Oublie le cache (tests, fichier remplacé)."""
        with self._lock:
            self._cache, self._virtual = None, False
