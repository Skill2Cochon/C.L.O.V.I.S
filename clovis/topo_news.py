"""1.90 : actualités OSINT gratuites et sans clé pour le topo du matin (flux RSS/Atom publics).

Remplace les anciens relais privés par des flux publics libres, choisis par l'utilisateur dans les Réglages et l'accueil
(`topo_news_topics`). Bibliothèque standard seule (`urllib.request`, `xml.etree.ElementTree`). Hôtes HTTPS exacts, aucune
redirection suivie, délai court, taille bornée, transport injectable (les tests ne font aucune requête).
Chaque titre et résumé est nettoyé (balises HTML retirées, marqueurs neutralisés, URL/numéros/codes retirés, mots exclus
et sujets sensibles écartés) avant d'être rendu sous forme de `topo_extract.Brief`.
"""
from __future__ import annotations

import html
import http.client
import logging
import re
import urllib.error
import urllib.parse
import urllib.request
from typing import Callable

from . import policy, topo_extract

log = logging.getLogger("clovis.topo")

TOPICS = ("monde", "tech", "sante", "auto", "moto", "economie", "sport", "culture")
TIMEOUT_S = 6.0
MAX_BYTES = 256 * 1024
PER_TOPIC_MAX = 2
TOTAL_MAX = 6
TITLE_MAX = 120
SUMMARY_MAX = 320

# Flux publics gratuits sans clé : (source affichée, URL HTTPS). `fr` pour français, `en` par défaut pour les autres langues.
FEEDS: dict[str, dict[str, tuple[str, str]]] = {
    "monde": {
        "fr": ("France 24", "https://www.france24.com/fr/rss"),
        "en": ("BBC World", "https://feeds.bbci.co.uk/news/world/rss.xml"),
    },
    "tech": {
        "fr": ("Numerama", "https://www.numerama.com/feed/"),
        "en": ("Ars Technica", "https://feeds.arstechnica.com/arstechnica/technology-lab"),
    },
    "sante": {
        "fr": ("Futura Santé", "https://www.futura-sciences.com/rss/sante/actualites.xml"),
        "en": ("ScienceDaily Health", "https://www.sciencedaily.com/rss/health_medicine.xml"),
    },
    "auto": {
        "fr": ("Auto Plus", "https://www.autoplus.fr/feed"),
        "en": ("Motor1", "https://www.motor1.com/rss/news/all/"),
    },
    "moto": {
        "fr": ("Motoblouz", "https://www.motoblouz.com/enjoytheride/feed"),
        "en": ("RideApart", "https://www.rideapart.com/rss/news/all/"),
    },
    "economie": {
        "fr": ("Le Monde Économie", "https://www.lemonde.fr/economie/rss_full.xml"),
        "en": ("BBC Business", "https://feeds.bbci.co.uk/news/business/rss.xml"),
    },
    "sport": {
        "fr": ("Le Monde Sport", "https://www.lemonde.fr/sport/rss_full.xml"),
        "en": ("BBC Sport", "https://feeds.bbci.co.uk/sport/rss.xml"),
    },
    "culture": {
        "fr": ("Le Monde Culture", "https://www.lemonde.fr/culture/rss_full.xml"),
        "en": ("BBC Culture", "https://feeds.bbci.co.uk/news/entertainment_and_arts/rss.xml"),
    },
}

HOSTS = frozenset(
    urllib.parse.urlsplit(url).hostname
    for langs in FEEDS.values()
    for _src, url in langs.values()
    if urllib.parse.urlsplit(url).hostname
) | frozenset({"news.google.com"})
QUERIES_MAX = 6
QUERY_MIN = 2
QUERY_MAX = 60
PER_QUERY_MAX = 2
USER_AGENT = "Clovis/1.90 (open-source Android assistant; https://github.com/Skill2Cochon/C.L.O.V.I.S)"
Transport = Callable[[str, float, int], "tuple[int, bytes]"]
_TAG_RE = re.compile(r"<[^>]+>")


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):   # noqa: D102
        return None


_OPENER = urllib.request.build_opener(_NoRedirect)


def http_get(url: str, timeout: float = TIMEOUT_S, max_bytes: int = MAX_BYTES) -> tuple[int, bytes]:
    """GET HTTPS réel sur les hôtes exacts de `FEEDS`, sans redirection, taille bornée."""
    parts = urllib.parse.urlsplit(url)
    if (parts.scheme != "https" or parts.hostname not in HOSTS or parts.port is not None
            or parts.username is not None or "@" in parts.netloc):
        raise OSError("hôte non permis")
    request = urllib.request.Request(
        url,
        headers={"User-Agent": USER_AGENT, "Accept": "application/rss+xml, application/atom+xml, application/xml"},
        method="GET",
    )
    try:
        with _OPENER.open(request, timeout=timeout) as response:   # noqa: S310 (hôte contrôlé ci-dessus)
            body = response.read(max_bytes + 1)
            status = response.status
    except urllib.error.HTTPError as error:
        try:
            return error.code, b""
        finally:
            error.close()
    if len(body) > max_bytes:
        body = body[:max_bytes]
    return status, body


