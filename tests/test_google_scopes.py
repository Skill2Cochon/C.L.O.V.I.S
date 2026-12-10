"""1.51 : portées Google par service et consentement supplémentaire (Drive, lecture seule). Aucun réseau."""
from __future__ import annotations

import json
import logging
import urllib.parse

import pytest

from clovis import google_auth, google_client, server
from clovis.google_auth import GoogleAuth, GoogleError
from tests import notif_harness as nh

ANDROID_ID = "123456789012-exempleexempleexempleexempleexem.apps.googleusercontent.com"
SCHEME_URI = "com.googleusercontent.apps.123456789012-exempleexempleexempleexempleexem:/oauth2redirect"
PASTED_ID = "123456789012-abcdefgh12345678.apps.googleusercontent.com"
DRIVE = "https://www.googleapis.com/auth/drive.readonly"
DRIVEFILE = "https://www.googleapis.com/auth/drive.file"
BASE = list(google_auth.SCOPES)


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


BASE_TOKENS = {"access_token": "at-1", "refresh_token": "rt-1", "expires_in": 3600, "scope": " ".join(BASE)}
EXTRA_TOKENS = {"access_token": "at-2", "expires_in": 3600, "scope": " ".join([*BASE, DRIVE])}


def query_of(url: str) -> dict:
    return dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(url).query))


@pytest.fixture
def linked(tmp_path):
    """Compte déjà relié par le client intégré (mode scheme), sans le Drive."""
    net, clock = Net(), Clock()
    auth = GoogleAuth(tmp_path / "google.json", net, clock, builtin=lambda: (ANDROID_ID, ""))
    reply = auth.begin(ANDROID_ID, "", builtin=True, redirect=SCHEME_URI)
    net.reply = (200, BASE_TOKENS)
    assert auth.callback({"code": "c", "state": query_of(reply["auth_url"])["state"]}) == ""
    net.calls.clear()
    yield auth, net, clock, tmp_path / "google.json"
    auth.close()


def begin_drive(auth):
    reply = auth.begin_extra("drive", ANDROID_ID, SCHEME_URI)
    return reply, query_of(reply["auth_url"])


# ---------------------------------------------------------------- registre
def test_registry_keeps_the_first_connection_scopes_unchanged():
    assert google_auth.SCOPES == tuple(BASE)
    assert google_auth.BASE_SERVICES == ("gmail", "calendar", "tasks")
    assert google_auth.SCOPES_BY_SERVICE["drive"] == (DRIVE,)
    assert set(google_auth.SCOPES_BY_SERVICE) == {
        "gmail", "calendar", "tasks", "drive", "drivefile", "profile", "contacts", "youtube", "calendar_list",
    }
    assert google_auth.SCOPES_BY_SERVICE["drivefile"] == (DRIVEFILE,)
    assert {"gmail", "calendar", "calendar_list", "agenda", "tasks", "drive", "drivefile", "profile", "contacts", "youtube"} == set(google_auth.EXTRA_SERVICES)
    # 2.0 : les portées vérifiables gratuitement sans audit CASA n'incluent jamais gmail ni drive.readonly
    assert all(google_auth.SCOPE_TIERS[s] != "restricted" for s in google_auth.VERIFIED_SERVICES)
    assert "gmail" not in google_auth.VERIFIED_SERVICES and "drive" not in google_auth.VERIFIED_SERVICES
    assert set(google_auth.KNOWN_SCOPES) >= {*BASE, DRIVE, DRIVEFILE}


def test_the_first_connection_never_asks_for_the_drive(tmp_path):
    auth = GoogleAuth(tmp_path / "g.json", Net(), Clock(), builtin=lambda: (ANDROID_ID, ""))
    try:
        reply = auth.begin(ANDROID_ID, "", builtin=True, redirect=SCHEME_URI)
        assert DRIVE not in query_of(reply["auth_url"])["scope"].split()
    finally:
        auth.close()


def test_status_lists_services(linked):
    auth, *_ = linked
    status = auth.status()
    assert status["services"] == {
        "gmail": True, "calendar": True, "tasks": True, "drive": False, "drivefile": False,
        "profile": False, "contacts": False, "youtube": False, "calendar_list": False,
    }
    assert status["extra_pending"] == "" and status["extra_error"] == "" and status["pending"] is False
    assert auth.has_scope("gmail") and not auth.has_scope("drive") and not auth.has_scope("inconnu")


