"""1.68 : en mode intégré (`CLOVIS_SERVER_HOST=app`), plus aucun sous-processus Termux ; `pdftotext` absent = erreur propre."""
import subprocess
from pathlib import Path

import pytest

from clovis import attachments, phone, power


def _boom(*args, **kwargs):
    raise AssertionError("sous-processus lancé")


def test_run_is_not_applicable_in_app_mode(monkeypatch):
    monkeypatch.setenv("CLOVIS_SERVER_HOST", "app")
    monkeypatch.setattr(power.subprocess, "run", _boom)
    assert power._run(power.LOCK_COMMAND) == "sans objet"
    assert power._run(power.UNLOCK_COMMAND) == "sans objet"


def test_termux_helper_refuses_in_app_mode(monkeypatch):
    monkeypatch.setenv("CLOVIS_SERVER_HOST", "app")
    monkeypatch.setattr(phone.subprocess, "run", _boom)
    with pytest.raises(phone.PhoneError) as caught:
        phone._termux("termux-battery-status")
    assert str(caught.value) == "termux-battery-status : commande Termux indisponible dans le serveur intégré."


def test_termux_helper_unchanged_in_termux_mode(monkeypatch):
    monkeypatch.delenv("CLOVIS_SERVER_HOST", raising=False)
    seen = []

    def run(command, **kwargs):
        seen.append(command)
        return subprocess.CompletedProcess(command, 0, stdout=" ok \n", stderr="")

    monkeypatch.setattr(phone.subprocess, "run", run)
    assert phone._termux("termux-x", "a") == "ok" and seen == [["termux-x", "a"]]


def test_read_pdf_without_tool_raises_before_subprocess(monkeypatch, tmp_path):
    monkeypatch.setattr(attachments.shutil, "which", lambda name: None)
    monkeypatch.setattr(attachments.subprocess, "run", _boom)
    with pytest.raises(FileNotFoundError):
        attachments.read_pdf_text(tmp_path / "a.pdf")


def test_read_pdf_with_tool_makes_the_same_call(monkeypatch, tmp_path):
    seen = []

    def run(command, **kwargs):
        seen.append(command)
        return subprocess.CompletedProcess(command, 0, stdout=" salut ".encode(), stderr=b"")

    monkeypatch.setattr(attachments.shutil, "which", lambda name: "/bin/pdftotext")
    monkeypatch.setattr(attachments.subprocess, "run", run)
    path = Path(tmp_path / "a.pdf")
    assert attachments.read_pdf_text(path) == "salut"
    assert seen == [["pdftotext", "-layout", str(path), "-"]]
