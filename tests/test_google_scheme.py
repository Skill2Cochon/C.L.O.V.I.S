"""1.50 : client intégré de type Android, retour par schéma d'URI personnalisé (aucun écouteur, aucun client_secret).

Aucun réseau : `fetch` simulé. Le client collé par l'utilisateur garde le comportement 1.49 (écouteur loopback, secret)."""
from __future__ import annotations

import json
import logging
import threading
import urllib.parse

import pytest

from clovis import google_auth, google_client, server
from clovis.google_auth import GoogleAuth
from tests import notif_harness as nh

ANDROID_ID = "123456789012-exempleexempleexempleexempleexem.apps.googleusercontent.com"
SCHEME_URI = "com.googleusercontent.apps.123456789012-exempleexempleexempleexempleexem:/oauth2redirect"
PASTED_ID = "123456789012-abcdefgh12345678.apps.googleusercontent.com"
PASTED_SECRET = "GOCSPX-colle-par-l-utilisateur"


class Clock:
    def __init__(self) -> None:
        self.now = 1_000_000.0

    def __call__(self) -> float:
        return self.now


class Net:
    def __init__(self) -> None:
        self.calls: list[tuple[str, str, dict, bytes | None]] = []
        self.reply: tuple[int, dict] = (200, {})

    def __call__(self, method, url, headers, body, timeout):
        self.calls.append((method, url, headers, body))
        return self.reply[0], json.dumps(self.reply[1]).encode()

    def form(self, index: int = -1) -> dict:
        return dict(urllib.parse.parse_qsl(self.calls[index][3].decode()))


TOKENS = {"access_token": "at-1", "refresh_token": "rt-1", "expires_in": 3600, "scope": " ".join(google_auth.SCOPES)}


@pytest.fixture
def made(tmp_path):
    net, clock = Net(), Clock()
    current = {"value": (ANDROID_ID, "")}
    auth = GoogleAuth(tmp_path / "google.json", net, clock, builtin=lambda: current["value"])
    yield auth, net, clock, tmp_path / "google.json"
    auth.close()


def _begin(auth, redirect=SCHEME_URI):
    reply = auth.begin(ANDROID_ID, "", builtin=True, redirect=redirect)
    return reply, dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(reply["auth_url"]).query))


# ------------------------------------------------------------------ module google_client
def test_the_shipped_client_is_the_android_one_without_secret():
    assert google_client.CLIENT_ID == "" and google_client.CLIENT_SECRET == ""   # aucun client livré dans le dépôt public
    assert google_client.REDIRECT_MODE == "scheme"
    assert google_client.redirect_uri(ANDROID_ID) == SCHEME_URI


def test_redirect_uri_is_derived_from_the_identifier():
    assert google_client.redirect_uri(PASTED_ID) == \
        "com.googleusercontent.apps.123456789012-abcdefgh12345678:/oauth2redirect"


# ------------------------------------------------------------------ begin : pas d'écouteur
def test_scheme_begin_opens_no_listener_and_uses_the_scheme_redirect(made):
    auth, _, _, path = made
    before = threading.active_count()
    reply, query = _begin(auth)
    assert query["redirect_uri"] == SCHEME_URI and query["client_id"] == ANDROID_ID
    assert query["code_challenge_method"] == "S256" and reply["expires_s"] == 600
    assert auth._server is None
    assert not any(t.name == "google-oauth" for t in threading.enumerate())
    assert threading.active_count() <= before + 1   # au plus le minuteur d'expiration
    assert auth.status()["pending"] is True
    assert "client_secret" not in json.loads(path.read_text(encoding="utf-8"))


def test_pasted_client_keeps_the_loopback_listener(made):
    auth, _, _, _ = made
    reply = auth.begin(PASTED_ID, PASTED_SECRET)
    query = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(reply["auth_url"]).query))
    assert query["redirect_uri"].startswith("http://127.0.0.1:") and auth._server is not None


