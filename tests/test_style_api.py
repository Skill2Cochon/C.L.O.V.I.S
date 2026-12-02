"""1.35 : routes GET /api/style et POST /api/style/examples (D10). Serveur de test sur un port libre."""
import json
import threading
import urllib.error
import urllib.request

import pytest

from clovis import agent as agent_module
from clovis import attachments, phone, server, style, style_store


@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    bus = server.EventBus()
    server.ClovisHandler.bus = bus
    clovis = agent_module.Agent(server.load_config, bus.emit)
    clovis._style = style_store.StyleStore(tmp_path / style.FILE_NAME, server.load_config)
    server.ClovisHandler.agent = clovis
    server.ClovisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"], clovis._style
    httpd.shutdown()
    httpd.server_close()


def call(path, key=None, body=None):
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                 data=None if body is None else json.dumps(body).encode(),
                                 method="GET" if body is None else "POST")
    if key:
        req.add_header("X-Clovis-Key", key)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


def test_both_routes_need_the_key(srv):
    assert call("/api/style")[0] == 401
    assert call("/api/style/examples", body={"register": "ami", "examples": []})[0] == 401
    assert call("/api/style", key="mauvaise")[0] == 401


def test_get_gives_counters_and_manual_examples_only(srv):
    key, store = srv
    store.add("ami", "un SMS lu chez Zorblax", "sms", "pk")
    store.add("ami", "une dictée envoyée", "dicte", "pk")
    store.add("", "sans registre secret", "sms", "pq")
    status, body = call("/api/style", key)
    assert status == 200 and body["mode"] == "exemples" and set(body["counts"]) == set(style.REGISTERS)
    assert body["counts"]["ami"] == {"total": 2, "sms": 1, "dicte": 1, "manuel": 0}
    assert "manual" not in body and body["need"] == 8 and body["unsorted"] == 1
    text = json.dumps(body)
    assert "Zorblax" not in text and "dictée" not in text and "secret" not in text and "pk" not in text


def test_post_replaces_the_manual_examples_of_one_register(srv):
    key, store = srv
    status, body = call("/api/style/examples", key, {"register": "ami", "examples": ["wesh frr t'es où", "ok à ce soir"]})
    assert status == 200 and body["ok"] and (body["kept"], body["rejected"]) == (2, 0)
    assert body["counts"]["ami"]["manuel"] == 2
    assert store.manual()["ami"] == ["wesh frr t'es où", "ok à ce soir"]
    status, body = call("/api/style/examples", key, {"register": "ami", "examples": ["x", "mon mot de passe est zorblax42", "seul"]})
    assert (status, body["kept"], body["rejected"]) == (200, 1, 2)
    assert store.manual()["ami"] == ["seul"]
    assert call("/api/style/examples", key, {"register": "ami", "examples": []})[1]["kept"] == 0
    assert store.manual()["ami"] == []


@pytest.mark.parametrize("body", [
    {"register": "copain", "examples": []}, {"register": "ami"}, {"examples": []}, {"register": "ami", "examples": "x"},
    {"register": "ami", "examples": [1]}, {"register": "ami", "examples": ["ok ça va"] * 21}, {"register": None, "examples": []},
])
def test_post_validation(srv, body):
    key, store = srv
    assert call("/api/style/examples", key, body)[0] == 400 and store.total() == 0


def test_twenty_lines_are_accepted(srv):
    key, store = srv
    status, body = call("/api/style/examples", key, {"register": "pro", "examples": ["exemple pro numéro %d" % i for i in range(20)]})
    assert status == 200 and body["kept"] == 20


def test_post_without_store_is_503(srv):
    key, store = srv
    server.ClovisHandler.agent._style = None
    assert call("/api/style", key)[0] == 503
    assert call("/api/style/examples", key, {"register": "ami", "examples": []})[0] == 503


def test_settings_carry_the_two_new_keys(srv):
    key, _ = srv
    status, body = call("/api/settings", key)
    assert body["settings"]["style_mode"] == "exemples" and body["settings"]["style_ask_register"] == "on"
    assert call("/api/config", key, {"style_mode": "profil"})[1]["settings"]["style_mode"] == "profil"
    assert call("/api/style", key)[1]["mode"] == "profil"
    assert call("/api/config", key, {"style_mode": "partout"})[0] == 400


# ---------------------------------------------------------------- 1.63 : portraits et « Tout oublier »

def test_get_has_the_five_portraits_and_no_internal_counter(srv):
    key, store = srv
    status, data = call("/api/style", key=key)
    assert status == 200 and data["portraits"] == {r: None for r in style.REGISTERS} and data["learn"] == {"at": 0}
    gen = store.begin_learn(5.0)
    store.set_portraits({"ami": {"l": ["Tu écris court."], "n": 9, "at": 7, "how": "modele"}}, gen)
    status, data = call("/api/style", key=key)
    assert data["portraits"]["ami"] == {"lines": ["Tu écris court."], "n": 9, "at": 7, "how": "modele"}
    assert data["portraits"]["pro"] is None and isinstance(data["learn"]["at"], int)
    text = json.dumps(data)
    assert "fresh" not in text and '"gen"' not in text


def test_forget_route(srv):
    key, store = srv
    assert call("/api/style/forget", body={})[0] == 401
    store.add("ami", "salut ça va bien", "sms")
    server.ClovisHandler.agent._style_cache = ("x", "y")
    status, data = call("/api/style/forget", key=key, body={})
    assert status == 200 and data["ok"] is True and store.total() == 0
    assert data["counts"]["ami"]["total"] == 0 and server.ClovisHandler.agent._style_cache is None


def test_forget_without_store_is_503(srv):
    key, _ = srv
    server.ClovisHandler.agent._style = None
    assert call("/api/style/forget", key=key, body={})[0] == 503
