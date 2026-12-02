"""Topo autonome A : route de test `POST /api/topo/essai` (fil d'arrière-plan, 202, date bornée, compteur du serveur)."""
from __future__ import annotations

import threading
import time

import pytest

from jarvis import server, topo_quota, topo_routes
from tests import notif_harness as nh
from tests.test_topo_auto_weather import Wire
from tests.test_topo_store import World
from tests.topo_auto_harness import FakeModel, lawyer_google, new_maker, standard_google

RDAY = "2026-11-28"      # le jour du bureau topo des bancs (`World`) : la route n'accepte qu'aujourd'hui ou demain
RTOMORROW = "2026-11-29"


@pytest.fixture
def env(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    world = World(tmp_path / "world")
    server.JarvisHandler.topo_desk = world.desk
    monkeypatch.setattr(topo_routes, "_made", None)
    yield harness
    harness.close()


def use_maker(monkeypatch, maker):
    monkeypatch.setattr(topo_routes, "MAKER_FACTORY", lambda desk, handler: maker)


def done(env, maker, body=None):
    """Attend le fil d'arrière-plan puis relit l'état par la route."""
    maker.join(20)
    return env.call("/api/topo/essai", body or {"date": RDAY})


def test_route_needs_the_pairing_key_like_the_others(env):
    assert env.call("/api/topo/essai", {}, key=None)[0] == 401
    assert env.call("/api/topo/essai", {}, key="mauvaise")[0] == 401
    assert env.call("/api/topo/essai")[0] == 404   # GET : pas une route


def test_route_answers_202_at_once_and_works_in_a_background_thread(env, monkeypatch):
    started, release = threading.Event(), threading.Event()
    maker = new_maker(standard_google(), FakeModel(on_call=lambda m: (started.set(), release.wait(10))))
    use_maker(monkeypatch, maker)
    begun = time.monotonic()
    status, reply = env.call("/api/topo/essai", {"date": RDAY})
    assert status == 202 and time.monotonic() - begun < 5   # rendu pendant que le modèle attend
    assert reply["state"] in ("idle", "collecting", "writing") and reply["ecrit"] == 0
    assert started.wait(5)
    status, reply = env.call("/api/topo/essai", {"date": RDAY})
    assert status == 409 and reply["code"] == "en_cours"
    release.set()
    status, reply = done(env, maker)
    assert status == 200 and reply["state"] == "scripted" and reply["ecrit"] == 1


def test_route_makes_and_returns_only_numbers_and_state(env, monkeypatch):
    google, model = lawyer_google(), FakeModel()
    maker = new_maker(google, model, weather=Wire())
    use_maker(monkeypatch, maker)
    assert env.call("/api/topo/essai", {"date": RDAY, "city": "Liège"})[0] == 202
    status, reply = done(env, maker)
    assert status == 200 and reply["state"] == "scripted" and reply["ecrit"] == 1
    assert reply["agenda"] == 0   # l'agenda de l'essai est daté du 2 décembre, le bureau topo des bancs est au 28 novembre
    assert reply["sensibles"] == 2 and reply["breves"] == 2 and reply["meteo"] == 1
    assert all(isinstance(value, (int, str)) for value in reply.values())
    text = str(reply)
    script = maker.script_of(RDAY)
    for line in script.repliques[:5]:
        assert line.texte not in text
    for marker in ("Point d'équipe", "Dîner", "Paul", "Liège", "Maître", "texte"):
        assert marker not in text


def test_route_second_call_does_not_rewrite(env, monkeypatch):
    model = FakeModel()
    maker = new_maker(standard_google(), model)
    use_maker(monkeypatch, maker)
    env.call("/api/topo/essai", {"date": RDAY})
    maker.join(20)
    calls = model.calls
    status, reply = env.call("/api/topo/essai", {"date": RDAY})
    assert status == 200 and reply["state"] == "scripted" and model.calls == calls


@pytest.mark.parametrize("body", [
    {"surprise": 1}, {"date": "2026-13-45"}, {"date": 5}, {"city": "a@b.example"}, {"city": "0475123456"}, {"mode": "trio"},
    {"excluded": "dupont"}, {"excluded": [5]}, {"excluded": ["x" * 80]}, {"now_local": "demain"}, {"now_local": "2026-12-02T09:00:00"},
    {"date": "2026-11-30"}, {"date": "2026-11-27"}, {"date": "2026-12-02"}, {"date": "2027-11-28"}])
def test_route_refuses_bad_bodies_and_dates_beyond_tomorrow(env, monkeypatch, body):
    model = FakeModel()
    use_maker(monkeypatch, new_maker(standard_google(), model))
    assert env.call("/api/topo/essai", body)[0] == 400 and model.calls == 0


@pytest.mark.parametrize("day", [RDAY, RTOMORROW])
def test_route_accepts_today_and_tomorrow(env, monkeypatch, day):
    maker = new_maker(standard_google(), FakeModel())
    use_maker(monkeypatch, maker)
    assert env.call("/api/topo/essai", {"date": day})[0] == 202
    maker.join(20)


def test_route_without_google_is_503_and_calls_nothing(env, monkeypatch):
    monkeypatch.setattr(server.JarvisHandler, "google", None)
    assert env.call("/api/topo/essai", {"date": RDAY})[0] == 503


def test_default_maker_on_an_unlinked_account_fails_with_a_code_and_no_request(env):
    status, reply = env.call("/api/topo/essai", {"date": RDAY})
    assert status == 202
    topo_routes._made[1].join(20)
    status, reply = env.call("/api/topo/essai", {"date": RDAY})
    assert reply["state"] == "failed" and reply["code"] in ("non_relie", "pas_de_cle") and reply["appels"] == 0


def test_default_maker_uses_the_server_wide_quota_and_a_contacts_function(env):
    env.call("/api/topo/essai", {"date": RDAY})
    maker = topo_routes._made[1]
    maker.join(20)
    desk = server.JarvisHandler.topo_desk
    assert maker._quota is topo_quota.shared(desk.dir, desk._clock)
    assert callable(maker._contacts_ok)


def test_route_failure_is_a_code(env, monkeypatch):
    maker = new_maker(standard_google(), FakeModel(), connected=False)
    use_maker(monkeypatch, maker)
    assert env.call("/api/topo/essai", {"date": RDAY})[0] == 202
    status, reply = done(env, maker)
    assert reply["state"] == "failed" and reply["code"] == "non_relie"
