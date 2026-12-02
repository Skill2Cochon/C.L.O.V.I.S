"""Écoute muette (1.36) : aiguillage des routes /api/listen/* vers `ListenDesk`. Rien d'autre : pas de logique ici.

GET  state, result?session=&wait=, notes
POST start, text, ping, stop, abort, decide, undo, notes/delete
`handle` rend `(statut, charge utile)`, ou None si le chemin n'est pas une route d'écoute.
"""
from __future__ import annotations

from urllib.parse import parse_qs

from .listen import ListenDesk, Reply

PREFIX = "/api/listen/"
MAX_WAIT_S = 30.0


def _wait(params: dict) -> float:
    try:
        return min(max(float(params.get("wait", ["0"])[0]), 0.0), MAX_WAIT_S)
    except ValueError:
        return 0.0


def _get(desk: ListenDesk, route: str, query: str) -> Reply | None:
    params = parse_qs(query, keep_blank_values=True)   # `?session=` vide reste un filtre (400), pas « toutes les notes »
    if route == "state":
        return desk.state()
    if route == "result":
        return desk.result({"session": (params.get("session") or [None])[0]}, _wait(params))
    if route == "notes":
        return desk.notes(params["session"][0] if "session" in params else None)
    return None


def _post(desk: ListenDesk, route: str, body: dict) -> Reply | None:
    table = {"start": lambda: desk.start(), "text": lambda: desk.text(body), "ping": lambda: desk.ping(body),
             "stop": lambda: desk.stop(body), "abort": lambda: desk.abort(), "decide": lambda: desk.decide(body),
             "undo": lambda: desk.undo_session(body.get("session"), "bouton") if body.get("all") is True else desk.undo(body),
             "notes/delete": lambda: desk.delete_note(body)}
    action = table.get(route)
    return action() if action else None


def handle(desk: ListenDesk | None, method: str, path: str, query: str = "", body: dict | None = None) -> Reply | None:
    if not path.startswith(PREFIX):
        return None
    if desk is None:
        return 503, {"error": "écoute indisponible"}
    route = path[len(PREFIX):]
    reply = _get(desk, route, query) if method == "GET" else _post(desk, route, body or {})
    return reply if reply is not None else (404, {"error": "inconnu"})
