"""1.52 : outils `media` et `place`, `device` étendu (volume relatif, minuteur, alarme). Contrat § 7 et § 8.

Offre : seulement en moteur app et seulement si le hello annonce `/v1/media` (media) ou `/v1/maps` (place).
Aucun texte de titre, de lieu ni d'étiquette dans un statut de journal.
"""
import json

import pytest

from jarvis import agent as agent_module
from jarvis import agent_media, agent_prompt, agent_tools, journal, phone, phone_bridge, policy

ROUTES_NEW = frozenset({"/v1/media", "/v1/media/search", "/v1/clock", "/v1/maps"})
YTM = "com.google.android.apps.youtube.music"


class Env:
    def _set_volume(self, stream, level):
        """Comme l'appareil : le niveau relu après le réglage est celui qui a été demandé (lot 3, D2)."""
        self.calls.append(("set_volume", stream, level))
        if stream in self.levels:
            self.levels[stream] = {**self.levels[stream], "level": level}

    def __init__(self, monkeypatch, config=None, routes=ROUTES_NEW, backend=policy.PHONE_APP):
        self.config = dict(config or {})
        self.calls: list[tuple] = []
        self.state = {"active": True, "state": "playing", "package": YTM, "app": "YouTube Music", "title": "Titre Inventé",
                      "artist": "Artiste Inventé", "position_s": 10, "duration_s": 200}
        self.search_via = "session"
        self.maps_via = "maps"
        self.levels = {"music": {"level": 6, "max": 15}, "ring": {"level": 4, "max": 7}, "alarm": {"level": 3, "max": 7}}
        self.fail: Exception | None = None
        monkeypatch.setattr(phone, "_backend", backend)
        monkeypatch.setattr(agent_media, "announced", lambda: frozenset(routes))
        monkeypatch.setattr(phone, "media_state", lambda: self._do("media_state") or self.state)
        monkeypatch.setattr(phone, "media_control", lambda action: self._do("media_control", action) or
                            {"state": "paused" if action == "pause" else "playing", "package": YTM})
        monkeypatch.setattr(phone, "media_search", lambda query, package="": self._do("media_search", query, package) or
                            {"via": self.search_via, "package": package or YTM})
        monkeypatch.setattr(phone, "volume_levels", lambda: self.levels)
        monkeypatch.setattr(phone, "set_volume", self._set_volume)
        monkeypatch.setattr(phone, "clock", lambda kind, seconds=0, hour=0, minute=0, label="", skip_ui=True:
                            self._do("clock", kind, seconds, hour, minute, label, skip_ui) or {"kind": kind})
        monkeypatch.setattr(phone, "maps", lambda query, mode: self._do("maps", query, mode) or {"via": self.maps_via})
        monkeypatch.setattr(phone, "torch", lambda on: self.calls.append(("torch", on)))
        monkeypatch.setattr(phone, "battery", lambda: {"percentage": 80, "status": "CHARGING"})
        self.agent = agent_module.Agent(lambda: self.config, lambda kind, data: None)

    def _do(self, *call):
        self.calls.append(call)
        if self.fail is not None:
            raise self.fail
        return None

    def run(self, name, **args):
        call = {"function": {"name": name, "arguments": json.dumps(args)}}
        return agent_tools.execute(self.agent, call, {})

    def copilot(self):
        self.agent._briefing_alive = lambda: True


@pytest.fixture
def env(monkeypatch):
    return Env(monkeypatch)


# ---------------------------------------------------------------- offre

def names(agent):
    return [tool["function"]["name"] for tool in agent_media.tools(agent)]


def test_both_tools_are_offered_with_a_new_app(env):
    assert names(env.agent) == ["media", "place"]


def test_each_tool_follows_its_own_path_in_the_hello(monkeypatch):
    assert names(Env(monkeypatch, routes=frozenset({"/v1/media"})).agent) == ["media"]
    assert names(Env(monkeypatch, routes=frozenset({"/v1/maps"})).agent) == ["place"]


