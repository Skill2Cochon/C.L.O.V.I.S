"""1.57 : lecture d'un dossier du copilote téléphone verrouillé, selon le réglage `copilot_locked_voice`.

Pur sauf `say_retained`. Même règle que `topo._locked_gate` : en `voix_reconnue`, seule l'attestation EXACTE « accepte »
portée par CETTE requête ouvre ; refuse, éteint, absente ou toute autre forme ferment. Ce n'est pas une authentification :
une voix imitée ou un enregistrement passent. Jamais un texte, un nom ou un contenu dans un journal."""
from __future__ import annotations

import logging
from typing import TYPE_CHECKING

from . import fragment_guard, pc_call

if TYPE_CHECKING:
    from .agent import Agent

log = logging.getLogger("jarvis.copilot")

MODES = ("toujours", "voix_reconnue", "jamais")
RETAINED_SUBJECT = "un message vous attend"


def gate(mode: str, locked: bool, check: object) -> tuple[bool, str]:
    """(bloqué, raison). Téléphone ouvert : (faux, ""). Verrouillé : `toujours` ouvre, `jamais` ferme, `voix_reconnue`
    ouvre seulement sur la chaîne exacte « accepte » (type str). Un mode inconnu se comporte comme `voix_reconnue`."""
    if not locked:
        return False, ""
    if mode == "toujours":
        return False, "toujours"
    if mode == "jamais":
        return True, "jamais"
    if isinstance(check, str) and check == "accepte":
        return False, "voix_reconnue"
    return True, "refus" if isinstance(check, str) and check == "refuse" else "controle_eteint"


def check_class(check: object) -> str:
    """Classe d'une attestation pour le journal : accepte | refuse | eteint | absente | autre (jamais la valeur)."""
    if check is None:
        return "absente"
    if isinstance(check, str) and check in ("accepte", "refuse", "eteint"):
        return check
    return "autre"


def say_retained(agent: "Agent", config: dict, user_said: bool = True) -> int:
    """Dit la phrase fixe (aucun nom, aucun texte) : 202, ou 409 si l'agent démarre, travaille ou attend un accord.
    `user_said` faux : l'événement « user » est déjà émis (« parle » dit à la voix passe par /api/chat)."""
    with agent._state_lock:
        if agent._starting or agent._awaiting_confirmation or not agent._busy.acquire(blocking=False):
            return 409
        try:
            text = pc_call.locked_phrase(config, RETAINED_SUBJECT)
            if user_said:
                agent._emit("user", {"text": "parle", "attachments": []})
            agent._emit("reply", {"text": text, "expects_answer": False})
        finally:
            agent._busy.release()
        agent._emit("idle", {})
    fragment_guard.note_said(agent, False)
    return 202