def test_a_late_scope_in_the_base_return_is_kept_when_known(tmp_path):
    net = Net()
    auth = GoogleAuth(tmp_path / "g.json", net, Clock(), builtin=lambda: (ANDROID_ID, ""))
    try:
        reply = auth.begin(ANDROID_ID, "", builtin=True, redirect=SCHEME_URI)
        net.reply = (200, {**BASE_TOKENS, "scope": " ".join([*BASE, DRIVE, "https://exemple.invalid/x"])})
        assert auth.callback({"code": "c", "state": query_of(reply["auth_url"])["state"]}) == ""
        assert auth.status()["scopes"] == [*BASE, DRIVE]
    finally:
        auth.close()


# ---------------------------------------------------------------- begin_extra
def test_begin_extra_asks_only_for_the_drive_and_includes_granted_scopes(linked):
    auth, *_ = linked
    reply, query = begin_drive(auth)
    assert reply["expires_s"] == google_auth.PENDING_S
    assert query["scope"] == DRIVE and query["include_granted_scopes"] == "true"
    assert query["access_type"] == "offline" and query["prompt"] == "consent"
    assert query["code_challenge_method"] == "S256" and query["redirect_uri"] == SCHEME_URI
    assert query["client_id"] == ANDROID_ID and "client_secret" not in query and query["state"]
    status = auth.status()
    assert status["extra_pending"] == "drive" and status["pending"] is False and status["connected"] is True
    assert auth._server is None   # aucun écouteur loopback


def test_begin_extra_needs_a_linked_account(tmp_path):
    auth = GoogleAuth(tmp_path / "g.json", Net(), Clock(), builtin=lambda: (ANDROID_ID, ""))
    with pytest.raises(GoogleError) as error:
        auth.begin_extra("drive", ANDROID_ID, SCHEME_URI)
    assert error.value.code == "not_connected"


def test_begin_extra_needs_the_builtin_scheme_client(tmp_path):
    net = Net()
    auth = GoogleAuth(tmp_path / "g.json", net, Clock())
    try:
        reply = auth.begin(PASTED_ID, "secret", builtin=False)   # client collé : boucle locale
        net.reply = (200, BASE_TOKENS)
        assert auth.handle_callback({"code": "c", "state": query_of(reply["auth_url"])["state"]})
        with pytest.raises(GoogleError) as error:
            auth.begin_extra("drive", PASTED_ID, SCHEME_URI)
        assert error.value.code == "bad_client"
    finally:
        auth.close()


def test_begin_extra_refuses_an_unknown_service_or_another_client(linked):
    auth, *_ = linked
    for service, client in (("inconnu", ANDROID_ID), ("drive", PASTED_ID)):
        with pytest.raises(GoogleError) as error:
            auth.begin_extra(service, client, SCHEME_URI)
        assert error.value.code == "bad_client"


# ---------------------------------------------------------------- retour
def test_a_good_return_merges_scopes_and_keeps_the_refresh_token(linked):
    auth, net, _, path = linked
    _, query = begin_drive(auth)
    net.reply = (200, EXTRA_TOKENS)   # pas de refresh_token rendu
    assert auth.callback({"code": "c2", "state": query["state"]}) == ""
    form = dict(urllib.parse.parse_qsl(net.calls[0][3].decode()))
    assert form["grant_type"] == "authorization_code" and "client_secret" not in form
    data = json.loads(path.read_text(encoding="utf-8"))
    assert data["scopes"] == [*BASE, DRIVE] and data["refresh_token"] == "rt-1" and data["access_token"] == "at-2"
    status = auth.status()
    assert status["services"]["drive"] is True and status["extra_pending"] == "" and status["extra_error"] == ""
    assert auth.has_scope("drive")


def test_drop_scope_forgets_only_the_drive_and_keeps_the_account(linked):
    auth, net, _, path = linked
    _, query = begin_drive(auth)
    net.reply = (200, EXTRA_TOKENS)
    assert auth.callback({"code": "c2", "state": query["state"]}) == ""
    auth.drop_scope("drive")
    data = json.loads(path.read_text(encoding="utf-8"))
    assert data["scopes"] == list(BASE) and data["refresh_token"] == "rt-1"
    assert auth.status()["services"] == {"gmail": True, "calendar": True, "tasks": True, "drive": False, "drivefile": False,
                                         "profile": False, "contacts": False, "youtube": False, "calendar_list": False}
    auth.drop_scope("drive")   # sans effet la seconde fois
    assert auth.has_scope("gmail") and not auth.has_scope("drive")


def test_a_returned_refresh_token_replaces_the_old_one(linked):
    auth, net, _, path = linked
    _, query = begin_drive(auth)
    net.reply = (200, {**EXTRA_TOKENS, "refresh_token": "rt-2"})
    assert auth.callback({"code": "c2", "state": query["state"]}) == ""
    assert json.loads(path.read_text(encoding="utf-8"))["refresh_token"] == "rt-2"


