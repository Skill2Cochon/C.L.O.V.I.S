"""1.62 partie C : connecteur Google par défaut, écran seulement sur demande vocale (C2), repli (C7), outil `tasks` (C8).
Concentrateur Google simulé, aucun réseau, aucun téléphone."""
import json

import pytest

from clovis import agent as agent_module
from clovis import (agent_connector, agent_loop, agent_tasks, agent_tools, gtasks, listen, phone, policy)

CREATE_REQUEST = "ouvre l'agenda et ajoute un rendez-vous demain à 10 h chez le dentiste"
TASK_REQUEST = "ouvre tasks et ajoute une tâche acheter du lait"


class GoogleError(Exception):
    def __init__(self, code):
        super().__init__(code)
        self.code = code


class Hub:
    def __init__(self):
        self.available, self.calls, self.scopes = True, [], None
        self.rows = []
        self.tasks = [{"id": "t1", "title": "Acheter du pain", "due": ""}]

    def connected(self):
        return True

    def has_scope(self, service):
        return True if self.scopes is None else bool(self.scopes.get(service, False))

    def error_code(self, error):
        return getattr(error, "code", "http_500")

    def create_event(self, title, start, minutes=60):
        self.calls.append(("create", title, start))
        return {"id": "ev1"}

    def create_event_until(self, title, start, end):
        self.calls.append(("until", title, start))
        return {"id": "ev2"}

    def list_events(self, start, days=1, limit=20):
        self.calls.append(("list", start, days))
        return list(self.rows)

    def tasks_list(self, limit=20):
        self.calls.append(("tasks_list",))
        return list(self.tasks)

    def tasks_add(self, title, due=None):
        self.calls.append(("tasks_add", title))
        return {"id": "t9"}

    def tasks_done(self, task_id):
        self.calls.append(("tasks_done", task_id))
        return True


@pytest.fixture(autouse=True)
def app_backend(monkeypatch):
    monkeypatch.setattr(phone, "_backend", policy.PHONE_APP)
    monkeypatch.setattr(phone, "list_apps", lambda token: [
        {"label": "Agenda", "packageName": "com.google.android.calendar"},
        {"label": "Tasks", "packageName": "com.google.android.apps.tasks"}])
    monkeypatch.setattr(phone, "open_app", lambda token, package: None)
    monkeypatch.setattr(agent_tools, "after_action", lambda agent, token: "Fait.")


def make_agent():
    bot = agent_module.Agent(lambda: {"copilot": "off"}, lambda kind, data: None)
    bot._google = Hub()
    bot.desk.lock.update(False)
    set_request(bot, CREATE_REQUEST)
    return bot


@pytest.fixture
def agent():
    return make_agent()


def set_request(bot, text, source="voix", from_user=True, exchange="tour-1"):
    bot._request_text, bot._source, bot._from_user, bot._exchange = text, source, from_user, exchange


def calendar(bot, **args):
    return agent_tools.dispatch(bot, "calendar", args, "")


def tasks(bot, **args):
    return agent_tools.dispatch(bot, "tasks", args, "")


def open_app(bot, name):
    return agent_tools.dispatch(bot, "open_app", {"name": name}, "")


CREATE = dict(action="create", title="Dentiste", start="2026-12-02T10:00")


# ------------------------------------------------------------------ C2 : screen_allowed
def test_voice_unlocked_app_engine_and_a_creation_verb_allow_the_screen(agent):
    assert agent_connector.screen_allowed(agent) is True
    set_request(agent, "ouvre l'agenda et mets une réunion jeudi à 9 h", source="page")
    assert agent_connector.screen_allowed(agent) is True


def test_normal_creation_without_explicit_screen_word_uses_connector_directly(agent):
    set_request(agent, "ajoute un rendez-vous demain à 10 h chez le dentiste")
    assert agent_connector.screen_allowed(agent) is False
    assert calendar(agent, **CREATE).startswith("Événement créé")
    set_request(agent, "fais ma liste de tâches : acheter du lait")
    assert agent_connector.screen_allowed(agent) is False
    assert tasks(agent, action="add", title="acheter du lait").startswith("Tâche ajoutée")
    assert open_app(agent, "Tasks") == "Refusé : utilise l'outil tasks pour créer."


