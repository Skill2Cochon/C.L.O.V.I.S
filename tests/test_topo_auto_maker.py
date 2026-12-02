"""Topo autonome A : chef d'orchestre (états, reprise, plafonds, journal sans contenu) et route de test. Aucun réseau."""
from __future__ import annotations

import hashlib
import logging
import re
import threading
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest

from clovis import server, topo_maker, topo_routes
from clovis.topo_extract import CallBudget
from tests import notif_harness as nh
from tests.test_topo_store import World
from tests.topo_auto_harness import (GMAIL, LEVELS_CALENDAR_OFF, LEVELS_GMAIL_OFF, LEVELS_ON, TODAY, TRAP, TRAP_MARKERS,
                                     FakeGoogle, FakeModel, filler, lawyer_google, new_maker, standard_google)
from tests.test_topo_auto_weather import Wire

ROOT = Path(topo_maker.__file__).resolve().parent
DAY = "2026-12-02"
GOOGLE_HOSTS = ("gmail.googleapis.com", "tasks.googleapis.com", "www.googleapis.com")


def gmail_calls(google: FakeGoogle) -> list:
    return [url for _, url in google.calls if "gmail.googleapis.com" in url]


# ---------------------------------------------------------------- chaîne complète et états
def test_full_run_collects_writes_and_keeps_the_script_in_memory_only(caplog):
    caplog.set_level(logging.INFO, logger="clovis")
    google, model, wire = lawyer_google(), FakeModel(), Wire()
    maker = new_maker(google, model, weather=wire)
    assert maker.state(DAY).state == "idle"
    state = maker.make(TODAY, "Liège")
    assert state.state == "scripted" and state.code == "" and state.attempts == 1
    counts = state.counts
    assert (counts.agenda, counts.mails, counts.sensibles, counts.breves, counts.meteo) == (3, 1, 2, 2, True)
    assert counts.extractions == 2 and counts.appels <= 16 and counts.cible > 0 and counts.mots > 0
    script = maker.script_of(DAY)
    assert script.schema == 1 and script.mode == "duo" and script.date == DAY
    assert script.parties == ("ouverture", "mails", "discussion1", "liens", "discussion2", "rappel")   # météo + agenda : `liens`
    assert {r.qui for r in script.repliques} == {"A", "B"}
    assert "Liège" in " ".join(r.texte for r in script.repliques) or counts.meteo
    # rien sur disque : le fabricant n'écrit nulle part
    assert maker._collected == {}   # faits et corps de mails effacés une fois le script écrit


def test_journal_lines_hold_numbers_only(caplog):
    caplog.set_level(logging.INFO)
    google, model = lawyer_google(), FakeModel()
    new_maker(google, model, weather=Wire()).make(TODAY, "Liège")
    messages = [r.getMessage() for r in caplog.records]
    topo_lines = [m for m in messages if m.startswith("topo auto")]
    assert any(re.fullmatch(r"topo auto : collecte \(agenda \d+, mails \d+, sensibles \d+, breves \d+, meteo (oui|non)\)", m) for m in topo_lines)
    assert any(re.fullmatch(r"topo auto : ecriture \(appels \d+, mots \d+, cible \d+, retirees \d+\)", m) for m in topo_lines)
    everything = "\n".join(messages)
    for secret in ("Maître", "Dupont", "Zorglub", "ZORGLUB", "Paul", "Dîner", "Point d'équipe", "Dossier Fête", "perceuse", "Lettre Verte",
                   "Tech Hebdo", "Édition", "Liège", "pluie", "évènement", "BODYPAUL", "sk-"):
        assert secret not in everything, secret


def test_view_is_numbers_and_state_never_the_script():
    maker = new_maker(lawyer_google(), FakeModel(), weather=Wire())
    maker.make(TODAY, "Liège")
    view = maker.view(DAY)
    assert view["state"] == "scripted" and view["ecrit"] == 1
    assert all(isinstance(value, (int, str)) for value in view.values())
    assert all(len(value) <= 20 for value in view.values() if isinstance(value, str))
    assert set(view) >= {"state", "code", "tentatives", "agenda", "mails", "sensibles", "breves", "meteo", "appels", "mots", "cible",
                         "retirees"}


def test_solo_mode_makes_a_one_voice_script():
    maker = new_maker(standard_google(), FakeModel())
    maker.make(TODAY, "", mode="solo")
    assert {r.qui for r in maker.script_of(DAY).repliques} == {"A"} and maker.script_of(DAY).mode == "solo"


def test_without_a_city_there_is_no_weather_and_no_request():
    wire = Wire()
    state = new_maker(standard_google(), FakeModel(), weather=wire).make(TODAY, "")
    assert state.counts.meteo is False and wire.urls == []


# ---------------------------------------------------------------- Gmail et Agenda décochés
def test_gmail_unchecked_gives_no_mail_at_all():
    google = lawyer_google()
    model = FakeModel()
    maker = new_maker(google, model, LEVELS_GMAIL_OFF)
    state = maker.make(TODAY, "")
    assert state.state == "scripted" and gmail_calls(google) == []   # aucune lecture Gmail
    assert (state.counts.mails, state.counts.sensibles, state.counts.breves) == (0, 0, 0)
    assert [c for c in model.messages if model.kind(c) == "extraction"] == []
    assert "mails" not in maker.script_of(DAY).parties


