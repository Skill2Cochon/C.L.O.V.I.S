"""1.57 : signaux de l'app (chargeur, casque, premier déverrouillage) -> RoutineDesk.signal, sans modèle ni téléphone."""
from __future__ import annotations

import json
import logging

import pytest

from clovis import phone_bridge, routines
from tests.test_routines import FakeHub, FakeTopo, World

EVENTS_ON = {"routines_events": "on"}
CHARGER = {"type": "chargeur", "etat": "branche"}
UNLOCK = {"type": "deverrouillage_jour"}


def charger_routine(actions=None, **extra):
    return {"nom": "charge", "actif": True, "declencheur": {"type": "chargeur", "etat": "branche"},
            "conditions": {"heures": None, "jours": [1, 2, 3, 4, 5, 6, 7], "une_fois_par_jour": False},
            "actions": actions or [{"type": "lampe", "etat": "off"}], **extra}


def make(tmp_path, routine=None, config=None, **kwargs):
    world = World(tmp_path, EVENTS_ON if config is None else config, **kwargs)
    if routine is not None:
        status, body = world.desk.save(routine)
        assert status == 200, body
    return world


def messages(caplog) -> str:
    return " ".join(r.getMessage() for r in caplog.records)


def test_events_setting_absent_means_eteint_and_day_done(tmp_path):
    world = make(tmp_path, charger_routine(), config={})
    status, body = world.desk.signal(UNLOCK)
    assert (status, body["raison"], body["pris"], body["jour_fait"]) == (202, "eteint", False, True)
    assert world.phone.calls == []


def test_no_routine_means_aucune(tmp_path):
    world = make(tmp_path)
    status, body = world.desk.signal(CHARGER)
    assert (status, body["raison"], body["id"]) == (202, "aucune", "")
    assert world.desk.signal(UNLOCK)[1]["jour_fait"] is True


def test_bad_body_is_400(tmp_path):
    status, body = make(tmp_path).desk.signal({"type": "chargeur", "etat": "branche", "nom": "x"})
    assert status == 400 and "champ" in body


def test_a_charger_signal_runs_the_routine_and_logs_the_trigger(tmp_path, caplog):
    caplog.set_level(logging.INFO, logger="clovis.routines")
    world = make(tmp_path, charger_routine())
    status, body = world.desk.signal(CHARGER)
    assert (status, body["pris"], body["raison"]) == (202, True, "lancee") and body["id"] == "r4"
    assert [c[0] for c in world.phone.calls] == ["torch"]
    text = messages(caplog)
    assert "r4 déclenchée (chargeur)" in text and "signal chargeur (branche) : lancee" in text
    assert world.spoken() == []   # routine muette : rien n'est dit


def test_the_agenda_is_numbers_only_even_with_private_content(tmp_path):
    hub = FakeHub([{"start": "2026-11-30T09:00", "title": "Dentiste secret"}])
    world = make(tmp_path, charger_routine([{"type": "agenda_jour"}]), config={**EVENTS_ON, "routines_private": "contenu"},
                 hub=hub)
    world.desk.signal({**CHARGER, "sortie_privee": True})
    assert world.spoken() == ["1 rendez-vous aujourd'hui."]


def test_calm_runs_nothing_and_does_not_use_the_day(tmp_path):
    world = make(tmp_path, charger_routine() | {"declencheur": {"type": "deverrouillage_jour"}})
    body = world.desk.signal({**UNLOCK, "calme": "ne-pas-deranger"})[1]
    assert (body["raison"], body["jour_fait"]) == ("calme", False)
    assert world.phone.calls == []
    again = world.desk.signal(UNLOCK)[1]
    assert (again["raison"], again["jour_fait"]) == ("lancee", True)
    assert world.desk.signal(UNLOCK)[1]["raison"] == "deja_fait"


def test_busy_agent_means_occupe(tmp_path):
    world = make(tmp_path, charger_routine(), is_busy=lambda: True)
    assert world.desk.signal(CHARGER)[1]["raison"] == "occupe"
    assert world.phone.calls == []


def test_the_21st_signal_in_a_minute_is_debit(tmp_path):
    world = make(tmp_path)
    reasons = [world.desk.signal(CHARGER)[1]["raison"] for _ in range(21)]
    assert reasons[:20] == ["aucune"] * 20 and reasons[20] == "debit"


def test_duplicate_event_key_is_refused_at_save(tmp_path):
    world = make(tmp_path, charger_routine())
    status, body = world.desk.save(charger_routine() | {"nom": "autre"})
    assert status == 400 and body["champ"] == "declencheur"
    assert world.desk.save(charger_routine() | {"nom": "eteinte", "actif": False})[0] == 200   # éteinte : ne bloque rien


def test_phrase_match_never_takes_an_event_routine(tmp_path):
    world = make(tmp_path, charger_routine())
    assert world.say("charge") is False and world.say("") is False


