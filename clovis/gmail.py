"""Gmail (lot L6, 1.48) : lecture bornée des nouveaux mails, classement par catégories Gmail, rangement annulable.

Déclencheur : serveur-coeur appelle `sync` dans un fil à part après une poussée de l'app Gmail (jamais dans une requête).
`sync` ne lève jamais : `SyncResult.error` porte le code §L6. Premier passage sans `history_id` : on lit le point courant,
rien de l'arriéré n'est traité.

Classement : CATEGORY_PROMOTIONS -> publicité (libellé « Clovis/Publicité » créé au besoin, INBOX retiré, JAMAIS la
corbeille) ; SOCIAL, UPDATES, FORUMS -> notification ; PERSONAL ou sans catégorie -> personnel si l'expéditeur est au
carnet, sinon doute : `classify_doubt` (modèle) ; doute sans modèle -> notification (rien n'est déplacé).
Au modèle : expéditeur 120, objet 200, extrait 300 caractères, rien d'autre.

Le journal du rangement (`sorted` dans google.json) ne garde ni objet, ni expéditeur, ni extrait. Journal : nombres, codes.
"""
from __future__ import annotations

import base64
import html as _html
import logging
import re
import time
import urllib.parse
from dataclasses import dataclass
from email.header import decode_header, make_header
from typing import Callable

from . import attachments
from .google_auth import GoogleAuth, GoogleError, api_json

log = logging.getLogger("clovis.gmail")

BASE = "https://gmail.googleapis.com/gmail/v1/users/me"
LABEL_NAME = "Clovis/Publicité"
SENDER_MAX, SUBJECT_MAX, SNIPPET_MAX = 120, 200, 300
SORTED_MAX = 200
SORTED_DAYS = 30
BATCH_MAX = 50  # messages lus par passage
PAGES_MAX = 5
NOTICE_CATEGORIES = ("CATEGORY_SOCIAL", "CATEGORY_UPDATES", "CATEGORY_FORUMS")
ACTION_PUB = "pub_archive"


@dataclass(frozen=True)
class MailItem:
    id: str
    thread_id: str
    sender: str
    subject: str
    snippet: str
    category: str  # pub | notif | perso


@dataclass(frozen=True)
class SyncResult:
    personal: tuple[MailItem, ...]
    notices: tuple[MailItem, ...]
    ads: int
    to_model: int
    error: str


def gmail_auth(auth: GoogleAuth):
    """Vue d'authentification isolée pour Gmail (repli transparent sur le jeton principal si legacy)."""
    scoped = getattr(auth, "scoped_auth", None)
    return scoped("gmail") if callable(scoped) else auth


def _empty(error: str = "") -> SyncResult:
    return SyncResult((), (), 0, 0, error)


def _decode(value: str) -> str:
    try:
        return str(make_header(decode_header(value)))
    except Exception:  # noqa: BLE001 (en-tête mal formé : brut)
        return value


def headers(message: dict) -> dict[str, str]:
    """En-têtes d'un message Gmail (noms en minuscules). Publique depuis le topo autonome (A0) ; `_headers` reste l'alias."""
    payload = message.get("payload") if isinstance(message.get("payload"), dict) else {}
    out: dict[str, str] = {}
    for header in payload.get("headers") or []:
        if isinstance(header, dict) and isinstance(header.get("name"), str):
            out[header["name"].lower()] = str(header.get("value", ""))
    return out


def item(message: dict, category: str) -> MailItem:
    """Message Gmail -> `MailItem` borné (expéditeur 120, objet 200, extrait 300). Publique ; `_item` reste l'alias."""
    head = headers(message)
    return MailItem(
        id=str(message.get("id", "")), thread_id=str(message.get("threadId", "")),
        sender=_decode(head.get("from", ""))[:SENDER_MAX], subject=_decode(head.get("subject", ""))[:SUBJECT_MAX],
        snippet=str(message.get("snippet", ""))[:SNIPPET_MAX], category=category)