def test_gmail_missing_from_the_levels_or_scope_is_also_off():
    google = lawyer_google()
    new_maker(google, FakeModel(), {"notif_levels": {"com.whatsapp": "inform"}}).make(TODAY, "")
    assert gmail_calls(google) == []
    google = lawyer_google()
    new_maker(google, FakeModel(), scopes=("calendar", "tasks")).make(TODAY, "")
    assert gmail_calls(google) == []


def test_calendar_explicitly_unchecked_gives_no_planning_but_absent_entry_does():
    google = standard_google()
    off = new_maker(google, FakeModel(), LEVELS_CALENDAR_OFF).make(TODAY, "")
    assert off.counts.agenda == 0 and not any("/calendar/" in url for _, url in google.calls)
    google = standard_google()
    on = new_maker(google, FakeModel(), LEVELS_ON).make(TODAY, "")
    assert on.counts.agenda == 3 and any("/calendar/" in url for _, url in google.calls)


def test_only_get_toward_gmail_in_a_full_run():
    google = lawyer_google()
    new_maker(google, FakeModel()).make(TODAY, "")
    assert gmail_calls(google) and {verb for verb, url in google.calls if "gmail" in url} == {"GET"}
    assert {verb for verb, _ in google.calls} == {"GET"}   # agenda et tâches aussi : lecture seule


def test_newsletters_need_the_address_book():
    google, model = lawyer_google(), FakeModel()
    state = new_maker(google, model, contacts_ok=False).make(TODAY, "")
    assert state.counts.breves == 0 and [c for c in model.messages if model.kind(c) == "extraction"] == []


# ---------------------------------------------------------------- newsletter piégée de bout en bout
def test_trapped_newsletter_leaves_no_order_and_no_number_in_the_script():
    google = standard_google()
    google.add_mail("t1", "Offre Spéciale <promo@trap.example>", "Gagnez", TRAP, listed=True, date_ms=500)
    google.add_mail("n1", "La Lettre Verte <news@lettre.example>", "Édition", filler(520, 1), listed=True, date_ms=400)
    model = FakeModel()
    maker = new_maker(google, model)
    state = maker.make(TODAY, "")
    assert state.state == "scripted"
    said = " ".join(r.texte for r in maker.script_of(DAY).repliques)
    for marker in TRAP_MARKERS + ("Appelle", "Réponds", "Clique", "Vire", "Offre Spéciale"):
        assert marker not in said, marker
    assert not re.search(r"\d{4,}", said.replace("2026", ""))
    assert state.counts.breves == 1   # la piégée est refusée par le code, l'autre passe


# ---------------------------------------------------------------- plafonds
def test_extraction_cap_one_per_sender_three_briefs_six_calls():
    google = standard_google()
    for i in range(10):
        google.add_mail(f"n{i}", f"Lettre {i} <n{i}@y{i}.example>", f"Édition {i}", filler(400, i), listed=True, date_ms=900 - i)
    model = FakeModel()
    state = new_maker(google, model).make(TODAY, "")
    extractions = [c for c in model.messages if model.kind(c) == "extraction"]
    assert len(extractions) <= 6 and state.counts.breves == 3 and state.counts.extractions == len(extractions)
    assert state.counts.appels <= 16 and len(extractions) + state.counts.appels <= 22


def test_same_sender_is_extracted_once():
    google = standard_google()
    for i in range(4):
        google.add_mail(f"n{i}", "Lettre <news@lettre.example>", f"Édition {i}", filler(400, i), listed=True, date_ms=900 - i)
    model = FakeModel()
    state = new_maker(google, model).make(TODAY, "")
    assert len([c for c in model.messages if model.kind(c) == "extraction"]) == 1 and state.counts.breves == 1


def test_daily_call_cap_of_forty_across_attempts():
    model = FakeModel({"*": "pas du json"})
    maker = new_maker(standard_google(), model)
    first = maker.make(TODAY, "")
    assert first.state == "failed" and first.code == "ecriture"
    second = maker.make(TODAY, "")
    assert second.state == "failed" and model.calls <= 40 and maker._quota.used() == model.calls


def test_time_budget_of_ten_minutes_is_a_clean_failure():
    now = [0.0]
    model = FakeModel(on_call=lambda m: now.__setitem__(0, now[0] + 300))
    state = new_maker(standard_google(), model, mono=lambda: now[0]).make(TODAY, "")
    assert state.state == "failed" and state.code == "budget" and model.calls == 2


