"""Passation, corrections de la relecture 06 (O1 à O3, C3 à C8) : session qui finit toujours par l'arrêt, nonce atomique,
ordre « réponse puis arrêt », échecs après l'open, instantané de configuration, occupation, trous de test."""
import http.client
import json
import logging
import shutil
import threading
import time
from types import SimpleNamespace

import pytest

from clovis import handoff, handoff_files, lifecycle
from tests import handoff_harness as hh
from tests.test_handoff_export import Clock, env  # noqa: F401  (fixture `env`)

NO_REPLY = (ConnectionError, http.client.HTTPException)


def guards() -> list:
    return [t for t in threading.enumerate() if t.name == "clovis-handoff-guard"]


def fake_time(monkeypatch, on_sleep) -> None:
    """Remplace `time` DANS handoff : `sleep` (l'attente après `stop.set()`) appelle `on_sleep`, le reste est réel."""
    monkeypatch.setattr(handoff, "time", SimpleNamespace(sleep=lambda seconds: on_sleep(), monotonic=time.monotonic,
                                                         time=time.time))
    monkeypatch.setattr(handoff, "SETTLE_S", 1.0)


# ---------------------------------------------------------------- O1 : la session finit toujours par l'arrêt

def test_o1_reply_failure_after_the_end_still_requests_the_stop(env, monkeypatch):   # noqa: F811
    files = env.manifest()

    def broken(*args, **kwargs):
        raise BrokenPipeError("le client a coupé")

    monkeypatch.setattr(handoff, "_reply", broken)
    with pytest.raises(NO_REPLY):
        env.client.finish(files)
    assert env.wait_stop() and env.stops == ["passation"]
    time.sleep(0.1)
    assert env.stops == ["passation"]   # une seule demande
    assert env.client.raw("GET", "/", None, {}).status == 503


def test_o1_busy_raising_in_the_freeze_unfreezes_and_refuses(env, monkeypatch):   # noqa: F811
    calls = []

    def flaky(handler) -> bool:
        calls.append(1)
        if len(calls) == 2:
            raise RuntimeError("lecture de l'agent impossible")
        return False

    real = handoff._busy
    monkeypatch.setattr(handoff, "_busy", flaky)
    reply = env.client.open()
    assert reply.status == 409 and reply.json() == {"error": "occupe"} and env.client.verify("/api/handoff/open", reply)
    assert not handoff._S.frozen and not handoff._S.opened and guards() == []
    assert not env.stop.is_set() and env.stops == []
    assert env.client.raw("GET", "/", None, {}).status == 200
    monkeypatch.setattr(handoff, "_busy", real)
    assert env.client.open().status == 200   # rien n'avait été consommé


def test_o1_open_failing_before_the_freeze_ends_and_freezes_for_good(env, monkeypatch):   # noqa: F811
    original = handoff_files.read_config

    def boom(root):
        raise RuntimeError("panne imprévue")

    monkeypatch.setattr(handoff_files, "read_config", boom)
    reply = env.client.open()
    assert reply.status == 409 and env.client.verify("/api/handoff/open", reply)
    assert env.wait_stop() and env.stops == ["passation"]
    assert env.client.raw("GET", "/", None, {}).status == 503   # gelé : jamais de dégel avant l'arrêt
    monkeypatch.setattr(handoff_files, "read_config", original)
    again = env.client.call("open", {})
    assert again.status == 409 and again.json() == {"error": "session"}   # pas de nouvelle session
    assert guards() == [] and env.stops == ["passation"]


def test_o1_guard_requests_the_stop_when_the_end_left_no_stop(env, monkeypatch):   # noqa: F811
    clock = Clock()
    monkeypatch.setattr(handoff, "_monotonic", clock)
    env.manifest()
    handoff._mark_end(handoff._S, "essai")   # fin de session sans que personne ne demande l'arrêt
    clock.now += 1
    time.sleep(0.1)
    assert env.stops == []   # grâce : l'arrêt normal passe d'abord, après l'envoi de la réponse
    clock.now += handoff.GRACE_S
    assert env.wait_stop()
    time.sleep(0.1)
    assert env.stops == ["passation"]


# ---------------------------------------------------------------- O2 : un nonce ne passe qu'une fois, même en parallèle