def test_reset_and_listing_work_with_empty_phrases(tmp_path):
    world = make(tmp_path, charger_routine())
    assert world.desk.reset()[0] == 200
    listed = world.desk.listing()["routines"]
    assert next(r for r in listed if r["id"] == "r4")["declencheur"]["phrases"] == []
    assert world.desk.save(charger_routine() | {"id": "r4", "nom": "charge 2"})[0] == 200


def test_unlock_first_signal_serves_the_day_and_second_is_deja_fait(tmp_path):
    world = make(tmp_path, charger_routine() | {"declencheur": {"type": "deverrouillage_jour"}})
    assert world.desk.signal(UNLOCK)[1]["jour_fait"] is True
    assert world.desk.signal(UNLOCK)[1]["raison"] == "deja_fait"


def test_locked_phone_refuses_private_and_voice_without_private_output(tmp_path):
    private = make(tmp_path / "a", charger_routine([{"type": "agenda_jour"}]), topo=FakeTopo(locked=True))
    assert private.desk.signal({**CHARGER, "sortie_privee": True})[1]["raison"] == "verrou_prive"
    spoken = make(tmp_path / "b", charger_routine([{"type": "dire", "texte": "Chargé."}]), topo=FakeTopo(locked=True))
    assert spoken.desk.signal(CHARGER)[1]["raison"] == "sortie"
    assert spoken.desk.signal({**CHARGER, "sortie_privee": True})[1]["raison"] == "lancee"
    assert spoken.spoken() == ["Chargé."]


def failing_clock(code: str):
    def boom(kind, **kwargs):
        raise phone_bridge.BridgeError("x", 423, code)
    return boom


@pytest.mark.parametrize("code,reason", [("no_app", "app_absente"), ("locked", "verrou"), ("autre", "echec_BridgeError")])
def test_timer_failure_says_the_fixed_phrase_and_logs_a_reason(tmp_path, caplog, code, reason):
    caplog.set_level(logging.INFO, logger="clovis.routines")
    world = make(tmp_path, charger_routine([{"type": "minuteur", "secondes": 60, "libelle": "pates"}]))
    world.phone.clock = failing_clock(code)
    world.desk.signal(CHARGER)
    assert world.spoken() == [routines.MINUTEUR_FAILED]
    assert "minuteur " + reason in messages(caplog)


def test_journal_never_carries_the_spoken_text(tmp_path, caplog):
    caplog.set_level(logging.INFO, logger="clovis.routines")
    world = make(tmp_path, charger_routine([{"type": "dire", "texte": "Texte secret du jour."}]))
    world.desk.signal({**CHARGER, "sortie_privee": True})
    assert "secret" not in messages(caplog)
    assert json.loads(world.path.read_text(encoding="utf-8"))["routines"]


# ---------------------------------------------------------------- reprise 1.57 (M1 à M3)
def audio_routine(genre, name, **extra):
    return {"nom": name, "actif": True, "declencheur": {"type": "audio", "etat": "connecte", "genre": genre},
            "conditions": {"heures": None, "jours": [1, 2, 3, 4, 5, 6, 7], "une_fois_par_jour": False},
            "actions": [{"type": "lampe", "etat": "off"}], **extra}


def test_toggle_cannot_turn_on_a_second_routine_with_the_same_event(tmp_path):   # M1
    world = make(tmp_path, charger_routine())
    status, body = world.desk.save(charger_routine() | {"nom": "autre", "actif": False})
    assert status == 200
    assert world.desk.toggle(body["id"], True)[0] == 400
    assert [r["actif"] for r in world.desk.listing()["routines"] if r["id"] == body["id"]] == [False]
    assert world.desk.toggle(body["id"], False)[0] == 200


def test_event_state_survives_a_restart(tmp_path):   # M2
    world = make(tmp_path, charger_routine() | {"declencheur": {"type": "deverrouillage_jour"}})
    assert world.desk.signal(UNLOCK)[1]["raison"] == "lancee"
    again = World(tmp_path, EVENTS_ON)
    body = again.desk.signal(UNLOCK)[1]
    assert (body["raison"], body["jour_fait"]) == ("deja_fait", True)
    assert again.phone.calls == []


def test_a_corrupt_event_file_means_an_empty_state(tmp_path):   # M2
    world = make(tmp_path, charger_routine())
    (tmp_path / "routines-events.json").write_text("{pas du json", encoding="utf-8")
    assert World(tmp_path, EVENTS_ON).desk.signal(CHARGER)[1]["raison"] == "lancee"


def test_a_routine_outside_its_hours_does_not_mask_another_one(tmp_path):   # M3
    world = make(tmp_path)
    tous = audio_routine("tous", "tous") | {"conditions": {"heures": ["03:00", "04:00"], "jours": [1, 2, 3, 4, 5, 6, 7],
                                                           "une_fois_par_jour": False}}
    assert world.desk.save(tous)[0] == 200
    assert world.desk.save(audio_routine("casque", "casque"))[0] == 200
    body = world.desk.signal({"type": "audio", "etat": "connecte", "genre": "casque"})[1]
    assert (body["raison"], body["id"]) == ("lancee", "r5")