def test_an_old_app_gets_no_new_tool(monkeypatch):
    assert names(Env(monkeypatch, routes=frozenset({"/v1/battery", "/v1/volume"})).agent) == []


def test_the_termux_engine_gets_no_new_tool(monkeypatch):
    assert names(Env(monkeypatch, backend=policy.PHONE_TERMUX).agent) == []


def test_announced_reads_the_cached_hello(monkeypatch):
    monkeypatch.setattr(phone_bridge, "hello", lambda fresh: None)
    assert agent_media.announced() == frozenset()
    hello = phone_bridge.Hello(routes=frozenset({"/v1/media"}), app="x", a11y=True, listener=True, permissions={})
    monkeypatch.setattr(phone_bridge, "hello", lambda fresh: hello if fresh is False else None)
    assert agent_media.announced() == frozenset({"/v1/media"})


def test_the_agent_offers_the_tools_through_its_tool_list(env):
    assert {"media", "place"} <= {t["function"]["name"] for t in env.agent._tools()}


def test_a_tool_that_is_not_offered_is_unknown(monkeypatch):
    old = Env(monkeypatch, routes=frozenset())
    assert "outil inconnu" in old.run("media", action="pause")
    assert old.calls == []


def test_tool_declarations_follow_the_contract():
    media, place = agent_media.TOOL_MEDIA["function"], agent_media.TOOL_PLACE["function"]
    assert media["name"] == "media" and place["name"] == "place"
    assert media["parameters"]["properties"]["action"]["enum"] == ["now", "play", "pause", "next", "previous", "search"]
    assert set(media["parameters"]["properties"]) == {"action", "query", "app"} and media["parameters"]["required"] == ["action"]
    assert place["parameters"]["properties"]["mode"]["enum"] == ["d", "w", "b", "l"]
    assert set(place["parameters"]["properties"]) == {"query", "mode"} and place["parameters"]["required"] == ["query"]
    assert "kind" not in place["parameters"]["properties"]


def test_device_is_extended_not_duplicated():
    device = next(t for t in agent_prompt.TOOLS if t["function"]["name"] == "device")["function"]["parameters"]
    assert device["properties"]["action"]["enum"] == ["battery", "volume", "torch_on", "torch_off", "copy",
                                                      "volume_up", "volume_down", "timer", "alarm"]
    assert {"seconds", "hour", "minute", "label"} <= set(device["properties"])
    assert device["required"] == ["action"]
    assert sum(1 for t in agent_prompt.TOOLS if t["function"]["name"] == "device") == 1


# ---------------------------------------------------------------- media

def test_now_tells_what_plays(env):
    answer = env.run("media", action="now")
    assert "Titre Inventé" in answer and "Artiste Inventé" in answer and "YouTube Music" in answer
    assert env.agent._third_party is True   # un titre vient d'une app : la réponse n'est pas gardée en clair sur disque


def test_now_says_paused_and_nothing(env):
    env.state = {**env.state, "state": "paused"}
    assert "pause" in env.run("media", action="now").lower()
    env.state = {"active": False, "state": "none", "package": "", "app": "", "title": "", "artist": "",
                 "position_s": 0, "duration_s": 0}
    assert env.run("media", action="now") == "Rien ne joue."


@pytest.mark.parametrize("action", ["play", "pause", "next", "previous"])
def test_controls_call_the_bridge_with_the_action(env, action):
    answer = env.run("media", action=action)
    assert ("media_control", action) in env.calls and not answer.startswith("Erreur")


def test_control_errors_reach_the_model_in_words(env):
    env.fail = phone_bridge.BridgeError("Rien ne joue.", 409, "no_media", "", "media_control")
    assert env.run("media", action="pause") == "Erreur : Rien ne joue."