_headers = headers   # noms d'origine : `sync` et les tests existants les appellent encore
_item = item


def _next_id(entries: list[dict]) -> str:
    top = 0
    for entry in entries:
        text = str(entry.get("id", ""))
        if text.startswith("g") and text[1:].isdigit():
            top = max(top, int(text[1:]))
    return f"g{top + 1:08d}"


def _entries(state: dict) -> list[dict]:
    raw = state.get("sorted")
    return [dict(e) for e in raw if isinstance(e, dict)] if isinstance(raw, list) else []


def _trim(entries: list[dict], now: int) -> list[dict]:
    kept = [e for e in entries if isinstance(e.get("at"), int) and now - e["at"] <= SORTED_DAYS * 86400]
    return kept[-SORTED_MAX:]


def _ensure_label(auth: GoogleAuth, state: dict) -> str:
    label = state.get("label_id")
    if isinstance(label, str) and label:
        return label
    gauth = gmail_auth(auth)
    _, listing = api_json(gauth, "GET", f"{BASE}/labels")
    for entry in listing.get("labels") or []:
        if isinstance(entry, dict) and entry.get("name") == LABEL_NAME and entry.get("id"):
            return str(entry["id"])
    _, created = api_json(gauth, "POST", f"{BASE}/labels", {
        "name": LABEL_NAME, "labelListVisibility": "labelShow", "messageListVisibility": "show"})
    if not created.get("id"):
        raise GoogleError("http_502")
    return str(created["id"])


def _modify(auth: GoogleAuth, message_id: str, add: list[str], remove: list[str]) -> None:
    quoted = urllib.parse.quote(message_id, safe="")
    api_json(gmail_auth(auth), "POST", f"{BASE}/messages/{quoted}/modify", {"addLabelIds": add, "removeLabelIds": remove})


def _new_ids(auth: GoogleAuth, history_id: str) -> tuple[list[str], str, bool]:
    """(ids des mails arrivés en INBOX, nouveau point, point perdu)."""
    ids: list[str] = []
    newest = history_id
    token = ""
    gauth = gmail_auth(auth)
    for _ in range(PAGES_MAX):
        query = {"startHistoryId": history_id, "historyTypes": "messageAdded", "labelId": "INBOX", "maxResults": "100"}
        if token:
            query["pageToken"] = token
        status, reply = api_json(gauth, "GET", f"{BASE}/history?{urllib.parse.urlencode(query)}", allow=(404,))
        if status == 404:
            return [], "", True
        newest = str(reply.get("historyId") or newest)
        for record in reply.get("history") or []:
            for added in (record.get("messagesAdded") or []) if isinstance(record, dict) else []:
                message = added.get("message") if isinstance(added, dict) else None
                if isinstance(message, dict) and message.get("id") and message["id"] not in ids:
                    ids.append(str(message["id"]))
        token = str(reply.get("nextPageToken") or "")
        if not token:
            break
    return ids[:BATCH_MAX], newest, False


def _current_point(auth: GoogleAuth) -> str:
    _, profile = api_json(gmail_auth(auth), "GET", f"{BASE}/profile")
    return str(profile.get("historyId") or "")


def _doubt(item: MailItem, classify_doubt: Callable[[MailItem], str] | None) -> tuple[str, bool]:
    """(catégorie, modèle consulté). Sans modèle, ou réponse inutilisable : notification."""
    if classify_doubt is None:
        return "notif", False
    try:
        verdict = classify_doubt(item)
    except Exception:  # noqa: BLE001
        return "notif", True
    return (verdict if verdict in ("pub", "notif", "perso") else "notif"), True


