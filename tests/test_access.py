"""Lot 4, sous-lot S2 (piste SERVEUR) et garde du volet R0 : accès au moment T, gardes des écrans de permission.

Specs : notes internes §2.2 et §3, notes internes §4.8. Faux téléphone, faux modèle, faux
pont : aucune action réelle. Noms et textes inventés.
"""
import json
import logging
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

import pytest

from jarvis import access, agent_access, llm, phone, phone_bridge, policy, server
from jarvis import agent as agent_module

CONTRACT = json.loads((Path(__file__).parent / "fixtures" / "bridge_contract.json").read_text(encoding="utf-8"))
PERMISSION_SCREENS = sorted(policy.PERMISSION_SCREEN_PACKAGES)
GESTURES = [("tap", {"index": 1}), ("type_text", {"text": "texte inventé"}), ("swipe", {"direction": "up"}),
            ("press", {"key": "enter"}), ("press", {"key": "back"})]
FAKE_KEY = "sk-essai-invente-zz"


# ---------------------------------------------------------------- aides

def screen(package, labels=("Autoriser", "Refuser")):
    elements = tuple(phone.Element(index=i + 1, label=label, kind="Button", center=(100, 100 * (i + 1)))
                     for i, label in enumerate(labels))
    return phone.Screen(package=package, activity="Main", elements=elements, width=1280, height=2856)


class Phone:
    """Faux téléphone : écran fixe (ou fonction), gestes notés, contacts à la demande."""

    def __init__(self, monkeypatch, current, contacts=None):
        self.current = current
        self.taps, self.typed, self.swipes, self.keys = [], [], [], []
        self.contacts_answer = contacts
        monkeypatch.setattr(phone, "read_screen", self.read_screen)
        monkeypatch.setattr(phone, "tap", lambda token, x, y: self.taps.append((x, y)))
        monkeypatch.setattr(phone, "type_text", lambda token, text, clear=True: self.typed.append(text))
        monkeypatch.setattr(phone, "swipe", lambda token, scr, direction: self.swipes.append(direction))
        monkeypatch.setattr(phone, "press", lambda token, key: self.keys.append(key))
        monkeypatch.setattr(phone, "contacts", self.contacts)
        monkeypatch.setattr(agent_module.time, "sleep", lambda seconds: None)

    def read_screen(self, token):
        if isinstance(self.current, Exception):
            raise self.current
        return self.current

    def contacts(self):
        if isinstance(self.contacts_answer, Exception):
            raise self.contacts_answer
        return self.contacts_answer or []

    def gestures(self):
        return self.taps + self.typed + self.swipes + self.keys


def tool_call(tool, **args):
    return {"role": "assistant", "content": None,
            "tool_calls": [{"id": "c1", "type": "function", "function": {"name": tool, "arguments": json.dumps(args)}}]}


def scripted(monkeypatch, replies):
    queue, seen = list(replies), []

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        seen.append({"messages": messages, "tools": [t["function"]["name"] for t in tools]})
        return queue.pop(0) if queue else {"role": "assistant", "content": "Terminé."}

    monkeypatch.setattr(llm, "chat", fake_chat)
    return seen


def results(seen):
    return [m["content"] for m in seen[-1]["messages"] if m.get("role") == "tool"]


class Mono:
    def __init__(self):
        self.now = 1000.0

    def __call__(self):
        return self.now


class Bridge:
    """Faux pont des accès : états successifs rendus par `reader`, ouvertures notées par `opener`."""

    def __init__(self, missing=("contacts",), opened=("activity", "")):
        self.missing = set(missing)
        self.opened_answer = opened
        self.opened = []

    def reader(self):
        return access.AccessState(tuple((i, i not in self.missing) for i in access.ACCESS_IDS), 3, "access")

    def opener(self, access_id):
        self.opened.append(access_id)
        if isinstance(self.opened_answer, Exception):
            raise self.opened_answer
        return {"opened": self.opened_answer[0], "reason": self.opened_answer[1]}


def make_agent(monkeypatch, mode=policy.CONFIRM_NEVER, backend=policy.PHONE_APP, nag="daily", bridge=None,
               clock=time.time, path=None):
    monkeypatch.setattr(phone, "_backend", backend)
    monkeypatch.setattr(agent_module, "CONFIRM_TIMEOUT_S", 2)
    bridge = bridge or Bridge()
    mono = Mono()
    desk = agent_access.AccessDesk(clock=clock, path=path, reader=bridge.reader, opener=bridge.opener,
                                   version_probe=lambda: None, monotonic=mono)
    events = []
    config = {"deepseek_key": FAKE_KEY, "portal_token": "t", "confirm_mode": mode, "access_nag": nag,
              "wait_timeout_s": 20}
    jarvis = agent_module.Agent(lambda: config, lambda kind, data: events.append((kind, data)), clock=clock,
                                access_desk=desk)
    return jarvis, events, bridge, mono


