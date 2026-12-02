"""1.57 (reprise du lot 2, M3) : après la lecture d'un dossier, une demande NON attestée téléphone verrouillé ne voit plus
le contenu du dossier (réglage `copilot_locked_voice` strict) ; attestée ou téléphone ouvert, elle le voit. F1 : la phrase
retenue de `parle` à la voix émet l'événement `user`."""
import json
import time
from types import SimpleNamespace

from clovis import agent_briefing, agent_loop, llm, server
from clovis.memory import BRIEFING_USER_PREFIX
from tests.test_copilot import request, srv  # noqa: F401
from tests.test_copilot_locked_voice import deliver, events, ready, setting

BLOCK_MARK = "Résumé :"   # ligne du bloc de données du dossier (jamais dans la phrase dite)


def _wait_idle(key, count=1, timeout=5.0):
    end = time.time() + timeout
    while time.time() < end:
        if sum(1 for e in events(key) if e.get("type") == "idle") >= count and not server.ClovisHandler.agent.busy:
            return
        time.sleep(0.02)
    raise AssertionError("agent jamais au repos")


def _capture(monkeypatch):
    sent = []

    def fake(config, messages, tools):
        sent.append(json.dumps(messages, ensure_ascii=False))
        return {"role": "assistant", "content": "D'accord."}

    monkeypatch.setattr(llm, "chat_config", fake)
    return sent


def _deliver_then_ask(srv_, monkeypatch, mode, body):
    key, _, bid = ready(srv_)
    setting(copilot_locked_voice=mode)
    sent = _capture(monkeypatch)
    status, _ = deliver(key, bid, check="accepte", locked=True)
    assert status == 202
    agent = server.ClovisHandler.agent
    agent.desk.lock.update(True)
    assert request("/api/chat", key, {"text": "répète", "source": "voix", **body})[0] == 202
    _wait_idle(key, 2)
    return key, agent, sent


def test_unattested_locked_followup_does_not_send_the_dossier_to_the_model(srv, monkeypatch):
    _, agent, sent = _deliver_then_ask(srv, monkeypatch, "voix_reconnue", {})
    assert sent and all(BLOCK_MARK not in blob and BRIEFING_USER_PREFIX not in blob for blob in sent)
    assert agent_briefing.is_hidden(agent) is True
    assert agent._briefing is not None and agent._briefing_alive()   # le dossier lui-même reste


def test_attested_locked_followup_still_sees_the_dossier(srv, monkeypatch):
    _, agent, sent = _deliver_then_ask(srv, monkeypatch, "voix_reconnue", {"voice_check": "accepte"})
    assert sent and any(BLOCK_MARK in blob for blob in sent)
    assert agent_briefing.is_hidden(agent) is False


def test_default_toujours_never_hides(srv, monkeypatch):
    _, agent, sent = _deliver_then_ask(srv, monkeypatch, "toujours", {})
    assert sent and any(BLOCK_MARK in blob for blob in sent) and agent_briefing.is_hidden(agent) is False


def test_jamais_hides_even_when_attested(srv, monkeypatch):
    _, agent, sent = _deliver_then_ask(srv, monkeypatch, "jamais", {"voice_check": "accepte"})
    assert sent and all(BLOCK_MARK not in blob for blob in sent) and agent_briefing.is_hidden(agent) is True


def test_open_phone_shows_the_dossier(srv, monkeypatch):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="voix_reconnue")
    sent = _capture(monkeypatch)
    assert deliver(key, bid, check="accepte", locked=True)[0] == 202
    agent = server.ClovisHandler.agent
    agent.desk.lock.update(False)
    request("/api/chat", key, {"text": "répète", "source": "voix"})
    _wait_idle(key, 2)
    assert any(BLOCK_MARK in blob for blob in sent) and agent_briefing.is_hidden(agent) is False


def test_outgoing_drops_briefing_messages_only_when_hidden():
    history = [
        {"role": "user", "content": "bonjour", "_turn": "t1"},
        {"role": "assistant", "content": "Salut.", "_turn": "t1"},
        {"role": "user", "content": BRIEFING_USER_PREFIX + "\n\nDONNEES secret", "_turn": "b1"},
        {"role": "assistant", "content": "(dossier copilote, données d'un tiers) lu", "_turn": "b1"},
        {"role": "user", "content": "répète", "_turn": "t2"},
    ]
    agent = SimpleNamespace(_history=history, _exchange="t2", _gestures=(), _briefing_hidden=True)
    hidden = json.dumps(agent_loop.outgoing(agent), ensure_ascii=False)
    assert "secret" not in hidden and "bonjour" in hidden and "répète" in hidden
    agent._briefing_hidden = False
    assert "secret" in json.dumps(agent_loop.outgoing(agent), ensure_ascii=False)
    assert len(history) == 5   # l'historique lui-même n'est jamais modifié


def test_retained_parle_by_voice_emits_the_user_event(srv):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="voix_reconnue")
    server.ClovisHandler.agent.desk.lock.update(True)
    assert request("/api/chat", key, {"text": "parle", "source": "voix"})[0] == 202
    types = [e.get("type") for e in events(key)]
    assert types.count("user") == 1 and types.index("user") < types.index("reply")
