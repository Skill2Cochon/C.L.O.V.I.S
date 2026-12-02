"""1.62 C8 : Google Tasks, liste par défaut (`@default`) seulement : lire les tâches à faire, en ajouter une, en marquer
une faite. Adresses relues dans la doc officielle (tasks.insert, tasks.list, tasks.patch) le 29/11/2026 :
`https://tasks.googleapis.com/tasks/v1/lists/{tasklist}/tasks[/{task}]`. Aucune suppression. Journal : codes et nombres,
jamais un titre.
"""
from __future__ import annotations

import logging
import re
import urllib.parse

from .google_auth import GoogleAuth, GoogleError, api_json

log = logging.getLogger("clovis.gtasks")

BASE = "https://tasks.googleapis.com/tasks/v1/lists/@default/tasks"
TITLE_MAX = 120
LIST_MAX = 30
ID_RE = re.compile(r"[A-Za-z0-9_-]{1,128}")
DATE_RE = re.compile(r"\d{4}-\d{2}-\d{2}")


def list_tasks(auth: GoogleAuth, limit: int = 20) -> list[dict]:
    limit = max(1, min(int(limit), LIST_MAX))
    query = urllib.parse.urlencode({"showCompleted": "false", "maxResults": str(limit)})
    try:
        _, reply = api_json(auth, "GET", f"{BASE}?{query}")
    except GoogleError as error:
        log.warning("tâches : refus (%s)", error.code)
        raise
    rows = [{"id": str(t.get("id", "")), "title": str(t.get("title", "")), "due": str(t.get("due", ""))[:10]}
            for t in (reply.get("items") or []) if isinstance(t, dict) and t.get("status") != "completed"
            and t.get("id")][:limit]
    log.info("tâches : %d lues", len(rows))
    return rows


def add_task(auth: GoogleAuth, title: str, due: str | None = None) -> dict:
    clean = " ".join(str(title).split())[:TITLE_MAX]
    if not clean or (due is not None and not DATE_RE.fullmatch(str(due))):
        raise GoogleError("http_400")
    payload = {"title": clean}
    if due:
        payload["due"] = f"{due}T00:00:00.000Z"
    try:
        _, task = api_json(auth, "POST", BASE, payload)
    except GoogleError as error:
        log.warning("tâches : refus (%s)", error.code)
        raise
    if not task.get("id"):
        log.warning("tâches : refus (http_502)")
        raise GoogleError("http_502")
    log.info("tâches : tâche créée")
    return {"id": str(task["id"])}


def complete_task(auth: GoogleAuth, task_id: str) -> bool:
    """Vrai si la tâche est marquée faite ; faux si elle n'existe plus."""
    if not isinstance(task_id, str) or not ID_RE.fullmatch(task_id):
        raise GoogleError("http_400")
    try:
        status, _ = api_json(auth, "PATCH", f"{BASE}/{urllib.parse.quote(task_id, safe='')}",
                             {"status": "completed"}, allow=(404, 410))
    except GoogleError as error:
        log.warning("tâches : refus (%s)", error.code)
        raise
    if status in (404, 410):
        return False
    log.info("tâches : tâche terminée")
    return True
