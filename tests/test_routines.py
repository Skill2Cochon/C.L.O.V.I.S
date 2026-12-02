"""1.53 : le bureau des routines (fichier privé, routines livrées, exécution, nombres seulement, bornes, fichier abîmé)."""
from __future__ import annotations

import json
import logging
import os
import time

import pytest

from clovis import phone as phone_module, routine_rules as rules, routines

NOW = time.mktime((2026, 11, 30, 8, 0, 0, 0, 0, -1))   # lundi 8 h, heure locale


class FakePhone:
    PhoneError = phone_module.PhoneError

    def __init__(self):
        self.calls = []
        self.fail = set()

    def _do(self, name, *args, **kwargs):
        if name in self.fail:
            raise phone_module.PhoneError("x")
        self.calls.append((name, args, kwargs))
        return {}

    def media_control(self, action):
        return self._do("media", action)

    def torch(self, on):
        return self._do("torch", on)

    def clock(self, kind, **kwargs):
        return self._do("clock", kind, **kwargs)

    def set_volume(self, stream, level):
        return self._do("volume", stream, level)

    def volume_levels(self):
        return {"music": {"level": 5, "max": 15}, "ring": {"level": 3, "max": 7}, "alarm": {"level": 3, "max": 7}}


class FakeHub:
    available = True

    def __init__(self, rows=None):
        self.rows, self.linked = rows if rows is not None else [], True

    def connected(self):
        return self.linked

    def list_events(self, start, days=1):
        return self.rows


class FakeTopo:
    def __init__(self, locked=False, blocked=False):
        self.locked, self.blocked, self.started = locked, blocked, []

    def routine_gate(self, check):
        return self.locked, self.blocked

    def routine_topo(self, check):
        return "Votre topo n'est pas encore prêt.", lambda: self.started.append(1)


class World:
    def __init__(self, tmp_path, config=None, **kwargs):
        self.config = {} if config is None else config
        self.said = []
        self.phone = FakePhone()
        self.topo = kwargs.pop("topo", FakeTopo())
        self.hub = kwargs.pop("hub", FakeHub())
        tmp_path.mkdir(parents=True, exist_ok=True)
        self.path = tmp_path / "routines.json"
        self.desk = routines.RoutineDesk(self.path, lambda: self.config, say_fixed=lambda u, s: self.said.append((u, s)) or True,
                                         topo=self.topo, hub=self.hub, phone=self.phone, clock=lambda: NOW, **kwargs)

    def say(self, text, **kwargs):
        return self.desk.voice(text, **kwargs)

    def spoken(self):
        return [s for _, s in self.said]


@pytest.fixture
def world(tmp_path):
    return World(tmp_path)


def stored(world):
    return json.loads(world.path.read_text(encoding="utf-8"))


# ---------------------------------------------------------------- fichier
def test_missing_file_writes_the_delivered_routines(world):
    data = stored(world)
    assert data["version"] == 1 and [r["id"] for r in data["routines"]] == ["r1", "r2", "r3"]
    assert [r["actif"] for r in data["routines"]] == [True, False, False]
    if os.name == "posix":
        assert oct(world.path.stat().st_mode & 0o777) == "0o600"


def test_the_1_51_setting_becomes_r1_active_at_first_read(tmp_path):
    off = World(tmp_path, {"routine_bonjour": "off"})
    assert stored(off)["routines"][0]["actif"] is False


@pytest.mark.parametrize("content", [b"{pas du json", b"[]", b'{"version":2,"routines":[]}', b'{"version":1,"routines":[]}',
                                     b'{"version":1,"routines":[{"id":"r1","nom":""}]}', b"x" * 70000])
def test_a_damaged_file_gives_the_defaults_and_is_kept_aside(tmp_path, content, caplog):
    (tmp_path / "routines.json").write_bytes(content)
    caplog.set_level(logging.INFO, logger="clovis.routines")
    world = World(tmp_path)
    assert [r["id"] for r in world.desk.listing()["routines"]] == ["r1", "r2", "r3"]
    assert (tmp_path / "routines.json.bad").read_bytes() == content   # aucune perte silencieuse
    assert "abîmé" in " ".join(r.getMessage() for r in caplog.records)
    assert [r["id"] for r in stored(world)["routines"]] == ["r1", "r2", "r3"]


