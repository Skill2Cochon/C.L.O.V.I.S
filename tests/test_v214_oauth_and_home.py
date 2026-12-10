"""Tests de non-régression pour C.L.O.V.I.S. v2.14 :
1. OAuth Google modulaire à la carte (profil léger, groupe `agenda`, ajout/retrait par service incl. Gmail, isolation YouTube, loopback `begin_extra`).
2. CastV2 local pur Python stdlib (garde SSRF RFC1918, codec protobuf, registre 0600, commandes `get_status` / `launch_app` / `control`).
3. Outil `smart_home` (`agent_home.py` : offre à la demande, zéro impact prompt courant, gardes sécurité & Google Home gratuit).
4. Routes serveur `/api/home/cast/*`, route `/api/google/extra/disconnect` et sources Android `CastRecords` / `CastDiscovery`.
"""
from __future__ import annotations

import json
import socket
import threading
import urllib.parse
from pathlib import Path
from unittest.mock import patch

import pytest

from clovis import (
    agent_drive,
    agent_home,
    agent_prompt,
    cast_local,
    google_auth,
    google_client,
    policy,
    server,
)
from clovis.agent import Agent
from clovis.google_auth import GoogleAuth
from tests import notif_harness as nh

ROOT = Path(__file__).resolve().parent.parent
ANDROID_ID = "123456789012-exempleexempleexempleexempleexem.apps.googleusercontent.com"
PASTED_ID = "123456789012-abcdefgh12345678.apps.googleusercontent.com"


class _FakeNet:
    def __init__(self) -> None:
        self.calls: list[tuple[str, str, bytes | None]] = []
        self.queue: list[tuple[int, dict]] = []
        self.default: tuple[int, dict] = (200, {})

    def push(self, status: int, body: dict) -> None:
        self.queue.append((status, body))

    def __call__(self, method, url, headers, body, timeout):
        self.calls.append((method, url, body))
        st, reply = self.queue.pop(0) if self.queue else self.default
        return st, json.dumps(reply).encode("utf-8")


def _query(url: str) -> dict:
    return dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(url).query))


def _make_agent(tmp_path: Path, request: str = "", config_extra: dict | None = None) -> Agent:
    cfg = {"home_mode": "on", **(config_extra or {})}
    ag = Agent.__new__(Agent)
    ag._get_config = lambda: cfg
    ag._history = []
    ag._exchange = "turn-214"
    ag._from_user = True
    ag._source = "voix"
    ag._request_text = request
    ag._briefing = None
    ag._briefing_alive = lambda: False
    ag._third_party = False
    ag._read_data = False
    ag._drive_read = None
    ag._read_sources = None
    ag._home_used = False
    ag._cast = cast_local.CastRegistry(tmp_path)
    ag._events = []
    ag._emit = lambda kind, data: ag._events.append((kind, data))
    ag._mask_request = lambda *a, **kw: None
    return ag


# ---------------------------------------------------------------- 1. OAuth Google modulaire