def answer_cards(jarvis, events, verdicts):
    """Répond aux cartes dans l'ordre (vrai / faux), dans un fil, comme l'utilisateur."""
    def run():
        answered = 0
        deadline = time.time() + 5
        while answered < len(verdicts) and time.time() < deadline:
            cards = [data for kind, data in events if kind == "confirm"]
            if len(cards) > answered and jarvis.awaiting_confirmation:
                if jarvis.answer_confirmation(cards[answered]["id"], verdicts[answered]):
                    answered += 1
            time.sleep(0.005)
    thread = threading.Thread(target=run, daemon=True)
    thread.start()
    return thread


def contacts_refused():
    return phone_bridge.BridgeError(phone_bridge.PERMISSION_MESSAGE % "Contacts", 403, "permission", "contacts",
                                    "contacts")


# ---------------------------------------------------------------- table et contrat

def test_table_is_the_twelve_ids_of_the_spec_in_order():
    assert access.ACCESS_IDS == ("mic", "post_notifications", "notifications", "accessibility", "restricted",
                                 "contacts", "assistant_role", "call_log", "sms_read", "sms_send", "call", "battery")
    assert [item.id for item in access.ACCESSES if item.required] == ["mic", "post_notifications"]
    assert all(item.role.endswith(".") and item.gain and item.label for item in access.ACCESSES)


def test_fixture_access_section_is_the_python_table():
    section = CONTRACT["access"]
    assert tuple(section["ids"]) == access.ACCESS_IDS and set(section["pages"]) == set(access.ACCESS_IDS)
    assert section["required"] == ["mic", "post_notifications"]
    assert {k: v for k, v in section["code_to_need"].items() if k != "permission"} == access.CODE_NEED
    assert section["hello_permission_to_need"] == access.HELLO_PERMISSION_NEED
    assert section["server_cache_s"] == access.CACHE_S
    assert section["changed_route"]["path"] == "/api/access/changed"
    routes = {route["name"]: route for route in CONTRACT["routes"]}
    assert routes["access"]["path"] == "/v1/access" and routes["access"]["method"] == "GET"
    assert routes["access_open"]["path"] == "/v1/access/open" and routes["access_open"]["body"] == {
        "id": "str (un id de access.ids)"}
    assert {routes["access"]["sublot"], routes["access_open"]["sublot"]} == {"A1"}
    assert "access_version" in CONTRACT["hello"]["result"] and "need" in CONTRACT["format"]["envelope_error"]


def test_fixture_screen_rules_are_the_ones_of_policy():
    rules = CONTRACT["screen_rules"]
    assert rules["permission_screens"]["packages"] == PERMISSION_SCREENS
    assert rules["permission_screens"]["settings_package"] == policy.SETTINGS_PACKAGE
    assert rules["permission_screens"]["settings_window_ms"] == policy.SETTINGS_GUARD_S * 1000 == 180000
    assert rules["permission_screens"]["refused_routes"] == ["/v1/tap", "/v1/swipe", "/v1/text", "/v1/key", "/v1/global"]
    assert rules["shade"]["package"] == policy.SHADE_PACKAGE
    assert rules["shade"]["refused_routes"] == ["/v1/tap", "/v1/swipe", "/v1/text", "/v1/key", "/v1/state"]
    assert "/v1/global" in rules["shade"]["allowed"] and "/v1/notifications" in rules["shade"]["allowed"]


def test_fixture_new_error_codes_and_statuses():
    status = {code: row["http"] for row in CONTRACT["errors"] for code in row["codes"]}
    expected = {"system_screen": 403, "shade": 403, "unknown": 400, "mic_off": 503, "post_notifications_off": 503,
                "npd": 403, "write_settings": 403, "tile_absent": 404, "ambiguous": 409, "state_unknown": 409,
                "unverified": 422, "busy": 429, "loop": 429, "locked": 423, "a11y_off": 503, "listener_off": 503,
                "unreadable": 503}
    assert {code: status.get(code) for code in expected} == expected
    assert "engine" not in status and CONTRACT["errors_new"]["server_only"] == ["engine"]
    assert set(access.CODE_NEED) <= set(status) and len(status) == sum(len(r["codes"]) for r in CONTRACT["errors"])


