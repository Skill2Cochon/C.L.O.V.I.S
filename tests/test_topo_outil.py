"""29/11/2026 : l'outil `topo` du modèle (play, stop, status), pour « lis-moi mon résumé du matin », « c'est quoi mon
briefing ». Offert seulement quand le topo est actif ; mêmes chemins que la voix ; rend au modèle des ÉTATS, jamais un
contenu ni un titre ; coût de prompt minimal (0 quand le topo est inactif). Aucun réseau."""
from __future__ import annotations

import json

import pytest

from clovis import agent as agent_module
from clovis import agent_loop, agent_topo, agent_tools, topo
from clovis.google_auth import GoogleError
from tests.test_topo_store import DAY, MP3, SHA, World
from tests.test_topo_une_demande import command, done, gate, said

TOOL_MAX = 250      # caractères de la déclaration (JSON), mesurée à 247 : le squelette seul en pèse environ 205
SECTION_MAX = 120   # caractères de la ligne de consigne


@pytest.fixture
def w(tmp_path):
    world = World(tmp_path)
    world.desk.say_fixed = lambda user, spoken: world.bus.emit("reply", {"text": spoken}) or True
    return world


@pytest.fixture
def agent(w):
    bot = agent_module.Agent(lambda: w.config, lambda kind, data: None)
    bot._topo = w.desk
    return bot


def call(agent, **args) -> str:
    return agent_tools.dispatch(agent, "topo", args, "")


def received(world: World) -> None:
    world.drive.publish()
    world.fetch()


def played(world: World, event: str, position: int) -> None:
    assert world.desk.played({"date": DAY, "sha256": SHA, "event": event, "position_s": position, "cause": "auto"})[0] == 202


# ---------------------------------------------------------------- offre et coût
def test_the_tool_is_offered_only_when_the_topo_is_active(agent, w):
    assert [t["function"]["name"] for t in agent_topo.tools(agent)] == ["topo"] and agent_topo.TOOL in agent_loop.tools(agent)
    w.config["topo_mode"] = "off"
    assert agent_topo.tools(agent) == [] and agent_topo.TOOL not in agent_loop.tools(agent)
    w.config["topo_mode"] = "on"
    w.hub.linked = False
    assert agent_topo.tools(agent) == []
    w.hub.linked, w.hub.drive = True, False
    assert agent_topo.tools(agent) == []
    w.hub.drive = True
    agent._topo = None
    assert agent_topo.tools(agent) == []


def test_an_inactive_topo_costs_zero_characters_and_the_call_is_unknown(agent, w):
    w.config["topo_mode"] = "off"
    assert agent_topo.system_extra(agent) == "" and agent_topo.tools(agent) == []
    assert call(agent, action="play") == "Erreur : outil inconnu (topo)."
    assert w.drive.calls == [] and command(w) is None


def test_the_prompt_line_exists_only_when_the_tool_is_offered_and_says_what_the_topo_is(agent, w):
    line = agent_topo.system_extra(agent)
    assert line == "\n\n" + agent_topo.SECTION
    assert "audio" in line and "résume" in line and "lance" in line
    w.config["topo_mode"] = "off"
    assert agent_topo.system_extra(agent) == ""


def test_the_declaration_and_the_line_stay_short():
    assert len(json.dumps(agent_topo.TOOL, ensure_ascii=False, sort_keys=True)) <= TOOL_MAX
    assert len(agent_topo.SECTION) <= SECTION_MAX
    assert agent_topo.TOOL["function"]["parameters"]["properties"]["action"]["enum"] == ["play", "stop", "status", "read"]


def test_public_args_keep_the_action_only():
    assert agent_topo.public_args({"action": "play", "x": "secret"}) == {"action": "play"}
    assert agent_topo.public_args({"action": "zzz"}) == {"action": "inconnue"} and agent_topo.public_args(None) == {"action": "inconnue"}


# ---------------------------------------------------------------- play : les mêmes chemins que la voix
def test_play_with_the_topo_on_the_phone_starts_it_and_gives_a_state_only(agent, w):
    received(w)
    result = call(agent, action="play")
    cmd = command(w)
    assert cmd["action"] == "play" and cmd["cause"] == "voix" and cmd["date"] == DAY and cmd["position_s"] == 0
    assert result == agent_topo.STATES["lecture"]
    assert DAY not in result and SHA not in result and "topo-" not in result


def test_play_resumes_at_the_paused_position(agent, w):
    received(w)
    played(w, "start", 0)
    played(w, "pause", 41)
    call(agent, action="play")
    assert command(w)["position_s"] == 41


def test_play_without_the_file_searches_once_and_reads_it_on_arrival(agent, w):
    release = gate(w)
    w.drive.publish()
    result = call(agent, action="play")
    assert result == agent_topo.STATES["recherche"] and w.desk._bonjour_wait is not None
    release.set()
    done(w)
    assert command(w)["action"] == "play" and command(w)["cause"] == "voix"
    assert said(w) == []   # le modèle dit la phrase courte lui-même ; le bureau ne parle pas si le topo arrive


