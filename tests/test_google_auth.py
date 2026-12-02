"""Connexion Google : OAuth code + PKCE, rafraîchissement, révocation, fichier privé. Aucun réseau : `fetch` simulé."""
from __future__ import annotations

import base64
import hashlib
import json
import urllib.parse
import urllib.request

import pytest

from clovis import google_auth
from clovis.google_auth import GoogleAuth, GoogleError

CLIENT_ID = "123456789012-abcdefgh12345678.apps.googleusercontent.com"
SECRET = "GOCSPX-secret-value"


class Clock:
    def __init__(self, now: float = 1_000_000.0) -> None:
        self.now = now

    def __call__(self) -> float:
        return self.now


class Net:
    """Réponses programmées par URL ; garde les appels."""

    def __init__(self) -> None:
        self.calls: list[tuple[str, str, dict, bytes | None]] = []
        self.replies: dict[str, list[tuple[int, dict]]] = {}

    def add(self, url: str, status: int, body: dict) -> None:
        self.replies.setdefault(url, []).append((status, body))

    def __call__(self, method, url, headers, body, timeout):
        self.calls.append((method, url, headers, body))
        queue = self.replies.get(url)
        if not queue:
            return 404, b"{}"
        status, payload = queue.pop(0) if len(queue) > 1 else queue[0]
        return status, json.dumps(payload).encode()


@pytest.fixture
def made(tmp_path):
    net, clock = Net(), Clock()
    auth = GoogleAuth(tmp_path / "google.json", net, clock)
    yield auth, net, clock, tmp_path / "google.json"
    auth.close()


def _begin(auth):
    reply = auth.begin(CLIENT_ID, SECRET)
    query = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(reply["auth_url"]).query))
    return reply, query


def _tokens(**over):
    base = {"access_token": "at-1", "refresh_token": "rt-1", "expires_in": 3600, "scope": " ".join(google_auth.SCOPES)}
    base.update(over)
    return base


def test_begin_builds_pkce_url(made):
    auth, _, _, _ = made
    reply, query = _begin(auth)
    assert reply["expires_s"] == 600
    assert reply["auth_url"].startswith("https://accounts.google.com/")
    assert query["client_id"] == CLIENT_ID and query["response_type"] == "code"
    assert query["code_challenge_method"] == "S256"
    assert query["redirect_uri"].startswith("http://127.0.0.1:") and query["redirect_uri"].endswith("/oauth")
    assert query["scope"].split() == list(google_auth.SCOPES)
    assert query["access_type"] == "offline"
    status = auth.status()
    assert status["pending"] is True and status["connected"] is False and status["client_set"] is True


@pytest.mark.parametrize("client_id,secret", [
    ("pas-un-id", SECRET), ("", ""), (CLIENT_ID, "a b"), (CLIENT_ID, "x" * 101), (CLIENT_ID.upper(), SECRET)])
def test_begin_rejects_bad_client(made, client_id, secret):
    auth, _, _, _ = made
    with pytest.raises(GoogleError) as error:
        auth.begin(client_id, secret)
    assert error.value.code == "bad_client"


def test_callback_exchanges_code_with_verifier(made):
    auth, net, clock, path = made
    _, query = _begin(auth)
    net.add(google_auth.TOKEN_URL, 200, _tokens())
    assert auth.handle_callback({"code": "the-code", "state": query["state"]}) is True
    method, url, _, body = net.calls[0]
    form = dict(urllib.parse.parse_qsl(body.decode()))
    assert (method, url) == ("POST", google_auth.TOKEN_URL)
    assert form["code"] == "the-code" and form["grant_type"] == "authorization_code"
    assert form["client_secret"] == SECRET and form["redirect_uri"] == query["redirect_uri"]
    digest = base64.urlsafe_b64encode(hashlib.sha256(form["code_verifier"].encode()).digest()).rstrip(b"=").decode()
    assert digest == query["code_challenge"]
    status = auth.status()
    assert status["connected"] is True and status["pending"] is False and status["error"] == ""
    assert status["since"] == int(clock.now) and len(status["scopes"]) == 3
    assert "rt-1" not in json.dumps(status) and SECRET not in json.dumps(status)
    saved = json.loads(path.read_text(encoding="utf-8"))
    assert saved["refresh_token"] == "rt-1" and saved["gmail"] == {}