def test_a_good_file_is_read_back_with_the_user_changes(tmp_path):
    first = World(tmp_path)
    mine = {"nom": "ma routine", "actif": True, "declencheur": {"type": "phrase", "phrases": ["fais le tour"]},
            "actions": [{"type": "dire", "texte": "Coucou."}]}
    assert first.desk.save(mine)[0] == 200 and first.desk.toggle("r2", True)[0] == 200
    again = World(tmp_path)
    rows = {r["id"]: r for r in again.desk.listing()["routines"]}
    assert rows["r4"]["nom"] == "ma routine" and rows["r2"]["actif"] is True and rows["r4"]["livree"] is False


# ---------------------------------------------------------------- bornes et modifications
def test_at_most_20_routines(world):
    base = {"nom": "n", "actif": False, "actions": [{"type": "saluer"}]}
    for n in range(17):
        assert world.desk.save({**base, "declencheur": {"type": "phrase", "phrases": ["phrase numéro %d" % n]}})[0] == 200
    status, body = world.desk.save({**base, "declencheur": {"type": "phrase", "phrases": ["encore une"]}})
    assert (status, body) == (409, {"error": "plein"})


def test_modification_outside_the_closed_list_is_refused_and_changes_nothing(world):
    r2 = world.desk.get("r2")[1]["routine"]
    before = stored(world)
    for kind in ("sms", "call", "reply_message", "ouvrir_app", "routine", "zzz"):
        status, body = world.desk.save({**r2, "actions": [{"type": kind}]})
        assert status == 400 and body["champ"] == "actions[0]"
    assert stored(world) == before


def test_a_phrase_cannot_be_shared_and_a_delivered_routine_cannot_be_deleted(world):
    r3 = world.desk.get("r3")[1]["routine"]
    r3["declencheur"]["phrases"] = ["bonne nuit"]
    assert world.desk.save(r3)[0] == 400
    assert world.desk.delete("r1") == (409, {"error": "livree"})
    assert world.desk.get("r9")[0] == 404 and world.desk.toggle("r9", True)[0] == 404
    assert world.desk.toggle("r1", "oui")[0] == 400


def test_reset_restores_the_delivered_ones_and_keeps_mine(world):
    world.desk.toggle("r2", True)
    world.desk.save({"nom": "mienne", "actif": True, "declencheur": {"type": "phrase", "phrases": ["fais le tour"]},
                     "actions": [{"type": "saluer"}]})
    assert world.desk.reset()[0] == 200
    rows = {r["id"]: r for r in world.desk.listing()["routines"]}
    assert rows["r2"]["actif"] is False and rows["r4"]["nom"] == "mienne" and rows["r1"]["livree"] is True


def test_a_failed_write_changes_nothing(world, monkeypatch):
    def boom(*a, **k):
        raise OSError("disque")
    monkeypatch.setattr(routines.privacy, "write_atomic", boom)
    assert world.desk.toggle("r2", True) == (500, {"error": "ecriture"})
    assert world.desk.get("r2")[1]["routine"]["actif"] is False


# ---------------------------------------------------------------- exécution des routines livrées
def test_bonne_nuit_says_it_lowers_the_volume_and_turns_the_lamp_off(world):
    world.desk.toggle("r2", True)
    assert world.say("bonne nuit") is True
    assert world.said == [("bonne nuit", "Bonne nuit.")]
    assert ("volume", ("music", 0), {}) in world.phone.calls and ("torch", (False,), {}) in world.phone.calls


def test_a_switched_off_routine_does_nothing(world):
    assert world.say("bonne nuit") is False and world.said == [] and world.phone.calls == []


