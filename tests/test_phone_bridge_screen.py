"""Routes d'écran du pont (lot 3, sous-lot L5 ; spec notes internes §3 à §5, fixture section `screen`).

Lecture d'écran, gestes, touches, saisie, apps, liens, appel et capture : pont si la route est dans le dernier hello
valable, sinon Portal ou Termux comme avant. Lectures (écran, apps, capture) : repli possible quand le pont est muet ;
écritures déjà vues dans un hello : jamais de repli ni de rejeu. Le pont rend la forme réelle du Portal : phone.py la
lit à l'identique. Noms et textes inventés.
"""
import base64
import copy
import json
import logging
from pathlib import Path

import pytest

from clovis import agent_reply, phone, phone_bridge, policy, server
from test_phone_bridge import CONTRACT, PNG, SECRET, FakeBridge, ok, write_secret

SCREEN_ROUTES = ("/v1/state", "/v1/tap", "/v1/swipe", "/v1/text", "/v1/global", "/v1/key", "/v1/packages",
                 "/v1/app", "/v1/link", "/v1/call", "/v1/screenshot")
WRITES = {"tap": ("/v1/tap", ("jeton", 10, 20)), "type_text": ("/v1/text", ("jeton", "Bonjour Zorba", True)),
          "open_app": ("/v1/app", ("jeton", "app.essai")), "open_link": ("/v1/link", ("jeton", "geo:0,0")),
          "call": ("/v1/call", ("0470000000",))}
SAMPLE = CONTRACT["screen"]["sample_state"]


@pytest.fixture
def bridge(monkeypatch, tmp_path):
    fake = FakeBridge()
    fake.routes = fake.routes + list(SCREEN_ROUTES)
    monkeypatch.setattr(phone_bridge, "BRIDGE_URL", fake.url)
    monkeypatch.setattr(phone_bridge, "CONFIG_DIR", tmp_path)
    phone_bridge.reset()
    monkeypatch.setattr(phone, "_backend", policy.PHONE_TERMUX)
    write_secret(tmp_path, SECRET)
    yield fake
    fake.close()
    phone_bridge.reset()
    phone.set_backend({})


class Portal:
    """Ancien chemin de l'écran simulé au niveau de `phone._portal` (ce que les tests existants remplacent)."""

    def __init__(self, answers=None) -> None:
        self.calls: list[tuple] = []
        self.answers = answers or {}

    def __call__(self, token, path, params=None, post=False):
        self.calls.append((path, params))
        return copy.deepcopy(self.answers.get(path, {}))


@pytest.fixture
def portal(monkeypatch):
    fake = Portal({"/state": SAMPLE, "/packages": CONTRACT["screen"]["sample_packages"],
                   "/screenshot": {"result": base64.b64encode(PNG).decode("ascii")}})
    monkeypatch.setattr(phone, "_portal", fake)
    return fake


@pytest.fixture
def termux(monkeypatch):
    calls = []
    monkeypatch.setattr(phone, "_termux", lambda command, *args, stdin=None: calls.append((command, *args)) or "")
    return calls


def app_mode():
    phone.set_backend({"phone_backend": "app"})


def elements(screen: phone.Screen) -> list:
    return [[e.index, e.kind, e.label, list(e.center)] for e in screen.elements]


# ---------------------------------------------------------------- contrat (fixture)

def test_fixture_screen_shape_is_the_real_portal_one():
    screen = CONTRACT["screen"]
    assert set(screen["phone_state"]) == {"activityName", "currentApp", "focusedElement", "isEditable",
                                          "keyboardVisible", "packageName"}
    assert {"bounds", "children", "className", "index", "resourceId", "text"} <= set(screen["node"])
    routes = {route["name"]: route for route in CONTRACT["routes"]}
    assert set(routes["list_apps"]["result"][0]) == {"isSystemApp", "label", "packageName", "versionCode",
                                                     "versionName"}
    assert set(routes["read_screen"]["result"]) == {"a11y_tree", "phone_state", "device_context"}
    assert "optionnelle" in routes["read_screen"]["result"]["device_context"]
    assert set(SAMPLE["phone_state"]) == set(screen["phone_state"])
    assert set(screen["sample_packages"][0]) == set(routes["list_apps"]["result"][0])