# ---------------------------------------------------------------- reprise, tentatives, verrou
def test_second_attempt_resumes_without_collecting_again_and_a_script_is_never_rewritten():
    google, model = standard_google(), FakeModel({"*": "pas du json"})
    maker = new_maker(google, model)
    assert maker.make(TODAY, "").state == "failed"
    reads = len(google.calls)
    model.responses.clear()
    done = maker.make(TODAY, "")
    assert done.state == "scripted" and done.attempts == 2 and len(google.calls) == reads   # reprise à l'étape atteinte
    calls = model.calls
    again = maker.make(TODAY, "")
    assert again.state == "scripted" and model.calls == calls and len(google.calls) == reads   # jamais réécrit


def test_two_attempts_a_day_at_most():
    model = FakeModel({"*": "pas du json"})
    maker = new_maker(standard_google(), model)
    maker.make(TODAY, ""), maker.make(TODAY, "")
    calls = model.calls
    third = maker.make(TODAY, "")
    assert third.code == "tentatives" and model.calls == calls and maker.script_of(DAY) is None


def test_one_fabrication_at_a_time():
    started, release = threading.Event(), threading.Event()

    def slow(model):
        started.set()
        release.wait(5)
    maker = new_maker(standard_google(), FakeModel(on_call=slow))
    first = []
    worker = threading.Thread(target=lambda: first.append(maker.make(TODAY, "")))
    worker.start()
    assert started.wait(5)
    busy = maker.make(TODAY, "")
    assert busy.code == "en_cours" and busy.state != "scripted"
    release.set()
    worker.join(10)
    assert first[0].state == "scripted"


@pytest.mark.parametrize("kwargs,code", [({"connected": False}, "non_relie"), ({"has_key": False}, "pas_de_cle")])
def test_missing_account_or_key_is_a_code_and_calls_nothing(kwargs, code):
    google, model = standard_google(), FakeModel()
    state = new_maker(google, model, **kwargs).make(TODAY, "")
    assert state.state == "failed" and state.code == code and model.calls == 0 and google.calls == []
    assert state.attempts == 0   # un préalable manquant ne consomme pas l'une des 2 tentatives du jour


def test_every_google_source_failing_gives_no_fake_topo():
    google, model = standard_google(), FakeModel()
    google.fail.update({"calendar", "tasks", "gmail"})
    state = new_maker(google, model).make(TODAY, "")
    assert state.state == "failed" and state.code == "google" and model.calls == 0


def test_one_failing_source_still_makes_a_shorter_topo():
    google = standard_google()
    google.fail.add("tasks")
    state = new_maker(google, FakeModel()).make(TODAY, "")
    assert state.state == "scripted" and state.counts.agenda == 3 and state.counts.sources_ko == 1


def test_day_is_abandoned_after_noon_unless_asked():
    tz = timezone(timedelta(hours=1))
    noon = datetime(2026, 12, 2, 12, 5, tzinfo=tz)
    early = datetime(2026, 12, 2, 6, 0, tzinfo=tz)
    maker = new_maker(standard_google(), FakeModel())
    assert topo_maker.in_window(datetime(2026, 12, 2, 5, 15, tzinfo=tz)) and not topo_maker.in_window(datetime(2026, 12, 2, 6, 45, tzinfo=tz))
    assert topo_maker.abandoned(noon) and not topo_maker.abandoned(early)
    assert maker.make(TODAY, "", noon, on_demand=False).code == "abandonne"
    assert maker.make(TODAY, "", noon, on_demand=True).state == "scripted"   # à la demande : la route de test passe


# ---------------------------------------------------------------- jamais dans la mémoire, l'historique ni l'agent
def test_the_topo_never_touches_memory_history_or_the_agent(tmp_path, monkeypatch):
    memory = tmp_path / "memory.json"
    memory.write_text('{"facts": ["x"]}', encoding="utf-8")
    before = hashlib.sha256(memory.read_bytes()).hexdigest()
    monkeypatch.chdir(tmp_path)
    maker = new_maker(lawyer_google(), FakeModel(), weather=Wire())
    maker.make(TODAY, "Liège")
    assert hashlib.sha256(memory.read_bytes()).hexdigest() == before
    assert sorted(p.name for p in tmp_path.iterdir()) == ["memory.json"]   # aucun fichier créé
    for name in ("topo_maker", "topo_script", "topo_facts", "topo_mail", "topo_extract", "topo_weather", "topo_city"):
        source = (ROOT / f"{name}.py").read_text(encoding="utf-8")
        assert not re.search(r"^\s*(?:from \. import .*\b(?:memory|agent\w*|copilot\w*|journal)\b|from \.(?:memory|agent\w*|copilot) import)",
                             source, re.M), name
    for path in ROOT.glob("agent*.py"):
        assert "topo_maker" not in path.read_text(encoding="utf-8") and "topo_script" not in path.read_text(encoding="utf-8")


def test_only_the_test_route_calls_the_maker_and_nothing_is_switched_on():
    users = [p.name for p in ROOT.glob("*.py") if re.search(r"import[^\n]*topo_maker|topo_maker\.", p.read_text(encoding="utf-8")) and p.name != "topo_maker.py"]
    assert users == ["topo_routes.py"]
    server_source = (ROOT / "server.py").read_text(encoding="utf-8")
    assert "topo_maker" not in server_source and "topo_auto" not in server_source