def test_callback_refuses_wrong_state_and_keeps_pending(made):
    auth, net, _, _ = made
    _, query = _begin(auth)
    assert auth.handle_callback({"code": "c", "state": "faux"}) is False
    assert auth.status()["error"] == "state" and auth.status()["pending"] is True
    assert net.calls == []
    net.add(google_auth.TOKEN_URL, 200, _tokens())
    assert auth.handle_callback({"code": "c", "state": query["state"]}) is True


def test_callback_denied_and_exchange_errors(made):
    auth, net, _, _ = made
    _, query = _begin(auth)
    assert auth.handle_callback({"error": "access_denied", "state": query["state"]}) is False
    assert auth.status()["error"] == "denied" and auth.status()["pending"] is False
    _, query = _begin(auth)
    net.add(google_auth.TOKEN_URL, 400, {"error": "invalid_grant"})
    assert auth.handle_callback({"code": "c", "state": query["state"]}) is False
    assert auth.status()["error"] == "exchange"
    _, query = _begin(auth)
    net.replies[google_auth.TOKEN_URL] = [(401, {"error": "invalid_client"})]
    assert auth.handle_callback({"code": "c", "state": query["state"]}) is False
    assert auth.status()["error"] == "bad_client"


def test_callback_without_refresh_token_is_exchange_error(made):
    auth, net, _, _ = made
    _, query = _begin(auth)
    net.add(google_auth.TOKEN_URL, 200, {"access_token": "a", "expires_in": 3600})
    assert auth.handle_callback({"code": "c", "state": query["state"]}) is False
    assert auth.connected() is False and auth.status()["error"] == "exchange"


def test_pending_expires_after_600_s(made):
    auth, net, clock, _ = made
    _, query = _begin(auth)
    clock.now += 601
    assert auth.status()["pending"] is False
    assert auth.handle_callback({"code": "c", "state": query["state"]}) is False
    assert net.calls == []


def test_network_failure_is_network_code(tmp_path):
    def boom(*args):
        raise OSError("hors ligne")

    auth = GoogleAuth(tmp_path / "g.json", boom, Clock())
    try:
        _, query = _begin(auth)
        assert auth.handle_callback({"code": "c", "state": query["state"]}) is False
        assert auth.status()["error"] == "network"
    finally:
        auth.close()


def _connect(auth, net):
    _, query = _begin(auth)
    net.add(google_auth.TOKEN_URL, 200, _tokens())
    assert auth.handle_callback({"code": "c", "state": query["state"]})
    net.calls.clear()
    net.replies.clear()


def test_begin_when_connected_is_deja(made):
    auth, net, _, _ = made
    _connect(auth, net)
    with pytest.raises(GoogleError) as error:
        auth.begin(CLIENT_ID, SECRET)
    assert error.value.code == "deja"


def test_access_token_cached_then_refreshed(made):
    auth, net, clock, _ = made
    _connect(auth, net)
    assert auth.access_token() == "at-1" and net.calls == []
    clock.now += 3600 - 30  # moins de 60 s avant l'échéance
    net.add(google_auth.TOKEN_URL, 200, {"access_token": "at-2", "expires_in": 3600})
    assert auth.access_token() == "at-2"
    form = dict(urllib.parse.parse_qsl(net.calls[0][3].decode()))
    assert form["grant_type"] == "refresh_token" and form["refresh_token"] == "rt-1"
    assert auth.access_token() == "at-2" and len(net.calls) == 1


def test_refresh_revoked_and_not_connected(made):
    auth, net, clock, _ = made
    with pytest.raises(GoogleError) as error:
        auth.access_token()
    assert error.value.code == "not_connected"
    _connect(auth, net)
    clock.now += 4000
    net.add(google_auth.TOKEN_URL, 400, {"error": "invalid_grant"})
    with pytest.raises(GoogleError) as error:
        auth.access_token()
    assert error.value.code == "revoked" and auth.status()["error"] == "revoked"


def test_disconnect_revokes_and_erases(made):
    auth, net, _, path = made
    _connect(auth, net)
    net.add(google_auth.REVOKE_URL, 200, {})
    assert auth.disconnect() is True
    assert not path.exists() and auth.connected() is False
    assert dict(urllib.parse.parse_qsl(net.calls[0][3].decode())) == {"token": "rt-1"}


