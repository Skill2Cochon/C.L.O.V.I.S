"""22/11 : une ligne de journal par demande reçue (POST /api/chat) : source, nombre de caractères, tour. Jamais le texte."""
import logging

from tests.test_clovis import FakePhone, make_screen, request, running_server, scripted_llm, wait_for  # noqa: F401

SECRET = "Rendez-vous au kiosque Zorblax demain"


def lines(caplog):
    return [r.getMessage() for r in caplog.records if r.name == "clovis.server" and r.getMessage().startswith("demande")]


def test_each_chat_post_logs_one_line_without_the_text(running_server, monkeypatch, caplog):
    FakePhone(monkeypatch, [make_screen()])
    scripted_llm(monkeypatch, [{"role": "assistant", "content": "Lu."}])
    caplog.set_level(logging.INFO)
    assert request("/api/chat", key=running_server, body={"text": SECRET, "source": "voix"})[0] == 202
    found = lines(caplog)
    assert len(found) == 1
    assert "voix" in found[0] and str(len(SECRET)) in found[0] and "tour" in found[0]
    assert "Zorblax" not in caplog.text and SECRET not in caplog.text


def test_a_refused_post_logs_nothing(running_server, caplog):
    caplog.set_level(logging.INFO)
    assert request("/api/chat", key=running_server, body={"text": ""})[0] == 400
    assert lines(caplog) == []