# ------------------------------------------------------------------ échange sans secret
def test_scheme_exchange_never_sends_a_client_secret(made):
    auth, net, _, path = made
    _, query = _begin(auth)
    net.reply = (200, TOKENS)
    assert auth.callback({"code": "le-code", "state": query["state"]}) == ""
    form = net.form(0)
    assert "client_secret" not in form
    assert form["client_id"] == ANDROID_ID and form["code"] == "le-code" and form["redirect_uri"] == SCHEME_URI
    assert form["grant_type"] == "authorization_code" and form["code_verifier"]
    assert b"client_secret" not in net.calls[0][3]
    saved = json.loads(path.read_text(encoding="utf-8"))
    assert saved["client_source"] == "builtin" and saved["redirect_mode"] == "scheme"


def test_scheme_exchange_ignores_even_a_secret_passed_by_mistake(made):
    auth, net, _, _ = made
    reply = auth.begin(ANDROID_ID, "GOCSPX-ne-doit-pas-partir", builtin=True, redirect=SCHEME_URI)
    query = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(reply["auth_url"]).query))
    net.reply = (200, TOKENS)
    assert auth.callback({"code": "c", "state": query["state"]}) == ""
    assert b"client_secret" not in net.calls[0][3]


def test_scheme_refresh_never_sends_a_client_secret(made):
    auth, net, clock, _ = made
    _, query = _begin(auth)
    net.reply = (200, TOKENS)
    assert auth.callback({"code": "c", "state": query["state"]}) == ""
    clock.now += 7200
    net.reply = (200, {"access_token": "at-2", "expires_in": 3600})
    assert auth.access_token() == "at-2"
    form = net.form()
    assert form["grant_type"] == "refresh_token" and "client_secret" not in form
    # même si le code du client intégré reçoit un jour un secret, un compte relié par schéma n'en envoie pas
    auth._builtin = lambda: (ANDROID_ID, "GOCSPX-ajoute-plus-tard")
    clock.now += 7200
    assert auth.access_token() == "at-2"
    assert "client_secret" not in net.form()


# ------------------------------------------------------------------ codes de retour
def test_wrong_state_keeps_the_wait_open_and_calls_nothing(made):
    auth, net, _, _ = made
    _, query = _begin(auth)
    assert auth.callback({"code": "c", "state": "faux"}) == "state"
    assert net.calls == [] and auth.status()["pending"] is True
    net.reply = (200, TOKENS)
    assert auth.callback({"code": "c", "state": query["state"]}) == ""


def test_no_pending_and_expired_have_their_own_codes(made):
    auth, net, clock, _ = made
    assert auth.callback({"code": "c", "state": "x"}) == "no_pending"
    _, query = _begin(auth)
    clock.now += 601
    assert auth.callback({"code": "c", "state": query["state"]}) == "expired"
    assert net.calls == [] and auth.status()["pending"] is False
    assert auth.callback({"code": "c", "state": query["state"]}) == "no_pending"


def test_denied_and_missing_code(made):
    auth, net, _, _ = made
    _, query = _begin(auth)
    assert auth.callback({"error": "access_denied", "state": query["state"]}) == "denied"
    assert auth.status()["pending"] is False and net.calls == []
    _, query = _begin(auth)
    assert auth.callback({"state": query["state"]}) == "denied"


def test_exchange_error_codes(made):
    auth, net, _, _ = made
    _, query = _begin(auth)
    net.reply = (400, {"error": "invalid_grant"})
    assert auth.callback({"code": "c", "state": query["state"]}) == "exchange"
    _, query = _begin(auth)
    net.reply = (401, {"error": "invalid_client"})
    assert auth.callback({"code": "c", "state": query["state"]}) == "bad_client"
    _, query = _begin(auth)

    def boom(*args):
        raise OSError("hors ligne")

    auth.fetch = boom
    assert auth.callback({"code": "c", "state": query["state"]}) == "network"
    assert auth.status()["error"] == "network"


# ------------------------------------------------------------------ journal
@pytest.mark.parametrize("google_error,logged", [
    ("invalid_grant", "(exchange, invalid_grant)"), ("invalid_request", "(exchange, invalid_request)"),
    ("x" * 60, "(exchange, " + "x" * 40 + ")"), ("Pas Valide!", "(exchange, unknown)")])
