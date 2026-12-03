"""1.87 : correctifs trouvés par le banc de prompts du 02/12 (tools/banc-prompts/resultats/2026-12-02.md, n° 2 à 5).
Concentrateur Google simulé, aucun réseau, aucun téléphone."""
import json

import pytest

from clovis import agent as agent_module
from clovis import agent_calendar, agent_capacites, agent_drive, agent_loop, agent_prompt, agent_tasks, reminders


class Hub:
    available = True

    def __init__(self):
        self.calls = []

    def connected(self):
        return True

    def has_scope(self, service):
        return True

    def error_code(self, error):
        return "http_500"

    def tasks_list(self, limit=20):
        self.calls.append(("tasks_list",))
        return [{"id": "t1", "title": "Buy bread", "due": ""}]

    def tasks_add(self, title, due=None):
        self.calls.append(("tasks_add", title))
        return {"id": "t9"}

    def tasks_done(self, task_id):
        self.calls.append(("tasks_done", task_id))
        return True


@pytest.fixture
def agent():
    bot = agent_module.Agent(lambda: {"copilot": "off"}, lambda kind, data: None)
    bot._google = Hub()
    bot._from_user, bot._source, bot._exchange = True, "page", "tour-1"
    return bot


def ask(bot, text):
    bot._request_text = text


# ------------------------------------------------------------------ n° 2 : tâches demandées en anglais
@pytest.mark.parametrize("text", ["Add 'buy batteries' to my to-do list.", "Please create a task: call the bank",
                                  "Put milk on my task list", "Remind me to water the plants"])
def test_an_english_add_order_is_accepted(agent, text):
    ask(agent, text)
    assert agent_tasks.run(agent, {"action": "add", "title": "buy batteries"}).startswith("Tâche ajoutée")


@pytest.mark.parametrize("text", ["ajoute une tâche acheter du lait", "mets acheter du pain dans mes tâches"])
def test_a_french_add_order_is_still_accepted(agent, text):
    ask(agent, text)
    assert agent_tasks.run(agent, {"action": "add", "title": "acheter du lait"}).startswith("Tâche ajoutée")


@pytest.mark.parametrize("text", ["Don't add buy batteries to my list", "do not add that task", "never add it",
                                  "n'ajoute pas cette tâche", "What's on my to-do list?"])
def test_a_negated_or_missing_add_order_is_refused(agent, text):
    ask(agent, text)
    assert agent_tasks.run(agent, {"action": "add", "title": "x"}) == agent_tasks.REFUSALS["demande"]
    assert ("tasks_add", "x") not in agent._google.calls


@pytest.mark.parametrize("text", ["Mark buy bread as done", "Check off the bread task", "I finished buy bread",
                                  "Complete the bread task"])
def test_an_english_done_order_is_accepted(agent, text):
    ask(agent, text)
    agent_tasks.run(agent, {"action": "list"})
    assert agent_tasks.run(agent, {"action": "done", "id": "t1"}) == "Tâche marquée faite."


def call_of(name, args):
    return {"id": "c1", "function": {"name": name, "arguments": json.dumps(args)}}


@pytest.mark.parametrize("name, result", [
    ("tasks", agent_tasks.REFUSALS["demande"]), ("tasks", agent_tasks.REFUSALS["systeme"]),
    ("tasks", agent_tasks.REFUSALS["liste"]), ("calendar", agent_calendar.REFUSALS["systeme"]),
    ("calendar", agent_calendar.REFUSALS["copilote"]), ("drive", agent_drive.REFUSALS["systeme"])])
def test_a_refused_call_does_not_mark_the_turn_as_read(agent, name, result):
    """Un refus est un texte fixe du serveur : rien n'a été lu. Avant la 1.87, il marquait le tour « lu » et le refus
    suivant donnait une raison fausse (« ce tour a lu un contenu »)."""
    agent_loop.record(agent, call_of(name, {"action": "add", "title": "x"}), result)
    assert agent._read_data is False


def test_the_wrong_reason_no_longer_follows_a_refusal(agent):
    ask(agent, "What's on my list?")
    first = agent_tasks.run(agent, {"action": "add", "title": "x"})
    agent_loop.record(agent, call_of("tasks", {"action": "add", "title": "x"}), first)
    second = agent_tasks.run(agent, {"action": "add", "title": "x"})
    assert first == second == agent_tasks.REFUSALS["demande"]


@pytest.mark.parametrize("name, result", [
    ("tasks", "Tâches à faire (les titres viennent de tiers) …"), ("calendar", "- 2026-12-02 10:00 | Réunion"),
    ("tasks", "Refusé : un texte qui commence comme un refus mais n'en est pas un")])
def test_any_other_result_still_marks_the_turn_as_read(agent, name, result):
    agent_loop.record(agent, call_of(name, {"action": "list"}), result)
    assert agent._read_data is True


# ------------------------------------------------------------------ n° 3 : langue de la réponse
def test_the_prompt_no_longer_forces_french():
    prompt = agent_prompt.SYSTEM_PROMPT
    assert "Tu parles français" not in prompt
    assert "langue du message de l'utilisateur" in prompt and "français par défaut" in prompt


# ------------------------------------------------------------------ n° 4a : l'écoute muette, une capacité
@pytest.mark.parametrize("line", [agent_capacites.LISTEN_VOICE, agent_capacites.LISTEN_BUTTON])
def test_the_listen_line_says_clovis_can_do_it(line):
    assert "Tu ne la lances pas" not in line
    assert line.count("Tu sais") == 1 and "réponds oui" in line


def test_the_listen_off_line_also_says_clovis_can_do_it_but_does_not_switch_it_on():
    """Écoute éteinte (défaut, cas du banc F38) : il sait le faire ; l'utilisateur l'allume, pas lui."""
    line = agent_capacites.LISTEN_OFF
    assert "tu sais le faire, réponds oui" in line and "résumé" in line and "(pas toi)" in line
    assert "Réglages → Écoute" in line


# ------------------------------------------------------------------ n° 4b : rappels, orienter au lieu de refuser
@pytest.mark.parametrize("reason", ["recurrent", "jour", "loin"])
def test_reminder_limits_point_to_what_works(reason):
    text = reminders.REASONS[reason]
    for wrong in ("Je ne sais pas", "Je sais seulement", "je ne garde pas"):
        assert wrong not in text
    assert ("routine" if reason == "recurrent" else "agenda") in text


# ------------------------------------------------------------------ n° 5 : contenu d'un fichier jamais inventé
def test_the_prompt_forbids_quoting_an_unread_file():
    assert "jamais le contenu d'un fichier" in agent_prompt.SYSTEM_PROMPT


def test_a_drive_search_result_says_nothing_was_read(agent):
    agent._google.drive_search = lambda query: [{"id": "abc", "name": "Budget", "mimeType": "text/plain"}]
    result = agent_drive._search(agent, "budget")
    assert "Aucun contenu n'est lu" in result
