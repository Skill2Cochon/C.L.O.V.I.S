"""Topo autonome (version A) : lecture Gmail des dernières 24 heures, en GET seulement. Bibliothèque standard seule.

Réutilise `gmail.headers` et `gmail.item` (lecture des en-têtes et classement), `google_auth.api_json`. N'appelle jamais
`gmail.sync` (qui écrit des libellés) : rien n'est marqué lu, rangé ni supprimé. Le corps des mails retenus est lu ICI,
localement, pour le filtre sensible de `topo_facts` ; il ne part jamais au modèle sauf, pour une newsletter retenue, le texte
coupé de l'extraction (`topo_extract`). Journal : des nombres seulement.

Rangement (relecture 04, constats 1 à 3) : l'expéditeur du carnet est testé AVANT tout autre critère, quel que soit le libellé
(`perso` s'il est dans INBOX, sinon écarté : jamais une lettre). Une « lettre d'information » n'est JAMAIS déduite d'en-têtes
que n'importe qui pose ; elle exige TOUTES ces preuves : `List-Id` ; libellé Gmail PROMOTIONS, UPDATES, SOCIAL ou FORUMS (ou
« Clovis/Publicité ») ; ni In-Reply-To, References, objet Re/TR/Fwd/Antw, ni pièce jointe ; expéditeur absent du carnet (carnet
lisible À CE MOMENT : sinon aucune lettre) ; pas sensible ; historique confirmé par Gmail (`topo_history`). Une preuve illisible
ou en erreur = pas une lettre. Un mail à en-tête de liste qui n'est pas une lettre prouvée est écarté (jamais dit comme personnel).
Reçus, factures, commandes : exclus d'office.
"""
from __future__ import annotations

import base64
import html
import logging
import re
import urllib.parse
from dataclasses import dataclass
from datetime import date as Date, datetime
from typing import Callable

from . import gmail, policy, topo_history
from .copilot_analysis import neutralize
from .google_auth import GoogleAuth, GoogleError, api_json

log = logging.getLogger("clovis.topo")

QUERY = "newer_than:1d -in:spam -in:trash"
LIST_MAX = 30           # identifiants lus dans la liste
PERSONAL_MAX = 10       # mails de personnes examinés
NEWSLETTER_MAX = 6      # newsletters candidates lues
GET_MAX = 40            # lectures au total (en-têtes puis corps), plafond d'appels
BODY_MAX = 60000        # caractères de corps gardés (lecture locale)
WANTED = ("From", "Subject", "Date", "List-Unsubscribe", "List-Id", "In-Reply-To", "References",
          "Auto-Submitted", "Precedence")
LETTER_CATEGORIES = frozenset({"CATEGORY_PROMOTIONS", "CATEGORY_UPDATES", "CATEGORY_SOCIAL", "CATEGORY_FORUMS"})
HISTORY_LISTS_MAX = 2 * NEWSLETTER_MAX   # 6 candidates x 2 listes Gmail au plus
REPLY_SUBJECT = re.compile(r"^\s*(?:re|tr|fwd?|antw|aw|wg|rv|sv|vs|ref|réf)\s*(?:\[\d+\])?\s*:", re.I)
EXCLUDED_LABELS = frozenset({"SENT", "DRAFT", "SPAM", "TRASH"})
SKIP_CATEGORIES = frozenset({"CATEGORY_PROMOTIONS", *gmail.NOTICE_CATEGORIES})
RECEIPT_WORDS = frozenset({"recu", "recus", "facture", "factures", "factuur", "invoice", "receipt", "commande", "commandes",
                           "bestelling", "order", "livraison", "bevestiging", "paiement", "payment", "betaling"})
AUTOMATED_LOCAL_RE = re.compile(
    r"^(?:no[-_.]?reply|do[-_.]?not[-_.]?reply|ne[-_.]?pas[-_.]?repondre|nepasrepondre|mailer-daemon|postmaster|"
    r"notifications?|notify|alerts?|newsletters?|marketing|promo(?:tions?)?|updates?|digest|bounces?|automated|"
    r"auto[-_.]?reply|billing)(?:[._+-].*)?$",
    re.I,
)
AUTOMATED_PRECEDENCE = frozenset({"bulk", "list", "junk", "auto_reply"})


@dataclass(frozen=True)
class RawMail:
    """Un mail lu, en mémoire seulement. `body` est du texte brut local : ne sort jamais de ce serveur (hors extraction)."""
    id: str
    sender: str
    subject: str
    body: str
    date_ms: int
    kind: str   # perso | newsletter
    important: bool = False


@dataclass(frozen=True)
class MailBatch:
    personal: tuple[RawMail, ...] = ()
    newsletters: tuple[RawMail, ...] = ()
    seen: int = 0
    calls: int = 0
    error: str = ""
    skipped: int = 0   # mails lus puis écartés (pubs, notifications, reçus, lettres non prouvées) : un nombre seulement


