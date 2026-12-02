"""Écoute muette 1.36 : routes /api/listen/* sur un serveur de test (port libre, modèle simulé)."""
import hashlib
import json
import threading
import urllib.error
import urllib.request
from pathlib import Path

import pytest

from clovis import agent as agent_module
from clovis import attachments, listen, listen_notes, llm, phone, server

QUOTE = "il faut que j'appelle le plombier demain matin"
BODY = "Salut. " + QUOTE + " pour la fuite. " + " ".join("mot%d" % i for i in range(40)) + "."
REPLY = json.dumps({"summary": "Fuite d'eau.", "proposals": [
    {"kind": "note", "title": "Plombier", "items": [], "time": None, "body": "", "why": "Dit par vous.", "quote": QUOTE}]})


class Clock:
    t = 0.0

    def __call__(self):
        return self.t


@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    monkeypatch.setattr(llm, "chat_json_config", lambda cfg, messages, max_tokens=600: REPLY)
    bus, clock = server.EventBus(), Clock()
    server.ClovisHandler.bus = bus
    server.ClovisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.ClovisHandler.copilot = None
    server.ClovisHandler.listen_desk = listen.ListenDesk(
        server.load_config, listen_notes.ListenNotes(tmp_path / listen_notes.FILE_NAME), emit=bus.emit,
        context=lambda: "Repères", clock=clock, run=lambda fn: fn(), wall=lambda: 1.7e9 + clock.t)
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    config = server.load_config()
    config.update({"mute_listen": "on", "keys": {"mistral": "k"}})
    server.save_config(config)
    yield config["pair_key"], clock, tmp_path, bus
    httpd.shutdown()
    httpd.server_close()
    if server.ClovisHandler.listen_desk is not None:
        server.ClovisHandler.listen_desk.close()
    server.ClovisHandler.listen_desk = None


