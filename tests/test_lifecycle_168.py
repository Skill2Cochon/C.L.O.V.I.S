"""1.68 : arrêt demandé par code (`lifecycle.request_stop`), ligne « hôte », aucun gestionnaire de signal en mode termux."""
import logging
import signal
import threading
import time

import pytest

from jarvis import lifecycle, server
from tests import notif_harness as nh


@pytest.fixture(autouse=True)
def _no_stopper():
    lifecycle.set_stopper(None)
    yield
    lifecycle.set_stopper(None)


def test_request_stop_without_stopper_is_false():
    assert lifecycle.request_stop() is False


def test_request_stop_runs_the_stopper_in_another_thread():
    seen = {}
    done = threading.Event()

    def stopper():
        seen["thread"] = threading.current_thread()
        done.set()

    lifecycle.set_stopper(stopper)
    assert lifecycle.request_stop() is True
    assert done.wait(2)
    assert seen["thread"] is not threading.current_thread()
    assert seen["thread"].daemon and seen["thread"].name == "jarvis-stop"


def _start_real_serve(monkeypatch, tmp_path, host=None):
    """`server.serve()` en vrai (port libre, dossier temporaire), comme `test_wait_route`."""
    from jarvis import attachments, journal, phone, phone_bridge
    monkeypatch.setattr(journal, "_current", journal._current)   # `serve` configure le journal global : restauré après
    if host is None:
        monkeypatch.delenv("JARVIS_SERVER_HOST", raising=False)
    else:
        monkeypatch.setenv("JARVIS_SERVER_HOST", host)
    monkeypatch.delenv("SSL_CERT_FILE", raising=False)
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    monkeypatch.setattr(phone, "contacts", lambda: [])
    monkeypatch.setattr(phone_bridge, "_reconnect_hooks", [])
    monkeypatch.setattr(phone_bridge, "CONFIG_DIR", tmp_path)   # 1.69 (R11) : jamais le vrai ~/.jarvis
    for name in nh.ATTRS:
        monkeypatch.setattr(server.JarvisHandler, name, getattr(server.JarvisHandler, name, None), raising=False)
    server.save_config({"pair_key": nh.KEY, "copilot_apps": ["com.whatsapp"]})
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.JarvisHandler)
    monkeypatch.setattr(server, "open_server", lambda *a, **k: httpd)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    thread = threading.Thread(target=server.serve, daemon=True)
    thread.start()
    harness = nh.Harness(httpd, None, None, None, httpd.server_address[1])
    status = 0
    for _ in range(100):
        try:
            status = harness.call("/api/wait?wait=0")[0]
            if status == 200:
                break
        except OSError:
            pass
        time.sleep(0.05)
    assert status == 200
    return thread, httpd


def test_real_serve_stops_and_finally_runs(monkeypatch, tmp_path):
    thread, httpd = _start_real_serve(monkeypatch, tmp_path)
    closed = []
    try:
        # 1.69 (R11) : on enveloppe l'original, les vraies fermetures (fil du topo, minuteur d'écoute) ont lieu
        for label, desk in (("listen", server.JarvisHandler.listen_desk), ("topo", server.JarvisHandler.topo_desk)):
            monkeypatch.setattr(desk, "close", (lambda label=label, real=desk.close: (closed.append(label), real())[1]))
        assert lifecycle.request_stop() is True
        thread.join(10)
        assert not thread.is_alive()
        assert closed == ["listen", "topo"]
        assert lifecycle.request_stop() is False
    finally:
        if thread.is_alive():
            httpd.shutdown()
            thread.join(5)


def test_serve_logs_host_line_before_listening_line(monkeypatch, tmp_path, caplog):
    caplog.set_level(logging.INFO)
    thread, httpd = _start_real_serve(monkeypatch, tmp_path)
    try:
        lifecycle.request_stop()
        thread.join(10)
    finally:
        if thread.is_alive():
            httpd.shutdown()
            thread.join(5)
    lines = [r.getMessage() for r in caplog.records]
    host = lines.index("hôte : termux ; autorités TLS : défaut d'OpenSSL")
    listening = next(i for i, line in enumerate(lines) if "écoute sur" in line)
    assert host < listening


def test_stopper_is_set_after_the_none_check(monkeypatch):
    monkeypatch.setattr(server, "open_server", lambda: None)
    server.serve()
    assert lifecycle.request_stop() is False


def test_termux_main_installs_no_signal_handler(tmp_path):
    from jarvis.__main__ import main
    before = {s: signal.getsignal(s) for s in (signal.SIGTERM, signal.SIGINT)}
    assert main([], serve=lambda: None, data_dir=tmp_path, env={}) == 0
    assert {s: signal.getsignal(s) for s in before} == before
