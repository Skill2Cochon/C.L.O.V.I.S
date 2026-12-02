"""Aiguillage de phone.py par le réglage `phone_backend` (lot 3, sous-lot L1 ; spec §5).

`termux` (défaut, absent ou invalide) : rien ne change. `app` : route présente dans le dernier hello valable -> pont ;
route absente -> ancien chemin ; pont injoignable : lectures -> ancien chemin (journalisé une fois), écritures déjà
vues -> PhoneError sans repli ; erreur du pont -> PhoneError telle quelle, sans repli. Noms et textes inventés.
"""
import json
import logging
import threading
import urllib.error
import urllib.request

import pytest

from jarvis import agent as agent_module
from jarvis import phone, phone_bridge, policy, server


@pytest.fixture(autouse=True)
def termux_again(monkeypatch, tmp_path):
    """Chaque test repart de `termux` et d'un pont sans état ; le réglage global est rendu tel quel à la fin."""
    monkeypatch.setattr(phone, "_backend", policy.PHONE_TERMUX)
    monkeypatch.setattr(phone_bridge, "CONFIG_DIR", tmp_path / "pont")
    phone_bridge.reset()
    yield
    phone_bridge.reset()


class Legacy:
    """Ancien chemin (Termux) simulé au niveau de `phone._termux` : ce que les tests existants remplacent déjà."""

    def __init__(self) -> None:
        self.calls: list[tuple] = []

    def __call__(self, command, *args, stdin=None):
        self.calls.append((command, *args))
        if command == "termux-battery-status":
            return '{"percentage": 41}'
        if command in ("termux-notification-list", "termux-contact-list", "termux-call-log", "termux-sms-list"):
            return "[]"
        return ""


class StubBridge:
    """Doublure de phone_bridge : `routes` du hello (None = hello en échec), `fail` (exception levée par invoke)."""

    def __init__(self, routes=None, seen=(), fail=None, result=None) -> None:
        self.routes = routes
        self.seen_routes = set(seen) | set(routes or ())
        self.fail = fail
        self.result = result
        self.hellos: list[bool] = []
        self.invoked: list[tuple] = []
        self.forgotten = 0

    def hello(self, fresh):
        self.hellos.append(fresh)
        if self.routes is None:
            return None
        return phone_bridge.Hello(routes=frozenset(self.routes), app="essai", a11y=False, listener=True,
                                  permissions={})

    def seen(self, path):
        return path in self.seen_routes

    def invoke(self, name, *args):
        self.invoked.append((name, *args))
        if self.fail is not None:
            raise self.fail
        return self.result

    def forget(self):
        self.forgotten += 1


@pytest.fixture
def legacy(monkeypatch):
    fake = Legacy()
    monkeypatch.setattr(phone, "_termux", fake)
    return fake


def use(monkeypatch, stub: StubBridge) -> StubBridge:
    for name in ("hello", "seen", "invoke", "forget"):
        monkeypatch.setattr(phone_bridge, name, getattr(stub, name))
    return stub


def app_mode():
    phone.set_backend({"phone_backend": "app"})


# ---------------------------------------------------------------- réglage

def test_default_backend_is_app_and_invalid_values_give_it():
    """1.66 : le pont de l'app est le moteur par défaut ; `termux` reste un choix explicite."""
    assert policy.setting({}, "phone_backend") == "app"
    for value in (None, "", "APP", " app", 1, True, ["app"], "portal"):
        assert phone.set_backend({"phone_backend": value}) == "app"
    assert phone.set_backend({"phone_backend": "termux"}) == "termux" and phone.backend() == "termux"
    assert phone.set_backend("pas un dict") == "app"
    assert policy.SETTINGS["phone_backend"].values == ("termux", "app")


def test_termux_mode_never_touches_the_bridge(monkeypatch, legacy):
    stub = use(monkeypatch, StubBridge(routes=phone_bridge.ROUTES and [r.path for r in phone_bridge.ROUTES.values()]))
    phone.battery()
    phone.notifications()
    phone.contacts()
    phone.call_log(5)
    phone.sms_list(7)
    phone.send_sms("0470000000", "Bonjour Zorba")
    phone.call("0470000000")
    phone.set_volume("music", 3)
    phone.torch(True)
    phone.set_clipboard("texte inventé")
    phone.set_wallpaper("https://exemple.invalid/fond.png", lockscreen=True)
    assert stub.hellos == [] and stub.invoked == []
    assert legacy.calls == [
        ("termux-battery-status",), ("termux-notification-list",), ("termux-contact-list",),
        ("termux-call-log", "-l", "5"), ("termux-sms-list", "-l", "7", "-t", "all"),
        ("termux-sms-send", "-n", "0470000000", "Bonjour Zorba"), ("termux-telephony-call", "0470000000"),
        ("termux-volume", "music", "3"), ("termux-torch", "on"), ("termux-clipboard-set",),
        ("termux-wallpaper", "-u", "https://exemple.invalid/fond.png", "-l"),
    ]