def test_modular_google_oauth_profile_first_agenda_group_gmail_and_disconnect(monkeypatch, tmp_path):
    monkeypatch.setattr(google_client, "CLIENT_ID", ANDROID_ID)
    monkeypatch.setattr(google_client, "CLIENT_SECRET", "")
    monkeypatch.setattr(google_client, "VERIFIED_ONLY", True)

    harness = nh.start(monkeypatch, tmp_path)
    try:
        net = _FakeNet()
        auth = server.ClovisHandler.google.auth
        auth.fetch = net

        # 1. Connexion de base légère : uniquement `profile`
        st, body = harness.call("/api/google/connect", {})
        assert st == 200
        q1 = _query(body["auth_url"])
        assert set(q1["scope"].split()) == set(google_auth.SCOPES_BY_SERVICE["profile"])

        net.push(200, {
            "access_token": "at-0", "refresh_token": "rt-0", "expires_in": 3600,
            "scope": q1["scope"],
        })
        assert harness.call("/api/google/callback", {"code": "c0", "state": q1["state"]}) == (200, {"ok": True})
        sv = harness.call("/api/google/status")[1]["services"]
        assert sv["profile"] is True and sv["calendar"] is False and sv["gmail"] is False

        # 2. Ajout du groupe `agenda` (calendar + calendar_list regroupés en 1 seul clic)
        st, body = harness.call("/api/google/extra/connect", {"service": "agenda"})
        assert st == 200
        q2 = _query(body["auth_url"])
        expected_agenda = set(google_auth.SCOPES_BY_SERVICE["calendar"] + google_auth.SCOPES_BY_SERVICE["calendar_list"])
        assert expected_agenda <= set(q2["scope"].split())
        net.push(200, {"access_token": "at-1", "expires_in": 3600, "scope": q2["scope"]})
        assert harness.call("/api/google/callback", {"code": "c1", "state": q2["state"]}) == (200, {"ok": True})
        sv = harness.call("/api/google/status")[1]["services"]
        assert sv["calendar"] is True and sv["calendar_list"] is True
        assert harness.call("/api/google/extra/connect", {"service": "agenda"}) == (409, {"error": "deja"})

        # 3. Ajout de `gmail` en 1 clic
        st, body = harness.call("/api/google/extra/connect", {"service": "gmail"})
        assert st == 200
        q3 = _query(body["auth_url"])
        assert google_auth.SCOPES_BY_SERVICE["gmail"][0] in q3["scope"].split()
        net.push(200, {"access_token": "at-2", "expires_in": 3600, "scope": q3["scope"]})
        assert harness.call("/api/google/callback", {"code": "c2", "state": q3["state"]}) == (200, {"ok": True})
        assert harness.call("/api/google/status")[1]["services"]["gmail"] is True

        # 4. Ajout YouTube (jeton isolé)
        st, body = harness.call("/api/google/extra/connect", {"service": "youtube"})
        assert st == 200
        q4 = _query(body["auth_url"])
        assert "include_granted_scopes" not in q4
        net.push(200, {"access_token": "at-yt", "refresh_token": "rt-yt", "expires_in": 3600, "scope": q4["scope"]})
        assert harness.call("/api/google/callback", {"code": "c3", "state": q4["state"]}) == (200, {"ok": True})
        assert harness.call("/api/google/status")[1]["services"]["youtube"] is True

        # 5. Retrait individuel de YouTube (révoque son jeton) puis d'`agenda` sans déconnecter le reste
        net.push(200, {})
        st, body = harness.call("/api/google/extra/disconnect", {"service": "youtube"})
        assert st == 200 and body == {"ok": True, "removed": True}
        assert harness.call("/api/google/extra/disconnect", {"service": "agenda"}) == (200, {"ok": True, "removed": True})
        sv = harness.call("/api/google/status")[1]["services"]
        assert sv["youtube"] is False and sv["calendar"] is False and sv["calendar_list"] is False
        assert sv["gmail"] is True and sv["profile"] is True
    finally:
        harness.close()


def test_begin_extra_supports_pasted_loopback_client(tmp_path):
    net = _FakeNet()
    auth = GoogleAuth(tmp_path / "g.json", net)
    try:
        start = auth.begin(PASTED_ID, "sec-1", builtin=False)
        q1 = _query(start["auth_url"])
        net.push(200, {"access_token": "at-1", "refresh_token": "rt-1", "expires_in": 3600, "scope": q1["scope"]})
        assert auth.handle_callback({"code": "c1", "state": q1["state"]})

        extra = auth.begin_extra("contacts", PASTED_ID, redirect=None, client_secret="sec-1")
        q2 = _query(extra["auth_url"])
        assert q2["redirect_uri"].startswith("http://127.0.0.1:") and q2["scope"] == google_auth.SCOPES_BY_SERVICE["contacts"][0]
        net.push(200, {"access_token": "at-2", "expires_in": 3600, "scope": f"{q1['scope']} {q2['scope']}"})
        assert auth.handle_callback({"code": "c2", "state": q2["state"]})
        assert auth.has_scope("contacts") is True
    finally:
        auth.close()


# ---------------------------------------------------------------- 2. Cast local SSRF + codec CastV2 + registre

