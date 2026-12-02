"""29/11/2026 : corrections de la relecture adverse de « mon topo » (notes internes).
M1 : lecture perdue quand l'agent est occupé à l'arrivée. M2 : relève de plus de 90 s. M3 : ordre d'arrêt hors `voice()`.
Aucun réseau, aucune horloge réelle (les nouveaux essais utilisent un délai minuscule)."""
from __future__ import annotations

import time

import pytest

from clovis import topo
from tests.test_topo_une_demande import command, done, env, gate, said, say, w  # noqa: F401 (fixtures)


@pytest.fixture(autouse=True)
def fast_retry(monkeypatch):
    monkeypatch.setattr(topo, "ARRIVAL_RETRY_S", 0.01)


def until(check, seconds: float = 3.0) -> bool:
    deadline = time.time() + seconds
    while time.time() < deadline:
        if check():
            return True
        time.sleep(0.01)
    return bool(check())


# ---------------------------------------------------------------- M1
def test_m1_an_arrival_during_a_turn_is_read_when_the_turn_ends(w):
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    busy = {"on": True}
    w.desk.busy = lambda: busy["on"]
    release.set()
    done(w)
    assert command(w) is None and said(w) == ["Je vais le chercher."]
    busy["on"] = False   # le tour se termine
    assert until(lambda: command(w) is not None)
    assert command(w)["action"] == "play" and command(w)["cause"] == "voix"
    assert said(w) == ["Je vais le chercher."]   # une seule phrase, la lecture suit


def test_m1_the_model_tool_gets_its_reading_too(w):
    release = gate(w)
    w.drive.publish()
    w.desk.busy = lambda: True   # le tour de l'agent qui a appelé l'outil
    import threading
    result: list = []
    thread = threading.Thread(target=lambda: result.append(w.desk.tool_play()))
    thread.start()
    time.sleep(0.05)
    release.set()
    thread.join(5)
    assert result and result[0][0] == "recherche"
    done(w)
    assert command(w) is None
    w.desk.busy = lambda: False
    assert until(lambda: command(w) is not None) and command(w)["action"] == "play"


def test_m1_a_turn_that_never_ends_ends_with_the_late_sentence(w, monkeypatch):
    monkeypatch.setattr(topo, "ARRIVAL_TRIES", 2)
    told: list[str] = []
    monkeypatch.setattr(w.desk, "_tell", lambda spoken, tries=0: told.append(spoken))
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    w.desk.busy = lambda: True
    release.set()
    done(w)
    assert until(lambda: told == [topo.LATE]) and command(w) is None and w.desk._topo_pending is None


# ---------------------------------------------------------------- M2
def test_m2_a_fetch_longer_than_90_seconds_still_plays(w):
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    w.mono.t += 120   # téléchargement lent : la relève aboutit après 120 s
    release.set()
    done(w)
    assert said(w) == ["Je vais le chercher."]
    assert command(w)["action"] == "play" and w.desk._bonjour_wait is None


def test_m2_a_long_fetch_without_file_still_says_the_outcome(w):
    release = gate(w)
    w.desk.voice("mon topo")
    w.mono.t += 120
    release.set()
    done(w)
    assert said(w) == ["Je vais le chercher.", topo.NO_TOPO_TODAY] and command(w) is None


def test_m2_the_wait_still_dies_with_its_fetch(w):
    w.desk.voice("mon topo")
    done(w)
    assert w.desk._bonjour_wait is None
    w.mono.t += 7200   # le minuteur, deux heures plus tard, ne lit rien
    w.drive.publish()
    w.fetch("minuteur")
    assert command(w) is None


# ---------------------------------------------------------------- M3
def test_m3_cancel_wait_stops_a_pending_search(w):
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    w.desk.cancel_wait()
    release.set()
    done(w)
    assert command(w) is None and w.desk._bonjour_wait is None


def test_m3_cancel_wait_stops_a_reading_waiting_for_the_end_of_a_turn(w):
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    busy = {"on": True}
    w.desk.busy = lambda: busy["on"]
    release.set()
    done(w)
    assert w.desk._topo_pending is not None
    w.desk.cancel_wait()
    busy["on"] = False
    time.sleep(0.1)
    assert command(w) is None and w.desk._topo_pending is None


def test_m3_the_model_stop_tool_cancels_a_pending_reading(w):
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    w.desk.busy = lambda: True
    release.set()
    done(w)
    assert w.desk.tool_stop() == "annule" and w.desk._topo_pending is None


@pytest.mark.parametrize("text", ["stop", "annule", "arrête tout", "tais-toi", "laisse tomber"])
def test_m3_a_stop_order_through_the_chat_route_cancels_the_wait(env, text):
    harness, world = env
    release = gate(world)
    world.drive.publish()
    say(harness, "mon topo")
    assert world.desk._bonjour_wait is not None
    say(harness, text)
    assert world.desk._bonjour_wait is None
    release.set()
    done(world)
    assert world.desk.wait_part()["command"] is None


@pytest.mark.parametrize("path", ["/api/stop", "/api/reset"])
def test_m3_the_stop_button_and_the_new_conversation_cancel_the_wait(env, path):
    harness, world = env
    release = gate(world)
    world.drive.publish()
    say(harness, "mon topo")
    assert world.desk._bonjour_wait is not None
    assert harness.call(path, {})[0] == 200
    assert world.desk._bonjour_wait is None
    release.set()
    done(world)
    assert world.desk.wait_part()["command"] is None
