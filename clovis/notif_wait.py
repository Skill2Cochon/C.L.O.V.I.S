"""1.48 L3 : le canal d'attente unique `GET /api/wait` (copilote, boîte d'envoi, niveaux, économiseur) sans réveil
périodique : une seule requête longue (300 s au plus) que tout changement réveille.

`Waker` est le seul point de réveil : le copilote, la boîte d'envoi, les réglages de niveaux et l'économiseur le
`poke()`. L'attente ne tient aucun verrou d'une source. Aucun texte ici : des numéros de révision et des paquets.
"""
from __future__ import annotations

import json
import math
import threading
import time
import zlib
from typing import Callable

MAX_WAIT_S = 300.0
NO_REV = -1


class Waker:
    """Compteur de réveils : `wait` rend dès qu'il a changé depuis `seen`, ou à l'échéance."""

    def __init__(self) -> None:
        self._cond = threading.Condition()
        self._ticks = 0

    def poke(self) -> None:
        with self._cond:
            self._ticks += 1
            self._cond.notify_all()

    def ticks(self) -> int:
        with self._cond:
            return self._ticks

    def wait(self, seen: int, timeout: float) -> int:
        with self._cond:
            if self._ticks == seen and timeout > 0:
                self._cond.wait(timeout)
            return self._ticks


def levels_rev(apps: dict) -> int:
    """Révision des niveaux : empreinte stable du dict (le même dict donne le même nombre, même après un redémarrage)."""
    return zlib.crc32(json.dumps(apps, sort_keys=True).encode("utf-8")) & 0x7FFFFFFF   # 31 bits : l'app lit un int signé (org.json tronque au-delà)


def parse(params: dict) -> tuple[dict[str, int], float] | None:
    """({copilot, outbox, levels[, topo]}, délai) ou None (400). Une révision absente vaut « jamais vue » : réponse tout de suite."""
    revs = {}
    try:
        for key in ("copilot", "outbox", "levels"):
            raw = (params.get(key) or [str(NO_REV)])[0]
            revs[key] = int(raw)
        if "topo" in params:   # 1.51 : facultatif ; absent, la partie n'entre pas dans la comparaison (l'app 1.50 garde son rythme)
            revs["topo"] = int((params.get("topo") or [str(NO_REV)])[0])
        if "work" in params:   # 2.15 : état de travail temps réel pour l'aura et la barre d'état
            revs["work"] = int((params.get("work") or [str(NO_REV)])[0])
        wait_s = float((params.get("wait") or ["0"])[0])
    except ValueError:
        return None
    if not math.isfinite(wait_s) or not 0 <= wait_s <= MAX_WAIT_S:
        return None
    return revs, wait_s


def changed(given: dict[str, int], current: dict[str, int]) -> bool:
    return any(given[key] != current[key] for key in current)


def wait_for_change(waker: Waker, given: dict[str, int], read: Callable[[], dict[str, int]], wait_s: float,
                    next_due: Callable[[], float | None] = lambda: None) -> dict[str, int]:
    """Révisions courantes, dès que l'une diffère de `given` ou à l'échéance. `next_due` : secondes avant qu'une tâche
    planifiée de la boîte d'envoi devienne prête (sinon rien ne réveillerait l'attente à cette heure)."""
    deadline = time.monotonic() + wait_s
    while True:
        seen = waker.ticks()
        current = read()
        left = deadline - time.monotonic()
        if changed(given, current) or left <= 0:
            return current
        due = next_due()
        waker.wait(seen, min(left, due if due is not None else left))


def listener_granted(access_desk: object) -> bool:
    """Vrai si l'accès aux notifications de l'app est accordé (`/v1/access`, cache `AccessDesk`) ; inconnu = faux."""
    try:
        state = access_desk.state()
    except Exception:   # le pont peut être absent : on garde alors le sondage de secours
        return False
    return bool(state is not None and dict(state.granted).get("notifications") is True)
