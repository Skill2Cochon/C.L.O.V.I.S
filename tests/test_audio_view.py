"""1.60 : « audio en cours » (objet du mini-lecteur de la page) : `audio_now.view(desk)` lit `TopoDesk.audio_state()`.

Aucun réseau, aucune horloge réelle : le bureau du topo est celui des essais (faux Drive, horloge simulée)."""
from __future__ import annotations

import json
from datetime import timedelta

import pytest

from clovis import audio_now
from tests.test_topo_store import DAY, SHA, World

KEYS = {"id", "source", "label", "state", "position_s", "age_s", "duration_s"}


@pytest.fixture
def w(tmp_path):
    world = World(tmp_path)
    world.drive.publish()
    world.fetch()
    return world


def played(w: World, event: str, position: int = 0) -> None:
    assert w.desk.played({"date": DAY, "sha256": SHA, "event": event, "position_s": position, "cause": ""})[0] == 202


def advance(w: World, seconds: float) -> None:
    w.clock.moment = w.clock.moment + timedelta(seconds=seconds)


def test_none_at_rest(w):
    assert audio_now.view(w.desk) is None


def test_playing_after_start(w):
    played(w, "start", 72)
    view = audio_now.view(w.desk)
    assert view["state"] == "playing" and view["position_s"] == 72 and view["id"] == "topo:" + DAY
    assert view["source"] == "topo" and view["label"] == "Topo du matin"


def test_paused_after_pause(w):
    played(w, "start", 10)
    played(w, "pause", 40)
    view = audio_now.view(w.desk)
    assert view["state"] == "paused" and view["position_s"] == 40


def test_none_after_end(w):
    played(w, "start", 10)
    played(w, "end", 600)
    assert audio_now.view(w.desk) is None


def test_none_after_stop(w):
    played(w, "start", 10)
    played(w, "stop", 20)
    assert audio_now.view(w.desk) is None


def test_paused_when_silent_90s(w):
    played(w, "start", 30)
    advance(w, 91)
    view = audio_now.view(w.desk)
    assert view["state"] == "paused" and view["position_s"] == 30


def test_none_after_ttl_30min(w):
    played(w, "start", 30)
    played(w, "pause", 31)
    advance(w, 30 * 60 + 1)
    assert audio_now.view(w.desk) is None


def test_age_and_duration(w):
    played(w, "start", 5)
    advance(w, 3.4)
    view = audio_now.view(w.desk)
    assert view["age_s"] == pytest.approx(3.4, abs=0.05) and view["duration_s"] == 600
    assert isinstance(view["position_s"], int) and view["age_s"] >= 0


def test_duration_null_when_zero(w):
    w.desk._state["days"][DAY]["card"]["durée_s"] = 0   # fiche gardée à durée nulle (le contrat l'accepte)
    played(w, "start", 5)
    assert audio_now.view(w.desk)["duration_s"] is None


def test_exact_keys_no_content(w):
    played(w, "start", 5)
    view = audio_now.view(w.desk)
    assert set(view) == KEYS
    text = json.dumps(view)
    assert SHA not in text and ".mp3" not in text and len(view["label"]) <= 40


def test_yesterday_ignored(w):
    played(w, "start", 5)
    w.clock.set(8, 0, day=29)
    assert audio_now.view(w.desk) is None


def test_none_without_desk():
    assert audio_now.view(None) is None
