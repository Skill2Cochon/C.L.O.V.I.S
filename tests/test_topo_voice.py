"""1.51 : commandes vocales du topo (« mon topo », « stop »…) interceptées avant le modèle, réponses fixes, `b7…` livré."""
from __future__ import annotations

import pytest

from clovis import agent_notifs, server, topo
from tests import notif_harness as nh
from tests.test_topo_store import DAY, FACTS, SHA, World, at


@pytest.fixture
def env(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    world = World(tmp_path / "world")
    world.desk._bus = harness.bus   # comme `serve` : le bureau parle sur le bus du serveur
    world.desk.say_fixed = lambda user, spoken: agent_notifs.say_fixed(harness.agent, user, spoken)
    server.ClovisHandler.topo_desk = world.desk
    submitted: list[str] = []
    monkeypatch.setattr(harness.agent, "submit", lambda text, ids=(), source="page": submitted.append(text))
    harness.submitted = submitted
    yield harness, world
    harness.close()


def received(world: World) -> None:
    world.drive.publish()
    world.fetch()


def events(harness) -> list[tuple[str, dict]]:
    return [(e["type"], e["data"]) for e in harness.bus.since(0, 0)]


def say(harness, text: str, **extra):
    return harness.call("/api/chat", {"text": text, **extra})


def played(world: World, event: str, position: int) -> None:
    assert world.desk.played({"date": DAY, "sha256": SHA, "event": event, "position_s": position, "cause": "auto"})[0] == 202


def test_mon_topo_is_intercepted_before_the_model_and_queues_a_play_command(env):
    harness, world = env
    received(world)
    assert say(harness, "mon topo") == (202, {"ok": True, "topo": True})
    assert harness.submitted == []
    kinds = [kind for kind, _ in events(harness)]
    assert kinds == ["user", "idle"] and events(harness)[0][1]["text"] == "mon topo"
    command = world.desk.wait_part()["command"]
    assert command["action"] == "play" and command["cause"] == "voix" and command["date"] == DAY and command["position_s"] == 0


@pytest.mark.parametrize("text", ["lis mon topo", "Hey Jarvis, joue mon topo", "mets mon topo", "reprends mon topo", "le topo"])
def test_every_play_phrase(env, text):
    harness, world = env
    received(world)
    assert say(harness, text)[1] == {"ok": True, "topo": True} and harness.submitted == []


def test_the_command_resumes_where_it_stopped(env):
    harness, world = env
    received(world)
    played(world, "start", 0)
    played(world, "pause", 41)
    say(harness, "reprends mon topo")
    assert world.desk.wait_part()["command"]["position_s"] == 41


def test_a_finished_topo_restarts_from_zero(env):
    harness, world = env
    received(world)
    played(world, "start", 0)
    played(world, "end", 600)
    say(harness, "mon topo")
    assert world.desk.wait_part()["command"]["position_s"] == 0


def test_on_demand_marks_the_checksum_as_heard_and_works_in_the_afternoon(env):
    harness, world = env
    received(world)
    world.clock.set(15, 30)
    assert say(harness, "mon topo")[1] == {"ok": True, "topo": True}
    assert world.desk.wait_part()["command"]["action"] == "play"
    assert world.desk._state["days"][DAY]["auto_played_sha"] == [SHA]   # 1.61 : le déverrouillage ne le relance pas seul


def test_without_a_topo_a_fixed_reply_is_given_and_a_fetch_is_asked(env):
    harness, world = env
    assert say(harness, "mon topo") == (202, {"ok": True, "topo": True})
    types = events(harness)
    assert [kind for kind, _ in types[:3]] == ["user", "reply", "idle"]
    assert types[1][1]["text"] == "Je vais le chercher." and types[1][1]["expects_answer"] is False
    assert harness.submitted == []
    assert any(call[0] == "find" for call in world.drive.calls) or world.desk._running or world.desk.state_view()["last_fetch"]


def test_inactive_topo_gives_the_other_fixed_reply(env):
    harness, world = env
    world.hub.drive = False
    say(harness, "mon topo")
    assert events(harness)[1][1]["text"] == "L'accès au Drive n'est pas accordé."
    assert world.drive.calls == []


def test_stop_only_counts_while_a_topo_plays_or_is_paused(env):
    harness, world = env
    received(world)
    say(harness, "stop")
    assert harness.submitted == ["stop"]   # suit son chemin habituel, jamais le topo
    assert world.desk.wait_part()["command"] is None
    played(world, "start", 0)
    played(world, "pause", 12)
    assert say(harness, "arrête le topo") == (202, {"ok": True, "topo": True})
    command = world.desk.wait_part()["command"]
    assert command["action"] == "stop" and command["cause"] == "voix" and command["position_s"] == 12


def test_pause_is_a_stop_phrase_and_a_stopped_topo_ignores_it_again(env):
    harness, world = env
    received(world)
    played(world, "start", 0)
    assert say(harness, "pause")[1] == {"ok": True, "topo": True}
    played(world, "stop", 30)
    assert say(harness, "pause")[1] == {"ok": True}   # plus rien en lecture : phrase non prise


def test_other_sentences_go_to_the_model(env):
    harness, world = env
    received(world)
    for text in ("lis mon topo de demain", "quelle heure est-il"):
        assert say(harness, text) == (202, {"ok": True})
    assert harness.submitted == ["lis mon topo de demain", "quelle heure est-il"]


def test_not_intercepted_with_attachments_or_while_the_agent_is_busy(env, monkeypatch):
    harness, world = env
    received(world)
    harness.call("/api/chat", {"text": "mon topo", "attachments": ["inconnu"]})
    assert world.desk.wait_part()["command"] is None
    # Reprise 2 : agent occupé = la phrase du topo est quand même prise par le code (voir les tests ci-dessous).


def test_the_b7_row_counts_as_a_ready_message_and_parle_delivers_it(env):
    harness, world = env
    received(world)
    harness.call("/api/topo/decide", {"trigger": "deverrouillage", "now_local": at(8).isoformat(),
                                      "facts": {**FACTS, "ringer": "vibreur"}})
    assert harness.call("/api/events?since=0&wait=0")[1]["copilot_ready"] == 1
    assert say(harness, "parle") == (202, {"ok": True, "delivered": True})
    assert world.desk.wait_part()["command"]["action"] == "play"
    assert harness.call("/api/events?since=0&wait=0")[1]["copilot_ready"] == 0


def test_parle_after_noon_says_nothing_is_pending_instead_of_playing(env):
    harness, world = env
    received(world)
    harness.call("/api/topo/decide", {"trigger": "deverrouillage", "now_local": at(8).isoformat(),
                                      "facts": {**FACTS, "ringer": "vibreur"}})
    world.clock.set(12, 1)
    assert say(harness, "parle")[1] == {"ok": True, "delivered": False, "nothing": True}   # la proposition est tombée à midi
    assert world.desk.wait_part()["command"] is None and world.desk.pending_rows() == []


def test_voice_logs_carry_no_phrase(env, caplog):
    import logging
    caplog.set_level(logging.INFO, logger="clovis.topo")
    harness, world = env
    received(world)
    say(harness, "mon topo")
    text = " ".join(r.getMessage() for r in caplog.records)
    assert "topo : commande play (cause voix)" in text and "mon topo" not in text


def test_an_old_pause_no_longer_takes_stop_phrases_for_the_model(env):
    harness, world = env
    received(world)
    played(world, "start", 0)
    played(world, "pause", 12)
    world.clock.set(16, 0)
    assert say(harness, "arrête") == (202, {"ok": True})   # 16 h : la phrase va au modèle
    assert harness.submitted == ["arrête"]
    assert world.desk.wait_part()["command"] is None
