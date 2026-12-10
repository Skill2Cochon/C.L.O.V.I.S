"""2.16 : isolation du jeton OAuth Gmail, réconciliation des portées fantômes, retrait auto sur 403 et brouillons Gmail."""
from __future__ import annotations

import json
import time
import urllib.parse

import pytest

from clovis import agent_drive, agent_gmail, gmail, google_auth, google_wiring, topo_mail
from clovis.google_auth import GoogleAuth, GoogleError


CID = "123456789012-abc12345678.apps.googleusercontent.com"
REDIR = "com.googleusercontent.apps.123456789012-abc12345678:/oauth2redirect"
GMAIL_SCOPE = "https://www.googleapis.com/auth/gmail.modify"
CAL_SCOPE = "https://www.googleapis.com/auth/calendar.events"
DRIVEFILE_SCOPE = "https://www.googleapis.com/auth/drive.file"


class FakeNet:
    def __init__(self) -> None:
        self.calls: list[tuple[str, str, bytes | None]] = []
        self.headers: list[dict[str, str]] = []
        self.queue: list[tuple[int, dict]] = []
        self.default: tuple[int, dict] = (200, {})

    def push(self, status: int, body: dict) -> None:
        self.queue.append((status, body))

    def __call__(self, method, url, headers, body, timeout):
        self.calls.append((method, url, body))
        self.headers.append(dict(headers))
        st, reply = self.queue.pop(0) if self.queue else self.default
        return st, json.dumps(reply).encode("utf-8")


class FakeAgent:
    def __init__(self, hub, request_text: str = "") -> None:
        self._google = hub
        self._from_user = True
        self._third_party = False
        self._read_data = False
        self._notes_read = False
        self._exchange = "ex-1"
        self._request_text = request_text
        self._history: list[dict] = []
        self._memory = None
        self._events: list[tuple[str, dict]] = []
        self._masked: list[str] = []

    def _briefing_alive(self) -> bool:
        return False

    def _emit(self, kind: str, data: dict) -> None:
        self._events.append((kind, data))

    def _mask_request(self, mark: str) -> None:
        self._masked.append(mark)


def _query(url: str) -> dict[str, str]:
    return dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(url).query))


def _init_auth(tmp_path, net: FakeNet) -> GoogleAuth:
    clock = [1_000_000.0]
    auth = GoogleAuth(tmp_path / "google.json", net, clock=lambda: clock[0])
    res = auth.begin(CID, "", builtin=True, redirect=REDIR, services=google_auth.INITIAL_SERVICES)
    q = _query(res["auth_url"])
    net.push(200, {
        "access_token": "tok-primary",
        "refresh_token": "ref-primary",
        "expires_in": 3600,
        "scope": "openid https://www.googleapis.com/auth/userinfo.email",
    })
    assert auth.callback({"code": "c0", "state": q["state"]}) == ""
    net.calls.clear()
    net.headers.clear()
    return auth


def test_gmail_uses_isolated_token_for_gmail_and_topo_mail(tmp_path):
    assert "gmail" in google_auth.ISOLATED_EXTRA_SERVICES
    net = FakeNet()
    auth = _init_auth(tmp_path, net)
    try:
        gm_start = auth.begin_extra("gmail", CID, REDIR)
        q = _query(gm_start["auth_url"])
        assert "include_granted_scopes" not in q
        assert q["scope"] == GMAIL_SCOPE

        # Retour sans refresh_token : refusé (need_refresh=True pour un service isolé sans jeton).
        net.push(200, {"access_token": "tok-temp", "expires_in": 3600, "scope": GMAIL_SCOPE})
        assert auth.callback({"code": "c1", "state": q["state"]}) == "exchange"
        assert not auth.has_scope("gmail")

        # Retour complet avec refresh_token dédié.
        gm_start2 = auth.begin_extra("gmail", CID, REDIR)
        q2 = _query(gm_start2["auth_url"])
        net.push(200, {
            "access_token": "tok-gmail-1",
            "refresh_token": "ref-gmail",
            "expires_in": 3600,
            "scope": GMAIL_SCOPE,
        })
        assert auth.callback({"code": "c2", "state": q2["state"]}) == ""
        assert auth.has_scope("gmail")
        assert auth.access_token() == "tok-primary"

        # gmail.search_messages + topo_mail._get utilisent tok-gmail-1 et rafraîchissent avec ref-gmail.
        net.push(200, {"messages": []})
        assert gmail.search_messages(auth, "facture") == []
        assert net.headers[-1]["Authorization"] == "Bearer tok-gmail-1"

        net.push(401, {"error": {"message": "expired"}})
        net.push(200, {"access_token": "tok-gmail-2", "expires_in": 3600, "scope": GMAIL_SCOPE})
        net.push(200, {"messages": []})
        status, _ = topo_mail._get(auth, "/messages", [("maxResults", "5")])
        assert status == 200
        assert "refresh_token=ref-gmail" in (net.calls[-2][2] or b"").decode("ascii")
        assert net.headers[-1]["Authorization"] == "Bearer tok-gmail-2"
        assert auth.access_token() == "tok-primary"
    finally:
        auth.close()


