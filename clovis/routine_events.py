"""1.57 : décision pure d'un signal de l'app (chargeur, casque, premier déverrouillage) pour une routine. Aucun fichier,
aucun réseau, aucun journal. Contrat : notes internes § 4."""
from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime
from typing import Mapping

from . import routine_rules as rules

RATE_MAX = 20            # signaux par fenêtre de RATE_WINDOW_S ; au-delà : `debit`
RATE_WINDOW_S = 60.0
CONDITION_REFUSALS = frozenset({"jour", "heure", "deja_fait"})   # refus de conditions : une autre routine du même événement peut passer
REBOUND_S = 3600.0       # même routine lancée par un événement il y a moins d'une heure : `rebond`


@dataclass(frozen=True)
class EventState:
    """Dernier lancement par événement (horodatage) et dernier jour servi pour `deverrouillage_jour`, par routine."""

    last_run: Mapping[str, float] = field(default_factory=dict)
    unlock_day: Mapping[str, str] = field(default_factory=dict)

    def with_run(self, ident: str, ts: float, day: str, unlock: bool) -> "EventState":
        """Copie avec ce lancement ; l'original ne change pas."""
        unlocked = {**self.unlock_day, ident: day} if unlock else dict(self.unlock_day)
        return EventState({**self.last_run, ident: ts}, unlocked)


def decide(routine: "dict | None", signal: dict, now: datetime, state: EventState, locked: bool, busy: bool) -> str:
    """`lancee` ou la raison du refus, dans l'ordre : calme, aucune, conditions (jour, heure, deja_fait), deja_fait
    (déverrouillage déjà servi aujourd'hui), rebond, verrou_prive, sortie, occupe."""
    if signal.get("calme"):
        return "calme"
    if routine is None:
        return "aucune"
    ident, today = routine["id"], now.date().isoformat()
    last = state.last_run.get(ident)
    ran_today = last is not None and datetime.fromtimestamp(last, now.tzinfo).date().isoformat() == today
    why = rules.conditions_ok(routine["conditions"], now, ran_today)
    if why:
        return why
    if signal.get("type") == "deverrouillage_jour" and state.unlock_day.get(ident) == today:
        return "deja_fait"
    if last is not None and now.timestamp() - last < REBOUND_S:
        return "rebond"
    kinds = {action["type"] for action in routine["actions"]}
    if locked and kinds & set(rules.PRIVATE_ACTIONS):
        return "verrou_prive"
    if locked and not signal.get("sortie_privee") and kinds & set(rules.SPOKEN_ACTIONS):
        return "sortie"
    return "occupe" if busy else "lancee"
