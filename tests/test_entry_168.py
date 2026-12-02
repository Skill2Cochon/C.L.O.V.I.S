"""1.68 : `jarvis.__main__.main` (testable : faux `serve`, dossier et environnement passés en arguments)."""
import logging
import os
import subprocess
import sys
from pathlib import Path

import pytest

from jarvis import __main__ as entry

ROOT = Path(__file__).resolve().parent.parent


def isolated_env(tmp_path, **extra):
    """Environnement d'un sous-processus : sous Windows `Path.home()` lit USERPROFILE, d'où les trois variables."""
    home = tmp_path / "home"
    home.mkdir(exist_ok=True)
    env = {**os.environ, "USERPROFILE": str(home), "HOME": str(home), "JARVIS_DATA_DIR": str(tmp_path / "donnees"),
           "PYTHONPATH": str(ROOT), "PYTHONIOENCODING": "utf-8"}
    env.pop("JARVIS_SERVER_HOST", None)
    env.pop("SSL_CERT_FILE", None)
    return {**env, **extra}


@pytest.fixture(autouse=True)
def _clean_logging():
    import faulthandler
    root = logging.getLogger()
    level, was_enabled = root.level, faulthandler.is_enabled()
    yield
    for handler in [h for h in root.handlers if getattr(h, "_jarvis_lifecycle", False)]:
        root.removeHandler(handler)
        handler.close()
    root.setLevel(level)
    from jarvis import lifecycle
    if getattr(lifecycle, "_crash_file", None) is not None:
        faulthandler.disable()
        lifecycle._crash_file.close()
        lifecycle._crash_file = None
        if was_enabled:
            faulthandler.enable()


def test_importing_main_and_server_creates_nothing(tmp_path):
    code = "import threading, jarvis.__main__, jarvis.server; print(threading.active_count())"
    done = subprocess.run([sys.executable, "-c", code], cwd=ROOT, env=isolated_env(tmp_path), capture_output=True,
                          text=True, timeout=60)
    assert done.returncode == 0, done.stderr
    assert done.stdout.strip() == "1"
    assert not (tmp_path / "donnees").exists()
    assert list((tmp_path / "home").iterdir()) == []


def test_importing_main_alone_does_not_import_the_server(tmp_path):
    code = "import sys, jarvis.__main__; print('jarvis.server' in sys.modules)"
    done = subprocess.run([sys.executable, "-c", code], cwd=ROOT, env=isolated_env(tmp_path), capture_output=True,
                          text=True, timeout=60)
    assert done.stdout.strip() == "False", done.stderr


def test_main_returns_zero_with_a_fake_serve(tmp_path):
    calls = []
    assert entry.main([], serve=lambda: calls.append(1), data_dir=tmp_path, env={}) == 0
    assert calls == [1]


def test_main_lets_exceptions_and_systemexit_through(tmp_path):
    def boom():
        raise RuntimeError("panne")

    def leave():
        raise SystemExit(3)

    with pytest.raises(RuntimeError, match="panne"):
        entry.main([], serve=boom, data_dir=tmp_path, env={})
    with pytest.raises(SystemExit) as caught:
        entry.main([], serve=leave, data_dir=tmp_path, env={})
    assert caught.value.code == 3


class _TimerSpy:
    calls = []

    def __init__(self, *args):
        type(self).calls.append(args)

    def start(self):
        type(self).calls.append("start")


def test_open_is_ignored_in_app_mode(monkeypatch, tmp_path, caplog):
    _TimerSpy.calls = []
    monkeypatch.setattr(entry.threading, "Timer", _TimerSpy)
    caplog.set_level(logging.INFO)
    assert entry.main(["--open"], serve=lambda: None, data_dir=tmp_path, env={"JARVIS_SERVER_HOST": "app"}) == 0
    assert _TimerSpy.calls == []
    assert "--open ignoré : l'application ouvre sa page" in caplog.text


def test_open_in_termux_arms_the_timer(monkeypatch, tmp_path):
    _TimerSpy.calls = []
    monkeypatch.setattr(entry.threading, "Timer", _TimerSpy)
    assert entry.main(["--open"], serve=lambda: None, data_dir=tmp_path, env={}) == 0
    assert _TimerSpy.calls == [(1.5, entry._open_paired_page), "start"]
    _TimerSpy.calls = []
    entry.main([], serve=lambda: None, data_dir=tmp_path, env={})
    assert _TimerSpy.calls == []


