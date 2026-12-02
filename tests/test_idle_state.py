"""Défaut B : au moment exact où « idle » part, l'état lu par un client doit déjà être juste.

Fin de lot (rien en cours, file vide) : `busy` faux et `queue` 0. « idle » entre deux demandes d'une file : `busy`
reste vrai (sinon le client quitterait trop tôt). L'émission est accrochée : l'état est lu dans le rappel même, sans
sommeil au hasard."""
import threading

import pytest

from jarvis import agent as agent_module
from jarvis import agent_reply, policy
from tests.test_queue import FakePhone, ScriptedLLM, say, tool_call, wait_until


def make_watched_agent(**config):
    """Agent dont chaque « idle » note (busy, queue) lus AU MOMENT de l'émission."""
    events, seen = [], []
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_ALWAYS, **config}
    holder = {}

    def emit(kind, data):
        events.append((kind, data))
        if kind == "idle":
            jarvis = holder["agent"]
            seen.append((jarvis.busy, jarvis.queue_size))

    holder["agent"] = agent_module.Agent(lambda: settings, emit)
    return holder["agent"], events, seen


def assert_batch_end(jarvis, seen, batches=1):
    """Exactement `batches` « idle » de fin de lot, chacun en dernier de son lot ; les autres disent busy vrai."""
    assert wait_until(lambda: not jarvis.busy and seen and seen[-1] == (False, 0))
    finished = [state for state in seen if state == (False, 0)]
    assert len(finished) == batches, seen
    assert all(busy for busy, _ in seen if (busy, _) != (False, 0)), seen
    assert seen[-1] == (False, 0), seen


@pytest.mark.unit
def test_idle_after_a_normal_request_says_not_busy(monkeypatch):
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"quelle heure est-il": [say("Midi.")]})
    jarvis, events, seen = make_watched_agent()
    jarvis.submit("quelle heure est-il")
    assert_batch_end(jarvis, seen)


@pytest.mark.unit
def test_idle_after_a_model_error_says_not_busy(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})

    def broken(api_key, messages, tools, model_name=None, **kwargs):
        raise agent_module.llm.LLMError("panne")

    monkeypatch.setattr(agent_module.llm, "chat", broken)
    jarvis, events, seen = make_watched_agent()
    jarvis.submit("quelle heure est-il")
    assert_batch_end(jarvis, seen)
    assert any(kind == "error" for kind, _ in events)


@pytest.mark.unit
def test_idle_after_an_internal_crash_says_not_busy(monkeypatch):
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {})
    jarvis, events, seen = make_watched_agent()
    monkeypatch.setattr(jarvis, "_run", lambda: (_ for _ in ()).throw(RuntimeError("boum")))
    jarvis.submit("quelle heure est-il")
    assert_batch_end(jarvis, seen)


@pytest.mark.unit
def test_idle_after_a_stop_order_says_not_busy(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {"lis mes messages": [tool_call("read_screen"), say("Deux messages.")]})
    model.hold("lis mes messages")
    jarvis, events, seen = make_watched_agent()
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    jarvis.submit("stop")
    model.release("lis mes messages")
    assert_batch_end(jarvis, seen)


@pytest.mark.unit
def test_idle_after_a_refused_card_says_not_busy(monkeypatch):
    fake = FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"envoie le message": [tool_call("read_screen"), tool_call("tap", index=2),
                                                    say("Rien envoyé.")]})
    jarvis, events, seen = make_watched_agent()
    jarvis.submit("envoie le message")
    assert wait_until(lambda: jarvis.awaiting_confirmation)
    jarvis.submit("non")
    assert_batch_end(jarvis, seen)
    assert fake.taps == []


@pytest.mark.unit
def test_queue_of_three_ends_with_a_single_free_idle(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    model.hold("première")
    jarvis, events, seen = make_watched_agent()
    jarvis.submit("première")
    assert wait_until(lambda: model.entered)
    jarvis.submit("deuxième")
    jarvis.submit("troisième")
    model.release("première")
    assert_batch_end(jarvis, seen)
    assert model.calls == ["première", "deuxième", "troisième"]
    assert len(seen) == 3  # un « idle » par demande ; les deux premiers disent encore busy vrai
    assert seen[0][0] and seen[1][0]


@pytest.mark.unit
def test_cancel_all_with_a_queue_ends_with_a_free_idle(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    model.hold("lis mes messages")
    jarvis, events, seen = make_watched_agent()
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    jarvis.submit("regarde la météo")
    jarvis.submit("annule tout")
    model.release("lis mes messages")
    assert_batch_end(jarvis, seen)
    assert model.calls == ["lis mes messages"]


@pytest.mark.unit
def test_request_arriving_right_after_idle_starts_a_new_batch(monkeypatch):
    """Inverse du défaut : une demande soumise dans le rappel même de « idle » part (rien n'est perdu ni doublé)."""
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    events, seen, sent = [], [], []
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_ALWAYS}
    holder = {}

    def emit(kind, data):
        events.append((kind, data))
        if kind == "idle":
            jarvis = holder["agent"]
            seen.append((jarvis.busy, jarvis.queue_size))
            if not sent:
                sent.append(True)
                threading.Thread(target=jarvis.submit, args=("deuxième",), daemon=True).start()

    holder["agent"] = jarvis = agent_module.Agent(lambda: settings, emit)
    jarvis.submit("première")
    assert wait_until(lambda: len(model.calls) == 2 and not jarvis.busy and len(seen) == 2)
    assert model.calls == ["première", "deuxième"]
    assert seen == [(False, 0), (False, 0)]
    assert not [data for kind, data in events if kind == "error"]


@pytest.mark.unit
def test_system_drain_idle_says_not_busy(monkeypatch):
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {})
    monkeypatch.setattr(agent_reply, "announce_expired", lambda agent: None)
    monkeypatch.setattr(agent_reply, "offer_held", lambda agent: None)
    jarvis, events, seen = make_watched_agent()
    with jarvis._state_lock:  # comme offer_held_replies
        jarvis._starting = True
    jarvis._system_drain()
    assert seen == [(False, 0)]


@pytest.mark.unit
def test_system_drain_with_a_follow_request_ends_free(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    monkeypatch.setattr(agent_reply, "announce_expired", lambda agent: None)
    jarvis, events, seen = make_watched_agent()
    monkeypatch.setattr(agent_reply, "offer_held", lambda agent: jarvis.queued_request("suite", "suite"))
    with jarvis._state_lock:
        jarvis._starting = True
    jarvis._system_drain()
    assert model.calls == ["suite"]
    assert seen[-1] == (False, 0) and all(busy for busy, _ in seen[:-1]), seen


@pytest.mark.unit
def test_direct_handle_still_ends_with_idle(monkeypatch):
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {})
    jarvis, events, seen = make_watched_agent()
    jarvis.handle("salut")
    assert events[-1][0] == "idle" and seen == [(False, 0)]