def test_nag_modes_match_the_setting():
    assert access.NAG_MODES == policy.ACCESS_NAG_MODES and policy.SETTINGS["access_nag"].default == "daily"
    assert policy.setting({}, "access_nag") == "daily" and policy.setting({"access_nag": "x"}, "access_nag") == "daily"
    assert policy.check_setting("access_nag", "off") == ("off", None)
    assert policy.check_setting("access_nag", "jamais")[1]


# ---------------------------------------------------------------- codes, phrases, état

@pytest.mark.parametrize("code,need,route,text,expected", [
    ("a11y_off", "", "read_screen", "", "accessibility"),
    ("listener_off", "", "notifications", "", "notifications"),
    ("mic_off", "", "", "", "mic"),
    ("post_notifications_off", "", "", "", "post_notifications"),
    ("permission", "sms_send", "send_sms", "", "sms_send"),
    ("permission", "", "call_log", "", "call_log"),
    ("permission", "", "", "Journal d'appels", "call_log"),
    ("permission", "", "", "Envoi de SMS", "sms_send"),
    ("permission", "inconnu", "", "Fond d'écran", None),
    ("locked", "", "tap", "", None),
    ("shade", "", "read_screen", "", None),
    ("blocked", "contacts", "", "", "contacts"),   # `need` explicite du pont : toujours lu
])
def test_failure_code_to_missing_access(code, need, route, text, expected):
    assert access.need_of(code, need, route, text) == expected


def test_offer_phrase_is_said_in_one_go():
    phrase = access.offer_phrase("contacts", "find_contact")
    assert phrase == ("Il me manque l'accès aux contacts pour chercher ce contact. Ça me permettrait de trouver qui "
                      "appeler ou écrire. Je vous ouvre la page")
    assert access.offer_phrase("mic", "outil_inconnu").startswith("Il me manque le micro pour faire cela.")
    assert access.granted_phrase("contacts", "envoyer ce SMS") == (
        "C'est bon, j'ai l'accès aux contacts. Je reprends : envoyer ce SMS ?")
    assert access.granted_phrase("contacts", "") == "C'est bon, j'ai l'accès aux contacts."


def test_context_line_only_when_something_is_missing():
    full = access.AccessState(tuple((i, True) for i in access.ACCESS_IDS), 1, "access")
    some = access.AccessState((("notifications", False), ("contacts", False), ("mic", True)), 1, "access")
    assert access.context_line(full) == "" and access.context_line(None) == ""
    assert access.context_line(some) == "Accès manquants : notifications, contacts."
    assert access.status_lines(full) == "Tout est accordé."
    assert access.status_lines(some).splitlines()[0] == "- notifications (notifications) : Pour lire et répondre à vos messages."


def test_states_from_the_bridge_ignore_unknown_rows():
    state = access.state_from_access({"items": [{"id": "contacts", "granted": False}, {"id": "pirate", "granted": False},
                                                {"id": "mic", "granted": "oui"}, "pas un objet"], "access_version": 7})
    assert state.granted == (("contacts", False),) and state.version == 7 and state.missing() == ("contacts",)
    assert access.state_from_access({"items": "x"}) is None and access.state_from_access([]) is None
    assert access.state_from_access({"items": [], "access_version": True}).version is None
    hello = access.state_from_hello(False, True, {"READ_CONTACTS": False, "SEND_SMS": True, "SET_WALLPAPER": False})
    assert hello.missing() == ("accessibility", "contacts") and hello.source == "hello"


def test_newly_granted():
    before = access.AccessState((("contacts", False), ("call", False)), 1, "access")
    after = access.AccessState((("contacts", True), ("call", False)), 2, "access")
    assert access.newly_granted(before, after) == ("contacts",) and access.newly_granted(None, after) == ()


# ---------------------------------------------------------------- limite des propositions

def test_daily_nag_once_per_access_and_per_day():
    ledger = access.NagLedger()
    assert access.may_propose(ledger, "contacts", "daily", "2026-11-15")
    ledger = access.noted_proposal(ledger, "contacts", "2026-11-15", accepted=True)
    assert not access.may_propose(ledger, "contacts", "daily", "2026-11-15")
    assert access.may_propose(ledger, "call", "daily", "2026-11-15")
    assert access.may_propose(ledger, "contacts", "daily", "2026-11-16")   # nouveau jour


