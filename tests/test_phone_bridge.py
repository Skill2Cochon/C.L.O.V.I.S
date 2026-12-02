"""Client du pont de l'app Jarvis (lot 3, sous-lot L1 ; spec notes internes §2, §3, §5).

Un faux pont `ThreadingHTTPServer` applique le contrat de tests/fixtures/bridge_contract.json : Host exact, pas
d'Origin, signature HMAC de chaque requête, anti-rejeu, réponses signées. Noms et textes inventés.
"""
import base64
import hashlib
import hmac
import json
import logging
import os
import shutil
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pytest

from jarvis import phone, phone_bridge, policy

CONTRACT = json.loads((Path(__file__).parent / "fixtures" / "bridge_contract.json").read_text(encoding="utf-8"))
SECRET = "A" * 21 + "b-_" + "c" * 19            # 43 caractères base64url, inventé
OTHER_SECRET = "Z" * 40 + "9_-"
REGISTER = Path(__file__).resolve().parent.parent / "setup" / "jarvis-bridge-register"
L2_TO_L4 = ("/v1/battery", "/v1/volume", "/v1/torch", "/v1/clipboard", "/v1/wallpaper", "/v1/contacts",
            "/v1/call-log", "/v1/sms", "/v1/notifications", "/v1/sms/send")


def _hex_hmac(secret: str, message: str) -> str:
    return hmac.new(secret.encode("ascii"), message.encode("utf-8"), hashlib.sha256).hexdigest()


