"""1.69 : arrêt en mode `app` seulement (SIGTERM, plafond de 5 s) ; `"host"` dans /api/settings. 1.70 : pas de route d'arrêt."""
import logging
import signal
import threading

import pytest

from clovis import lifecycle, runtime, server
from tests import notif_harness as nh
from tests.test_lifecycle_168 import _start_real_serve

STOP = "/api/server/stop"


@pytest.fixture(autouse=True)
def _clean(monkeypatch):
    lifecycle.set_stopper(None)
    exits = []
    monkeypatch.setattr(lifecycle, "_hard_exit", exits.append)
    monkeypatch.setattr(lifecycle, "STOP_CEILING_S", 0.2)
    before = signal.getsignal(signal.SIGTERM)
    yield exits
    signal.signal(signal.SIGTERM, before)
    lifecycle.set_stopper(None)


def test_termux_installs_no_handler(monkeypatch):
    monkeypatch.delenv("CLOVIS_SERVER_HOST", raising=False)
    before = signal.getsignal(signal.SIGTERM)
    assert lifecycle.install_signal_handler() is False
    assert signal.getsignal(signal.SIGTERM) is before


def test_app_installs_sigterm_handler_that_stops_with_a_ceiling(monkeypatch, _clean, caplog):
    caplog.set_level(logging.INFO)
    monkeypatch.setenv("CLOVIS_SERVER_HOST", "app")
    stopped = threading.Event()
    lifecycle.set_stopper(stopped.set)
    assert lifecycle.install_signal_handler() is True
    handler = signal.getsignal(signal.SIGTERM)
    assert callable(handler)
    handler(signal.SIGTERM, None)
    assert stopped.wait(2)
    for _ in range(100):
        if _clean:
            break
        threading.Event().wait(0.02)
    assert _clean == [0]   # plafond : os._exit(0) après le délai
    assert "arrêt demandé (signal)" in [r.getMessage() for r in caplog.records]


def test_app_handler_outside_main_thread_is_logged_not_fatal(monkeypatch, caplog):
    caplog.set_level(logging.INFO)
    monkeypatch.setenv("CLOVIS_SERVER_HOST", "app")
    before = signal.getsignal(signal.SIGTERM)
    result = []
    worker = threading.Thread(target=lambda: result.append(lifecycle.install_signal_handler()))
    worker.start()
    worker.join(5)
    assert result == [False]
    assert signal.getsignal(signal.SIGTERM) is before
    assert any("SIGTERM" in r.getMessage() for r in caplog.records)


def test_signal_failure_is_logged_not_fatal(monkeypatch, caplog):
    caplog.set_level(logging.INFO)
    monkeypatch.setenv("CLOVIS_SERVER_HOST", "app")

    def refuse(*args):
        raise OSError("non")
    with monkeypatch.context() as scoped:   # défait avant la restauration de SIGTERM par la fixture
        scoped.setattr(lifecycle.signal, "signal", refuse)
        assert lifecycle.install_signal_handler() is False


@pytest.mark.parametrize("host", [None, "app"])
def test_stop_route_is_unknown_in_both_modes(monkeypatch, tmp_path, host):
    """1.70 : aucune route d'arrêt (l'arrêt du serveur intégré passe par SIGTERM seulement) : 401 sans clé, 404 « inconnu »."""
    thread, httpd = _start_real_serve(monkeypatch, tmp_path, host=host)
    harness = nh.Harness(httpd, None, None, None, httpd.server_address[1])
    try:
        assert harness.call(STOP, {}, key=None)[0] == 401
        assert harness.call(STOP, {}) == (404, {"error": "inconnu"})
        assert harness.call(STOP, {}) == harness.call("/api/inconnue-xyz", {})
        assert thread.is_alive()
    finally:
        lifecycle.request_stop()
        thread.join(10)


@pytest.mark.parametrize("host", [None, "app"])
def test_settings_reports_the_host(monkeypatch, tmp_path, host):
    thread, httpd = _start_real_serve(monkeypatch, tmp_path, host=host)
    harness = nh.Harness(httpd, None, None, None, httpd.server_address[1])
    try:
        status, body = harness.call("/api/settings")
        assert status == 200
        assert body["host"] == runtime.server_host() == (host or "termux")
    finally:
        lifecycle.request_stop()
        thread.join(10)


def test_stopper_removed_when_setup_raises(monkeypatch):
    monkeypatch.setattr(server, "open_server", lambda: object())
    monkeypatch.setattr(server, "load_config", lambda: (_ for _ in ()).throw(RuntimeError("x")))
    with pytest.raises(RuntimeError):
        server.serve()
    assert lifecycle.request_stop() is False
