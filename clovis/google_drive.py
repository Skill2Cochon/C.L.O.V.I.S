"""1.51 : lecture seule du Drive pour le topo audio du matin. Bibliothèque standard seule.

Le dossier « Clovis-topo » (racine de Mon Drive) est créé par Google Drive pour ordinateur, jamais par l'app. Ce module
ne fait QUE des lectures : `files.list` et `files.get?alt=media` (GET). Aucun appel POST, PATCH, PUT ni DELETE vers le
Drive : Clovis ne supprime, ne déplace et ne renomme rien. Un test le prouve en scannant la source.

Transport : les listes passent par `google_auth.api_json` (fetch injectable du compte) ; le téléchargement par
`stream_fetch(url, headers, timeout) -> (statut, en-têtes, itérateur de blocs)`, injectable aussi. Aucun hôte ajouté :
`www.googleapis.com` est déjà permis, et un 30x reste un refus (aucune redirection suivie, comme `http_fetch`).
Journal : codes seulement ; jamais un nom de fichier hors motif `topo-AAAA-MM-JJ`, jamais un contenu.
"""
from __future__ import annotations

import json
import logging
import re
import shutil
import subprocess
import threading
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Callable, Iterator

from . import google_auth
from .google_auth import ALLOWED_HOSTS, GoogleError, api_json

log = logging.getLogger("clovis.topo")

FOLDER_NAME = "Clovis-topo"
JSON_MAX = 4096
MP3_MAX = 40 * 1024 * 1024
CHUNK = 64 * 1024
FILES_URL = "https://www.googleapis.com/drive/v3/files"
FOLDER_MIME = "application/vnd.google-apps.folder"
STREAM_TIMEOUT_S = 30.0
ERROR_BODY_MAX = 4096
# 1.54 : lecture générale (outil `drive`). Plafonds du contrat ; le texte rendu au modèle est coupé à TEXT_OUT_MAX.
SEARCH_MAX = 10
READ_MAX = 5 * 1024 * 1024        # téléchargement ou export, au plus
SHEET_MAX = 20 * 1024             # un Sheet exporté en CSV : 20 Kio au plus (le reste est coupé)
TEXT_OUT_MAX = 8000               # caractères rendus au modèle
TERMS_MAX, TERM_MAX = 6, 60       # mots d'une recherche, longueur d'un mot
PDF_TIMEOUT_S = 20
PDF_PAGES = 20                    # pages lues au plus
PDF_OUT_MAX = TEXT_OUT_MAX * 4    # octets lus de la sortie de pdftotext, puis le processus est tué (bombe de flux)
PDF_BIN = ("pdftotext",)          # commande (remplaçable par un faux dans les tests)
READ_DEADLINE_S = 45.0            # durée TOTALE d'un téléchargement ou d'un export de lecture (pas seulement par lecture)
_now = time.monotonic             # horloge remplaçable dans les tests
DOC_MIME, SHEET_MIME = "application/vnd.google-apps.document", "application/vnd.google-apps.spreadsheet"
PDF_MIME = "application/pdf"
TEXT_MIMES = frozenset({"text/plain", "text/markdown", "text/x-markdown"})
ID_RE = re.compile(r"[A-Za-z0-9_-]{5,128}")
SCOPE_MARKERS = ("insufficientpermissions", "access_token_scope_insufficient", "insufficient authentication scopes")

StreamFetch = Callable[[str, "dict[str, str]", float], "tuple[int, dict[str, str], Iterator[bytes]]"]


def _q(value: str) -> str:
    """Valeur littérale d'une requête Drive (apostrophe et barre inverse protégées)."""
    return value.replace("\\", "\\\\").replace("'", "\\'")


def _list_url(query: str, fields: str, page_size: int, order_by: str = "") -> str:
    params = {"q": query, "fields": fields, "pageSize": str(page_size), "spaces": "drive"}
    if order_by:
        params["orderBy"] = order_by
    return FILES_URL + "?" + urllib.parse.urlencode(params, quote_via=urllib.parse.quote)


def _scope_missing(payload: dict) -> bool:
    return any(marker in str(payload).lower() for marker in SCOPE_MARKERS)


def _refusal_of(payload: dict) -> GoogleError:
    """Erreur d'un 403 qui n'est pas une portée manquante : `api_coupee` (API non activée), `quota` ou `http_403` (refus).
    Le code seul est écrit au journal, jamais le message de Google (il cite le numéro du projet)."""
    code = google_auth._error_code(403, json.dumps(payload, ensure_ascii=False).encode("utf-8"))
    log.warning("drive : google refuse (%s)", code)
    return GoogleError(code)


