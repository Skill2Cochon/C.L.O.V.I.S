"""Agenda Google (lot L6, 1.48) : créer, lire et supprimer des événements de l'agenda principal.

Heures : ISO local sans fuseau `AAAA-MM-JJTHH:MM`, fuseau de l'appareil (`time.localtime`). Un argument invalide lève
`GoogleError("http_400")` sans appel réseau. Journal : codes et nombres, jamais un titre.
"""
from __future__ import annotations

import logging
import time
import urllib.parse
from datetime import datetime, timedelta

from .google_auth import GoogleAuth, GoogleError, api_json

log = logging.getLogger("jarvis.gcal")

BASE = "https://www.googleapis.com/calendar/v3/calendars/primary/events"
FORMAT = "%Y-%m-%dT%H:%M"
TITLE_MAX = 120
MINUTES_MIN, MINUTES_MAX = 15, 480


def _parse(text: str) -> datetime:
    try:
        return datetime.strptime(text, FORMAT)
    except (TypeError, ValueError):
        raise GoogleError("http_400") from None


def _rfc3339(moment: datetime) -> str:
    """Heure locale naïve -> RFC 3339 avec le décalage de l'appareil à cet instant."""
    offset = time.strftime("%z", time.localtime(time.mktime(moment.timetuple())))
    offset = f"{offset[:3]}:{offset[3:]}" if len(offset) == 5 else "+00:00"
    return moment.strftime("%Y-%m-%dT%H:%M:00") + offset


def _local(value: object) -> str:
    """Date d'un événement Google -> `AAAA-MM-JJTHH:MM` local (ou `AAAA-MM-JJ` pour une journée entière)."""
    if not isinstance(value, dict):
        return ""
    if value.get("date"):
        return str(value["date"])
    try:
        return datetime.fromisoformat(str(value.get("dateTime", ""))).astimezone().strftime(FORMAT)
    except ValueError:
        return ""


def create_event(auth: GoogleAuth, title: str, start: str, end: str | None = None, minutes: int = 60) -> dict:
    begin = _parse(start)
    if end:
        finish = _parse(end)
    else:
        if not isinstance(minutes, int) or isinstance(minutes, bool) or not MINUTES_MIN <= minutes <= MINUTES_MAX:
            raise GoogleError("http_400")
        finish = begin + timedelta(minutes=minutes)
    clean = " ".join(str(title).split())[:TITLE_MAX]
    if finish <= begin or not clean:
        raise GoogleError("http_400")
    try:
        _, event = api_json(auth, "POST", BASE, {
            "summary": clean, "start": {"dateTime": _rfc3339(begin)}, "end": {"dateTime": _rfc3339(finish)}})
    except GoogleError as error:
        log.warning("agenda : refus (%s)", error.code)
        raise
    if not event.get("id"):
        log.warning("agenda : refus (http_502)")
        raise GoogleError("http_502")
    log.info("agenda : événement créé")
    return {"id": str(event["id"])}


def list_events(auth: GoogleAuth, start: str, days: int = 1, limit: int = 20) -> list[dict]:
    begin = _parse(start)
    days = max(1, min(int(days), 14))
    limit = max(1, min(int(limit), 50))
    query = urllib.parse.urlencode({
        "timeMin": _rfc3339(begin), "timeMax": _rfc3339(begin + timedelta(days=days)), "singleEvents": "true",
        "orderBy": "startTime", "maxResults": str(limit)})
    try:
        _, reply = api_json(auth, "GET", f"{BASE}?{query}")
    except GoogleError as error:
        log.warning("agenda : refus (%s)", error.code)
        raise
    events = [
        {"id": str(e.get("id", "")), "title": str(e.get("summary", "")), "start": _local(e.get("start")), "end": _local(e.get("end"))}
        for e in (reply.get("items") or []) if isinstance(e, dict) and e.get("status") != "cancelled"
    ][:limit]
    log.info("agenda : %d événements lus", len(events))
    return events


def delete_event(auth: GoogleAuth, event_id: str) -> bool:
    """Vrai si l'événement a été supprimé ; faux s'il n'existe plus."""
    if not isinstance(event_id, str) or not event_id:
        raise GoogleError("http_400")
    try:
        status, _ = api_json(auth, "DELETE", f"{BASE}/{urllib.parse.quote(event_id, safe='')}", allow=(404, 410))
    except GoogleError as error:
        log.warning("agenda : refus (%s)", error.code)
        raise
    if status in (404, 410):
        return False
    log.info("agenda : événement supprimé")
    return True
