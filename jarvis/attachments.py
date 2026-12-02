"""Pièces jointes : enregistrement sécurisé, détection du type et conversion en contenu de message.

Les fichiers vivent dans `UPLOAD_DIR` (0700), chacun sous `<id>-<nom assaini>` (0600), avec un petit
fichier `<id>.json` qui garde le nom d'origine et le type MIME. Tout est purgé au bout de 24 h.
"""
import base64
import html
import json
import logging
import os
import re
import secrets
import shutil
import subprocess
import time
import zipfile
from dataclasses import dataclass
from pathlib import Path

from . import runtime

log = logging.getLogger("jarvis.attachments")

UPLOAD_DIR = runtime.data_dir() / "uploads"
MAX_UPLOAD_BYTES = 12 * 1024 * 1024
MAX_ATTACHMENTS = 8
MAX_TEXT_CHARS = 60_000
MAX_NAME_CHARS = 80
MAX_DOCX_XML_BYTES = 20 * 1024 * 1024
PDF_TIMEOUT_S = 30

IMAGE_MIMES = frozenset({"image/jpeg", "image/png", "image/webp", "image/gif"})
DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
TEXT_MIMES = frozenset({
    "application/json", "application/xml", "application/yaml", "application/x-yaml", "application/csv",
    "application/javascript", "application/x-sh", "application/toml",
})
TEXT_EXTENSIONS = frozenset({
    ".txt", ".md", ".markdown", ".csv", ".json", ".xml", ".yaml", ".yml", ".toml", ".ini", ".log", ".html", ".htm",
    ".css", ".js", ".ts", ".py", ".sh", ".java", ".kt", ".c", ".h", ".cpp", ".go", ".rs", ".rb", ".php", ".sql",
})
IMAGE_EXTENSIONS = {".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png", ".webp": "image/webp", ".gif": "image/gif"}
_ID_PATTERN = re.compile(r"[0-9a-f]{16}")


class UnknownAttachment(LookupError):
    """L'identifiant ne correspond à aucune pièce jointe enregistrée."""


@dataclass(frozen=True)
class Attachment:
    id: str
    name: str
    kind: str
    path: Path
    size: int
    mime: str


# ---------------------------------------------------------------- noms et types

def _base_name(name: str) -> str:
    return re.split(r"[\\/]", str(name or ""))[-1]


def display_name(name: str) -> str:
    """Nom d'origine, sans dossier ni caractère de contrôle, tronqué."""
    return re.sub(r"[\x00-\x1f\x7f]", "", _base_name(name)).strip()[:120] or "fichier"


def sanitize_name(name: str) -> str:
    """Nom sûr pour le disque : lettres, chiffres, `.-_`, 80 caractères, aucun séparateur de chemin."""
    cleaned = re.sub(r"[^A-Za-z0-9._-]", "_", _base_name(name)).lstrip(".")
    if len(cleaned) > MAX_NAME_CHARS:
        stem, dot, extension = cleaned.rpartition(".")
        extension = ("." + extension) if dot and len(extension) <= 10 else ""
        cleaned = cleaned[:MAX_NAME_CHARS - len(extension)] + extension
    return cleaned or "fichier"


def detect_kind(mime: str, name: str) -> str:
    """Type de pièce jointe : image, text, pdf, docx ou other."""
    base = (mime or "").split(";")[0].strip().lower()
    extension = os.path.splitext(name or "")[1].lower()
    if base in IMAGE_MIMES:
        return "image"
    if base == "application/pdf" or extension == ".pdf":
        return "pdf"
    if base == DOCX_MIME or extension == ".docx":
        return "docx"
    if base.startswith("text/") or base in TEXT_MIMES or extension in TEXT_EXTENSIONS:
        return "text"
    if extension in IMAGE_EXTENSIONS and base in ("", "application/octet-stream"):
        return "image"
    return "other"


def _image_mime(mime: str, name: str) -> str:
    base = (mime or "").split(";")[0].strip().lower()
    return base if base in IMAGE_MIMES else IMAGE_EXTENSIONS.get(os.path.splitext(name)[1].lower(), "image/jpeg")


# ---------------------------------------------------------------- stockage

def _write_private(path: Path, data: bytes) -> None:
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "wb") as handle:
        handle.write(data)


def save_upload(name: str, mime: str, data: bytes) -> Attachment:
    """Enregistre un fichier envoyé et renvoie sa description."""
    UPLOAD_DIR.mkdir(mode=0o700, parents=True, exist_ok=True)
    try:
        os.chmod(UPLOAD_DIR, 0o700)
    except OSError:
        log.debug("chmod du dossier d'uploads impossible")
    attachment_id = secrets.token_hex(8)
    shown = display_name(name)
    kind = detect_kind(mime, shown)
    path = UPLOAD_DIR / ("%s-%s" % (attachment_id, sanitize_name(name)))
    _write_private(path, data)
    meta = {"name": shown, "kind": kind, "mime": (mime or "").split(";")[0].strip().lower()}
    _write_private(UPLOAD_DIR / (attachment_id + ".json"), json.dumps(meta).encode("utf-8"))
    return Attachment(attachment_id, shown, kind, path, len(data), meta["mime"])