def test_o2_same_nonce_in_parallel_is_served_once(env, monkeypatch):   # noqa: F811
    env.agent.busy = True   # réponse 409 signée : la requête est valable, rien ne se passe
    barrier, seen = threading.Barrier(2), threading.local()
    real = handoff.hmac.compare_digest

    def meeting(a, b):
        if not getattr(seen, "done", False):   # les deux requêtes se retrouvent AVANT d'inscrire le nonce
            seen.done = True
            try:
                barrier.wait(timeout=2)
            except threading.BrokenBarrierError:
                pass
        return real(a, b)

    monkeypatch.setattr(handoff.hmac, "compare_digest", meeting)
    path, body = "/api/handoff/open", b"{}"
    headers = env.client.signed_headers(path, body)
    statuses = []

    def send():
        statuses.append(hh.Client(env.httpd.server_address[1]).raw("POST", path, body, headers).status)

    threads = [threading.Thread(target=send) for _ in range(2)]
    [t.start() for t in threads]
    [t.join(10) for t in threads]
    assert sorted(statuses) == [401, 409]


# ---------------------------------------------------------------- O3 : l'arrêt vient APRÈS la réponse reçue par le client

def test_o3_stop_waits_for_the_client_to_have_read_the_reply(env, monkeypatch):   # noqa: F811
    """L'espion d'arrêt attend un événement levé par le test APRÈS la lecture de la réponse : un arrêt demandé avant
    l'envoi bloquerait ici (le client ne recevrait rien) et l'attente échouerait par délai."""
    files = env.manifest()
    read_done, waited = threading.Event(), []

    def spy(reason):
        waited.append(read_done.wait(3))
        env.stops.append(reason)

    monkeypatch.setattr(lifecycle, "stop_with_ceiling", spy)
    reply = env.client.finish(files)   # le client lit la réponse en entier
    read_done.set()
    assert reply.status == 200 and env.client.verify("/api/handoff/finish", reply)
    assert env.wait_stop() and waited == [True]


def test_o3_stop_is_not_sent_before_the_reply_is_written(env, monkeypatch):   # noqa: F811
    files = env.manifest()
    events = []
    real_send = handoff._send

    def spy_send(handler, status, body, kind, extra=()):
        real_send(handler, status, body, kind, extra)
        events.append("réponse envoyée")

    monkeypatch.setattr(handoff, "_send", spy_send)
    monkeypatch.setattr(lifecycle, "stop_with_ceiling", lambda reason: events.append("arrêt"))
    assert env.client.finish(files).status == 200
    assert env.wait_stop() or events
    time.sleep(0.1)
    assert events == ["réponse envoyée", "arrêt"]


# ---------------------------------------------------------------- C3 : échecs comptés après l'open, requêtes valables servies

def test_c3_failures_after_the_open_are_counted_logged_but_the_session_is_served(env, caplog):   # noqa: F811
    env.manifest()
    with caplog.at_level(logging.INFO, logger="clovis.handoff"):
        for _ in range(7):
            bad = env.client.call("chunk", {"session": env.client.session, "name": "memory.json", "offset": 0,
                                            "length": 5}, key=hh.mac("mauvaise", "x"))
            assert bad.status == 503   # non authentifiée pendant le gel
        assert env.client.chunk("memory.json", 0, 5).status == 200   # l'authentifiée est toujours servie
    assert handoff._S.failures == 7
    lines = [r.getMessage() for r in caplog.records if "échec" in r.getMessage()]
    assert len(lines) == 7
    for forbidden in (hh.PAIR_KEY, hh.BRIDGE_KEY, hh.DERIVED, "memory.json"):
        assert forbidden not in caplog.text


def test_c3_five_failures_before_the_open_still_close_the_route(env):   # noqa: F811
    for _ in range(5):
        assert env.client.call("open", {}, key=hh.mac("mauvaise", "x")).status == 401
    assert env.client.open().status == 401 and not env.stop.is_set()


# ---------------------------------------------------------------- C4 : configuration relue après l'attente

def test_c4_config_changed_during_the_wait_is_taken_after_it(env, monkeypatch):   # noqa: F811
    def rewrite():
        config = {**hh.CONFIG, "ajout-pendant-l-attente": [1, 2]}
        (env.data / "config.json").write_text(json.dumps(config, indent=2), encoding="utf-8")

    fake_time(monkeypatch, rewrite)
    reply = env.client.open()
    assert reply.status == 200, reply.body
    entry = next(f for f in reply.json()["files"] if f["name"] == "config.json")
    served = env.client.fetch("config.json", entry["size"])   # pas de 409 « change »
    assert hh.sha(served) == entry["sha256"] and b"ajout-pendant-l-attente" in served
    assert b"pair_key" not in served and not env.stops


