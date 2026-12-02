"""Passation (côté serveur Termux) : tests 1 à 21 du cahier § 9, sur un vrai ThreadingHTTPServer (données factices)."""
import json
import logging
import threading
import time

import pytest

from clovis import handoff, handoff_files, lifecycle, phone_bridge, runtime, server
from tests import handoff_harness as hh
from tests.handoff_harness import Client

class FakeAgent:
    busy = False
    awaiting_confirmation = False


class FakeListen:
    opened = False

    def is_open(self) -> bool:
        return self.opened


class Env:
    def __init__(self, data, httpd, stop, stops, agent, listen):
        self.data, self.httpd, self.stop, self.stops, self.agent, self.listen = data, httpd, stop, stops, agent, listen
        self.client = Client(httpd.server_address[1])

    def wait_stop(self, timeout: float = 3.0) -> bool:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.stops:
                return True
            time.sleep(0.01)
        return bool(self.stops)

    def manifest(self) -> list[dict]:
        reply = self.client.open()
        assert reply.status == 200, reply.body
        return reply.json()["files"]


@pytest.fixture
def env(monkeypatch, tmp_path):
    monkeypatch.delenv(runtime.ENV_HOST, raising=False)
    data = tmp_path / "data"
    hh.build_data(data)
    monkeypatch.setattr(server, "CONFIG_DIR", data)
    monkeypatch.setattr(server, "CONFIG_FILE", data / "config.json")
    stops: list[str] = []
    monkeypatch.setattr(lifecycle, "stop_with_ceiling", lambda reason: stops.append(reason))   # jamais le vrai arrêt
    monkeypatch.setattr(handoff, "SETTLE_S", 0.0)
    monkeypatch.setattr(handoff, "GUARD_TICK_S", 0.01)
    agent, listen = FakeAgent(), FakeListen()
    monkeypatch.setattr(server.ClovisHandler, "agent", agent, raising=False)
    monkeypatch.setattr(server.ClovisHandler, "listen_desk", listen, raising=False)
    handoff.reset()
    stop = threading.Event()
    handoff.arm(stop, data)
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)
    threading.Thread(target=httpd.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()
    yield Env(data, httpd, stop, stops, agent, listen)
    httpd.shutdown()
    httpd.server_close()
    handoff.reset()


def no_key(env, route="open", method="POST", body=b"{}"):
    """Réponse de référence : la même requête sans aucune clé (chemin normal, 401)."""
    path = "/api/handoff/" + route
    headers = {"Content-Length": str(len(body))} if method == "POST" else {}
    return env.client.raw(method, path, body if method == "POST" else None, headers)


def assert_like_no_key(env, reply, route="open"):
    reference = no_key(env, route)
    assert reference.status == 401 and reference.json() == {
        "error": "clé d'appairage absente ou invalide", "host": runtime.server_host()}
    assert (reply.status, reply.body, reply.stable_headers()) == (
        reference.status, reference.body, reference.stable_headers())


# ---------------------------------------------------------------- 1 à 6 : porte fermée, échecs, fenêtre

def test_route_absent_in_app_mode(env, monkeypatch):
    monkeypatch.setenv(runtime.ENV_HOST, runtime.HOST_APP)
    touched = []
    monkeypatch.setattr(handoff, "_load_keys", lambda *a, **k: touched.append(1))
    monkeypatch.setattr(handoff_files, "read_config", lambda *a, **k: touched.append(2))
    reply = env.client.open()
    assert_like_no_key(env, reply)
    assert touched == [] and not env.stop.is_set() and env.stops == []


def test_unsigned_or_bad_proof_is_401_like_no_key(env):
    client = env.client
    assert_like_no_key(env, client.raw("POST", "/api/handoff/open", b"{}", {"Content-Length": "2"}))
    assert_like_no_key(env, client.call("open", {}, key=hh.mac("autre-cle", "x")))
    assert_like_no_key(env, client.call("open", {}, proof_key="mauvaise-cle-d-appairage"))
    reply = client.call("open", {})   # bonne requête ensuite : la porte n'est pas fermée par 2 échecs
    assert reply.status == 200


def test_origin_or_referer_refused(env):
    for name in ("Origin", "Referer"):
        assert_like_no_key(env, env.client.call("open", {}, extra={name: "http://127.0.0.1:1"}))
    assert_like_no_key(env, env.client.call("open", {}, extra={"X-Clovis-Key": "mauvaise"}))
    assert_like_no_key(env, env.client.call("open", {}, extra={"Transfer-Encoding": "chunked"}))
    for _ in range(6):   # ce ne sont pas des échecs comptés : la porte reste ouverte
        env.client.call("open", {}, extra={"Origin": "http://x"})
    assert env.client.open().status == 200


def test_get_is_401_like_no_key(env):
    client = env.client
    headers = client.signed_headers("/api/handoff/open", b"", method="GET")
    reply = client.raw("GET", "/api/handoff/open", None, headers)
    reference = no_key(env, method="GET")
    assert reference.status == 401
    assert (reply.status, reply.body, reply.stable_headers()) == (reference.status, reference.body,
                                                                  reference.stable_headers())
    assert not env.stop.is_set()


def test_clock_skew_and_replayed_nonce_refused(env):
    client, now = env.client, int(time.time() * 1000)
    env.agent.busy = True   # réponse 409 signée : la requête est valable, mais rien ne se passe
    assert client.call("open", {}, time_ms=now - 11_000).status == 401
    assert client.call("open", {}, time_ms=now + 11_000).status == 401
    first = client.call("open", {}, nonce="ab" * 16)
    assert first.status == 409
    again = client.call("open", {}, nonce="ab" * 16)
    assert_like_no_key(env, again)
    assert client.call("open", {}, time_ms=now - 9_000).status == 409   # dans la fenêtre


def test_nonce_set_is_purged_beyond_twice_the_window(env, monkeypatch):
    env.agent.busy = True
    for index in range(5):
        assert env.client.call("open", {}, nonce="%032x" % index).status == 409
    assert len(handoff._S.nonces) == 5
    real = time.time
    monkeypatch.setattr(handoff, "_now_ms", lambda: int(real() * 1000) + 25_000)
    assert env.client.call("open", {}, time_ms=int(real() * 1000) + 25_000).status == 409
    assert len(handoff._S.nonces) == 1


def test_five_failures_close_the_route(env):
    for _ in range(5):
        assert env.client.call("open", {}, key=hh.mac("mauvaise", "x")).status == 401
    reply = env.client.open()   # même une requête parfaite : route fermée pour la vie du processus
    assert_like_no_key(env, reply)
    assert not env.stop.is_set()


@pytest.mark.parametrize("extra", [{"X-Handoff-Time": "abc"}, {"X-Handoff-Nonce": "zz"}, {"X-Handoff-Sig": "12"},
                                   {"Content-Length": "70000"}])
def test_malformed_requests_pass_through_without_counting(env, extra):
    for _ in range(6):
        reply = env.client.call("open", {}, extra=extra)
        assert reply.status == 401
    assert env.client.open().status == 200


def test_missing_header_and_query_pass_through(env):
    client = env.client
    headers = client.signed_headers("/api/handoff/open", b"{}")
    del headers["X-Handoff-Proof"]
    assert client.raw("POST", "/api/handoff/open", b"{}", headers).status == 401
    path = "/api/handoff/open?x=1"
    assert client.raw("POST", path, b"{}", client.signed_headers(path, b"{}")).status == 401
    assert client.open().status == 200


# ---------------------------------------------------------------- 7 à 9 : gel, occupé, session unique

def test_open_freezes_other_routes_503_and_sets_stop(env):
    reply = env.client.open()
    assert reply.status == 200 and env.stop.is_set()
    assert env.client.verify("/api/handoff/open", reply)
    for path in ("/", "/api/events?since=0", "/api/copilot/pending"):
        for headers in ({}, {"X-Clovis-Key": hh.PAIR_KEY}):
            frozen = env.client.raw("GET", path, None, headers)
            assert frozen.status == 503 and frozen.json() == {"error": "passation en cours"}, path
    for headers in ({}, {"X-Clovis-Key": hh.PAIR_KEY}):
        body = json.dumps({"text": "coucou"}).encode()
        posted = env.client.raw("POST", "/api/chat", body, {**headers, "Content-Length": str(len(body))})
        assert posted.status == 503 and posted.json() == {"error": "passation en cours"}
        assert (posted.header("Connection") or "").lower() == "close"
    unsigned = env.client.raw("POST", "/api/handoff/chunk", b"{}", {"Content-Length": "2"})
    assert unsigned.status == 503   # même une requête de passation non authentifiée
    assert env.client.chunk("memory.json", 0, 10).status == 200   # l'authentifiée passe


def test_open_refused_when_agent_busy(env):
    for attribute, target in (("busy", env.agent), ("awaiting_confirmation", env.agent), ("opened", env.listen)):
        setattr(target, attribute, True)
        reply = env.client.open()
        assert reply.status == 409 and reply.json() == {"error": "occupe"}
        assert env.client.verify("/api/handoff/open", reply)
        assert not env.stop.is_set() and env.stops == []
        assert env.client.raw("GET", "/", None, {}).status == 200   # pas gelé
        setattr(target, attribute, False)
    assert env.client.open().status == 200   # le refus n'a pas consommé la session


def test_busy_agent_after_freeze_unfreezes(env, monkeypatch):
    """Course : l'agent devient occupé entre le premier contrôle et le gel -> dégel, 409, rien d'arrêté."""
    calls = []

    def flaky() -> bool:
        calls.append(1)
        return len(calls) >= 2

    monkeypatch.setattr(handoff, "_busy", lambda handler: flaky())
    reply = env.client.open()
    assert reply.status == 409 and reply.json() == {"error": "occupe"} and len(calls) == 2
    assert not env.stop.is_set() and env.client.raw("GET", "/", None, {}).status == 200


def test_second_open_is_409(env):
    assert env.client.open().status == 200
    second = env.client.call("open", {})
    assert second.status == 409 and env.client.verify("/api/handoff/open", second)


def test_unreadable_config_gives_409_without_session(env, monkeypatch):
    def unreadable(root):
        raise ValueError("illisible")

    original = handoff_files.read_config
    monkeypatch.setattr(handoff_files, "read_config", unreadable)
    reply = env.client.open()
    assert reply.status == 409 and reply.json() == {"error": "config"} and env.client.verify("/api/handoff/open", reply)
    assert not env.stop.is_set() and env.client.raw("GET", "/", None, {}).status == 200
    monkeypatch.setattr(handoff_files, "read_config", original)   # hors de la panne, la session s'ouvre : rien n'avait été consommé
    assert env.client.open().status == 200


def test_ceiling_and_read_error_end_the_session(env, monkeypatch):
    monkeypatch.setattr(handoff_files, "MAX_FILES", 3)
    reply = env.client.open()
    assert reply.status == 409 and reply.json() == {"error": "plafond"} and env.client.verify("/api/handoff/open", reply)
    assert env.wait_stop() and env.client.raw("GET", "/", None, {}).status == 503


def test_read_error_gives_lecture_then_stop(env, monkeypatch):
    def boom(entry):
        raise OSError("erreur d'E/S")

    monkeypatch.setattr(handoff_files, "digest_entry", boom)
    reply = env.client.open()
    assert reply.status == 409 and reply.json() == {"error": "lecture"}
    assert env.wait_stop()


# ---------------------------------------------------------------- 10 à 12 bis : manifeste et filtrage

def test_manifest_is_the_whitelist_only(env):
    reply = env.client.open()
    body = reply.json()
    names = {f["name"] for f in body["files"]}
    assert names == set(hh.COPIED) | {"config.json"}
    for excluded in hh.EXCLUDED_FILES + ["bridge.json"]:
        assert excluded not in names
    assert body["ignored"] == hh.EXPECTED_IGNORED and body["google"] == "copie"
    assert body["total"] == sum(f["size"] for f in body["files"])
    assert 0 < body["expires"] <= 600 and len(body["session"]) == 32
    assert [f["name"] for f in body["files"]] == sorted(names)
    for entry in body["files"]:
        assert set(entry) == {"name", "size", "sha256"}


def test_symlink_and_fifo_ignored(env):
    import os
    made = []
    makers = (("people.json", lambda path: os.symlink(env.data / "memory.json", path)),
              ("notes.json", lambda path: os.mkfifo(path)))
    for name, maker in makers:
        path = env.data / name
        path.unlink()
        try:
            maker(path)
            made.append(name)
        except (OSError, NotImplementedError, AttributeError):
            path.write_bytes(b"{}")   # impossible ici : on rend le fichier ordinaire
    if not made:
        pytest.skip("ni lien symbolique ni FIFO possibles ici (voir test_only_regular_files_are_kept)")
    body = env.client.open().json()
    names = {f["name"] for f in body["files"]}
    assert not names & set(made) and body["ignored"] == hh.EXPECTED_IGNORED + len(made)


def test_config_filtered(env):
    files = env.manifest()
    entry = next(f for f in files if f["name"] == "config.json")
    served = env.client.fetch("config.json", entry["size"])
    assert hh.sha(served) == entry["sha256"]
    out = json.loads(served)
    assert "pair_key" not in out and "portal_token" not in out and out["phone_backend"] == "app"
    expected = {k: v for k, v in hh.CONFIG.items() if k not in ("pair_key", "portal_token", "phone_backend")}
    assert {k: v for k, v in out.items() if k != "phone_backend"} == expected


@pytest.mark.parametrize("source, listed, word", [("colle", False, "colle"), ("builtin", True, "copie")])
def test_google_pasted_client_not_exported(env, caplog, source, listed, word):
    (env.data / "google.json").write_text(json.dumps({"client_source": source, "client_secret": "cs-factice"}),
                                          encoding="utf-8")
    with caplog.at_level(logging.INFO, logger="clovis.handoff"):
        body = env.client.open().json()
    assert ("google.json" in {f["name"] for f in body["files"]}) is listed and body["google"] == word
    assert "cs-factice" not in caplog.text and "colle" not in caplog.text.replace("client collé", "")


def test_google_absent(env):
    (env.data / "google.json").unlink()
    assert env.client.open().json()["google"] == "absent"


# ---------------------------------------------------------------- 13 à 16 : morceaux, changement, fin

def test_chunks_rebuild_each_file_bytewise(env):
    files = env.manifest()
    sizes = {f["name"]: f for f in files}
    assert sizes["topo/topo-2026-12-01.mp3"]["size"] == 3 * hh.MiB
    for name, entry in sizes.items():
        data = env.client.fetch(name, entry["size"]) if entry["size"] else b""
        assert hh.sha(data) == entry["sha256"] and len(data) == entry["size"], name
        if name in hh.COPIED:
            assert data == hh.COPIED[name], name
    assert env.client.fetch("memory.json", len(hh.MEMORY)) == hh.MEMORY   # à l'octet près (CRLF compris)
    reply = env.client.chunk("topo/topo-2026-12-01.mp3", 2 * hh.MiB, hh.MiB)
    assert reply.status == 200 and reply.header("Content-Type") == "application/octet-stream"
    assert reply.body == hh.MP3[2 * hh.MiB:] and env.client.verify("/api/handoff/chunk", reply)
    short = env.client.chunk("memory.json", 3, 10 * hh.MiB // 10)
    assert short.status == 200 and short.body == hh.MEMORY[3:]   # la fin du fichier raccourcit le morceau


@pytest.mark.parametrize("how", ["size", "mtime", "inode"])
def test_changed_file_gives_409(env, how):
    env.manifest()
    target = env.data / "memory.json"
    if how == "size":
        target.write_bytes(hh.MEMORY + b"x")
    elif how == "mtime":
        hh.move_ns(target, 5_000_000_000)
    else:
        info = target.stat()
        copy = env.data / "memory.copie"
        copy.write_bytes(hh.MEMORY)
        import os
        os.utime(copy, ns=(info.st_atime_ns, info.st_mtime_ns))
        os.replace(copy, target)
    reply = env.client.chunk("memory.json", 0, 10)
    assert reply.status == 409 and reply.json() == {"error": "change"} and env.client.verify("/api/handoff/chunk", reply)
    assert env.wait_stop()
    assert env.client.chunk("people.json", 0, 5).status == 409   # la session est finie


def test_original_config_is_rechecked_on_each_chunk(env):
    files = env.manifest()
    hh.move_ns(env.data / "config.json", 5_000_000_000)
    entry = next(f for f in files if f["name"] == "config.json")
    reply = env.client.chunk("config.json", 0, entry["size"])
    assert reply.status == 409 and reply.json() == {"error": "change"}


@pytest.mark.parametrize("payload", [
    {"session": "S", "name": "memory.json", "offset": 0},
    {"session": "S", "name": "memory.json", "offset": 0, "length": 5, "plus": 1},
    {"session": 5, "name": "memory.json", "offset": 0, "length": 5},
    {"session": "S", "name": 7, "offset": 0, "length": 5},
    {"session": "S", "name": "memory.json", "offset": True, "length": 5},
    {"session": "S", "name": "memory.json", "offset": 0, "length": True},
    {"session": "S", "name": "memory.json", "offset": "0", "length": 5},
    {"session": "S", "name": "memory.json", "offset": 0.0, "length": 5},
    {"session": "S", "name": "memory.json", "offset": 0, "length": 0},
    {"session": "S", "name": "memory.json", "offset": 0, "length": hh.MiB + 1},
    {"session": "S", "name": "memory.json", "offset": -1, "length": 5},
    {"session": "S", "name": "memory.json", "offset": len(hh.MEMORY), "length": 5},
    {"session": "S", "name": "inconnu.json", "offset": 0, "length": 5},
    {"session": "S", "name": "../config.json", "offset": 0, "length": 5},
    {"session": "S", "name": "bridge.json", "offset": 0, "length": 5},
    {"session": "mauvaise", "name": "memory.json", "offset": 0, "length": 5},
])
def test_bad_chunk_request_is_400_signed_and_keeps_the_session(env, payload):
    env.manifest()
    payload = {**payload, **({"session": env.client.session} if payload.get("session") == "S" else {})}
    reply = env.client.call("chunk", payload)
    assert reply.status == 400 and env.client.verify("/api/handoff/chunk", reply), payload
    assert env.client.chunk("memory.json", 0, 5).status == 200
    assert not env.stops


@pytest.mark.parametrize("raw", [b"pas du json", b"[1]", b"\xff"])
def test_chunk_with_unreadable_body_is_400(env, raw):
    env.manifest()
    reply = env.client.call("chunk", raw)
    assert reply.status == 400 and env.client.verify("/api/handoff/chunk", reply)


def test_chunk_before_open_is_409(env):
    reply = env.client.call("chunk", {"session": "a" * 32, "name": "memory.json", "offset": 0, "length": 5})
    assert reply.status == 409 and env.client.verify("/api/handoff/chunk", reply)
    assert not env.stop.is_set()


def test_finish_ok_then_stop_requested(env):
    files = env.manifest()
    reply = env.client.finish(files)
    assert reply.status == 200 and reply.json()["ok"] is True and env.client.verify("/api/handoff/finish", reply)
    assert env.wait_stop() and env.stops == ["passation"]
    assert env.client.raw("GET", "/", None, {}).status == 503   # jamais de dégel
    assert env.client.call("open", {}).status == 409


@pytest.mark.parametrize("how", ["content", "digest", "count", "appeared", "vanished", "config", "badbody"])
def test_finish_changed_409_then_stop(env, how):
    files = env.manifest()
    if how == "content":
        (env.data / "people.json").write_bytes(b'{"p": [1]}')
    elif how == "appeared":
        (env.data / "journal" / "2026-12-02.jsonl").write_bytes(b"{}\n")
    elif how == "vanished":
        (env.data / "notes.json").unlink()
    elif how == "config":
        hh.move_ns(env.data / "config.json", 5_000_000_000)
    if how == "digest":
        reply = env.client.call("finish", {"session": env.client.session, "manifest_sha256": "0" * 64,
                                           "count": len(files)})
    elif how == "count":
        reply = env.client.call("finish", {"session": env.client.session, "manifest_sha256": hh.sha(b""),
                                           "count": len(files) + 1})
    elif how == "badbody":
        reply = env.client.call("finish", {"session": env.client.session, "count": True})
        assert reply.status == 400 and env.client.verify("/api/handoff/finish", reply)
        return
    else:
        reply = env.client.finish(files)
    assert reply.status == 409 and env.client.verify("/api/handoff/finish", reply)
    assert env.wait_stop() and env.stops == ["passation"]


# ---------------------------------------------------------------- 17 : délais (horloge injectée)

class Clock:
    def __init__(self):
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


def test_session_expires_and_idle_60s_stop(env, monkeypatch):
    clock = Clock()
    monkeypatch.setattr(handoff, "_monotonic", clock)
    reply = env.client.open()
    assert reply.status == 200 and 595 <= reply.json()["expires"] <= 600
    clock.now += 59
    time.sleep(0.1)
    assert not env.stops
    clock.now += 2   # 61 s sans requête
    assert env.wait_stop()
    time.sleep(0.1)
    assert env.stops == ["passation"]   # une seule demande d'arrêt
    assert env.client.raw("GET", "/", None, {}).status == 503


def test_total_window_of_10_minutes(env, monkeypatch):
    clock = Clock()
    monkeypatch.setattr(handoff, "_monotonic", clock)
    env.manifest()
    for _ in range(14):   # une requête toutes les 40 s : jamais 60 s d'inactivité
        clock.now += 40
        assert env.client.chunk("memory.json", 0, 5).status == 200
    time.sleep(0.1)
    assert not env.stops
    clock.now += 45   # 605 s au total
    assert env.wait_stop()
    assert env.client.chunk("memory.json", 0, 5).status == 409


def test_idle_does_not_run_during_a_request(env, monkeypatch):
    clock = Clock()
    monkeypatch.setattr(handoff, "_monotonic", clock)
    env.manifest()
    clock.now += 30
    handoff._S.inflight += 1   # une requête est en cours de traitement
    clock.now += 120
    time.sleep(0.15)
    assert not env.stops
    handoff._S.inflight -= 1
    handoff._S.touched = clock.now
    time.sleep(0.1)
    assert not env.stops


def test_no_guard_thread_before_open(env):
    assert not [t for t in threading.enumerate() if t.name == "clovis-handoff-guard"]
    env.manifest()
    assert [t for t in threading.enumerate() if t.name == "clovis-handoff-guard"][0].daemon


# ---------------------------------------------------------------- 18 à 21 : écriture, load_config, signatures, journal

def test_nothing_written_in_data_dir(env):
    before = hh.snapshot(env.data)
    files = env.manifest()
    for entry in files:
        if entry["size"]:
            env.client.fetch(entry["name"], entry["size"])
    env.client.raw("GET", "/", None, {})
    assert env.client.finish(files).status == 200
    assert env.wait_stop()
    assert hh.snapshot(env.data) == before


def test_load_config_never_called(env, monkeypatch):
    def forbidden():
        raise AssertionError("load_config appelé")

    monkeypatch.setattr(server, "load_config", forbidden)
    files = env.manifest()
    assert env.client.chunk("memory.json", 0, 5).status == 200
    assert env.client.raw("GET", "/api/events?since=0", None, {"X-Clovis-Key": hh.PAIR_KEY}).status == 503
    body = b"{}"
    assert env.client.raw("POST", "/api/chat", body, {"Content-Length": "2"}).status == 503
    assert env.client.finish(files).status == 200


def test_responses_signed_with_derived_handoff_key(env):
    vectors = hh.CONTRACT
    secret, key = vectors["secret"], vectors["derived_key"]
    assert handoff.derive_key(secret) == key == hh.DERIVED
    for name in ("request_json", "request_binary"):
        item = vectors[name]
        body = item["body"].encode() if "body" in item else bytes.fromhex(item["body_hex"])
        assert hh.sha(body) == item["body_sha256"]
        assert handoff.request_sig(key, item["method"], item["path"], vectors["time_ms"], vectors["nonce"], body) \
            == item["sig"]
    for name in ("response_json", "response_binary"):
        item = vectors[name]
        body = item["body"].encode() if "body" in item else bytes.fromhex(item["body_hex"])
        assert handoff.response_sig(key, item["path"], item["nonce"], item["status"], body) == item["sig"]
    rejected = vectors["bridge_signatures_to_reject"]
    resp = rejected["response"]
    bridge_resp = phone_bridge.response_signature(secret, resp["nonce"], resp["status"], resp["body"].encode())
    assert bridge_resp == resp["sig"] != vectors["response_json"]["sig"]
    assert handoff.response_sig(key, resp["path"], resp["nonce"], resp["status"], resp["body"].encode()) != bridge_resp
    req = rejected["request"]
    bridge_req = phone_bridge.request_signature(secret, req["method"], req["path"], vectors["time_ms"],
                                                vectors["nonce"], req["body"].encode())
    assert bridge_req == req["sig"] != vectors["request_json"]["sig"]
    assert handoff.request_sig(key, req["method"], req["path"], vectors["time_ms"], vectors["nonce"],
                               req["body"].encode()) != bridge_req
    assert phone_bridge.request_signature(key, "POST", "/api/handoff/chunk", vectors["time_ms"], vectors["nonce"],
                                          req["body"].encode()) != vectors["request_json"]["sig"]
    assert vectors["proof"] == __import__("clovis.pc_call", fromlist=["x"]).hello_proof(vectors["pair_key"],
                                                                                         vectors["nonce"])


def test_live_responses_are_all_signed_and_foreign_formulas_refused(env):
    client = env.client
    files = env.manifest()
    path = "/api/handoff/chunk"
    for body in (b"zzz", b"[]"):   # corps invalides : 400 signé
        reply = client.call("finish", body)
        assert reply.status == 400 and client.verify("/api/handoff/finish", reply)
    ok = client.chunk("memory.json", 0, 5)
    assert client.verify(path, ok)
    bad = client.chunk("memory.json", 0, 0)
    assert bad.status == 400 and client.verify(path, bad)
    forged = hh.mac(hh.BRIDGE_KEY, "resp\n%s\n%d\n%s" % (client.last_nonce, bad.status, hh.sha(bad.body)))
    assert forged != bad.header("X-Handoff-Sig")
    assert files   # la session reste ouverte


def test_request_signed_with_the_bridge_formula_is_refused(env):
    client, path, body = env.client, "/api/handoff/open", b"{}"
    headers = client.signed_headers(path, body)
    headers["X-Handoff-Sig"] = phone_bridge.request_signature(
        hh.BRIDGE_KEY, "POST", path, headers["X-Handoff-Time"], headers["X-Handoff-Nonce"], body)
    assert_like_no_key(env, client.raw("POST", path, body, headers))


def test_log_has_no_value_nor_filename(env, caplog):
    import re
    with caplog.at_level(logging.INFO, logger="clovis.handoff"):
        body = env.client.open().json()
        env.client.finish(body["files"])
        env.wait_stop()
    forbidden = [hh.PAIR_KEY, hh.BRIDGE_KEY, hh.DERIVED, "journal/", "2026-1", "confidence", "rt-factice", "sk-factice",
                 "cle-factice-xyz", "jeton-factice", "topo-2026", "pj.bin", "Traceback"]
    for text in forbidden:
        assert text not in caplog.text, text
    config_sha = next(f["sha256"] for f in body["files"] if f["name"] == "config.json")[:12]
    allowed = re.compile(
        r"passation : ([\w.\-]+, \d+ octets(, \d+ entrées)?|journal, \d+ jours, \d+ octets|topo, \d+ fichiers, \d+ octets"
        r"|réglages, empreinte [0-9a-f]{12}|réglages, phone_backend (forcé|déjà app)|google, (copié|client collé, non copié)"
        r"|\d+ fichiers, \d+ octets, \d+ ignorés|ouverte|finie)")
    messages = [r.getMessage() for r in caplog.records if r.name == "clovis.handoff"]
    assert messages and all(allowed.fullmatch(m) for m in messages), [m for m in messages if not allowed.fullmatch(m)]
    assert "passation : réglages, empreinte " + config_sha in messages
    assert "passation : journal, 2 jours, %d octets" % sum(
        len(v) for k, v in hh.COPIED.items() if k.startswith("journal/")) in messages
    assert "passation : topo, 2 fichiers, %d octets" % (len(hh.COPIED["topo/state.json"]) + len(hh.MP3)) in messages
    assert "passation : memory.json, %d octets, 2 entrées" % len(hh.MEMORY) in messages
    assert "passation : routines.json.bad, %d octets" % len(hh.COPIED["routines.json.bad"]) in messages
    assert "passation : google, copié" in messages and "passation : réglages, phone_backend forcé" in messages
    assert "passation : %d fichiers, %d octets, %d ignorés" % (len(body["files"]), body["total"],
                                                              body["ignored"]) in messages
