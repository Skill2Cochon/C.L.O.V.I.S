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
ROOT_URL = "https://tasks.googleapis.com/tasks/v1"
TITLE_MAX = 120
NOTES_MAX = 400
LIST_MAX = 30
ID_RE = re.compile(r"[A-Za-z0-9_@.-]{1,128}")
DATE_RE = re.compile(r"\d{4}-\d{2}-\d{2}")


def _list_base(tasklist_id: str = "@default") -> str:
    if not tasklist_id or tasklist_id == "@default":
        return BASE
    if not isinstance(tasklist_id, str) or not ID_RE.fullmatch(tasklist_id):
        raise GoogleError("http_400")
    return f"{ROOT_URL}/lists/{urllib.parse.quote(tasklist_id, safe='')}/tasks"


def list_tasklists(auth: GoogleAuth, limit: int = 20) -> list[dict]:
    """2.0 : liste les listes de tâches Google de l'utilisateur."""
    size = max(1, min(int(limit), 30))
    query = urllib.parse.urlencode({"maxResults": str(size)})
    try:
        _, reply = api_json(auth, "GET", f"{ROOT_URL}/users/@me/lists?{query}")
    except GoogleError as error:
        log.warning("tâches listes : refus (%s)", error.code)
        raise
    rows = [{"id": str(item["id"])[:128], "title": " ".join(str(item.get("title", "")).split())[:TITLE_MAX]}
            for item in (reply.get("items") or []) if isinstance(item, dict) and item.get("id")][:size]
    log.info("tâches : %d listes lues", len(rows))
    return rows


def create_tasklist(auth: GoogleAuth, title: str) -> dict:
    """2.0 : crée une nouvelle liste de tâches Google."""
    clean = " ".join(str(title).split())[:TITLE_MAX]
    if not clean:
        raise GoogleError("http_400")
    try:
        _, created = api_json(auth, "POST", f"{ROOT_URL}/users/@me/lists", {"title": clean})
    except GoogleError as error:
        log.warning("tâches liste création : refus (%s)", error.code)
        raise
    if not created.get("id"):
        raise GoogleError("http_502")
    log.info("tâches : liste créée")
    return {"id": str(created["id"])[:128], "title": clean}


def list_tasks(auth: GoogleAuth, limit: int = 20, tasklist_id: str = "@default") -> list[dict]:
    limit = max(1, min(int(limit), LIST_MAX))
    query = urllib.parse.urlencode({"showCompleted": "false", "maxResults": str(limit)})
    try:
        _, reply = api_json(auth, "GET", f"{_list_base(tasklist_id)}?{query}")
    except GoogleError as error:
        log.warning("tâches : refus (%s)", error.code)
        raise
    rows = []
    for t in (reply.get("items") or []):
        if not isinstance(t, dict) or t.get("status") == "completed" or not t.get("id"):
            continue
        row = {"id": str(t.get("id", "")), "title": str(t.get("title", "")), "due": str(t.get("due", ""))[:10]}
        if isinstance(t.get("notes"), str) and t["notes"].strip():
            row["notes"] = " ".join(t["notes"].split())[:NOTES_MAX]
        link = t.get("webViewLink")
        if isinstance(link, str) and link.startswith(("https://tasks.google.com/", "https://calendar.google.com/")):
            row["url"] = link[:260]   # 2.10 : lien de la tâche (topo en cartes) ; jamais un autre hôte
        rows.append(row)
        if len(rows) >= limit:
            break
    log.info("tâches : %d lues", len(rows))
    return rows


def add_task(auth: GoogleAuth, title: str, due: str | None = None, notes: str | None = None,
             tasklist_id: str = "@default") -> dict:
    clean = " ".join(str(title).split())[:TITLE_MAX]
    if not clean or (due is not None and not DATE_RE.fullmatch(str(due))):
        raise GoogleError("http_400")
    payload: dict = {"title": clean}
    if due:
        payload["due"] = f"{due}T00:00:00.000Z"
    if isinstance(notes, str) and notes.strip():
        payload["notes"] = " ".join(notes.split())[:NOTES_MAX]
    try:
        _, task = api_json(auth, "POST", _list_base(tasklist_id), payload)
    except GoogleError as error:
        log.warning("tâches : refus (%s)", error.code)
        raise
    if not task.get("id"):
        log.warning("tâches : refus (http_502)")
        raise GoogleError("http_502")
    log.info("tâches : tâche créée")
    return {"id": str(task["id"])}


def update_task(auth: GoogleAuth, task_id: str, title: str | None = None, due: str | None = None,
                notes: str | None = None, tasklist_id: str = "@default") -> bool:
    """2.0 : modifie une tâche (titre, échéance ou note)."""
    if not isinstance(task_id, str) or not ID_RE.fullmatch(task_id):
        raise GoogleError("http_400")
    patch: dict = {}
    if title is not None:
        clean = " ".join(str(title).split())[:TITLE_MAX]
        if not clean:
            raise GoogleError("http_400")
        patch["title"] = clean
    if due is not None:
        if not DATE_RE.fullmatch(str(due)):
            raise GoogleError("http_400")
        patch["due"] = f"{due}T00:00:00.000Z"
    if notes is not None:
        patch["notes"] = " ".join(str(notes).split())[:NOTES_MAX]
    if not patch:
        raise GoogleError("http_400")
    try:
        status, _ = api_json(auth, "PATCH", f"{_list_base(tasklist_id)}/{urllib.parse.quote(task_id, safe='')}",
                             patch, allow=(404, 410))
    except GoogleError as error:
        log.warning("tâches modif : refus (%s)", error.code)
        raise
    if status in (404, 410):
        return False
    log.info("tâches : tâche modifiée")
    return True


def complete_task(auth: GoogleAuth, task_id: str, tasklist_id: str = "@default") -> bool:
    """Vrai si la tâche est marquée faite ; faux si elle n'existe plus."""
    if not isinstance(task_id, str) or not ID_RE.fullmatch(task_id):
        raise GoogleError("http_400")
    try:
        status, _ = api_json(auth, "PATCH", f"{_list_base(tasklist_id)}/{urllib.parse.quote(task_id, safe='')}",
                             {"status": "completed"}, allow=(404, 410))
    except GoogleError as error:
        log.warning("tâches : refus (%s)", error.code)
        raise
    if status in (404, 410):
        return False
    log.info("tâches : tâche terminée")
    return True