def test_exchange_failure_logs_google_error_field_only(made, caplog, google_error, logged):
    auth, net, _, _ = made
    _, query = _begin(auth)
    net.reply = (400, {"error": google_error, "error_description": "SECRET-DESCRIPTION le-code-secret"})
    caplog.set_level(logging.DEBUG)
    assert auth.callback({"code": "le-code-secret", "state": query["state"]}) == "exchange"
    assert "google : connexion refusée " + logged in caplog.text
    for forbidden in ("SECRET-DESCRIPTION", "le-code-secret", "rt-1", query["state"]):
        assert forbidden not in caplog.text


def test_exchange_failure_without_error_field_logs_only_the_code(made, caplog):
    auth, net, _, _ = made
    _, query = _begin(auth)
    net.reply = (200, {"access_token": "a"})
    caplog.set_level(logging.DEBUG)
    assert auth.callback({"code": "c", "state": query["state"]}) == "exchange"
    assert "google : connexion refusée (exchange)" in caplog.text


# ------------------------------------------------------------------ hub et routes
@pytest.fixture
def h(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    yield harness
    harness.close()


def _shipped(monkeypatch):
    monkeypatch.setattr(google_client, "CLIENT_ID", ANDROID_ID)
    monkeypatch.setattr(google_client, "CLIENT_SECRET", "")


def test_status_says_scheme_for_the_builtin_client(h, monkeypatch):
    status, body = h.call("/api/google/status")
    assert status == 200 and body["builtin"] is False and "redirect" not in body
    _shipped(monkeypatch)
    status, body = h.call("/api/google/status")
    assert body["builtin"] is True and body["redirect"] == "scheme"
    assert ANDROID_ID not in json.dumps(body)


def test_builtin_connect_returns_a_scheme_redirect_and_opens_no_listener(h, monkeypatch):
    _shipped(monkeypatch)
    status, body = h.call("/api/google/connect", {})
    assert status == 200
    query = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(body["auth_url"]).query))
    assert query["redirect_uri"] == SCHEME_URI
    assert server.ClovisHandler.google.auth._server is None


def test_pasted_connect_stays_on_loopback(h, monkeypatch):
    _shipped(monkeypatch)
    status, body = h.call("/api/google/connect", {"client_id": PASTED_ID, "client_secret": PASTED_SECRET})
    query = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(body["auth_url"]).query))
    assert status == 200 and query["redirect_uri"].startswith("http://127.0.0.1:")
    assert server.ClovisHandler.google.auth._server is not None


def test_callback_route_full_cycle(h, monkeypatch):
    _shipped(monkeypatch)
    net = Net()
    auth = server.ClovisHandler.google.auth
    auth.fetch = net
    body = h.call("/api/google/connect", {})[1]
    state = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(body["auth_url"]).query))["state"]
    assert h.call("/api/google/callback", {"code": "c", "state": "faux"}) == (200, {"ok": False, "code": "state"})
    net.reply = (200, TOKENS)
    assert h.call("/api/google/callback", {"code": "c", "state": state}) == (200, {"ok": True})
    assert b"client_secret" not in net.calls[0][3]
    assert h.call("/api/google/status")[1]["connected"] is True
    assert h.call("/api/google/callback", {"code": "c", "state": state}) == (200, {"ok": False, "code": "no_pending"})


def test_callback_route_reports_denied_and_exchange(h, monkeypatch):
    _shipped(monkeypatch)
    auth = server.ClovisHandler.google.auth
    auth.fetch = Net()
    for payload, code in (({"error": "access_denied"}, "denied"), ({"code": "c"}, "exchange")):
        body = h.call("/api/google/connect", {})[1]
        state = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(body["auth_url"]).query))["state"]
        auth.fetch.reply = (400, {"error": "invalid_grant"})
        assert h.call("/api/google/callback", {**payload, "state": state}) == (200, {"ok": False, "code": code})


@pytest.mark.parametrize("bad", [
    {}, {"code": "c"}, {"state": ""}, {"state": 5}, {"state": "s", "code": 7}, {"state": "s", "error": ["x"]},
    {"state": "s" * 2049}, {"state": "s", "code": "c" * 2049}, {"state": "s", "error": "e" * 2049}])
