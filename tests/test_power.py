"""1.48 L7 (économiseur de batterie d'Android) et L3 (verrou de veille de secours `server_wakelock`)."""
import logging
import subprocess
from pathlib import Path

import pytest

from jarvis import power, server
from tests import notif_harness as nh

ROOT = Path(__file__).resolve().parent.parent


@pytest.fixture
def h(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    yield harness
    harness.close()


def test_the_route_needs_the_key_and_a_boolean(h):
    assert h.call("/api/device/power", {"saver": True}, key=None)[0] == 401
    for bad in ({}, {"saver": "oui"}, {"saver": 1}, {"saver": None}, {"autre": True}):
        assert h.call("/api/device/power", bad) == (400, {"error": "corps invalide"}), bad
    status, _ = h.call("/api/device/power", None)
    assert status == 404


def test_the_state_is_kept_and_shown_by_events_and_wait(h, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.power")
    assert h.call("/api/events?wait=0")[1]["power_saver"] is False
    assert h.call("/api/device/power", {"saver": True}) == (202, {"ok": True})
    assert h.call("/api/events?wait=0")[1]["power_saver"] is True
    assert h.call("/api/wait?wait=0")[1]["power_saver"] is True
    h.call("/api/device/power", {"saver": True})                     # même état : rien de plus au journal
    h.call("/api/device/power", {"saver": False})
    assert h.call("/api/events?wait=0")[1]["power_saver"] is False
    assert [r.getMessage() for r in caplog.records] == ["énergie : économiseur actif", "énergie : économiseur inactif"]


def test_leaving_the_saver_gives_back_the_held_notifications(h):
    held = {"event": "posted", "key": "k", "package": "com.whatsapp", "tag": "t", "posted_at": 1, "title": "Paul",
            "text": "salut", "conversation": "", "group": False, "messages": []}
    h.call("/api/device/power", {"saver": True})
    h.copilot.hold(held)
    h.call("/api/device/power", {"saver": False})
    assert h.copilot._pushes and h.copilot._pushes[-1].get("_replay") is True
    assert not h.copilot._held


# ------------------------------------------------------------------ verrou de veille

def fake_run(monkeypatch, outcome="ok"):
    seen = []

    def run(command, **kwargs):
        seen.append(command[0])
        if outcome == "absent":
            raise FileNotFoundError(command[0])
        return subprocess.CompletedProcess(command, 0)

    monkeypatch.setattr(power.subprocess, "run", run)
    return seen


def test_wakelock_on_posts_the_lock_and_off_after_on_removes_it(monkeypatch, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.power")
    seen = fake_run(monkeypatch)
    assert power.apply_wakelock("on") == "posé"
    assert power.apply_wakelock("off", "on") == "retiré"
    assert power.apply_wakelock("off", "off") == "" and power.apply_wakelock("off") == ""
    assert seen == ["termux-wake-lock", "termux-wake-unlock"]
    assert [r.getMessage() for r in caplog.records] == ["verrou de veille : posé", "verrou de veille : retiré"]


def test_at_start_with_the_lock_off_the_old_launchers_lock_is_released_once(monkeypatch):
    seen = fake_run(monkeypatch)
    assert power.apply_wakelock_at_start("off") == "retiré"
    assert seen == ["termux-wake-unlock"]
    seen.clear()
    assert power.apply_wakelock_at_start("on") == "posé"
    assert seen == ["termux-wake-lock"]


def test_in_app_mode_the_wakelock_is_not_applicable(monkeypatch, caplog):
    monkeypatch.setenv("JARVIS_SERVER_HOST", "app")
    caplog.set_level(logging.INFO, logger="jarvis.power")
    seen = fake_run(monkeypatch)
    assert power.apply_wakelock_at_start("off") == "sans objet"
    assert power.apply_wakelock("on") == "sans objet"
    assert seen == []
    assert [r.getMessage() for r in caplog.records] == ["verrou de veille : sans objet"] * 2


def test_a_missing_command_is_one_line_and_nothing_else(monkeypatch, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.power")
    fake_run(monkeypatch, "absent")
    assert power.apply_wakelock("on") == "commande absente"
    assert [r.getMessage() for r in caplog.records] == ["verrou de veille : commande absente"]


def test_the_setting_is_off_by_default_and_the_config_route_applies_it(h, monkeypatch):
    seen = fake_run(monkeypatch)
    assert h.call("/api/settings")[1]["settings"]["server_wakelock"] == "off"
    assert h.call("/api/config", {"server_wakelock": "bruyant"})[0] == 400
    assert h.call("/api/config", {"server_wakelock": "on"})[0] == 200
    assert h.call("/api/config", {"server_wakelock": "off"})[0] == 200
    assert seen == ["termux-wake-lock", "termux-wake-unlock"]
    assert h.call("/api/config", {"memory_days": 9})[0] == 200
    assert seen == ["termux-wake-lock", "termux-wake-unlock"]       # un autre réglage ne touche pas au verrou


def test_the_deploy_script_no_longer_posts_a_wake_lock():
    script = (ROOT / "setup" / "termux-deploy.sh").read_text(encoding="utf-8")
    assert "termux-wake-lock" not in script
    assert b"\r" not in (ROOT / "setup" / "termux-deploy.sh").read_bytes()   # LF : un CRLF casserait bash sous Termux
    assert "python -m jarvis" in script and "jarvis-server" in script


def test_serve_posts_the_lock_at_startup_only_when_asked(monkeypatch, tmp_path):
    seen = fake_run(monkeypatch)
    harness = nh.start(monkeypatch, tmp_path, {"server_wakelock": "on"})
    try:
        assert seen == ["termux-wake-lock"]
    finally:
        harness.close()