def test_play_without_the_file_and_nothing_in_the_drive_is_said_by_the_desk(agent, w):
    call(agent, action="play")
    done(w)
    assert said(w) == [topo.NO_TOPO_TODAY] and command(w) is None


def test_play_with_a_google_failure_is_reported_in_the_same_call_when_the_error_is_known(agent, w):
    w.drive.publish()
    w.drive.fail["list"] = GoogleError("api_coupee")
    call(agent, action="play")
    done(w)
    result = call(agent, action="play")   # l'erreur durable est connue : la raison revient tout de suite
    assert topo.FAILURE_PHRASES["api_coupee"] in result and result.startswith(agent_topo.STATES["echec"].split("%")[0])
    assert said(w) == [topo.FAILURE_PHRASES["api_coupee"]]


def test_play_on_a_locked_phone_without_an_attested_voice_does_not_start(agent, w):
    received(w)
    w.desk.locked = lambda: True
    result = call(agent, action="play")
    assert result == agent_topo.STATES["verrouille"] and command(w) is None


def test_play_when_locked_and_the_setting_allows_it_starts(agent, w):
    received(w)
    w.desk.locked = lambda: True
    w.config["topo_locked_voice"] = "toujours"
    assert call(agent, action="play") == agent_topo.STATES["lecture"] and command(w)["action"] == "play"


def test_play_is_refused_for_a_system_turn_a_copilot_dossier_or_a_turn_that_read_something(agent, w):
    received(w)
    agent._from_user = False
    assert call(agent, action="play").startswith("Refusé") and command(w) is None
    agent._from_user = True
    agent._read_data = True
    assert call(agent, action="play").startswith("Refusé") and command(w) is None
    agent._read_data, agent._third_party = False, True
    assert call(agent, action="stop").startswith("Refusé")
    agent._third_party = False
    assert call(agent, action="play") == agent_topo.STATES["lecture"]


def test_an_unknown_action_is_an_error(agent):
    assert call(agent, action="zzz").startswith("Erreur") and call(agent).startswith("Erreur")


# ---------------------------------------------------------------- stop et status
def test_stop_only_acts_on_a_topo_that_plays_or_is_paused(agent, w):
    received(w)
    assert call(agent, action="stop") == agent_topo.STATES["rien_en_lecture"] and command(w) is None
    played(w, "start", 0)
    played(w, "pause", 12)
    assert call(agent, action="stop") == agent_topo.STATES["arret"]
    cmd = command(w)
    assert cmd["action"] == "stop" and cmd["cause"] == "voix" and cmd["position_s"] == 12


def test_stop_cancels_a_search_in_progress(agent, w):
    release = gate(w)
    w.drive.publish()
    call(agent, action="play")
    assert w.desk._bonjour_wait is not None
    assert call(agent, action="stop") == agent_topo.STATES["annule"]
    assert w.desk._bonjour_wait is None
    release.set()
    done(w)
    assert command(w) is None


@pytest.mark.parametrize("setup,state", [
    ("absent", "absent"), ("pret", "pret"), ("lecture", "en_lecture"), ("pause", "en_pause"), ("fini", "ecoute")])
def test_status_gives_a_state_and_nothing_else(agent, w, setup, state):
    if setup != "absent":
        received(w)
    if setup == "lecture":
        played(w, "start", 5)
    if setup == "pause":
        played(w, "start", 5)
        played(w, "pause", 20)
    if setup == "fini":
        played(w, "start", 0)
        played(w, "end", 600)
    result = call(agent, action="status")
    assert result == agent_topo.STATES[state]
    assert DAY not in result and SHA not in result and command(w) is None and len(w.drive.calls) <= 4


def test_status_is_allowed_after_a_read_and_costs_no_fetch(agent, w):
    agent._read_data = True
    assert call(agent, action="status") == agent_topo.STATES["absent"] and w.drive.calls == []


def test_status_says_a_search_is_running(agent, w):
    release = gate(w)
    w.drive.publish()
    call(agent, action="play")
    assert call(agent, action="status") == agent_topo.STATES["recherche_en_cours"]
    release.set()
    done(w)


# ---------------------------------------------------------------- branchement dans le tour
def test_a_topo_call_does_not_mark_the_turn_as_having_read_something(agent, w):
    received(w)
    agent_loop.record(agent, {"id": "c1", "function": {"name": "topo", "arguments": '{"action": "status"}'}}, "ok")
    assert agent._read_data is False and agent._third_party is False


def test_the_step_shown_and_logged_holds_the_action_only(agent, w):
    events = []
    agent._emit = lambda kind, data: events.append((kind, data))
    received(w)
    agent_tools.execute(agent, {"id": "c1", "function": {"name": "topo", "arguments": '{"action": "play", "x": "titre"}'}}, w.config)
    steps = [data for kind, data in events if kind == "step"]
    assert steps and steps[0]["args"] == {"action": "play"}