def test_c4_config_unreadable_after_the_wait_gives_409_config_and_ends(env, monkeypatch):   # noqa: F811
    fake_time(monkeypatch, lambda: (env.data / "config.json").write_text("{pas du json", encoding="utf-8"))
    reply = env.client.open()
    assert reply.status == 409 and reply.json() == {"error": "config"} and env.client.verify("/api/handoff/open", reply)
    assert env.wait_stop() and env.client.raw("GET", "/", None, {}).status == 503


# ---------------------------------------------------------------- C8 : occupation (file d'attente, après l'attente)

def test_c8_queue_size_counts_as_busy(env):   # noqa: F811
    env.agent.queue_size = 2
    reply = env.client.open()
    assert reply.status == 409 and reply.json() == {"error": "occupe"} and not env.stop.is_set()
    assert env.client.raw("GET", "/", None, {}).status == 200
    env.agent.queue_size = 0
    assert env.client.open().status == 200


def test_c8_busy_found_after_the_wait_ends_the_session(env, monkeypatch):   # noqa: F811
    def become_busy():
        env.agent.busy = True

    fake_time(monkeypatch, become_busy)
    reply = env.client.open()
    assert reply.status == 409 and reply.json() == {"error": "occupe"} and env.client.verify("/api/handoff/open", reply)
    assert env.stop.is_set() and env.wait_stop() and env.stops == ["passation"]   # `stop` était déjà levé : on arrête
    assert env.client.raw("GET", "/", None, {}).status == 503
    assert env.client.call("chunk", {"session": "a" * 32, "name": "memory.json", "offset": 0, "length": 5}).status == 409


# ---------------------------------------------------------------- C5 : le mot « google » vient des octets hachés

def test_c5_google_swapped_after_the_scan_is_refused_without_leaking(env, monkeypatch):   # noqa: F811
    (env.data / "google.json").write_text(json.dumps({"client_source": "colle", "client_secret": "cs-factice"}),
                                          encoding="utf-8")
    monkeypatch.setattr(handoff_files, "google_state", lambda root: "copie")   # le scan croyait « builtin »
    reply = env.client.open()
    assert reply.status == 409 and reply.json() == {"error": "change"}
    assert b"cs-factice" not in reply.body and env.wait_stop()


# ---------------------------------------------------------------- C7 : trous des tests

def test_c7_two_simultaneous_opens_give_one_session_and_one_guard(env, monkeypatch):   # noqa: F811
    barrier = threading.Barrier(2)
    real = handoff_files.read_config

    def meeting(root):
        try:
            barrier.wait(timeout=2)
        except threading.BrokenBarrierError:
            pass
        return real(root)

    monkeypatch.setattr(handoff_files, "read_config", meeting)
    results = []

    def send():
        client = hh.Client(env.httpd.server_address[1])
        results.append(client.call("open", {}).status)

    threads = [threading.Thread(target=send) for _ in range(2)]
    [t.start() for t in threads]
    [t.join(10) for t in threads]
    assert sorted(results) == [200, 409] and len(guards()) == 1


class SpyBody:
    """Enveloppe de `rfile` : note toute lecture."""

    def __init__(self, inner):
        self.inner, self.reads = inner, []

    def read(self, *args):
        self.reads.append(args)
        return self.inner.read(*args)

    def __getattr__(self, name):
        self.reads.append(name)
        return getattr(self.inner, name)


def _pass_through_cases(env):
    client, path, body = env.client, "/api/handoff/open", b"{}"

    def headers(**extra):
        return {**client.signed_headers(path, body), **extra}

    missing = client.signed_headers(path, body)
    del missing["X-Handoff-Nonce"]
    query = "/api/handoff/open?x=1"
    return {
        "en-tête manquant": (path, missing),
        "Origin": (path, headers(Origin="http://x")),
        "Referer": (path, headers(Referer="http://x")),
        "X-Clovis-Key": (path, headers(**{"X-Clovis-Key": "k"})),
        "Transfer-Encoding": (path, headers(**{"Transfer-Encoding": "chunked"})),
        "Content-Length trop grand": (path, headers(**{"Content-Length": "70000"})),
        "hôte inconnu": (path, headers(Host="exemple.invalide")),
        "query": (query, client.signed_headers(query, body)),
        "route inconnue": ("/api/handoff/autre", client.signed_headers("/api/handoff/autre", body)),
    }


