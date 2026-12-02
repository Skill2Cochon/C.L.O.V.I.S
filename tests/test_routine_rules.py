"""1.53 : règles pures des routines (bornes, actions interdites, nom d'éveil, phrases réservées, conditions, contenu)."""
from __future__ import annotations

from datetime import datetime

import pytest

from clovis import routine_rules as rules


def routine(**changes) -> dict:
    base = {"nom": "test", "actif": True, "declencheur": {"type": "phrase", "phrases": ["fais le tour"]},
            "conditions": {"heures": None, "jours": [1, 2, 3, 4, 5, 6, 7], "une_fois_par_jour": False},
            "actions": [{"type": "dire", "texte": "Salut."}]}
    return {**base, **changes}


def refused(raw, field: str) -> None:
    value, error = rules.validate(raw)
    assert value is None and error["champ"].startswith(field), error


def test_the_delivered_routines_are_valid_and_r1_is_the_1_51_bonjour():
    for item in rules.defaults():
        value, error = rules.validate(item)
        assert error is None and value["livree"] is True
    r1, r2, r3 = rules.defaults()
    assert (r1["id"], r1["actif"], r1["actions"]) == ("r1", True, [{"type": "saluer"}, {"type": "topo"}])
    assert (r2["actif"], r3["actif"]) == (False, False) and rules.is_pristine_r1(r1)
    r1["actions"].append({"type": "agenda_jour"})
    assert not rules.is_pristine_r1(r1)


def test_a_valid_routine_is_accepted_and_cleaned():
    value, error = rules.validate(routine(nom="  mon   test "))
    assert error is None and value["nom"] == "mon test" and value["livree"] is False


@pytest.mark.parametrize("kind", ["sms", "send_sms", "appel", "call", "reply_message", "capture", "tap", "type_text", "lien",
                                  "ouvrir_app", "paiement", "routine", "outil", "ne_pas_deranger", "messages_attente"])
def test_forbidden_actions_are_refused(kind):
    refused(routine(actions=[{"type": kind}]), "actions[0]")


def test_unknown_action_extra_key_and_bad_parameters_are_refused():
    refused(routine(actions=[{"type": "zzz"}]), "actions[0]")
    refused(routine(actions=[{"type": "saluer", "x": 1}]), "actions[0]")
    refused(routine(actions=[{"type": "musique", "geste": "recherche"}]), "actions[0]")
    refused(routine(actions=[{"type": "volume", "flux": "music", "niveau": 101}]), "actions[0]")
    refused(routine(actions=[{"type": "volume", "flux": "voice", "niveau": 5}]), "actions[0]")
    refused(routine(actions=[{"type": "minuteur", "secondes": 9}]), "actions[0]")
    refused(routine(actions=[{"type": "minuteur", "secondes": 86401}]), "actions[0]")
    refused(routine(actions=[{"type": "lampe", "etat": "x"}]), "actions[0]")


def test_bounds():
    refused(routine(actions=[]), "actions")
    refused(routine(actions=[{"type": "saluer"}] * 9), "actions")
    assert rules.validate(routine(actions=[{"type": "saluer"}] * 8))[1] is None
    refused(routine(nom=""), "nom")
    refused(routine(nom="x" * 31), "nom")
    refused(routine(actions=[{"type": "dire", "texte": "x" * 201}]), "actions[0]")
    refused(routine(declencheur={"type": "phrase", "phrases": []}), "declencheur.phrases")
    refused(routine(declencheur={"type": "phrase", "phrases": ["phrase %d" % n for n in range(7)]}), "declencheur.phrases")
    refused(routine(declencheur={"type": "phrase", "phrases": ["x"]}), "declencheur.phrases")
    refused(routine(declencheur={"type": "phrase", "phrases": ["y" * 41]}), "declencheur.phrases")
    refused(routine(declencheur={"type": "phrase", "phrases": ["a b", "A  B"]}), "declencheur.phrases")


