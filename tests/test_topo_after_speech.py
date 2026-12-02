"""1.71 L1-c : règle centrale « une phrase vient d'être dite ». `EventBus.spoken_within` note le dernier `reply` NON muet ;
`TopoDesk` pose `after_event` dans la commande `play` (clé absente sinon). Aucune horloge réelle, aucun minuteur réel."""
from __future__ import annotations

import threading
import time

import pytest

from jarvis import server, topo
from tests.test_topo_start_check import FakeTimer
from tests.test_topo_store import DAY, World

KEYS = {"seq", "action", "cause", "date", "position_s"}


class Clock:
    def __init__(self):
        self.t = 100.0

    def __call__(self):
        return self.t


# ---------------------------------------------------------------- le bus
def test_spoken_within_returns_the_number_of_a_recent_loud_reply():
    clock = Clock()
    bus = server.EventBus(clock=clock)
    bus.emit("user", {})
    bus.emit("reply", {"text": "a", "expects_answer": False})   # numéro 2
    clock.t += 2
    assert bus.spoken_within(5) == 2


def test_a_quiet_reply_does_not_count():
    bus = server.EventBus(clock=Clock())
    bus.emit("reply", {"text": "a", "quiet": True})
    assert bus.spoken_within(5) == 0


def test_an_old_reply_does_not_count():
    clock = Clock()
    bus = server.EventBus(clock=clock)
    bus.emit("reply", {"text": "a"})
    clock.t += 6
    assert bus.spoken_within(5) == 0 and bus.spoken_within(10) == 1


def test_nothing_said_gives_zero_and_a_quiet_reply_keeps_the_previous_loud_one():
    bus = server.EventBus(clock=Clock())
    assert bus.spoken_within(5) == 0
    bus.emit("reply", {"text": "a"})
    bus.emit("reply", {"text": "b", "quiet": True})
    assert bus.spoken_within(5) == 1


def test_emit_keeps_its_behaviour():
    bus = server.EventBus()
    assert bus.emit("reply", {"text": "x"}) is None
    assert [e["id"] for e in bus.since(0, 0)] == [1] and bus.last_id == 1


# ---------------------------------------------------------------- le bureau
@pytest.fixture
def w(tmp_path, monkeypatch):
    FakeTimer.made = []
    monkeypatch.setattr(topo.threading, "Timer", FakeTimer)
    world = World(tmp_path)
    world.bus = server.EventBus(clock=world.mono)
    world.desk._bus = world.bus
    world.config["routine_bonjour"] = "on"
    world.desk.say_fixed = lambda user, spoken: world.bus.emit("reply", {"text": spoken}) or True
    return world


def command(world):
    return world.desk.wait_part()["command"]


def received(world):
    world.drive.publish()
    world.fetch()


def test_bonjour_says_the_greeting_then_the_command_carries_its_number(w):
    received(w)
    assert w.desk.voice("bonjour") is True
    greeting = next(e["id"] for e in w.bus._events if e["type"] == "reply")
    assert command(w)["after_event"] == greeting


def test_mon_topo_by_the_rule_has_no_after_event(w):
    received(w)
    w.desk.voice("mon topo")
    assert set(command(w)) == KEYS


def test_a_routine_play_after_a_phrase_carries_the_key(w):
    received(w)
    tail, start = w.desk.routine_topo(None)
    assert tail == "" and start is not None
    w.bus.emit("reply", {"text": "Bonjour."})
    number = w.bus.last_id
    start()
    assert command(w)["after_event"] == number and command(w)["cause"] == "routine"


def test_the_keys_are_unchanged_without_a_recent_phrase(w):
    received(w)
    w.desk._command_set("play", "voix", DAY, 0)
    assert set(command(w)) == KEYS


def test_a_stop_never_carries_the_key_even_after_a_phrase(w):
    received(w)
    w.bus.emit("reply", {"text": "x"})
    w.desk._command_set("stop", "voix", DAY, 0)
    assert "after_event" not in command(w)


def test_a_bus_without_the_method_gives_no_key(w):
    class Plain:
        def emit(self, kind, data):
            pass

    received(w)
    w.desk._bus = Plain()
    w.desk._command_set("play", "voix", DAY, 0)
    assert set(command(w)) == KEYS


@pytest.mark.parametrize("seconds,present", [(2, True), (30, False)])
def test_the_arrival_after_the_search_phrase(w, seconds, present):
    release = threading.Event()
    original = w.drive.list_day

    def slow(auth, folder, date):
        assert release.wait(5)
        return original(auth, folder, date)

    w.drive.list_day = slow
    w.drive.publish()
    assert w.desk.voice("mon topo") is True   # « Je vais le chercher. »
    phrase = next(e["id"] for e in w.bus._events if e["type"] == "reply")
    w.mono.t += seconds
    release.set()
    deadline = time.time() + 5
    while w.desk._running and time.time() < deadline:
        time.sleep(0.01)
    cmd = command(w)
    assert cmd["action"] == "play"
    assert ("after_event" in cmd) is present
    if present:
        assert cmd["after_event"] == phrase