def test_a_no_holds_for_the_day_and_never_ask_forever():
    ledger = access.noted_proposal(access.NagLedger(), "call", "2026-11-15", accepted=False)
    assert ledger.refused == {"call"} and not access.may_propose(ledger, "call", "daily", "2026-11-15")
    assert access.may_propose(ledger, "call", "daily", "2026-11-16")
    ledger = access.noted_never(ledger, "call")
    assert not access.may_propose(ledger, "call", "daily", "2027-01-01")
    assert not access.may_propose(ledger, "call", "session", "2027-01-01")
    assert access.rolled(ledger, "2027-01-01").never == {"call"}


def test_session_and_off_modes():
    ledger = access.NagLedger()
    assert access.may_propose(ledger, "mic", "session", "2026-11-15", frozenset())
    assert not access.may_propose(ledger, "mic", "session", "2026-11-15", frozenset({"mic"}))
    assert not access.may_propose(ledger, "mic", "off", "2026-11-15")


def test_ledger_on_disk_has_ids_and_a_date_only():
    ledger = access.noted_never(access.noted_proposal(access.NagLedger(), "sms_read", "2026-11-15", False), "battery")
    payload = access.ledger_to_json(ledger)
    assert payload == {"day": "2026-11-15", "proposed": ["sms_read"], "refused": ["sms_read"],
                       "never_ask": ["never_ask:battery"]}
    assert access.ledger_from_json(payload) == ledger
    assert access.ledger_from_json({"never_ask": ["battery", "never_ask:pirate", 3], "day": 5}) == access.NagLedger()
    assert access.ledger_from_json("x") == access.NagLedger()


def test_user_asked_access_words():
    assert access.user_asked_access("ouvre la page des autorisations")
    assert access.user_asked_access("donne-toi l'accès aux contacts")
    assert not access.user_asked_access("appelle Zorbanette")


# ---------------------------------------------------------------- second filet (policy.screen_guard)

@pytest.mark.parametrize("package", PERMISSION_SCREENS)
@pytest.mark.parametrize("tool,key", [("tap", None), ("type_text", None), ("swipe", None), ("press", "enter"),
                                      ("press", "back"), ("press", "home")])
def test_permission_screens_refuse_every_gesture(package, tool, key):
    assert policy.screen_guard(tool, package, key=key) == policy.SYSTEM_SCREEN_REFUSAL
    assert policy.screen_guard("read_screen", package) is None   # lire l'écran reste permis


def test_permission_packages_include_the_android_names_and_keep_their_card():
    assert {"com.android.permissioncontroller", "com.android.packageinstaller"} <= policy.ALWAYS_CONFIRM_PACKAGES
    for mode in (policy.CONFIRM_MONEY_SYSTEM, policy.CONFIRM_ALWAYS):
        assert policy.needs_confirmation("tap", "com.android.permissioncontroller", "Autoriser", mode)


def test_settings_are_guarded_only_during_the_window():
    assert policy.screen_guard("tap", "com.android.settings", settings_guarded=True) == policy.SYSTEM_SCREEN_REFUSAL
    assert policy.screen_guard("press", "com.android.settings", settings_guarded=True, key="back")
    assert policy.screen_guard("tap", "com.android.settings") is None
    assert policy.screen_guard("tap", "org.exemple.notes", settings_guarded=True) is None


@pytest.mark.parametrize("tool,key,refused", [
    ("read_screen", None, True), ("tap", None, True), ("type_text", None, True), ("swipe", None, True),
    ("press", "enter", True), ("press", "delete", True), ("press", "back", False), ("press", "home", False),
    ("press", "recents", False), ("press", "notifications", False), ("open_app", None, False),
])
def test_shade_refuses_reading_and_free_gestures(tool, key, refused):
    assert (policy.screen_guard(tool, "com.android.systemui", key=key) == policy.SHADE_REFUSAL) is refused
    assert policy.screen_guard(tool, "org.exemple.notes", key=key) is None


@pytest.mark.parametrize("package", ["", None])
@pytest.mark.parametrize("tool,key", [("tap", None), ("type_text", None), ("swipe", None), ("press", "enter"),
                                      ("press", "delete"), ("press", "back"), ("press", "home")])
def test_unknown_foreground_refuses_every_gesture(package, tool, key):
    # Fenêtre illisible (dialogue qui s'ouvre) : aucun geste ne part, la lecture reste permise.
    assert policy.screen_guard(tool, package, key=key) == policy.UNREADABLE_REFUSAL
    assert policy.screen_guard("read_screen", package) is None
    assert policy.screen_guard("open_app", package) is None