def _list(auth: object, url: str) -> list[dict]:
    """GET d'une liste de fichiers. 403 de portée = `drive_scope` ; autres erreurs : `GoogleError` d'`api_json`."""
    status, payload = api_json(auth, "GET", url, allow=(403,))
    if status == 403:
        if _scope_missing(payload):
            log.warning("topo : google refuse (drive_scope)")
            raise GoogleError("drive_scope")
        raise _refusal_of(payload)
    files = payload.get("files")
    return [item for item in files if isinstance(item, dict)] if isinstance(files, list) else []


def find_folder(auth: object) -> str | None:
    """Identifiant du dossier « Clovis-topo » à la racine, ou None : aucun (`absent`) ou plusieurs (`plusieurs`)."""
    query = (f"name = '{_q(FOLDER_NAME)}' and mimeType = '{FOLDER_MIME}' and 'root' in parents and trashed = false")
    found = _list(auth, _list_url(query, "files(id)", 2))
    if len(found) == 1 and isinstance(found[0].get("id"), str):
        return found[0]["id"]
    log.info("topo : dossier %s (%d)", "absent" if not found else "plusieurs", len(found))
    return None


def list_day(auth: object, folder_id: str, date: str) -> dict:
    """Un seul `files.list` : {"json": entrée|None, "mp3": entrée|None}, le plus récent de chaque nom."""
    json_name, mp3_name = f"topo-{date}.json", f"topo-{date}.mp3"
    query = (f"'{_q(folder_id)}' in parents and trashed = false and "
             f"(name = '{_q(json_name)}' or name = '{_q(mp3_name)}')")
    entries = _list(auth, _list_url(query, "files(id,name,size,sha256Checksum,modifiedTime)", 10, "modifiedTime desc"))
    result: dict[str, dict | None] = {"json": None, "mp3": None}
    for entry in entries:   # déjà du plus récent au plus ancien : la première entrée de chaque nom gagne
        key = "json" if entry.get("name") == json_name else "mp3" if entry.get("name") == mp3_name else ""
        if key and result[key] is None and isinstance(entry.get("id"), str):
            result[key] = entry
    return result


def _default_stream(url: str, headers: dict[str, str], timeout: float) -> tuple[int, dict[str, str], Iterator[bytes]]:
    """GET réel, flux par blocs. Hôte hors liste : refus. Aucune redirection suivie (le 30x est rendu tel quel)."""
    if (urllib.parse.urlsplit(url).hostname or "") not in ALLOWED_HOSTS or not url.startswith("https://"):
        raise OSError("hôte non permis")
    request = urllib.request.Request(url, headers=headers, method="GET")
    try:
        response = google_auth._OPENER.open(request, timeout=timeout)  # noqa: S310 (hôte contrôlé ci-dessus)
    except urllib.error.HTTPError as error:
        try:
            return error.code, dict(error.headers), iter([error.read(ERROR_BODY_MAX)])
        finally:
            error.close()

    def blocks() -> Iterator[bytes]:
        try:
            while True:
                block = response.read(CHUNK)
                if not block:
                    return
                yield block
        finally:
            response.close()

    return response.status, dict(response.headers), blocks()


def _header(headers: dict[str, str], name: str) -> str:
    wanted = name.lower()
    return next((str(v) for k, v in headers.items() if str(k).lower() == wanted), "")


def download(auth: object, file_id: str, max_bytes: int, sink: object, stream_fetch: StreamFetch | None = None) -> int:
    """Copie le fichier vers `sink` (objet avec `write`) par blocs de 64 Kio ; rend le nombre d'octets. `trop_gros` si
    `Content-Length` ou le flux dépasse `max_bytes` ; `redirection` sur un 30x ; un seul nouveau jeton sur un 401 ;
    `drive_scope` sur un 403 de portée."""
    url = f"{FILES_URL}/{urllib.parse.quote(str(file_id), safe='')}?alt=media"
    return _get_stream(auth, url, max_bytes, sink, stream_fetch)