def test_unknown_action_is_an_error(env):
    assert env.run("media", action="rewind").startswith("Erreur")
    assert env.calls == []


# ---------------------------------------------------------------- media search

def test_search_uses_the_default_music_app(env):
    answer = env.run("media", action="search", query="du jazz")
    assert ("media_search", "du jazz", YTM) in env.calls and not answer.startswith("Erreur")


def test_search_follows_the_media_app_setting(monkeypatch):
    env = Env(monkeypatch, {"media_app": "com.spotify.music"})
    env.run("media", action="search", query="du jazz")
    assert ("media_search", "du jazz", "com.spotify.music") in env.calls


@pytest.mark.parametrize("name,package", [("Spotify", "com.spotify.music"), ("YouTube Music", YTM),
                                          ("com.exemple.lecteur", "com.exemple.lecteur")])
def test_search_with_a_named_app(env, name, package):
    env.run("media", action="search", query="du jazz", app=name)
    assert ("media_search", "du jazz", package) in env.calls


def test_search_with_an_unknown_app_name_sends_nothing(env):
    assert env.run("media", action="search", query="du jazz", app="Appli Inconnue").startswith("Erreur")
    assert env.calls == []


def test_search_answers_by_route(env, monkeypatch):
    # 1.61 : « ouverte » seulement si l'app confirme (champ `confirmed`) ; le cas sans preuve est dans test_lot161_app_contrat.
    monkeypatch.setattr(phone, "media_search", lambda query, package="": {"via": env.search_via, "package": YTM,
                                                                           "confirmed": "oui"})
    env.search_via = "session"
    assert "appuyez sur un titre" not in env.run("media", action="search", query="jazz")
    env.search_via = "intent"
    assert "appuyez sur un titre" in env.run("media", action="search", query="jazz")
    env.search_via = "default"
    assert "appuyez sur un titre" in env.run("media", action="search", query="jazz")


@pytest.mark.parametrize("query", ["", "x" * 201, "a\nb"])
def test_search_with_a_bad_query_sends_nothing(env, query):
    answer = env.run("media", action="search", query=query)
    assert answer.startswith("Erreur") and env.calls == []


def test_search_is_refused_in_a_copilot_turn(env):
    env.copilot()
    answer = env.run("media", action="search", query="du jazz")
    assert answer.startswith("Refusé") and env.calls == []


def test_pause_is_still_allowed_in_a_copilot_turn(env):
    env.copilot()
    assert not env.run("media", action="pause").startswith("Refusé")


# ---------------------------------------------------------------- place

def test_place_uses_the_setting_mode_when_none_is_given(monkeypatch):
    env = Env(monkeypatch, {"maps_mode": "w"})
    env.run("place", query="la gare")
    assert ("maps", "la gare", "w") in env.calls


def test_place_default_mode_is_driving(env):
    env.run("place", query="la gare")
    assert ("maps", "la gare", "d") in env.calls


def test_place_explicit_mode_wins(env):
    env.run("place", query="la gare", mode="b")
    assert ("maps", "la gare", "b") in env.calls


def test_place_invalid_mode_falls_back_to_the_setting(env):
    env.run("place", query="la gare", mode="x")
    assert ("maps", "la gare", "d") in env.calls


def test_place_without_maps_says_the_mode_is_lost(env):
    env.maps_via = "geo"
    answer = env.run("place", query="la gare", mode="b")
    assert "mode" in answer.lower() and not answer.startswith("Erreur")


def test_place_is_refused_in_a_copilot_turn_and_on_a_bad_query(env):
    assert env.run("place", query="").startswith("Erreur")
    env.copilot()
    assert env.run("place", query="la gare").startswith("Refusé")
    assert env.calls == []


# ---------------------------------------------------------------- device : minuteur, alarme, volume relatif

def test_timer_skips_the_ui_by_default(env):
    answer = env.run("device", action="timer", seconds=300, label="pâtes")
    assert ("clock", "timer", 300, 0, 0, "pâtes", True) in env.calls
    assert "5 min" in answer and "pâtes" not in answer


