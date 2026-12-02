"""1.61, lot APP : les petits changements SERVEUR demandés par notes internes (points 1, 4 et 5).

Point 1 : `pause` de la page sur un état déjà en pause pose quand même la commande (l'app la rend définitive).
Point 4 : le champ de réponse facultatif `confirmed` (oui | inconnu) décide de la phrase dite : « J'ai demandé… » sans preuve.
Point 5 : route neuve `POST /v1/media/key` (touche Lecture), appelée seulement après un 409 `no_media` sur `play` et
seulement si le hello l'annonce. Aucun réseau ; aucun titre, lieu ni heure dans un journal.
"""
from __future__ import annotations

import pytest

from clovis import agent_media, phone, phone_bridge, policy
from tests.test_agent_media import ROUTES_NEW, YTM, Env
from tests.test_audio_control import command, env as topo_env, played, push  # noqa: F401  (fixture `topo_env`)
from tests.test_phone_bridge import CONTRACT
from tests.test_phone_bridge_media import app_mode, error, paired  # noqa: F401  (fixtures)
from tests.test_phone_bridge import bridge, ok  # noqa: F401

KEY_PATH = "/v1/media/key"


# ---------------------------------------------------------------- point 1 : pause sur un état déjà en pause

def test_pause_on_a_paused_state_still_posts_the_command(topo_env):
    harness, world = topo_env
    played(world, "start", 5)
    played(world, "pause", 9)
    seq = world.desk._state["cmd_seq"]
    assert push(harness, "pause") == (200, {"ok": True, "state": "paused"})
    assert world.desk._state["cmd_seq"] == seq + 1
    cmd = command(world)
    assert cmd["action"] == "pause" and cmd["cause"] == "page" and cmd["position_s"] == 9


def test_pause_on_a_playing_state_posts_one_command_and_answers_202(topo_env):
    harness, world = topo_env
    played(world, "start", 72)
    seq = world.desk._state["cmd_seq"]
    assert push(harness, "pause") == (202, {"ok": True, "state": "pending"})
    assert world.desk._state["cmd_seq"] == seq + 1


# ---------------------------------------------------------------- point 4 : phrases honnêtes

def clock_env(monkeypatch, confirmed, config=None):
    env = Env(monkeypatch, config)
    answer = {} if confirmed is None else {"confirmed": confirmed}
    monkeypatch.setattr(phone, "clock", lambda kind, seconds=0, hour=0, minute=0, label="", skip_ui=True:
                        env._do("clock", kind, seconds, hour, minute, label, skip_ui) or {"kind": kind, **answer})
    return env


def test_alarm_confirmed_keeps_the_old_phrase(monkeypatch):
    env = clock_env(monkeypatch, "oui", {"clock_skip_ui": "on"})
    assert env.run("device", action="alarm", hour=7, minute=0) == "Alarme réglée à 07 h 00."


@pytest.mark.parametrize("confirmed", ["inconnu", None, "peut-être", 3])
def test_alarm_without_proof_says_it_was_asked(monkeypatch, confirmed):
    env = clock_env(monkeypatch, confirmed, {"clock_skip_ui": "on"})
    assert env.run("device", action="alarm", hour=7, minute=0) == (
        "J'ai demandé à l'Horloge une alarme à 07 h 00 ; je n'ai pas pu vérifier qu'elle est posée.")


def test_alarm_without_skip_ui_says_it_still_needs_validation(monkeypatch):
    env = clock_env(monkeypatch, "inconnu", {"clock_skip_ui": "off"})
    assert env.run("device", action="alarm", hour=7, minute=0) == (
        "L'Horloge s'ouvre avec une alarme à 07 h 00 : il reste à valider.")


@pytest.mark.parametrize("confirmed", ["oui", "inconnu", None])
def test_timer_is_never_said_launched(monkeypatch, confirmed):
    env = clock_env(monkeypatch, confirmed, {"clock_skip_ui": "on"})
    answer = env.run("device", action="timer", seconds=300)
    assert answer == "J'ai demandé à l'Horloge un minuteur de 5 min." and "lancé" not in answer


def test_timer_without_skip_ui_says_it_still_needs_validation(monkeypatch):
    env = clock_env(monkeypatch, "inconnu", {"clock_skip_ui": "off"})
    assert env.run("device", action="timer", seconds=300) == (
        "L'Horloge s'ouvre avec un minuteur de 5 min : il reste à valider.")


def maps_env(monkeypatch, via, confirmed):
    env = Env(monkeypatch)
    answer = {"via": via} if confirmed is None else {"via": via, "confirmed": confirmed}
    monkeypatch.setattr(phone, "maps", lambda query, mode: env._do("maps", query, mode) or answer)
    return env


def test_guidance_confirmed_is_said_launched(monkeypatch):
    env = maps_env(monkeypatch, "maps", "oui")
    assert env.run("place", query="la gare", mode="w") == "Guidage lancé."


@pytest.mark.parametrize("confirmed", ["inconnu", None])
def test_guidance_without_proof_says_it_was_asked(monkeypatch, confirmed):
    env = maps_env(monkeypatch, "maps", confirmed)
    assert env.run("place", query="la gare", mode="w") == "J'ai demandé le guidage à Maps ; je ne l'ai pas vu s'ouvrir."