def sync(auth: GoogleAuth, known_sender: Callable[[str], bool], classify_doubt: Callable[[MailItem], str] | None = None) -> SyncResult:
    """Lit les mails arrivés depuis le dernier point, les classe, range les publicités. Jamais d'exception."""
    try:
        state = auth.gmail_state()
    except GoogleError as error:
        return _empty(error.code)
    entries = _entries(state)
    changed = False
    personal: list[MailItem] = []
    notices: list[MailItem] = []
    ads = to_model = seen = 0
    error = ""
    new_point = ""
    try:
        history_id = str(state.get("history_id") or "")
        if not history_id:
            state = {**state, "history_id": _current_point(auth)}
            auth.save_gmail_state(state)
            return _empty()
        ids, new_point, lost = _new_ids(auth, history_id)
        if lost:
            state = {**state, "history_id": _current_point(auth)}
            auth.save_gmail_state(state)
            return _empty()
        gauth = gmail_auth(auth)
        for message_id in ids:
            query = urllib.parse.urlencode([("format", "metadata"), ("metadataHeaders", "From"), ("metadataHeaders", "Subject")])
            status, message = api_json(gauth, "GET", f"{BASE}/messages/{urllib.parse.quote(message_id, safe='')}?{query}", allow=(404,))
            if status == 404:
                continue
            labels = [x for x in (message.get("labelIds") or []) if isinstance(x, str)]
            if "INBOX" not in labels or "SENT" in labels or "DRAFT" in labels:
                continue
            seen += 1
            if "CATEGORY_PROMOTIONS" in labels:
                category = "pub"
            elif any(c in labels for c in NOTICE_CATEGORIES):
                category = "notif"
            else:
                item = _item(message, "perso")
                if known_sender(item.sender):
                    category = "perso"
                else:
                    category, used = _doubt(item, classify_doubt)
                    to_model += 1 if used else 0
            item = _item(message, category)
            if category == "pub":
                label = _ensure_label(auth, state)
                if state.get("label_id") != label:
                    state = {**state, "label_id": label}
                    changed = True
                _modify(auth, item.id, [label], ["INBOX"])
                now = int(time.time())
                entries.append({"id": _next_id(entries), "msg": item.id, "action": ACTION_PUB, "at": now, "undone": False})
                changed = True
                ads += 1
            elif category == "notif":
                notices.append(item)
            else:
                personal.append(item)
    except GoogleError as failure:
        error = failure.code
    # le point n'avance que si tout a été lu ; le rangement déjà fait reste annulable
    final = dict(state)
    if not error and new_point:
        final["history_id"] = new_point
        changed = True
    if changed:
        final["sorted"] = _trim(entries, int(time.time()))
        try:
            auth.save_gmail_state(final)
        except (GoogleError, OSError) as failure:
            error = error or getattr(failure, "code", "http_500")
    if error:
        log.warning("gmail : passage en échec (%s)", error if re.fullmatch(r"[a-z0-9_]{1,30}", str(error)) else "autre")
    log.info("gmail : %d nouveaux, %d publicités rangées, %d notifications, %d personnels, %d au modèle",
             seen, ads, len(notices), len(personal), to_model)
    return SyncResult(tuple(personal), tuple(notices), ads, to_model, error)


def sorted_log(auth: GoogleAuth, limit: int = 50) -> list[dict]:
    """Rangement récent, le plus récent d'abord : id, action, at, undone. Rien d'autre."""
    entries = _entries(auth.gmail_state())
    limit = max(1, min(int(limit), 100))
    return [{"id": str(e.get("id", "")), "action": str(e.get("action", "")), "at": int(e.get("at", 0)),
             "undone": bool(e.get("undone"))} for e in reversed(entries)][:limit]


def undo(auth: GoogleAuth, entry_id: str) -> int:
    """Remet un mail rangé dans la boîte de réception. 200 fait, 404 inconnue, 409 déjà annulée, 502 Google en échec."""
    state = auth.gmail_state()
    entries = _entries(state)
    target = next((e for e in entries if e.get("id") == entry_id), None)
    if target is None:
        return 404
    if target.get("undone"):
        return 409
    label = state.get("label_id")
    try:
        _modify(auth, str(target.get("msg", "")), ["INBOX"], [label] if isinstance(label, str) and label else [])
        target["undone"] = True
        auth.save_gmail_state({**state, "sorted": entries})
    except (GoogleError, OSError):
        return 502
    log.info("gmail : annulation (%s)", entry_id)
    return 200