def test_drivefile_cycle_and_its_own_drop(linked):
    """19.5 : `drivefile` demande drive.file seul, s'ajoute sans toucher au reste et se retire seul."""
    auth, net, _, path = linked
    reply = auth.begin_extra("drivefile", ANDROID_ID, SCHEME_URI)
    query = query_of(reply["auth_url"])
    assert query["scope"] == DRIVEFILE and query["include_granted_scopes"] == "true"
    assert auth.status()["extra_pending"] == "drivefile"
    net.reply = (200, {**EXTRA_TOKENS, "scope": " ".join([*BASE, DRIVEFILE])})
    assert auth.callback({"code": "c3", "state": query["state"]}) == ""
    data = json.loads(path.read_text(encoding="utf-8"))
    assert data["scopes"] == [*BASE, DRIVEFILE]
    assert auth.has_scope("drivefile") and not auth.has_scope("drive")
    auth.drop_scope("drivefile")
    data = json.loads(path.read_text(encoding="utf-8"))
    assert data["scopes"] == list(BASE) and not auth.has_scope("drivefile") and auth.has_scope("gmail")
    auth.drop_scope("drivefile")   # sans effet la seconde fois


def test_drivefile_refusal_leaves_drive_alone(linked):
    auth, net, _, _ = linked
    query = query_of(auth.begin_extra("drivefile", ANDROID_ID, SCHEME_URI)["auth_url"])
    net.reply = (200, {**EXTRA_TOKENS, "scope": " ".join(BASE)})   # case décochée
    assert auth.callback({"code": "c3", "state": query["state"]}) == "denied"
    assert auth.status()["extra_error"] == "denied" and not auth.has_scope("drivefile")


def test_a_refusal_erases_nothing_and_never_touches_the_gmail_error(linked):
    auth, net, _, path = linked
    before = path.read_text(encoding="utf-8")
    _, query = begin_drive(auth)
    assert auth.callback({"state": query["state"], "error": "access_denied"}) == "denied"
    assert path.read_text(encoding="utf-8") == before
    status = auth.status()
    assert status["connected"] is True and status["error"] == "" and status["extra_error"] == "denied"
    assert status["services"]["gmail"] is True and status["services"]["drive"] is False


def test_an_exchange_failure_erases_nothing(linked):
    auth, net, _, path = linked
    before = path.read_text(encoding="utf-8")
    _, query = begin_drive(auth)
    net.reply = (400, {"error": "invalid_grant"})
    assert auth.callback({"code": "c2", "state": query["state"]}) == "exchange"
    assert path.read_text(encoding="utf-8") == before
    assert auth.status()["error"] == "" and auth.status()["extra_error"] == "exchange"


def test_a_drive_checkbox_left_unticked_is_a_refusal(linked):
    auth, net, _, path = linked
    before = path.read_text(encoding="utf-8")
    _, query = begin_drive(auth)
    net.reply = (200, {**EXTRA_TOKENS, "scope": " ".join(BASE)})
    assert auth.callback({"code": "c2", "state": query["state"]}) == "denied"
    assert path.read_text(encoding="utf-8") == before and auth.status()["services"]["drive"] is False


def test_a_forged_state_keeps_the_wait_open(linked):
    auth, net, _, _ = linked
    _, query = begin_drive(auth)
    assert auth.callback({"code": "c2", "state": "faux"}) == "state"
    assert auth.status()["extra_pending"] == "drive" and not net.calls
    net.reply = (200, EXTRA_TOKENS)
    assert auth.callback({"code": "c2", "state": query["state"]}) == ""


def test_expiry_goes_to_extra_error_not_to_the_gmail_error(linked):
    auth, net, clock, _ = linked
    _, query = begin_drive(auth)
    clock.now += google_auth.PENDING_S + 1
    assert auth.callback({"code": "c2", "state": query["state"]}) == "expired"
    status = auth.status()
    assert status["error"] == "" and status["extra_error"] == "expired" and status["connected"] is True


def test_a_new_attempt_clears_the_previous_extra_error(linked):
    auth, net, _, _ = linked
    _, query = begin_drive(auth)
    auth.callback({"state": query["state"], "error": "access_denied"})
    begin_drive(auth)
    assert auth.status()["extra_error"] == "" and auth.status()["extra_pending"] == "drive"


def test_logs_carry_codes_only(linked, caplog):
    auth, net, _, _ = linked
    caplog.set_level(logging.INFO, logger="clovis.google")
    _, query = begin_drive(auth)
    auth.callback({"state": query["state"], "error": "access_denied"})
    text = " ".join(r.getMessage() for r in caplog.records)
    assert "accès supplémentaire commencé (drive)" in text and "accès drive refusé (denied)" in text
    assert query["state"] not in text and ANDROID_ID not in text


