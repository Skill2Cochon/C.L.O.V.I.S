"""19.5 : envoi d'un fichier vers le Drive en une fois (multipart/related). Bibliothèque standard seule.

Un seul verbe, POST, vers `/upload/drive/v3/files`. Un 401 donne UN nouveau jeton ; un 5xx, un 429 ou une coupure ne sont
JAMAIS rejoués ici (l'appelant revérifie par une recherche : un envoi parti a peut-être abouti). Journal : codes seulement.
"""
from __future__ import annotations

import json
import logging
import os
import urllib.parse

from . import google_auth
from .google_auth import ALLOWED_HOSTS, GoogleError

log = logging.getLogger("jarvis.topo")

UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name,size"
UPLOAD_TIMEOUT_S = 120.0
SIZE_MAX = 40 * 1024 * 1024


def _boundary(data: bytes) -> bytes:
    """Frontière aléatoire absente des octets envoyés."""
    while True:
        mark = ("jarvis" + os.urandom(16).hex()).encode("ascii")
        if mark not in data:
            return mark


def _body(meta: dict, mime: str, data: bytes) -> tuple[bytes, str]:
    mark = _boundary(data)
    head = json.dumps(meta, ensure_ascii=False).encode("utf-8")
    parts = (b"--" + mark + b"\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + head + b"\r\n"
             + b"--" + mark + b"\r\nContent-Type: " + mime.encode("ascii", "replace") + b"\r\n\r\n" + data + b"\r\n"
             + b"--" + mark + b"--\r\n")
    return parts, "multipart/related; boundary=" + mark.decode("ascii")


def _reply(raw: bytes) -> dict:
    try:
        value = json.loads(raw.decode("utf-8", "replace"))
    except ValueError:
        return {}
    return value if isinstance(value, dict) else {}


def upload(auth: object, name: str, parent_id: str, mime: str, data: bytes, fetch=None) -> dict:
    """Crée un fichier `name` dans le dossier `parent_id`. Rend {"id", "name", "size"}. Lève GoogleError seulement :
    `drive_scope` (403 de portée), `quota`, `network` (coupure, jamais rejouée), `http_<n>` ou `taille`."""
    if not isinstance(data, (bytes, bytearray)) or not data or len(data) > SIZE_MAX:
        raise GoogleError("taille")
    if urllib.parse.urlsplit(UPLOAD_URL).hostname not in ALLOWED_HOSTS:
        raise GoogleError("network")
    send = fetch if fetch is not None else auth.fetch
    body, content_type = _body({"name": name, "parents": [parent_id]}, mime, bytes(data))
    for attempt in (0, 1):
        try:
            token = auth.access_token() if attempt == 0 else auth.force_refresh()
        except GoogleError:
            raise
        except Exception:  # noqa: BLE001
            raise GoogleError("network") from None
        headers = {"Authorization": f"Bearer {token}", "Accept": "application/json", "Content-Type": content_type,
                   "Content-Length": str(len(body))}
        try:
            status, raw = send("POST", UPLOAD_URL, headers, body, UPLOAD_TIMEOUT_S)
        except Exception:  # noqa: BLE001
            log.warning("drive : envoi coupé (network)")
            raise GoogleError("network") from None
        if status == 401 and attempt == 0:
            continue   # un seul nouveau jeton
        if 200 <= status < 300:
            found = _reply(raw)
            return {"id": str(found.get("id") or ""), "name": str(found.get("name") or ""),
                    "size": str(found.get("size") or "")}
        code = google_auth._error_code(status, raw)
        if code == "portee":
            code = "drive_scope"
        log.warning("drive : envoi refusé (%s)", code)
        raise GoogleError(code)
    raise GoogleError("http_401")