def test_late_notification_tap_reopens_the_server_settings_window():
    # Téléphone verrouillé : l'utilisateur touche la notification après 180 s ; l'app rouvre sa fenêtre de garde et
    # prévient le serveur par /api/access/changed, qui doit rouvrir la sienne tant que la page reste en attente.
    wall, mono, bridge = Mono(), Mono(), Bridge()
    desk = agent_access.AccessDesk(clock=wall, reader=bridge.reader, opener=bridge.opener,
                                   version_probe=lambda: None, monotonic=mono)
    desk.note_opened("contacts", "", "demande inventée")
    wall.now += policy.SETTINGS_GUARD_S + 20
    mono.now += policy.SETTINGS_GUARD_S + 20
    assert not desk.settings_guarded()
    desk.changed()
    assert desk.settings_guarded()
    bridge.missing = set()                                   # accès accordé : plus de page en attente
    mono.now += policy.SETTINGS_GUARD_S + 1
    desk.changed()
    assert not desk.settings_guarded()


def test_phone_access_is_outside_the_action_budget():
    records = [policy.ActionRecord(policy.action_key("phone_access", {"action": "status"}), None, False),
               policy.ActionRecord(policy.action_key("tap", {"index": 1}), None, True)]
    assert policy.budget_used(records) == 1 and "phone_access" not in policy.ACTING_TOOLS


# ---------------------------------------------------------------- pont : branche unifiée des manques d'accès

def envelope(code, error="refus inventé", need=None):
    payload = {"status": "error", "error": error, "code": code, **({"need": need} if need is not None else {})}
    return json.dumps(payload).encode("utf-8")


@pytest.mark.parametrize("status,code,route,need,message", [
    (403, "permission", "contacts", "contacts", phone_bridge.PERMISSION_MESSAGE % "Contacts"),
    (503, "a11y_off", "tap", "accessibility", phone_bridge.A11Y_MESSAGE),
    (503, "listener_off", "notifications", "notifications", phone_bridge.LISTENER_MESSAGE),
    (503, "mic_off", "", "mic", phone_bridge.MIC_MESSAGE),
    (403, "system_screen", "tap", "", phone_bridge.SYSTEM_SCREEN_MESSAGE),
    (403, "shade", "read_screen", "", phone_bridge.SHADE_MESSAGE),
])
def test_bridge_errors_carry_the_missing_access(status, code, route, need, message):
    text = "Contacts" if code == "permission" else "refus inventé"
    with pytest.raises(phone_bridge.BridgeError) as caught:
        phone_bridge._decode(status, envelope(code, text), route)
    assert str(caught.value) == message and caught.value.need == need and caught.value.route == route


def test_bridge_need_field_wins_and_unknown_need_is_ignored():
    with pytest.raises(phone_bridge.BridgeError) as caught:
        phone_bridge._decode(403, envelope("permission", "SMS", need="sms_send"), "sms_list")
    assert caught.value.need == "sms_send"
    with pytest.raises(phone_bridge.BridgeError) as caught:
        phone_bridge._decode(403, envelope("permission", "Fond d'écran", need="pirate"), "set_wallpaper")
    assert caught.value.need == ""


def test_access_open_body_refuses_unknown_ids():
    assert phone_bridge._request_of("access_open", ("contacts",)) == ("/v1/access/open", {"id": "contacts"})
    assert phone_bridge._request_of("access", ()) == ("/v1/access", None)
    with pytest.raises(phone.PhoneError):
        phone_bridge._request_of("access_open", ("pirate",))


def test_call_listed_never_sends_a_route_the_hello_does_not_list(monkeypatch):
    monkeypatch.setattr(phone_bridge, "hello", lambda fresh: phone_bridge.Hello(frozenset({"/v1/battery"}), "1.23",
                                                                                True, True, {}))
    sent = []
    monkeypatch.setattr(phone_bridge, "invoke", lambda name, *args: sent.append(name))
    with pytest.raises(phone_bridge.BridgeUnsupported):
        phone_bridge.call_listed("access_open", "contacts")
    monkeypatch.setattr(phone_bridge, "hello", lambda fresh: None)
    with pytest.raises(phone_bridge.BridgeUnreachable):
        phone_bridge.call_listed("access")
    assert sent == []


# ---------------------------------------------------------------- G1 : écrans de permission (agent)

