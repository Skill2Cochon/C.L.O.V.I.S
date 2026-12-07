"""1.51 finition serveur : lecture périmée, 90 s à usage unique, réponses fixes sans topo, genre de la ligne b7, voix verrouillée."""
from __future__ import annotations

import logging

import pytest

from clovis import topo
from tests.test_topo_store import DAY, FACTS, SHA, World, at
from tests.test_topo_voice import env, events, played, received, say  # noqa: F401 (fixture `env`)

VIBRATE = {**FACTS, "ringer": "vibreur"}
LOCKED_SAY = "Déverrouillez pour écouter votre topo."


def propose(world: World) -> None:
    received(world)
    assert world.desk.decide("deverrouillage", VIBRATE, at(8))["decision"] == "propose"


# ---------------------------------------------------------------- 1. lecture sans « position » depuis 90 s
def test_a_play_without_position_for_90_seconds_is_considered_stopped(tmp_path):
    world = World(tmp_path)
    world.drive.publish()
    world.fetch()
    world.desk.played({"date": DAY, "sha256": SHA, "event": "start", "position_s": 0, "cause": "auto"})
    world.desk.played({"date": DAY, "sha256": SHA, "event": "position", "position_s": 42, "cause": ""})
    world.clock.moment = at(8, 0).replace(second=0) + topo_delta(89)
    assert world.desk._state["days"][DAY]["playing"] is True
    world.desk.state_view()
    assert world.desk._state["days"][DAY]["playing"] is True    # 89 s : encore vivante
    world.clock.moment = at(8, 0) + topo_delta(91)
    view = world.desk.state_view()
    day = world.desk._state["days"][DAY]
    assert day["playing"] is False and day["paused"] is True and day["position_s"] == 42
    assert view["today"]["position_s"] == 42


def test_the_expired_play_never_replays_alone(tmp_path):
    world = World(tmp_path)
    world.drive.publish()
    world.fetch()
    assert world.desk.decide("deverrouillage", FACTS, at(8))["decision"] == "play"
    world.desk.played({"date": DAY, "sha256": SHA, "event": "start", "position_s": 0, "cause": "auto"})
    world.clock.moment = at(8, 5)
    world.desk.tick()
    assert world.desk.wait_part()["command"] is None
    again = world.desk.decide("deverrouillage", FACTS, at(8, 5))
    assert again["decision"] == "none" and again["reason"] == "deja_joue"   # R4 tient


def test_a_position_event_keeps_the_play_alive(tmp_path):
    world = World(tmp_path)
    world.drive.publish()
    world.fetch()
    world.desk.played({"date": DAY, "sha256": SHA, "event": "start", "position_s": 0, "cause": ""})
    for step in range(1, 6):
        world.clock.moment = at(8, 0) + topo_delta(30 * step)
        world.desk.played({"date": DAY, "sha256": SHA, "event": "position", "position_s": 30 * step, "cause": ""})
        world.desk.state_view()
    assert world.desk._state["days"][DAY]["playing"] is True


def test_the_expired_play_is_resumed_from_its_last_position_by_voice(env):
    harness, world = env
    received(world)
    played(world, "start", 0)
    played(world, "position", 77)
    world.clock.moment = at(8, 3)
    assert say(harness, "reprends mon topo")[1] == {"ok": True, "topo": True}
    assert world.desk.wait_part()["command"]["position_s"] == 77


# ---------------------------------------------------------------- 2. _unlock_at à usage unique
def test_unlock_at_is_cleared_once_it_granted_the_90_seconds(tmp_path):
    world = World(tmp_path)
    world.drive.publish()
    world.mono.t = 500.0
    world.desk.fetch("ecran", wait=True)
    world.mono.t = 540.0
    assert world.desk.decide("releve", FACTS, at(8))["reason"] == "releve_90s"
    assert world.desk._unlock_at is None


def test_a_second_relieve_cannot_reuse_the_same_unlock(tmp_path):
    world = World(tmp_path)
    world.drive.publish()
    world.mono.t = 500.0
    world.desk.fetch("ecran", wait=True)
    world.mono.t = 510.0
    first = world.desk.decide("releve", VIBRATE, at(8))   # propose : la règle a servi
    assert first["decision"] == "propose" and world.desk._unlock_at is None
    world.desk.accept(DAY, SHA, "notification")
    world.desk._state["days"][DAY]["auto_played_sha"].clear()
    world.desk._state["days"][DAY]["proposed_sha"] = ""
    world.mono.t = 520.0
    assert world.desk.decide("releve", FACTS, at(8))["reason"] == "hors_delai"


