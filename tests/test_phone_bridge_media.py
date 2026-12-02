"""1.52 : les six routes du pont côté client (contrat tests/fixtures/bridge_contract.json, section v152).

Chaque route avec ses codes d'erreur : rien ne joue (409 no_media), app absente (404 no_app), verrouillé (423 locked),
accessibilité coupée (503 a11y_off), accès aux notifications coupé (503 listener_off), horloge refusée (403 sans `need`).
Aucun titre, lieu ni recherche dans un journal.
"""
import logging

import pytest

from jarvis import phone, phone_bridge, policy
from tests.test_phone_bridge import CONTRACT, SECRET, bridge, ok, write_secret  # noqa: F401  (fixture `bridge`)

NEW_PATHS = ("/v1/media", "/v1/media/search", "/v1/clock", "/v1/maps")
SECRET_TEXT = "Stromae Alors on danse"          # titre inventé : ne doit jamais apparaître dans un journal
PLACE_TEXT = "Rue du Lieu-Inventé 12, Zorbaville"


def error(status: int, code: str, text: str = "refus du faux pont") -> tuple[int, dict]:
    return status, {"status": "error", "error": text, "code": code}


@pytest.fixture
def paired(bridge, tmp_path):   # noqa: F811
    write_secret(tmp_path, SECRET)
    bridge.routes = [*bridge.routes, *NEW_PATHS]
    return bridge


@pytest.fixture
def app_mode(paired, monkeypatch):
    monkeypatch.setattr(phone, "_backend", policy.PHONE_APP)
    return paired


# ---------------------------------------------------------------- câblage et contrat

def test_the_six_routes_are_wired_like_the_fixture():
    wanted = {"media_state": ("GET", "/v1/media"), "media_control": ("POST", "/v1/media"),
              "media_search": ("POST", "/v1/media/search"), "volume_levels": ("GET", "/v1/volume"),
              "clock": ("POST", "/v1/clock"), "maps": ("POST", "/v1/maps")}
    fixture = {route["name"]: (route["method"], route["path"]) for route in CONTRACT["routes"]}
    for name, pair in wanted.items():
        route = phone_bridge.ROUTES[name]
        assert (route.method, route.path) == pair == fixture[name], name
        assert route.write == (route.method == "POST")
    assert set(CONTRACT["v152"]["hello_routes_added"]) == set(NEW_PATHS)


def test_two_paths_serve_two_methods_and_the_four_new_paths_are_new():
    by_path: dict[str, set[str]] = {}
    for route in phone_bridge.ROUTES.values():
        by_path.setdefault(route.path, set()).add(route.method)
    assert by_path["/v1/media"] == {"GET", "POST"} and by_path["/v1/volume"] == {"GET", "POST"}
    assert all(by_path[path] for path in NEW_PATHS)


def test_new_error_codes_have_a_phrase_for_the_model():
    assert phone_bridge.CODE_MESSAGES["no_media"] == "Rien ne joue."
    assert phone_bridge.CODE_MESSAGES["no_app"] == "Aucune app ne sait le faire."


# ---------------------------------------------------------------- GET /v1/media

def test_media_state_reads_without_a_body(paired):
    paired.answers["/v1/media"] = ok({"active": True, "state": "playing", "package": "p", "app": "A", "title": "t",
                                      "artist": "a", "position_s": 3, "duration_s": 200})
    result = phone_bridge.invoke("media_state")
    assert result["state"] == "playing" and paired.seen[-1] == ("GET", "/v1/media") and paired.bodies == []


def test_nothing_playing_is_an_answer_not_an_error(paired):
    paired.answers["/v1/media"] = ok({"active": False, "state": "none", "package": "", "app": "", "title": "",
                                      "artist": "", "position_s": 0, "duration_s": 0})
    assert phone_bridge.invoke("media_state")["active"] is False


def test_media_state_without_notification_access_names_the_access(paired):
    paired.answers["/v1/media"] = error(503, "listener_off")
    with pytest.raises(phone_bridge.BridgeError) as caught:
        phone_bridge.invoke("media_state")
    assert caught.value.code == "listener_off" and caught.value.need == "notifications"
    assert caught.value.status == 503


# ---------------------------------------------------------------- POST /v1/media