@pytest.mark.parametrize("change", ["locked", "unknown", "termux", "copilot", "listening", "system", "source"])
def test_any_failed_condition_forbids_the_screen(agent, monkeypatch, change):
    if change == "locked":
        agent.desk.lock.update(True)
    elif change == "unknown":
        agent.desk = type(agent.desk)()   # verrou jamais reçu
    elif change == "termux":
        monkeypatch.setattr(phone, "_backend", policy.PHONE_TERMUX)
    elif change == "copilot":
        agent._briefing_alive = lambda: True
    elif change == "listening":
        agent._listening = lambda: True
    elif change == "system":
        agent._from_user = False
    else:
        agent._source = "copilote"
    assert agent_connector.screen_allowed(agent) is False


def test_a_request_created_by_the_server_never_gets_the_screen(agent):
    set_request(agent, CREATE_REQUEST, from_user=False)
    assert agent_connector.screen_allowed(agent) is False


def test_reading_the_agenda_keeps_the_connector(agent):
    set_request(agent, "qu'ai-je demain ?")
    assert agent_connector.screen_allowed(agent) is False
    assert "jamais à l'écran" in agent_connector.system_extra(agent)


def test_a_negated_verb_forbids_the_screen(agent):
    set_request(agent, "ne mets rien dans l'agenda")
    assert agent_connector.screen_allowed(agent) is False


# ------------------------------------------------------------------ C5 : ligne du prompt
def test_the_prompt_line_has_one_variant_and_stays_short(agent):
    screen = agent_connector.system_extra(agent)
    assert "ouvre Agenda" in screen and "jamais à l'écran" not in screen
    set_request(agent, "qu'ai-je demain ?")
    connector = agent_connector.system_extra(agent)
    assert "jamais à l'écran" in connector and "ouvre Agenda" not in connector
    assert len(screen.strip()) <= 200 and len(connector.strip()) <= 200


def test_no_line_without_the_calendar_tool(agent):
    agent._google = None
    assert agent_connector.system_extra(agent) == ""
    agent._google = Hub()
    agent._google.scopes = {"calendar": False, "tasks": True}
    assert agent_connector.system_extra(agent) == ""


# ------------------------------------------------------------------ C6 : gardes
def test_opening_the_agenda_to_create_is_refused_when_the_screen_is_not_allowed(agent):
    agent.desk.lock.update(True)
    assert open_app(agent, "Agenda") == "Refusé : utilise l'outil calendar pour créer."


def test_opening_the_agenda_to_read_is_allowed(agent):
    agent.desk.lock.update(True)
    set_request(agent, "qu'ai-je demain ?")
    assert open_app(agent, "Agenda") == "Fait."


def test_the_first_create_is_refused_when_the_screen_is_wanted_then_allowed(agent):
    first = calendar(agent, **CREATE)
    assert first.startswith("Refusé : l'utilisateur veut le voir à l'écran")
    assert agent._google.calls == []
    assert calendar(agent, **CREATE).startswith("Événement créé")
    assert [c[0] for c in agent._google.calls] == ["create"]


def test_create_is_direct_when_the_screen_is_not_allowed(agent):
    agent.desk.lock.update(True)
    assert calendar(agent, **CREATE).startswith("Événement créé")


# ------------------------------------------------------------------ C7 : repli et anti-doublon
def test_after_a_screen_attempt_an_existing_event_is_not_created_twice(agent):
    assert open_app(agent, "Agenda") == "Fait."
    agent._google.rows = [{"id": "e", "title": "  dentiste ", "start": "2026-12-02T10:05", "end": ""}]
    assert calendar(agent, **CREATE) == "Il est déjà dans l'agenda."
    assert [c[0] for c in agent._google.calls] == ["list"]


def test_after_a_screen_attempt_a_missing_event_is_created_once(agent):
    open_app(agent, "Agenda")
    agent._google.rows = [{"id": "e", "title": "Dentiste", "start": "2026-12-02T11:00", "end": ""},
                          {"id": "f", "title": "Autre", "start": "2026-12-02T10:00", "end": ""}]
    assert calendar(agent, **CREATE).startswith("Événement créé")
    assert [c[0] for c in agent._google.calls] == ["list", "create"]