def test_timer_opens_the_clock_when_the_setting_is_off(monkeypatch):
    env = Env(monkeypatch, {"clock_skip_ui": "off"})
    env.run("device", action="timer", seconds=90)
    assert ("clock", "timer", 90, 0, 0, "", False) in env.calls


def test_alarm_body_and_answer(env):
    answer = env.run("device", action="alarm", hour=7, minute=30)
    assert ("clock", "alarm", 0, 7, 30, "", True) in env.calls and "07 h 30" in answer


def test_a_long_label_is_cut_to_forty_characters(env):
    env.run("device", action="timer", seconds=60, label="é" * 60)
    assert env.calls[-1][5] == "é" * 40


def test_clock_errors_are_in_words(env):
    env.fail = phone_bridge.BridgeError("Android refuse l'alarme : vérifiez l'app Horloge.", 403, "permission", "", "clock")
    assert env.run("device", action="alarm", hour=7, minute=0) == "Erreur : Android refuse l'alarme : vérifiez l'app Horloge."


def test_timer_and_alarm_are_refused_in_a_copilot_turn(env):
    env.copilot()
    assert env.run("device", action="timer", seconds=60).startswith("Refusé")
    assert env.run("device", action="alarm", hour=7, minute=0).startswith("Refusé")
    assert env.calls == []


def test_missing_timer_seconds_is_an_error_not_a_crash(env):
    assert env.run("device", action="timer").startswith("Erreur")
    assert env.calls == []


def test_volume_up_adds_the_configured_steps_on_music(monkeypatch):
    env = Env(monkeypatch, {"volume_step": 3})
    answer = env.run("device", action="volume_up")
    assert ("set_volume", "music", 9) in env.calls and "9" in answer and "15" in answer


def test_volume_up_default_step_is_two_and_stops_at_the_maximum(env):
    env.run("device", action="volume_up")
    assert ("set_volume", "music", 8) in env.calls
    env.levels["music"]["level"] = 15
    env.calls.clear()
    assert "maximum" in env.run("device", action="volume_up")
    assert env.calls == []


def test_volume_down_stops_at_zero_on_music(env):
    env.levels["music"]["level"] = 1
    env.run("device", action="volume_down")
    assert ("set_volume", "music", 0) in env.calls
    env.levels["music"]["level"] = 0
    env.calls.clear()
    assert "minimum" in env.run("device", action="volume_down")
    assert env.calls == []


def test_volume_steps_on_another_stream_and_unreadable_ones(env):
    env.run("device", action="volume_up", stream="alarm")
    assert ("set_volume", "alarm", 5) in env.calls
    assert env.run("device", action="volume_up", stream="notification").startswith("Erreur")


def test_old_actions_are_unchanged(env):
    assert "80" in env.run("device", action="battery")
    assert env.run("device", action="torch_on") == "Lampe allumée."
    assert env.run("device", action="volume", stream="music", level=4) == "Volume réglé."
    assert env.run("device", action="coucou") == "Erreur : action inconnue."


# ---------------------------------------------------------------- journaux : aucun contenu

def test_disk_args_keep_the_action_or_the_mode_only():
    assert agent_media.disk_args("media", {"action": "search", "query": "Stromae", "app": "Spotify"}) == {"action": "search"}
    assert agent_media.disk_args("media", {"action": "n'importe quoi", "query": "x"}) == {"action": "inconnue"}
    assert agent_media.disk_args("place", {"query": "Rue Inventée 12", "mode": "w"}) == {"mode": "w"}
    assert agent_media.disk_args("place", {"query": "Rue Inventée 12", "mode": "texte libre"}) == {"mode": ""}
    kept = agent_media.disk_args("device", {"action": "timer", "seconds": 60, "label": "secret d'étiquette"})
    assert kept == {"action": "timer", "seconds": 60}


