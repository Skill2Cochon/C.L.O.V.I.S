"""17/11 (correctif 1.31, suite) : le modèle sait que le copilote vient d'appeler, et « vas-y », « qu'est-ce qu'il y a »,
« pourquoi tu m'as appelé » livrent le message par le chemin du code (le même que « parle »), sans le modèle.

Textes et noms inventés et neutres. Vrai serveur HTTP de test (fixture `srv` de tests/test_copilot.py, port libre).
"""
import json
import time

import pytest

from jarvis import agent_pending, reminders, server
from tests.test_copilot import events_of, make_ready_real, request, srv  # noqa: F401  (fixture `srv`)
from tests.test_pending_line import chat, model_calls, ready_ids, wait_for

AT = time.struct_time((2026, 11, 17, 14, 5, 0, 1, 321, -1))


# ---------------------------------------------------------------- phrases

@pytest.mark.parametrize("text", [
    "parle", "vas-y", "Vas-y, je t'écoute", "je t'écoute", "Qu'est-ce qu'il y a ?", "qu'est-ce qui se passe",
    "qu'y a-t-il", "Hey Jarvis, vas-y", "bah, qu'est-ce qu'il y a", "ben vas-y", "oui, vas-y",
    "pourquoi tu m'as appelé", "pourquoi tu m'appelles", "tu m'appelles ?",
    "tu m'as appelé, tu as dit monsieur, pourquoi ?"])
def test_answers_to_the_call(text):
    assert agent_pending.answers_call(text)


@pytest.mark.parametrize("text", [
    "parle plus fort", "ne parle pas", "parle à Paul", "dis-moi ce que tu sais", "parle-moi de la météo",
    "vas-y envoie le message", "appelle Paul", "oui", "non", "",
    "est-ce que tu peux me dire pourquoi Paul m'as appelé hier soir vers huit heures et demie",
    # Après relecture : formules trop courantes ou ambiguës, et « m'appelles » au présent dans une vraie demande.
    "quoi", "Quoi ?", "bah quoi", "présent", "parles", "parlez", "je suis là", "dis-moi",
    "tu m'appelles quand le taxi arrive", "Jarvis tu m'appelles demain à huit heures"])
def test_other_phrases_are_not_answers_to_the_call(text):
    assert not agent_pending.answers_call(text)


def test_the_chosen_name_is_a_lead_word():
    assert agent_pending.answers_call("Alfred, vas-y", "Alfred")
    assert not agent_pending.answers_call("Alfred, vas-y")


# ---------------------------------------------------------------- ligne du prompt

class FakeAgent:
    def __init__(self, info, now=time.mktime(AT)):
        self._pending_info = info
        self._clock = lambda: now


def test_the_call_line_has_hour_and_count_only():
    one = agent_pending.call_line(1, AT)
    assert one.startswith(agent_pending.CALL_START + "14 h 05 (1 dossier en attente, pas encore présenté ;")
    assert "a appelé" not in one and "l'app a pu demander" in one   # le serveur ne sait pas si l'app a appelé
    assert agent_pending.CALL_REPLY in one and len(one) <= agent_pending.CALL_LINE_MAX
    assert "3 dossiers en attente, pas encore présentés" in agent_pending.call_line(3, AT)
    assert len(agent_pending.call_line(10 ** 40, AT)) <= agent_pending.CALL_LINE_MAX
    assert "Jarvis" not in one


def test_a_recent_call_gives_the_call_line():
    line = agent_pending.system_extra(FakeAgent(lambda: (2, 300, 120)))
    assert line.startswith("\n\n" + agent_pending.CALL_START + "14 h 03 (2 dossiers")
    assert agent_pending.LINE_START not in line


def test_after_a_reply_of_jarvis_the_prompt_has_no_call_line():
    """Après relecture : même règle que le serveur ; Jarvis a parlé après l'appel, un « vas-y » répond à SA question."""
    agent = FakeAgent(lambda: (2, 300, 120))
    agent._replied_at = time.mktime(AT) - 60     # après l'instant où le dossier est devenu prêt
    line = agent_pending.system_extra(agent)
    assert agent_pending.CALL_START not in line and line.startswith("\n\n" + agent_pending.LINE_START)
    agent._replied_at = time.mktime(AT) - 200    # avant : l'appel est encore frais
    assert agent_pending.system_extra(agent).startswith("\n\n" + agent_pending.CALL_START)


def test_during_a_live_briefing_the_prompt_has_no_call_line():
    agent = FakeAgent(lambda: (1, 60, 60))
    agent._briefing_alive = lambda: True
    line = agent_pending.system_extra(agent)
    assert agent_pending.CALL_START not in line and line.startswith("\n\n" + agent_pending.LINE_START)


@pytest.mark.parametrize("age, replied, fresh", [
    (0, 0.0, True), (599, 0.0, True), (600, 0.0, False), (-1, 0.0, False), (100, 899.0, True), (100, 900.0, False),
    ("x", 0.0, False), (None, 0.0, False)])
def test_call_is_fresh_is_the_single_rule(age, replied, fresh):
    assert agent_pending.call_is_fresh(age, replied, 1000.0) is fresh


def test_an_old_call_or_a_pair_gives_the_former_line():
    old = agent_pending.system_extra(FakeAgent(lambda: (1, 700, 660)))
    pair = agent_pending.system_extra(FakeAgent(lambda: (1, 60)))
    assert old.startswith("\n\n" + agent_pending.LINE_START) and pair.startswith("\n\n" + agent_pending.LINE_START)


