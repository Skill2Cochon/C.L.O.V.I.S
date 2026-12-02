"""1.53 : routes /api/routines (clé exigée, codes, liste fermée d'actions)."""
from __future__ import annotations

import json
import threading
import urllib.error
import urllib.request

import pytest

from clovis import agent as agent_module, attachments, phone, routines, server


@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    bus = server.EventBus()
    server.ClovisHandler.bus = bus
    server.ClovisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.ClovisHandler.copilot = None
    server.ClovisHandler.routine_desk = routines.RoutineDesk(tmp_path / "routines.json", server.load_config)
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"]
    httpd.shutdown()
    httpd.server_close()
    server.ClovisHandler.routine_desk = None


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


def test_every_route_needs_the_key(srv):
    for path in ("/api/routines", "/api/routines/get?id=r1"):
        assert call(path)[0] == 401 and call(path, "mauvaise")[0] == 401
    for route in ("save", "toggle", "delete", "reset", "signal"):
        assert call("/api/routines/" + route, body={})[0] == 401
        assert call("/api/routines/" + route, "mauvaise", body={})[0] == 401


def test_list_get_toggle(srv):
    status, body = call("/api/routines", srv)
    assert status == 200 and [r["id"] for r in body["routines"]] == ["r1", "r2", "r3"]
    assert "agenda_jour" in body["actions_permises"] and "sms" not in body["actions_permises"] and body["rev"] >= 1
    assert call("/api/routines/get?id=r2", srv)[1]["routine"]["nom"] == "bonne nuit"
    assert call("/api/routines/get?id=r9", srv)[0] == 404
    assert call("/api/routines/toggle", srv, {"id": "r2", "actif": True})[0] == 200
    assert call("/api/routines/get?id=r2", srv)[1]["routine"]["actif"] is True
    assert call("/api/routines/toggle", srv, {"id": "r2", "actif": "oui"})[0] == 400
    assert call("/api/routines/toggle", srv, {"id": "r9", "actif": True})[0] == 404


def test_save_inside_and_outside_the_closed_list(srv):
    r3 = call("/api/routines/get?id=r3", srv)[1]["routine"]
    r3["actions"] = [{"type": "agenda_jour"}, {"type": "musique", "geste": "pause"}]
    assert call("/api/routines/save", srv, {"routine": r3})[0] == 200
    r3["actions"] = [{"type": "send_sms"}]
    status, body = call("/api/routines/save", srv, {"routine": r3})
    assert status == 400 and body["champ"] == "actions[0]"
    assert call("/api/routines/save", srv, {"routine": "n'importe quoi"})[0] == 400
    assert call("/api/routines/get?id=r3", srv)[1]["routine"]["actions"][1]["geste"] == "pause"


def test_delete_and_reset(srv):
    assert call("/api/routines/delete", srv, {"id": "r1"}) == (409, {"error": "livree"})
    assert call("/api/routines/reset", srv, {})[0] == 200
    assert call("/api/routines/zzz", srv, {})[0] == 404


def test_without_a_desk_503(srv):
    server.ClovisHandler.routine_desk = None
    assert call("/api/routines", srv)[0] == 503


def test_signal_route_codes(srv):
    good = {"type": "chargeur", "etat": "branche"}
    status, body = call("/api/routines/signal", srv, good)
    assert status == 202 and body["raison"] == "eteint" and body["pris"] is False and body["jour_fait"] is True
    assert call("/api/config", srv, {"routines_events": "on"})[0] == 200
    status, body = call("/api/routines/signal", srv, good)
    assert status == 202 and body["raison"] == "aucune" and body["id"] == ""
    status, body = call("/api/routines/signal", srv, {"type": "chargeur", "etat": "branche", "titre": "x"})
    assert status == 400 and "champ" in body
    assert call("/api/routines/signal", srv, {"type": "audio", "etat": "connecte", "genre": "enceinte"})[0] == 400


def test_signal_without_a_desk_503(srv):
    server.ClovisHandler.routine_desk = None
    assert call("/api/routines/signal", srv, {"type": "chargeur", "etat": "branche"})[0] == 503