def test_a_refused_relieve_keeps_the_unlock_for_the_real_one(tmp_path):
    world = World(tmp_path)
    world.mono.t = 500.0
    world.desk.fetch("ecran", wait=True)   # rien reçu : « absent »
    assert world.desk.decide("releve", FACTS, at(8))["reason"] == "absent"
    assert world.desk._unlock_at == 500.0


# ---------------------------------------------------------------- 3. « mon topo » sans topo : réponses fixes
def test_without_a_topo_the_fixed_reply_is_short(env, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    harness, world = env
    assert say(harness, "mon topo") == (202, {"ok": True, "topo": True})
    assert [k for k, _ in events(harness)[:3]] == ["user", "reply", "idle"]
    assert events(harness)[1][1]["text"] == "Je vais le chercher."   # 29/11 : une seule demande, la relève part et lit
    assert harness.submitted == []
    text = " ".join(r.getMessage() for r in caplog.records)
    assert "topo : voix (recherche)" in text and "mon topo" not in text


def test_lis_mon_topo_without_a_topo_gets_the_same_reply(env):
    harness, world = env
    say(harness, "lis mon topo")
    assert events(harness)[1][1]["text"] == "Je vais le chercher." and harness.submitted == []


def test_without_drive_access_the_reply_says_so(env, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    harness, world = env
    world.hub.drive = False
    say(harness, "mon topo")
    assert events(harness)[1][1]["text"] == "L'accès au Drive n'est pas accordé."
    assert world.drive.calls == [] and harness.submitted == []
    assert "topo : voix sans lecture (drive_scope)" in " ".join(r.getMessage() for r in caplog.records)


# ---------------------------------------------------------------- 4. genre de la ligne b7
def test_the_b7_row_kind_is_one_the_app_accepts(tmp_path):
    world = World(tmp_path)
    propose(world)
    rows = world.desk.pending_rows()
    assert [row["id"] for row in rows] == ["b720261128"]
    assert rows[0]["kind"] in {"message", "call", "notice"}


# ---------------------------------------------------------------- 5. voix + téléphone verrouillé
def test_a_voice_play_while_locked_is_not_started_and_says_unlock(env, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    harness, world = env
    received(world)
    world.desk.locked = lambda: True
    assert say(harness, "mon topo") == (202, {"ok": True, "topo": True})
    assert [k for k, _ in events(harness)[:3]] == ["user", "reply", "idle"]
    assert events(harness)[1][1]["text"] == LOCKED_SAY
    assert world.desk.wait_part()["command"] is None and harness.submitted == []
    assert "topo : voix sans lecture (verrouille)" in " ".join(r.getMessage() for r in caplog.records)


def test_a_voice_play_while_unlocked_still_plays(env):
    harness, world = env
    received(world)
    world.desk.locked = lambda: False
    say(harness, "mon topo")
    assert world.desk.wait_part()["command"]["action"] == "play"


def test_parle_while_locked_says_unlock_and_keeps_the_proposal(env):
    harness, world = env
    propose(world)
    world.desk.locked = lambda: True
    assert say(harness, "parle") == (202, {"ok": True, "delivered": True})
    texts = [data.get("text") for kind, data in events(harness) if kind == "reply"]
    assert texts == [LOCKED_SAY]
    assert world.desk.wait_part()["command"] is None
    assert [row["id"] for row in world.desk.pending_rows()] == ["b720261128"]   # la proposition reste valable
    assert SHA not in world.desk._state["days"][DAY]["auto_played_sha"]
    world.desk.locked = lambda: False
    assert say(harness, "parle")[1] == {"ok": True, "delivered": True}
    assert world.desk.wait_part()["command"]["action"] == "play"


def test_stop_while_locked_still_works(env):
    harness, world = env
    received(world)
    played(world, "start", 0)
    world.desk.locked = lambda: True
    say(harness, "stop")
    assert world.desk.wait_part()["command"]["action"] == "stop"


def test_deliver_while_locked_is_a_409_verrouille_without_a_play_command(tmp_path):
    world = World(tmp_path)
    propose(world)
    world.desk.locked = lambda: True
    assert world.desk.deliver("b720261128") == (409, {"error": "verrouille"})
    assert world.desk.wait_part()["command"] is None and world.desk.pending_rows() != []


def test_accept_by_notification_is_not_blocked_by_the_lock(tmp_path):
    world = World(tmp_path)
    propose(world)
    world.desk.locked = lambda: True
    assert world.desk.accept(DAY, SHA, "notification")[0] == 200   # l'app exige elle-même l'authentification


def topo_delta(seconds: int):
    from datetime import timedelta
    return timedelta(seconds=seconds)
