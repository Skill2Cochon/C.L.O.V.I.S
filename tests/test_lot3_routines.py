"""Lot 3 (29/11/2026) : corrections serveur de l'audit des routines. « Je pars » ne dit plus « Fait. » quand l'agenda a
échoué ; une 2e phrase pendant une routine reçoit une réponse ; les gestes ratés se disent (contrat 1.53 A5) ; « topo » dit
la vraie cause. Aucun contenu dans un journal."""
from __future__ import annotations

import logging
import time

import pytest

from jarvis import phone as phone_module, routines
from tests.test_routines import FakeHub, FakePhone, FakeTopo, World


class RaisingHub(FakeHub):
    def __init__(self, code):
        super().__init__([])
        self.code = code

    def list_events(self, start, days=1):
        error = Exception("boom")
        error.code = self.code
        raise error


def world_with(tmp_path, hub, **kwargs):
    world = World(tmp_path, hub=hub, **kwargs)
    world.desk.toggle("r3", True)
    return world


# ---------------------------------------------------------------- G1 : « je pars » ne dit plus « Fait. » à tort
@pytest.mark.parametrize("code,words", [
    ("api_coupee", "pas activée"), ("portee", "pas été accordé"), ("http_403", "refusé"), ("revoked", "Reconnecte"),
    ("not_connected", "Reconnecte"), ("quota", "limite"), ("network", "injoignable"), ("http_503", "injoignable")])
def test_an_agenda_failure_is_said_with_its_cause_and_never_done(tmp_path, caplog, code, words):
    caplog.set_level(logging.INFO, logger="jarvis.routines")
    world = world_with(tmp_path, RaisingHub(code))
    assert world.say("je pars") is True
    (line,) = world.spoken()
    assert words in line and line != routines.DONE and "http_" not in line
    text = " ".join(r.getMessage() for r in caplog.records)
    assert "agenda_jour echec_" + code in text and "boom" not in text


def test_an_unlinked_google_says_so(tmp_path):
    world = world_with(tmp_path, FakeHub())
    world.hub.linked = False
    assert world.say("je pars") and world.spoken() == [routines.AGENDA_PHRASES["non_relie"]]


def test_a_missing_calendar_scope_is_said_before_any_call(tmp_path):
    hub = FakeHub([{"start": "2026-11-30T09:30", "title": "Dentiste"}])
    hub.has_scope = lambda service: False
    world = world_with(tmp_path, hub)
    assert world.say("je pars") and world.spoken() == [routines.AGENDA_PHRASES["portee"]]


def test_a_routine_where_nothing_worked_never_says_done(tmp_path):
    world = World(tmp_path)
    world.desk.toggle("r2", True)
    world.phone.fail = {"media", "torch", "volume"}
    assert world.say("bonne nuit") and world.spoken() != [routines.DONE]


# ---------------------------------------------------------------- M3 : les gestes ratés se disent
@pytest.mark.parametrize("failing,phrase", [("torch", "Lampe non modifiée."), ("volume", "Volume non changé.")])
def test_a_failed_gesture_is_said_in_a_fixed_sentence(tmp_path, failing, phrase):
    world = World(tmp_path)
    world.desk.toggle("r2", True)
    world.phone.fail = {failing}
    assert world.say("bonne nuit") is True
    assert phrase in world.spoken()[0]


def test_an_unreadable_volume_is_said(tmp_path):
    world = World(tmp_path)
    world.desk.toggle("r2", True)
    world.phone.volume_levels = lambda: {}
    world.say("bonne nuit")
    assert "Volume non changé." in world.spoken()[0]


# ---------------------------------------------------------------- M1 : une 2e phrase reçoit une réponse
def test_a_second_phrase_during_a_run_is_answered_not_swallowed(tmp_path, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.routines")
    world = World(tmp_path)
    world.desk.toggle("r2", True)
    assert world.desk._exec.acquire(False)
    assert world.say("bonne nuit") is True
    assert world.spoken() == [routines.BUSY_PHRASE]
    assert "refus (occupe)" in " ".join(r.getMessage() for r in caplog.records)


def test_a_stuck_action_also_gets_the_busy_answer(tmp_path):
    world = World(tmp_path, action_timeout=0.05)
    world.desk.toggle("r2", True)
    world.phone.torch = lambda on: time.sleep(0.4)
    world.say("bonne nuit")
    world.desk._done.clear()
    before = len(world.said)
    assert world.say("bonne nuit") is True and world.spoken()[before:] == [routines.BUSY_PHRASE]
    time.sleep(0.5)


def test_a_failed_music_gesture_is_said(tmp_path):
    world = World(tmp_path)
    world.phone.fail = {"media"}
    result = world.desk._guarded({"type": "musique", "geste": "pause"}, {"config": {}})
    assert result[0].startswith("echec_") and result[1] == "Musique non lancée."