@pytest.mark.parametrize("action", CONTRACT["v152"]["enums"]["media_action"])
def test_media_control_sends_the_action(paired, action):
    paired.answers["/v1/media"] = ok({"state": "paused", "package": "p"})
    assert phone_bridge.invoke("media_control", action) == {"state": "paused", "package": "p"}
    assert paired.seen[-1] == ("POST", "/v1/media") and paired.bodies[-1] == {"action": action}


def test_media_control_refuses_an_unknown_action_before_sending(paired):
    with pytest.raises(phone.PhoneError):
        phone_bridge.invoke("media_control", "explode")
    assert paired.count("/v1/media") == 0


def test_nothing_to_control_says_rien_ne_joue(paired):
    paired.answers["/v1/media"] = error(409, "no_media")
    with pytest.raises(phone_bridge.BridgeError, match="Rien ne joue.") as caught:
        phone_bridge.invoke("media_control", "pause")
    assert caught.value.code == "no_media" and caught.value.status == 409


def test_media_control_without_notification_access(paired):
    paired.answers["/v1/media"] = error(503, "listener_off")
    with pytest.raises(phone_bridge.BridgeError) as caught:
        phone_bridge.invoke("media_control", "next")
    assert caught.value.need == "notifications"


# ---------------------------------------------------------------- POST /v1/media/search

def test_media_search_sends_query_and_package(paired):
    paired.answers["/v1/media/search"] = ok({"via": "session", "package": "com.exemple.musique"})
    result = phone_bridge.invoke("media_search", "du jazz", "com.exemple.musique")
    assert result == {"via": "session", "package": "com.exemple.musique"}
    assert paired.bodies[-1] == {"query": "du jazz", "package": "com.exemple.musique"}


def test_media_search_default_package_is_empty(paired):
    paired.answers["/v1/media/search"] = ok({"via": "default", "package": ""})
    phone_bridge.invoke("media_search", "du jazz")
    assert paired.bodies[-1] == {"query": "du jazz", "package": ""}


@pytest.mark.parametrize("query", ["", "   ", "x" * 201, "ligne\nsuite", "nul\x00", "tab\tici"])
def test_media_search_rejects_a_bad_query_before_sending(paired, query):
    with pytest.raises(phone.PhoneError):
        phone_bridge.invoke("media_search", query)
    assert paired.count("/v1/media/search") == 0


def test_media_search_accepts_200_characters(paired):
    paired.answers["/v1/media/search"] = ok({"via": "intent", "package": ""})
    phone_bridge.invoke("media_search", "x" * 200)
    assert len(paired.bodies[-1]["query"]) == 200


@pytest.mark.parametrize("status,code,phrase", [
    (404, "no_app", "Aucune app ne sait le faire."),
    (423, "locked", "Téléphone verrouillé : déverrouillez."),
    (503, "a11y_off", None), (503, "listener_off", None)])
def test_media_search_error_codes(paired, status, code, phrase):
    paired.answers["/v1/media/search"] = error(status, code, "texte de l'app")
    with pytest.raises(phone_bridge.BridgeError) as caught:
        phone_bridge.invoke("media_search", "du jazz")
    assert caught.value.code == code and caught.value.status == status
    if phrase:
        assert str(caught.value) == phrase
    else:
        assert caught.value.need == {"a11y_off": "accessibility", "listener_off": "notifications"}[code]


# ---------------------------------------------------------------- GET /v1/volume (niveaux) et POST (écriture)

def test_volume_levels_is_a_get_on_the_volume_path(paired):
    levels = {"music": {"level": 5, "max": 15}, "ring": {"level": 3, "max": 7}, "alarm": {"level": 4, "max": 7}}
    paired.answers["/v1/volume"] = ok(levels)
    assert phone_bridge.invoke("volume_levels") == levels
    assert paired.seen[-1] == ("GET", "/v1/volume") and paired.bodies == []


def test_volume_write_stays_a_post_with_the_old_body(paired):
    phone_bridge.invoke("set_volume", "ring", 3)
    assert paired.seen[-1] == ("POST", "/v1/volume") and paired.bodies[-1] == {"stream": "ring", "level": 3}


# ---------------------------------------------------------------- POST /v1/clock