def test_adding_non_isolated_service_keeps_isolated_gmail_and_drops_omitted_primary_scopes(tmp_path):
    net = FakeNet()
    auth = _init_auth(tmp_path, net)
    try:
        # 1. Connecte Gmail isolé
        q_gm = _query(auth.begin_extra("gmail", CID, REDIR)["auth_url"])
        net.push(200, {"access_token": "tok-gm", "refresh_token": "ref-gm", "expires_in": 3600, "scope": GMAIL_SCOPE})
        assert auth.callback({"code": "c1", "state": q_gm["state"]}) == ""

        # 2. Connecte drivefile (non isolé) : omit include_granted_scopes, exclut gmail.modify, mais ne le perd pas côté local.
        q_df = _query(auth.begin_extra("drivefile", CID, REDIR)["auth_url"])
        assert "include_granted_scopes" not in q_df
        assert GMAIL_SCOPE not in q_df["scope"].split()
        assert DRIVEFILE_SCOPE in q_df["scope"].split()
        net.push(200, {
            "access_token": "tok-main-2",
            "refresh_token": "ref-main-2",
            "expires_in": 3600,
            "scope": f"openid {DRIVEFILE_SCOPE}",
        })
        assert auth.callback({"code": "c2", "state": q_df["state"]}) == ""
        assert auth.has_scope("drivefile") and auth.has_scope("gmail")

        saved = json.loads((tmp_path / "google.json").read_text(encoding="utf-8"))
        assert saved["extra_tokens"]["gmail"]["refresh_token"] == "ref-gm"
        assert saved["refresh_token"] == "ref-main-2"

        # 3. Ajout d'un autre non-isolé où l'utilisateur décoche drivefile côté consentement -> drivefile doit disparaître.
        q_cal = _query(auth.begin_extra("calendar", CID, REDIR)["auth_url"])
        net.push(200, {
            "access_token": "tok-main-3",
            "expires_in": 3600,
            "scope": f"openid {CAL_SCOPE}",
        })
        assert auth.callback({"code": "c3", "state": q_cal["state"]}) == ""
        assert auth.has_scope("calendar")
        assert not auth.has_scope("drivefile")
        assert auth.has_scope("gmail")   # isolé toujours maintenu
    finally:
        auth.close()


def test_refresh_reconciles_ghost_scopes_and_revoked_isolated_token_drops_gmail(tmp_path):
    net = FakeNet()
    path = tmp_path / "google.json"
    path.write_text(json.dumps({
        "version": 1,
        "client_id": CID,
        "client_source": "builtin",
        "redirect_mode": "scheme",
        "refresh_token": "ref-primary",
        "access_token": "tok-old",
        "access_expires": 0,   # expiré : déclenche _refresh_unlocked
        "scopes": [CAL_SCOPE, GMAIL_SCOPE, DRIVEFILE_SCOPE],
        "extra_tokens": {
            "youtube": {"access_token": "yt-a", "refresh_token": "ref-yt", "access_expires": int(time.time()) + 3600},
        },
        "connected_at": 1,
        "gmail": {},
    }), encoding="utf-8")
    # Ajoute aussi youtube.readonly dans scopes pour vérifier sa préservation via extra_tokens.
    data = json.loads(path.read_text(encoding="utf-8"))
    data["scopes"].append("https://www.googleapis.com/auth/youtube.readonly")
    path.write_text(json.dumps(data), encoding="utf-8")

    auth = GoogleAuth(path, net)
    try:
        # Le rafraîchissement principal renvoie seulement CAL_SCOPE (pas gmail.modify ni drive.file)
        net.push(200, {"access_token": "tok-new", "expires_in": 3600, "scope": CAL_SCOPE})
        assert auth.access_token() == "tok-new"
        assert auth.has_scope("calendar")
        assert not auth.has_scope("gmail")       # fantôme nettoyé !
        assert not auth.has_scope("drivefile")   # fantôme nettoyé !
        assert auth.has_scope("youtube")         # isolé dans extra_tokens préservé !

        # Cas 2 : jeton isolé Gmail révoqué au refresh -> drop_scope("gmail") automatique
        q_gm = _query(auth.begin_extra("gmail", CID, REDIR)["auth_url"])
        net.push(200, {"access_token": "tok-gm", "refresh_token": "ref-gm-dead", "expires_in": 3600, "scope": GMAIL_SCOPE})
        assert auth.callback({"code": "cgm", "state": q_gm["state"]}) == ""
        assert auth.has_scope("gmail")

        # Expire tok-gm en éditant google.json
        cur = json.loads(path.read_text(encoding="utf-8"))
        cur["extra_tokens"]["gmail"]["access_expires"] = 0
        path.write_text(json.dumps(cur), encoding="utf-8")

        net.push(400, {"error": "invalid_grant"})
        with pytest.raises(GoogleError) as exc:
            auth.scoped_auth("gmail").access_token()
        assert exc.value.code == "revoked"
        assert not auth.has_scope("gmail")
        assert "gmail" not in (json.loads(path.read_text(encoding="utf-8")).get("extra_tokens") or {})
    finally:
        auth.close()