def test_disconnect_erases_even_if_revocation_fails(made):
    auth, net, _, path = made
    _connect(auth, net)
    net.add(google_auth.REVOKE_URL, 400, {})
    assert auth.disconnect() is False and not path.exists()
    assert auth.disconnect() is False  # déjà déconnecté : sans erreur


def test_gmail_state_roundtrip_needs_connection(made):
    auth, net, _, path = made
    with pytest.raises(GoogleError):
        auth.save_gmail_state({"history_id": "1"})
    _connect(auth, net)
    auth.save_gmail_state({"history_id": "42", "sorted": []})
    assert auth.gmail_state() == {"history_id": "42", "sorted": []}
    assert json.loads(path.read_text(encoding="utf-8"))["refresh_token"] == "rt-1"


def test_api_json_checks_host_and_maps_errors(made):
    auth, net, _, _ = made
    _connect(auth, net)
    with pytest.raises(GoogleError) as error:
        google_auth.api_json(auth, "GET", "https://exemple.org/x")
    assert error.value.code == "network" and net.calls == []
    with pytest.raises(GoogleError) as error:
        google_auth.api_json(auth, "GET", "http://www.googleapis.com/x")
    assert error.value.code == "network"
    url = "https://www.googleapis.com/x"
    net.add(url, 429, {})
    with pytest.raises(GoogleError) as error:
        google_auth.api_json(auth, "GET", url)
    assert error.value.code == "quota"
    net.replies[url] = [(500, {})]
    with pytest.raises(GoogleError) as error:
        google_auth.api_json(auth, "GET", url)
    assert error.value.code == "http_500"
    net.replies[url] = [(404, {"a": 1})]
    assert google_auth.api_json(auth, "GET", url, allow=(404,)) == (404, {"a": 1})
    assert net.calls[-1][2]["Authorization"] == "Bearer at-1"


def test_api_json_retries_once_after_401(made):
    auth, net, _, _ = made
    _connect(auth, net)
    url = "https://www.googleapis.com/x"
    net.add(url, 401, {})
    net.add(url, 200, {"ok": True})
    net.add(google_auth.TOKEN_URL, 200, {"access_token": "at-9", "expires_in": 3600})
    assert google_auth.api_json(auth, "GET", url) == (200, {"ok": True})
    assert net.calls[-1][2]["Authorization"] == "Bearer at-9"


def test_the_google_opener_never_follows_a_redirect_so_the_token_stays_home():
    import threading
    import urllib.error
    import urllib.request
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
    seen = []

    class Target(BaseHTTPRequestHandler):
        def do_GET(self):
            seen.append(self.headers.get("Authorization"))
            self.send_response(200)
            self.send_header("Content-Length", "0")
            self.end_headers()

        def log_message(self, *_):
            pass

    target = ThreadingHTTPServer(("127.0.0.1", 0), Target)
    target_url = "http://localhost:%d/vole" % target.server_address[1]

    class Redirect(BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(302)
            self.send_header("Location", target_url)
            self.send_header("Content-Length", "0")
            self.end_headers()

        def log_message(self, *_):
            pass

    start = ThreadingHTTPServer(("127.0.0.1", 0), Redirect)
    for server in (target, start):
        threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        request = urllib.request.Request("http://127.0.0.1:%d/x" % start.server_address[1],
                                         headers={"Authorization": "Bearer secret-token"})
        with pytest.raises(urllib.error.HTTPError) as caught:
            google_auth._OPENER.open(request, timeout=3)
        assert caught.value.code == 302
        caught.value.close()
        assert seen == []
    finally:
        for server in (target, start):
            server.shutdown()
            server.server_close()


def test_http_fetch_refuses_foreign_host():
    with pytest.raises(OSError):
        google_auth.http_fetch("GET", "https://exemple.org/", {}, None, 1.0)
    with pytest.raises(OSError):
        google_auth.http_fetch("GET", "http://oauth2.googleapis.com/token", {}, None, 1.0)


def test_loopback_listener_serves_fixed_pages(made):
    """L'écouteur 127.0.0.1 répond par des pages fixes (aucune requête vers Internet)."""
    auth, net, _, _ = made
    _, query = _begin(auth)
    base = query["redirect_uri"]
    with pytest.raises(urllib.error.HTTPError) as refused:
        urllib.request.urlopen(base + "?code=x&state=faux", timeout=5)  # noqa: S310
    assert refused.value.code == 400 and b"Connexion refus" in refused.value.read()
    net.add(google_auth.TOKEN_URL, 200, _tokens())
    with urllib.request.urlopen(f"{base}?code=x&state={query['state']}", timeout=5) as page:  # noqa: S310
        assert page.status == 200 and b"Compte reli" in page.read()
    assert auth.connected() is True


def test_secret_never_logged(made, caplog):
    auth, net, _, _ = made
    with caplog.at_level("DEBUG"):
        _connect(auth, net)
        auth.access_token()
        net.add(google_auth.REVOKE_URL, 200, {})
        auth.disconnect()
    text = caplog.text
    assert SECRET not in text and "rt-1" not in text and "at-1" not in text
    assert "google : connecté (3 portées)" in text and "google : déconnecté (révocation oui)" in text


# ------------------------------------------------------------------ reprise 1.49 : secret du client intégré
BUILTIN_ID = "987654321098-builtinclient0001.apps.googleusercontent.com"


def _connect_builtin(tmp_path, current):
    net, clock = Net(), Clock()
    auth = GoogleAuth(tmp_path / "google.json", net, clock, builtin=lambda: current["value"])
    reply = auth.begin(BUILTIN_ID, current["value"][1], builtin=True)
    query = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(reply["auth_url"]).query))
    net.add(google_auth.TOKEN_URL, 200, _tokens())
    assert auth.handle_callback({"code": "c", "state": query["state"]}) is True
    return auth, net, clock


