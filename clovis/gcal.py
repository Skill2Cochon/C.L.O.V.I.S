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

log = logging.getLogger("clovis.gcal")

BASE = "https://www.googleapis.com/calendar/v3/calendars/primary/events"
CAL_ROOT = "https://www.googleapis.com/calendar/v3"
FORMAT = "%Y-%m-%dT%H:%M"
TITLE_MAX = 120
LOCATION_MAX = 140
DESC_MAX = 400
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


def _events_url(calendar_id: str = "primary") -> str:
    if not calendar_id or calendar_id == "primary":
        return BASE
    return f"{CAL_ROOT}/calendars/{urllib.parse.quote(calendar_id, safe='')}/events"


def create_event(auth: GoogleAuth, title: str, start: str, end: str | None = None, minutes: int = 60,
                 location: str | None = None, description: str | None = None, calendar_id: str = "primary") -> dict:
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
    payload: dict = {"summary": clean, "start": {"dateTime": _rfc3339(begin)}, "end": {"dateTime": _rfc3339(finish)}}
    if isinstance(location, str) and location.strip():
        payload["location"] = " ".join(location.split())[:LOCATION_MAX]
    if isinstance(description, str) and description.strip():
        payload["description"] = " ".join(description.split())[:DESC_MAX]
    try:
        _, event = api_json(auth, "POST", _events_url(calendar_id), payload)
    except GoogleError as error:
        log.warning("agenda : refus (%s)", error.code)
        raise
    if not event.get("id"):
        log.warning("agenda : refus (http_502)")
        raise GoogleError("http_502")
    log.info("agenda : événement créé")
    return {"id": str(event["id"])}


def list_events(auth: GoogleAuth, start: str, days: int = 1, limit: int = 20, calendar_id: str = "primary") -> list[dict]:
    begin = _parse(start)
    days = max(1, min(int(days), 14))
    limit = max(1, min(int(limit), 50))
    query = urllib.parse.urlencode({
        "timeMin": _rfc3339(begin), "timeMax": _rfc3339(begin + timedelta(days=days)), "singleEvents": "true",
        "orderBy": "startTime", "maxResults": str(limit)})
    try:
        _, reply = api_json(auth, "GET", f"{_events_url(calendar_id)}?{query}")
    except GoogleError as error:
        log.warning("agenda : refus (%s)", error.code)
        raise
    events: list[dict] = []
    for e in (reply.get("items") or []):
        if not isinstance(e, dict) or e.get("status") == "cancelled":
            continue
        row = {"id": str(e.get("id", "")), "title": str(e.get("summary", "")),
               "start": _local(e.get("start")), "end": _local(e.get("end"))}
        loc = e.get("location")
        if isinstance(loc, str) and loc.strip():
            row["location"] = " ".join(loc.split())[:LOCATION_MAX]
        meet = e.get("hangoutLink")
        if isinstance(meet, str) and meet.startswith("https://"):
            row["meet"] = meet[:160]
        link = e.get("htmlLink")
        if isinstance(link, str) and link.startswith(("https://www.google.com/calendar/", "https://calendar.google.com/")):
            row["url"] = link[:260]   # 2.10 : lien de l'événement (topo en cartes) ; jamais un autre hôte
        events.append(row)
        if len(events) >= limit:
            break
    log.info("agenda : %d événements lus", len(events))
    return events


def update_event(auth: GoogleAuth, event_id: str, title: str | None = None, start: str | None = None,
                 end: str | None = None, minutes: int | None = None, location: str | None = None,
                 description: str | None = None, calendar_id: str = "primary") -> dict:
    """2.0 : modifie un événement existant (PATCH). Au moins un champ doit être fourni."""
    if not isinstance(event_id, str) or not event_id.strip():
        raise GoogleError("http_400")
    patch: dict = {}
    if title is not None:
        clean = " ".join(str(title).split())[:TITLE_MAX]
        if not clean:
            raise GoogleError("http_400")
        patch["summary"] = clean
    if start is not None:
        begin = _parse(start)
        patch["start"] = {"dateTime": _rfc3339(begin)}
        if end is not None:
            finish = _parse(end)
            if finish <= begin:
                raise GoogleError("http_400")
            patch["end"] = {"dateTime": _rfc3339(finish)}
        elif minutes is not None:
            if not isinstance(minutes, int) or isinstance(minutes, bool) or not MINUTES_MIN <= minutes <= MINUTES_MAX:
                raise GoogleError("http_400")
            patch["end"] = {"dateTime": _rfc3339(begin + timedelta(minutes=minutes))}
    elif end is not None:
        patch["end"] = {"dateTime": _rfc3339(_parse(end))}
    if location is not None:
        patch["location"] = " ".join(str(location).split())[:LOCATION_MAX]
    if description is not None:
        patch["description"] = " ".join(str(description).split())[:DESC_MAX]
    if not patch:
        raise GoogleError("http_400")
    url = f"{_events_url(calendar_id)}/{urllib.parse.quote(event_id, safe='')}"
    try:
        _, event = api_json(auth, "PATCH", url, patch)
    except GoogleError as error:
        log.warning("agenda : modif refusée (%s)", error.code)
        raise
    log.info("agenda : événement modifié")
    return {"id": str(event.get("id", event_id))}


def list_calendars(auth: GoogleAuth, limit: int = 20) -> list[dict]:
    """2.0 : liste les agendas de l'utilisateur (principal + secondaires)."""
    size = max(1, min(int(limit), 30))
    query = urllib.parse.urlencode({"maxResults": str(size)})
    try:
        _, reply = api_json(auth, "GET", f"{CAL_ROOT}/users/me/calendarList?{query}")
    except GoogleError as error:
        log.warning("agenda liste : refus (%s)", error.code)
        raise
    rows = []
    for item in (reply.get("items") or []):
        if not isinstance(item, dict) or not item.get("id"):
            continue
        rows.append({
            "id": str(item["id"])[:160],
            "title": " ".join(str(item.get("summary") or "").split())[:TITLE_MAX],
            "primary": bool(item.get("primary")),
            "role": str(item.get("accessRole") or "")[:20],
        })
        if len(rows) >= size:
            break
    log.info("agenda : %d agendas lus", len(rows))
    return rows


def free_busy(auth: GoogleAuth, start: str, days: int = 1, calendar_id: str = "primary") -> list[dict]:
    """2.0 : plages occupées sur une période (POST /freeBusy)."""
    begin = _parse(start)
    days = max(1, min(int(days), 7))
    payload = {
        "timeMin": _rfc3339(begin),
        "timeMax": _rfc3339(begin + timedelta(days=days)),
        "items": [{"id": calendar_id or "primary"}],
    }
    try:
        _, reply = api_json(auth, "POST", f"{CAL_ROOT}/freeBusy", payload)
    except GoogleError as error:
        log.warning("agenda freebusy : refus (%s)", error.code)
        raise
    cals = reply.get("calendars") if isinstance(reply, dict) and isinstance(reply.get("calendars"), dict) else {}
    entry = cals.get(calendar_id or "primary") or (next(iter(cals.values())) if cals else {})
    busy = entry.get("busy") if isinstance(entry, dict) else []
    slots = []
    for slot in (busy or [])[:40]:
        if isinstance(slot, dict):
            s = _local({"dateTime": slot.get("start", "")})
            e = _local({"dateTime": slot.get("end", "")})
            if s and e:
                slots.append({"start": s, "end": e})
    log.info("agenda : %d plages occupées", len(slots))
    return slots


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