def test_the_fallback_survives_the_screen_read_but_not_a_third_party_read(agent):
    open_app(agent, "Agenda")
    agent._read_data = True   # l'écran de l'Agenda a été lu (ce que `record` marque)
    assert calendar(agent, **CREATE).startswith("Événement créé")
    other = make_agent()
    open_app(other, "Agenda")
    other._read_data = other._third_party = True   # un message de tiers a été lu
    assert calendar(other, **CREATE).startswith("Refusé : ce tour a lu")
    assert other._google.calls == []


def test_a_read_before_the_screen_attempt_keeps_the_refusal(agent):
    agent._read_data = True   # pièce jointe ou contenu lu avant la première ligne du prompt
    agent_connector.system_extra(agent)
    open_app(agent, "Agenda")
    assert calendar(agent, **CREATE).startswith("Refusé : ce tour a lu")


def test_without_a_screen_attempt_no_dedupe_listing_is_made(agent):
    calendar(agent, **CREATE)
    calendar(agent, **CREATE)
    assert [c[0] for c in agent._google.calls] == ["create"]


# ------------------------------------------------------------------ C4 : écoute muette sans portée
class Agenda:
    def __init__(self, scope):
        self.scope = scope

    def connected(self):
        return True

    def has_scope(self, service):
        return self.scope and service == "calendar"


@pytest.mark.parametrize("scope", [False, True])
def test_listening_uses_google_only_with_the_calendar_scope(scope):
    probe = type("Probe", (), {"_agenda": Agenda(scope)})()
    assert listen.ListenDesk._google_on(probe) is scope


def test_listening_keeps_an_agenda_without_scopes_support():
    class Old:
        def connected(self):
            return True

    assert listen.ListenDesk._google_on(type("Probe", (), {"_agenda": Old()})()) is True


# ------------------------------------------------------------------ C8 : outil tasks
def test_tasks_is_offered_only_with_the_scope(agent):
    assert [t["function"]["name"] for t in agent_tasks.tools(agent)] == ["tasks"]
    assert agent_tasks.TOOL in agent_loop.tools(agent)
    agent._google.scopes = {"calendar": True, "tasks": False}
    assert agent_tasks.tools(agent) == [] and agent_tasks.TOOL not in agent_loop.tools(agent)
    assert tasks(agent, action="list") == "Erreur : outil inconnu (tasks)."
    agent._google = None
    assert agent_tasks.tools(agent) == []


def test_the_first_add_is_refused_when_the_screen_is_wanted_then_allowed(agent):
    set_request(agent, TASK_REQUEST)
    assert tasks(agent, action="add", title="Acheter du lait").startswith("Refusé : l'utilisateur veut le voir")
    assert tasks(agent, action="add", title="Acheter du lait").startswith("Tâche ajoutée")
    assert [c[0] for c in agent._google.calls] == ["tasks_add"]


def test_opening_tasks_to_add_follows_the_same_guard(agent):
    set_request(agent, TASK_REQUEST)
    agent.desk.lock.update(True)
    assert open_app(agent, "Tasks") == "Refusé : utilise l'outil tasks pour créer."


def test_add_is_refused_for_the_server_the_copilot_and_after_a_read(agent):
    set_request(agent, TASK_REQUEST)
    agent.desk.lock.update(True)   # pas d'écran : l'outil répond directement
    agent._from_user = False
    assert "seule une demande de l'utilisateur" in tasks(agent, action="add", title="x")
    agent._from_user, agent._briefing_alive = True, lambda: True
    assert "copilote" in tasks(agent, action="add", title="x")
    agent._briefing_alive = lambda: False
    agent._third_party = True
    assert tasks(agent, action="add", title="x").startswith("Refusé : ce tour a lu")
    agent._third_party, agent._read_data = False, True
    assert tasks(agent, action="add", title="x").startswith("Refusé : ce tour a lu")
    assert agent._google.calls == []


def test_add_without_an_adding_verb_in_the_request_is_refused(agent):
    agent.desk.lock.update(True)
    for text in ("quelle heure est-il", "n'ajoute rien à mes tâches"):
        set_request(agent, text)
        assert tasks(agent, action="add", title="x").startswith("Refusé : ce n'est pas ce que l'utilisateur a demandé")
    assert agent._google.calls == []


def test_list_marks_the_turn_as_third_party(agent):
    set_request(agent, "qu'ai-je à faire ?")
    out = tasks(agent, action="list")
    assert "Acheter du pain" in out and "t1" in out and agent._third_party is True