# ---------------------------------------------------------------- 2.0 : recherche, lecture & brouillon (jamais d'envoi)
_MSG_ID_RE = re.compile(r"^[A-Za-z0-9_-]{4,64}$")
_ATTACH_ID_RE = re.compile(r"^[A-Za-z0-9_-]{4,512}$")
_EMAIL_RE = re.compile(r"^[^@\s<>]{1,80}@[^@\s<>]{1,120}\.[^@\s<>]{2,24}$")
_TAG_RE = re.compile(r"<[^>]+>")
BODY_TEXT_MAX = 4000
ATTACH_MAX_BYTES = 5 * 1024 * 1024
ATTACH_TEXT_MAX = 8000
ATTACH_LIST_MAX = 10


def _extract_plain(payload: dict) -> str:
    if not isinstance(payload, dict):
        return ""
    mime = str(payload.get("mimeType") or "").lower()
    body = payload.get("body") if isinstance(payload.get("body"), dict) else {}
    data = body.get("data")
    if isinstance(data, str) and data and mime in ("text/plain", "text/html"):
        pad = "=" * (-len(data) % 4)
        try:
            text = base64.urlsafe_b64decode(data + pad).decode("utf-8", "replace")
        except Exception:  # noqa: BLE001
            text = ""
        if mime == "text/html":
            text = _html.unescape(_TAG_RE.sub(" ", text))
        return " ".join(text.split())[:BODY_TEXT_MAX]
    plain_parts, html_parts = [], []
    for part in payload.get("parts") or []:
        if not isinstance(part, dict):
            continue
        pm = str(part.get("mimeType") or "").lower()
        txt = _extract_plain(part)
        if not txt:
            continue
        if pm == "text/plain" or pm.startswith("multipart/"):
            plain_parts.append(txt)
        elif pm == "text/html":
            html_parts.append(txt)
    joined = "\n".join(plain_parts or html_parts)
    return joined[:BODY_TEXT_MAX]


def search_messages(auth: GoogleAuth, query: str, limit: int = 8) -> list[dict]:
    """2.0 : recherche bornée dans Gmail (hors spam et corbeille). Lecture seule."""
    clean = " ".join(str(query or "").split())[:140]
    if not clean:
        raise GoogleError("http_400")
    size = max(1, min(int(limit), 10))
    gauth = gmail_auth(auth)
    params = urllib.parse.urlencode({"q": f"{clean} -in:spam -in:trash", "maxResults": str(size)})
    _, listing = api_json(gauth, "GET", f"{BASE}/messages?{params}")
    meta_q = urllib.parse.urlencode([("format", "metadata"), ("metadataHeaders", "From"),
                                     ("metadataHeaders", "Subject"), ("metadataHeaders", "Date")])
    rows: list[dict] = []
    for ref in (listing.get("messages") or [])[:size]:
        mid = str(ref.get("id", "")) if isinstance(ref, dict) else ""
        if not _MSG_ID_RE.fullmatch(mid):
            continue
        status, msg = api_json(gauth, "GET", f"{BASE}/messages/{mid}?{meta_q}", allow=(404,))
        if status == 404 or not isinstance(msg, dict):
            continue
        head = headers(msg)
        rows.append({
            "id": mid,
            "sender": _decode(head.get("from", ""))[:SENDER_MAX],
            "subject": _decode(head.get("subject", ""))[:SUBJECT_MAX],
            "date": str(head.get("date", ""))[:40],
            "snippet": str(msg.get("snippet", ""))[:SNIPPET_MAX],
        })
    log.info("gmail : %d messages trouvés", len(rows))
    return rows