def load(attachment_id: str) -> Attachment:
    """Retrouve une pièce jointe par son identifiant ; lève `UnknownAttachment` sinon."""
    if not isinstance(attachment_id, str) or not _ID_PATTERN.fullmatch(attachment_id):
        raise UnknownAttachment(str(attachment_id)[:40])
    try:
        meta = json.loads((UPLOAD_DIR / (attachment_id + ".json")).read_text(encoding="utf-8"))
        path = next(UPLOAD_DIR.glob(attachment_id + "-*"))
        size = path.stat().st_size
    except (OSError, ValueError, StopIteration):
        raise UnknownAttachment(attachment_id)
    return Attachment(attachment_id, str(meta.get("name") or "fichier"), str(meta.get("kind") or "other"),
                      path, size, str(meta.get("mime") or ""))


def purge(max_age_s: float) -> int:
    """Supprime les fichiers d'uploads plus vieux que `max_age_s` secondes (0 = tous)."""
    removed = 0
    if not UPLOAD_DIR.is_dir():
        return removed
    now = time.time()
    for path in UPLOAD_DIR.iterdir():
        try:
            if path.is_file() and now - path.stat().st_mtime >= max_age_s:
                path.unlink()
                removed += 1
        except OSError as error:
            log.warning("purge impossible pour %s : %s", path.name, error)
    return removed


# ---------------------------------------------------------------- contenu du message

def _clip(text: str) -> str:
    if len(text) <= MAX_TEXT_CHARS:
        return text
    return text[:MAX_TEXT_CHARS] + "\n[… contenu tronqué à %d caractères]" % MAX_TEXT_CHARS


def read_docx_text(path: Path) -> str:
    """Texte d'un .docx : paragraphes séparés par des sauts de ligne, balises retirées."""
    with zipfile.ZipFile(path) as archive, archive.open("word/document.xml") as member:
        xml = member.read(MAX_DOCX_XML_BYTES).decode("utf-8", errors="replace")
    xml = re.sub(r"</w:p>|<w:br\s*/>", "\n", xml)
    xml = re.sub(r"<w:tab\s*/>", "\t", xml)
    return html.unescape(re.sub(r"<[^>]+>", "", xml)).strip()


def read_pdf_text(path: Path) -> str:
    if shutil.which("pdftotext") is None:
        raise FileNotFoundError("pdftotext")
    result = subprocess.run(["pdftotext", "-layout", str(path), "-"], capture_output=True, timeout=PDF_TIMEOUT_S, check=True)
    return result.stdout.decode("utf-8", errors="replace").strip()


def _text_part(text: str) -> dict:
    return {"type": "text", "text": text}


def _document_text(attachment: Attachment) -> str:
    name = attachment.name
    if attachment.kind == "text":
        body = attachment.path.read_bytes().decode("utf-8", errors="replace")
        return "Fichier joint %s :\n%s" % (name, _clip(body))
    if attachment.kind == "docx":
        try:
            return "Fichier joint %s :\n%s" % (name, _clip(read_docx_text(attachment.path)))
        except (zipfile.BadZipFile, KeyError, OSError):
            return "Document Word %s : lecture impossible (fichier illisible)." % name
    if attachment.kind == "pdf":
        try:
            return "Fichier joint %s :\n%s" % (name, _clip(read_pdf_text(attachment.path)))
        except (OSError, subprocess.SubprocessError):
            return "PDF %s : lecture impossible (outil pdftotext absent ou fichier illisible)." % name
    return "Fichier %s (%s) : format non lisible." % (name, attachment.mime or "type inconnu")


def _part_for(attachment: Attachment) -> dict:
    if attachment.kind == "image":
        encoded = base64.b64encode(attachment.path.read_bytes()).decode("ascii")
        mime = _image_mime(attachment.mime, attachment.name)
        return {"type": "image_url", "image_url": {"url": "data:%s;base64,%s" % (mime, encoded), "detail": "auto"}}
    return _text_part(_document_text(attachment))


def to_content_parts(text: str, attachments: list[Attachment] | tuple[Attachment, ...]) -> str | list[dict]:
    """Contenu du message utilisateur : la chaîne seule sans pièce jointe, sinon une liste de parties."""
    if not attachments:
        return text
    parts: list[dict] = [_text_part(text)] if text else []
    for attachment in attachments:
        try:
            parts = [*parts, _part_for(attachment)]
        except OSError as error:
            log.warning("pièce jointe illisible %s : %s", attachment.name, error)
            parts = [*parts, _text_part("Fichier %s : lecture impossible." % attachment.name)]
    return parts