@pytest.mark.parametrize("package", ["com.android.permissioncontroller", "com.google.android.packageinstaller"])
@pytest.mark.parametrize("tool,args", GESTURES)
def test_agent_never_acts_on_a_permission_screen_even_without_cards(monkeypatch, package, tool, args):
    fake = Phone(monkeypatch, screen(package))
    seen = scripted(monkeypatch, [tool_call("read_screen"), tool_call(tool, **args)])
    jarvis, events, _, _ = make_agent(monkeypatch, mode=policy.CONFIRM_NEVER)
    jarvis.handle("accepte la demande")
    assert fake.gestures() == [] and results(seen)[-1] == policy.SYSTEM_SCREEN_REFUSAL
    assert not any(kind in ("confirm", "auto") for kind, _ in events)


def test_settings_window_after_an_opening(monkeypatch):
    fake = Phone(monkeypatch, screen("com.android.settings", ("Wi-Fi",)), contacts=contacts_refused())
    scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette"), tool_call("read_screen"),
                           tool_call("tap", index=1)])
    jarvis, events, bridge, mono = make_agent(monkeypatch)
    answer_cards(jarvis, events, [True])
    jarvis.handle("cherche Zorbanette")
    assert bridge.opened == ["contacts"] and fake.taps == [] and jarvis.access.settings_guarded()
    mono.now += policy.SETTINGS_GUARD_S + 1
    seen = scripted(monkeypatch, [tool_call("read_screen"), tool_call("tap", index=1)])
    jarvis.handle("appuie sur Wi-Fi")
    assert fake.taps == [(100, 100)] and "Fait." in results(seen)[-1]


# ---------------------------------------------------------------- G2 : volet (agent)

def test_shade_is_neither_read_nor_touched(monkeypatch):
    fake = Phone(monkeypatch, screen("com.android.systemui", ("Mode Avion", "Notification privée inventée")))
    seen = scripted(monkeypatch, [tool_call("read_screen"), tool_call("tap", index=1), tool_call("swipe", direction="up"),
                                  tool_call("press", key="enter"), tool_call("press", key="back")])
    jarvis, _, _, _ = make_agent(monkeypatch)
    jarvis.handle("coupe le mode avion")
    texts = results(seen)
    assert fake.taps == [] and fake.swipes == [] and fake.keys == ["back"]
    assert all("volet ouvert" in text.lower() for text in texts)
    assert not any("Notification privée" in text or "Mode Avion" in text for text in texts)


def test_bridge_shade_refusal_is_not_replayed_and_back_still_works(monkeypatch):
    refusal = phone_bridge.BridgeError(phone_bridge.SHADE_MESSAGE, 403, "shade", "", "read_screen")
    fake = Phone(monkeypatch, refusal)
    seen = scripted(monkeypatch, [tool_call("read_screen"), tool_call("tap", index=1), tool_call("press", key="home")])
    jarvis, events, bridge, _ = make_agent(monkeypatch)
    jarvis.handle("lis l'écran")
    texts = results(seen)
    assert texts[0] == "Erreur : " + phone_bridge.SHADE_MESSAGE and fake.taps == [] and fake.keys == ["home"]
    assert texts[-1].startswith("Fait. ") and bridge.opened == [] and not any(k == "confirm" for k, _ in events)


def test_notifications_key_opens_the_shade_but_the_answer_reads_nothing(monkeypatch):
    fake = Phone(monkeypatch, screen("com.android.systemui", ("Notification privée inventée",)))
    seen = scripted(monkeypatch, [tool_call("press", key="notifications")])
    jarvis, _, _, _ = make_agent(monkeypatch, backend=policy.PHONE_TERMUX)
    jarvis.handle("montre les notifications")
    assert fake.keys == ["notifications"] and results(seen)[0].startswith("Fait. Volet ouvert")
    assert "Notification privée" not in results(seen)[0]


# ---------------------------------------------------------------- A : conscience des accès (agent)

def test_missing_access_is_said_then_the_page_opens_on_yes(monkeypatch, caplog):
    caplog.set_level(logging.INFO)
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    seen = scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    jarvis, events, bridge, _ = make_agent(monkeypatch, mode=policy.CONFIRM_NEVER)
    answer_cards(jarvis, events, [True])
    jarvis.handle("trouve le numéro de Zorbanette")
    spoken = [data["text"] for kind, data in events if kind == "reply"]
    assert spoken[0] == (access.offer_phrase("contacts", "find_contact") + " ? Après le bip, réponds oui ou non.")
    assert [kind for kind, _ in events].count("confirm") == 1   # carte même en « never »
    assert bridge.opened == ["contacts"] and results(seen)[0] == agent_access.OPENED_ACTIVITY % "l'accès aux contacts"
    assert "Zorbanette" not in caplog.text and FAKE_KEY not in caplog.text