def test_hub_auto_drops_gmail_scope_on_403_portee(tmp_path):
    net = FakeNet()
    hub = google_wiring.GoogleHub(tmp_path, lambda: {})
    assert hub.auth is not None
    hub.auth.fetch = net
    (tmp_path / "google.json").write_text(json.dumps({
        "version": 1,
        "client_id": CID,
        "refresh_token": "ref-primary",
        "access_token": "tok-primary",
        "access_expires": int(time.time()) + 3600,
        "scopes": [GMAIL_SCOPE, CAL_SCOPE],
        "extra_tokens": {
            "gmail": {"access_token": "tok-gm", "refresh_token": "ref-gm", "access_expires": int(time.time()) + 3600},
        },
        "connected_at": 1,
        "gmail": {"history_id": "100"},
    }), encoding="utf-8")
    try:
        err_403 = {"error": {"code": 403, "errors": [{"reason": "insufficientPermissions"}]}}
        for fn in (lambda: hub.gmail_search("test"), lambda: hub.gmail_drafts(), lambda: hub.gmail_read("msg1234")):
            # Réactive gmail avant chaque essai
            hub.auth._save({**hub.auth._load(), "scopes": [GMAIL_SCOPE, CAL_SCOPE]})
            assert hub.has_scope("gmail")
            net.push(403, err_403)
            with pytest.raises(GoogleError) as exc:
                fn()
            assert exc.value.code == "portee"
            assert not hub.has_scope("gmail")
            assert hub.has_scope("calendar")

        # Et pour _sync_once en arrière-plan :
        hub.auth._save({**hub.auth._load(), "scopes": [GMAIL_SCOPE, CAL_SCOPE]})
        net.push(403, err_403)
        hub._sync_once()
        assert not hub.has_scope("gmail")
        assert hub.has_scope("calendar")
    finally:
        hub.close()


def test_gmail_drafts_listing_and_read_to_header_and_legacy_fallback(tmp_path):
    net = FakeNet()
    path = tmp_path / "google.json"
    # Compte legacy (BASE_SERVICES, sans extra_tokens["gmail"]) -> repli transparent sur tok-legacy
    path.write_text(json.dumps({
        "version": 1,
        "client_id": CID,
        "refresh_token": "ref-legacy",
        "access_token": "tok-legacy",
        "access_expires": int(time.time()) + 3600,
        "scopes": [GMAIL_SCOPE],
        "connected_at": 1,
        "gmail": {},
    }), encoding="utf-8")
    hub = google_wiring.GoogleHub(tmp_path, lambda: {})
    assert hub.auth is not None
    hub.auth.fetch = net
    try:
        ag = FakeAgent(hub, request_text="Lis mon brouillon Gmail")
        assert "drafts" in agent_gmail.ACTIONS and "drafts" in agent_drive.READ_ONLY_ACTIONS["gmail"]

        # 1. drafts action
        net.push(200, {"drafts": [{"id": "r1001"}, {"id": "bad!id"}]})
        net.push(200, {
            "id": "r1001",
            "message": {
                "id": "m5001",
                "snippet": "Bonjour Paul <<<INJECT>>>",
                "payload": {"headers": [
                    {"name": "To", "value": "paul@example.com"},
                    {"name": "Subject", "value": "Projet Clovis"},
                    {"name": "Date", "value": "Thu, 10 Dec 2026 15:00:00 +0100"},
                ]},
            },
        })
        out = agent_gmail.run(ag, {"action": "drafts"})
        assert net.headers[0]["Authorization"] == "Bearer tok-legacy"
        assert "m5001" in out and "paul@example.com" in out and "Projet Clovis" in out and "‹‹‹INJECT›››" in out
        assert agent_drive.marked(ag) is True

        # Barrière Drive : pas de création de brouillon dans le même tour après lecture des brouillons
        assert agent_gmail.run(ag, {"action": "draft", "to": "x@y.be", "subject": "A", "body": "B"}) == agent_gmail.REFUSALS["lu"]

        # 2. read_message expose le champ "to" et agent_gmail.run l'affiche avec "À :"
        net.push(200, {
            "id": "m5001",
            "snippet": "Corps du brouillon",
            "payload": {
                "mimeType": "text/plain",
                "headers": [
                    {"name": "From", "value": "moi@example.com"},
                    {"name": "To", "value": "paul@example.com"},
                    {"name": "Subject", "value": "Projet Clovis"},
                ],
                "body": {"data": "Qm9uam91ciBQYXVsLCB2b2ljaSBsZSByw6lzdW3DqS4="},
            },
        })
        read_out = agent_gmail.run(ag, {"action": "read", "id": "m5001"})
        assert "De : moi@example.com" in read_out
        assert "À : paul@example.com" in read_out
        assert "Bonjour Paul" in read_out
    finally:
        hub.close()