def test_the_journal_status_of_the_new_tools_holds_no_content(env):
    answer = env.run("media", action="now")
    assert "Titre Inventé" not in journal.tool_status("media", answer)
    assert journal.tool_status("place", "Guidage lancé vers Rue Inventée.") == "fait"
    assert "pâtes" not in journal.tool_status("device", env.run("device", action="timer", seconds=60, label="pâtes"))


def test_the_agent_records_no_title_no_place_no_label(env):
    from jarvis import agent_loop

    class Rows:
        def __init__(self):
            self.rows = []

        def write(self, kind, data, src=None):
            self.rows.append((kind, data))

    env.agent._journal = Rows()
    for name, args in (("media", {"action": "search", "query": "Stromae"}), ("place", {"query": "Rue Inventée 12"}),
                       ("device", {"action": "timer", "seconds": 60, "label": "pâtes"})):
        call = {"id": "c", "function": {"name": name, "arguments": json.dumps(args)}}
        agent_loop.record(env.agent, call, "Fait.")
    memory_text = " ".join("%s %s %s" % (g.tool, g.args, g.status) for g in env.agent._gestures)
    disk_text = json.dumps(env.agent._journal.rows, ensure_ascii=False)
    for text in (memory_text, disk_text):
        assert "Stromae" not in text and "Rue Inventée" not in text and "pâtes" not in text
    assert len(env.agent._journal.rows) == 3


# ---------------------------------------------------------------- 1.52 reprise : tour qui a lu un texte de tiers

def _read_a_notification(env):
    """Passe par `agent_loop.record` comme un vrai tour : `list_notifications` marque le tour « a lu »."""
    from jarvis import agent_loop
    call = {"id": "c1", "function": {"name": "list_notifications", "arguments": "{}"}}
    agent_loop.record(env.agent, call, "Messages : 1 (texte de tiers)")
    assert env.agent._read_data


@pytest.mark.parametrize("name,args,gesture", [
    ("place", {"query": "la gare"}, "maps"), ("media", {"action": "search", "query": "jazz"}, "media_search"),
    ("device", {"action": "alarm", "hour": 4, "minute": 0}, "clock"), ("device", {"action": "timer", "seconds": 60}, "clock")])
def test_a_read_turn_refuses_launches_before_any_gesture(env, name, args, gesture):
    _read_a_notification(env)
    answer = env.run(name, **args)
    assert answer == agent_media.REFUSALS["lu"] and "nouveau tour" in answer
    assert env.calls == []


def test_a_title_read_by_media_now_blocks_the_next_launch_of_the_turn(env):
    env.run("media", action="now")
    assert env.run("place", query="la gare") == agent_media.REFUSALS["lu"]
    assert env.calls == [("media_state",)]


def test_pause_next_volume_and_lamp_stay_free_in_a_read_turn(env):
    _read_a_notification(env)
    env.run("media", action="pause")
    env.run("media", action="next")
    env.run("device", action="volume_up")
    env.run("device", action="torch_on")
    assert ("media_control", "pause") in env.calls and ("torch", True) in env.calls
    assert ("set_volume", "music", 8) in env.calls


def test_two_of_the_users_own_gestures_in_one_turn_do_not_block_each_other(env):
    from jarvis import agent_loop
    for name, args in (("device", {"action": "timer", "seconds": 600}), ("media", {"action": "search", "query": "jazz"})):
        env.run(name, **args)
        agent_loop.record(env.agent, {"id": "x", "function": {"name": name, "arguments": json.dumps(args)}}, "ok")
    assert [call[0] for call in env.calls] == ["clock", "media_search"]


def test_search_through_the_session_is_a_request_not_a_fact(env):
    env.search_via = "session"
    answer = env.run("media", action="search", query="jazz")
    assert answer == agent_media.SEARCH_ASKED and "Lecture lancée" not in answer
