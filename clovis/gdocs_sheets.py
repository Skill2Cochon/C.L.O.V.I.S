"""2.0 : Google Docs & Sheets via `drive.file` (portée NON SENSIBLE, zéro audit CASA). Bibliothèque standard seule.

Clovis ne touche qu'aux fichiers qu'il crée lui-même dans `Clovis/Notes` (Google Docs) et `Clovis/Feuilles` (Google Sheets) :
- `create_doc` : crée un Google Doc à partir d'un texte brut (multipart Drive upload converti en Google Doc).
- `create_sheet` : crée une feuille Google Sheets dans `Clovis/Feuilles` avec ligne d'en-têtes optionnelle.
- `append_sheet_row` : ajoute une ligne à une feuille créée par Clovis (`sheets.googleapis.com`, `USER_ENTERED`).
- `list_app_files` : liste les Docs/Sheets créés par Clovis.

Aucune suppression, aucun renommage destructif. Journal : codes et nombres seulement, jamais un titre ni une cellule.
"""
from __future__ import annotations

import json
import logging
import re
import urllib.parse

from . import google_auth, google_upload
from .google_auth import GoogleAuth, GoogleError, api_json
from .google_drive import _q

log = logging.getLogger("clovis.workspace")

FILES_URL = "https://www.googleapis.com/drive/v3/files"
UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name,mimeType,webViewLink"
SHEETS_BASE = "https://sheets.googleapis.com/v4/spreadsheets"
FOLDER_MIME = "application/vnd.google-apps.folder"
DOC_MIME = "application/vnd.google-apps.document"
SHEET_MIME = "application/vnd.google-apps.spreadsheet"
ROOT_FOLDER = "Clovis"
DOCS_FOLDER = "Notes"
SHEETS_FOLDER = "Feuilles"
TITLE_MAX = 120
BODY_MAX = 20000
CELL_MAX = 200
COLS_MAX = 15
ID_RE = re.compile(r"^[A-Za-z0-9_-]{5,128}$")
RANGE_RE = re.compile(r"^[A-Za-z0-9_ '!:-]{1,40}$")


def _clean(value: object, limit: int) -> str:
    if not isinstance(value, str):
        return ""
    return " ".join(value.split())[:limit]


def _ensure_folder(auth: GoogleAuth, name: str, parent: str = "root") -> str:
    query = (f"name = '{_q(name)}' and '{_q(parent)}' in parents "
             f"and mimeType = '{FOLDER_MIME}' and trashed = false")
    params = urllib.parse.urlencode({"q": query, "fields": "files(id)", "pageSize": "2", "spaces": "drive"},
                                    quote_via=urllib.parse.quote)
    _, listing = api_json(auth, "GET", f"{FILES_URL}?{params}")
    files = listing.get("files") if isinstance(listing, dict) else []
    if isinstance(files, list) and files and isinstance(files[0], dict) and isinstance(files[0].get("id"), str):
        return files[0]["id"]
    _, created = api_json(auth, "POST", f"{FILES_URL}?fields=id",
                          {"name": name, "mimeType": FOLDER_MIME, "parents": [parent]})
    fid = created.get("id") if isinstance(created, dict) else None
    if not isinstance(fid, str) or not ID_RE.fullmatch(fid):
        raise GoogleError("http_502")
    return fid


def create_doc(auth: GoogleAuth, title: str, body: str) -> dict[str, str]:
    """Crée un Google Doc dans `Clovis/Notes` via upload multipart (portée `drive.file`)."""
    clean_title = _clean(title, TITLE_MAX)
    clean_body = str(body or "")[:BODY_MAX]
    if not clean_title or not clean_body.strip():
        raise GoogleError("http_400")
    root_id = _ensure_folder(auth, ROOT_FOLDER, "root")
    notes_id = _ensure_folder(auth, DOCS_FOLDER, root_id)
    raw = clean_body.encode("utf-8")
    payload, content_type = google_upload._body(
        {"name": clean_title, "mimeType": DOC_MIME, "parents": [notes_id]},
        "text/plain; charset=UTF-8",
        raw,
    )
    for attempt in (0, 1):
        token = auth.access_token() if attempt == 0 else auth.force_refresh()
        headers = {"Authorization": f"Bearer {token}", "Accept": "application/json",
                   "Content-Type": content_type, "Content-Length": str(len(payload))}
        try:
            status, reply_raw = auth.fetch("POST", UPLOAD_URL, headers, payload, google_upload.UPLOAD_TIMEOUT_S)
        except Exception:  # noqa: BLE001
            raise GoogleError("network") from None
        if status == 401 and attempt == 0:
            continue
        if 200 <= status < 300:
            found = google_upload._reply(reply_raw)
            log.info("workspace : doc créé")
            return {"id": str(found.get("id") or ""), "name": str(found.get("name") or clean_title),
                    "link": str(found.get("webViewLink") or "")}
        raise GoogleError(google_auth._error_code(status, reply_raw))
    raise GoogleError("http_401")