def list_drafts(auth: GoogleAuth, limit: int = 8) -> list[dict]:
    """2.16 : liste bornée des brouillons Gmail (GET /drafts). Lecture seule."""
    size = max(1, min(int(limit), 10))
    gauth = gmail_auth(auth)
    _, listing = api_json(gauth, "GET", f"{BASE}/drafts?{urllib.parse.urlencode({'maxResults': str(size)})}")
    rows: list[dict] = []
    for ref in (listing.get("drafts") or [])[:size]:
        did = str(ref.get("id", "")) if isinstance(ref, dict) else ""
        if not _MSG_ID_RE.fullmatch(did):
            continue
        status, draft = api_json(gauth, "GET", f"{BASE}/drafts/{did}?format=metadata", allow=(404,))
        if status == 404 or not isinstance(draft, dict):
            continue
        msg = draft.get("message") if isinstance(draft.get("message"), dict) else {}
        mid = str(msg.get("id", ""))
        if not _MSG_ID_RE.fullmatch(mid):
            continue
        head = headers(msg)
        rows.append({
            "draft_id": did,
            "id": mid,
            "to": _decode(head.get("to", ""))[:SENDER_MAX],
            "subject": _decode(head.get("subject", ""))[:SUBJECT_MAX],
            "date": str(head.get("date", ""))[:40],
            "snippet": str(msg.get("snippet", ""))[:SNIPPET_MAX],
        })
    log.info("gmail : %d brouillons trouvés", len(rows))
    return rows


def _extract_attachments(payload: dict, depth: int = 0) -> list[dict]:
    """Liste bornée des pièces jointes d'un message Gmail (sans les télécharger)."""
    if not isinstance(payload, dict) or depth > 6:
        return []
    out: list[dict] = []
    name = str(payload.get("filename") or "").strip()
    mime = str(payload.get("mimeType") or "").split(";")[0].strip().lower()
    body = payload.get("body") if isinstance(payload.get("body"), dict) else {}
    att_id = body.get("attachmentId")
    if name and isinstance(att_id, str) and att_id.strip():
        try:
            size = max(0, int(body.get("size") or 0))
        except (TypeError, ValueError):
            size = 0
        out.append({"id": att_id.strip()[:512], "name": name[:120], "mime": mime[:80], "size": size})
    for part in payload.get("parts") or []:
        if len(out) >= ATTACH_LIST_MAX:
            break
        if isinstance(part, dict):
            out.extend(_extract_attachments(part, depth + 1))
    return out[:ATTACH_LIST_MAX]


def read_message(auth: GoogleAuth, message_id: str) -> dict:
    """2.0 / 2.13 : lit un message Gmail complet en texte brut borné (4 000 car. max) + liste ses pièces jointes."""
    if not isinstance(message_id, str) or not _MSG_ID_RE.fullmatch(message_id):
        raise GoogleError("http_400")
    status, msg = api_json(gmail_auth(auth), "GET", f"{BASE}/messages/{message_id}?format=full", allow=(404,))
    if status == 404 or not isinstance(msg, dict):
        raise GoogleError("http_404")
    head = headers(msg)
    payload = msg.get("payload") or {}
    body = _extract_plain(payload) or str(msg.get("snippet", ""))[:SNIPPET_MAX]
    found_attachments = _extract_attachments(payload)
    log.info("gmail : message lu (%d car., %d pièces jointes)", len(body), len(found_attachments))
    return {
        "id": message_id,
        "sender": _decode(head.get("from", ""))[:SENDER_MAX],
        "to": _decode(head.get("to", ""))[:SENDER_MAX],
        "subject": _decode(head.get("subject", ""))[:SUBJECT_MAX],
        "date": str(head.get("date", ""))[:40],
        "body": body[:BODY_TEXT_MAX],
        "attachments": found_attachments,
    }


def _sniff_kind(mime: str, filename: str, raw: bytes) -> str:
    kind = attachments.detect_kind(mime, filename)
    if kind != "other":
        return kind
    if raw[:5] == b"%PDF-":
        return "pdf"
    if raw[:4] == b"PK\x03\x04" and b"word/document.xml" in raw[:4096]:
        return "docx"
    return kind


