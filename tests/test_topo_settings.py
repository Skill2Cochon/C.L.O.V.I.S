"""1.51 : réglages du topo (`topo_mode`, `topo_quiet_ask`, `topo_vibrate`) : défauts, validation, routes, rien de plus."""
from __future__ import annotations

import json
import threading
import urllib.error
import urllib.request

import pytest

from jarvis import agent as agent_module
from jarvis import attachments, phone, policy, server

KEYS = {"topo_mode": ("on", ("on", "off")), "topo_quiet_ask": ("oui", ("oui", "non")),
        "topo_vibrate": ("demande", ("demande", "joue")),
        "routine_bonjour": ("on", ("on", "off")),
        "topo_locked_voice": ("voix_reconnue", ("voix_reconnue", "jamais", "toujours")),
        "topo_auto": ("off", ("on", "off")),
        "topo_format": ("analyse", ("analyse", "briefing", "critique", "debat")),
        "topo_length": ("defaut", ("court", "defaut", "long"))}


@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    bus = server.EventBus()
    server.JarvisHandler.bus = bus
    server.JarvisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.JarvisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.JarvisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"]
    httpd.shutdown()
    httpd.server_close()


def call(path, key=None, body=None):
    request = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                     data=None if body is None else json.dumps(body).encode(),
                                     method="GET" if body is None else "POST")
    if key:
        request.add_header("X-Jarvis-Key", key)
    try:
        with urllib.request.urlopen(request, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


def test_defaults_are_the_contract_values():
    assert {key: policy.setting({}, key) for key in KEYS} == {key: default for key, (default, _) in KEYS.items()}
    assert policy.settings_view({}).keys() >= set(KEYS)


@pytest.mark.parametrize("key", list(KEYS))
@pytest.mark.parametrize("stored", ["", "ON", " on", 1, True, None, ["on"], "peut-etre"])
def test_an_invalid_stored_value_gives_the_default(key, stored):
    assert policy.setting({key: stored}, key) == KEYS[key][0]


@pytest.mark.parametrize("key", list(KEYS))
def test_schema_lists_the_two_choices(srv, key):
    default, values = KEYS[key]
    assert call("/api/settings", srv)[1]["schema"][key] == {"type": "enum", "values": list(values), "default": default}


@pytest.mark.parametrize("key", list(KEYS))
def test_each_value_round_trips_through_the_config_route(srv, key):
    for value in KEYS[key][1]:
        status, body = call("/api/config", srv, {key: value})
        assert status == 200 and body["settings"][key] == value
        assert call("/api/settings", srv)[1]["settings"][key] == value
        assert server.load_config()[key] == value


@pytest.mark.parametrize("key", list(KEYS))
@pytest.mark.parametrize("bad", ["peut-etre", "", True, 1, None, ["on"], {"a": 1}])
def test_the_config_route_refuses_bad_values_and_names_the_key(srv, key, bad):
    status, body = call("/api/config", srv, {key: bad})
    assert status == 400 and key in body["error"]
    assert key not in server.load_config()


def test_the_settings_routes_need_the_key(srv):
    assert call("/api/settings")[0] == 401 and call("/api/config", None, {"topo_mode": "off"})[0] == 401


def test_a_secret_never_appears_in_the_settings_view(srv):
    assert "token" not in json.dumps(call("/api/settings", srv)[1]).lower()


def test_valeurs_alignees_sur_topo_formats():
    """Les tuples de policy sont écrits en dur (pas d'import circulaire) : ils égalent ceux de topo_formats."""
    from jarvis import topo_formats
    assert policy.SETTINGS["topo_format"].values == topo_formats.FORMATS
    assert policy.SETTINGS["topo_length"].values == topo_formats.LENGTHS