def test_public_signatures_are_unchanged():
    import inspect
    expected = {
        "notifications": "()", "contacts": "()", "call_log": "(limit: int = 30)", "sms_list": "(limit: int = 50)",
        "call": "(number: str)", "send_sms": "(number: str, text: str)",
        "set_wallpaper": "(source: str, lockscreen: bool = False)", "battery": "()",
        "set_volume": "(stream: str, level: int)", "torch": "(on: bool)", "set_clipboard": "(text: str)",
        "read_screen": "(token: str)", "tap": "(token: str, x: int, y: int)",
        "screenshot": "(token: str)", "portal_alive": "(token: str)",
    }
    for name, params in expected.items():
        assert str(inspect.signature(getattr(phone, name))).split(" ->")[0] == params, name


# ---------------------------------------------------------------- mode app : route présente / absente

def test_route_in_the_hello_goes_to_the_bridge(monkeypatch, legacy):
    app_mode()
    stub = use(monkeypatch, StubBridge(routes=["/v1/battery", "/v1/sms", "/v1/volume"], result={"percentage": 88}))
    assert phone.battery() == {"percentage": 88}
    phone.set_volume("ring", 2)
    stub.result = []
    assert phone.sms_list(12) == []
    assert stub.invoked == [("battery",), ("set_volume", "ring", 2), ("sms_list", 12)]
    assert stub.hellos == [False, True, False]   # GET : cache permis ; POST : hello neuf
    assert legacy.calls == []


def test_route_absent_from_a_valid_hello_takes_the_old_path(monkeypatch, legacy):
    app_mode()
    stub = use(monkeypatch, StubBridge(routes=["/v1/battery"]))
    phone.contacts()
    phone.send_sms("0470000000", "Bonjour Zorba")
    phone.call("0470000000")              # L5 : pas encore une route du pont en L1
    assert stub.invoked == []
    assert legacy.calls == [("termux-contact-list",), ("termux-sms-send", "-n", "0470000000", "Bonjour Zorba"),
                            ("termux-telephony-call", "0470000000")]


def test_screen_functions_stay_on_the_portal_when_the_hello_lacks_them(monkeypatch):
    # L5 : l'écran passe au pont seulement si le hello annonce la route ; sinon Portal, comme en L1.
    app_mode()
    stub = use(monkeypatch, StubBridge(routes=["/v1/battery", "/v1/hello"]))
    portal_calls = []
    monkeypatch.setattr(phone, "_portal", lambda token, path, params=None, post=False: portal_calls.append(path) or {})
    phone.read_screen("jeton-inventé")
    phone.tap("jeton-inventé", 1, 2)
    assert portal_calls == ["/state", "/tap"] and stub.invoked == [] and stub.hellos == [False, True]


def test_screen_functions_go_to_the_bridge_when_the_hello_has_them(monkeypatch):
    app_mode()
    stub = use(monkeypatch, StubBridge(routes=["/v1/state", "/v1/tap", "/v1/hello"],
                                       result={"a11y_tree": [], "phone_state": {"packageName": "app.essai"}}))
    portal_calls = []
    monkeypatch.setattr(phone, "_portal", lambda token, path, params=None, post=False: portal_calls.append(path) or {})
    assert phone.read_screen("jeton-inventé").package == "app.essai"
    phone.tap("jeton-inventé", 1, 2)
    assert portal_calls == [] and stub.invoked == [("read_screen",), ("tap", 1, 2)]   # jamais le jeton au pont


# ---------------------------------------------------------------- pont injoignable ou preuve fausse

def test_reads_fall_back_when_the_hello_fails_and_it_is_logged_once(monkeypatch, legacy, caplog):
    app_mode()
    caplog.set_level(logging.INFO, logger="jarvis.phone")
    use(monkeypatch, StubBridge(routes=None, seen=["/v1/notifications", "/v1/battery"]))
    for _ in range(3):
        phone.notifications()
    assert phone.battery() == {"percentage": 41}
    assert legacy.calls == [("termux-notification-list",)] * 3 + [("termux-battery-status",)]
    assert sum("ancien chemin" in record.getMessage() for record in caplog.records) == 1


def test_reads_fall_back_when_the_call_itself_fails(monkeypatch, legacy):
    app_mode()
    stub = use(monkeypatch, StubBridge(routes=["/v1/call-log"],
                                       fail=phone_bridge.BridgeUnreachable("Le pont de Jarvis ne répond pas.")))
    assert phone.call_log(9) == []
    assert stub.forgotten == 1 and legacy.calls == [("termux-call-log", "-l", "9")]