def call(path, key=None, body=None):
    request = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                     data=None if body is None else json.dumps(body).encode(),
                                     method="GET" if body is None else "POST")
    if key:
        request.add_header("X-Clovis-Key", key)
    try:
        with urllib.request.urlopen(request, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


GET_ROUTES = ("/api/listen/state", "/api/listen/result?session=x", "/api/listen/notes")
POST_ROUTES = ("start", "text", "ping", "stop", "abort", "decide", "notes/delete")


def test_every_route_needs_the_key(srv):
    for path in GET_ROUTES:
        assert call(path)[0] == 401 and call(path, "mauvaise")[0] == 401
    for route in POST_ROUTES:
        assert call("/api/listen/" + route, body={})[0] == 401


def test_unknown_route_404_and_missing_desk_503(srv):
    key = srv[0]
    assert call("/api/listen/inconnue", key)[0] == 404 and call("/api/listen/inconnue", key, {})[0] == 404
    server.ClovisHandler.listen_desk = None
    assert call("/api/listen/state", key)[0] == 503 and call("/api/listen/start", key, {})[0] == 503


def test_full_flow_over_http(srv):
    key, clock, tmp, bus = srv
    status, state = call("/api/listen/state", key)
    assert status == 200 and state["enabled"] is True and state["apps"] == [] and state["auto"] is False
    status, started = call("/api/listen/start", key, {})
    session = started["session"]
    assert status == 200 and call("/api/listen/start", key, {})[0] == 409
    body = {"session": session, "seq": 1, "source": "piece", "t_ms": 0, "text": BODY}
    assert call("/api/listen/text", key, body)[0] == 200
    assert call("/api/listen/text", key, {**body, "source": "vous"})[0] == 400
    assert call("/api/listen/text", key, {**body, "source": "appel_mixte", "seq": 2})[0] == 400      # hearing absent
    assert call("/api/listen/ping", key, {"session": session})[0] == 200
    clock.t += 90
    assert call("/api/listen/stop", key, {"session": session}) == (202, {"state": "closing"})
    status, result = call("/api/listen/result?session=%s&wait=1" % session, key)
    assert status == 200 and result["summary"] == "Fuite d'eau." and len(result["proposals"]) == 1
    assert result["code"] == "" and result["message"] == ""
    assert call("/api/listen/decide", key, {"session": session, "index": 0, "accepted": True})[0] == 200
    assert call("/api/listen/decide", key, {"session": session, "index": 0, "accepted": True})[0] == 409
    notes = call("/api/listen/notes", key)[1]["notes"]
    assert [n["title"] for n in notes] == ["Plombier"]
    assert call("/api/listen/notes/delete", key, {"id": notes[0]["id"]})[0] == 200
    assert call("/api/listen/notes", key)[1]["notes"] == []
    assert call("/api/listen/result?session=inconnue", key)[0] == 404
    types = [e for e in bus._events if e["type"] == "listen"]
    assert [e["data"]["state"] for e in types] == ["open", "closing", "done"]
    assert all(set(e["data"]) == {"session", "state", "count"} for e in types)
    assert "plombier" not in json.dumps(bus._events)


TIMER_REPLY = json.dumps({"summary": "Une commande.", "proposals": [
    {"kind": "rappel", "title": "Commande", "items": [], "time": {"in_minutes": 10}, "body": "",
     "why": "Le délai a été annoncé.", "quote": "ce sera prêt dans 10 minutes"}]})


def short_call(key, clock, seconds=18):
    """1.46 : appel court en deux tranches (8 s puis 17 s), arrêt après `seconds`. Rend (séance, résultat)."""
    session = call("/api/listen/start", key, {})[1]["session"]
    base = {"session": session, "source": "appel_mixte", "hearing": "both"}
    assert call("/api/listen/text", key, {**base, "seq": 0, "t_ms": 8000, "text": "Bonjour deux pizzas à emporter"})[0] == 200
    assert call("/api/listen/text", key, {**base, "seq": 1, "t_ms": 17000, "text": "Ok ce sera prêt dans 10 minutes merci"})[0] == 200
    clock.t += seconds
    assert call("/api/listen/stop", key, {"session": session})[0] == 202
    return session, call("/api/listen/result?session=%s&wait=1" % session, key)[1]


def test_short_call_over_http_gives_the_timer_contract_of_1_46(srv, monkeypatch):
    key, clock, _, _ = srv
    monkeypatch.setattr(llm, "chat_json_config", lambda cfg, messages, max_tokens=600: TIMER_REPLY)
    session, result = short_call(key, clock)                              # 18 s : analysé depuis la 1.46
    assert result["code"] == "" and [p["time"] for p in result["proposals"]] == [{"in_minutes": 10}]
    clock.t += 120                                                        # accepté 121 s après le début de la tranche
    assert call("/api/listen/decide", key, {"session": session, "index": 0, "accepted": True}) == (
        200, {"action": {"type": "timer", "minutes": 8, "seconds": 479, "label": "Commande"}})
    session, _ = short_call(key, clock)
    clock.t += 600
    assert call("/api/listen/decide", key, {"session": session, "index": 0, "accepted": True}) == (
        200, {"done": True, "notice": "Délai déjà passé."})
    assert call("/api/listen/decide", key, {"session": session, "index": 0, "accepted": True})[0] == 409


def test_empty_results_over_http_carry_a_code_and_a_plain_message(srv, monkeypatch):
    key, clock, _, _ = srv
    _, result = short_call(key, clock, seconds=9)                         # sous 10 s : pas d'analyse
    assert (result["code"], result["message"], result["proposals"]) == ("trop_court", "Appel trop court : rien à proposer.", [])
    monkeypatch.setattr(llm, "chat_json_config", lambda cfg, messages, max_tokens=600: '{"summary": "Une commande.", "proposals": []}')
    _, result = short_call(key, clock)
    assert (result["code"], result["message"], result["summary"]) == ("rien", "Rien à proposer.", "Une commande.")


def test_listen_never_touches_journal_memory_or_people_files(srv):
    key, clock, tmp, _ = srv
    (tmp / "journal").mkdir()
    (tmp / "journal" / "2026-11-19.jsonl").write_text('{"k":"demande"}\n', encoding="utf-8")
    (tmp / "memory.json").write_text('{"topics": []}', encoding="utf-8")
    (tmp / "people.json").write_text('{"people": {}}', encoding="utf-8")

    def snapshot():
        return {str(p.relative_to(tmp)): hashlib.sha256(p.read_bytes()).hexdigest()
                for p in sorted(tmp.rglob("*")) if p.is_file() and p.name not in ("config.json", listen_notes.FILE_NAME)}

    before = snapshot()
    session = call("/api/listen/start", key, {})[1]["session"]
    call("/api/listen/text", key, {"session": session, "seq": 1, "source": "piece", "t_ms": 0, "text": BODY})
    clock.t += 90
    call("/api/listen/stop", key, {"session": session})
    call("/api/listen/decide", key, {"session": session, "index": 0, "accepted": True})
    assert snapshot() == before


def test_server_imports_no_guichet_module():
    text = Path(server.__file__).read_text(encoding="utf-8")
    assert "guichet" not in text


def test_get_notes_with_session_filters(srv):
    """1.72 D1-a : `?session=` ne rend que les entrées de cette séance, avec `keep` ; clé exigée ; filtre vide ou faux : 400."""
    key, clock, tmp, bus = srv
    session = call("/api/listen/start", key, {})[1]["session"]
    assert call("/api/listen/text", key, {"session": session, "seq": 1, "source": "piece", "t_ms": 0, "text": BODY})[0] == 200
    clock.t += 90
    assert call("/api/listen/stop", key, {"session": session})[0] == 202
    assert call("/api/listen/result?session=%s&wait=1" % session, key)[0] == 200
    assert call("/api/listen/decide", key, {"session": session, "index": 0, "accepted": True})[0] == 200
    path = "/api/listen/notes?session=" + session
    assert call(path)[0] == 401 and call(path, "mauvaise")[0] == 401
    status, answer = call(path, key)
    assert status == 200 and answer["keep"] == "acceptees"
    assert [(n["title"], n["session"]) for n in answer["notes"]] == [("Plombier", session)]
    assert call("/api/listen/notes?session=0123456789abcdef", key) == (200, {"notes": [], "keep": "acceptees"})
    for bad in ("", "x/y", "0123456789ABCDEF"):
        assert call("/api/listen/notes?session=" + bad, key) == (400, {"error": "session invalide"})
    assert [n["title"] for n in call("/api/listen/notes", key)[1]["notes"]] == ["Plombier"]