def test_real_home_is_untouched(monkeypatch, tmp_path):
    """Le dossier personnel est remplacé par un dossier temporaire : `main` n'y crée rien (le vrai n'est jamais lu)."""
    home = tmp_path / "home"
    home.mkdir()
    monkeypatch.setenv("USERPROFILE", str(home))
    monkeypatch.setenv("HOME", str(home))
    monkeypatch.delenv("JARVIS_DATA_DIR", raising=False)
    monkeypatch.delenv("JARVIS_SERVER_HOST", raising=False)
    assert entry.main([], serve=lambda: None) == 0
    assert list(home.iterdir()) == []


def test_import_error_in_app_mode_reaches_server_log(tmp_path):
    code = ("import sys\nsys.modules['jarvis.server'] = None\nfrom jarvis.__main__ import main\n"
            "try:\n    main([])\nexcept ImportError:\n    print('reraised')\n")
    env = isolated_env(tmp_path, JARVIS_SERVER_HOST="app")
    done = subprocess.run([sys.executable, "-c", code], cwd=ROOT, env=env, capture_output=True, text=True, timeout=60)
    assert done.stdout.strip() == "reraised", done.stderr
    text = (tmp_path / "donnees" / "server.log").read_text(encoding="utf-8")
    assert "arrêt sur erreur" in text and "ModuleNotFoundError" in text and "__main__.py" in text and "Traceback" not in text


def test_app_startup_exception_is_logged_by_type_and_stack_only(tmp_path):
    def boom():
        raise RuntimeError("secret-de-demarrage")

    with pytest.raises(RuntimeError):
        entry.main([], serve=boom, data_dir=tmp_path, env={"JARVIS_SERVER_HOST": "app"})
    for handler in logging.getLogger().handlers:
        handler.flush()
    text = (tmp_path / "server.log").read_text(encoding="utf-8")
    assert "arrêt sur erreur" in text and "RuntimeError" in text and "test_entry_168.py" in text
    assert "secret-de-demarrage" not in text and "Traceback" not in text


def test_app_systemexit_and_keyboardinterrupt_are_not_logged_as_errors(tmp_path):
    for exc in (SystemExit(2), KeyboardInterrupt()):
        def leave(exc=exc):
            raise exc

        with pytest.raises(type(exc)):
            entry.main([], serve=leave, data_dir=tmp_path, env={"JARVIS_SERVER_HOST": "app"})
    for handler in logging.getLogger().handlers:
        handler.flush()
    assert "arrêt sur erreur" not in (tmp_path / "server.log").read_text(encoding="utf-8")


def test_termux_failure_is_not_logged_twice(tmp_path, caplog):
    """R5 : en mode Termux, `main` n'ajoute aucune trace ; l'interpréteur imprime seul l'exception."""
    def boom():
        raise RuntimeError("panne")

    caplog.set_level(logging.INFO)
    with pytest.raises(RuntimeError):
        entry.main([], serve=boom, data_dir=tmp_path, env={})
    assert "arrêt sur erreur" not in caplog.text and "impossible" not in caplog.text


def test_termux_import_error_is_not_logged_by_main(monkeypatch, tmp_path, caplog):
    def refuse():   # pas de `sys.modules[...] = None` ici : `from . import server` rendrait l'attribut du paquet, donc le vrai serveur
        raise ImportError("absent")

    monkeypatch.setattr(entry, "_load_serve", refuse)
    caplog.set_level(logging.INFO)
    with pytest.raises(ImportError):
        entry.main([], data_dir=tmp_path, env={})
    assert "impossible" not in caplog.text and "arrêt sur erreur" not in caplog.text


def test_open_paired_page_does_nothing_in_app_mode(monkeypatch):
    monkeypatch.setenv("JARVIS_SERVER_HOST", "app")
    monkeypatch.setattr(entry.subprocess, "run", lambda *a, **k: pytest.fail("sous-processus lancé"))
    assert entry._open_paired_page() is None