def test_timer_body(paired):
    paired.answers["/v1/clock"] = ok({"kind": "timer"})
    assert phone_bridge.invoke("clock", "timer", 300, 0, 0, "pâtes", True) == {"kind": "timer"}
    assert paired.bodies[-1] == {"kind": "timer", "seconds": 300, "hour": 0, "minute": 0, "label": "pâtes",
                                 "skip_ui": True}


def test_alarm_body(paired):
    paired.answers["/v1/clock"] = ok({"kind": "alarm"})
    phone_bridge.invoke("clock", "alarm", 0, 7, 30, "", False)
    assert paired.bodies[-1] == {"kind": "alarm", "seconds": 0, "hour": 7, "minute": 30, "label": "", "skip_ui": False}


@pytest.mark.parametrize("args", [
    ("sieste", 60, 0, 0, "", True),            # genre inconnu
    ("timer", 0, 0, 0, "", True), ("timer", 86401, 0, 0, "", True), ("timer", -5, 0, 0, "", True),
    ("alarm", 0, 24, 0, "", True), ("alarm", 0, -1, 0, "", True), ("alarm", 0, 7, 60, "", True),
    ("timer", 60, 0, 0, "x" * 41, True), ("timer", 60, 0, 0, "a\nb", True)])
def test_clock_rejects_out_of_range_values_before_sending(paired, args):
    with pytest.raises(phone.PhoneError):
        phone_bridge.invoke("clock", *args)
    assert paired.count("/v1/clock") == 0


def test_clock_limits_are_inclusive(paired):
    paired.answers["/v1/clock"] = ok({"kind": "timer"})
    for args in (("timer", 1, 0, 0, "", True), ("timer", 86400, 0, 0, "x" * 40, True), ("alarm", 0, 0, 0, "", True),
                 ("alarm", 0, 23, 59, "", True)):
        phone_bridge.invoke("clock", *args)
    assert paired.count("/v1/clock") == 4


def test_clock_permission_refusal_has_no_need_and_a_clear_phrase(paired):
    paired.answers["/v1/clock"] = error(403, "permission", "Alarme")
    with pytest.raises(phone_bridge.BridgeError) as caught:
        phone_bridge.invoke("clock", "alarm", 0, 7, 0, "", True)
    assert caught.value.need == "" and caught.value.code == "permission"
    assert str(caught.value) == "Android refuse l'alarme : vérifiez l'app Horloge."


@pytest.mark.parametrize("status,code", [(404, "no_app"), (423, "locked"), (503, "a11y_off")])
def test_clock_error_codes(paired, status, code):
    paired.answers["/v1/clock"] = error(status, code)
    with pytest.raises(phone_bridge.BridgeError) as caught:
        phone_bridge.invoke("clock", "timer", 60, 0, 0, "", True)
    assert caught.value.code == code and caught.value.status == status


def test_clock_locked_says_unlock(paired):
    paired.answers["/v1/clock"] = error(423, "locked")
    with pytest.raises(phone_bridge.BridgeError, match="Téléphone verrouillé : déverrouillez."):
        phone_bridge.invoke("clock", "timer", 60, 0, 0, "", False)


# ---------------------------------------------------------------- POST /v1/maps

def test_maps_body_and_answer(paired):
    paired.answers["/v1/maps"] = ok({"via": "maps"})
    assert phone_bridge.invoke("maps", PLACE_TEXT, "w") == {"via": "maps"}
    assert paired.bodies[-1] == {"query": PLACE_TEXT, "mode": "w"}


@pytest.mark.parametrize("query,mode", [("", "d"), ("x" * 201, "d"), ("ici", "z"), ("ici", ""), ("a\nb", "d")])
def test_maps_rejects_bad_values_before_sending(paired, query, mode):
    with pytest.raises(phone.PhoneError):
        phone_bridge.invoke("maps", query, mode)
    assert paired.count("/v1/maps") == 0


@pytest.mark.parametrize("status,code", [(404, "no_app"), (423, "locked"), (503, "a11y_off")])
def test_maps_error_codes(paired, status, code):
    paired.answers["/v1/maps"] = error(status, code)
    with pytest.raises(phone_bridge.BridgeError) as caught:
        phone_bridge.invoke("maps", "ici", "d")
    assert caught.value.code == code and caught.value.status == status


# ---------------------------------------------------------------- façade phone.* et moteur