def test_builtin_secret_is_used_for_the_exchange_but_never_written_to_the_file(tmp_path):
    current = {"value": (BUILTIN_ID, "GOCSPX-integre-v1")}
    auth, net, _ = _connect_builtin(tmp_path, current)
    form = dict(urllib.parse.parse_qsl(net.calls[0][3].decode()))
    assert form["client_secret"] == "GOCSPX-integre-v1"
    text = (tmp_path / "google.json").read_text(encoding="utf-8")
    saved = json.loads(text)
    assert "GOCSPX-integre-v1" not in text and "client_secret" not in saved
    assert saved["client_id"] == BUILTIN_ID and saved["client_source"] == "builtin"
    auth.close()


def test_a_builtin_secret_changed_in_the_code_reaches_an_account_already_linked(tmp_path):
    current = {"value": (BUILTIN_ID, "GOCSPX-integre-v1")}
    auth, net, clock = _connect_builtin(tmp_path, current)
    current["value"] = (BUILTIN_ID, "GOCSPX-integre-v2")       # secret changé dans google_client.py
    clock.now += 7200
    net.replies[google_auth.TOKEN_URL] = [(200, {"access_token": "at-2", "expires_in": 3600})]
    assert auth.access_token() == "at-2"
    form = dict(urllib.parse.parse_qsl(net.calls[-1][3].decode()))
    assert form["client_secret"] == "GOCSPX-integre-v2" and form["grant_type"] == "refresh_token"
    auth.close()


def test_a_builtin_whose_identifier_changed_refreshes_without_any_secret(tmp_path):
    current = {"value": (BUILTIN_ID, "GOCSPX-integre-v1")}
    auth, net, clock = _connect_builtin(tmp_path, current)
    current["value"] = None                                     # intégré retiré du code
    clock.now += 7200
    net.replies[google_auth.TOKEN_URL] = [(200, {"access_token": "at-3", "expires_in": 3600})]
    assert auth.access_token() == "at-3"
    assert "client_secret" not in dict(urllib.parse.parse_qsl(net.calls[-1][3].decode()))
    auth.close()


def test_a_pasted_secret_is_still_kept_in_the_file_and_replaces_an_old_builtin_entry(made):
    auth, net, _, path = made
    path.write_text(json.dumps({"version": 1, "client_id": BUILTIN_ID, "client_source": "builtin"}), encoding="utf-8")
    _, query = _begin(auth)
    net.add(google_auth.TOKEN_URL, 200, _tokens())
    assert auth.handle_callback({"code": "c", "state": query["state"]}) is True
    saved = json.loads(path.read_text(encoding="utf-8"))
    assert saved["client_secret"] == SECRET and saved["client_source"] == "colle" and saved["client_id"] == CLIENT_ID
