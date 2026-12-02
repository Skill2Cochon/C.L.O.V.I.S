"""Lot 2 des défauts reportés (29/11/2026) : verbes d'allumage et d'extinction, téléphone verrouillé, réglage du bonjour,
heure du téléphone dans un signal (M4). Un test rouge puis vert par correction. Aucun réseau."""
from __future__ import annotations

from datetime import datetime

import pytest

from clovis import agent_routines as ar, routine_rules as rules, routine_voice as voice
from tests.test_agent_routines import Env, env, refused  # noqa: F401
from tests.test_routine_signals import UNLOCK, charger_routine, make
from tests.test_routines import NOW


# ---------------------------------------------------------------- enable / disable : le mot « routine » suit le verbe
@pytest.mark.parametrize("action,text", [
    ("enable", "crée une routine bonne soirée qui allume la lampe"),
    ("enable", "fais une routine qui active la lampe"),
    ("disable", "fais une routine bonne soirée qui coupe la musique"),
    ("disable", "crée une routine qui éteint la lampe"),
])
def test_a_creation_request_does_not_ask_to_toggle(action, text):
    assert not voice.asked_verb(action, text)


@pytest.mark.parametrize("action,text", [
    ("enable", "allume la routine bonne soirée"),
    ("enable", "active ma routine du soir"),
    ("enable", "rallume la routine"),
    ("disable", "coupe la routine du soir"),
    ("disable", "désactive la routine bonne soirée"),
    ("disable", "éteins ma routine"),
])
def test_a_toggle_request_names_the_routine(action, text):
    assert voice.asked_verb(action, text)


def test_create_request_cannot_toggle_an_existing_routine(env):
    env.save(active=False)
    env.ask("crée une routine bonne soirée qui allume la lampe")
    assert env.run(action="enable", name="bonne soirée") == refused("verbe")
    assert env.desk.find_by_name("bonne soirée")["actif"] is False


# ---------------------------------------------------------------- téléphone verrouillé (D7 de la relecture 1.58)
@pytest.mark.parametrize("action", ["create", "update", "enable", "disable", "delete"])
def test_no_routine_write_while_the_phone_is_locked(env, action):
    env.save()
    env.agent.desk.lock.update(True)
    env.ask("%s la routine bonne soirée" % {"create": "crée", "update": "modifie", "enable": "active",
                                           "disable": "désactive", "delete": "supprime"}[action])
    before = env.desk.listing()["routines"]
    steps = [{"type": "saluer"}] if action in ("create", "update") else None
    name = "bonne soirée" if action != "create" else "bonne soirée deux"
    assert env.run(action=action, name=name, steps=steps) == refused("verrouille")
    assert env.desk.listing()["routines"] == before


def test_an_unlocked_or_unknown_lock_state_still_writes(env):
    env.ask("crée une routine bonne soirée")
    assert env.agent.desk.lock.locked is None   # inconnu : on n'invente pas un verrou
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}]).startswith("Fait.")
    env.agent.desk.lock.update(False)
    env.ask("désactive la routine bonne soirée")
    assert env.run(action="disable", name="bonne soirée").startswith("Fait.")


def test_a_locked_refusal_counts_as_a_refusal_and_writes_nothing_in_logs(env):
    env.agent.desk.lock.update(True)
    env.ask("crée une routine bonne soirée")
    env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}])
    assert env.logs and all("bonne" not in str(fields) for _, fields in env.logs)


# ---------------------------------------------------------------- bonjour livré modifié, réglage coupé
def _modified_r1(env):
    raw = rules.defaults()[0]
    raw["actions"] = [{"type": "saluer"}]
    status, body = env.desk.save(raw)
    assert status == 200, body


def test_a_modified_bonjour_is_not_revived_by_voice_while_its_setting_is_off(env):
    _modified_r1(env)
    env.desk.toggle("r1", False)
    env.config["routine_bonjour"] = "off"
    env.ask("active la routine bonjour")
    assert env.run(action="enable", name="bonjour") == refused("reglage")
    env.ask("modifie la routine bonjour : salue-moi")
    assert env.run(action="update", name="bonjour", steps=[{"type": "saluer"}, {"type": "topo"}]) == refused("reglage")
    assert env.desk.find_by_name("bonjour")["actif"] is False


def test_a_modified_bonjour_can_still_be_turned_off_or_changed_when_its_setting_is_on(env):
    _modified_r1(env)
    env.ask("désactive la routine bonjour")
    assert env.run(action="disable", name="bonjour").startswith("Fait.")
    env.config["routine_bonjour"] = "off"
    env.ask("désactive la routine bonjour")
    assert env.run(action="disable", name="bonjour") == ar.ERRORS["deja"]   # éteindre reste permis (déjà éteinte)


# ---------------------------------------------------------------- M4 : l'heure du téléphone dans le signal
def _local_offset_min() -> int:
    return int(datetime.fromtimestamp(NOW).astimezone().utcoffset().total_seconds() // 60)


def _morning(**extra):
    return charger_routine() | {"declencheur": {"type": "deverrouillage_jour"},
                                "conditions": {"heures": ["09:00", "10:00"], "jours": [1, 2, 3, 4, 5, 6, 7],
                                               "une_fois_par_jour": False}, **extra}


def test_the_signal_hours_follow_the_phone_clock_when_it_sends_its_offset(tmp_path):
    world = make(tmp_path, _morning())   # le serveur croit qu'il est 8 h
    assert world.desk.signal(UNLOCK)[1]["raison"] == "heure"
    phone = {**UNLOCK, "decalage_min": _local_offset_min() + 60}   # sur le téléphone : 9 h
    status, body = world.desk.signal(phone)
    assert (status, body["raison"]) == (202, "lancee")


def test_the_unlock_day_is_the_phone_day(tmp_path):
    from datetime import timedelta, timezone
    world = make(tmp_path, charger_routine() | {"declencheur": {"type": "deverrouillage_jour"}})
    later = {**UNLOCK, "decalage_min": 840}   # UTC+14 : un autre jour que le serveur selon l'heure d'été
    day = datetime.fromtimestamp(NOW, timezone(timedelta(minutes=840))).date().isoformat()
    assert world.desk.signal(later)[1]["raison"] == "lancee"
    assert world.desk.signal(later)[1]["raison"] == "deja_fait"
    assert world.desk._events.unlock_day["r4"] == day


@pytest.mark.parametrize("bad", [True, "60", 61.5, 900, -900, None])
def test_a_bad_offset_is_a_400(tmp_path, bad):
    status, body = make(tmp_path).desk.signal({**UNLOCK, "decalage_min": bad})
    assert status == 400 and body["champ"] == "decalage_min"


def test_no_offset_keeps_the_server_clock(tmp_path):
    world = make(tmp_path, _morning())
    assert world.desk.signal(UNLOCK)[1]["raison"] == "heure"