def test_termux_engine_says_the_features_belong_to_the_app(paired, monkeypatch):
    monkeypatch.setattr(phone, "_backend", policy.PHONE_TERMUX)
    for call in (phone.media_state, lambda: phone.media_control("pause"), lambda: phone.media_search("jazz"),
                 phone.volume_levels, lambda: phone.clock("timer", seconds=60), lambda: phone.maps("ici", "d")):
        with pytest.raises(phone.PhoneError, match="Application Jarvis"):
            call()
    assert paired.seen == []   # rien n'est parti


def test_old_app_without_the_new_paths_is_never_called(app_mode):
    app_mode.routes = [path for path in app_mode.routes if path not in NEW_PATHS]
    for call in (lambda: phone.media_control("pause"), lambda: phone.media_search("jazz"),
                 lambda: phone.clock("timer", seconds=60), lambda: phone.maps("ici", "d")):
        with pytest.raises(phone.PhoneError, match="Application Jarvis"):
            call()
    assert not any(path != "/v1/hello" for _, path in
                   [(m, p.split("?")[0]) for m, p in app_mode.seen])


def test_facade_calls_reach_the_bridge_in_app_mode(app_mode):
    app_mode.answers["/v1/media"] = ok({"state": "paused", "package": "p"})
    app_mode.answers["/v1/media/search"] = ok({"via": "intent", "package": "p"})
    app_mode.answers["/v1/clock"] = ok({"kind": "timer"})
    app_mode.answers["/v1/maps"] = ok({"via": "geo"})
    assert phone.media_control("pause")["state"] == "paused"
    assert phone.media_search("jazz", "com.exemple")["via"] == "intent"
    assert phone.clock("timer", seconds=90, label="thé")["kind"] == "timer"
    assert phone.maps("ici", "b")["via"] == "geo"
    assert app_mode.bodies[-1] == {"query": "ici", "mode": "b"}
    assert app_mode.bodies[-4] == {"action": "pause"}


def test_clock_default_skips_the_ui(app_mode):
    app_mode.answers["/v1/clock"] = ok({"kind": "timer"})
    phone.clock("timer", seconds=60)
    assert app_mode.bodies[-1]["skip_ui"] is True


def test_writes_are_never_replayed_when_the_bridge_goes_down(app_mode):
    phone_bridge.hello(fresh=True)    # les routes sont « vues »
    app_mode.close()
    for call in (lambda: phone.media_control("pause"), lambda: phone.media_search("jazz"),
                 lambda: phone.clock("timer", seconds=60), lambda: phone.maps("ici", "d")):
        with pytest.raises(phone.PhoneError, match="ne répond pas"):
            call()


def test_unsupported_action_is_refused_by_the_facade(app_mode):
    with pytest.raises(phone.PhoneError):
        phone.media_control("rewind")
    with pytest.raises(phone.PhoneError):
        phone.maps("ici", "x")


# ---------------------------------------------------------------- journaux

def test_no_title_place_or_query_reaches_a_log(app_mode, caplog):
    app_mode.answers["/v1/media"] = ok({"state": "playing", "package": "p", "title": SECRET_TEXT})
    app_mode.answers["/v1/media/search"] = ok({"via": "session", "package": "p"})
    app_mode.answers["/v1/maps"] = ok({"via": "maps"})
    app_mode.answers["/v1/clock"] = error(403, "permission", PLACE_TEXT)
    with caplog.at_level(logging.DEBUG):
        phone.media_control("play")
        phone.media_search(SECRET_TEXT)
        phone.maps(PLACE_TEXT, "d")
        with pytest.raises(phone.PhoneError):
            phone.clock("timer", seconds=60, label=SECRET_TEXT)
    text = caplog.text
    assert SECRET_TEXT not in text and PLACE_TEXT not in text and "Zorbaville" not in text


def test_volume_levels_on_a_151_app_says_app_only_and_sends_nothing(app_mode):
    """Une app 1.51 annonce `/v1/volume` (POST seulement) mais pas `/v1/media` : pas de GET, la phrase claire."""
    app_mode.routes = [path for path in app_mode.routes if path not in NEW_PATHS]
    assert "/v1/volume" in app_mode.routes
    with pytest.raises(phone.PhoneError) as caught:
        phone.volume_levels()
    assert str(caught.value) == phone.APP_ONLY_MESSAGE
    assert not any(path.split("?")[0] == "/v1/volume" for _, path in app_mode.seen)
