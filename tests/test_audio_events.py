"""1.60 : l'événement `audio` (réveil seulement), le champ `audio` de `/api/events` et la longue attente de la page."""
from __future__ import annotations

import threading
import time

import pytest

from jarvis import server
from tests import notif_harness as nh
from tests.test_topo_store import DAY, SHA, World

CHANGING = ("start", "pause", "end", "stop")


@pytest.fixture
def env(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    world = World(tmp_path / "world")
    world.desk._bus = harness.bus
    server.JarvisHandler.topo_desk = world.desk
    world.drive.publish()
    world.fetch()
    yield harness, world
    harness.close()


def played(world: World, event: str, position: int = 0) -> None:
    assert world.desk.played({"date": DAY, "sha256": SHA, "event": event, "position_s": position, "cause": ""})[0] == 202


def audio_events(harness, since: int = 0) -> list[dict]:
    return [e for e in harness.bus.since(since, 0) if e["type"] == "audio"]


@pytest.mark.parametrize("event", CHANGING)
def test_played_start_pause_end_stop_emit_audio(env, event):
    harness, world = env
    before = harness.bus.last_id
    played(world, event, 10)
    assert len(audio_events(harness, before)) == 1


def test_played_position_emits_nothing(env):
    harness, world = env
    played(world, "start", 1)
    before = harness.bus.last_id
    played(world, "position", 31)
    assert harness.bus.last_id == before


def test_invalid_or_unknown_played_emits_nothing(env):
    harness, world = env
    before = harness.bus.last_id
    assert world.desk.played({"date": DAY, "sha256": "0" * 64, "event": "start", "position_s": 1, "cause": ""})[0] == 404
    assert world.desk.played({"date": DAY, "event": "start"})[0] == 400
    assert harness.bus.last_id == before


def test_events_response_has_audio_field(env):
    harness, world = env
    assert harness.call("/api/events?since=0&wait=0")[1]["audio"] is None
    played(world, "start", 72)
    audio = harness.call("/api/events?since=0&wait=0")[1]["audio"]
    assert audio["state"] == "playing" and audio["position_s"] == 72 and audio["id"] == "topo:" + DAY
    played(world, "end", 600)
    assert harness.call("/api/events?since=0&wait=0")[1]["audio"] is None


def test_events_audio_is_null_without_desk(env):
    harness, _ = env
    server.JarvisHandler.topo_desk = None
    assert harness.call("/api/events?since=0&wait=0")[1]["audio"] is None


@pytest.mark.parametrize("event,wakes", [("start", True), ("pause", True), ("end", True), ("stop", True), ("position", False)])
def test_long_poll_wakes_on_audio(env, monkeypatch, event, wakes):
    harness, world = env
    monkeypatch.setattr(server, "LONG_POLL_S", 1.5)
    if event == "position":
        played(world, "start", 1)
    since = harness.bus.last_id
    out = {}

    def wait():
        started = time.monotonic()
        out["reply"] = harness.call("/api/events?since=%d" % since, timeout=10)
        out["took"] = time.monotonic() - started
    thread = threading.Thread(target=wait)
    thread.start()
    time.sleep(0.2)
    played(world, event, 5)
    thread.join(10)
    if wakes:
        assert out["took"] < 1.0 and [e["type"] for e in out["reply"][1]["events"]] == ["audio"]
    else:
        assert out["took"] >= 1.0 and out["reply"][1]["events"] == []


def test_audio_event_data_empty(env):
    harness, world = env
    played(world, "start", 5)
    played(world, "pause", 9)
    events = audio_events(harness)
    assert events and all(e["data"] == {} for e in events)
