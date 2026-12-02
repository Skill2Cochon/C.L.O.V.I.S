"""1.53 : interception des phrases de routine avant le modèle, après le topo ; mêmes gardes que « bonjour » ;
« bonjour » identique à la 1.51 quand r1 est la routine livrée."""
from __future__ import annotations

import pytest

from clovis import agent_notifs, routines, server
from tests.test_topo_store import DAY
from tests.test_topo_voice import env, events, received, say  # noqa: F401 (fixture `env`)


class QuietPhone:
    def __init__(self):
        self.calls = []

    def media_control(self, action):
        self.calls.append(("media", action))

    def torch(self, on):
        self.calls.append(("torch", on))

    def set_volume(self, stream, level):
        self.calls.append(("volume", stream, level))

    def volume_levels(self):
        return {"music": {"level": 5, "max": 15}}

    def clock(self, *a, **k):
        self.calls.append(("clock",))


@pytest.fixture
def full(env, tmp_path):   # noqa: F811
    harness, world = env
    fake = QuietPhone()
    desk = routines.RoutineDesk(tmp_path / "routines.json", lambda: world.config, topo=world.desk, hub=None, phone=fake,
                                say_fixed=lambda user, spoken: agent_notifs.say_fixed(harness.agent, user, spoken))
    world.desk.routine_owns_bonjour = desk.topo_serves_bonjour
    server.ClovisHandler.routine_desk = desk
    yield harness, world, desk, fake
    server.ClovisHandler.routine_desk = None


def replies(harness) -> list[str]:
    return [data["text"] for kind, data in events(harness) if kind == "reply"]


def test_bonne_nuit_is_taken_before_the_model(full):
    harness, world, desk, fake = full
    desk.toggle("r2", True)
    assert say(harness, "bonne nuit") == (202, {"ok": True, "routine": True})
    assert harness.submitted == [] and replies(harness) == ["Bonne nuit."]
    assert [k for k, _ in events(harness)] == ["user", "reply", "idle"]
    assert ("torch", False) in fake.calls


def test_the_topo_still_comes_first(full):
    harness, world, desk, fake = full
    received(world)
    desk.toggle("r2", True)
    assert say(harness, "mon topo") == (202, {"ok": True, "topo": True})


def test_a_longer_phrase_goes_to_the_model(full):
    harness, world, desk, fake = full
    desk.toggle("r2", True)
    assert say(harness, "bonne nuit et envoie un message à Marc")[1] == {"ok": True}
    assert harness.submitted == ["bonne nuit et envoie un message à Marc"] and fake.calls == []


def test_not_taken_as_the_answer_to_a_question_of_clovis(full):
    harness, world, desk, fake = full
    desk.toggle("r2", True)
    harness.agent._question_at = harness.agent._clock()
    assert say(harness, "bonne nuit")[1] == {"ok": True} and harness.submitted == ["bonne nuit"] and fake.calls == []


def test_a_question_asked_60_s_ago_still_makes_the_phrase_an_answer(full):
    harness, world, desk, fake = full
    desk.toggle("r2", True)
    harness.agent._question_at = harness.agent._clock() - 60   # hors des 45 s du « bonjour », dans les 120 s du contrat
    assert say(harness, "bonne nuit")[1] == {"ok": True} and harness.submitted == ["bonne nuit"] and fake.calls == []
    harness.agent._question_at = harness.agent._clock() - 130
    assert say(harness, "bonne nuit")[1] == {"ok": True, "routine": True}


def test_a_second_phrase_during_a_run_is_swallowed_not_sent_to_the_model(full):
    harness, world, desk, fake = full
    desk.toggle("r2", True)
    assert desk._exec.acquire(False)
    assert say(harness, "bonne nuit") == (202, {"ok": True, "routine": True})
    assert harness.submitted == [] and fake.calls == []


def test_bonjour_not_ready_locked_and_settings(full):
    harness, world, desk, fake = full
    assert say(harness, "bonjour", source="voix") == (202, {"ok": True, "topo": True})   # pas prêt : phrase fixe, pas le modèle
    assert harness.submitted == []
    world.config["routine_bonjour"] = "off"
    assert say(harness, "bonjour")[1] == {"ok": True} and harness.submitted == ["bonjour"]
    world.config["routine_bonjour"] = "on"
    assert say(harness, "bonjour", source="voix") == (202, {"ok": True, "topo": True})
    world.config["routines_mode"] = "off"
    assert say(harness, "bonjour", source="voix") == (202, {"ok": True, "topo": True})   # moteur coupé : comme en 1.51