def test_every_screen_route_of_the_contract_is_wired():
    routes = {route["name"]: route for route in CONTRACT["routes"] if route["sublot"] == "L5"}
    assert {route["path"] for route in routes.values()} == set(SCREEN_ROUTES)
    for name, route in routes.items():
        wired = phone_bridge.ROUTES[name]
        assert (wired.method, wired.path, wired.write) == (route["method"], route["path"], route["method"] == "POST")
    assert phone_bridge.ROUTES["screenshot"].timeout_s == phone_bridge.LONG_TIMEOUT_S


def test_sample_state_reads_as_the_sample_elements():
    screen = phone.screen_of(copy.deepcopy(SAMPLE))
    assert elements(screen) == CONTRACT["screen"]["sample_elements"]
    assert (screen.package, screen.activity, screen.width, screen.height) == ("app.essai", "app.essai.Principale",
                                                                             1280, 2856)


# ---------------------------------------------------------------- lecture d'écran : même Screen par les deux chemins

def test_read_screen_by_the_bridge_equals_the_portal_reading(bridge, portal):
    by_portal = phone.read_screen("jeton")
    bridge.answers["/v1/state"] = ok(copy.deepcopy(SAMPLE))
    app_mode()
    by_bridge = phone.read_screen("")
    assert by_bridge == by_portal and portal.calls == [("/state", None)]
    assert bridge.count("/v1/state") == 1 and bridge.seen[-1] == ("GET", "/v1/state")


def test_bridge_state_without_device_context_takes_the_default_size(bridge):
    state = {key: value for key, value in copy.deepcopy(SAMPLE).items() if key != "device_context"}
    state["phone_state"]["activityName"] = ""
    bridge.answers["/v1/state"] = ok(state)
    app_mode()
    screen = phone.read_screen("")
    assert (screen.width, screen.height) == tuple(CONTRACT["screen"]["default_size"].values())
    assert screen.activity == "Essai"   # currentApp quand activityName est vide, comme pour le Portal


def test_password_node_is_never_labelled_by_its_text(bridge):
    state = copy.deepcopy(SAMPLE)
    state["a11y_tree"][0]["children"].append({"bounds": "0, 0, 10, 10", "className": "android.widget.EditText",
                                              "index": 5, "resourceId": "", "text": "secret-invente",
                                              "password": True, "children": []})
    bridge.answers["/v1/state"] = ok(state)
    app_mode()
    labels = [element.label for element in phone.read_screen("").elements]
    assert "secret-invente" not in labels


def test_unreadable_bridge_state_is_an_error(bridge):
    bridge.answers["/v1/state"] = ok(["pas un objet"])
    app_mode()
    with pytest.raises(phone.PhoneError, match="état de l'écran"):
        phone.read_screen("")


# ---------------------------------------------------------------- corps envoyés au pont

def test_screen_writes_send_the_contract_bodies(bridge):
    app_mode()
    screen = phone.Screen("app.essai", "", (), 1000, 2000)
    phone.tap("", 12, 34)
    phone.swipe("", screen, "up")
    phone.type_text("", "Bonjour Zorba é", False)
    phone.type_text("", "Re", True)
    phone.press("", "back")
    phone.press("", "notifications")
    phone.press("", "enter")
    phone.press("", "tab")
    phone.open_app("", "app.essai")
    phone.open_link("", "geo:0,0?q=gare")
    phone.call("0470 00 00 00")
    assert bridge.refused == []
    assert bridge.bodies == [
        {"x": 12, "y": 34},
        {"startX": 500, "startY": 1440, "endX": 500, "endY": 560, "duration": 300},
        {"text": "Bonjour Zorba é", "clear": False}, {"text": "Re", "clear": True},
        {"action": 1}, {"action": 4}, {"key": "enter"}, {"key": "tab"},
        {"package": "app.essai"}, {"link": "geo:0,0?q=gare"}, {"number": "0470 00 00 00"},
    ]
    posts = [path for method, path in bridge.seen if method == "POST"]
    assert posts == ["/v1/tap", "/v1/swipe", "/v1/text", "/v1/text", "/v1/global", "/v1/global", "/v1/key",
                     "/v1/key", "/v1/app", "/v1/link", "/v1/call"]
    assert bridge.count("/v1/hello") == len(posts)   # chaque POST : hello neuf, jamais le cache


