"""2.15 : halo de bord d'écran (« aura »), priorité toucher utilisateur et notification Stop 1-tap."""
from __future__ import annotations

import json
import re
import threading
import time
from pathlib import Path

import pytest

from clovis import agent as agent_module
from clovis import attachments, notif_wait, phone, server

ROOT = Path(__file__).resolve().parent.parent
POCKET = ROOT / "android" / "src" / "app" / "clovis" / "pocket"
MANIFEST = (ROOT / "android" / "AndroidManifest.xml").read_text(encoding="utf-8")
INDEX_HTML = (ROOT / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")


def _java(name: str) -> str:
    return (POCKET / name).read_text(encoding="utf-8")


@pytest.mark.unit
def test_notif_wait_parses_optional_work_revision():
    assert notif_wait.parse({}) == ({"copilot": -1, "outbox": -1, "levels": -1}, 0.0)
    parsed = notif_wait.parse({"copilot": ["2"], "outbox": ["3"], "levels": ["4"], "work": ["7"], "wait": ["5"]})
    assert parsed == ({"copilot": 2, "outbox": 3, "levels": 4, "work": 7}, 5.0)
    assert notif_wait.parse({"work": ["x"]}) is None


@pytest.mark.unit
def test_agent_work_state_and_waker_notifications(monkeypatch, tmp_path):
    waker = notif_wait.Waker()
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    bus = server.EventBus()
    ag = agent_module.Agent(lambda: {"pair_key": "k"}, bus.emit)
    ag.waker = waker

    assert ag.work_state() == {"rev": 0, "busy": False, "awaiting": False, "tool": ""}

    before_ticks = waker.ticks()
    ag._emit("step", {"tool": "tap", "args": {"x": 10}})
    assert ag._work_rev == 1
    assert waker.ticks() > before_ticks

    with ag._busy:
        ag.bump_work("read_screen")
        st = ag.work_state()
        assert st["busy"] is True
        assert st["tool"] == "read_screen"
        assert st["rev"] == 2

    ag.stop()
    assert ag.work_state()["busy"] is False
    assert ag._work_rev == 3


@pytest.mark.unit
def test_wait_route_handles_work_param_and_wakes(monkeypatch, tmp_path):
    from tests import notif_harness as nh
    h = nh.start(monkeypatch, tmp_path)
    try:
        st, body = h.call("/api/wait?wait=0")
        assert st == 200 and "work" not in body

        st, body = h.call("/api/wait?wait=0&work=-1")
        assert st == 200 and body["work"] == {"rev": 0, "busy": False, "awaiting": False, "tool": ""}

        assert h.call("/api/wait?wait=0&work=nope")[0] == 400

        revs = "copilot=%d&outbox=%d&levels=%d&work=%d" % (
            body["copilot"]["rev"], body["outbox"]["rev"], body["levels"]["rev"], body["work"]["rev"])
        result: dict = {}

        def wait_call():
            result["reply"] = h.call("/api/wait?%s&wait=5" % revs, timeout=8)

        t = threading.Thread(target=wait_call)
        t.start()
        time.sleep(0.2)
        h.agent.waker = server.ClovisHandler.waker
        h.agent.bump_work("tap")
        t.join(5)
        st2, reply2 = result["reply"]
        assert st2 == 200 and reply2["work"]["rev"] == 1
    finally:
        h.close()


@pytest.mark.unit
def test_overlay_uses_accessibility_overlay_without_touch_blocking():
    assert MANIFEST.count("<uses-permission") == 17
    assert '<receiver\n            android:name=".ControlActionReceiver"\n            android:exported="false" />' in MANIFEST
    overlay = _java("ControlAuraOverlay.java")
    assert "TYPE_ACCESSIBILITY_OVERLAY" in overlay
    assert "FLAG_NOT_TOUCHABLE" in overlay
    assert "FLAG_NOT_FOCUSABLE" in overlay
    a11y = _java("ClovisAccessibilityService.java")
    assert "ControlAuraOverlay.owns(pkg, cls, getPackageName())" in a11y
    assert "ControlAuraOverlay.relayout();" in a11y
    assert "ControlAuraOverlay.detachAll();" in a11y
    assert "ControlSession.onUserTakeover(this);" in a11y


@pytest.mark.unit
def test_notification_is_ungrouped_with_direct_stop_and_custom_icon():
    notif = _java("ControlNotifier.java")
    assert "NotificationManager.IMPORTANCE_DEFAULT" in notif
    assert "setSound(null, null)" in notif
    assert "enableVibration(false)" in notif
    assert 'GROUP = "clovis_control_solo"' in notif
    assert "setGroup(GROUP)" in notif
    assert "DecoratedCustomViewStyle" in notif
    assert "setCustomContentView" in notif
    assert "R.drawable.ic_stat_clovis_busy" in notif
    assert "ControlActionReceiver.ACTION_STOP" in notif

    assert 'setGroup("clovis_bg")' in _java("BridgeService.java")
    assert _java("WakeNotifier.java").count('setGroup("clovis_bg")') >= 2
    assert 'setGroup("clovis_bg")' in _java("ServerService.java")

    assert (ROOT / "android" / "res" / "drawable" / "ic_stat_clovis_busy.xml").is_file()
    assert (ROOT / "android" / "res" / "layout" / "notif_control_active.xml").is_file()


@pytest.mark.unit
def test_aura_prefs_isolated_from_setting_values_and_user_priority_enforced():
    assert "clovis_app_settings" not in _java("AuraPrefs.java")
    assert "android." not in "\n".join(
        l for l in _java("AuraSpec.java").splitlines() if l.strip().startswith("import "))
    assert "android." not in "\n".join(
        l for l in _java("ControlState.java").splitlines() if l.strip().startswith("import "))
    screen = _java("AndroidScreenActions.java")
    assert screen.count("ControlSession.checkUserPriority(context);") >= 8
    assert screen.count("ControlSession.onBridgeScreenAction(context,") >= 10
    assert "ControlSession.onUserStopped(app);" in _java("CoreRuns.java")


@pytest.mark.unit
def test_ui_exposes_aura_appearance_controls_and_native_bridge():
    for fid in ("aura-box", "aura-on", "aura-swatches", "aura-custom",
                "aura-intensity", "aura-intensity-val", "aura-preview", "aura-hint"):
        assert f'id="{fid}"' in INDEX_HTML, fid
    for fn in ("getAuraSettings", "setAuraSettings", "previewAura"):
        assert fn in _java("ClovisBridge.java"), fn
        assert fn in INDEX_HTML, fn
