"""1.48 L7 et L3 : état de l'économiseur de batterie d'Android (envoyé par l'app) et verrou de veille de secours.

L'économiseur n'a aucun seuil propre à Jarvis : l'app dit seulement `saver: true|false`. Le verrou de veille
(`server_wakelock`, éteint par défaut) n'est posé par le serveur que si l'utilisateur l'a demandé.
"""
from __future__ import annotations

import logging
import subprocess
import threading
from typing import Callable

from . import runtime

log = logging.getLogger("jarvis.power")

LOCK_COMMAND, UNLOCK_COMMAND = "termux-wake-lock", "termux-wake-unlock"
COMMAND_TIMEOUT_S = 5.0


class PowerState:
    """Économiseur actif ou non, et ceux qui veulent savoir quand il change (rappel appelé hors verrou)."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._saver = False
        self._on_change: list[Callable[[bool], None]] = []

    @property
    def saver(self) -> bool:
        with self._lock:
            return self._saver

    def subscribe(self, callback: Callable[[bool], None]) -> None:
        with self._lock:
            self._on_change = [*self._on_change, callback]

    def set(self, saver: bool) -> bool:
        """Retient l'état annoncé par l'app ; vrai s'il a changé. Les abonnés sont prévenus à chaque changement."""
        with self._lock:
            changed = self._saver != bool(saver)
            self._saver = bool(saver)
            listeners = list(self._on_change)
        if changed:
            log.info("énergie : économiseur %s", "actif" if saver else "inactif")
            for callback in listeners:
                try:
                    callback(bool(saver))
                except Exception as error:   # un abonné en échec ne bloque ni l'app ni les autres
                    log.error("énergie : abonné en échec (%s)", type(error).__name__)
        return changed


def _run(command: str) -> str:
    if runtime.server_host() == runtime.HOST_APP:
        return "sans objet"
    try:
        subprocess.run([command], capture_output=True, timeout=COMMAND_TIMEOUT_S, check=False)
    except (FileNotFoundError, PermissionError):
        return "commande absente"
    except (OSError, subprocess.SubprocessError):
        return "commande absente"
    return "posé" if command == LOCK_COMMAND else "retiré"


def apply_wakelock_at_start(wanted: str) -> str:
    """Démarrage du serveur : `on` pose le verrou ; `off` le RETIRE une fois, car le lanceur d'une version précédente
    (1.47) a pu en poser un que Termux tient encore (sans effet s'il n'y en a aucun)."""
    if wanted == "on":
        return apply_wakelock("on")
    return apply_wakelock("off", "on")


def apply_wakelock(wanted: str, previous: str | None = None) -> str:
    """`on` : `termux-wake-lock` ; `off` après `on` : `termux-wake-unlock` ; `off` sans `on` avant : rien. Une ligne de
    journal, rien d'autre. Rend le résultat (« posé », « retiré », « commande absente » ou « »)."""
    if wanted == "on":
        outcome = _run(LOCK_COMMAND)
    elif previous == "on":
        outcome = _run(UNLOCK_COMMAND)
    else:
        return ""
    log.info("verrou de veille : %s", outcome)
    return outcome