def test_a_broken_clock_gives_the_former_line_never_an_exception():
    agent = FakeAgent(lambda: (1, 60, 60))
    agent._clock = lambda: (_ for _ in ()).throw(RuntimeError("x"))
    assert agent_pending.system_extra(agent).startswith("\n\n" + agent_pending.LINE_START)


def test_the_real_copilot_feeds_the_call_line_without_its_content(srv):
    key, cop, clock = srv
    assert agent_pending.call_summary(cop) == (0, 0, 0)
    make_ready_real(cop, clock, title="Zébulon Quixote", content="Rendez-vous au kiosque bleu ?")
    count, oldest, newest = agent_pending.call_summary(cop)
    assert count == 1 and oldest == newest == 0
    line = agent_pending.system_extra(FakeAgent(lambda: (count, oldest, newest)))
    assert line.startswith("\n\n" + agent_pending.CALL_START)
    assert "Zébulon" not in line and "kiosque" not in line
    request("/api/config", key, {"copilot": "off"})
    assert agent_pending.call_summary(cop) == (0, 0, 0)


# ---------------------------------------------------------------- serveur

def delivered(key, text):
    status, raw = chat(key, text)
    return status == 202 and json.loads(raw).get("delivered") is True


@pytest.mark.parametrize("text", ["qu'est-ce qu'il y a", "pourquoi tu m'as appelé", "vas-y"])
def test_answering_a_fresh_call_delivers_without_the_model(srv, monkeypatch, text):
    key, cop, clock = srv
    make_ready_real(cop, clock)
    calls = model_calls(monkeypatch)
    assert delivered(key, text)
    kinds = [e["type"] for e in events_of(key)["events"]]
    assert calls == [] and ready_ids(key) == [] and "reply" in kinds and kinds.count("user") == 1


def test_a_call_older_than_ten_minutes_goes_to_the_model(srv, monkeypatch):
    key, cop, clock = srv
    bid = make_ready_real(cop, clock)
    clock.now += 660
    calls = model_calls(monkeypatch)
    assert not delivered(key, "pourquoi tu m'as appelé")
    assert wait_for(lambda: calls) and ready_ids(key) == [bid]


def test_after_a_reply_of_jarvis_the_answer_goes_to_the_model(srv, monkeypatch):
    key, cop, clock = srv
    bid = make_ready_real(cop, clock)
    server.JarvisHandler.agent._replied_at = time.time() + 1   # Jarvis a parlé après l'appel
    calls = model_calls(monkeypatch)
    assert not delivered(key, "vas-y")
    assert wait_for(lambda: calls) and ready_ids(key) == [bid]


@pytest.mark.parametrize("text", ["vas-y envoie le message", "parle plus fort"])
def test_other_phrases_go_to_the_model(srv, monkeypatch, text):
    key, cop, clock = srv
    bid = make_ready_real(cop, clock)
    calls = model_calls(monkeypatch)
    assert not delivered(key, text)
    assert wait_for(lambda: calls) and ready_ids(key) == [bid]


def test_a_delivered_dossier_counts_as_a_question_of_jarvis(srv, monkeypatch):
    key, cop, clock = srv
    make_ready_real(cop, clock)
    model_calls(monkeypatch)
    assert delivered(key, "parle")
    agent = server.JarvisHandler.agent
    assert agent._question_at > 0 and agent._replied_at > 0


@pytest.fixture
def store(srv, monkeypatch, tmp_path):
    """Magasin de rappels réel (horloge du PC), branché sur le serveur et l'agent de la fixture `srv`."""
    box = reminders.Reminders(tmp_path / reminders.FILE_NAME, server.load_config)
    monkeypatch.setattr(server.JarvisHandler, "reminder_store", box)
    server.JarvisHandler.agent._reminders = box
    server.JarvisHandler.agent.desk.lock.update(False)   # 1.41 a : seul un « déverrouillé » reçu de l'app lit le texte
    return box


@pytest.mark.parametrize("text", ["parle", "qu'est-ce qu'il y a"])
def test_a_ready_reminder_is_said_on_parle_without_the_model(srv, store, monkeypatch, text):
    key, cop, clock = srv
    entry, _ = store.add(time.time() - 1, "arroser les plantes")
    assert entry is not None and [r["id"] for r in store.ready()] == [entry["id"]]
    calls = model_calls(monkeypatch)
    assert delivered(key, text)
    events = [(e["type"], e["data"]) for e in events_of(key)["events"] if e["type"] in ("user", "reply", "idle")]
    assert [k for k, _ in events] == ["user", "reply", "idle"]
    assert events[0][1] == {"text": "parle", "attachments": []} and "arroser les plantes" in events[1][1]["text"]
    assert calls == [] and store.ready() == []


def test_a_reminder_passes_before_a_dossier(srv, store, monkeypatch):
    key, cop, clock = srv
    bid = make_ready_real(cop, clock)
    store.add(time.time() - 1, "arroser les plantes")
    model_calls(monkeypatch)
    assert delivered(key, "parle")
    assert store.ready() == [] and ready_ids(key) == [bid]
    assert delivered(key, "parle") and ready_ids(key) == []


def test_mutation_without_the_call_route_the_model_would_be_called(srv, monkeypatch):
    """Retirer l'interception de la réponse à l'appel ferait passer « qu'est-ce qu'il y a » par le modèle."""
    key, cop, clock = srv
    make_ready_real(cop, clock)
    calls = model_calls(monkeypatch)
    monkeypatch.setattr(agent_pending, "answers_call", lambda *args: False)
    assert not delivered(key, "qu'est-ce qu'il y a")
    assert wait_for(lambda: calls)