def _get_stream(auth: object, url: str, max_bytes: int, sink: object, stream_fetch: StreamFetch | None,
                clip: bool = False, deadline_s: float | None = None) -> int:
    """GET en flux d'une URL de l'API Drive (téléchargement ou export). `clip` : au plafond, le reste est jeté au lieu
    de lever `trop_gros` (un Sheet trop long est coupé)."""
    fetch = stream_fetch or _default_stream
    deadline = None if deadline_s is None else _now() + deadline_s
    for attempt in (0, 1):
        token = auth.access_token() if attempt == 0 else auth.force_refresh()
        headers = {"Authorization": f"Bearer {token}"}
        try:
            status, reply_headers, blocks = fetch(url, headers, STREAM_TIMEOUT_S)
        except GoogleError:
            raise
        except Exception:  # noqa: BLE001
            log.warning("topo : téléchargement en échec (network)")
            raise GoogleError("network") from None
        if status == 401 and attempt == 0:
            _drain(blocks)
            continue
        if 300 <= status < 400:
            _drain(blocks)
            log.warning("topo : téléchargement refusé (redirection)")
            raise GoogleError("redirection")
        if status != 200:
            raw = _drain(blocks)
            if status == 403 and _scope_missing({"body": raw.decode("utf-8", "replace")}):
                raise GoogleError("drive_scope")
            code = google_auth._error_code(status, raw)
            log.warning("topo : téléchargement en échec (%s)", code)
            raise GoogleError(code)
        return _copy(reply_headers, blocks, max_bytes, sink, clip, deadline)
    raise GoogleError("http_401")


def _drain(blocks: Iterator[bytes]) -> bytes:
    raw = b""
    try:
        for block in blocks:
            raw += block
            if len(raw) >= ERROR_BODY_MAX:
                break
    except Exception:  # noqa: BLE001
        pass
    finally:
        close = getattr(blocks, "close", None)
        if callable(close):
            close()
    return raw[:ERROR_BODY_MAX]


def _copy(headers: dict[str, str], blocks: Iterator[bytes], max_bytes: int, sink: object, clip: bool = False,
          deadline: float | None = None) -> int:
    length = _header(headers, "Content-Length")
    if length.isdigit() and int(length) > max_bytes and not clip:
        _drain(blocks)
        raise GoogleError("trop_gros")
    total = 0
    try:
        for block in blocks:
            if deadline is not None and _now() > deadline:   # un flux qui goutte ne bloque jamais le tour
                log.warning("drive : lecture trop lente (lent)")
                raise GoogleError("lent")
            if clip and total + len(block) > max_bytes:
                sink.write(block[:max_bytes - total])
                return max_bytes
            total += len(block)
            if total > max_bytes:
                raise GoogleError("trop_gros")
            sink.write(block)
    except GoogleError:
        raise
    except Exception:  # noqa: BLE001 (flux coupé en route)
        raise GoogleError("network") from None
    finally:
        close = getattr(blocks, "close", None)
        if callable(close):
            close()
    return total


# ---------------------------------------------------------------- 1.54 : lecture générale (GET seulement)
def _terms(words: object) -> list[str]:
    """Mots d'une recherche : 6 au plus, 60 caractères chacun, sans caractère de contrôle. Vide = `requete`."""
    if not isinstance(words, str):
        raise GoogleError("requete")
    clean = "".join(" " if ord(c) < 32 or ord(c) == 127 else c for c in words)
    terms = [word[:TERM_MAX] for word in clean.split()][:TERMS_MAX]
    if not terms:
        raise GoogleError("requete")
    return terms


def topo_folder_ids(auth: object) -> list[str]:
    """Identifiants de tout dossier « Clovis-topo » (il a son propre chemin : jamais proposé ni lu ici)."""
    query = f"name = '{_q(FOLDER_NAME)}' and mimeType = '{FOLDER_MIME}' and trashed = false"
    return [item["id"] for item in _list(auth, _list_url(query, "files(id)", 10)) if isinstance(item.get("id"), str)]


def search(auth: object, words: object, limit: int = SEARCH_MAX) -> list[dict]:
    """Fichiers dont le nom ou le texte contient chaque mot : corbeille, dossiers et dossier du topo exclus, 10 au plus,
    champs minimaux (GET de liste seulement)."""
    terms = _terms(words)
    folders = topo_folder_ids(auth)
    clauses = [f"(name contains '{_q(t)}' or fullText contains '{_q(t)}')" for t in terms]
    clauses += ["trashed = false", f"mimeType != '{FOLDER_MIME}'", "'me' in owners"]   # jamais « partagé avec moi »
    clauses += [f"not '{_q(folder)}' in parents" for folder in folders]
    size = max(1, min(int(limit), SEARCH_MAX))
    url = _list_url(" and ".join(clauses), "files(id,name,mimeType,size,modifiedTime,parents)", size)
    kept = []
    for item in _list(auth, url):
        if not isinstance(item.get("id"), str) or set(item.get("parents") or ()) & set(folders):
            continue
        kept.append({key: item[key] for key in ("id", "name", "mimeType", "size", "modifiedTime") if key in item})
    kept = kept[:size]
    log.info("drive : recherche (%d résultats)", len(kept))
    return kept


def _meta(auth: object, file_id: str) -> dict:
    url = f"{FILES_URL}/{urllib.parse.quote(file_id, safe='')}?fields=id,mimeType,size,parents,trashed"
    status, payload = api_json(auth, "GET", url, allow=(403, 404))
    if status == 404:
        raise GoogleError("introuvable")
    if status == 403:
        if _scope_missing(payload):
            raise GoogleError("drive_scope")
        raise _refusal_of(payload)
    return payload


