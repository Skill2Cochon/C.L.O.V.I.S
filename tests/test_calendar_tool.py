"""1.48 L6 : l'outil `calendar` du modèle (agenda Google). Concentrateur Google simulé, aucun réseau."""
import json

import pytest

from jarvis import agent as agent_module
from jarvis import agent_calendar, agent_loop, agent_tools, policy


class GoogleError(Exception):
    def __init__(self, code):
        super().__init__(code)
        self.code = code


class Hub:
    def __init__(self, connected=True, available=True):
        self.on, self.available, self.calls = connected, available, []
        self.fail = None
        self.rows = [{"id": "e1", "title": "Dentiste", "start": "2026-12-02T14:30", "end": "2026-12-02T15:15"}]
        self.scopes = None

    def connected(self):
        return self.on

    def has_scope(self, service):
        return True if self.scopes is None else bool(self.scopes.get(service, False))

    def error_code(self, error):
        return getattr(error, "code", "http_500")

    def _go(self, name, *args):
        if self.fail:
            raise GoogleError(self.fail)
        self.calls.append((name, *args))

    def create_event(self, title, start, minutes=60):
        self._go("create", title, start, minutes)
        return {"id": "ev1"}

    def create_event_until(self, title, start, end):
        self._go("until", title, start, end)
        return {"id": "ev2"}

    def list_events(self, start, days=1, limit=20):
        self._go("list", start, days)
        return self.rows[:limit]


@pytest.fixture
def agent():
    events = []
    bot = agent_module.Agent(lambda: {"copilot": "off"}, lambda kind, data: events.append((kind, data)))
    bot.events = events
    bot._google = Hub()
    return bot


def run(agent, **args):
    return agent_tools.dispatch(agent, "calendar", args, "")


def test_the_tool_is_offered_only_when_a_google_account_is_connected(agent):
    assert [t["function"]["name"] for t in agent_calendar.tools(agent)] == ["calendar"]
    agent._google.on = False
    assert agent_calendar.tools(agent) == []
    agent._google.on, agent._google.available = True, False
    assert agent_calendar.tools(agent) == []
    agent._google = None
    assert agent_calendar.tools(agent) == [] and agent_calendar.TOOL not in agent_loop.tools(agent)
    agent._google = Hub()
    assert agent_calendar.TOOL in agent_loop.tools(agent)


def test_a_call_while_not_connected_is_an_error_and_never_reaches_google(agent):
    agent._google.on = False
    assert agent_tools.dispatch(agent, "calendar", {"action": "list"}, "") == "Erreur : outil inconnu (calendar)."
    assert agent._google.calls == []


def test_list_reads_the_events_of_the_asked_days(agent):
    answer = run(agent, action="list", start="2026-12-02T08:00", days=3)
    assert "- 2026-12-02 14:30 | Dentiste" in answer and "<<<AGENDA-" in answer and agent._google.calls == [("list", "2026-12-02T08:00", 3)]
    run(agent, action="list")
    name, start, days = agent._google.calls[-1]
    assert name == "list" and days == 1 and len(start) == 16 and start[10] == "T"


@pytest.mark.parametrize("args", [{"action": "list", "days": 0}, {"action": "list", "days": 15},
                                  {"action": "list", "days": "2"}, {"action": "list", "start": "demain"},
                                  {"action": "list", "start": "2026-12-02T25:00"}])
def test_list_refuses_bad_arguments(agent, args):
    assert run(agent, **args).startswith("Erreur : start")
    assert agent._google.calls == []


def test_create_adds_the_event_and_tells_the_page(agent):
    assert run(agent, action="create", title="  Dentiste   Martin ", start="2026-12-02T14:30") == "Événement créé (ev1)."
    assert agent._google.calls == [("create", "Dentiste Martin", "2026-12-02T14:30", 60)]
    assert ("auto", {"summary": "Événement ajouté à l'agenda", "reason": "demande de l'utilisateur"}) in agent.events
    run(agent, action="create", title="Réunion", start="2026-12-02T10:00", minutes=120)
    assert agent._google.calls[-1] == ("create", "Réunion", "2026-12-02T10:00", 120)
    assert run(agent, action="create", title="Fin", start="2026-12-02T10:00", end="2026-12-02T11:30") == "Événement créé (ev2)."
    assert agent._google.calls[-1] == ("until", "Fin", "2026-12-02T10:00", "2026-12-02T11:30")


@pytest.mark.parametrize("args", [
    {"title": "", "start": "2026-12-02T14:30"}, {"title": "x" * 121, "start": "2026-12-02T14:30"},
    {"title": "ok", "start": "2026-12-02 14:30"}, {"title": "ok", "start": "2026-12-02T14:30", "minutes": 14},
    {"title": "ok", "start": "2026-12-02T14:30", "minutes": 481}, {"title": "ok", "start": "2026-12-02T14:30", "minutes": "60"},
    {"title": "ok", "start": "2026-12-02T14:30", "end": "plus tard"}, {"start": "2026-12-02T14:30"},
    {"title": 5, "start": "2026-12-02T14:30"},
])
def test_create_refuses_bad_arguments(agent, args):
    assert run(agent, action="create", **args).startswith("Erreur : title")
    assert agent._google.calls == []


def test_create_is_refused_in_a_request_made_by_the_server(agent):
    agent._from_user = False
    assert run(agent, action="create", title="Dentiste", start="2026-12-02T14:30") == agent_calendar.REFUSALS["systeme"]
    assert agent._google.calls == []


def test_create_is_refused_in_a_copilot_turn(agent, monkeypatch):
    monkeypatch.setattr(agent, "_briefing_alive", lambda: True)
    assert run(agent, action="create", title="Dentiste", start="2026-12-02T14:30") == agent_calendar.REFUSALS["copilote"]
    assert agent._google.calls == []


@pytest.mark.parametrize("flag", ["_third_party", "_read_data"])
def test_create_is_refused_after_a_screen_notification_or_mail_was_read_in_the_turn(agent, flag):
    setattr(agent, flag, True)
    assert run(agent, action="create", title="Dentiste", start="2026-12-02T14:30") == agent_calendar.REFUSALS["lu"]
    assert agent._google.calls == []
    assert run(agent, action="list", days=1)           # lire reste permis


def test_a_google_failure_gives_a_fixed_sentence_never_a_code(agent):
    agent._google.fail = "quota"
    expected = "Erreur : Google limite les requêtes de l'agenda, réessaie plus tard."
    assert run(agent, action="create", title="Dentiste", start="2026-12-02T14:30") == expected
    assert run(agent, action="list") == expected


def test_no_title_reaches_the_gesture_journal_or_the_page_step(agent):
    call = {"id": "c1", "function": {"name": "calendar", "arguments": json.dumps(
        {"action": "create", "title": "Rendez-vous secret", "start": "2026-12-02T14:30"})}}
    result = agent_tools.execute(agent, call, {})
    agent_loop.record(agent, call, result)
    assert result == "Événement créé (ev1)."
    steps = [data for kind, data in agent.events if kind == "step"]
    assert steps == [{"tool": "calendar", "args": {"action": "create"}}]
    assert "secret" not in str(agent._gestures) and "secret" not in json.dumps(agent.events)
    assert agent_calendar.public_args({"action": "x", "title": "t"}) == {"action": "inconnue"}


def test_the_default_prompt_budget_does_not_count_the_tool_as_unbudgeted():
    assert "calendar" not in policy.UNBUDGETED_TOOLS
