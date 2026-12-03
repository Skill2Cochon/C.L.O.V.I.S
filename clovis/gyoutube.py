"""2.0 : YouTube / YouTube Music en lecture seule (`youtube.readonly`, portée sensible sans audit CASA). Bibliothèque standard seule.

GET uniquement : playlists, titres d'une playlist, abonnements et vidéos aimées.
Journal : codes et nombres seulement, jamais un titre ni une chaîne.
"""
from __future__ import annotations

import logging
import re
import urllib.parse

from .google_auth import GoogleAuth, GoogleError, api_json

log = logging.getLogger("clovis.youtube")

BASE = "https://www.googleapis.com/youtube/v3"
TITLE_MAX = 100
ID_RE = re.compile(r"^[A-Za-z0-9_-]{2,80}$")


def _clean(value: object, limit: int = TITLE_MAX) -> str:
    if not isinstance(value, str):
        return ""
    return " ".join(value.split())[:limit]


def _yt_auth(auth: GoogleAuth):
    scoped = getattr(auth, "scoped_auth", None)
    return scoped("youtube") if callable(scoped) else auth


def list_playlists(auth: GoogleAuth, limit: int = 20) -> list[dict]:
    """Playlists YouTube / YouTube Music de l'utilisateur."""
    size = max(1, min(int(limit), 25))
    params = urllib.parse.urlencode({"part": "snippet,contentDetails", "mine": "true", "maxResults": str(size)})
    try:
        _, payload = api_json(_yt_auth(auth), "GET", f"{BASE}/playlists?{params}")
    except GoogleError as error:
        log.warning("youtube playlists : refus (%s)", error.code)
        raise
    rows = []
    for item in payload.get("items") or []:
        if not isinstance(item, dict) or not item.get("id"):
            continue
        snip = item.get("snippet") if isinstance(item.get("snippet"), dict) else {}
        details = item.get("contentDetails") if isinstance(item.get("contentDetails"), dict) else {}
        rows.append({
            "id": str(item["id"])[:80],
            "title": _clean(snip.get("title")),
            "count": int(details.get("itemCount") or 0),
        })
    log.info("youtube : %d playlists lues", len(rows))
    return rows[:size]


def list_playlist_items(auth: GoogleAuth, playlist_id: str, limit: int = 20) -> list[dict]:
    """Titres d'une playlist YouTube / YouTube Music."""
    if not isinstance(playlist_id, str) or not ID_RE.fullmatch(playlist_id):
        raise GoogleError("http_400")
    size = max(1, min(int(limit), 25))
    params = urllib.parse.urlencode({"part": "snippet", "playlistId": playlist_id, "maxResults": str(size)})
    try:
        _, payload = api_json(_yt_auth(auth), "GET", f"{BASE}/playlistItems?{params}")
    except GoogleError as error:
        log.warning("youtube items : refus (%s)", error.code)
        raise
    rows = []
    for item in payload.get("items") or []:
        if not isinstance(item, dict):
            continue
        snip = item.get("snippet") if isinstance(item.get("snippet"), dict) else {}
        title = _clean(snip.get("title"))
        if title:
            rows.append({"title": title, "channel": _clean(snip.get("videoOwnerChannelTitle") or snip.get("channelTitle"), 60)})
    log.info("youtube : %d titres lus", len(rows))
    return rows[:size]


def list_subscriptions(auth: GoogleAuth, limit: int = 25) -> list[dict]:
    """Chaînes YouTube auxquelles l'utilisateur est abonné."""
    size = max(1, min(int(limit), 25))
    params = urllib.parse.urlencode({"part": "snippet", "mine": "true", "maxResults": str(size), "order": "alphabetical"})
    try:
        _, payload = api_json(_yt_auth(auth), "GET", f"{BASE}/subscriptions?{params}")
    except GoogleError as error:
        log.warning("youtube subs : refus (%s)", error.code)
        raise
    rows = []
    for item in payload.get("items") or []:
        if not isinstance(item, dict):
            continue
        snip = item.get("snippet") if isinstance(item.get("snippet"), dict) else {}
        title = _clean(snip.get("title"))
        if title:
            rows.append({"title": title})
    log.info("youtube : %d abonnements lus", len(rows))
    return rows[:size]


def list_liked(auth: GoogleAuth, limit: int = 15) -> list[dict]:
    """Dernières vidéos / musiques aimées (J'aime) sur YouTube."""
    size = max(1, min(int(limit), 25))
    params = urllib.parse.urlencode({"part": "snippet", "myRating": "like", "maxResults": str(size)})
    try:
        _, payload = api_json(_yt_auth(auth), "GET", f"{BASE}/videos?{params}")
    except GoogleError as error:
        log.warning("youtube likes : refus (%s)", error.code)
        raise
    rows = []
    for item in payload.get("items") or []:
        if not isinstance(item, dict):
            continue
        snip = item.get("snippet") if isinstance(item.get("snippet"), dict) else {}
        title = _clean(snip.get("title"))
        if title:
            rows.append({"title": title, "channel": _clean(snip.get("channelTitle"), 60)})
    log.info("youtube : %d likes lus", len(rows))
    return rows[:size]