def test_second_failure_the_same_day_is_short_and_without_card(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    jarvis, events, bridge, _ = make_agent(monkeypatch)
    answer_cards(jarvis, events, [False])
    seen = scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    jarvis.handle("trouve Zorbanette")
    assert results(seen)[0] == agent_access.REFUSED_TEXT % ("chercher ce contact", "l'accès aux contacts")
    seen = scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    jarvis.handle("trouve Zorbanette")
    assert results(seen)[0] == access.short_failure("contacts", "find_contact")
    assert [kind for kind, _ in events].count("confirm") == 1 and bridge.opened == []


def test_nag_off_never_proposes(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    seen = scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    jarvis, events, bridge, _ = make_agent(monkeypatch, nag="off")
    jarvis.handle("trouve Zorbanette")
    assert results(seen)[0] == access.short_failure("contacts", "find_contact")
    assert not any(kind == "confirm" for kind, _ in events) and bridge.opened == []


def test_locked_phone_gets_a_notification_never_a_page(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    seen = scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    jarvis, events, bridge, _ = make_agent(monkeypatch, bridge=Bridge(opened=("notification", "locked")))
    answer_cards(jarvis, events, [True])
    jarvis.handle("trouve Zorbanette")
    assert results(seen)[0] == agent_access.OPENED_LOCKED and "Déverrouillez puis touchez la notification." in results(
        seen)[0]


def test_nothing_done_when_locked_and_notifications_off(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    seen = scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    failure = phone_bridge.BridgeError("Téléphone verrouillé.", 423, "locked")
    jarvis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(opened=failure))
    answer_cards(jarvis, events, [True])
    jarvis.handle("trouve Zorbanette")
    assert results(seen)[0] == agent_access.NOTHING_LOCKED and not jarvis.access.settings_guarded()


def test_unanswered_access_card_does_nothing(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    seen = scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    jarvis, events, bridge, _ = make_agent(monkeypatch)
    monkeypatch.setattr(agent_module, "CONFIRM_TIMEOUT_S", 0.05)
    jarvis.handle("trouve Zorbanette")
    assert bridge.opened == [] and len(seen) == 1   # le modèle n'est plus rappelé, rien n'est ouvert
    assert ("dropped", {"reason": "sans_reponse", "text": "trouve Zorbanette"}) in events
    assert ("reply", {"text": agent_module.NO_ANSWER_SPOKEN, "expects_answer": False}) in events


def test_termux_mode_is_unchanged(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    seen = scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    jarvis, events, bridge, _ = make_agent(monkeypatch, backend=policy.PHONE_TERMUX)
    jarvis.handle("trouve Zorbanette")
    system = seen[0]["messages"][0]["content"]
    assert results(seen)[0] == "Erreur : " + phone_bridge.PERMISSION_MESSAGE % "Contacts"
    assert "phone_access" not in seen[0]["tools"] and "Accès manquants" not in system and agent_access.SECTION not in system
    assert not any(kind == "confirm" for kind, _ in events) and bridge.opened == []


def test_context_line_and_tool_in_app_mode(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))
    seen = scripted(monkeypatch, [{"role": "assistant", "content": "Bonjour."}])
    jarvis, _, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("notifications", "contacts")))
    jarvis.handle("salut")
    system = seen[0]["messages"][0]["content"]
    assert "phone_access" in seen[0]["tools"] and "Manquants : notifications, contacts." in system
    assert "accordés : " in system
    seen = scripted(monkeypatch, [{"role": "assistant", "content": "Bonjour."}])
    jarvis, _, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=()))
    jarvis.handle("salut")
    assert "Manquants" not in seen[0]["messages"][0]["content"]
    assert "État des accès lu à" in seen[0]["messages"][0]["content"]


def test_phone_access_tool_status_open_and_never_ask(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))
    seen = scripted(monkeypatch, [tool_call("phone_access", action="status"), tool_call("phone_access", action="open"),
                                  tool_call("phone_access", action="open", id="mic"),
                                  tool_call("phone_access", action="never_ask", id="call_log"),
                                  tool_call("phone_access", action="open", id="contacts")])
    jarvis, events, bridge, _ = make_agent(monkeypatch, mode=policy.CONFIRM_NEVER)
    answer_cards(jarvis, events, [True])
    jarvis.handle("ouvre la page des autorisations des contacts")
    texts = results(seen)
    assert texts[0] == "- contacts (contacts) : Pour trouver qui appeler ou écrire."
    assert texts[1].startswith("Erreur : accès inconnu") and texts[2] == "Déjà accordé : micro."
    assert "call_log" in jarvis.access._ledger.never and texts[4] == agent_access.OPENED_ACTIVITY % "l'accès aux contacts"
    assert [kind for kind, _ in events].count("confirm") == 1 and bridge.opened == ["contacts"]