def test_je_pars_gives_numbers_only_by_default(world):
    world.hub.rows = [{"start": "2026-11-30T09:30", "title": "Dentiste"}, {"start": "2026-11-30T14:00", "title": "Banque"}]
    world.desk.toggle("r3", True)
    assert world.say("je pars") and world.spoken() == ["2 rendez-vous aujourd'hui."]
    assert "Dentiste" not in str(world.said)


def test_je_pars_reads_titles_only_when_every_guard_allows(tmp_path):
    rows = [{"start": "2026-11-30T09:30", "title": "Dentiste"}]
    allowed = World(tmp_path / "a", {"routines_private": "contenu"}, hub=FakeHub(rows))
    allowed.desk.toggle("r3", True)
    allowed.say("je pars")
    assert "Dentiste à 09 h 30" in allowed.spoken()[0]
    for name, topo, config in (("locked", FakeTopo(True, True), {"routines_private": "contenu"}),
                               ("locked_attested", FakeTopo(True, False), {"routines_private": "contenu"}),
                               ("locked_always", FakeTopo(True, False), {"routines_private": "contenu", "topo_locked_voice": "toujours"}),
                               ("setting", FakeTopo(), {}), ("nogate", None, {"routines_private": "contenu"})):
        other = World(tmp_path / name, config, hub=FakeHub(rows), topo=topo)
        other.desk.toggle("r3", True)
        other.say("je pars")
        assert other.spoken() == ["1 rendez-vous aujourd'hui."], name


def test_bonjour_setting_off_at_first_start_then_on_is_served_by_the_topo_again(tmp_path):
    world = World(tmp_path, {"routine_bonjour": "off"})
    assert stored(world)["routines"][0]["actif"] is False
    world.config["routine_bonjour"] = "on"
    assert world.desk.topo_serves_bonjour() is True and world.say("bonjour") is False   # le topo le sert, jamais le moteur


def test_one_bad_routine_does_not_throw_the_whole_file(tmp_path, caplog):
    first = World(tmp_path)
    caplog.set_level(logging.INFO, logger="clovis.routines")
    bad = stored(first)
    bad["routines"][1]["actions"] = [{"type": "sms"}]
    first.path.write_text(json.dumps(bad), encoding="utf-8")
    again = World(tmp_path)
    assert [r["id"] for r in again.desk.listing()["routines"]] == ["r1", "r3"]
    assert (tmp_path / "routines.json.bad").exists()   # 1.58 reprise : copie gardée, la routine écartée ne se perd pas
    assert "r2 écartée (actions[0])" in " ".join(r.getMessage() for r in caplog.records)


def test_reset_refuses_when_a_created_routine_holds_a_delivered_phrase_and_ids_skip_r1_r3(world):
    r1 = world.desk.get("r1")[1]["routine"]
    r1["declencheur"]["phrases"] = ["coucou"]
    assert world.desk.save(r1)[0] == 200
    mine = {"nom": "x", "actif": True, "declencheur": {"type": "phrase", "phrases": ["bonjour"]}, "actions": [{"type": "saluer"}]}
    status, body = world.desk.save(mine)
    assert status == 200 and body["id"] == "r4"
    assert world.desk.reset() == (409, {"error": "conflit", "id": "r4"})
    assert world.desk.get("r1")[1]["routine"]["declencheur"]["phrases"] == ["coucou"]   # rien n'a bougé
    assert routines.RoutineDesk._next_id([{"id": "r1"}]) == "r4"


def test_an_action_past_its_timeout_blocks_the_next_run_until_it_ends(tmp_path):
    world = World(tmp_path, action_timeout=0.05)
    world.desk.toggle("r2", True)
    world.phone.torch = lambda on: time.sleep(0.4)
    world.say("bonne nuit")
    world.desk._done.clear()
    before = len(world.said)
    assert world.say("bonne nuit") is True and world.spoken()[before:] == [routines.BUSY_PHRASE]   # occupé : une réponse, plus un silence
    time.sleep(0.5)
    world.desk._done.clear()
    before = len(world.said)
    assert world.say("bonne nuit") is True and len(world.said) == before + 1 and world.spoken()[-1] != routines.BUSY_PHRASE