def test_callback_route_refuses_an_invalid_body(h, bad):
    assert h.call("/api/google/callback", bad)[0] == 400


def test_callback_route_accepts_the_bounds(h):
    status, body = h.call("/api/google/callback", {"state": "s" * 2048, "code": "c" * 2048, "error": "e" * 2048})
    assert status == 200 and body == {"ok": False, "code": "no_pending"}


def test_callback_route_needs_the_pairing_key(h):
    assert h.call("/api/google/callback", {"state": "s"}, key=None)[0] == 401
    assert h.call("/api/google/callback", {"state": "s"}, key="mauvaise")[0] == 401


def test_callback_never_logs_the_code_the_state_or_the_uri(h, monkeypatch, caplog):
    _shipped(monkeypatch)
    auth = server.ClovisHandler.google.auth
    auth.fetch = Net()
    auth.fetch.reply = (400, {"error": "invalid_grant"})
    caplog.set_level(logging.DEBUG)
    body = h.call("/api/google/connect", {})[1]
    state = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(body["auth_url"]).query))["state"]
    h.call("/api/google/callback", {"code": "CODE-TRES-SECRET-42", "state": state})
    assert "CODE-TRES-SECRET-42" not in caplog.text and state not in caplog.text and "oauth2redirect" not in caplog.text


# ------------------------------------------------------------------ reprise 1.50 : défauts des relectures
def test_real_timer_expiry_reports_expired_then_no_pending(made, caplog):
    auth, net, _, _ = made
    _, query = _begin(auth)
    caplog.set_level(logging.DEBUG)
    auth._expire()   # ce que fait le minuteur de 600 s (l'horloge simulée ne le déclenche jamais)
    status = auth.status()
    assert status["pending"] is False and status["error"] == "expired"
    assert "google : connexion refusée (expired)" in caplog.text
    assert auth.callback({"code": "c", "state": "autre"}) == "no_pending" and auth.status()["error"] == "expired"
    assert auth.callback({"code": "c", "state": query["state"]}) == "expired"
    assert auth.callback({"code": "c", "state": query["state"]}) == "no_pending"
    assert auth.status()["error"] == "expired" and net.calls == []


def test_expire_without_pending_changes_nothing(made):
    auth, _, _, _ = made
    auth._expire()
    assert auth.status()["error"] == ""


def test_expired_state_is_forgotten_by_begin_and_disconnect(made):
    auth, _, _, _ = made
    _, old = _begin(auth)
    auth._expire()
    _, fresh = _begin(auth)
    assert auth.status()["error"] == "" and auth.callback({"state": old["state"], "code": "c"}) == "state"
    auth._expire()
    auth.disconnect()
    assert auth.callback({"state": fresh["state"], "code": "c"}) == "no_pending"


def test_expiry_after_a_forged_state_shows_expired_not_state(made):
    auth, _, _, _ = made
    _begin(auth)
    assert auth.callback({"code": "c", "state": "forge"}) == "state"
    assert auth.status()["error"] == ""   # un retour forgé n'écrase rien
    auth._expire()
    assert auth.status()["error"] == "expired"


def test_forged_returns_do_not_touch_the_error_and_log_once_per_wait(made, caplog):
    auth, net, clock, _ = made
    caplog.set_level(logging.DEBUG)
    for _ in range(5):
        assert auth.callback({"code": "c", "state": "x"}) == "no_pending"   # rien en attente
    assert auth.status()["error"] == "" and caplog.text.count("(no_pending)") == 1
    clock.now += 61
    auth.callback({"code": "c", "state": "x"})
    assert caplog.text.count("(no_pending)") == 2
    _begin(auth)
    caplog.clear()
    for _ in range(5):
        assert auth.callback({"code": "c", "state": "faux"}) == "state"
    assert auth.status()["error"] == "" and caplog.text.count("(state)") == 1 and net.calls == []


def test_a_duplicate_return_keeps_the_real_failure(made):
    auth, net, _, _ = made
    _, query = _begin(auth)
    net.reply = (400, {"error": "invalid_grant"})
    assert auth.callback({"code": "c", "state": query["state"]}) == "exchange"
    assert auth.callback({"code": "c", "state": query["state"]}) == "no_pending"
    assert auth.status()["error"] == "exchange"