def _get(auth: GoogleAuth, path: str, query: list[tuple[str, str]], allow: tuple[int, ...] = ()) -> tuple[int, dict]:
    url = f"{gmail.BASE}{path}?{urllib.parse.urlencode(query)}"
    return api_json(gmail.gmail_auth(auth), "GET", url, None, allow)   # GET seulement : aucun autre verbe dans ce module


def _label_id(auth: GoogleAuth) -> str:
    try:
        label = auth.gmail_state().get("label_id")
    except (GoogleError, OSError, AttributeError):
        return ""
    return label if isinstance(label, str) else ""


def _is_receipt(sender: str, subject: str) -> bool:
    return bool(RECEIPT_WORDS.intersection(policy.normalize_words(f"{sender} {subject}")))


def _sender_local(sender: str) -> str:
    found = re.search(r"([A-Za-z0-9_.+-]+)@", sender or "")
    return found.group(1) if found else ""


def _is_automated(sender: str, head: dict[str, str]) -> bool:
    auto_submitted = (head.get("auto-submitted") or "").strip().lower()
    if auto_submitted and auto_submitted != "no":
        return True
    precedence = (head.get("precedence") or "").strip().lower()
    if precedence in AUTOMATED_PRECEDENCE:
        return True
    local = _sender_local(sender)
    return bool(local and AUTOMATED_LOCAL_RE.match(local))


def contacts_readable(contacts_ok: "bool | Callable[[], bool]") -> bool:
    """Le carnet est-il lisible MAINTENANT ? (booléen fixe, ou fonction évaluée à chaque question ; erreur = non)."""
    try:
        return bool(contacts_ok() if callable(contacts_ok) else contacts_ok)
    except Exception:  # noqa: BLE001 (carnet illisible : aucune lettre)
        return False


def _letter_shape(head: dict[str, str], subject: str, labels: set[str], pub_label: str) -> bool:
    """Preuves lisibles dans les en-têtes et les libellés (l'historique et la pièce jointe viennent après)."""
    if "list-id" not in head or not (labels & LETTER_CATEGORIES or bool(pub_label and pub_label in labels)):
        return False
    return not ("in-reply-to" in head or "references" in head or REPLY_SUBJECT.match(subject))


def classify(message: dict, known_sender: Callable[[str], bool], contacts_ok: "bool | Callable[[], bool]", pub_label: str) -> str:
    """`perso`, `newsletter` (CANDIDATE : l'historique et la pièce jointe sont vérifiés ensuite) ou « » (écarté)."""
    labels = {x for x in (message.get("labelIds") or []) if isinstance(x, str)}
    mail = gmail.item(message, "perso")
    if labels & EXCLUDED_LABELS or _is_receipt(mail.sender, mail.subject):
        return ""
    if known_sender(mail.sender):   # le carnet d'abord, quel que soit le libellé (§ 6.4)
        return "perso" if "INBOX" in labels else ""
    head = gmail.headers(message)
    if "list-id" in head or "list-unsubscribe" in head:
        return "newsletter" if contacts_readable(contacts_ok) and _letter_shape(head, mail.subject, labels, pub_label) else ""
    if _is_automated(mail.sender, head):
        return ""
    if "INBOX" in labels and not labels & SKIP_CATEGORIES:
        return "perso"
    return ""


def has_attachment(part: object) -> bool:
    """Vrai si une partie du message porte un nom de fichier (pièce jointe), récursivement."""
    if not isinstance(part, dict):
        return False
    if isinstance(part.get("filename"), str) and part["filename"].strip():
        return True
    return any(has_attachment(sub) for sub in part.get("parts") or [])


def _text_of(part: object, kind: str) -> str:
    """Texte des parties `kind` (text/plain ou text/html), récursivement."""
    if not isinstance(part, dict):
        return ""
    found = []
    data = (part.get("body") or {}).get("data") if isinstance(part.get("body"), dict) else None
    if part.get("mimeType") == kind and isinstance(data, str):
        try:
            found.append(base64.urlsafe_b64decode(data + "=" * (-len(data) % 4)).decode("utf-8", "replace"))
        except (ValueError, TypeError):
            pass
    for sub in part.get("parts") or []:
        found.append(_text_of(sub, kind))
    return "\n".join(x for x in found if x)


def body_text(message: dict) -> str:
    """Texte brut du message (HTML nettoyé à défaut), local, borné. Texte caché non détectable : limite connue (cahier § 10.3)."""
    payload = message.get("payload")
    text = _text_of(payload, "text/plain")
    if not text.strip():
        text = re.sub(r"(?is)<(script|style)\b.*?</\1>|<[^>]+>", " ", html.unescape(_text_of(payload, "text/html")))
    return neutralize(text, BODY_MAX)


