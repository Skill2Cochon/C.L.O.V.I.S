"""1.48 L3 : `GET /api/wait`, le canal d'attente unique (copilote, boîte d'envoi, niveaux), sans réveil périodique."""
import threading
import time

import pytest

from jarvis import notif_levels, notif_wait, server
from tests import notif_harness as nh


@pytest.fixture
def h(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    yield harness
    harness.close()


def current(h):
    """Les trois révisions courantes, lues par un premier appel immédiat."""
    status, body = h.call("/api/wait?wait=0")
    assert status == 200
    return "copilot=%d&outbox=%d&levels=%d" % (body["copilot"]["rev"], body["outbox"]["rev"], body["levels"]["rev"])


def test_it_needs_the_pairing_key(h):
    assert h.call("/api/wait?wait=0", key=None)[0] == 401


def test_the_first_call_answers_at_once_with_every_section(h):
    started = time.monotonic()
    status, body = h.call("/api/wait?wait=30")
    assert status == 200 and time.monotonic() - started < 3        # aucune révision donnée : rien n'a été vu
    assert set(body) == {"boot", "copilot", "outbox", "levels", "power_saver", "busy", "awaiting"}
    assert body["boot"] == h.copilot.boot and body["copilot"]["boot"] == h.copilot.boot
    assert set(body["copilot"]) >= {"rev", "enabled", "ready", "apps", "busy", "awaiting"}
    assert set(body["outbox"]) == {"boot", "rev", "jobs"} and body["outbox"]["jobs"] == []
    assert body["levels"]["apps"] == notif_levels.active_apps(server.load_config())
    assert body["levels"]["rev"] == notif_wait.levels_rev(body["levels"]["apps"])
    assert body["power_saver"] is False and body["busy"] is False and body["awaiting"] is False


def test_levels_leave_out_the_ignored_packages(h):
    h.call("/api/config", {"notif_levels": {"com.a.b": "ignore", "com.c.d": "silent", "com.e.f": "important"}})
    assert h.call("/api/wait?wait=0")[1]["levels"]["apps"] == {"com.c.d": "silent", "com.e.f": "important"}


@pytest.mark.parametrize("query", ["wait=abc", "wait=301", "wait=-1", "wait=nan", "copilot=x&wait=0", "outbox=1.5&wait=0",
                                   "levels=&wait=0&copilot=zz"])
def test_bad_parameters_are_refused(h, query):
    assert h.call("/api/wait?" + query) == (400, {"error": "paramètres invalides"})


def test_no_copilot_gives_503(h, monkeypatch):
    monkeypatch.setattr(server.JarvisHandler, "copilot", None)
    assert h.call("/api/wait?wait=0") == (503, {"error": "copilote indisponible"})


def test_nothing_changes_so_it_waits_for_the_whole_delay(h):
    seen = current(h)
    started = time.monotonic()
    status, body = h.call("/api/wait?%s&wait=0.6" % seen)
    assert status == 200 and 0.5 <= time.monotonic() - started < 3


def test_a_copilot_change_wakes_it_at_once(h):
    seen = current(h)
    before = h.copilot.rev
    threading.Timer(0.3, h.copilot.bump).start()
    started = time.monotonic()
    status, body = h.call("/api/wait?%s&wait=30" % seen)
    assert status == 200 and time.monotonic() - started < 5
    assert body["copilot"]["rev"] > before


def test_a_new_outbox_task_wakes_it_and_is_listed(h):
    seen = current(h)
    threading.Timer(0.3, lambda: h.agent.desk.outbox.add_reply("com.whatsapp", ["k"], "texte")).start()
    started = time.monotonic()
    status, body = h.call("/api/wait?%s&wait=30" % seen)
    assert status == 200 and time.monotonic() - started < 5
    assert [job["kind"] for job in body["outbox"]["jobs"]] == ["reply"]


def test_a_levels_change_wakes_it(h):
    seen = current(h)
    threading.Timer(0.3, lambda: h.call("/api/config", {"notif_levels": {"com.exemple.app": "important"}})).start()
    status, body = h.call("/api/wait?%s&wait=30" % seen)
    assert status == 200 and body["levels"]["apps"] == {"com.exemple.app": "important"}


def test_the_battery_saver_is_reported(h):
    h.call("/api/device/power", {"saver": True})
    assert h.call("/api/wait?wait=0")[1]["power_saver"] is True


def test_the_watcher_stays_alive_while_a_wait_is_open_and_after_it(h):
    box = h.agent.desk.outbox
    assert not box.watcher_alive()
    seen = current(h)
    done = []
    thread = threading.Thread(target=lambda: done.append(h.call("/api/wait?%s&wait=1" % seen)))
    thread.start()
    time.sleep(0.4)
    assert box.watcher_alive()
    thread.join(5)
    assert done and box.watcher_alive()          # fini depuis moins de 60 s


def test_a_scheduled_task_wakes_the_wait_when_it_comes_due(h):
    box = h.agent.desk.outbox
    seen = current(h)
    box.add_delete_image("capture.png", not_before=time.time() + 0.5)
    started = time.monotonic()
    status, body = h.call("/api/wait?%s&wait=30" % seen)
    assert status == 200 and time.monotonic() - started < 6
    assert [job["kind"] for job in body["outbox"]["jobs"]] == ["delete_image"]


def test_old_routes_still_answer(h):
    assert h.call("/api/copilot/pending?wait=0")[0] == 200
    assert h.call("/api/outbox?since=0&wait=0")[0] == 200


def test_waker_wakes_every_waiter_and_a_timeout_returns(h):
    waker = notif_wait.Waker()
    seen = waker.ticks()
    results = []
    threads = [threading.Thread(target=lambda: results.append(waker.wait(seen, 5))) for _ in range(3)]
    for thread in threads:
        thread.start()
    time.sleep(0.2)
    waker.poke()
    for thread in threads:
        thread.join(2)
    assert results == [seen + 1] * 3
    started = time.monotonic()
    assert waker.wait(waker.ticks(), 0.2) == waker.ticks() and time.monotonic() - started >= 0.15


def test_serve_wires_the_registry_the_watcher_and_the_single_wait_channel(monkeypatch, tmp_path, caplog):
    """`server.serve()` en vrai (port libre, dossier temporaire) : tout ce que le contrat 1.48 branche y est."""
    import logging
    from jarvis import attachments, journal, phone, phone_bridge
    monkeypatch.setattr(journal, "_current", journal._current)   # `serve` y pose son journal : remis à zéro à la fin
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    monkeypatch.setattr(phone, "contacts", lambda: [])
    monkeypatch.setattr(phone_bridge, "_reconnect_hooks", [])
    for name in nh.ATTRS:
        monkeypatch.setattr(server.JarvisHandler, name, getattr(server.JarvisHandler, name, None), raising=False)
    server.save_config({"pair_key": nh.KEY, "copilot_apps": ["com.whatsapp"]})
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.JarvisHandler)
    monkeypatch.setattr(server, "open_server", lambda *a, **k: httpd)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    caplog.set_level(logging.INFO)
    thread = threading.Thread(target=server.serve, daemon=True)
    thread.start()
    harness = nh.Harness(httpd, None, None, None, httpd.server_address[1])
    try:
        for _ in range(100):
            try:
                status, body = harness.call("/api/wait?wait=0")
                if status == 200:
                    break
            except OSError:
                pass
            time.sleep(0.05)
        assert status == 200 and body["levels"]["apps"]["com.whatsapp"] == "inform"
        assert "org.telegram.messenger" not in body["levels"]["apps"]          # migré depuis l'ancienne liste
        assert server.JarvisHandler.notif_watcher is not None and server.JarvisHandler.ledger is not None
        text = caplog.text
        assert "réglages : notif_levels migré (9 paquets, 7 ignorés)" in text
        assert "registre : 0 entrées (0 nouvelles, 0 dites, 0 accusées, 0 rangées, 0 expirées)" in text
        assert harness.call("/api/notifications/ledger")[1]["counts"]["nouvelle"] == 0
    finally:
        httpd.shutdown()
        thread.join(5)


def test_levels_rev_fits_a_signed_32_bit_int():
    """L'app lit la révision par `optInt` : au-delà de 2**31 - 1 elle serait tronquée et l'attente reviendrait aussitôt."""
    for index in range(300):
        assert 0 <= notif_wait.levels_rev({f"com.example.app{index}": "inform"}) < 2 ** 31