def test_the_topo_tool_never_reads_the_phone_or_the_model(agent, w, monkeypatch):
    from clovis import phone
    monkeypatch.setattr(phone, "read_screen", lambda token: pytest.fail("pas de lecture d'écran"))
    received(w)
    call(agent, action="play")


# ---------------------------------------------------------------- 1.71 L1-a : fin de tour muette après une lecture demandée
def tool_call(action: str, ident: str = "c1") -> dict:
    return {"id": ident, "function": {"name": "topo", "arguments": json.dumps({"action": action})}}


def turn(agent, w, exchange: str = "e1") -> list:
    """Un tour d'agent prêt à exécuter des appels ; rend la liste des événements émis."""
    events: list = []
    agent._emit = lambda kind, data: events.append((kind, data))
    agent._exchange, agent._from_user = exchange, True
    agent._read_data = agent._third_party = False
    return events


def replies(events) -> list[dict]:
    return [data for kind, data in events if kind == "reply"]


def test_the_lecture_state_no_longer_asks_the_model_to_answer():
    assert "Réponds" not in agent_topo.STATES["lecture"] and agent_topo.STATES["lecture"] == "Topo demandé."
    assert agent_topo.STARTED_LINE == "Topo demandé."


def test_a_started_play_ends_the_turn_with_one_quiet_line(agent, w, caplog):
    import logging
    caplog.set_level(logging.INFO)
    received(w)
    events = turn(agent, w)
    assert agent_loop.run_calls(agent, [tool_call("play")], w.config) is True
    assert command(w)["action"] == "play"
    assert replies(events) == [{"text": "Topo demandé.", "expects_answer": False, "quiet": True}]
    assert any("topo : tour fini sans phrase (lecture demandée)" == r.getMessage() for r in caplog.records)


@pytest.mark.parametrize("setup", ["recherche", "verrouille", "echec", "inactif"])
def test_the_other_play_states_leave_the_turn_open_for_the_model(agent, w, setup):
    events = turn(agent, w)
    if setup == "recherche":
        gate(w)
        w.drive.publish()
    elif setup == "verrouille":
        received(w)
        w.desk.locked = lambda: True
    elif setup == "echec":
        w.drive.publish()
        w.drive.fail["list"] = GoogleError("api_coupee")
        call(agent, action="play")
        done(w)
    else:
        w.config["topo_mode"] = "off"   # outil non offert : appel inconnu, pas d'état « lecture »
    assert agent_loop.run_calls(agent, [tool_call("play")], w.config) is False
    assert replies(events) == []


def test_stop_and_status_leave_the_turn_open(agent, w):
    received(w)
    events = turn(agent, w)
    assert agent_loop.run_calls(agent, [tool_call("status")], w.config) is False
    assert agent_loop.run_calls(agent, [tool_call("stop", "c2")], w.config) is False
    assert replies(events) == []


def test_a_batch_runs_every_call_then_ends_quietly(agent, w):
    received(w)
    events = turn(agent, w)
    ran = []
    original = agent_tools.execute

    def spy(bot, one, config):
        ran.append(one["function"]["name"])
        return original(bot, one, config) if one["function"]["name"] == "topo" else "ok"

    agent_tools_execute = agent_loop.agent_tools
    agent_loop.agent_tools = type("T", (), {"execute": staticmethod(spy)})
    try:
        assert agent_loop.run_calls(agent, [tool_call("play"), {"id": "c2", "function": {"name": "device", "arguments": "{}"}}],
                                    w.config) is True
    finally:
        agent_loop.agent_tools = agent_tools_execute
    assert ran == ["topo", "device"] and len(replies(events)) == 1 and replies(events)[0]["quiet"] is True


def test_a_play_from_an_earlier_turn_does_not_end_a_later_turn(agent, w):
    received(w)
    turn(agent, w, "e1")
    agent_loop.run_calls(agent, [tool_call("play")], w.config)
    events = turn(agent, w, "e2")
    assert agent_loop.run_calls(agent, [tool_call("status", "c9")], w.config) is False
    assert replies(events) == []


def test_a_quiet_line_does_not_consume_a_due_reminder_and_history_stays_repairable(agent, w):
    received(w)
    turn(agent, w, "e1")
    agent_loop.run_calls(agent, [tool_call("play")], w.config)
    assert agent._history[-1]["role"] == "tool"
    from clovis.memory import repair_history
    nxt = {"role": "user", "content": "et maintenant ?", "_turn": "e2"}
    repaired = repair_history([*agent._history, nxt], 40)
    assert repaired[-1]["content"] == "et maintenant ?"
    assert all(m.get("role") != "tool" or any(c.get("id") == m.get("tool_call_id")
                                              for p in repaired if p.get("role") == "assistant" for c in p.get("tool_calls") or [])
               for m in repaired)