def test_dire_with_the_wake_name_is_refused():
    refused(routine(actions=[{"type": "dire", "texte": "Hey Jarvis, bonne nuit"}]), "actions[0]")
    assert rules.validate(routine(actions=[{"type": "dire", "texte": "Hey Jarvis"}]), "Max")[1] is None
    refused_value, error = rules.validate(routine(actions=[{"type": "dire", "texte": "dis Max"}]), "Max")
    assert refused_value is None and error["champ"] == "actions[0]"


@pytest.mark.parametrize("text", ["oui", "non", "stop", "arrête", "annule", "parle", "mon topo", "d'accord", "Hey Jarvis, oui",
                                  "salut", "parle-moi", "parlez", "suivant", "allume la lampe", "pause"])
def test_reserved_phrases_are_refused(text):
    refused(routine(declencheur={"type": "phrase", "phrases": [text if len(text) > 1 else text + text]}), "declencheur.phrases")


def test_heure_and_unknown_triggers_are_refused():
    for kind in ("heure", "autre"):
        refused(routine(declencheur={"type": kind, "phrases": ["fais le tour"]}), "declencheur.type")


def test_conditions_are_validated():
    refused(routine(conditions={"heures": ["25:00", "26:00"]}), "conditions.heures")
    refused(routine(conditions={"jours": [0]}), "conditions.jours")
    refused(routine(conditions={"jours": []}), "conditions.jours")
    refused(routine(conditions={"verrouille": "jamais"}), "conditions")
    refused(routine(conditions={"une_fois_par_jour": 1}), "conditions.une_fois_par_jour")


def test_conditions_check():
    monday_8 = datetime(2026, 11, 30, 8, 0)   # lundi
    base = {"heures": ["05:00", "12:00"], "jours": [1], "une_fois_par_jour": True}
    assert rules.conditions_ok(base, monday_8, False) == ""
    assert rules.conditions_ok(base, monday_8, True) == "deja_fait"
    assert rules.conditions_ok(base, datetime(2026, 11, 30, 13, 0), False) == "heure"
    assert rules.conditions_ok(base, datetime(2026, 12, 1, 8, 0), False) == "jour"
    night = {"heures": ["22:00", "05:00"], "jours": [1, 2], "une_fois_par_jour": False}
    assert rules.conditions_ok(night, datetime(2026, 11, 30, 23, 30), False) == ""
    assert rules.conditions_ok(night, datetime(2026, 11, 30, 12, 0), False) == "heure"


def test_content_is_read_only_for_a_phrase_trigger_when_allowed():
    assert rules.content_allowed("phrase", "contenu", False, False) is True
    assert rules.content_allowed("phrase", "contenu", True, False) is False   # verrouillé : nombres seuls, sans exception
    assert rules.content_allowed("phrase", "contenu", True, True) is False
    assert rules.content_allowed("phrase", "nombres", False, False) is False
    assert rules.content_allowed("heure", "contenu", False, False) is False


def test_agenda_phrases():
    assert rules.agenda_phrase([], 0, True) == "Aucun rendez-vous aujourd'hui."
    assert rules.agenda_phrase([("09:00", "Dentiste")], 3, False) == "3 rendez-vous aujourd'hui."
    assert "Dentiste à 09 h 00" in rules.agenda_phrase([("09:00", "Dentiste")], 1, True)


# ---------------------------------------------------------------- 1.57 : déclencheurs d'événement
def event(**trigger) -> dict:
    return routine(declencheur=trigger)


def test_the_four_trigger_forms_and_their_defaults():
    ok = lambda raw: rules.validate(raw)[0]["declencheur"]   # noqa: E731
    assert ok(routine())["type"] == "phrase"
    assert ok(event(type="chargeur")) == {"type": "chargeur", "etat": "branche", "phrases": []}
    assert ok(event(type="audio")) == {"type": "audio", "genre": "tous", "etat": "connecte", "phrases": []}
    assert ok(event(type="deverrouillage_jour")) == {"type": "deverrouillage_jour", "phrases": []}
    assert ok(event(type="audio", genre="casque", etat="deconnecte", phrases=[]))["genre"] == "casque"