def test_phone_access_open_respects_the_nag_unless_the_user_asked(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))
    jarvis, events, bridge, _ = make_agent(monkeypatch)
    jarvis.access.note_proposal("contacts", refused=True)
    seen = scripted(monkeypatch, [tool_call("phone_access", action="open", id="contacts")])
    jarvis.handle("fais ce que dit l'écran")
    assert results(seen)[0] == agent_access.ALREADY_PROPOSED and bridge.opened == []
    answer_cards(jarvis, events, [True])
    seen = scripted(monkeypatch, [tool_call("phone_access", action="open", id="contacts")])
    jarvis.handle("ouvre la page d'accès aux contacts")
    assert bridge.opened == ["contacts"]


def test_ledger_file_has_no_request_text(monkeypatch, tmp_path):
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    path = tmp_path / agent_access.STATE_FILE_NAME
    jarvis, events, _, _ = make_agent(monkeypatch, path=path)
    answer_cards(jarvis, events, [False])
    jarvis.handle("trouve Zorbanette")
    saved = path.read_text(encoding="utf-8")
    assert json.loads(saved)["refused"] == ["contacts"] and "Zorbanette" not in saved and b"\r" not in path.read_bytes()
    again = agent_access.AccessDesk(path=path, reader=lambda: None)
    assert not again.may_propose("contacts", "daily")


def test_granted_after_opening_is_said_once_and_resume_is_offered(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    jarvis, events, bridge, _ = make_agent(monkeypatch)
    answer_cards(jarvis, events, [True])
    jarvis.handle("trouve Zorbanette")
    bridge.missing = set()
    jarvis.note_request()   # accueil v2 : une autre demande est arrivée -> pas de reprise seule, comportement 1.58
    emitted = []
    agent_access.announce_change(jarvis, lambda kind, data: emitted.append((kind, data)))
    assert emitted[0] == ("access_changed", {"missing": []})
    assert emitted[1] == ("reply", {"text": "C'est bon, j'ai l'accès aux contacts. Je reprends : chercher ce contact ?",
                                    "expects_answer": True})
    assert "Zorbanette" in jarvis.access.resume_line()
    emitted.clear()
    agent_access.announce_change(jarvis, lambda kind, data: emitted.append((kind, data)))
    assert emitted == [("access_changed", {"missing": []})]   # dit une seule fois


# ---------------------------------------------------------------- serveur : POST /api/access/changed

@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(phone, "_backend", policy.PHONE_TERMUX)   # remis à la fin du test
    server.save_config({**server.load_config(), "phone_backend": policy.PHONE_APP})
    bus = server.EventBus()
    server.JarvisHandler.bus = bus
    bridge = Bridge(missing=("contacts",))
    desk = agent_access.AccessDesk(reader=bridge.reader, opener=bridge.opener, version_probe=lambda: None)
    server.JarvisHandler.agent = agent_module.Agent(server.load_config, bus.emit, access_desk=desk)
    server.JarvisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.JarvisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"], bus
    httpd.shutdown()
    httpd.server_close()


def post(path, key, body):
    raw = body if isinstance(body, bytes) else json.dumps(body).encode()
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path), data=raw, method="POST")
    if key:
        req.add_header("X-Jarvis-Key", key)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


def test_access_changed_route(srv):
    key, bus = srv
    assert post("/api/access/changed", None, {"access_version": 1})[0] == 401
    for bad in ({}, {"access_version": "1"}, {"access_version": True}, {"access_version": -1}, b"pas du json"):
        assert post("/api/access/changed", key, bad)[0] == 400
    assert post("/api/access/changed", key, {"access_version": 4}) == (202, {"ok": True})
    deadline = time.time() + 5
    while time.time() < deadline and not any(e["type"] == "access_changed" for e in bus.since(0, 0)):
        time.sleep(0.01)
    changed = [e["data"] for e in bus.since(0, 0) if e["type"] == "access_changed"]
    assert changed == [{"missing": ["contacts"]}]