@pytest.mark.parametrize("case", ["en-tête manquant", "Origin", "Referer", "X-Clovis-Key", "Transfer-Encoding",
                                  "Content-Length trop grand", "hôte inconnu", "query", "route inconnue"])
def test_c7_pass_through_cases_read_neither_the_body_nor_the_keys(env, monkeypatch, case):   # noqa: F811
    spies, touched = [], []
    real_handle = handoff.handle

    def spy_handle(handler):
        spy = SpyBody(handler.rfile)
        handler.rfile = spy
        spies.append(spy)
        try:
            return real_handle(handler)
        finally:
            handler.rfile = spy.inner

    monkeypatch.setattr(handoff, "handle", spy_handle)
    monkeypatch.setattr(handoff, "_load_keys", lambda *a, **k: touched.append("clés"))
    monkeypatch.setattr(handoff_files, "read_config", lambda *a, **k: touched.append("config"))
    path, headers = _pass_through_cases(env)[case]
    reply = env.client.raw("POST", path, b"{}", headers)
    assert reply.status == 401
    assert [spy.reads for spy in spies] == [[]] and touched == [], case


def test_c7_the_spy_does_see_a_real_read(env, monkeypatch):   # noqa: F811
    spies, real_handle = [], handoff.handle

    def spy_handle(handler):
        spy = SpyBody(handler.rfile)
        handler.rfile = spy
        spies.append(spy)
        try:
            return real_handle(handler)
        finally:
            handler.rfile = spy.inner

    monkeypatch.setattr(handoff, "handle", spy_handle)
    assert env.client.open().status == 200 and spies[0].reads


def test_c7_closed_route_reads_nothing_either(env, monkeypatch):   # noqa: F811
    for _ in range(5):
        env.client.call("open", {}, key=hh.mac("mauvaise", "x"))
    touched = []
    monkeypatch.setattr(handoff, "_load_keys", lambda *a, **k: touched.append(1))
    assert env.client.open().status == 401 and touched == []


def test_c7_signed_requests_are_never_resent(env, monkeypatch):   # noqa: F811
    """Le client de test ne rejoue pas une requête signée (un rejeu compterait un échec et masquerait la coupure)."""
    calls = []

    def refuse(self, *args, **kwargs):
        calls.append(1)
        raise ConnectionResetError("coupé")

    monkeypatch.setattr(http.client.HTTPConnection, "request", refuse)
    with pytest.raises(ConnectionError):
        env.client.call("open", {})
    assert calls == [1]
    with pytest.raises(ConnectionError):
        env.client.raw("POST", "/api/handoff/open", b"{}", {"Content-Length": "2"})
    assert len(calls) == 4   # non signée : 3 essais


# ---------------------------------------------------------------- C6 : vecteur d'une vraie réponse d'open

def _factice_data(root, vector) -> None:
    if root.exists():
        shutil.rmtree(root)
    root.mkdir(parents=True)
    (root / "config.json").write_text(json.dumps(vector["config_source"], indent=2), encoding="utf-8")
    (root / "bridge.json").write_text(json.dumps({"secret": hh.BRIDGE_KEY}), encoding="utf-8")
    for name, text in {**vector["files"], **{n: "x" for n in vector["ignored_files"]}}.items():
        (root / name).parent.mkdir(parents=True, exist_ok=True)
        (root / name).write_text(text, encoding="utf-8", newline="\r\n")


def test_c6_open_reply_vector_is_reproduced_by_the_server(env, monkeypatch):   # noqa: F811
    vector = hh.CONTRACT["open_reply"]
    _factice_data(env.data, vector)
    monkeypatch.setattr(handoff, "secrets", SimpleNamespace(token_hex=lambda n: vector["session"]))   # session fixée
    monkeypatch.setattr(handoff, "_monotonic", Clock())
    reply = env.client.open()
    assert reply.status == 200
    body = reply.body.decode("utf-8")
    assert body.replace('"expires": 600', '"expires": N').replace(vector["session"], "S") \
        == vector["body"].replace('"expires": 600', '"expires": N').replace(vector["session"], "S")
    assert body == vector["body"]   # injection de la session et de l'horloge : octet pour octet
    files = reply.json()["files"]
    assert handoff_files.manifest_digest(files) == vector["manifest_sha256"] == hh.sha(
        handoff_files.canonical_manifest(files).encode("utf-8"))
    assert '"files": [{"name"' in body   # la forme réelle : espaces de json.dumps
