"""Preuve du déverrouillage par l'écran : un seul mécanisme pour les réponses retenues (1.37) et le topo (1.58).

Le pont de l'app refuse `/v1/state` (423 `locked`) quand le téléphone est verrouillé : un écran réellement rendu par le
pont prouve donc qu'il est ouvert. Ne prouvent rien : l'écran du système (clavier de verrouillage, volet), un écran lu
par l'ancien chemin (Portal : il lit aussi un écran verrouillé), une réponse vide, et tout état posté par l'app PENDANT
la lecture (`DeviceLock.stamp` avant, le dernier POST de l'app gagne). Erreur, délai ou doute : on reste verrouillé.

Journal : une ligne fixe, jamais de paquet ni de contenu d'écran.
"""
from __future__ import annotations

import logging
import threading
from typing import Callable

from . import outbox, phone, policy

log = logging.getLogger("jarvis.lock")

SYSTEM_UI = "com.android.systemui"
VERIFY_TIMEOUT_S = 2.0
VERIFIED_LINE = "appareil : déverrouillé (vérifié par l'écran)"


def proves_unlocked(screen: object) -> bool:
    """Écran rendu par le pont, hors écran du système : seule preuve acceptée."""
    package = getattr(screen, "package", "")
    return bool(package) and package != SYSTEM_UI and not getattr(screen, "legacy", False)


def lift_by_screen(lock: outbox.DeviceLock, screen: object, since: float, from_unknown: bool = False) -> bool:
    """Lève le verrou si `screen` le prouve et que l'app n'a rien posté depuis `since`. `from_unknown` : un état
    inconnu (`None`) se lève aussi. Vrai si l'état a changé."""
    if not proves_unlocked(screen):
        return False
    return lock.confirm_unlocked(since) if from_unknown else lock.lift(since)


def verify_unlocked(lock: outbox.DeviceLock, read: Callable[[], object],
                    timeout_s: float = VERIFY_TIMEOUT_S) -> bool:
    """Un seul essai borné : vrai si le téléphone est (ou vient d'être prouvé) déverrouillé. La lecture tourne dans un
    fil à part ; passé `timeout_s`, sa réponse est jetée (elle ne lèvera jamais le verrou après coup)."""
    if lock.locked is False:
        return True
    since = lock.stamp()
    box: dict = {}

    def run() -> None:
        try:
            box["screen"] = read()
        except Exception as error:  # noqa: BLE001 - toute réponse non positive garde le verrou
            box["error"] = type(error).__name__

    worker = threading.Thread(target=run, daemon=True, name="jarvis-lock-check")
    worker.start()
    worker.join(max(0.0, timeout_s))
    if worker.is_alive() or "screen" not in box:
        return False
    if lift_by_screen(lock, box["screen"], since, from_unknown=True):
        log.info(VERIFIED_LINE)
    return lock.locked is False


def screen_verifier(lock: outbox.DeviceLock, get_config: Callable[[], dict],
                    timeout_s: float = VERIFY_TIMEOUT_S) -> Callable[[], bool]:
    """Vérificateur prêt à brancher (bureau du topo). Hors moteur `app` : faux sans lecture (le Portal ne prouve rien)."""
    def verify() -> bool:
        if lock.locked is False:
            return True
        if phone.backend() != policy.PHONE_APP:
            return False
        return verify_unlocked(lock, lambda: phone.read_screen(get_config().get("portal_token", "")), timeout_s)
    return verify
