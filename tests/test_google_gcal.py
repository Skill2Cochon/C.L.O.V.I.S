"""Agenda Google : créer, lire, supprimer. `fetch` simulé, aucun réseau."""
from __future__ import annotations

import json
import time
import urllib.parse

import pytest

from jarvis import gcal
from jarvis.google_auth import GoogleAuth, GoogleError


class Fake:
    def __init__(self) -> None:
        self.calls: list[tuple[str, str, dict | None]] = []
        self.status = 200
        self.reply: dict = {}

    def __call__(self, method, url, headers, body, timeout):
        self.calls.append((method, url, json.loads(body) if body else None))
        return self.status, json.dumps(self.reply).encode()


@pytest.fixture
def env(tmp_path):
    fake = Fake()
    path = tmp_path / "google.json"
    path.write_text(json.dumps({"version": 1, "client_id": "c", "refresh_token": "rt", "access_token": "at",
                                "access_expires": int(time.time()) + 3000, "scopes": [], "connected_at": 1, "gmail": {}}))
    auth = GoogleAuth(path, fake)
    yield auth, fake
    auth.close()


def test_create_event_with_minutes(env):
    auth, fake = env
    fake.reply = {"id": "ev1"}
    assert gcal.create_event(auth, "  Dentiste  ", "2026-12-01T14:30", minutes=45) == {"id": "ev1"}
    method, url, body = fake.calls[0]
    assert method == "POST" and url.endswith("/calendars/primary/events")
    assert body["summary"] == "Dentiste"
    assert body["start"]["dateTime"].startswith("2026-12-01T14:30:00") and body["end"]["dateTime"].startswith("2026-12-01T15:15:00")
    assert body["start"]["dateTime"][-6] in "+-" and body["start"]["dateTime"][-3] == ":"


def test_create_event_with_end_and_title_cap(env):
    auth, fake = env
    fake.reply = {"id": "ev2"}
    gcal.create_event(auth, "x" * 300, "2026-12-01T09:00", "2026-12-01T10:00")
    assert len(fake.calls[0][2]["summary"]) == 120 and fake.calls[0][2]["end"]["dateTime"].startswith("2026-12-01T10:00")


@pytest.mark.parametrize("title,start,end,minutes", [
    ("a", "demain", None, 60), ("a", "2026-12-01T09:00", None, 10), ("a", "2026-12-01T09:00", None, 481),
    ("a", "2026-12-01T09:00", "2026-12-01T08:00", 60), ("   ", "2026-12-01T09:00", None, 60), ("a", "2026-12-01T09:00", "bof", 60)])
def test_create_event_rejects_bad_arguments_without_network(env, title, start, end, minutes):
    auth, fake = env
    with pytest.raises(GoogleError) as error:
        gcal.create_event(auth, title, start, end, minutes)
    assert error.value.code == "http_400" and fake.calls == []


def test_create_event_google_failure_and_missing_id(env):
    auth, fake = env
    fake.status = 403
    with pytest.raises(GoogleError) as error:
        gcal.create_event(auth, "a", "2026-12-01T09:00")
    assert error.value.code == "http_403"
    fake.status, fake.reply = 200, {}
    with pytest.raises(GoogleError):
        gcal.create_event(auth, "a", "2026-12-01T09:00")


def test_list_events_shapes_and_bounds(env):
    auth, fake = env
    fake.reply = {"items": [
        {"id": "a", "summary": "Réunion", "start": {"dateTime": "2026-12-01T10:00:00+00:00"}, "end": {"dateTime": "2026-12-01T11:00:00+00:00"}},
        {"id": "b", "start": {"date": "2026-12-02"}, "end": {"date": "2026-12-03"}},
        {"id": "c", "summary": "Annulé", "status": "cancelled", "start": {}, "end": {}}]}
    events = gcal.list_events(auth, "2026-12-01T00:00", days=99, limit=999)
    assert [e["id"] for e in events] == ["a", "b"]
    assert set(events[0]) == {"id", "title", "start", "end"} and len(events[0]["start"]) == 16 and events[0]["title"] == "Réunion"
    assert events[1] == {"id": "b", "title": "", "start": "2026-12-02", "end": "2026-12-03"}
    query = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(fake.calls[0][1]).query))
    assert query["maxResults"] == "50" and query["singleEvents"] == "true" and query["orderBy"] == "startTime"
    assert query["timeMin"].startswith("2026-12-01T00:00:00") and query["timeMax"].startswith("2026-12-15T00:00:00")


def test_list_events_bad_start(env):
    auth, fake = env
    with pytest.raises(GoogleError):
        gcal.list_events(auth, "hier")
    assert fake.calls == []


def test_delete_event(env):
    auth, fake = env
    fake.status = 204
    assert gcal.delete_event(auth, "ev/1") is True
    assert fake.calls[0][0] == "DELETE" and fake.calls[0][1].endswith("/events/ev%2F1")
    fake.status = 404
    assert gcal.delete_event(auth, "ev1") is False
    fake.status = 410
    assert gcal.delete_event(auth, "ev1") is False
    fake.status = 500
    with pytest.raises(GoogleError):
        gcal.delete_event(auth, "ev1")
    with pytest.raises(GoogleError):
        gcal.delete_event(auth, "")


def test_not_connected_raises_and_logs_no_title(tmp_path, caplog):
    auth = GoogleAuth(tmp_path / "none.json", Fake())
    with pytest.raises(GoogleError) as error:
        gcal.create_event(auth, "TITRE-PRIVE", "2026-12-01T09:00")
    assert error.value.code == "not_connected"
    fake = Fake()
    fake.reply = {"id": "e"}
    path = tmp_path / "g2.json"
    path.write_text(json.dumps({"refresh_token": "rt", "access_token": "at", "access_expires": int(time.time()) + 3000}))
    with caplog.at_level("INFO"):
        gcal.create_event(GoogleAuth(path, fake), "TITRE-PRIVE", "2026-12-01T09:00")
    assert "agenda : événement créé" in caplog.text and "TITRE-PRIVE" not in caplog.text