def test_guidance_by_geo_keeps_the_lost_mode_phrase(monkeypatch):
    env = maps_env(monkeypatch, "geo", "oui")
    assert env.run("place", query="la gare", mode="w") == agent_media.MAPS_LOST_MODE


def search_env(monkeypatch, via, confirmed):
    env = Env(monkeypatch)
    answer = {"via": via, "package": YTM, **({} if confirmed is None else {"confirmed": confirmed})}
    monkeypatch.setattr(phone, "media_search", lambda query, package="": env._do("media_search", query, package) or answer)
    return env


@pytest.mark.parametrize("via", ["intent", "default"])
def test_search_confirmed_keeps_the_opened_phrase(monkeypatch, via):
    env = search_env(monkeypatch, via, "oui")
    assert env.run("media", action="search", query="du jazz") == agent_media.SEARCH_OPENED


@pytest.mark.parametrize("via", ["intent", "default"])
@pytest.mark.parametrize("confirmed", ["inconnu", None])
def test_search_without_proof_says_it_was_asked(monkeypatch, via, confirmed):
    env = search_env(monkeypatch, via, confirmed)
    assert env.run("media", action="search", query="du jazz") == (
        "J'ai demandé la recherche à l'app de musique ; je ne l'ai pas vue s'ouvrir.")


def test_search_by_session_keeps_the_asked_phrase(monkeypatch):
    env = search_env(monkeypatch, "session", None)
    assert env.run("media", action="search", query="du jazz") == agent_media.SEARCH_ASKED


def test_no_journal_line_carries_the_asked_time_or_place(monkeypatch, caplog):
    caplog.set_level("DEBUG")
    env = maps_env(monkeypatch, "maps", "inconnu")
    env.run("place", query="Rue Secrète-Inventée 9", mode="w")
    clock_env(monkeypatch, "inconnu", {"clock_skip_ui": "on"}).run("device", action="alarm", hour=7, minute=42)
    assert "Secrète" not in caplog.text and "07 h 42" not in caplog.text


# ---------------------------------------------------------------- point 5 : touche Lecture

def test_media_key_route_is_wired_like_the_fixture():
    fixture = {route["name"]: route for route in CONTRACT["routes"]}["media_key"]
    route = phone_bridge.ROUTES["media_key"]
    assert (route.method, route.path) == (fixture["method"], fixture["path"]) == ("POST", KEY_PATH)
    assert route.write and fixture["sublot"] == "v1.61"
    assert CONTRACT["v161"]["hello_routes_added"] == [KEY_PATH]


def test_media_key_sends_play_only(paired):   # noqa: F811
    paired.routes = [*paired.routes, KEY_PATH]
    paired.answers[KEY_PATH] = ok({"via": "key"})
    assert phone_bridge.invoke("media_key") == {"via": "key"}
    assert paired.seen[-1] == ("POST", KEY_PATH) and paired.bodies[-1] == {"action": "play"}


def test_phone_media_key_goes_through_the_bridge(app_mode):   # noqa: F811
    app_mode.routes = [*app_mode.routes, KEY_PATH]
    app_mode.answers[KEY_PATH] = ok({"via": "key"})
    assert phone.media_key() == {"via": "key"}


KEY_ANSWER = "J'ai envoyé Lecture à la dernière app de musique. Si rien ne démarre, dis-le."


def key_env(monkeypatch, routes, fail_play=True):
    env = Env(monkeypatch, routes=routes)
    monkeypatch.setattr(phone, "media_key", lambda: env._do("media_key") or {"via": "key"})
    if fail_play:
        env.fail = phone_bridge.BridgeError("Rien ne joue.", 409, "no_media", "", "media_control")
    return env


def test_play_without_session_sends_the_key_when_the_hello_announces_it(monkeypatch):
    env = key_env(monkeypatch, ROUTES_NEW | {KEY_PATH})
    calls = []

    def do(*call):
        calls.append(call)
        if call[0] == "media_control":
            raise phone_bridge.BridgeError("Rien ne joue.", 409, "no_media", "", "media_control")
        return None

    env._do = do
    assert env.run("media", action="play") == KEY_ANSWER
    assert calls == [("media_control", "play"), ("media_key",)]


def test_play_without_session_says_nothing_plays_when_the_route_is_not_announced(monkeypatch):
    env = key_env(monkeypatch, ROUTES_NEW)
    assert env.run("media", action="play") == "Erreur : Rien ne joue."
    assert ("media_key",) not in env.calls


def test_other_failures_never_send_the_key(monkeypatch):
    env = key_env(monkeypatch, ROUTES_NEW | {KEY_PATH}, fail_play=False)
    env.fail = phone_bridge.BridgeError("Erreur interne de l'app.", 500, "internal", "", "media_control")
    assert env.run("media", action="play").startswith("Erreur")
    assert ("media_key",) not in env.calls


@pytest.mark.parametrize("action", ["pause", "next", "previous"])
def test_the_key_is_never_sent_for_another_action(monkeypatch, action):
    env = key_env(monkeypatch, ROUTES_NEW | {KEY_PATH})
    assert env.run("media", action=action) == "Erreur : Rien ne joue."
    assert ("media_key",) not in env.calls


def test_a_working_play_never_sends_the_key(monkeypatch):
    env = key_env(monkeypatch, ROUTES_NEW | {KEY_PATH}, fail_play=False)
    env.run("media", action="play")
    assert ("media_control", "play") in env.calls and ("media_key",) not in env.calls
