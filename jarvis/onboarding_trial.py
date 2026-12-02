"""Verrou de l'essai « Hey Jarvis » de l'accueil (cahier 3.2, F-D5) : drapeau en mémoire vive, jamais sur disque.

Posé par `POST /api/onboarding/trial {"on": true}` (la page le repose toutes les 50 s), effacé seul 60 s après la dernière
pose. Tant qu'il est posé, le serveur refuse (409) toute demande `source = voix` et `/api/copilot/deliver` : rien de ce qui
suit le mot d'éveil n'atteint l'agent ni le copilote pendant l'essai.
"""
from __future__ import annotations

import threading
import time
from typing import Callable

TRIAL_TTL_S = 60.0
TRIAL_MAX_S = 600.0   # 1.61 : durée totale bornée ; au-delà, les poses de la page ne comptent plus (jusqu'à un « off »)


class TrialLock:
    def __init__(self, clock: Callable[[], float] = time.monotonic) -> None:
        self._clock = clock
        self._lock = threading.Lock()
        self._until = 0.0
        self._since = 0.0
        self._capped = False

    def set(self, on: bool) -> None:
        with self._lock:
            now = self._clock()
            if not on:
                self._until, self._since, self._capped = 0.0, 0.0, False
                return
            if self._capped:
                return
            if now >= self._until:   # nouvel essai : la durée totale repart
                self._since = now
            if now - self._since >= TRIAL_MAX_S:
                self._capped, self._until = True, 0.0
                return
            self._until = now + TRIAL_TTL_S

    def active(self) -> bool:
        with self._lock:
            return self._clock() < self._until