def test_cast_local_ssrf_guard_protobuf_and_manual_registry(tmp_path):
    assert cast_local.is_lan_ipv4("192.168.1.50") is True
    assert cast_local.is_lan_ipv4("10.0.0.12") is True
    assert cast_local.is_lan_ipv4("172.16.5.9") is True
    for bad in ("127.0.0.1", "0.0.0.0", "169.254.1.2", "8.8.8.8", "172.15.0.1", "172.32.0.1", "::1", "example.com"):
        assert cast_local.is_lan_ipv4(bad) is False, bad
    assert cast_local.valid_port(8009) is True and cast_local.valid_port(80) is False

    # Codec protobuf aller-retour + encadrement 4 octets
    framed = cast_local.frame_message("sender-clovis", "receiver-0", cast_local.NS_RECEIVER, {"type": "GET_STATUS", "requestId": 7})
    a, b = socket.socketpair()
    try:
        a.sendall(framed)
        decoded = cast_local.read_framed_message(b)
        assert decoded["source_id"] == "sender-clovis"
        assert decoded["destination_id"] == "receiver-0"
        assert decoded["namespace"] == cast_local.NS_RECEIVER
        assert decoded["json"] == {"type": "GET_STATUS", "requestId": 7}
    finally:
        a.close()
        b.close()

    # Registre + filtre IP publiques/loopback + correspondance souple
    reg = cast_local.CastRegistry(tmp_path)
    accepted = reg.report_devices([
        {"name": "Evil", "model": "X", "host": "127.0.0.1", "port": 8009},
        {"name": "Projecteur Android", "model": "Google TV", "host": "192.168.1.50", "port": 8009, "id": "p1"},
        {"name": "Google Hub 2", "model": "Nest Hub", "host": "192.168.1.51", "port": 8009, "id": "h1"},
    ])
    assert accepted == 2
    assert reg.match_device("hub 2").host == "192.168.1.51"
    assert reg.match_device("projecteur").host == "192.168.1.50"

    manual = cast_local.parse_manual("Boucle=127.0.0.1, TV Salon=10.0.0.44:8009")
    assert len(manual) == 1 and manual[0].name == "TV Salon" and manual[0].host == "10.0.0.44"


def test_cast_local_launch_status_and_control_over_castv2_socket():
    def _fake_device(sock, responses):
        try:
            for _ in range(10):
                msg = cast_local.read_framed_message(sock)
                ns = msg["namespace"]
                js = msg["json"]
                t = js.get("type")
                if t == "CONNECT":
                    continue
                if ns == cast_local.NS_RECEIVER:
                    reply = responses.pop(0)
                    reply["requestId"] = js["requestId"]
                    sock.sendall(cast_local.frame_message(msg["destination_id"], msg["source_id"], ns, reply))
                elif ns == cast_local.NS_MEDIA:
                    reply = responses.pop(0)
                    reply["requestId"] = js["requestId"]
                    sock.sendall(cast_local.frame_message(msg["destination_id"], msg["source_id"], ns, reply))
        except Exception:
            pass
        finally:
            sock.close()

    # Simulation lancement Netflix + volume 40 %
    s_cli, s_dev = socket.socketpair()
    replies = [
        {"type": "RECEIVER_STATUS", "status": {"volume": {"level": 0.5, "muted": False}, "applications": [{"appId": "CA5E8412", "displayName": "Netflix", "sessionId": "s1", "transportId": "t1"}]}},
    ]
    th = threading.Thread(target=_fake_device, args=(s_dev, replies), daemon=True)
    th.start()
    launched = cast_local.launch_app("192.168.1.50", "Netflix", connector=lambda *_: s_cli)
    th.join(timeout=2)
    assert launched["launched"] == "Netflix" and launched["app_id"] == "CA5E8412"

    # Pause média active
    s_cli2, s_dev2 = socket.socketpair()
    replies2 = [
        {"type": "RECEIVER_STATUS", "status": {"volume": {"level": 0.4, "muted": False}, "applications": [{"appId": "CA5E8412", "displayName": "Netflix", "sessionId": "s1", "transportId": "t1"}]}},
        {"type": "MEDIA_STATUS", "status": [{"mediaSessionId": 42, "playerState": "PLAYING"}]},
        {"type": "MEDIA_STATUS", "status": [{"mediaSessionId": 42, "playerState": "PAUSED"}]},
    ]
    th2 = threading.Thread(target=_fake_device, args=(s_dev2, replies2), daemon=True)
    th2.start()
    paused = cast_local.control("192.168.1.50", "pause", connector=lambda *_: s_cli2)
    th2.join(timeout=2)
    assert paused == {"action": "pause"}


