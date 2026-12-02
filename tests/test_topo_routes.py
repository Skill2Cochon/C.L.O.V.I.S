"""1.51 : routes /api/topo/* (codes, Range, 416, 409 en cours, horloge, `/api/wait` avec et sans `topo`). Aucun réseau."""
from __future__ import annotations

import http.client
import threading
import time

import pytest

from clovis import server, topo_routes
from tests import notif_harness as nh
from tests.test_topo_store import DAY, FACTS, MP3, SHA, World, at


@pytest.fixture
def env(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    world = World(tmp_path / "world")
    server.ClovisHandler.topo_desk = world.desk
    yield harness, world
    harness.close()


def received(world: World) -> None:
    world.drive.publish()
    world.fetch()
    assert world.result() == "nouveau"


def body_decide(**over) -> dict:
    return {"trigger": "deverrouillage", "now_local": at(8).isoformat(), "facts": dict(FACTS), **over}


def raw_get(harness, path: str, headers: dict | None = None):
    connection = http.client.HTTPConnection("127.0.0.1", harness.port, timeout=10)
    try:
        connection.request("GET", path, headers={"X-Clovis-Key": nh.KEY, **(headers or {})})
        reply = connection.getresponse()
        return reply.status, {k.lower(): v for k, v in reply.getheaders()}, reply.read()
    finally:
        connection.close()


ROUTES = [("GET", "/api/topo/state"), ("GET", "/api/topo/file?date=2026-11-28"), ("POST", "/api/topo/fetch"),
          ("POST", "/api/topo/decide"), ("POST", "/api/topo/taken"), ("POST", "/api/topo/played"), ("POST", "/api/topo/accept"),
          ("POST", "/api/topo/essai")]


# ---------------------------------------------------------------- accès
@pytest.mark.parametrize("method,path", ROUTES)
def test_every_route_needs_the_pairing_key(env, method, path):
    harness, _ = env
    assert harness.call(path, None if method == "GET" else {}, key=None)[0] == 401
    assert harness.call(path, None if method == "GET" else {}, key="mauvaise")[0] == 401


def test_a_foreign_host_header_is_refused(env):
    harness, _ = env
    connection = http.client.HTTPConnection("127.0.0.1", harness.port, timeout=5)
    connection.request("GET", "/api/topo/state", headers={"X-Clovis-Key": nh.KEY, "Host": "evil.example"})
    assert connection.getresponse().status == 401
    connection.close()


def test_without_a_desk_every_route_is_503(env):
    harness, _ = env
    server.ClovisHandler.topo_desk = None
    assert harness.call("/api/topo/state")[0] == 503 and harness.call("/api/topo/fetch", {"cause": "demande"})[0] == 503


def test_unknown_topo_route_is_404(env):
    harness, _ = env
    assert harness.call("/api/topo/inconnue")[0] == 404 and harness.call("/api/topo/inconnue", {})[0] == 404


# ---------------------------------------------------------------- state
def test_state_shape_before_and_after_reception(env):
    harness, world = env
    status, body = harness.call("/api/topo/state")
    assert status == 200 and set(body) == {"enabled", "reason", "today", "last_fetch", "rev", "auto"}
    assert body["enabled"] is True and body["reason"] == "" and body["today"] is None and body["last_fetch"] is None
    assert body["auto"] == {"on": False, "etat": "", "code": "", "drive": ""}   # 19.4 : topo autonome éteint par défaut
    received(world)
    body = harness.call("/api/topo/state")[1]
    assert set(body["today"]) == {"date", "sha256", "octets", "durée_s", "fabriqué_à", "received_at", "taken", "auto_played",
                                  "position_s", "finished"}
    assert body["last_fetch"]["result"] == "nouveau" and body["rev"] == world.desk.rev


def test_state_says_why_it_is_inactive(env):
    harness, world = env
    world.config["topo_mode"] = "off"
    body = harness.call("/api/topo/state")[1]
    assert body["enabled"] is False and body["reason"] == "off"


# ---------------------------------------------------------------- fetch
def test_fetch_starts_and_reports(env):
    harness, world = env
    world.drive.publish()
    assert harness.call("/api/topo/fetch", {"cause": "demande", "now_local": at(8).isoformat()}) == (202, {"started": True})
    deadline = time.time() + 5
    while world.desk._running and time.time() < deadline:
        time.sleep(0.01)
    assert harness.call("/api/topo/fetch", {"cause": "minuteur"}) == (200, {"started": False, "reason": "deja_recu"})


@pytest.mark.parametrize("body", [{}, {"cause": "autre"}, {"cause": 3}, {"cause": "ecran", "now_local": "hier"},
                                  {"cause": "ecran", "now_local": "2026-11-28T08:00:00"}, {"cause": "ecran", "now_local": 5}])
def test_fetch_refuses_a_bad_body(env, body):
    assert env[0].call("/api/topo/fetch", body) == (400, {"error": "corps invalide"})


def test_fetch_refuses_a_clock_too_far_from_the_server(env):
    assert env[0].call("/api/topo/fetch", {"cause": "ecran", "now_local": at(8, 30).isoformat()}) == (400, {"error": "horloge"})


@pytest.mark.parametrize("setup,error", [({"topo_mode": "off"}, "topo_off")])
def test_fetch_503_when_off(env, setup, error):
    harness, world = env
    world.config.update(setup)
    assert harness.call("/api/topo/fetch", {"cause": "demande"}) == (503, {"error": error})


def test_fetch_503_without_scope_or_account(env):
    harness, world = env
    world.hub.drive = False
    assert harness.call("/api/topo/fetch", {"cause": "demande"}) == (503, {"error": "drive_scope"})
    world.hub.drive, world.hub.linked = True, False
    assert harness.call("/api/topo/fetch", {"cause": "demande"}) == (503, {"error": "google_non_relie"})


def test_fetch_409_while_running_and_200_outside_the_window(env):
    harness, world = env
    world.desk._running = True
    assert harness.call("/api/topo/fetch", {"cause": "minuteur"}) == (409, {"error": "en_cours"})
    world.desk._running = False
    world.clock.set(13, 0)
    assert harness.call("/api/topo/fetch", {"cause": "ecran"}) == (200, {"started": False, "reason": "hors_plage"})


def test_fetch_200_abime_after_three_refusals(env):
    harness, world = env
    for n in (0, 1, 2):   # lot 3 : trois fiches différentes refusées ; une demande à la voix passe outre
        world.drive.publish(card={"sha256": str(n) * 64})
        world.fetch("demande")
    assert harness.call("/api/topo/fetch", {"cause": "minuteur"}) == (200, {"started": False, "reason": "abime"})


# ---------------------------------------------------------------- decide
def test_decide_play_answer_shape(env):
    harness, world = env
    received(world)
    status, body = harness.call("/api/topo/decide", body_decide())
    assert status == 200 and body == {"decision": "play", "reason": "deverrouillage", "date": DAY, "sha256": SHA, "position_s": 0}
    assert harness.call("/api/topo/decide", body_decide())[1]["reason"] == "deja_joue"


def test_decide_without_topo_gives_none_absent(env):
    assert env[0].call("/api/topo/decide", body_decide()) == (
        200, {"decision": "none", "reason": "absent", "date": None, "sha256": None, "position_s": 0})


@pytest.mark.parametrize("change", [
    {"trigger": "autre"}, {"trigger": None}, {"now_local": "demain"}, {"now_local": "2026-11-28T08:00:00"}, {"facts": None},
    {"facts": {**FACTS, "ringer": "bruyant"}}, {"facts": {**FACTS, "dnd": "oui"}}, {"facts": {**FACTS, "call": 1}},
    {"facts": {**FACTS, "copilot_quiet": 5}}, {"facts": {**FACTS, "copilot_quiet": "x" * 65}},
    {"facts": {k: v for k, v in FACTS.items() if k != "music"}}])
def test_decide_refuses_a_bad_body(env, change):
    assert env[0].call("/api/topo/decide", body_decide(**change)) == (400, {"error": "corps invalide"})


def test_decide_refuses_a_clock_five_minutes_away_and_keeps_the_offset_otherwise(env):
    harness, world = env
    assert harness.call("/api/topo/decide", body_decide(now_local=at(8, 6).isoformat())) == (400, {"error": "horloge"})
    assert harness.call("/api/topo/decide", body_decide(now_local=at(8, 4).isoformat()))[0] == 200
    assert world.desk._state["tz_offset_min"] == 60


def test_decide_propose_publishes_the_b7_line_on_the_pending_route(env):
    harness, world = env
    received(world)
    answer = harness.call("/api/topo/decide", body_decide(facts={**FACTS, "ringer": "silencieux"}))[1]
    assert answer["decision"] == "propose" and answer["reason"] == "sonnerie"
    ready = harness.call("/api/copilot/pending?since=0&wait=0")[1]["ready"]
    assert ready[-1]["id"] == "b720261128" and ready[-1]["kind"] == "message"


# ---------------------------------------------------------------- file
def test_file_whole_with_headers(env):
    harness, world = env
    received(world)
    status, headers, body = raw_get(harness, "/api/topo/file?date=" + DAY)
    assert status == 200 and body == MP3
    assert headers["content-type"] == "audio/mpeg" and headers["content-length"] == str(len(MP3))
    assert headers["x-topo-sha256"] == SHA and headers["cache-control"] == "no-store"


def test_a_wav_kept_under_the_mp3_name_is_sent_as_audio_wav(env):
    harness, world = env
    wav = b"RIFF" + bytes(range(256)) * 600
    world.drive.publish(mp3=wav)
    world.fetch()
    status, headers, body = raw_get(harness, "/api/topo/file?date=" + DAY)
    assert status == 200 and body == wav and headers["content-type"] == "audio/wav"
    status, headers, body = raw_get(harness, "/api/topo/file?date=" + DAY, {"Range": "bytes=1000-"})
    assert status == 206 and body == wav[1000:] and headers["content-type"] == "audio/wav"


def test_shared_maker_is_one_per_account_and_none_without_google():
    assert topo_routes.shared_maker(None, None) is None
    assert topo_routes.shared_maker(None, object()) is None


def test_file_range_from_n(env):
    harness, world = env
    received(world)
    status, headers, body = raw_get(harness, "/api/topo/file?date=" + DAY, {"Range": "bytes=1000-"})
    assert status == 206 and body == MP3[1000:]
    assert headers["content-range"] == "bytes 1000-%d/%d" % (len(MP3) - 1, len(MP3))
    assert headers["content-length"] == str(len(MP3) - 1000) and headers["x-topo-sha256"] == SHA


def test_a_file_larger_than_one_block_is_sent_whole(env):
    harness, world = env
    big = b"M" * (topo_routes.CHUNK * 3 + 17)
    world.drive.publish(mp3=big)
    world.fetch()
    assert raw_get(harness, "/api/topo/file?date=" + DAY)[2] == big


@pytest.mark.parametrize("range_header", ["bytes=0-10", "bytes=-5", "bytes=0-", "bytes=0-1,5-9", "items=3-", "bytes=abc-",
                                          "bytes=%d-"])
def test_other_range_forms_and_out_of_range_are_416(env, range_header):
    harness, world = env
    received(world)
    header = range_header % len(MP3) if "%d" in range_header else range_header
    status, headers, body = raw_get(harness, "/api/topo/file?date=" + DAY, {"Range": header})
    if header == "bytes=0-":   # N = 0 est la seule forme admise : tout le fichier en 206
        assert status == 206 and body == MP3
    else:
        assert status == 416 and body == b"" and headers["content-range"] == "bytes */%d" % len(MP3)


def test_file_404_when_absent_or_already_taken_and_400_for_a_bad_date(env):
    harness, world = env
    assert raw_get(harness, "/api/topo/file?date=" + DAY)[0] == 404
    received(world)
    world.desk.taken(DAY, SHA)
    assert raw_get(harness, "/api/topo/file?date=" + DAY)[0] == 404
    for date in ("hier", "2026-13-40", "", "../../etc/passwd"):
        assert raw_get(harness, "/api/topo/file?date=" + date)[0] == 400
    assert raw_get(harness, "/api/topo/file")[0] == 400


# ---------------------------------------------------------------- taken, played, accept
def test_taken_codes(env):
    harness, world = env
    received(world)
    assert harness.call("/api/topo/taken", {"date": DAY, "sha256": "0" * 64}) == (409, {"error": "empreinte"})
    assert harness.call("/api/topo/taken", {"date": "2026-01-01", "sha256": SHA})[0] == 404
    assert harness.call("/api/topo/taken", {"date": DAY, "sha256": SHA}) == (200, {"ok": True})
    for bad in ({}, {"date": DAY}, {"date": DAY, "sha256": "ZZ"}, {"date": "x", "sha256": SHA}):
        assert harness.call("/api/topo/taken", bad) == (400, {"error": "corps invalide"})


def test_played_codes(env):
    harness, world = env
    received(world)
    good = {"date": DAY, "sha256": SHA, "event": "start", "position_s": 0, "cause": "auto"}
    assert harness.call("/api/topo/played", good) == (202, {"ok": True})
    assert harness.call("/api/topo/played", {**good, "event": "danse"})[0] == 400
    assert harness.call("/api/topo/played", {**good, "sha256": "0" * 64})[0] == 404


def test_accept_codes(env):
    harness, world = env
    received(world)
    good = {"date": DAY, "sha256": SHA, "via": "notification"}
    assert harness.call("/api/topo/accept", {**good, "via": "autre"}) == (400, {"error": "corps invalide"})
    assert harness.call("/api/topo/accept", {**good, "sha256": "0" * 64})[0] == 404
    assert harness.call("/api/topo/accept", good) == (200, {"decision": "play", "reason": "proposition", "position_s": 0})
    world.clock.set(12, 0)
    assert harness.call("/api/topo/accept", good) == (409, {"error": "apres_midi"})


def test_copilot_deliver_accepts_the_b7_id(env):
    harness, world = env
    received(world)
    harness.call("/api/topo/decide", body_decide(facts={**FACTS, "ringer": "vibreur"}))
    status, body = harness.call("/api/copilot/deliver", {"id": "b720261128", "locked": False, "via": "presence"})
    assert (status, body) == (202, {"ok": True, "topo": "play"})
    assert world.desk.wait_part()["command"]["action"] == "play"
    assert harness.call("/api/copilot/deliver", {"id": "b720261128", "locked": False, "via": "presence"})[0] == 404
    assert harness.call("/api/copilot/deliver", {"id": "b720261129", "locked": False, "via": "wake"})[0] == 404


def test_copilot_deliver_refuses_when_the_copilot_is_off(env):
    harness, world = env
    received(world)
    harness.call("/api/topo/decide", body_decide(facts={**FACTS, "ringer": "vibreur"}))
    harness.call("/api/config", {"copilot": "off"})
    assert harness.call("/api/copilot/deliver", {"id": "b720261128", "locked": False, "via": "wake"})[0] == 403


def test_a_proposal_is_delivered_by_the_spoken_parle(env):
    harness, world = env
    received(world)
    harness.call("/api/topo/decide", body_decide(facts={**FACTS, "ringer": "silencieux"}))
    status, body = harness.call("/api/chat", {"text": "parle"})
    assert status == 202 and body == {"ok": True, "delivered": True}
    assert world.desk.wait_part()["command"]["action"] == "play"
    kinds = [e["type"] for e in harness.bus.since(0, 0)]
    assert kinds.count("user") == 1 and world.bus.events[-1] == ("idle", {})


# ---------------------------------------------------------------- /api/wait
def test_wait_without_topo_is_unchanged_and_ignores_topo_revisions(env):
    harness, world = env
    status, body = harness.call("/api/wait?wait=0")
    assert status == 200 and "topo" not in body
    revs = "copilot=%d&outbox=%d&levels=%d" % (body["copilot"]["rev"], body["outbox"]["rev"], body["levels"]["rev"])
    started = time.monotonic()
    received(world)   # la révision du topo change : sans `topo=`, l'attente ne se réveille pas
    status, body = harness.call("/api/wait?%s&wait=0.3" % revs)
    assert status == 200 and time.monotonic() - started >= 0.25 and "topo" not in body


def test_wait_with_topo_returns_the_part_and_wakes_on_a_new_revision(env):
    harness, world = env
    body = harness.call("/api/wait?wait=0&topo=-1")[1]
    assert set(body["topo"]) == {"rev", "ready", "command"} and body["topo"]["ready"] is None and body["topo"]["command"] is None
    revs = "copilot=%d&outbox=%d&levels=%d&topo=%d" % (body["copilot"]["rev"], body["outbox"]["rev"], body["levels"]["rev"],
                                                      body["topo"]["rev"])
    answer: dict = {}

    def waiting() -> None:
        answer["reply"] = harness.call("/api/wait?%s&wait=20" % revs, timeout=30)

    thread = threading.Thread(target=waiting)
    thread.start()
    time.sleep(0.3)
    received(world)   # le waker du bureau n'est pas celui de l'harnais : on le réveille comme `serve` le fait
    world.desk.waker = server.ClovisHandler.waker
    world.desk._touch()
    thread.join(10)
    status, reply = answer["reply"]
    assert status == 200 and reply["topo"]["ready"]["sha256"] == SHA and reply["topo"]["rev"] == world.desk.rev


def test_wait_refuses_a_bad_topo_revision(env):
    assert env[0].call("/api/wait?wait=0&topo=x") == (400, {"error": "paramètres invalides"})