def test_bad_client_exchange_is_logged_as_exchange_with_google_error(made, caplog):
    auth, net, _, _ = made
    _, query = _begin(auth)
    net.reply = (401, {"error": "invalid_client"})
    caplog.set_level(logging.DEBUG)
    assert auth.callback({"code": "c", "state": query["state"]}) == "bad_client"
    assert "google : connexion refusée (exchange, invalid_client)" in caplog.text


# ------------------------------------------------------------------ client intégré en loopback (comportement 1.49)
def _loopback_builtin(monkeypatch, mode="loopback"):
    monkeypatch.setattr(google_client, "CLIENT_ID", PASTED_ID)
    monkeypatch.setattr(google_client, "CLIENT_SECRET", PASTED_SECRET)
    monkeypatch.setattr(google_client, "REDIRECT_MODE", mode)


def test_builtin_client_in_loopback_mode_keeps_the_149_behaviour(h, monkeypatch):
    _loopback_builtin(monkeypatch)
    status = h.call("/api/google/status")[1]
    assert status["builtin"] is True and status["redirect"] == "loopback"
    auth = server.ClovisHandler.google.auth
    net = Net()
    auth.fetch = net
    body = h.call("/api/google/connect", {})[1]
    query = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(body["auth_url"]).query))
    assert query["redirect_uri"].startswith("http://127.0.0.1:") and auth._server is not None
    net.reply = (200, TOKENS)
    assert auth.handle_callback({"code": "c", "state": query["state"]}) is True
    assert net.form(0)["client_secret"] == PASTED_SECRET
    saved = json.loads(auth.path.read_text(encoding="utf-8"))
    assert "client_secret" not in saved and saved["client_source"] == "builtin" and "redirect_mode" not in saved


def test_unknown_redirect_mode_falls_back_to_loopback(h, monkeypatch):
    _loopback_builtin(monkeypatch, mode="inconnu")
    assert server.ClovisHandler.google._redirect_mode() == "loopback"
    assert h.call("/api/google/status")[1]["redirect"] == "loopback"


# ------------------------------------------------------------------ cohérence schéma Python / manifeste / classe Java
def test_shipped_scheme_matches_the_manifest_and_the_java_class():
    import re
    from pathlib import Path
    root = Path(__file__).resolve().parent.parent / "android"
    manifest = (root / "AndroidManifest.xml").read_text(encoding="utf-8")
    block = re.search(r'<activity\s[^>]*android:name="\.OAuthRedirectActivity".*?</activity>', manifest, re.S).group(0)
    manifest_scheme = re.search(r'android:scheme="([^"]+)"', block).group(1)
    java = (root / "src/app/clovis/pocket/OAuthReturn.java").read_text(encoding="utf-8")
    java_scheme = re.search(r'SCHEME\s*=\s*"([^"]+)"', java).group(1)
    java_path = re.search(r'PATH\s*=\s*"([^"]+)"', java).group(1)
    expected = google_client.redirect_uri(ANDROID_ID)
    assert manifest_scheme == java_scheme
    assert java_scheme + ":" + java_path == expected


def test_shipped_oauth_activity_only_forwards_a_valid_return():
    from pathlib import Path
    src = (Path(__file__).resolve().parent.parent / "android/src/app/clovis/pocket/OAuthRedirectActivity.java").read_text(encoding="utf-8")
    guard = src.index("if (result == null)")
    assert guard < src.index("startActivity(back)") and guard < src.index("new Thread(")
    assert "finish();\n            return;" in src[guard:guard + 200]


def test_build_script_injects_oauth_scheme_into_manifest_and_java():
    from pathlib import Path
    build = (Path(__file__).resolve().parent.parent / "android/build.sh").read_text(encoding="utf-8")
    assert "OAuthReturn.java" in build
    assert "$OAUTH_JAVA_DIR/OAuthReturn.java" in build
    assert "javap" in build and "app.clovis.pocket.OAuthReturn" in build
