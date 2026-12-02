"""1.48 L2 : l'outil `notifications` du modèle (comptes et états du registre, jamais un texte), l'accusé de réception
dit à voix haute et l'annulation « annule » d'une action d'office.

Fonctions qui reçoivent l'agent en premier argument. Le registre est `agent._ledger` (posé par le serveur) ; sans lui,
l'outil n'est pas offert. Pour LIRE une notification, le modèle appelle `list_notifications` (inchangé).
"""
from __future__ import annotations

import time
from typing import TYPE_CHECKING, Callable

from . import copilot_rules, notif_ack, notif_ledger, policy
from .agent_prompt import agent_lang
from .i18n import tr

if TYPE_CHECKING:  # pragma: no cover
    from .agent import Agent

TOOL_NAME = "notifications"
ACTIONS = ("list", "detail")
DETAIL_MAX = 20
ACK_SPOKEN = "Noté."

TOOL = {
    "type": "function",
    "function": {
        "name": TOOL_NAME,
        "description": ("Registre des notifications des 7 derniers jours : ce qui a été dit, accusé, rangé ou expiré. "
                        "list : comptes par état et par appli ; detail : les entrées (appli, niveau, état, âge), "
                        "filtrées par state si donné. Aucun texte : pour lire une notification, utilise list_notifications."),
        "parameters": {"type": "object", "properties": {
            "action": {"type": "string", "enum": list(ACTIONS)},
            "state": {"type": "string", "enum": list(notif_ledger.STATES), "description": "Filtre (detail)"},
        }, "required": ["action"]},
    },
}


def _ledger(agent: "Agent") -> "notif_ledger.Ledger | None":
    return getattr(agent, "_ledger", None)


def offered(agent: "Agent") -> bool:
    return _ledger(agent) is not None and policy.copilot_mode(agent._get_config().get("copilot")) == policy.COPILOT_ON


def tools(agent: "Agent") -> list[dict]:
    return [TOOL] if offered(agent) else []


def label_of(agent: "Agent", package: str) -> str:
    resolver: Callable[[str], str] | None = getattr(agent, "_label_of", None)
    if resolver is not None:
        try:
            return resolver(package)
        except Exception:   # un libellé manquant ne casse jamais l'outil
            pass
    return copilot_rules.APP_LABELS.get(package) or package.rsplit(".", 1)[-1].capitalize()


def run(agent: "Agent", args: dict) -> str:
    ledger = _ledger(agent)
    if ledger is None or not offered(agent):
        return "Erreur : le registre des notifications n'est pas disponible."
    action, state = args.get("action"), args.get("state")
    if action not in ACTIONS or (state is not None and state not in notif_ledger.STATES):
        return "Erreur : action ou état inconnu."
    if action == "list":
        return _summary(agent, ledger)
    return _detail(agent, ledger, state)


def _summary(agent: "Agent", ledger: "notif_ledger.Ledger") -> str:
    counts = ledger.counts()
    total = sum(counts.values())
    if not total:
        return "Aucune notification dans le registre."
    head = "Registre : " + ", ".join("%d %s" % (counts[s], s) for s in notif_ledger.STATES if counts[s])
    per_app: dict[str, dict[str, int]] = {}
    for entry in ledger.entries(None, notif_ledger.MAX_ENTRIES):
        bucket = per_app.setdefault(label_of(agent, entry["package"]), {})
        bucket[entry["state"]] = bucket.get(entry["state"], 0) + 1
    lines = ["- %s : %s" % (name, ", ".join("%d %s" % (states[s], s) for s in notif_ledger.STATES if s in states))
             for name, states in sorted(per_app.items())]
    return "\n".join([head, *lines])


def _detail(agent: "Agent", ledger: "notif_ledger.Ledger", state: str | None) -> str:
    rows = ledger.entries(state, DETAIL_MAX)
    if not rows:
        return "Aucune entrée."
    now = int(time.time())
    return "\n".join("- %s | %s | %s | il y a %d min" % (label_of(agent, r["package"]), r["level"], r["state"],
                                                        max(0, now - r["at"]) // 60) for r in rows)


# ---------------------------------------------------------------- accusé de réception

def say_fixed(agent: "Agent", user_text: str, spoken: str) -> bool:
    """Phrase fixe dite par le code (événements `user`, `reply` sans attente de réponse, `idle`) : ni modèle, ni
    historique, ni journal. Faux, rien d'émis, si l'agent est occupé ou attend un accord."""
    with agent._state_lock:
        if agent._starting or agent._awaiting_confirmation or not agent._busy.acquire(blocking=False):
            return False
        try:
            agent._emit("user", {"text": user_text, "attachments": []})
            agent._emit("reply", {"text": spoken, "expects_answer": False})
        finally:
            agent._busy.release()
        agent._emit("idle", {})
    return True


def say_ack(agent: "Agent", text: str) -> bool:
    """« merci », « bien reçu »… après une lecture `important` de moins de 120 s : l'entrée passe `accusee`, « Noté. »
    est dit par le code. Faux, rien d'émis, si ce n'est pas un accusé, s'il n'y a rien à accuser, ou si l'agent est
    occupé ou attend un accord."""
    ledger = _ledger(agent)
    if ledger is None or not notif_ack.is_ack(text, policy.assistant_name(agent._get_config())):
        return False
    if agent.busy or agent.awaiting_confirmation:
        return False
    ident = ledger.ack_latest()
    if not ident:
        return False
    hook = getattr(agent, "_on_ack", None)
    if hook is not None:
        hook(ident)
    say_fixed(agent, text, tr("ack_noted", agent_lang(agent)))
    return True