def test_writes_already_seen_never_fall_back(monkeypatch, legacy):
    app_mode()
    use(monkeypatch, StubBridge(routes=None, seen=["/v1/sms/send", "/v1/torch"]))
    with pytest.raises(phone.PhoneError, match="Le pont de Jarvis ne répond pas"):
        phone.send_sms("0470000000", "Bonjour Zorba")
    with pytest.raises(phone.PhoneError, match="Le pont de Jarvis ne répond pas"):
        phone.torch(False)
    assert legacy.calls == []


def test_write_failing_after_a_good_hello_never_falls_back(monkeypatch, legacy):
    app_mode()
    stub = use(monkeypatch, StubBridge(routes=["/v1/sms/send"],
                                       fail=phone_bridge.BridgeUnreachable("Le pont de Jarvis ne répond pas.")))
    with pytest.raises(phone.PhoneError, match="Le pont de Jarvis ne répond pas"):
        phone.send_sms("0470000000", "Bonjour Zorba")
    assert legacy.calls == [] and stub.invoked == [("send_sms", "0470000000", "Bonjour Zorba")]


def test_writes_never_seen_take_the_old_path_when_the_bridge_is_down(monkeypatch, legacy):
    app_mode()
    use(monkeypatch, StubBridge(routes=None, seen=["/v1/battery"]))
    phone.set_clipboard("texte inventé")
    assert legacy.calls == [("termux-clipboard-set",)]


@pytest.mark.parametrize("name,args", [("contacts", ()), ("send_sms", ("0470000000", "Bonjour Zorba")),
                                       ("set_wallpaper", ("/sdcard/fond.png",))])
def test_bridge_errors_are_raised_as_is_without_fallback(monkeypatch, legacy, name, args):
    app_mode()
    error = phone_bridge.BridgeError("Permission manquante pour Jarvis : Contacts. Ouvrez Jarvis, Réglages, "
                                     "Autorisations.", 403, "permission")
    use(monkeypatch, StubBridge(routes=[route.path for route in phone_bridge.ROUTES.values()], fail=error))
    with pytest.raises(phone.PhoneError) as caught:
        getattr(phone, name)(*args)
    assert caught.value is error and legacy.calls == []


# ---------------------------------------------------------------- serveur : réglage relu à chaque requête

@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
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


def call(path, key, body=None):
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                 data=None if body is None else json.dumps(body).encode(),
                                 method="GET" if body is None else "POST")
    req.add_header("X-Jarvis-Key", key)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


def test_phone_backend_is_a_server_setting_read_at_each_request(srv):
    status, body = call("/api/settings", srv)
    assert status == 200 and body["settings"]["phone_backend"] == "app"
    assert body["schema"]["phone_backend"] == {"type": "enum", "values": ["termux", "app"], "default": "app"}
    assert call("/api/events?since=0&wait=0", srv)[1]["phone_backend"] == "app"
    assert call("/api/config", srv, {"phone_backend": "portal"})[0] == 400
    status, body = call("/api/config", srv, {"phone_backend": "app"})
    assert status == 200 and body["settings"]["phone_backend"] == "app"
    assert call("/api/events?since=0&wait=0", srv)[1]["phone_backend"] == "app" and phone.backend() == "app"
    server.save_config({**server.load_config(), "phone_backend": "termux"})   # changé hors de la page
    call("/api/settings", srv)
    assert phone.backend() == "termux"


def test_watcher_reads_the_backend_without_writing_the_config(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    server.sync_phone_backend()
    assert phone.backend() == "app" and not (tmp_path / "config.json").exists()
    (tmp_path / "config.json").write_text('{"phone_backend": "termux"}', encoding="utf-8")
    seen = []
    monkeypatch.setattr(phone, "notifications", lambda: seen.append(phone.backend()) or [])
    server.NotificationWatcher(server.EventBus(), None)._poll()
    assert seen == ["termux"]


def test_the_model_cannot_change_the_phone_backend():
    names = json.dumps(agent_module.TOOLS) if hasattr(agent_module, "TOOLS") else ""
    assert "phone_backend" not in names


def test_a_screen_read_is_marked_legacy_only_when_it_did_not_come_from_the_bridge(monkeypatch):
    """Relecture 22/11 : seul un écran rendu par le pont prouve le déverrouillage."""
    monkeypatch.setattr(phone, "_portal", lambda token, path, params=None, post=False: {
        "a11y_tree": [], "phone_state": {"packageName": "app.essai"}})
    assert phone.read_screen("jeton-inventé").legacy is True          # termux : ancien chemin
    app_mode()
    use(monkeypatch, StubBridge(routes=None))                          # pont injoignable : repli
    assert phone.read_screen("jeton-inventé").legacy is True
    use(monkeypatch, StubBridge(routes=["/v1/state", "/v1/hello"],
                                result={"a11y_tree": [], "phone_state": {"packageName": "app.essai"}}))
    assert phone.read_screen("jeton-inventé").legacy is False