def test_background_run_answers_at_once_and_frees_the_lock_in_a_finally(tmp_path):
    world = World(tmp_path, background=True, action_timeout=10)
    world.desk.toggle("r2", True)
    world.phone.torch = lambda on: time.sleep(1.0)
    started = time.time()
    assert world.say("bonne nuit") is True
    assert time.time() - started < 0.5
    assert world.desk._exec.locked()
    deadline = time.time() + 5
    while world.desk._exec.locked() and time.time() < deadline:
        time.sleep(0.02)
    assert not world.desk._exec.locked() and world.spoken() == ["Bonne nuit."]


def test_background_lock_is_released_even_if_the_run_fails(tmp_path, monkeypatch):
    world = World(tmp_path, background=True)
    world.desk.toggle("r2", True)
    monkeypatch.setattr(world.desk, "_execute", lambda *a: 1 / 0)
    assert world.say("bonne nuit") is True
    deadline = time.time() + 5
    while world.desk._exec.locked() and time.time() < deadline:
        time.sleep(0.02)
    assert not world.desk._exec.locked()


def test_locked_and_attested_still_needs_the_private_setting(tmp_path):
    world = World(tmp_path, {}, hub=FakeHub([{"start": "2026-11-30T09:30", "title": "Dentiste"}]), topo=FakeTopo(True, False))
    world.desk.toggle("r3", True)
    world.say("je pars", check="accepte")
    assert world.spoken() == ["1 rendez-vous aujourd'hui."]


def test_unlinked_google_skips_the_agenda_with_a_reason(tmp_path, caplog):
    caplog.set_level(logging.INFO, logger="clovis.routines")
    world = World(tmp_path, hub=FakeHub())
    world.hub.linked = False
    world.desk.toggle("r3", True)
    assert world.say("je pars") and world.spoken() == [routines.AGENDA_PHRASES["non_relie"]]   # lot 3 : plus « Fait. »
    assert "sautées 1 : agenda_jour non_relie" in " ".join(r.getMessage() for r in caplog.records)


def test_a_failing_action_is_skipped_and_the_rest_continues(world, caplog):
    caplog.set_level(logging.INFO, logger="clovis.routines")
    world.desk.toggle("r2", True)
    world.phone.fail.add("volume")
    world.say("bonne nuit")
    assert ("torch", (False,), {}) in world.phone.calls and world.spoken() == ["Bonne nuit. Volume non changé."]   # lot 3 : le geste raté se dit
    messages = " ".join(r.getMessage() for r in caplog.records)
    assert "r2 finie (3 actions, ok 2, sautées 1" in messages and "volume echec_PhoneError" in messages


def test_a_slow_action_times_out_without_blocking(tmp_path):
    world = World(tmp_path, action_timeout=0.05)
    world.desk.toggle("r2", True)
    world.phone.torch = lambda on: time.sleep(0.5)
    started = time.time()
    world.say("bonne nuit")
    assert time.time() - started < 0.4


def test_music_timer_and_ring_volume_floor(world):
    mine = {"nom": "soir", "actif": True, "declencheur": {"type": "phrase", "phrases": ["je me pose"]},
            "actions": [{"type": "musique", "geste": "pause"}, {"type": "minuteur", "secondes": 600, "libelle": "thé"},
                        {"type": "volume", "flux": "ring", "niveau": 0}]}
    assert world.desk.save(mine)[0] == 200
    world.say("je me pose")
    names = [c[0] for c in world.phone.calls]
    assert names[:2] == ["media", "clock"] and world.phone.calls[0][1] == ("pause",)
    assert world.phone.calls[1][2]["seconds"] == 600
    volume = [c for c in world.phone.calls if c[0] == "volume"]
    assert volume and volume[0][1][0] == "ring" and volume[0][1][1] >= 1   # jamais à zéro en silence