_ITEM_RE = re.compile(r"<(item|entry)\b[^>]*>(.*?)</\1>", re.IGNORECASE | re.DOTALL)
_CDATA_RE = re.compile(r"<!\[CDATA\[(.*?)\]\]>", re.DOTALL)


def _clean(raw: str, limit: int) -> str:
    unwrapped = _CDATA_RE.sub(r"\1", raw or "")
    text = html.unescape(_TAG_RE.sub(" ", html.unescape(unwrapped)))
    text = topo_extract.strip_tokens(text)
    return topo_extract.neutralize(" ".join(text.split()), limit)


def _tag_text(block: str, *names: str) -> str:
    for name in names:
        match = re.search(rf"<(?:[\w.-]+:)?{name}\b[^>]*>(.*?)</(?:[\w.-]+:)?{name}>", block, re.IGNORECASE | re.DOTALL)
        if match and match.group(1):
            return match.group(1)
    return ""


def parse_feed(body: bytes, limit: int = PER_TOPIC_MAX) -> list[tuple[str, str]]:
    """Extrait jusqu'à `limit` couples (titre, résumé) d'un flux RSS 2.0 ou Atom (sans xml.etree)."""
    return [(title, summary) for title, summary, _ in parse_feed_items(body, limit)]


_LINK_TAG_RE = re.compile(r"<(?:[\w.-]+:)?link\b([^>]*?)/?>", re.IGNORECASE)
_HREF_RE = re.compile(r'\bhref\s*=\s*["\']([^"\']+)["\']', re.IGNORECASE)
_REL_RE = re.compile(r'\brel\s*=\s*["\']([^"\']+)["\']', re.IGNORECASE)


def _safe_link(raw: str) -> str:
    """2.10 : lien d'article pour la carte du topo. HTTPS seulement, hôte public, aucun identifiant ni espace ; sinon vide."""
    text = html.unescape(_CDATA_RE.sub(r"\1", raw or "")).strip()
    if not text or len(text) > 500 or re.search(r"[\s\x00-\x1f\x7f]", text):
        return ""
    try:
        parts = urllib.parse.urlsplit(text)
        host = (parts.hostname or "").lower()
        port = parts.port
    except ValueError:
        return ""
    if (parts.scheme != "https" or not host or "@" in parts.netloc or parts.username is not None or port not in (None, 443)
            or "." not in host or host == "localhost" or host.startswith("127.") or host.endswith(".local")
            or re.fullmatch(r"[\d.]+", host)):
        return ""
    return text


def _item_link(block: str) -> str:
    """Lien d'un élément RSS (`<link>adresse</link>`) ou Atom (`<link href="adresse" rel="alternate"/>`)."""
    for match in _LINK_TAG_RE.finditer(block):
        attrs = match.group(1)
        href = _HREF_RE.search(attrs)
        rel = _REL_RE.search(attrs)
        if href and (rel is None or rel.group(1).lower() == "alternate"):
            found = _safe_link(href.group(1))
            if found:
                return found
    found = re.search(r"<link\b[^>]*>(.*?)</link>", block, re.IGNORECASE | re.DOTALL)
    return _safe_link(found.group(1)) if found else ""


def parse_feed_items(body: bytes, limit: int = PER_TOPIC_MAX) -> list[tuple[str, str, str]]:
    """Comme `parse_feed`, avec le lien sûr de l'article en troisième (vide s'il n'y en a pas de sûr)."""
    text = body.decode("utf-8", errors="replace")
    out: list[tuple[str, str, str]] = []
    for match in _ITEM_RE.finditer(text):
        block = match.group(2)
        title = _clean(_tag_text(block, "title"), TITLE_MAX)
        summary = _clean(_tag_text(block, "description", "summary", "content"), SUMMARY_MAX)
        if not title:
            continue
        out.append((title, summary or title, _item_link(block)))
        if len(out) >= limit:
            break
    return out


def _excluded_hit(text: str, excluded: tuple[str, ...]) -> bool:
    if not excluded:
        return False
    low = policy.plain_name(text)
    return any(ex and policy.plain_name(ex) in low for ex in excluded)


def feed_for(topic: str, lang: str = "fr") -> tuple[str, str] | None:
    by_lang = FEEDS.get(topic)
    if not by_lang:
        return None
    return by_lang.get("fr" if lang == "fr" else "en") or next(iter(by_lang.values()))


