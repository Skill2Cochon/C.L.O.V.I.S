"""1.61 : petit lot serveur. Routines sur la vérification du verrou, et défauts faibles du topo (relecture 1.58).

Aucun réseau, aucune horloge réelle : bureau, Drive et verrou sont simulés."""
from __future__ import annotations

import pytest

from jarvis import topo_rules
from tests.test_topo_store import DAY, FACTS, World, at


def ready_world(tmp_path, config: dict | None = None) -> World:
    world = World(tmp_path, config)
    world.drive.publish()
    world.fetch()
    return world


def lock_with_verifier(world: World, unlocks: bool):
    """Verrou « verrouillé » + vérificateur : compte les appels ; `unlocks` vrai le lève."""
    state = {"locked": True, "calls": 0}
    world.desk.locked = lambda: state["locked"]

    def verify() -> bool:
        state["calls"] += 1
        if unlocks:
            state["locked"] = False
        return not state["locked"]

    world.desk.verify_unlock = verify
    return state


# ---------------------------------------------------------------- 1. routines et verrou vérifié
def test_routine_gate_reads_the_screen_once_before_refusing(tmp_path):
    world = ready_world(tmp_path)
    state = lock_with_verifier(world, unlocks=True)
    assert world.desk.routine_gate(None) == (False, False)   # écran prouvé : plus verrouillé
    assert state["calls"] == 1


def test_routine_gate_keeps_the_lock_when_the_check_fails(tmp_path):
    world = ready_world(tmp_path)
    state = lock_with_verifier(world, unlocks=False)
    assert world.desk.routine_gate(None) == (True, True)
    assert state["calls"] == 1


def test_routine_gate_does_not_read_when_the_gate_would_stay_open(tmp_path):
    world = ready_world(tmp_path, {"copilot": "on", "topo_locked_voice": "toujours"})
    state = lock_with_verifier(world, unlocks=True)
    assert world.desk.routine_gate(None) == (True, False)
    assert state["calls"] == 0


def test_routine_gate_survives_a_broken_verifier(tmp_path):
    world = ready_world(tmp_path)
    world.desk.locked = lambda: True

    def boom() -> bool:
        raise RuntimeError("x")

    world.desk.verify_unlock = boom
    assert world.desk.routine_gate(None) == (True, True)


def test_routine_topo_plays_after_a_proven_unlock(tmp_path):
    world = ready_world(tmp_path)
    state = lock_with_verifier(world, unlocks=True)
    tail, start = world.desk.routine_topo(None)
    assert state["calls"] == 1 and tail == "" and callable(start)


def test_routine_topo_still_refuses_when_the_check_fails(tmp_path):
    world = ready_world(tmp_path)
    state = lock_with_verifier(world, unlocks=False)
    tail, start = world.desk.routine_topo(None)
    assert state["calls"] == 1 and start is None and tail


def test_routine_topo_never_reads_the_screen_under_the_desk_lock(tmp_path):
    world = ready_world(tmp_path)
    world.desk.locked = lambda: True
    held = []
    world.desk.verify_unlock = lambda: held.append(world.desk._lock._is_owned()) or False
    world.desk.routine_topo(None)
    assert held == [False]


# ---------------------------------------------------------------- 2a. phrases ordinaires
@pytest.mark.parametrize("text", ["envoie le topo à Paul", "réponds ok pour le topo", "écris à Léa topo reçu",
                                  "ajoute topo à ma liste", "cherche un topo d'escalade", "c'est quoi un topo"])
def test_an_ordinary_sentence_does_not_start_the_topo(text):
    assert topo_rules.phrase(text, False) is None and topo_rules.phrase(text, True) is None


@pytest.mark.parametrize("text", ["mon topo", "lis moi mon topo", "mets le topo", "mon topo s'il te plait", "mon topos"])
def test_real_requests_still_play(text):
    assert topo_rules.phrase(text, False) == "play"


# ---------------------------------------------------------------- 2b. arrêts et reprise
@pytest.mark.parametrize("text", ["éteins le topo", "coupe le topo", "ferme le topo"])
def test_turn_off_phrases_are_stops(text):
    assert topo_rules.phrase(text, True) == "stop" and topo_rules.stop_phrase(text) is True
    assert topo_rules.phrase(text, False) is None


@pytest.mark.parametrize("text", ["reprends le topo après la pause", "relance le topo en pause", "enlève la pause du topo"])
def test_resuming_after_a_pause_is_not_a_stop(text):
    assert topo_rules.phrase(text, True) == "play" and topo_rules.stop_phrase(text) is False


def test_a_stop_word_still_beats_a_resume_word_when_it_is_not_only_a_pause():
    assert topo_rules.phrase("reprends le topo stop", True) == "stop"
    assert topo_rules.phrase("pause le topo", True) == "stop"


# ---------------------------------------------------------------- 2c. pas de relance seule après écoute à la demande
def test_a_topo_heard_by_voice_is_not_replayed_by_the_unlock(tmp_path):
    world = ready_world(tmp_path)
    assert world.desk.voice("mon topo") is True
    assert world.desk.decide("deverrouillage", FACTS, at(8))["decision"] == "none"


def test_a_topo_started_by_the_tool_is_not_replayed_by_the_unlock(tmp_path):
    world = ready_world(tmp_path)
    assert world.desk.tool_play()[0] == "lecture"
    assert world.desk.decide("deverrouillage", FACTS, at(8))["decision"] == "none"


def test_an_unheard_topo_still_plays_at_the_unlock(tmp_path):
    world = ready_world(tmp_path)
    assert world.desk.decide("deverrouillage", FACTS, at(8))["decision"] == "play"
