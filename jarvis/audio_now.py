"""1.60 : « audio en cours » lancé par Jarvis (mini-lecteur de la page).

`view(desk)` : l'objet que `/api/events` porte dans `audio` (ou None). `control(desk, body)` : `POST /api/audio/control`.
Aucune logique de lecture ici : l'état et les commandes viennent du bureau du topo (`TopoDesk.audio_state` et
`audio_command`), qui pose la même commande que la voix. Jamais un titre, une date lisible ni un contenu : l'identifiant,
un libellé fixe, l'état et des nombres."""
from __future__ import annotations

import logging
import re

from .topo import TopoDesk
from .topo_routes import valid_date

log = logging.getLogger("jarvis.topo")

LABELS = {"topo": "Topo du matin"}
ID_RE = re.compile(r"^topo:(\d{4}-\d{2}-\d{2})$")
ACTIONS = ("pause", "resume", "stop")
INVALID = (400, {"ok": False, "error": "corps invalide"})
NO_DESK = (503, {"ok": False, "error": "audio indisponible"})


def view(desk: "TopoDesk | None") -> "dict | None":
    """Objet « audio en cours », ou None (pas de bureau, rien en lecture ni en pause, ou erreur)."""
    if desk is None:
        return None
    try:
        state = desk.audio_state()
    except Exception as error:  # noqa: BLE001 - la réponse de /api/events ne doit jamais tomber pour la barre
        log.warning("audio : état illisible (%s)", type(error).__name__)
        return None
    if state is None:
        return None
    return {"id": "topo:" + state["date"], "source": "topo", "label": LABELS["topo"], "state": state["state"],
            "position_s": state["position_s"], "age_s": state["age_s"], "duration_s": state["duration_s"]}


def control(desk: "TopoDesk | None", body: object) -> tuple[int, dict]:
    """(statut, corps JSON) d'un appui de la page : `{"id": "topo:AAAA-MM-JJ", "action": "pause"|"resume"|"stop"}`."""
    ident = body.get("id") if isinstance(body, dict) else None
    action = body.get("action") if isinstance(body, dict) else None
    match = ID_RE.fullmatch(ident) if isinstance(ident, str) else None
    if match is None or not isinstance(action, str) or action not in ACTIONS:
        return INVALID
    if not valid_date(match.group(1)):
        return INVALID
    if desk is None:
        return NO_DESK
    return desk.audio_command(action, match.group(1))