def parse_queries(raw: object) -> tuple[str, ...]:
    """Découpe un champ texte `topo_news_queries` en au plus 6 sujets uniques (2 à 60 car., sans URL ni @)."""
    if isinstance(raw, (list, tuple)):
        items = [str(x or "").strip() for x in raw]
    else:
        items = [part.strip() for part in re.split(r"[,;\n]+", str(raw or ""))]
    out: list[str] = []
    seen: set[str] = set()
    for item in items:
        clean = " ".join(item.split())
        if not QUERY_MIN <= len(clean) <= QUERY_MAX:
            continue
        if any(bad in clean.lower() for bad in ("http://", "https://", "<", ">", "@")):
            continue
        key = clean.lower()
        if key in seen:
            continue
        seen.add(key)
        out.append(clean)
        if len(out) >= QUERIES_MAX:
            break
    return tuple(out)


def query_url(query: str, lang: str = "fr") -> str:
    """URL HTTPS Google News RSS pour une recherche ciblée (sans clé, FR/BE ou EN/GB)."""
    q = urllib.parse.quote_plus(query)
    if str(lang or "").lower().startswith("en"):
        return f"https://news.google.com/rss/search?q={q}&hl=en-GB&gl=GB&ceid=GB:en"
    return f"https://news.google.com/rss/search?q={q}&hl=fr&gl=BE&ceid=BE:fr"


def collect_queries(raw_queries: object, lang: str = "fr", excluded: tuple[str, ...] = (),
                    transport: Transport | None = None, max_items: int = TOTAL_MAX,
                    per_query: int = PER_QUERY_MAX) -> tuple[topo_extract.Brief, ...]:
    """Récupère les brèves d'actualité ciblées pour les requêtes libres de l'utilisateur. Jamais d'exception."""
    queries = parse_queries(raw_queries)
    if not queries:
        return ()
    fetch = transport or http_get
    briefs: list[topo_extract.Brief] = []
    seen_titles: set[str] = set()
    limit_each = 1 if len(queries) >= 4 else per_query
    is_en = str(lang or "").lower().startswith("en")
    for query in queries:
        if len(briefs) >= max_items:
            break
        try:
            status, body = fetch(query_url(query, lang), TIMEOUT_S, MAX_BYTES)
        except (OSError, ValueError, http.client.HTTPException):
            continue
        if status != 200 or not body:
            continue
        fallback_src = (f"Topic {query}" if is_en else f"Veille {query}")[:40]
        text = body.decode("utf-8", errors="replace")
        added = 0
        for match in _ITEM_RE.finditer(text):
            if added >= limit_each or len(briefs) >= max_items:
                break
            block = match.group(2)
            title = _clean(_tag_text(block, "title"), TITLE_MAX)
            summary = _clean(_tag_text(block, "description", "summary", "content"), SUMMARY_MAX) or title
            src_tag = _clean(_tag_text(block, "source"), 36)
            if not title:
                continue
            norm = policy.plain_name(title)
            if not norm or norm in seen_titles:
                continue
            if _excluded_hit(title + " " + summary, excluded) or policy.looks_sensitive_message(title, summary):
                continue
            source_name = src_tag if (src_tag and not policy.looks_sensitive_message("", src_tag)) else fallback_src
            seen_titles.add(norm)
            briefs.append(topo_extract.Brief(source=source_name, titre=title, resume=summary, kind="news", url=_item_link(block)))
            added += 1
    log.info("topo queries : %d sujet(s), %d brève(s)", len(queries), len(briefs))
    return tuple(briefs)


def collect(topics: tuple[str, ...] | list[str], lang: str = "fr", excluded: tuple[str, ...] = (),
            transport: Transport | None = None, max_items: int = TOTAL_MAX) -> tuple[topo_extract.Brief, ...]:
    """Récupère les brèves d'actualité OSINT pour les thèmes choisis. Jamais d'exception."""
    if not topics:
        return ()
    fetch = transport or http_get
    briefs: list[topo_extract.Brief] = []
    seen_titles: set[str] = set()
    per_topic = 1 if len(topics) >= 4 else PER_TOPIC_MAX
    for topic in topics:
        if len(briefs) >= max_items:
            break
        entry = feed_for(topic, lang)
        if entry is None:
            continue
        source_name, url = entry
        try:
            status, body = fetch(url, TIMEOUT_S, MAX_BYTES)
        except (OSError, ValueError, http.client.HTTPException):
            continue
        if status != 200 or not body:
            continue
        for title, summary, link in parse_feed_items(body, limit=per_topic):
            if len(briefs) >= max_items:
                break
            norm = policy.plain_name(title)
            if not norm or norm in seen_titles:
                continue
            if _excluded_hit(title + " " + summary, excluded) or policy.looks_sensitive_message(title, summary):
                continue
            seen_titles.add(norm)
            briefs.append(topo_extract.Brief(source=source_name, titre=title, resume=summary, kind="news", url=link))
    log.info("topo news : %d thème(s), %d brève(s)", len(topics), len(briefs))
    return tuple(briefs)