# ---------------------------------------------------------------- 3. Outil `smart_home` & routes serveur

def test_agent_home_on_demand_guards_and_server_routes(monkeypatch, tmp_path):
    # Hors contexte domotique : aucun outil, aucun octet ajouté au prompt
    ag_plain = _make_agent(tmp_path, "Quelle est la météo demain ?")
    assert agent_home.offered(ag_plain) is False
    assert agent_home.tools(ag_plain) == []
    assert agent_home.system_extra(ag_plain) == ""

    # Avec mot-clé TV / Netflix / Google Home : offert et note présente
    ag_tv = _make_agent(tmp_path, "Mets Netflix sur le projecteur")
    ag_tv._cast.report_devices([{"name": "Projecteur Android", "model": "Google TV", "host": "192.168.1.50", "port": 8009}])
    assert agent_home.offered(ag_tv) is True and len(agent_home.tools(ag_tv)) == 1
    assert "Google Home" in agent_home.system_extra(ag_tv)

    # `discover` marque `_third_party` et encadre les noms d'appareils
    with patch("clovis.agent_home.cast_local.probe_mdns", return_value=[]):
        out_disc = agent_home.run(ag_tv, {"action": "discover"})
    assert "<<<HOME-" in out_disc and "Projecteur Android" in out_disc and ag_tv._third_party is True

    # `google_home` est lecture seule sous garde Drive et oriente vers l'app gratuite Google Home
    assert agent_drive.read_turn_refusal(ag_tv, "smart_home", {"action": "google_home"}) is None
    assert agent_drive.read_turn_refusal(ag_tv, "smart_home", {"action": "launch"}) is None   # pas encore marqué
    ag_tv._drive_read = ag_tv._exchange
    assert agent_drive.read_turn_refusal(ag_tv, "smart_home", {"action": "launch"}) == agent_drive.REFUSALS["lu"]
    assert agent_drive.read_turn_refusal(ag_tv, "smart_home", {"action": "google_home"}) is None

    # `launch` refuse les requêtes non utilisateur ou pendant un dossier copilote
    ag_sys = _make_agent(tmp_path, "Mets Netflix sur le projecteur")
    ag_sys._from_user = False
    assert agent_home.run(ag_sys, {"action": "launch", "app": "netflix"}) == agent_home.REFUSALS["systeme"]

    # Routes serveur /api/home/cast/* et fichiers Java
    harness = nh.start(monkeypatch, tmp_path)
    try:
        st, body = harness.call("/api/home/cast/report", {"devices": [
            {"name": "Bad", "host": "8.8.8.8", "port": 8009},
            {"name": "Google Hub 2", "model": "Nest Hub", "host": "192.168.1.51", "port": 8009},
        ]})
        assert st == 200 and body == {"ok": True, "count": 1}
        st, devs = harness.call("/api/home/cast/devices")
        names = {d["name"] for d in devs["devices"]}
        assert st == 200 and devs["enabled"] is True and {"Projecteur Android", "Google Hub 2"} <= names
        with patch("clovis.cast_local.probe_mdns", return_value=[]):
            st, scanned = harness.call("/api/home/cast/scan", {})
        assert st == 200 and scanned["ok"] is True and len(scanned["devices"]) == len(devs["devices"])
    finally:
        harness.close()

    assert (ROOT / "android/src/app/clovis/pocket/CastRecords.java").is_file()
    assert (ROOT / "android/check/app/clovis/pocket/CastRecordsCheck.java").is_file()
    assert (ROOT / "android/src/app/clovis/pocket/CastDiscovery.java").is_file()
    assert "scanCastDevices" in (ROOT / "android/src/app/clovis/pocket/ClovisBridge.java").read_text(encoding="utf-8")