def test_the_topo_action_speaks_then_starts_after_the_words(tmp_path):
    world = World(tmp_path)
    r1 = world.desk.get("r1")[1]["routine"]
    r1["actions"] = [{"type": "saluer"}, {"type": "topo"}, {"type": "agenda_jour"}]
    assert world.desk.save(r1)[0] == 200
    assert world.say("bonjour") and world.topo.started == [1]
    assert world.spoken()[0].startswith("Bonjour Monsieur.") and "pas encore prêt" in world.spoken()[0]


# ---------------------------------------------------------------- gardes
def test_one_run_at_a_time_and_once_a_day(world, caplog):
    caplog.set_level(logging.INFO, logger="clovis.routines")
    r2 = world.desk.get("r2")[1]["routine"]
    r2.update(actif=True, conditions={**r2["conditions"], "une_fois_par_jour": True})
    world.desk.save(r2)
    assert world.say("bonne nuit") is True and world.say("bonne nuit") is False   # déjà fait aujourd'hui : suit son chemin
    world.desk._done.clear()
    assert world.desk._exec.acquire(False)
    before = len(world.said)
    assert world.say("bonne nuit") is True and world.spoken()[before:] == [routines.BUSY_PHRASE]   # occupé : pas rendue au modèle
    assert "refus (occupe)" in " ".join(r.getMessage() for r in caplog.records)


def test_no_routine_can_start_another(world):
    assert "routine" not in rules.ALLOWED_ACTIONS
    assert rules.validate({"nom": "x", "declencheur": {"type": "phrase", "phrases": ["ab"]},
                           "actions": [{"type": "lance", "routine": "r1"}]})[0] is None


def test_the_journal_never_holds_what_was_heard_or_a_title(tmp_path, caplog):
    caplog.set_level(logging.DEBUG)
    world = World(tmp_path, {"routines_private": "contenu"}, hub=FakeHub([{"start": "2026-11-30T09:30", "title": "SECRETTITRE"}]))
    world.desk.toggle("r3", True)
    world.say("je pars")
    text = " ".join(r.getMessage() for r in caplog.records)
    assert "SECRETTITRE" not in text and "je pars" not in text


def test_find_by_name_returns_a_copy_or_none(world):
    found = world.desk.find_by_name("Bonne  Nuit")   # même égalité que les phrases : mots normalisés
    assert found["id"] == "r2" and found["nom"] == "bonne nuit"
    found["actions"].append({"type": "topo"})
    found["nom"] = "changé"
    assert world.desk.get("r2")[1]["routine"]["nom"] == "bonne nuit" and len(world.desk.get("r2")[1]["routine"]["actions"]) == 3
    assert world.desk.find_by_name("inconnue") is None and world.desk.find_by_name("") is None
    assert world.desk.find_by_name(None) is None and world.desk.find_by_name(5) is None


def test_launch_by_name_and_engine_off(world):
    world.desk.toggle("r2", True)
    assert world.say("Lance la routine bonne nuit") is True
    world.config["routines_mode"] = "off"
    assert world.say("bonne nuit") is False


def test_deferred_or_answer_context_never_takes_the_phrase(world):
    world.desk.toggle("r2", True)
    assert world.say("bonne nuit", deferred=True) is False and world.say("bonne nuit", greet=False) is False
    assert world.said == []


def test_the_topo_keeps_serving_bonjour_only_while_r1_is_intact_and_on(world):
    assert world.desk.topo_serves_bonjour() is True
    world.desk.toggle("r1", False)
    assert world.desk.topo_serves_bonjour() is True   # sans page Routines, `routine_bonjour` décide pour r1 intacte
    world.desk.toggle("r1", True)
    r1 = world.desk.get("r1")[1]["routine"]
    r1["actions"].append({"type": "agenda_jour"})
    world.desk.save(r1)
    assert world.desk.topo_serves_bonjour() is False
    world.config["routines_mode"] = "off"
    assert world.desk.topo_serves_bonjour() is True   # moteur coupé : « bonjour » comme en 1.51
