"""1.30, P1 : un seul serveur par téléphone. Le port 8765 sert de verrou ; il est pris AVANT toute mise en route.

Sous Windows, SO_REUSEADDR laisse un second serveur prendre le même port : le refus de Linux (« Address already in
use ») est donc simulé en remplaçant la fabrique du serveur."""
import errno
import logging

import pytest

from jarvis import server


class _Clock:
    def __init__(self):
        self.now = 0.0
        self.slept = []

    def monotonic(self):
        return self.now

    def sleep(self, seconds):
        self.slept.append(seconds)
        self.now += seconds


def _factory(outcomes):
    calls = []

    def make(address, handler):
        calls.append(address)
        outcome = outcomes[min(len(calls), len(outcomes)) - 1]
        if isinstance(outcome, BaseException):
            raise outcome
        return outcome

    return make, calls


def _in_use():
    return OSError(errno.EADDRINUSE, "Address already in use")


@pytest.fixture
def clock(monkeypatch):
    fake = _Clock()
    monkeypatch.setattr(server.time, "monotonic", fake.monotonic)
    monkeypatch.setattr(server.time, "sleep", fake.sleep)
    return fake


def test_free_port_opens_at_once(monkeypatch, clock):
    sentinel = object()
    make, calls = _factory([sentinel])
    monkeypatch.setattr(server, "ThreadingHTTPServer", make)
    assert server.open_server() is sentinel
    assert calls == [(server.HOST, server.PORT)]
    assert clock.slept == []


def test_port_held_by_a_live_server_gives_up_after_the_wait(monkeypatch, clock):
    make, calls = _factory([_in_use()])
    monkeypatch.setattr(server, "ThreadingHTTPServer", make)
    assert server.open_server(wait_s=5.0, step_s=1.0) is None
    assert clock.now >= 5.0
    assert len(calls) == 6


def test_a_first_server_that_dies_while_starting_is_relayed(monkeypatch, clock):
    """Jamais sans serveur : si le premier lâche le port pendant l'attente, ce lancement le reprend."""
    sentinel = object()
    make, calls = _factory([_in_use(), _in_use(), sentinel])
    monkeypatch.setattr(server, "ThreadingHTTPServer", make)
    assert server.open_server(wait_s=5.0, step_s=1.0) is sentinel
    assert len(calls) == 3


def test_windows_code_counts_as_port_in_use(monkeypatch, clock):
    make, _ = _factory([OSError(10048, "WSAEADDRINUSE")])
    monkeypatch.setattr(server, "ThreadingHTTPServer", make)
    assert server.open_server(wait_s=0.0) is None


def test_other_bind_errors_are_not_hidden(monkeypatch, clock):
    make, _ = _factory([PermissionError(errno.EACCES, "refusé")])
    monkeypatch.setattr(server, "ThreadingHTTPServer", make)
    with pytest.raises(PermissionError):
        server.open_server()


def test_production_wait_is_bounded():
    assert 0 < server.BIND_STEP_S <= server.BIND_WAIT_S <= 60


def test_second_launch_stops_before_building_anything(monkeypatch, caplog):
    """Le second lancement ne lit pas la config, ne bâtit ni agent ni copilote, et sort sans erreur."""
    built = []
    monkeypatch.setattr(server, "open_server", lambda: None)
    for name in ("load_config", "settle_onboarding", "build_agent", "Copilot", "EventBus"):
        monkeypatch.setattr(server, name, lambda *a, _n=name, **k: built.append(_n))
    monkeypatch.setattr(server.attachments, "purge", lambda *a, **k: built.append("purge"))
    with caplog.at_level(logging.INFO, logger="jarvis.server"):
        server.serve()
    assert built == []
    assert "serveur déjà lancé : ce lancement s'arrête" in caplog.text


def test_port_is_taken_before_the_setup(monkeypatch):
    """Le port est pris en tout premier : un second lancement le trouve occupé pendant toute la mise en route."""
    order = []

    class _Stop(Exception):
        pass

    def fake_open():
        order.append("port")
        return object()

    def fake_load():
        order.append("config")
        raise _Stop

    monkeypatch.setattr(server, "open_server", fake_open)
    monkeypatch.setattr(server, "load_config", fake_load)
    with pytest.raises(_Stop):
        server.serve()
    assert order == ["port", "config"]