def test_done_needs_a_completion_verb_and_an_id_from_this_turns_list(agent):
    set_request(agent, "coche la tâche acheter du pain")
    assert tasks(agent, action="done", id="t1").startswith("Erreur : liste d'abord")
    tasks(agent, action="list")
    assert tasks(agent, action="done", id="inconnu").startswith("Erreur : liste d'abord")
    assert tasks(agent, action="done", id="t1") == "Tâche marquée faite."
    assert ("tasks_done", "t1") in agent._google.calls
    set_request(agent, "affiche mes tâches", exchange="tour-2")
    tasks(agent, action="list")
    assert tasks(agent, action="done", id="t1").startswith("Refusé : ce n'est pas ce que l'utilisateur a demandé")


def test_done_is_refused_for_the_server_and_the_copilot(agent):
    set_request(agent, "coche la tâche acheter du pain")
    tasks(agent, action="list")
    agent._from_user = False
    assert "seule une demande de l'utilisateur" in tasks(agent, action="done", id="t1")
    agent._from_user, agent._briefing_alive = True, lambda: True
    assert "copilote" in tasks(agent, action="done", id="t1")
    assert ("tasks_done", "t1") not in agent._google.calls


def test_the_fallback_after_a_tasks_screen_attempt_skips_a_duplicate(agent):
    set_request(agent, "ouvre tasks et ajoute une tâche acheter du pain")
    open_app(agent, "Tasks")
    assert tasks(agent, action="add", title="acheter  du PAIN") == "Elle est déjà dans la liste."
    assert [c[0] for c in agent._google.calls] == ["tasks_list"]


def test_no_title_reaches_the_journal_arguments():
    assert agent_tasks.public_args({"action": "add", "title": "secret"}) == {"action": "add"}
    assert agent_tasks.public_args({"action": "bidon"}) == {"action": "inconnue"}


def test_the_tool_stays_under_the_size_bound():
    assert len(json.dumps(agent_tasks.TOOL, ensure_ascii=False)) <= 600


def test_invalid_arguments_and_google_errors_give_fixed_sentences(agent):
    set_request(agent, TASK_REQUEST)
    agent.desk.lock.update(True)
    assert tasks(agent, action="add", title="").startswith("Erreur : title")
    assert tasks(agent, action="zut") == "Erreur : action inconnue."

    def boom(title, due=None):
        raise GoogleError("quota")

    agent._google.tasks_add = boom
    assert tasks(agent, action="add", title="x").startswith("Erreur : Google limite")


# ------------------------------------------------------------------ gtasks : adresses et corps
class FakeAuth:
    def __init__(self):
        self.sent = []

    def access_token(self):
        return "jeton"

    def force_refresh(self):
        return "jeton"

    def fetch(self, method, url, headers, body, timeout):
        self.sent.append((method, url, json.loads(body) if body else None))
        if method == "GET":
            return 200, json.dumps({"items": [{"id": "a1", "title": "Pain", "status": "needsAction",
                                               "due": "2026-12-02T00:00:00.000Z"},
                                              {"id": "a2", "title": "Fait", "status": "completed"}]}).encode()
        return 200, json.dumps({"id": "n1"}).encode()


def test_gtasks_uses_the_documented_addresses():
    auth = FakeAuth()
    assert gtasks.list_tasks(auth) == [{"id": "a1", "title": "Pain", "due": "2026-12-02"}]
    assert gtasks.add_task(auth, " Lait  ", "2026-12-03") == {"id": "n1"}
    assert gtasks.complete_task(auth, "a1") is True
    base = "https://tasks.googleapis.com/tasks/v1/lists/@default/tasks"
    assert auth.sent[0][0] == "GET" and auth.sent[0][1].startswith(base + "?")
    assert auth.sent[1] == ("POST", base, {"title": "Lait", "due": "2026-12-03T00:00:00.000Z"})
    assert auth.sent[2] == ("PATCH", base + "/a1", {"status": "completed"})


def test_gtasks_rejects_bad_arguments_without_a_call():
    auth = FakeAuth()
    for call in (lambda: gtasks.add_task(auth, ""), lambda: gtasks.add_task(auth, "x", "demain"),
                 lambda: gtasks.complete_task(auth, "../x")):
        with pytest.raises(Exception) as caught:
            call()
        assert getattr(caught.value, "code", "") == "http_400"
    assert auth.sent == []
