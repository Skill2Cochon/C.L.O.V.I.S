"""1.53 : aiguillage des routes /api/routines* vers `RoutineDesk`. Aucune logique ici. Appelé après le contrôle de la clé
d'appairage et de l'hôte (`ClovisHandler`) : sans clé valide, jamais d'ici.

GET  /api/routines                 -> {routines, actions_permises, rev}
GET  /api/routines/get?id=rN       -> {routine}
POST /api/routines/save {routine}  -> 200 | 400 {error, champ} | 404 | 409 {error:"plein"}
POST /api/routines/toggle {id, actif}, /delete {id} (livrée : 409), /reset {}
POST /api/routines/signal {type, etat, genre, sortie_privee, calme[, decalage_min]} -> 202 {ok, pris, raison, id, jour_fait} | 400 (1.57)
"""
from __future__ import annotations

from urllib.parse import parse_qs

from .routines import RoutineDesk

PREFIX = "/api/routines"
ROOT = "/api/routines"
INVALID = (400, {"error": "corps invalide"})
Reply = "tuple[int, dict]"


def handle(desk: "RoutineDesk | None", method: str, path: str, query: str, body: "dict | None") -> "tuple[int, dict] | None":
    """`(statut, charge)`, ou None si le chemin n'est pas une route des routines. Sans bureau : 503."""
    if path != ROOT and not path.startswith(ROOT + "/"):
        return None
    if desk is None:
        return 503, {"error": "routines indisponibles"}
    route = path[len(ROOT):].strip("/")
    if method == "GET":
        if route == "":
            return 200, desk.listing()
        if route == "get":
            ident = parse_qs(query).get("id", [""])[0]
            return desk.get(ident)
        return None
    if method != "POST" or not isinstance(body, dict):
        return INVALID if method == "POST" else None
    if route == "save":
        return desk.save(body.get("routine"))
    if route == "toggle":
        return desk.toggle(body.get("id"), body.get("actif"))
    if route == "delete":
        return desk.delete(body.get("id"))
    if route == "reset":
        return desk.reset()
    if route == "signal":
        return desk.signal(body)
    return None