# ---------------------------------------------------------------- hub et routes
@pytest.fixture
def h(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    yield harness
    harness.close()


def _shipped(monkeypatch):
    monkeypatch.setattr(google_client, "CLIENT_ID", ANDROID_ID)
    monkeypatch.setattr(google_client, "CLIENT_SECRET", "")


def _link(h, monkeypatch):
    _shipped(monkeypatch)
    net = Net()
    auth = server.ClovisHandler.google.auth
    auth.fetch = net
    body = h.call("/api/google/connect", {})[1]
    net.reply = (200, BASE_TOKENS)
    assert h.call("/api/google/callback", {"code": "c", "state": query_of(body["auth_url"])["state"]}) == (200, {"ok": True})
    return net


def test_status_route_adds_services_and_extra_fields(h, monkeypatch):
    status, body = h.call("/api/google/status")
    assert status == 200 and body["services"] == {"gmail": False, "calendar": False, "tasks": False, "drive": False, "drivefile": False,
                                                  "profile": False, "contacts": False, "youtube": False, "calendar_list": False}
    assert body["extra_pending"] == "" and body["extra_error"] == ""
    _link(h, monkeypatch)
    body = h.call("/api/google/status")[1]
    assert body["services"] == {"gmail": True, "calendar": True, "tasks": True, "drive": False, "drivefile": False,
                                "profile": False, "contacts": False, "youtube": False, "calendar_list": False}


def test_drive_connect_route_full_cycle(h, monkeypatch):
    net = _link(h, monkeypatch)
    status, body = h.call("/api/google/drive/connect", {})
    assert status == 200 and body["expires_s"] == google_auth.PENDING_S
    query = query_of(body["auth_url"])
    assert query["scope"] == DRIVE and query["include_granted_scopes"] == "true"
    assert h.call("/api/google/status")[1]["extra_pending"] == "drive"
    net.reply = (200, EXTRA_TOKENS)
    assert h.call("/api/google/callback", {"code": "c2", "state": query["state"]}) == (200, {"ok": True})
    status_body = h.call("/api/google/status")[1]
    assert status_body["services"]["drive"] is True and status_body["extra_pending"] == ""
    assert h.call("/api/google/drive/connect", {}) == (409, {"error": "deja"})


def test_drivefile_connect_route_full_cycle(h, monkeypatch):
    net = _link(h, monkeypatch)
    status, body = h.call("/api/google/drivefile/connect", {})
    assert status == 200 and body["expires_s"] == google_auth.PENDING_S
    query = query_of(body["auth_url"])
    assert query["scope"] == DRIVEFILE
    assert h.call("/api/google/status")[1]["extra_pending"] == "drivefile"
    net.reply = (200, {**EXTRA_TOKENS, "scope": " ".join([*BASE, DRIVEFILE])})
    assert h.call("/api/google/callback", {"code": "c3", "state": query["state"]}) == (200, {"ok": True})
    services = h.call("/api/google/status")[1]["services"]
    assert services["drivefile"] is True and services["drive"] is False
    assert h.call("/api/google/drivefile/connect", {}) == (409, {"error": "deja"})
    assert h.call("/api/google/drive/connect", {})[0] == 200   # le Drive en lecture reste une autre demande
    server.ClovisHandler.google.drop_scope("drivefile")   # le hub retire ce droit seul
    assert h.call("/api/google/status")[1]["services"] == {"gmail": True, "calendar": True, "tasks": True, "drive": False,
                                                           "drivefile": False, "profile": False, "contacts": False,
                                                           "youtube": False, "calendar_list": False}


def test_drivefile_connect_route_errors_and_key(h, monkeypatch):
    _shipped(monkeypatch)
    assert h.call("/api/google/drivefile/connect", {}) == (409, {"error": "non_relie"})
    assert h.call("/api/google/drivefile/connect", {}, key=None)[0] == 401
    assert h.call("/api/google/drivefile/connect", {}, key="mauvaise")[0] == 401


def test_drive_connect_route_without_an_account_is_409_non_relie(h, monkeypatch):
    _shipped(monkeypatch)
    assert h.call("/api/google/drive/connect", {}) == (409, {"error": "non_relie"})


def test_drive_connect_route_without_the_builtin_client_is_503(h, monkeypatch):
    net = _link(h, monkeypatch)
    monkeypatch.setattr(google_client, "CLIENT_ID", "")
    assert h.call("/api/google/drive/connect", {})[0] == 503


def test_drive_connect_route_without_google_module_is_503(h):
    server.ClovisHandler.google.auth = None
    assert h.call("/api/google/drive/connect", {})[0] == 503


def test_drive_connect_route_needs_the_pairing_key(h):
    assert h.call("/api/google/drive/connect", {}, key=None)[0] == 401
    assert h.call("/api/google/drive/connect", {}, key="mauvaise")[0] == 401
