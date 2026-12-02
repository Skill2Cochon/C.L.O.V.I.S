"""Topo autonome A, relecture 04 (constat 4) : 40 appels au modèle par JOUR RÉEL LOCAL, un compteur unique au serveur, dans un
petit fichier d'état à part (date + nombre, 0600), réservé AVANT l'appel ; chaque appel = une tentative (pas de secours)."""
from __future__ import annotations

import json
import os
import time
from datetime import date, timedelta

import pytest

from clovis import topo_quota
from tests.topo_auto_harness import TODAY, FakeModel, new_maker, standard_google

DAYS = [TODAY + timedelta(days=i) for i in range(7)]


class Clock:
    def __init__(self, at: float | None = None) -> None:
        self.now = time.time() if at is None else at

    def __call__(self) -> float:
        return self.now

    def today(self) -> str:
        return date.fromtimestamp(self.now).isoformat()


def quota_at(tmp_path, clock):
    return topo_quota.DayQuota(tmp_path / "topo-auto-jour.json", clock)


def burn(maker, days=DAYS):
    for day in days:
        maker.make(day, "")


def test_seven_dates_on_the_same_real_day_make_at_most_forty_calls(tmp_path):
    clock, model = Clock(), FakeModel({"*": "pas du json"})
    burn(new_maker(standard_google(), model, quota=quota_at(tmp_path, clock)))
    assert model.calls == topo_quota.DAY_CAP == 40


def test_a_restart_does_not_reset_the_count(tmp_path):
    clock, model = Clock(), FakeModel({"*": "pas du json"})
    burn(new_maker(standard_google(), model, quota=quota_at(tmp_path, clock)), DAYS[:3])
    first = model.calls
    assert 0 < first <= 40
    burn(new_maker(standard_google(), model, quota=quota_at(tmp_path, clock)), DAYS[3:])   # serveur redémarré : nouveau fabricant
    assert model.calls == 40


def test_the_state_file_holds_a_date_and_a_number_only_and_is_private(tmp_path):
    clock, model = Clock(), FakeModel({"*": "pas du json"})
    burn(new_maker(standard_google(), model, quota=quota_at(tmp_path, clock)), DAYS[:1])
    path = tmp_path / "topo-auto-jour.json"
    data = json.loads(path.read_text(encoding="utf-8"))
    assert data == {"date": clock.today(), "n": model.calls}
    assert not list(tmp_path.glob("*.tmp"))
    if os.name == "posix":
        assert (path.stat().st_mode & 0o777) == 0o600


def test_a_new_real_day_starts_again_at_zero(tmp_path):
    clock, model = Clock(), FakeModel({"*": "pas du json"})
    maker = new_maker(standard_google(), model, quota=quota_at(tmp_path, clock))
    burn(maker)
    assert model.calls == 40
    clock.now += 86400 + 3600
    quota = quota_at(tmp_path, clock)
    assert quota.reserve() is True and quota.used() == 1


@pytest.mark.parametrize("junk", ["pas du json", "[1]", '{"date": "2026-12-02"}', '{"date": "x", "n": 2}',
                                  '{"date": "%s", "n": -1}', '{"date": "%s", "n": true}', '{"date": "%s", "n": "3"}', ""])
def test_an_unreadable_state_file_means_the_cap_is_reached_for_today_only(tmp_path, junk):
    clock = Clock()
    (tmp_path / "topo-auto-jour.json").write_text(junk.replace("%s", clock.today()), encoding="utf-8")
    model = FakeModel()
    maker = new_maker(standard_google(), model, quota=quota_at(tmp_path, clock))
    state = maker.make(TODAY, "")
    assert model.calls == 0 and state.state == "failed" and state.code in ("budget", "ecriture")
    clock.now += 86400 + 3600   # demain : un fichier réparé reprend
    assert quota_at(tmp_path, clock).reserve() is True


def test_the_slot_is_reserved_before_the_call_even_if_the_call_fails(tmp_path):
    clock = Clock()
    quota = quota_at(tmp_path, clock)

    def boom(config, messages, max_tokens):
        assert quota.used() == 1   # déjà réservé quand l'appel part
        raise OSError("réseau")
    maker = new_maker(standard_google(), boom, quota=quota)
    maker.make(TODAY, "")
    assert quota.used() >= 1


def test_a_failed_write_of_the_state_refuses_the_call(tmp_path, monkeypatch):
    clock, model = Clock(), FakeModel()
    quota = quota_at(tmp_path, clock)
    monkeypatch.setattr(topo_quota.privacy, "write_atomic", lambda *a, **k: (_ for _ in ()).throw(OSError("disque")))
    assert quota.reserve() is False
    maker = new_maker(standard_google(), model, quota=quota)
    maker.make(TODAY, "")
    assert model.calls == 0


def test_the_chat_gets_a_configuration_without_backup_so_one_call_is_one_attempt(tmp_path):
    seen = []

    def chat(config, messages, max_tokens):
        seen.append(config)
        return "pas du json"
    config = {"notif_levels": {"com.google.android.gm": "inform"}, "llm_provider": "openai", "llm_backup": ["anthropic", "google"]}
    maker = new_maker(standard_google(), chat, config, quota=quota_at(tmp_path, Clock()))
    maker.make(TODAY, "")
    assert seen and all(c["llm_backup"] == [] for c in seen) and config["llm_backup"] == ["anthropic", "google"]


def test_the_docstring_of_ask_says_one_call_is_one_attempt():
    from clovis import topo_extract
    assert "llm_backup" in topo_extract.ask.__doc__ and "tentative" in topo_extract.ask.__doc__


def test_the_default_quota_is_shared_per_directory(tmp_path):
    clock = Clock()
    assert topo_quota.shared(tmp_path, clock) is topo_quota.shared(tmp_path, clock)
    assert topo_quota.shared(tmp_path, clock) is not topo_quota.shared(tmp_path / "autre", clock)
