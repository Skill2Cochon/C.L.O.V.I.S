"""1.68 : journal du serveur. `termux` : un seul gestionnaire stderr (le shell redirige) ; `app` : server.log tournant."""
import faulthandler
import logging
import os
import sys
import threading

import pytest

from jarvis import lifecycle, server


@pytest.fixture(autouse=True)
def _clean_logging():
    root = logging.getLogger()
    level, was_enabled = root.level, faulthandler.is_enabled()
    yield
    for handler in [h for h in root.handlers if getattr(h, "_jarvis_lifecycle", False)]:
        root.removeHandler(handler)
        handler.close()
    root.setLevel(level)
    faulthandler.disable()
    crash = getattr(lifecycle, "_crash_file", None)
    if crash is not None:
        crash.close()
        lifecycle._crash_file = None
    if was_enabled:
        faulthandler.enable()


def marked():
    return [h for h in logging.getLogger().handlers if getattr(h, "_jarvis_lifecycle", False)]


def test_termux_one_stderr_handler_no_file(tmp_path):
    lifecycle.configure_logging("termux", tmp_path)
    lifecycle.configure_logging("termux", tmp_path)
    handlers = marked()
    assert len(handlers) == 1 and type(handlers[0]) is logging.StreamHandler
    assert logging.getLogger().level == logging.INFO
    logging.basicConfig(level=logging.DEBUG, format="x")   # sans effet : la racine a déjà un gestionnaire
    assert len(marked()) == 1 and logging.getLogger().level == logging.INFO
    assert list(tmp_path.iterdir()) == []


def test_format_matches_server_basicconfig():
    assert lifecycle.LOG_FORMAT == "%(asctime)s %(name)s %(levelname)s %(message)s"
    source = open(server.__file__, encoding="utf-8").read()
    assert "format=lifecycle.LOG_FORMAT" in source   # 1.69 (R12) : une seule définition
    assert lifecycle.LOG_FORMAT not in source


def test_app_writes_server_log_and_crash_log(tmp_path):
    data = tmp_path / "donnees"
    lifecycle.configure_logging("app", data)
    logging.getLogger("jarvis.t").info("bonjour journal")
    handlers = marked()
    assert handlers and not any(getattr(h, "stream", None) is sys.stderr for h in handlers)
    for handler in handlers:
        handler.flush()
    assert "bonjour journal" in (data / "server.log").read_text(encoding="utf-8")
    assert faulthandler.is_enabled() and (data / "crash.log").exists()
    if os.name != "nt":
        assert (data / "server.log").stat().st_mode & 0o777 == 0o600


def test_app_files_are_created_private_not_chmodded_afterwards(tmp_path, monkeypatch):
    """R2 : chaque ouverture (création, rotation, crash.log) passe par os.open avec le mode 0o600."""
    seen = []
    real = os.open

    def spy(path, flags, mode=0o777, **kw):
        seen.append((os.path.basename(path), mode))
        return real(path, flags, mode, **kw)

    monkeypatch.setattr(os, "open", spy)
    lifecycle.configure_logging("app", tmp_path)
    names = {name for name, _ in seen}
    assert {"server.log", "crash.log"} <= names
    assert all(mode == 0o600 for name, mode in seen if name in ("server.log", "crash.log"))
    handler = marked()[0]
    seen.clear()
    handler.doRollover() if os.name != "nt" else handler._open().close()
    assert [mode for name, mode in seen if name == "server.log"] == [0o600]


@pytest.fixture(autouse=True)
def _hooks(monkeypatch):
    monkeypatch.setattr(threading, "excepthook", threading.excepthook)
    monkeypatch.setattr(sys, "excepthook", sys.excepthook)


def _read_log(tmp_path):
    for handler in marked():
        handler.flush()
    return (tmp_path / "server.log").read_text(encoding="utf-8")


def test_app_logs_an_uncaught_thread_exception_without_its_message(tmp_path, _hooks):
    lifecycle.configure_logging("app", tmp_path)

    def boom():
        raise ValueError("secret-du-thread")

    thread = threading.Thread(target=boom, name="essai")
    thread.start()
    thread.join()
    text = _read_log(tmp_path)
    assert "ValueError" in text and "test_logging_168.py" in text and "secret-du-thread" not in text
    assert "Traceback" not in text


def test_app_logs_an_uncaught_main_thread_exception_without_its_message(tmp_path, _hooks):
    lifecycle.configure_logging("app", tmp_path)
    try:
        raise KeyError("secret-principal")
    except KeyError:
        sys.excepthook(*sys.exc_info())
    text = _read_log(tmp_path)
    assert "KeyError" in text and "secret-principal" not in text


def test_termux_leaves_the_hooks_alone(tmp_path, _hooks):
    before = (threading.excepthook, sys.excepthook)
    lifecycle.configure_logging("termux", tmp_path)
    assert (threading.excepthook, sys.excepthook) == before


@pytest.mark.skipif(os.name == "nt", reason="renommage d'un fichier ouvert impossible sous Windows (preuve sur le téléphone)")
def test_app_rotation_at_one_megabyte(tmp_path):
    lifecycle.configure_logging("app", tmp_path)
    log = logging.getLogger("jarvis.rot")
    for _ in range(110):
        log.info("x" * 10_000)
    assert (tmp_path / "server.log.1").exists() and not (tmp_path / "server.log.2").exists()
    assert (tmp_path / "server.log").stat().st_mode & 0o777 == 0o600   # R2 : le fichier neuf garde 0600
