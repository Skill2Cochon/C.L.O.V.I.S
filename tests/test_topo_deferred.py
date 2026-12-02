"""1.71 L1-d : « mon topo » ou « bonjour » dit PENDANT un tour ne pose plus la commande tout de suite : la lecture attend la
fin du tour (minuteur de 1 s, comme l'arrivée), puis part avec `after_event` si la réponse du tour vient d'être dite.
Aucun minuteur réel, aucun sommeil."""
from __future__ import annotations

import logging

import pytest

from clovis import server, topo
from tests.test_topo_start_check import FakeTimer, played
from tests.test_topo_store import DAY, SHA, World


@pytest.fixture
def w(tmp_path, monkeypatch):
    FakeTimer.made = []
    monkeypatch.setattr(topo.threading, "Timer", FakeTimer)
    world = World(tmp_path)
    world.bus = server.EventBus(clock=world.mono)
    world.desk._bus = world.bus
    world.config["routine_bonjour"] = "on"
    world.busy = True
    world.desk.busy = lambda: world.busy
    world.desk.say_fixed = lambda user, spoken: world.bus.emit("reply", {"text": spoken}) or True
    world.drive.publish()
    world.fetch()
    return world


def command(world):
    return world.desk.wait_part()["command"]


def retries() -> list[FakeTimer]:
    return [t for t in FakeTimer.made if t.interval == topo.ARRIVAL_RETRY_S]


@pytest.mark.parametrize("text,cause", [("mon topo", "voix"), ("bonjour", "bonjour")])
def test_no_command_during_the_turn_then_the_command_after_it(w, text, cause, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    assert w.desk.voice(text, deferred=True) is True
    assert command(w) is None
    (timer,) = retries()
    assert timer.interval == 1.0
    timer.fire()                       # le tour dure encore : nouvel essai
    assert command(w) is None and len(retries()) == 2
    w.bus.emit("reply", {"text": "Voilà."})   # la réponse du tour
    number = w.bus.last_id
    w.busy = False
    retries()[-1].fire()
    cmd = command(w)
    assert cmd["action"] == "play" and cmd["cause"] == cause and cmd["after_event"] == number
    messages = [r.getMessage() for r in caplog.records]
    assert "topo : lecture en attente de la fin du tour (cause %s)" % cause in messages
    assert "topo : lecture posée après le tour (2 essais)" in messages


def test_stop_during_a_turn_is_immediate(w):
    w.desk.played({"date": DAY, "sha256": SHA, "event": "start", "position_s": 3, "cause": "auto"})
    assert w.desk.voice("stop", deferred=True) is True   # un topo joue : « stop » le vise
    assert command(w)["action"] == "stop" and retries() == []


def test_cancel_wait_cancels_the_pending_play(w):
    w.desk.voice("mon topo", deferred=True)
    w.desk.cancel_wait()
    w.busy = False
    for timer in retries():
        timer.fire()
    assert command(w) is None


def test_a_stop_phrase_cancels_the_pending_play(w):
    w.desk.voice("mon topo", deferred=True)
    w.desk.voice("stop", deferred=True)   # annule l'attente même sans topo actif
    w.busy = False
    for timer in retries():
        timer.fire()
    assert command(w) is None


def test_out_of_tries_the_command_is_posted_anyway(w):
    w.desk.voice("mon topo", deferred=True)
    for _ in range(topo.ARRIVAL_TRIES + 2):
        pending = retries()[-1]
        pending.fire()
        if command(w) is not None:
            break
    cmd = command(w)
    assert cmd is not None and cmd["action"] == "play" and cmd["cause"] == "voix"


def test_a_second_deferred_request_replaces_the_first(w):
    w.desk.voice("mon topo", deferred=True)
    first = retries()[-1]
    w.desk.voice("mon topo", deferred=True)
    w.busy = False
    first.fire()
    assert command(w) is None   # l'ancienne attente est caduque
    retries()[-1].fire()
    assert command(w)["action"] == "play"


# ---------------------------------------------------------------- 1.71 C3 : tout arrêt annule la lecture mise en attente
def fire_retries(world) -> None:
    world.busy = False
    for timer in retries():
        timer.fire()


def test_the_stop_tool_cancels_the_pending_play(w):
    w.desk.voice("mon topo", deferred=True)
    assert w.desk.tool_stop() == "annule"   # rien ne jouait : l'attente est ce qui s'annule
    fire_retries(w)
    assert command(w) is None


def test_the_stop_tool_on_a_playing_topo_stops_and_cancels_the_pending_play(w):
    played(w, "start", 3)
    w.desk.voice("mon topo", deferred=True)
    assert w.desk.tool_stop() == "arret"
    fire_retries(w)
    assert command(w)["action"] == "stop"   # jamais de `play` derrière


@pytest.mark.parametrize("action", ["stop", "pause"])
def test_the_page_buttons_cancel_the_pending_play(w, action):
    played(w, "start", 3)
    w.desk.voice("mon topo", deferred=True)
    assert w.desk.audio_command(action, DAY)[0] == 202
    fire_retries(w)
    assert command(w)["action"] == action


def test_any_stop_or_pause_command_clears_the_pending_play(w):
    w.desk.voice("mon topo", deferred=True)
    w.desk._command_set("stop", "voix", DAY, 0)
    fire_retries(w)
    assert command(w)["action"] == "stop"


def test_a_play_command_does_not_clear_another_pending_play(w):
    w.desk.voice("mon topo", deferred=True)
    w.desk._command_set("play", "page", DAY, 0)   # une lecture de la page ne retire pas l'attente de la voix
    assert w.desk._deferred_post is not None


# ---------------------------------------------------------------- 1.71 C5 : les gardes sont relues à la pose différée
def test_a_topo_switched_off_meanwhile_is_not_posted(w, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    w.desk.voice("mon topo", deferred=True)
    w.config["topo_mode"] = "off"
    fire_retries(w)
    assert command(w) is None
    assert "topo : lecture différée abandonnée (inactif)" in [r.getMessage() for r in caplog.records]
    assert w.desk._deferred_post is None
