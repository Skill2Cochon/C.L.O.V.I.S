"""1.69 lot 2 : lignes « Jarvis a agi de lui-même » dans le fil (own_line, POST /api/said, publicités Gmail rangées)."""
import logging
from types import SimpleNamespace

import pytest

from jarvis import copilot_rules, own_line, server
from tests import notif_harness as nh
from tests.test_routes_google_wiring import fake_hub

GM = copilot_rules.GMAIL


@pytest.fixture
def h(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    harness.copilot.cached_names = lambda: frozenset({"paul"})
    yield harness
    harness.close()


def test_payload_is_quiet_own_and_expects_no_answer():
    data = own_line.payload("Annulé.")
    assert data == {"text": "Annulé.", "expects_answer": False, "quiet": True, "own": True}
    assert "idle" not in data


def test_sources_are_the_copilot_question_and_the_actions_the_app_launched():
    assert own_line.SOURCES == ("copilot_question", "listen_auto")


def test_check_accepts_a_valid_body():
    assert own_line.check({"source": "copilot_question", "text": "Êtes-vous présent ?"}) == (
        "Êtes-vous présent ?", "copilot_question")


@pytest.mark.parametrize("body", [
    {"source": "inconnue", "text": "x"},
    {"text": "x"},
    {"source": "copilot_question", "text": ""},
    {"source": "copilot_question", "text": "   "},
    {"source": "copilot_question", "text": 12},
    {"source": "copilot_question", "text": "a" * 201},
    {"source": "copilot_question", "text": "deux\nlignes"},
])
def test_check_refuses_invalid_bodies(body):
    assert isinstance(own_line.check(body), str)


def test_check_accepts_the_line_of_an_action_launched_by_the_app():
    assert own_line.check({"source": "listen_auto", "text": "Minuteur de 10 minutes lancé."}) == (
        "Minuteur de 10 minutes lancé.", "listen_auto")


def test_check_accepts_exactly_the_maximum():
    assert own_line.check({"source": "copilot_question", "text": "a" * 200}) == ("a" * 200, "copilot_question")


def test_emit_sends_one_reply_event():
    seen = []
    own_line.emit(lambda kind, data: seen.append((kind, data)), "Bonjour.")
    assert seen == [("reply", own_line.payload("Bonjour."))]


def test_said_needs_the_pairing_key(h):
    assert h.call("/api/said", {"source": "copilot_question", "text": "x"}, key=None)[0] == 401


def test_said_refuses_an_invalid_body(h):
    before = h.bus.last_id
    assert h.call("/api/said", {"source": "nope", "text": "x"})[0] == 400
    assert h.call("/api/said", {"source": "copilot_question", "text": ""})[0] == 400
    assert h.bus.last_id == before


def test_said_emits_one_own_reply_and_no_idle(h, caplog):
    before = h.bus.last_id
    with caplog.at_level(logging.INFO):
        status, _ = h.call("/api/said", {"source": "copilot_question", "text": "Secret phrase unique ?"})
    assert status == 202
    events = h.bus.since(before, 0)
    assert [e["type"] for e in events] == ["reply"]
    assert events[0]["data"] == own_line.payload("Secret phrase unique ?")
    assert "Secret phrase unique" not in caplog.text
    assert "copilot_question" in caplog.text and "22 caractères" in caplog.text


def sync_ads(h, ads):
    mail = SimpleNamespace(sync=lambda auth, known, doubt: SimpleNamespace(
        personal=(), notices=(), ads=ads, to_model=0, error=""))
    lines = []
    hub = fake_hub(h, connected=True, mail=mail)
    hub._own_line = lines.append
    h.call("/api/config", {"notif_levels": {GM: "inform"}})
    hub._sync_once()
    return lines


def test_no_ads_writes_nothing(h):
    assert sync_ads(h, 0) == []


def test_one_ad_has_its_singular_line(h):
    assert sync_ads(h, 1) == ["Une publicité rangée hors de la boîte de réception."]


def test_several_ads_are_counted(h):
    assert sync_ads(h, 3) == ["3 publicités rangées hors de la boîte de réception."]


def test_hub_without_own_line_still_syncs(h):
    mail = SimpleNamespace(sync=lambda auth, known, doubt: SimpleNamespace(
        personal=(), notices=(), ads=2, to_model=0, error=""))
    hub = fake_hub(h, connected=True, mail=mail)
    hub._sync_once()


def test_an_erroring_sync_writes_no_line(h):
    mail = SimpleNamespace(sync=lambda auth, known, doubt: SimpleNamespace(
        personal=(), notices=(), ads=4, to_model=0, error="x"))
    lines = []
    hub = fake_hub(h, connected=True, mail=mail)
    hub._own_line = lines.append
    hub._sync_once()
    assert lines == []


def test_server_wires_the_hub_to_the_bus():
    import inspect
    source = inspect.getsource(server.wire_notifications)
    assert "own_line=" in source and "own_line.emit(bus.emit" in source