def _pdf_text(data: bytes) -> str:
    """Texte d'un PDF par `pdftotext` (20 pages au plus). La sortie est lue par morceaux, au plus PDF_OUT_MAX octets, puis
    le processus est tué : un PDF qui se décompresse en centaines de Mo n'entre jamais en mémoire. Fichier temporaire
    effacé aussitôt."""
    with tempfile.TemporaryDirectory(prefix="clovis-drive-") as folder:
        path = Path(folder) / "lu.pdf"
        path.write_bytes(data)
        command = [*PDF_BIN, "-f", "1", "-l", str(PDF_PAGES), "-layout", str(path), "-"]
        try:
            proc = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)  # noqa: S603
        except (OSError, subprocess.SubprocessError):
            raise GoogleError("pdf_illisible") from None
        chunks: list[bytes] = []
        done = threading.Event()

        def pump() -> None:
            total = 0
            try:
                while total < PDF_OUT_MAX:
                    block = proc.stdout.read(min(CHUNK, PDF_OUT_MAX - total))
                    if not block:
                        break
                    chunks.append(block)
                    total += len(block)
            except (OSError, ValueError):
                pass
            finally:
                done.set()

        reader = threading.Thread(target=pump, daemon=True)
        reader.start()
        finished = done.wait(PDF_TIMEOUT_S)
        try:
            proc.kill()   # plafond atteint, fin normale ou délai : dans tous les cas plus rien ne tourne
        except OSError:
            pass
        try:
            proc.wait(5)
        except subprocess.SubprocessError:
            pass
        reader.join(2)
        if proc.stdout is not None:
            proc.stdout.close()
        raw = b"".join(chunks)
        if not raw and (not finished or proc.returncode != 0):
            raise GoogleError("pdf_illisible")
        return raw.decode("utf-8", errors="replace").strip()


class _Buffer:
    def __init__(self) -> None:
        self.data = bytearray()

    def write(self, block: bytes) -> None:
        self.data += block


def _file_url(file_id: str) -> str:
    return f"{FILES_URL}/{urllib.parse.quote(file_id, safe='')}"


def read(auth: object, file_id: object, stream_fetch: StreamFetch | None = None) -> dict:
    """Lit un fichier : {"kind": doc|sheet|text|pdf, "text", "clipped", "bytes"}. Codes de `GoogleError` : `introuvable`,
    `type_illisible`, `trop_gros`, `pdf_absent`, `pdf_illisible`, `drive_scope`, `network`, `quota`, `redirection`.
    Ni fichier du dossier du topo, ni fichier en corbeille."""
    if not isinstance(file_id, str) or not ID_RE.fullmatch(file_id):
        raise GoogleError("introuvable")
    info = _meta(auth, file_id)
    if info.get("trashed") is True or set(info.get("parents") or ()) & set(topo_folder_ids(auth)):
        raise GoogleError("introuvable")
    mime, size = str(info.get("mimeType") or ""), str(info.get("size") or "")
    if size.isdigit() and int(size) > READ_MAX:
        raise GoogleError("trop_gros")
    clip, base = False, _file_url(file_id)
    if mime == DOC_MIME:
        kind, url, cap = "doc", base + "/export?" + urllib.parse.urlencode({"mimeType": "text/plain"}), READ_MAX
    elif mime == SHEET_MIME:
        kind, url, cap, clip = "sheet", base + "/export?" + urllib.parse.urlencode({"mimeType": "text/csv"}), SHEET_MAX, True
    elif mime in TEXT_MIMES:
        kind, url, cap = "text", base + "?alt=media", READ_MAX
    elif mime == PDF_MIME:
        if shutil.which(PDF_BIN[0]) is None:
            raise GoogleError("pdf_absent")
        kind, url, cap = "pdf", base + "?alt=media", READ_MAX
    else:
        log.info("drive : refus (type_illisible)")
        raise GoogleError("type_illisible")
    sink = _Buffer()
    total = _get_stream(auth, url, cap, sink, stream_fetch, clip, READ_DEADLINE_S)
    raw = bytes(sink.data)
    text = _pdf_text(raw) if kind == "pdf" else raw.decode("utf-8", errors="replace")
    clipped = (clip and total >= cap) or len(text) > TEXT_OUT_MAX
    text = text[:TEXT_OUT_MAX]
    log.info("drive : lu (%s, %d octets, %d caractères)", kind, total, len(text))
    return {"kind": kind, "text": text, "clipped": clipped, "bytes": total}