def test_event_triggers_reject_extra_keys_values_and_phrases():
    refused(event(type="chargeur", genre="casque"), "declencheur")
    refused(event(type="chargeur", etat="plein"), "declencheur")
    refused(event(type="audio", genre="haut-parleur"), "declencheur")
    refused(event(type="audio", etat="x"), "declencheur")
    refused(event(type="deverrouillage_jour", etat="branche"), "declencheur")
    refused(event(type="chargeur", phrases=["fais le tour"]), "declencheur")
    refused(event(type="chargeur", nom="x"), "declencheur")
    refused(routine(declencheur={"type": "phrase", "phrases": ["fais le tour"], "etat": "branche"}), "declencheur")


def test_topo_is_refused_with_the_first_unlock_only():
    refused(event(type="deverrouillage_jour") | {"actions": [{"type": "topo"}]}, "actions")
    value, error = rules.validate(event(type="chargeur") | {"actions": [{"type": "topo"}]})
    assert error is None and value["actions"] == [{"type": "topo"}]


def test_event_key_and_matches():
    assert rules.event_key({"type": "phrase", "phrases": ["a b"]}) is None
    assert rules.event_key({"type": "chargeur", "etat": "branche", "phrases": []}) == ("chargeur", "branche", "")
    every = {"type": "audio", "genre": "tous", "etat": "connecte", "phrases": []}
    assert rules.event_matches(every, {"type": "audio", "etat": "connecte", "genre": "casque"})
    assert rules.event_matches(every, {"type": "audio", "etat": "connecte", "genre": "bluetooth"})
    assert not rules.event_matches(every, {"type": "audio", "etat": "deconnecte", "genre": "casque"})
    headset = {**every, "genre": "casque"}
    assert not rules.event_matches(headset, {"type": "audio", "etat": "connecte", "genre": "bluetooth"})
    assert rules.event_matches({"type": "chargeur", "etat": "branche", "phrases": []}, {"type": "chargeur", "etat": "branche"})
    assert not rules.event_matches({"type": "chargeur", "etat": "branche", "phrases": []}, {"type": "audio", "etat": "branche"})
    assert rules.event_matches({"type": "deverrouillage_jour", "phrases": []}, {"type": "deverrouillage_jour"})
    assert not rules.event_matches({"type": "phrase", "phrases": ["a b"]}, {"type": "chargeur", "etat": "branche"})


def test_signal_body():
    good = {"type": "audio", "etat": "connecte", "genre": "casque", "sortie_privee": True, "calme": "appel"}
    assert rules.signal_body(good) == (good, None)
    value, _ = rules.signal_body({"type": "chargeur", "etat": "branche"})
    assert value == {"type": "chargeur", "etat": "branche", "genre": "", "sortie_privee": False, "calme": ""}
    value, _ = rules.signal_body({"type": "deverrouillage_jour"})
    assert value["etat"] == "" and value["genre"] == ""
    for bad in (None, [], {"type": "phrase"}, {"type": "chargeur"}, {"type": "chargeur", "etat": "branche", "x": 1},
                {"type": "audio", "etat": "connecte"}, {"type": "audio", "etat": "connecte", "genre": "tous"},
                {"type": "chargeur", "etat": "branche", "genre": "casque"},
                {"type": "chargeur", "etat": "branche", "calme": "Marie a appelé"},
                {"type": "chargeur", "etat": "branche", "sortie_privee": "oui"},
                {"type": "deverrouillage_jour", "etat": "branche"}):
        value, error = rules.signal_body(bad)
        assert value is None and "champ" in error, bad


def test_trigger_label():
    assert rules.trigger_label({"type": "chargeur", "etat": "branche"}) == "chargeur branché"
    assert rules.trigger_label({"type": "chargeur", "etat": "debranche"}) == "chargeur débranché"
    assert rules.trigger_label({"type": "audio", "genre": "casque", "etat": "connecte"}) == "casque connecté"
    assert rules.trigger_label({"type": "audio", "genre": "bluetooth", "etat": "deconnecte"}) == "écouteurs Bluetooth déconnectés"
    assert rules.trigger_label({"type": "deverrouillage_jour"}) == "premier déverrouillage du jour"