def _raw(message: dict, kind: str, body: str, important: bool = False) -> RawMail:
    mail = gmail.item(message, kind)
    try:
        date_ms = int(message.get("internalDate", 0))
    except (TypeError, ValueError):
        date_ms = 0
    return RawMail(mail.id, mail.sender, mail.subject, body, date_ms, kind, important=important)


def read_mails(auth: GoogleAuth, known_sender: Callable[[str], bool], contacts_ok: "bool | Callable[[], bool]",
               sensitive: "Callable[[RawMail], bool] | None" = None, today: "Date | None" = None) -> MailBatch:
    """Lit les mails de 24 h. Rend toujours un lot (erreur dans `error`, jamais une exception).

    `sensitive(mail)` dit si une lettre candidate touche un sujet sensible (défaut : le lexique de `topo_facts`) ; `today` est
    le jour réel local (défaut : maintenant) : l'historique d'une lettre doit être AVANT aujourd'hui."""
    calls = seen = skipped = 0
    chosen: list[tuple[str, str]] = []   # (id, kind), les plus récents d'abord
    metas: dict[str, dict] = {}
    history = topo_history.History(lambda path, query, allow: _get(auth, path, query, allow),
                                   today or datetime.now().date(), HISTORY_LISTS_MAX)
    try:
        pub = _label_id(auth)
        _, listing = _get(auth, "/messages", [("q", QUERY), ("maxResults", str(LIST_MAX))])
        calls += 1
        ids = [str(m["id"]) for m in (listing.get("messages") or []) if isinstance(m, dict) and m.get("id")][:LIST_MAX]
        counts = {"perso": 0, "newsletter": 0}
        limits = {"perso": PERSONAL_MAX, "newsletter": NEWSLETTER_MAX}
        for mid in ids:
            if calls >= GET_MAX - PERSONAL_MAX - NEWSLETTER_MAX or all(counts[k] >= limits[k] for k in counts):
                break
            query = [("format", "metadata")] + [("metadataHeaders", name) for name in WANTED]
            status, message = _get(auth, f"/messages/{urllib.parse.quote(mid, safe='')}", query, (404,))
            calls += 1
            if status == 404:
                continue
            seen += 1
            kind = classify(message, known_sender, contacts_ok, pub)
            if kind and counts[kind] < limits[kind]:
                counts[kind] += 1
                chosen.append((mid, kind))
                metas[mid] = message
            elif not kind:
                skipped += 1
        rows: list[RawMail] = []
        for mid, kind in chosen:   # corps lu localement, seulement pour les mails retenus
            if calls >= GET_MAX:
                break
            _, full = _get(auth, f"/messages/{urllib.parse.quote(mid, safe='')}", [("format", "full")])
            calls += 1
            merged = {**metas[mid], **full}
            labels = {x for x in (merged.get("labelIds") or ()) if isinstance(x, str)}
            mail_obj = gmail.item(merged, kind)
            important = kind == "perso" and (known_sender(mail_obj.sender) or bool(labels & {"IMPORTANT", "STARRED"}))
            raw = _raw(merged, kind, body_text(full), important=important)
            if kind == "newsletter" and not _proven_letter(raw, full, history, sensitive, contacts_ok):
                skipped += 1
                continue
            rows.append(raw)
    except GoogleError as error:
        log.warning("topo auto : gmail en échec (%s)", error.code if re.fullmatch(r"[a-z0-9_]{1,30}", error.code) else "autre")
        return MailBatch(seen=seen, calls=calls + history.requests, error=error.code, skipped=skipped)
    rows.sort(key=lambda m: -m.date_ms)
    return MailBatch(tuple(m for m in rows if m.kind == "perso"), tuple(m for m in rows if m.kind == "newsletter"), seen,
                     calls + history.requests, skipped=skipped)


def _proven_letter(raw: RawMail, full: dict, history: "topo_history.History", sensitive: "Callable[[RawMail], bool] | None",
                   contacts_ok: "bool | Callable[[], bool]") -> bool:
    """Dernières preuves d'une lettre candidate : pas de pièce jointe, pas sensible, carnet lisible, historique de Gmail."""
    if has_attachment(full.get("payload")) or not contacts_readable(contacts_ok):
        return False
    if sensitive is None:
        from . import topo_facts   # import tardif : topo_facts importe ce module
        def sensitive(mail: RawMail) -> bool:   # noqa: E306
            return topo_facts.is_sensitive(mail.subject, mail.body, sender=mail.sender)
    try:
        if sensitive(raw):
            return False
    except Exception:  # noqa: BLE001 (contrôle illisible : pas une lettre)
        return False
    return history.is_known_letter(raw.sender)