def test_unknown_key_and_direction_never_reach_the_bridge(bridge):
    app_mode()
    with pytest.raises(phone.PhoneError, match="Touche inconnue"):
        phone.press("", "volume")
    with pytest.raises(phone.PhoneError, match="Direction inconnue"):
        phone.swipe("", phone.Screen("", "", (), 100, 100), "diagonale")
    assert bridge.seen == []


def test_text_too_long_is_refused_before_sending(bridge):
    app_mode()
    with pytest.raises(phone.PhoneError, match="4000"):
        phone.type_text("", "x" * 4001)
    assert bridge.count("/v1/text") == 0


def test_list_apps_by_the_bridge_keeps_the_portal_keys(bridge, portal):
    by_portal = phone.list_apps("jeton")
    bridge.answers["/v1/packages"] = ok(CONTRACT["screen"]["sample_packages"] + ["pas un objet"])
    app_mode()
    assert phone.list_apps("") == by_portal == CONTRACT["screen"]["sample_packages"]
    bridge.answers["/v1/packages"] = ok({"packages": [{"packageName": "app.essai", "label": "Essai"}]})
    assert phone.list_apps("") == [{"packageName": "app.essai", "label": "Essai"}]   # forme de la spec acceptée


# ---------------------------------------------------------------- capture

def test_screenshot_by_the_bridge_is_checked_like_the_portal_one(bridge):
    app_mode()
    bridge.answers["/v1/screenshot"] = ok({"image": base64.b64encode(PNG).decode("ascii"), "packageName": "app.essai"})
    assert phone.screenshot("") == PNG
    bridge.answers["/v1/screenshot"] = ok({"image": base64.b64encode(b"pas une image").decode("ascii"),
                                           "packageName": "app.essai"})
    with pytest.raises(phone.PhoneError, match="PNG"):
        phone.screenshot("")
    bridge.answers["/v1/screenshot"] = ok({"image": "", "packageName": "app.essai"})
    with pytest.raises(phone.PhoneError, match="image"):
        phone.screenshot("")


def test_screenshot_of_a_blocked_app_is_refused_in_python_too(bridge):
    app_mode()
    bridge.answers["/v1/screenshot"] = ok({"image": base64.b64encode(PNG).decode("ascii"),
                                           "packageName": "com.essai.banking"})
    with pytest.raises(phone.PhoneError, match="protégée"):
        phone.screenshot("")


def test_screenshot_message_when_neither_the_app_nor_the_portal_has_it():
    phone.set_backend({"phone_backend": "termux"})   # 1.66 : le défaut est `app`, l'ancien moteur se choisit
    assert agent_reply.too_old_message() == agent_reply.PORTAL_TOO_OLD
    app_mode()
    try:
        assert agent_reply.too_old_message() == agent_reply.APP_TOO_OLD != agent_reply.PORTAL_TOO_OLD
    finally:
        phone.set_backend({})


# ---------------------------------------------------------------- erreurs du pont

@pytest.mark.parametrize("status,code", [(423, "locked"), (403, "blocked"), (403, "secure"), (403, "password"),
                                         (400, "no_field"), (409, "no_enter"), (404, "not_found"), (504, "timeout")])
def test_screen_errors_are_raised_as_is_without_fallback(bridge, portal, status, code):
    app_mode()
    for path in ("/v1/state", "/v1/key"):
        bridge.answers[path] = (status, {"status": "error", "error": "refus du faux pont", "code": code})
    with pytest.raises(phone_bridge.BridgeError) as caught:
        phone.read_screen("")
    assert (caught.value.status, caught.value.code, str(caught.value)) == (status, code, "refus du faux pont")
    with pytest.raises(phone_bridge.BridgeError):
        phone.press("", "enter")
    assert portal.calls == []


def test_accessibility_off_gives_a_clear_message(bridge, portal):
    app_mode()
    bridge.answers["/v1/tap"] = (503, {"status": "error", "error": "service absent", "code": "a11y_off"})
    with pytest.raises(phone.PhoneError) as caught:
        phone.tap("", 1, 2)
    assert str(caught.value) == phone_bridge.A11Y_MESSAGE and "Accessibilité" in str(caught.value)
    assert portal.calls == []


