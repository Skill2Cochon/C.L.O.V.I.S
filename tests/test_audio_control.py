"""1.60 : `POST /api/audio/control` (pause / reprise / couper) : même commande que la voix, mêmes gardes, cause `page`.

Aucun réseau ; vrai serveur HTTP local (banc de notifications) et faux Drive."""
from __future__ import annotations

import logging

import pytest

from jarvis import audio_now, server
from tests import notif_harness as nh
from tests.test_topo_store import DAY, SHA, World

ID = "topo:" + DAY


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


def push(harness, action: str, ident: str = ID, **over):
    return harness.call("/api/audio/control", {"id": ident, "action": action, **over})


def command(world: World):
    return world.desk.wait_part()["command"]


def test_pause_sets_pause_command(env):
    harness, world = env
    played(world, "start", 72)
    assert push(harness, "pause") == (202, {"ok": True, "state": "pending"})
    cmd = command(world)
    assert cmd["action"] == "pause" and cmd["date"] == DAY and cmd["position_s"] == 72


def test_pause_on_paused_200_posts_the_command_anyway(env):
    """1.61 : même réponse 200 qu'avant, mais la commande part (l'app rend définitive une pause de Jarvis, de focus ou
    d'appel). Avant la 1.61 aucune commande n'était posée (D3 de la relecture 1.60)."""
    harness, world = env
    played(world, "start", 5)
    played(world, "pause", 9)
    seq = world.desk._state["cmd_seq"]
    assert push(harness, "pause") == (200, {"ok": True, "state": "paused"})
    assert world.desk._state["cmd_seq"] == seq + 1


def test_resume_sets_play_with_position(env):
    harness, world = env
    played(world, "start", 5)
    played(world, "pause", 90)
    assert push(harness, "resume") == (202, {"ok": True, "state": "pending"})
    cmd = command(world)
    assert cmd["action"] == "play" and cmd["position_s"] == 90 and cmd["cause"] == "page"


def test_resume_on_playing_200_no_command(env):
    harness, world = env
    played(world, "start", 5)
    seq = world.desk._state["cmd_seq"]
    assert push(harness, "resume") == (200, {"ok": True, "state": "playing"})
    assert world.desk._state["cmd_seq"] == seq


def test_resume_locked_409(env):
    harness, world = env
    played(world, "start", 5)
    played(world, "pause", 9)
    world.desk.locked = lambda: True
    assert push(harness, "resume") == (409, {"ok": False, "error": "verrouille"})
    assert command(world) is None


def test_resume_calls_verify_unlock_outside_lock(env):
    harness, world = env
    played(world, "start", 5)
    played(world, "pause", 9)
    seen = []

    def verify():
        seen.append(world.desk._lock._is_owned())
        world.desk.locked = lambda: False
        return True
    world.desk.locked = lambda: True
    world.desk.verify_unlock = verify
    assert push(harness, "resume")[0] == 202
    assert seen == [False]


def test_resume_without_file_no_fetch(env):
    harness, world = env
    played(world, "start", 5)
    played(world, "pause", 9)
    world.desk._file(DAY).unlink()
    world.desk._state["days"][DAY]["taken"] = False
    calls = len(world.drive.calls)
    assert push(harness, "resume") == (409, {"ok": False, "error": "indisponible"})
    assert len(world.drive.calls) == calls and command(world) is None


def test_stop_sets_stop_command(env):
    harness, world = env
    played(world, "start", 33)
    assert push(harness, "stop") == (202, {"ok": True, "state": "pending"})
    cmd = command(world)
    assert cmd["action"] == "stop" and cmd["position_s"] == 33
    played(world, "pause", 40)
    assert push(harness, "stop")[0] == 202   # aussi depuis la pause


def test_stop_when_nothing_404(env):
    harness, _ = env
    assert push(harness, "stop") == (404, {"ok": False, "error": "aucun_audio"})
    assert push(harness, "pause")[0] == 404 and push(harness, "resume")[0] == 404


def test_wrong_id_404(env):
    harness, world = env
    played(world, "start", 5)
    assert push(harness, "pause", "topo:2026-11-27")[0] == 404
    assert command(world) is None


@pytest.mark.parametrize("body", [{"id": ID, "action": "seek"}, {"id": ID}, {"action": "pause"}, {"id": 5, "action": "pause"},
                                  {"id": "mp3:" + DAY, "action": "pause"}, {"id": "topo:2026-13-45", "action": "pause"},
                                  {"id": ID, "action": ["pause"]}])
def test_bad_action_400(env, body):
    harness, _ = env
    assert harness.call("/api/audio/control", body) == (400, {"ok": False, "error": "corps invalide"})


def test_no_desk_503(env):
    harness, _ = env
    server.JarvisHandler.topo_desk = None
    assert push(harness, "pause") == (503, {"ok": False, "error": "audio indisponible"})
    assert audio_now.control(None, {"id": ID, "action": "pause"})[0] == 503


def test_unauthorized_401(env):
    harness, _ = env
    assert harness.call("/api/audio/control", {"id": ID, "action": "pause"}, key=None)[0] == 401
    assert harness.call("/api/audio/control", {"id": ID, "action": "pause"}, key="mauvaise")[0] == 401


def test_command_cause_page(env, caplog):
    harness, world = env
    caplog.set_level(logging.INFO, logger="jarvis.topo")
    played(world, "start", 5)
    push(harness, "pause")
    assert command(world)["cause"] == "page"
    assert "topo : commande pause (cause page)" in [r.getMessage() for r in caplog.records]


def test_no_user_reply_idle_events(env):
    harness, world = env
    played(world, "start", 5)
    before = harness.bus.last_id
    push(harness, "pause")
    push(harness, "stop")
    kinds = {e["type"] for e in harness.bus.since(before, 0)}
    assert kinds <= {"audio"} and not kinds & {"user", "reply", "idle"}


def test_journal_no_content(env, caplog):
    harness, world = env
    caplog.set_level(logging.DEBUG)
    played(world, "start", 5)
    push(harness, "pause")
    played(world, "pause", 9)
    push(harness, "resume")
    push(harness, "stop")
    text = " ".join(r.getMessage() for r in caplog.records)
    assert SHA not in text and ".mp3" not in text and "Topo du matin" not in text


def test_page_command_expires_before_the_page_gives_up(env):
    """D2 : une commande de la page ne doit plus être livrée après les 10 s d'attente de la page."""
    harness, world = env
    played(world, "start", 5)
    assert push(harness, "pause")[0] == 202
    assert world.desk._command["until"] - world.desk._mono() <= 12.5
    assert world.desk.wait_part()["command"] is not None
    world.desk._command["until"] = world.desk._mono() - 0.1
    assert world.desk.wait_part()["command"] is None


def test_stop_on_paused_closes_the_bar_without_phone_answer(env):
    """D1 : « Couper » sur une pause dont l'app ne répond pas ferme l'état serveur et réveille la page."""
    harness, world = env
    played(world, "start", 5)
    played(world, "pause", 9)
    assert world.desk.audio_state()["state"] == "paused"
    assert push(harness, "stop") == (202, {"ok": True, "state": "pending"})
    assert command(world)["action"] == "stop"
    assert world.desk.audio_state() is None
    assert push(harness, "stop")[0] == 404


def test_stop_while_playing_keeps_waiting_for_the_phone(env):
    harness, world = env
    played(world, "start", 5)
    assert push(harness, "stop")[0] == 202
    assert world.desk.audio_state()["state"] == "playing"