class FakeBridge:
    """Faux pont : vérifie comme l'app, répond comme l'app. Réglages : `secret` (celui de l'app), `routes`,
    `answers` (chemin -> (statut, enveloppe)), `sign` (réponses signées), `bad_proof`, `down` (aucune réponse)."""

    def __init__(self) -> None:
        self.secret = SECRET
        self.routes = list(L2_TO_L4)
        self.answers: dict[str, tuple[int, dict]] = {}
        self.sign = True
        self.bad_proof = False
        self.seen: list[tuple[str, str]] = []           # (méthode, chemin et requête) des requêtes bien signées
        self.refused: list[str] = []                     # raisons des refus
        self.bodies: list[dict] = []
        self.nonces: set[str] = set()
        self.headers: list[dict] = []
        self.hello_answer: tuple[int, dict] | None = None   # erreur signée rendue au hello à la place du succès
        self.hello_gate: threading.Event | None = None      # hello retenu tant que l'événement n'est pas levé
        bridge = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, fmt, *args):
                return

            def do_GET(self):
                bridge.handle(self, b"")

            def do_POST(self):
                length = int(self.headers.get("Content-Length") or 0)
                bridge.handle(self, self.rfile.read(length))

        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.httpd.server_address[1]
        self.url = "http://127.0.0.1:%d" % self.port
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()

    def close(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()

    def count(self, path: str) -> int:
        return sum(1 for _, seen in self.seen if seen.split("?")[0] == path)

    def reply(self, handler, nonce: str, status: int, payload: dict) -> None:
        body = json.dumps(payload).encode("utf-8")
        handler.send_response(status)
        handler.send_header("Content-Type", "application/json")
        handler.send_header("Content-Length", str(len(body)))
        if self.sign:
            digest = hashlib.sha256(body).hexdigest()
            handler.send_header("X-Bridge-Sig", _hex_hmac(self.secret, "resp\n%s\n%d\n%s" % (nonce, status, digest)))
        handler.end_headers()
        handler.wfile.write(body)

    def error(self, handler, nonce: str, status: int, code: str, reason: str) -> None:
        self.refused.append(reason)
        self.reply(handler, nonce, status, {"status": "error", "error": "refus du faux pont", "code": code})

    def handle(self, handler, body: bytes) -> None:
        self.headers.append(dict(handler.headers))
        nonce = handler.headers.get("X-Bridge-Nonce") or ""
        if handler.headers.get("Host") != "127.0.0.1:%d" % self.port or handler.headers.get("Origin"):
            self.error(handler, nonce, 403, "forbidden", "host")
            return
        stamp = handler.headers.get("X-Bridge-Time") or ""
        message = "%s\n%s\n%s\n%s\n%s" % (handler.command, handler.path, stamp, nonce, hashlib.sha256(body).hexdigest())
        offered = handler.headers.get("X-Bridge-Sig") or ""
        if not hmac.compare_digest(offered, _hex_hmac(self.secret, message)):
            self.error(handler, nonce, 401, "signature", "signature")
            return
        if not stamp.isdigit() or abs(int(stamp) - time.time() * 1000) > CONTRACT["signature"]["clock_skew_max_ms"]:
            self.error(handler, nonce, 401, "signature", "horloge")
            return
        if len(nonce) != 32 or nonce in self.nonces:
            self.error(handler, nonce, 401, "signature", "rejeu")
            return
        self.nonces.add(nonce)
        if handler.command == "POST" and handler.headers.get("Content-Type") != "application/json":
            self.error(handler, nonce, 415, "media_type", "type")
            return
        self.seen.append((handler.command, handler.path))
        path, _, query = handler.path.partition("?")
        if body:
            self.bodies.append(json.loads(body.decode("utf-8")))
        if path == "/v1/hello" and self.hello_gate is not None:
            self.hello_gate.wait(10)
        if path == "/v1/hello" and self.hello_answer is not None:
            self.reply(handler, nonce, *self.hello_answer)
            return
        if path == "/v1/hello":
            proof = _hex_hmac(self.secret, "hello\n" + query.removeprefix("nonce="))
            self.reply(handler, nonce, 200, {"status": "success", "result": {
                "version": 1, "app": "2.0-essai", "proof": "0" * 64 if self.bad_proof else proof,
                "routes": list(self.routes), "a11y": False, "listener": True, "permissions": {"READ_SMS": True}}})
            return
        if path in self.answers:
            status, payload = self.answers[path]
            self.reply(handler, nonce, status, payload)
            return
        if path not in self.routes:
            self.error(handler, nonce, 404, "not_found", "route")
            return
        self.reply(handler, nonce, 200, {"status": "success", "result": {}})


@pytest.fixture
def bridge(monkeypatch, tmp_path):
    fake = FakeBridge()
    monkeypatch.setattr(phone_bridge, "BRIDGE_URL", fake.url)
    monkeypatch.setattr(phone_bridge, "CONFIG_DIR", tmp_path)
    phone_bridge.reset()
    monkeypatch.setattr(phone, "_backend", policy.PHONE_TERMUX)
    yield fake
    fake.close()
    phone_bridge.reset()


def write_secret(directory: Path, secret: str, pending: bool = False) -> Path:
    path = directory / ("bridge.pending.json" if pending else "bridge.json")
    path.write_text('{"secret": "%s"}\n' % secret, encoding="utf-8")
    return path


def ok(result) -> tuple[int, dict]:
    return 200, {"status": "success", "result": result}


# ---------------------------------------------------------------- contrat figé (fixture)

def test_production_port_of_the_server_is_fixed():
    from jarvis import server
    assert server.PORT == 8765 and server.ALLOWED_HOSTS == server.allowed_hosts(8765)
    assert CONTRACT["address"]["port"] != server.PORT


def test_fixture_is_the_contract_of_the_python_client():
    assert CONTRACT["version"] == 1 and CONTRACT["address"]["port"] == 8766
    assert CONTRACT["address"]["host_header"] == "127.0.0.1:8766"
    assert phone_bridge.BRIDGE_URL == "http://127.0.0.1:8766"
    assert phone_bridge.HELLO_PATH == "/v1/hello" and phone_bridge.PROTOCOL_VERSION == CONTRACT["version"]
    assert phone_bridge.HELLO_CACHE_S == CONTRACT["hello"]["python_cache_s"]
    assert phone_bridge.TIMEOUT_S == CONTRACT["limits"]["python_timeout_s"]
    assert phone_bridge.LONG_TIMEOUT_S == CONTRACT["limits"]["python_long_timeout_s"]
    # 1.30 : le plafond de la lecture d'écran de l'app (BridgeContractCheck) se règle sur cette limite.
    assert phone_bridge.MAX_RESPONSE_BYTES == CONTRACT["limits"]["python_response_max_bytes"]
    routes = {route["name"]: route for route in CONTRACT["routes"]}
    for name, route in phone_bridge.ROUTES.items():
        assert routes[name]["method"] == route.method and routes[name]["path"] == route.path, name
        assert route.write == (route.method == "POST"), name
    wired = {route.path for route in phone_bridge.ROUTES.values()}
    assert set(L2_TO_L4) < wired   # L5 : l'écran s'ajoute aux routes de L2 à L4
    assert {route["path"] for route in CONTRACT["routes"] if route["sublot"] in ("L2", "L3", "L4")} == set(
        L2_TO_L4) | {"/v1/hello"}
    assert {route["path"] for route in CONTRACT["routes"]} == wired | {"/v1/hello"}   # tout le contrat est câblé
    assert len({route["path"] + route["method"] for route in CONTRACT["routes"]}) == len(CONTRACT["routes"])


def test_fixture_blocklist_is_the_one_of_policy():
    assert CONTRACT["blocked"]["packages"] == sorted(policy.BLOCKED_PACKAGES)
    assert tuple(CONTRACT["blocked"]["keywords"]) == policy.BLOCKED_KEYWORDS


def test_fixture_has_every_error_code_of_the_spec_and_no_content():
    codes = {code for row in CONTRACT["errors"] for code in row["codes"]}
    assert codes == {"bad_request", "no_field", "signature", "forbidden", "permission", "password", "secure",
                     "blocked", "dnd", "not_found", "no_enter", "too_large", "media_type", "rate", "locked",
                     "a11y_off", "listener_off", "internal", "timeout",
                     # lot 4, S2 (accès, écrans de permission) et raccourcis R0 (volet, codes des routes qs)
                     "unknown", "system_screen", "shade", "mic_off", "post_notifications_off", "npd",
                     "write_settings", "tile_absent", "ambiguous", "state_unknown", "unverified", "busy", "loop",
                     # 1.29 : lecture d'écran impossible (503, pas un manque d'accès)
                     "unreadable",
                     # 1.52 : rien ne joue (409), aucune app ne résout l'intention (404)
                     "no_media", "no_app"}
    text = json.dumps(CONTRACT)
    for private in ("+32", "@", "http://", "https://"):
        assert private not in text


def test_fixture_is_lf_only():
    assert (Path(__file__).parent / "fixtures" / "bridge_contract.json").read_bytes().count(b"\r") == 0


def test_signature_formulas_match_the_contract():
    body = b'{"on":true}'
    expected = _hex_hmac(SECRET, "POST\n/v1/torch\n1700000000000\n%s\n%s" % ("ab" * 16, hashlib.sha256(body).hexdigest()))
    assert phone_bridge.request_signature(SECRET, "post", "/v1/torch", "1700000000000", "ab" * 16, body) == expected
    assert phone_bridge.response_signature(SECRET, "cd" * 16, 403, b"{}") == _hex_hmac(
        SECRET, "resp\n%s\n403\n%s" % ("cd" * 16, hashlib.sha256(b"{}").hexdigest()))
    assert phone_bridge.hello_proof(SECRET, "ef" * 16) == _hex_hmac(SECRET, "hello\n" + "ef" * 16)
    assert phone_bridge.body_hash(b"") == hashlib.sha256(b"").hexdigest()


# ---------------------------------------------------------------- hello, signature, enveloppe

def test_hello_is_signed_and_its_proof_checked(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    hello = phone_bridge.hello(fresh=True)
    assert hello is not None and "/v1/battery" in hello.routes and hello.listener is True
    assert hello.permissions == {"READ_SMS": True} and bridge.refused == []
    headers = bridge.headers[-1]
    assert headers["Host"] == "127.0.0.1:%d" % bridge.port and "Origin" not in headers
    assert len(headers["X-Bridge-Nonce"]) == 32 and bridge.seen[-1][1] == "/v1/hello?nonce=" + headers["X-Bridge-Nonce"]


def test_hello_without_secret_contacts_nobody(bridge):
    assert phone_bridge.hello(fresh=True) is None and bridge.headers == []


def test_wrong_proof_or_unsigned_or_badly_signed_answers_are_refused(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    bridge.bad_proof = True
    assert phone_bridge.hello(fresh=True) is None
    bridge.bad_proof, bridge.sign = False, False
    assert phone_bridge.hello(fresh=True) is None
    bridge.sign = True
    bridge.secret = OTHER_SECRET   # un autre occupant du port : il ne connaît pas notre secret
    assert phone_bridge.hello(fresh=True) is None
    with pytest.raises(phone_bridge.BridgeDown):
        phone_bridge.invoke("battery")


def test_unsigned_answer_is_never_read(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    bridge.answers["/v1/battery"] = ok({"percentage": 77})
    bridge.sign = False
    with pytest.raises(phone_bridge.BridgeRefused):
        phone_bridge.invoke("battery")


def test_envelope_success_returns_the_result(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    battery = {"percentage": 64, "status": "CHARGING", "plugged": "PLUGGED_AC", "health": "GOOD", "temperature": 30.5}
    bridge.answers["/v1/battery"] = ok(battery)
    bridge.answers["/v1/contacts"] = ok([{"name": "Zorba Essai", "number": "0470 00 00 00"}, "pas un objet"])
    assert phone_bridge.invoke("battery") == battery
    assert phone_bridge.invoke("contacts") == [{"name": "Zorba Essai", "number": "0470 00 00 00"}]


@pytest.mark.parametrize("status,code,expected", [
    (403, "permission", "Permission manquante pour Jarvis : Contacts. Ouvrez Jarvis, Réglages, Autorisations."),
    (423, "locked", "refus du faux pont"),
    (503, "listener_off", phone_bridge.LISTENER_MESSAGE),   # lot 4 : branche unifiée, phrase claire
    (400, "bad_request", "refus du faux pont"),
    (504, "timeout", "refus du faux pont"),
])
def test_error_envelope_becomes_a_phone_error_as_is(bridge, tmp_path, status, code, expected):
    write_secret(tmp_path, SECRET)
    text = "Contacts" if code == "permission" else "refus du faux pont"
    bridge.answers["/v1/contacts"] = (status, {"status": "error", "error": text, "code": code})
    with pytest.raises(phone.PhoneError) as caught:
        phone_bridge.invoke("contacts")
    assert str(caught.value) == expected and not isinstance(caught.value, phone_bridge.BridgeDown)
    assert caught.value.code == code and caught.value.status == status


def test_signed_401_means_the_bridge_refuses_us(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    bridge.answers["/v1/contacts"] = (401, {"status": "error", "error": "horloge", "code": "signature"})
    with pytest.raises(phone_bridge.BridgeRefused):
        phone_bridge.invoke("contacts")


def test_unreadable_signed_answer_is_an_error(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    bridge.answers["/v1/battery"] = (200, {"pas": "une enveloppe"})
    with pytest.raises(phone.PhoneError, match="illisible"):
        phone_bridge.invoke("battery")


def test_each_request_has_a_fresh_nonce_and_bodies_are_json(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    bridge.answers["/v1/sms/send"] = ok({"parts": 1})
    phone_bridge.invoke("set_volume", "music", 7)
    phone_bridge.invoke("torch", True)
    phone_bridge.invoke("set_clipboard", "texte inventé é")
    phone_bridge.invoke("send_sms", "0470000000", "Bonjour Zorba")
    assert bridge.refused == [] and len(bridge.nonces) == 4
    assert bridge.bodies == [{"stream": "music", "level": 7}, {"on": True}, {"text": "texte inventé é"},
                             {"number": "0470000000", "text": "Bonjour Zorba"}]


def test_limits_are_clamped_and_sent_in_the_query(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    bridge.answers["/v1/call-log"] = ok([])
    bridge.answers["/v1/sms"] = ok([])
    phone_bridge.invoke("call_log", 30)
    phone_bridge.invoke("sms_list", 9999)
    phone_bridge.invoke("call_log", 0)
    assert [path for _, path in bridge.seen] == ["/v1/call-log?limit=30", "/v1/sms?limit=500", "/v1/call-log?limit=1"]


def test_unreachable_bridge_is_bridge_unreachable(monkeypatch, tmp_path):
    fake = FakeBridge()
    url = fake.url
    fake.close()
    monkeypatch.setattr(phone_bridge, "BRIDGE_URL", url)
    monkeypatch.setattr(phone_bridge, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(phone_bridge, "TIMEOUT_S", 2)
    phone_bridge.reset()
    write_secret(tmp_path, SECRET)
    with pytest.raises(phone_bridge.BridgeUnreachable):
        phone_bridge.invoke("battery")
    assert phone_bridge.hello(fresh=True) is None


# ---------------------------------------------------------------- cache du hello

def test_get_hello_is_cached_10_s_and_cleared_on_connection_error(bridge, tmp_path, monkeypatch):
    write_secret(tmp_path, SECRET)
    clock = [1000.0]
    monkeypatch.setattr(phone_bridge, "_monotonic", lambda: clock[0])
    assert phone_bridge.hello(fresh=False) is not None
    assert phone_bridge.hello(fresh=False) is not None
    assert bridge.count("/v1/hello") == 1
    clock[0] += 10.5
    phone_bridge.hello(fresh=False)
    assert bridge.count("/v1/hello") == 2
    phone_bridge.hello(fresh=True)
    assert bridge.count("/v1/hello") == 3
    phone_bridge.forget()
    phone_bridge.hello(fresh=False)
    assert bridge.count("/v1/hello") == 4


def test_seen_routes_survive_a_failed_hello(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    phone_bridge.hello(fresh=True)
    bridge.sign = False
    assert phone_bridge.hello(fresh=True) is None
    assert phone_bridge.seen("/v1/sms/send") and not phone_bridge.seen("/v1/tap")


# ---------------------------------------------------------------- secret : lecture, adoption, rejet

def test_pending_secret_is_adopted_after_a_good_proof(bridge, tmp_path):
    write_secret(tmp_path, OTHER_SECRET)
    write_secret(tmp_path, SECRET, pending=True)
    assert phone_bridge.hello(fresh=True) is not None
    assert not (tmp_path / "bridge.pending.json").exists()
    assert json.loads((tmp_path / "bridge.json").read_text(encoding="utf-8")) == {"secret": SECRET}
    bridge.answers["/v1/battery"] = ok({"percentage": 50})
    assert phone_bridge.invoke("battery") == {"percentage": 50}


def test_pending_secret_with_a_wrong_proof_is_deleted_and_the_old_one_kept(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    write_secret(tmp_path, OTHER_SECRET, pending=True)   # l'app, elle, a SECRET : la preuve sera fausse
    assert phone_bridge.hello(fresh=True) is not None    # l'ancien secret marche encore
    assert not (tmp_path / "bridge.pending.json").exists()
    assert json.loads((tmp_path / "bridge.json").read_text(encoding="utf-8")) == {"secret": SECRET}


def test_pending_secret_is_kept_while_the_bridge_is_unreachable(monkeypatch, tmp_path):
    fake = FakeBridge()
    url = fake.url
    fake.close()
    monkeypatch.setattr(phone_bridge, "BRIDGE_URL", url)
    monkeypatch.setattr(phone_bridge, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(phone_bridge, "TIMEOUT_S", 2)
    phone_bridge.reset()
    write_secret(tmp_path, SECRET, pending=True)
    assert phone_bridge.hello(fresh=True) is None
    assert (tmp_path / "bridge.pending.json").exists() and not (tmp_path / "bridge.json").exists()


@pytest.mark.parametrize("status,code", [(429, "rate"), (500, "internal"), (503, "listener_off")])
def test_signed_hello_error_keeps_the_pending_secret(bridge, tmp_path, status, code):
    # Une erreur bien signée avec le secret en attente prouve qu'il est le bon : on attend, on n'efface rien.
    write_secret(tmp_path, SECRET, pending=True)
    bridge.hello_answer = (status, {"status": "error", "error": "saturé", "code": code})
    assert phone_bridge.hello(fresh=True) is None
    assert (tmp_path / "bridge.pending.json").exists() and not (tmp_path / "bridge.json").exists()
    bridge.hello_answer = None
    assert phone_bridge.hello(fresh=True) is not None
    assert json.loads((tmp_path / "bridge.json").read_text(encoding="utf-8")) == {"secret": SECRET}
    assert not (tmp_path / "bridge.pending.json").exists()


def test_signed_401_hello_still_deletes_the_pending_secret(bridge, tmp_path):
    write_secret(tmp_path, SECRET, pending=True)
    bridge.hello_answer = (401, {"status": "error", "error": "horloge", "code": "signature"})
    assert phone_bridge.hello(fresh=True) is None
    assert not (tmp_path / "bridge.pending.json").exists() and not (tmp_path / "bridge.json").exists()


def test_signed_but_unreadable_hello_is_a_refusal_not_a_crash(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    bridge.hello_answer = (200, {"pas": "une enveloppe"})
    assert phone_bridge.hello(fresh=True) is None


def test_a_pending_file_rewritten_during_the_hello_is_not_adopted_unchecked(bridge, tmp_path):
    write_secret(tmp_path, SECRET, pending=True)
    bridge.hello_gate = threading.Event()
    done: list = []
    worker = threading.Thread(target=lambda: done.append(phone_bridge.hello(fresh=True)))
    worker.start()
    deadline = time.monotonic() + 5
    while not bridge.headers and time.monotonic() < deadline:
        time.sleep(0.01)
    write_secret(tmp_path, OTHER_SECRET, pending=True)     # nouveau secret déposé pendant la vérification
    bridge.hello_gate.set()
    worker.join(10)
    assert done and done[0] is not None
    assert json.loads((tmp_path / "bridge.json").read_text(encoding="utf-8")) == {"secret": SECRET}
    assert json.loads((tmp_path / "bridge.pending.json").read_text(encoding="utf-8")) == {"secret": OTHER_SECRET}


def test_a_frozen_hello_does_not_hold_the_lock(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    bridge.hello_gate = threading.Event()
    workers = [threading.Thread(target=phone_bridge.hello, args=(True,)) for _ in range(2)]
    for worker in workers:
        worker.start()
    deadline = time.monotonic() + 5
    while len(bridge.headers) < 2 and time.monotonic() < deadline:
        time.sleep(0.01)
    probe = threading.Thread(target=lambda: (phone_bridge.seen("/v1/battery"), phone_bridge.forget()))
    probe.start()
    probe.join(2)
    arrived = len(bridge.headers)
    bridge.hello_gate.set()
    for worker in workers:
        worker.join(10)
    assert arrived == 2 and not probe.is_alive()   # deux hellos en même temps ; seen et forget sans attente


def test_pending_equal_to_the_adopted_secret_is_just_removed(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    write_secret(tmp_path, SECRET, pending=True)
    assert phone_bridge.hello(fresh=True) is not None
    assert not (tmp_path / "bridge.pending.json").exists() and bridge.count("/v1/hello") == 1


@pytest.mark.parametrize("content", ['{"secret": "court"}', "pas du json", '{"secret": 12}', "[]",
                                     '{"secret": "%s"}' % ("A" * 42 + "!")])
def test_malformed_secret_file_is_ignored(bridge, tmp_path, content):
    (tmp_path / "bridge.json").write_text(content, encoding="utf-8")
    assert phone_bridge.hello(fresh=True) is None and bridge.headers == []


def test_secret_file_is_reread_when_it_changes(bridge, tmp_path):
    path = write_secret(tmp_path, OTHER_SECRET)
    assert phone_bridge.hello(fresh=True) is None
    write_secret(tmp_path, SECRET)
    os.utime(path, ns=(time.time_ns(), time.time_ns() + 5_000_000_000))
    assert phone_bridge.hello(fresh=True) is not None


def test_no_secret_signature_or_body_in_the_logs(bridge, tmp_path, caplog):
    caplog.set_level(logging.DEBUG)
    write_secret(tmp_path, SECRET)
    write_secret(tmp_path, OTHER_SECRET, pending=True)
    phone_bridge.hello(fresh=True)
    phone_bridge.invoke("send_sms", "0470000000", "Message inventé pour Zorba")
    bridge.sign = False
    with pytest.raises(phone_bridge.BridgeDown):
        phone_bridge.invoke("set_clipboard", "presse-papiers inventé")
    text = caplog.text
    assert "refusé" in text   # le rejet du secret en attente est dit, sans contenu
    for private in (SECRET, OTHER_SECRET, "Zorba", "inventé", "0470000000", "X-Bridge-Sig"):
        assert private not in text
    for record in caplog.records:
        for header in bridge.headers:
            assert header.get("X-Bridge-Sig", "-") not in record.getMessage()


# ---------------------------------------------------------------- fond d'écran

PNG = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGNgYGD4DwABBAEAHnOcQAAAAABJRU5ErkJggg==")


def test_wallpaper_from_a_file_is_sent_in_base64(bridge, tmp_path):
    write_secret(tmp_path, SECRET)
    image = tmp_path / "fond.png"
    image.write_bytes(PNG)
    phone_bridge.invoke("set_wallpaper", str(image), True)
    assert bridge.bodies == [{"image_base64": base64.b64encode(PNG).decode("ascii"), "lockscreen": True}]


def test_wallpaper_refuses_big_files_odd_schemes_and_folders(bridge, tmp_path, monkeypatch):
    write_secret(tmp_path, SECRET)
    monkeypatch.setattr(phone_bridge, "WALLPAPER_MAX_BYTES", 10)
    big = tmp_path / "gros.png"
    big.write_bytes(b"x" * 11)
    for source in (str(big), "ftp://exemple.invalid/x.png", "file:///etc/passwd", str(tmp_path),
                   str(tmp_path / "absent.png")):
        with pytest.raises(phone.PhoneError):
            phone_bridge.invoke("set_wallpaper", source, False)
    assert bridge.count("/v1/wallpaper") == 0


def test_wallpaper_link_is_downloaded_with_few_redirects(bridge, tmp_path, monkeypatch):
    write_secret(tmp_path, SECRET)

    class Images(BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):
            return

        def do_GET(self):
            if self.path.startswith("/saut"):
                hops = int(self.path[5:] or 0)
                self.send_response(302)
                self.send_header("Location", "/image" if hops == 0 else "/saut%d" % (hops - 1))
                self.end_headers()
                return
            self.send_response(200)
            self.send_header("Content-Length", str(len(PNG)))
            self.end_headers()
            self.wfile.write(PNG)

    # 1.76 : `_download` refuse toute adresse non publique (test_fond_ecran_adresse.py le prouve) ; ici on ne mesure que
    # le nombre de redirections, vers un faux serveur local : le contrôle d'adresse est levé pour ce seul test.
    monkeypatch.setattr(phone_bridge, "_check_public", lambda link: None)
    images = ThreadingHTTPServer(("127.0.0.1", 0), Images)
    threading.Thread(target=images.serve_forever, daemon=True).start()
    base = "http://127.0.0.1:%d" % images.server_address[1]
    try:
        phone_bridge.invoke("set_wallpaper", base + "/saut2", False)   # 3 redirections : accepté
        assert bridge.bodies[-1]["image_base64"] == base64.b64encode(PNG).decode("ascii")
        with pytest.raises(phone.PhoneError):
            phone_bridge.invoke("set_wallpaper", base + "/saut3", False)   # 4 redirections : refusé
    finally:
        images.shutdown()
        images.server_close()


# ---------------------------------------------------------------- script d'enregistrement

def _bash() -> str | None:
    found = shutil.which("bash")
    if not found or (sys.platform == "win32" and "system32" in found.lower()):
        return None   # bash de WSL : pas le même HOME, pas fiable ici
    return found


def test_register_script_is_lf_and_never_prints_the_secret():
    raw = REGISTER.read_bytes()
    assert raw.count(b"\r") == 0 and raw.startswith(b"#!/data/data/com.termux/files/usr/bin/bash\n")
    text = raw.decode("utf-8")
    assert "bridge.pending.json" in text and "umask 077" in text
    assert 'echo "$SECRET"' not in text and "set -x" not in text


@pytest.mark.skipif(_bash() is None, reason="bash absent")
@pytest.mark.parametrize("by_argument", [False, True])
def test_register_script_writes_the_pending_file_then_python_adopts_it(bridge, tmp_path, by_argument):
    home = tmp_path / "maison"
    home.mkdir()
    env = {**os.environ, "HOME": str(home)}
    args = [_bash(), str(REGISTER)] + ([SECRET] if by_argument else [])
    done = subprocess.run(args, input="" if by_argument else SECRET + "\n", capture_output=True, text=True, env=env,
                          timeout=30)
    assert done.returncode == 0, done.stderr
    assert SECRET not in done.stdout + done.stderr
    pending = home / ".jarvis" / "bridge.pending.json"
    assert json.loads(pending.read_text(encoding="utf-8")) == {"secret": SECRET}
    assert not list((home / ".jarvis").glob(".bridge.pending.*"))
    phone_bridge.CONFIG_DIR = home / ".jarvis"
    assert phone_bridge.hello(fresh=True) is not None and not pending.exists()
    again = subprocess.run(args, input="" if by_argument else SECRET + "\n", capture_output=True, text=True,
                           env=env, timeout=30)
    assert again.returncode == 0 and not pending.exists()   # déjà adopté : sans effet


@pytest.mark.skipif(_bash() is None, reason="bash absent")
@pytest.mark.parametrize("argument", ["", "court"])
def test_register_script_reads_stdin_before_the_argument(tmp_path, argument):
    env = {**os.environ, "HOME": str(tmp_path)}
    done = subprocess.run([_bash(), str(REGISTER), argument], input=SECRET + "\n", capture_output=True, text=True,
                          env=env, timeout=30)
    assert done.returncode == 0, done.stderr
    pending = tmp_path / ".jarvis" / "bridge.pending.json"
    assert json.loads(pending.read_text(encoding="utf-8")) == {"secret": SECRET}


@pytest.mark.skipif(_bash() is None, reason="bash absent")
@pytest.mark.parametrize("bad",["", "court", "A" * 42 + "!", "A" * 44, "a b"])
def test_register_script_refuses_a_malformed_secret(tmp_path, bad):
    env = {**os.environ, "HOME": str(tmp_path)}
    done = subprocess.run([_bash(), str(REGISTER)], input=bad + "\n", capture_output=True, text=True, env=env,
                          timeout=30)
    assert done.returncode != 0 and not (tmp_path / ".jarvis" / "bridge.pending.json").exists()
    assert (bad == "" or bad not in done.stdout + done.stderr)