def test_missing_call_permission_names_it(bridge, termux):
    app_mode()
    bridge.answers["/v1/call"] = (403, {"status": "error", "error": "Téléphone", "code": "permission"})
    with pytest.raises(phone.PhoneError, match="Permission manquante pour Clovis : Téléphone"):
        phone.call("0470000000")
    assert termux == []


# ---------------------------------------------------------------- pont muet : lectures repliées, écritures jamais

def test_screen_reads_fall_back_to_the_portal_when_the_bridge_is_down(bridge, portal, caplog):
    app_mode()
    caplog.set_level(logging.INFO, logger="clovis.phone")
    phone_bridge.hello(fresh=True)    # routes vues
    bridge.sign = False               # puis le pont ne prouve plus rien
    phone_bridge.forget()             # cache vidé : le hello suivant échoue
    phone.read_screen("jeton")
    phone.list_apps("jeton")
    phone.screenshot("jeton")
    assert [path for path, _ in portal.calls] == ["/state", "/packages", "/screenshot"]
    assert bridge.count("/v1/state") == 0 and bridge.count("/v1/screenshot") == 0
    assert sum("ancien chemin" in record.getMessage() for record in caplog.records) == 1


@pytest.mark.parametrize("name", sorted(WRITES))
def test_screen_writes_already_seen_never_fall_back(bridge, portal, termux, name):
    app_mode()
    phone_bridge.hello(fresh=True)
    bridge.sign = False
    path, args = WRITES[name]
    with pytest.raises(phone.PhoneError, match="Le pont de Clovis ne répond pas"):
        getattr(phone, name)(*args)
    assert portal.calls == [] and termux == [] and bridge.count(path) == 0


@pytest.mark.parametrize("name", sorted(WRITES))
def test_a_write_that_fails_in_flight_is_neither_replayed_nor_redone(bridge, portal, termux, name):
    app_mode()
    path, args = WRITES[name]
    bridge.answers[path] = (200, {"status": "success", "result": {}})
    original = bridge.reply

    def unsigned_for_the_write(handler, nonce, status, payload):
        bridge.sign = handler.path.split("?")[0] != path
        original(handler, nonce, status, payload)
        bridge.sign = True
    bridge.reply = unsigned_for_the_write
    with pytest.raises(phone.PhoneError, match="Le pont de Clovis ne répond pas"):
        getattr(phone, name)(*args)
    assert bridge.count(path) == 1 and portal.calls == [] and termux == []


def test_press_and_swipe_already_seen_never_fall_back(bridge, portal):
    app_mode()
    phone_bridge.hello(fresh=True)
    bridge.sign = False
    for action in (lambda: phone.press("j", "home"), lambda: phone.press("j", "delete"),
                   lambda: phone.swipe("j", phone.Screen("", "", (), 100, 100), "left")):
        with pytest.raises(phone.PhoneError, match="Le pont de Clovis ne répond pas"):
            action()
    assert portal.calls == []


def test_screen_routes_absent_from_the_hello_keep_the_portal_and_termux(bridge, portal, termux):
    bridge.routes = [route for route in bridge.routes if route not in SCREEN_ROUTES]
    app_mode()
    phone.read_screen("jeton")
    phone.tap("jeton", 1, 2)
    phone.press("jeton", "enter")
    phone.open_link("jeton", "geo:0,0")
    phone.call("0470000000")
    assert [path for path, _ in portal.calls] == ["/state", "/tap", "/keyboard/key", "/app/deep-link"]
    assert termux == [("termux-telephony-call", "0470000000")]
    assert all(path.startswith("/v1/hello") for _, path in bridge.seen)


def test_termux_mode_keeps_every_screen_function_on_the_portal(bridge, portal, termux):
    phone.read_screen("jeton")
    phone.tap("jeton", 1, 2)
    phone.swipe("jeton", phone.Screen("", "", (), 100, 100), "down")
    phone.type_text("jeton", "Bonjour Zorba")
    phone.press("jeton", "home")
    phone.press("jeton", "delete")
    phone.list_apps("jeton")
    phone.open_app("jeton", "app.essai")
    phone.open_link("jeton", "geo:0,0")
    phone.screenshot("jeton")
    phone.call("0470000000")
    assert [path for path, _ in portal.calls] == ["/state", "/tap", "/swipe", "/keyboard/input", "/global",
                                                  "/keyboard/key", "/packages", "/app", "/app/deep-link",
                                                  "/screenshot"]
    assert termux == [("termux-telephony-call", "0470000000")] and bridge.seen == []