def create_sheet(auth: GoogleAuth, title: str, headers: list[str] | None = None) -> dict[str, str]:
    """Crée une feuille Google Sheets dans `Clovis/Feuilles` (portée `drive.file`)."""
    clean_title = _clean(title, TITLE_MAX)
    if not clean_title:
        raise GoogleError("http_400")
    root_id = _ensure_folder(auth, ROOT_FOLDER, "root")
    sheets_id = _ensure_folder(auth, SHEETS_FOLDER, root_id)
    _, created = api_json(auth, "POST", f"{FILES_URL}?fields=id,name,webViewLink",
                          {"name": clean_title, "mimeType": SHEET_MIME, "parents": [sheets_id]})
    sid = created.get("id") if isinstance(created, dict) else None
    if not isinstance(sid, str) or not ID_RE.fullmatch(sid):
        raise GoogleError("http_502")
    if headers:
        clean_headers = [_clean(h, CELL_MAX) for h in headers[:COLS_MAX] if _clean(h, CELL_MAX)]
        if clean_headers:
            append_sheet_row(auth, sid, clean_headers)
    log.info("workspace : sheet créée")
    return {"id": sid, "name": str(created.get("name") or clean_title), "link": str(created.get("webViewLink") or "")}


def append_sheet_row(auth: GoogleAuth, spreadsheet_id: str, values: list[str], sheet_range: str = "A1") -> dict[str, int]:
    """Ajoute une ligne à la fin d'une feuille Google Sheets créée par Clovis."""
    if not isinstance(spreadsheet_id, str) or not ID_RE.fullmatch(spreadsheet_id):
        raise GoogleError("http_400")
    if not isinstance(sheet_range, str) or not RANGE_RE.fullmatch(sheet_range):
        raise GoogleError("http_400")
    if not isinstance(values, list) or not values:
        raise GoogleError("http_400")
    row = [_clean(str(v), CELL_MAX) for v in values[:COLS_MAX]]
    if not any(row):
        raise GoogleError("http_400")
    encoded_range = urllib.parse.quote(sheet_range, safe="")
    url = f"{SHEETS_BASE}/{spreadsheet_id}/values/{encoded_range}:append?valueInputOption=USER_ENTERED&insertDataOption=INSERT_ROWS"
    _, reply = api_json(auth, "POST", url, {"values": [row]})
    updates = reply.get("updates") if isinstance(reply, dict) and isinstance(reply.get("updates"), dict) else {}
    log.info("workspace : ligne ajoutée (%d cellules)", len(row))
    return {"rows": int(updates.get("updatedRows") or 1), "cells": int(updates.get("updatedCells") or len(row))}


def list_app_files(auth: GoogleAuth, kind: str = "", limit: int = 15) -> list[dict[str, str]]:
    """Liste les Docs/Sheets créés par Clovis (`drive.file` ne renvoie que ses propres fichiers)."""
    size = max(1, min(int(limit), 30))
    clauses = ["trashed = false"]
    if kind == "doc":
        clauses.append(f"mimeType = '{DOC_MIME}'")
    elif kind == "sheet":
        clauses.append(f"mimeType = '{SHEET_MIME}'")
    else:
        clauses.append(f"(mimeType = '{DOC_MIME}' or mimeType = '{SHEET_MIME}')")
    params = urllib.parse.urlencode({
        "q": " and ".join(clauses),
        "fields": "files(id,name,mimeType,modifiedTime)",
        "pageSize": str(size),
        "orderBy": "modifiedTime desc",
        "spaces": "drive",
    }, quote_via=urllib.parse.quote)
    _, reply = api_json(auth, "GET", f"{FILES_URL}?{params}")
    rows = []
    for item in (reply.get("files") if isinstance(reply, dict) else None) or []:
        if not isinstance(item, dict) or not isinstance(item.get("id"), str):
            continue
        mime = str(item.get("mimeType") or "")
        rows.append({
            "id": item["id"],
            "name": _clean(item.get("name"), TITLE_MAX),
            "kind": "doc" if mime == DOC_MIME else "sheet",
            "modified": str(item.get("modifiedTime") or "")[:16],
        })
    log.info("workspace : %d fichiers listés", len(rows))
    return rows[:size]
