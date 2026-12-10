"""Pièces jointes : enregistrement sécurisé, détection du type et conversion en contenu de message.

Les fichiers vivent dans `UPLOAD_DIR` (0700), chacun sous `<id>-<nom assaini>` (0600), avec un petit
fichier `<id>.json` qui garde le nom d'origine et le type MIME. Tout est purgé au bout de 24 h.
"""
import base64
import html
import io
import json
import logging
import os
import re
import secrets
import shutil
import subprocess
import time
import zipfile
import zlib
from dataclasses import dataclass
from pathlib import Path

from . import runtime

log = logging.getLogger("clovis.attachments")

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


def extract_docx_bytes(raw: bytes, max_chars: int = MAX_TEXT_CHARS) -> str:
    """Texte d'un .docx depuis ses octets : paragraphes séparés par des sauts de ligne, balises retirées."""
    with zipfile.ZipFile(io.BytesIO(raw)) as archive, archive.open("word/document.xml") as member:
        xml = member.read(MAX_DOCX_XML_BYTES).decode("utf-8", errors="replace")
    xml = re.sub(r"</w:p>|<w:br\s*/>", "\n", xml)
    xml = re.sub(r"<w:tab\s*/>", "\t", xml)
    return html.unescape(re.sub(r"<[^>]+>", "", xml)).strip()[:max_chars]


def read_docx_text(path: Path) -> str:
    """Texte d'un .docx : paragraphes séparés par des sauts de ligne, balises retirées."""
    return extract_docx_bytes(path.read_bytes(), MAX_DOCX_XML_BYTES)


_PDF_MAX_BYTES = 8 * 1024 * 1024
_PDF_MAX_STREAMS = 200
_PDF_MAX_DECOMPRESSED = 4 * 1024 * 1024
_PDF_STREAM_RE = re.compile(rb"stream\r?\n(.*?)\r?\n?endstream", re.S)
_PDF_BT_ET_RE = re.compile(rb"\bBT\b(.*?)\bET\b", re.S)


def _decode_pdf_literal(chunk: bytes, pos: int) -> tuple[str, int]:
    """Lit une chaîne littérale PDF `(...)` à partir de `(` ; rend (texte, index après `)`)."""
    out = bytearray()
    depth = 1
    i = pos + 1
    n = len(chunk)
    escapes = {ord("n"): 10, ord("r"): 13, ord("t"): 9, ord("b"): 8, ord("f"): 12}
    while i < n and depth > 0:
        c = chunk[i]
        if c == 0x5C:   # backslash
            i += 1
            if i >= n:
                break
            nxt = chunk[i]
            if nxt in escapes:
                out.append(escapes[nxt])
                i += 1
            elif nxt in (0x0A, 0x0D):
                if nxt == 0x0D and i + 1 < n and chunk[i + 1] == 0x0A:
                    i += 2
                else:
                    i += 1
            elif 0x30 <= nxt <= 0x37:   # octal \ddd
                oct_digits = bytes([nxt])
                i += 1
                for _ in range(2):
                    if i < n and 0x30 <= chunk[i] <= 0x37:
                        oct_digits += bytes([chunk[i]])
                        i += 1
                    else:
                        break
                out.append(int(oct_digits, 8) & 0xFF)
            else:
                out.append(nxt)
                i += 1
        elif c == 0x28:   # (
            depth += 1
            out.append(c)
            i += 1
        elif c == 0x29:   # )
            depth -= 1
            if depth > 0:
                out.append(c)
            i += 1
        else:
            out.append(c)
            i += 1
    return out.decode("latin-1", errors="replace"), i


def _decode_pdf_hex(chunk: bytes, pos: int) -> tuple[str, int]:
    """Lit une chaîne hexadécimale PDF `<...>` à partir de `<` ; rend (texte, index après `>`)."""
    end = chunk.find(b">", pos + 1)
    if end < 0:
        return "", len(chunk)
    raw_hex = re.sub(rb"\s+", b"", chunk[pos + 1:end])
    if len(raw_hex) % 2:
        raw_hex += b"0"
    try:
        data = bytes.fromhex(raw_hex.decode("ascii"))
    except ValueError:
        return "", end + 1
    if data.startswith(b"\xfe\xff"):
        return data[2:].decode("utf-16-be", errors="replace"), end + 1
    return data.decode("latin-1", errors="replace"), end + 1


def _extract_bt_text(bt_block: bytes) -> str:
    """Extrait les chaînes textuelles (littérales et hexadécimales) d'un bloc `BT ... ET`."""
    parts: list[str] = []
    i = 0
    n = len(bt_block)
    while i < n:
        c = bt_block[i]
        if c == 0x28:   # (
            txt, i = _decode_pdf_literal(bt_block, i)
            if txt:
                parts.append(txt)
        elif c == 0x3C:   # < (mais pas <<)
            if i + 1 < n and bt_block[i + 1] == 0x3C:
                i += 2
            else:
                txt, i = _decode_pdf_hex(bt_block, i)
                if txt:
                    parts.append(txt)
        elif bt_block[i:i + 2] in (b"T*", b"Td", b"TD") and parts and not parts[-1].endswith("\n"):
            parts.append("\n")
            i += 2
        else:
            i += 1
    return "".join(parts)


def extract_pdf_bytes(raw: bytes, max_chars: int = MAX_TEXT_CHARS) -> str:
    """Extracteur PDF en bibliothèque standard pure (flux bruts ou FlateDecode) : fonctionne sur Android sans pdftotext."""
    if not isinstance(raw, (bytes, bytearray)) or len(raw) > _PDF_MAX_BYTES:
        return ""
    data = bytes(raw)
    chunks: list[bytes] = [data]
    decompressed_total = 0
    for count, match in enumerate(_PDF_STREAM_RE.finditer(data)):
        if count >= _PDF_MAX_STREAMS or decompressed_total >= _PDF_MAX_DECOMPRESSED:
            break
        body = match.group(1)
        remaining = _PDF_MAX_DECOMPRESSED - decompressed_total
        try:
            decomp = zlib.decompressobj()
            decoded = decomp.decompress(body, remaining)
        except Exception:   # stream non compressé ou autre filtre
            continue
        decompressed_total += len(decoded)
        chunks.append(decoded)
    texts: list[str] = []
    total_chars = 0
    for chunk in chunks:
        for bt in _PDF_BT_ET_RE.finditer(chunk):
            piece = _extract_bt_text(bt.group(1)).strip()
            if piece:
                texts.append(piece)
                total_chars += len(piece)
                if total_chars >= max_chars:
                    break
        if total_chars >= max_chars:
            break
    joined = "\n".join(texts)
    joined = re.sub(r"[ \t\r\f\v]+", " ", joined)
    joined = re.sub(r" *\n *", "\n", joined)
    joined = re.sub(r"\n{3,}", "\n\n", joined)
    return joined.strip()[:max_chars]


def read_pdf_text(path: Path) -> str:
    if shutil.which("pdftotext") is not None:
        try:
            result = subprocess.run(["pdftotext", "-layout", str(path), "-"], capture_output=True, timeout=PDF_TIMEOUT_S, check=True)
            text = result.stdout.decode("utf-8", errors="replace").strip()
            if text:
                return text
        except (OSError, subprocess.SubprocessError):
            pass
    extracted = extract_pdf_bytes(path.read_bytes())
    if extracted:
        return extracted
    if shutil.which("pdftotext") is None:
        raise FileNotFoundError("pdftotext")
    raise ValueError("pdf_illisible")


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