# ---------------------------------------------------------------- serveur : has_portal sans jeton en mode app

def test_portal_alive_in_app_mode_is_the_bridge_and_accessibility(bridge, portal, monkeypatch):
    app_mode()
    assert phone.screen_status("") == (False, phone_bridge.A11Y_MESSAGE)   # le faux pont dit a11y faux
    original = bridge.handle

    def with_a11y(handler, body):
        if handler.path.startswith("/v1/hello"):
            proof = phone_bridge.hello_proof(SECRET, handler.path.split("nonce=")[1])
            payload = {"status": "success", "result": {"version": 1, "app": "2.0-essai", "proof": proof,
                                                      "routes": bridge.routes, "a11y": True, "listener": True,
                                                      "permissions": {}}}
            bridge.reply(handler, handler.headers.get("X-Bridge-Nonce"), 200, payload)
            return
        original(handler, body)
    bridge.handle = with_a11y
    phone_bridge.forget()
    assert phone.screen_status("") == (True, "") and phone.portal_alive("") is True
    assert portal.calls == []


def test_portal_alive_falls_back_to_the_portal_only_with_a_token(bridge, portal, monkeypatch):
    app_mode()
    bridge.sign = False
    assert phone.screen_status("") == (False, "") and portal.calls == []
    assert phone.screen_status("jeton") == (True, "") and portal.calls == [("/version", None)]


def test_events_report_the_screen_without_portal_token_in_app_mode(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    asked = []
    monkeypatch.setattr(phone, "screen_status", lambda token: asked.append(token) or (True, ""))
    monkeypatch.setattr(phone, "portal_alive", lambda token: asked.append("portal") or True)
    (tmp_path / "config.json").write_text(json.dumps({"phone_backend": "app"}), encoding="utf-8")
    assert server.screen_fields(server.load_config()) == {"has_portal": True, "screen_hint": ""}
    assert asked == [""]
    (tmp_path / "config.json").write_text(json.dumps({"phone_backend": "termux"}), encoding="utf-8")
    assert server.screen_fields(server.load_config()) == {"has_portal": False, "screen_hint": ""}
    assert asked == [""]   # termux sans jeton : ni pont ni Portal, comme avant
    (tmp_path / "config.json").write_text(json.dumps({"portal_token": "jeton", "phone_backend": "termux"}), encoding="utf-8")
    assert server.screen_fields(server.load_config()) == {"has_portal": True, "screen_hint": ""}
    assert asked == ["", "portal"]
    (tmp_path / "config.json").write_text(json.dumps({"portal_token": "jeton"}), encoding="utf-8")   # 1.66 : défaut = app
    assert server.screen_fields(server.load_config()) == {"has_portal": True, "screen_hint": ""}
    assert asked == ["", "portal", "jeton"]
    phone.set_backend({})


def test_no_screen_content_in_the_logs(bridge, caplog):
    caplog.set_level(logging.DEBUG)
    app_mode()
    bridge.answers["/v1/state"] = ok(copy.deepcopy(SAMPLE))
    phone.read_screen("")
    phone.type_text("", "Message inventé pour Zorba")
    phone.call("0470000000")
    bridge.answers["/v1/text"] = (403, {"status": "error", "error": "mot de passe", "code": "password"})
    with pytest.raises(phone.PhoneError):
        phone.type_text("", "Message inventé pour Zorba")
    for private in ("Titre invente", "Envoyer", "Zorba", "inventé", "0470000000", SECRET):
        assert private not in caplog.text


def test_fixture_stays_lf_and_without_private_content():
    raw = (Path(__file__).parent / "fixtures" / "bridge_contract.json").read_bytes()
    assert raw.count(b"\r") == 0
    for private in (b"+32", b"@", b"http://", b"https://"):
        assert private not in raw


def test_page_shows_the_screen_hint_as_text():
    """Mode `app`, accessibilité coupée : la phrase d'aide de /api/events arrive à l'écran, jamais comme du HTML."""
    html = (Path(__file__).parent.parent / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
    assert "data.screen_hint" in html
    assert 'id="screen-hint-box" hidden' in html
    assert '$("screen-hint").textContent = screenHint' in html
    assert "screen-hint\").innerHTML" not in html