def test_bonjour_setting_off_at_first_start_then_on_is_served_like_1_51(env, tmp_path):
    harness, world = env
    world.config["routine_bonjour"] = "off"
    desk = routines.RoutineDesk(tmp_path / "fresh-routines.json", lambda: world.config, topo=world.desk, hub=None, phone=QuietPhone(),
                                say_fixed=lambda user, spoken: agent_notifs.say_fixed(harness.agent, user, spoken))
    world.desk.routine_owns_bonjour = desk.topo_serves_bonjour
    server.ClovisHandler.routine_desk = desk
    try:
        received(world)
        assert desk.get("r1")[1]["routine"]["actif"] is False
        world.config["routine_bonjour"] = "on"   # l'interrupteur de la page est rallumé
        assert say(harness, "bonjour", source="voix") == (202, {"ok": True, "topo": True})
        assert replies(harness) == ["Bonjour Monsieur."] and harness.submitted == []
    finally:
        server.ClovisHandler.routine_desk = None


def test_not_taken_during_an_approval_card(full, monkeypatch):
    harness, world, desk, fake = full
    desk.toggle("r2", True)
    monkeypatch.setattr(type(harness.agent), "awaiting_confirmation", property(lambda self: True))
    assert say(harness, "bonne nuit")[1] == {"ok": True}
    assert fake.calls == [] and replies(harness) == [] and harness.submitted == ["bonne nuit"]


def test_engine_off_sends_the_phrase_to_the_model(full):
    harness, world, desk, fake = full
    desk.toggle("r2", True)
    world.config["routines_mode"] = "off"
    assert say(harness, "bonne nuit")[1] == {"ok": True} and harness.submitted == ["bonne nuit"]


def test_no_routine_event_for_a_typed_phrase_that_matches_nothing(full):
    harness, world, desk, fake = full
    assert say(harness, "je pars")[1] == {"ok": True} and harness.submitted == ["je pars"]   # r3 éteinte


# ---------------------------------------------------------------- « bonjour » : identique à la 1.51
def test_bonjour_with_r1_on_is_the_1_51_behaviour(full):
    harness, world, desk, fake = full
    received(world)
    assert say(harness, "bonjour", source="voix") == (202, {"ok": True, "topo": True})
    assert replies(harness) == ["Bonjour Monsieur."] and harness.submitted == []
    cmd = world.desk.wait_part()["command"]
    assert cmd["action"] == "play" and cmd["cause"] == "bonjour" and cmd["date"] == DAY


def test_bonjour_with_r1_off_goes_to_the_model(full):
    harness, world, desk, fake = full
    received(world)
    world.config["routine_bonjour"] = "off"   # l'interrupteur de la page
    assert say(harness, "bonjour")[1] == {"ok": True} and harness.submitted == ["bonjour"]
    assert world.desk.wait_part()["command"] is None


def test_a_modified_r1_is_run_by_the_engine_with_the_topo_action(full):
    harness, world, desk, fake = full
    received(world)
    r1 = desk.get("r1")[1]["routine"]
    r1["actions"] = [{"type": "saluer"}, {"type": "topo"}, {"type": "dire", "texte": "Bonne journée."}]
    assert desk.save(r1)[0] == 200
    assert say(harness, "bonjour", source="voix") == (202, {"ok": True, "routine": True})
    assert [r.split(" ", 1)[1] for r in replies(harness)] == ["Monsieur. Bonne journée."]   # Bonjour ou Bonsoir selon l'heure
    assert world.desk.wait_part()["command"]["cause"] == "routine"


def test_bonjour_is_not_taken_by_either_path_while_an_answer_is_expected(full):
    harness, world, desk, fake = full
    received(world)
    harness.agent._question_at = harness.agent._clock()
    assert say(harness, "bonjour")[1] == {"ok": True} and harness.submitted == ["bonjour"]