def read_attachment(auth: GoogleAuth, message_id: str, attachment_id: str, filename: str = "", mime: str = "") -> dict:
    """2.13 : télécharge une pièce jointe Gmail et extrait son texte borné (PDF/DOCX/texte). Lecture seule."""
    if (not isinstance(message_id, str) or not _MSG_ID_RE.fullmatch(message_id)
            or not isinstance(attachment_id, str) or not _ATTACH_ID_RE.fullmatch(attachment_id)):
        raise GoogleError("http_400")
    url = f"{BASE}/messages/{urllib.parse.quote(message_id, safe='')}/attachments/{urllib.parse.quote(attachment_id, safe='')}"
    status, reply = api_json(gmail_auth(auth), "GET", url, allow=(404,))
    if status == 404 or not isinstance(reply, dict):
        raise GoogleError("http_404")
    data = reply.get("data")
    if not isinstance(data, str) or not data:
        raise GoogleError("http_404")
    if len(data) * 3 // 4 > ATTACH_MAX_BYTES:
        raise GoogleError("trop_gros")
    pad = "=" * (-len(data) % 4)
    try:
        raw = base64.urlsafe_b64decode(data + pad)
    except Exception:  # noqa: BLE001
        raise GoogleError("http_502") from None
    if len(raw) > ATTACH_MAX_BYTES:
        raise GoogleError("trop_gros")
    clean_name = attachments.display_name(filename or "piece_jointe")
    clean_mime = str(mime or "").split(";")[0].strip().lower()[:80]
    kind = _sniff_kind(clean_mime, clean_name, raw)
    text = ""
    if kind == "text":
        text = raw.decode("utf-8", errors="replace")
        if clean_mime == "text/html" or clean_name.lower().endswith((".html", ".htm")):
            text = _html.unescape(_TAG_RE.sub(" ", text))
        text = " ".join(text.split())
    elif kind == "docx":
        try:
            text = attachments.extract_docx_bytes(raw, ATTACH_TEXT_MAX + 1)
        except Exception:  # noqa: BLE001
            text = ""
    elif kind == "pdf":
        text = attachments.extract_pdf_bytes(raw, ATTACH_TEXT_MAX + 1)
    log.info("gmail : pièce jointe lue (%s, %d car.)", kind, len(text))
    return {
        "name": clean_name[:120],
        "mime": clean_mime,
        "kind": kind,
        "text": text[:ATTACH_TEXT_MAX],
        "clipped": len(text) > ATTACH_TEXT_MAX,
    }


def create_draft(auth: GoogleAuth, to: str, subject: str, body: str) -> dict:
    """2.0 : crée un brouillon Gmail (POST /drafts). N'ENVOIE JAMAIS de mail : l'utilisateur relit et envoie dans Gmail."""
    dest = str(to or "").strip()
    subj = " ".join(str(subject or "").split())[:SUBJECT_MAX]
    text = str(body or "").strip()[:BODY_TEXT_MAX]
    if not _EMAIL_RE.fullmatch(dest) or not subj or not text:
        raise GoogleError("http_400")
    subj_b64 = base64.b64encode(subj.encode("utf-8")).decode("ascii")
    mime_msg = (
        f"To: {dest}\r\n"
        f"Subject: =?utf-8?B?{subj_b64}?=\r\n"
        "MIME-Version: 1.0\r\n"
        "Content-Type: text/plain; charset=utf-8\r\n"
        "\r\n"
        f"{text}\r\n"
    ).encode("utf-8")
    raw = base64.urlsafe_b64encode(mime_msg).decode("ascii")
    _, created = api_json(gmail_auth(auth), "POST", f"{BASE}/drafts", {"message": {"raw": raw}})
    did = str(created.get("id", "")) if isinstance(created, dict) else ""
    if not did:
        raise GoogleError("http_502")
    log.info("gmail : brouillon créé")
    return {"id": did[:64]}
