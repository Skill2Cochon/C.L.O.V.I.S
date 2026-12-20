"""Garde de contrat v2.19 : casques Bluetooth (VOICE_COMMAND/VOICE_ASSIST), VoiceInteractionService et micro SCO/BLE."""
from __future__ import annotations

from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
POCKET = ROOT / "android/src/app/clovis/pocket"
MANIFEST = (ROOT / "android/AndroidManifest.xml").read_text(encoding="utf-8")


def test_manifest_declares_headset_and_voice_interaction_without_extra_permissions():
    assert MANIFEST.count("<uses-permission") == 17
    for token in (
        "android.intent.action.VOICE_COMMAND",
        "android.intent.action.VOICE_ASSIST",
        ".ClovisVoiceInteractionService",
        ".ClovisVoiceSessionService",
        ".ClovisRecognitionService",
        "android.permission.BIND_VOICE_INTERACTION",
        "android.permission.BIND_RECOGNITION_SERVICE",
        "@xml/voice_interaction_service",
        "@xml/recognition_service",
    ):
        assert token in MANIFEST, token


def test_voice_interaction_xml_files_exist():
    vis = (ROOT / "android/res/xml/voice_interaction_service.xml").read_text(encoding="utf-8")
    rec = (ROOT / "android/res/xml/recognition_service.xml").read_text(encoding="utf-8")
    assert "app.clovis.pocket.ClovisVoiceSessionService" in vis
    assert "app.clovis.pocket.ClovisRecognitionService" in vis
    assert 'android:supportsAssist="true"' in vis
    assert "<recognition-service" in rec


def test_bluetooth_mic_route_privacy_and_lifecycle():
    src = (POCKET / "BluetoothMicRoute.java").read_text(encoding="utf-8")
    for forbidden in ("getProductName", "getAddress", "getDescription"):
        assert forbidden not in src, forbidden
    for required in ("setCommunicationDevice", "clearCommunicationDevice", "MODE_IN_COMMUNICATION", "MODE_NORMAL"):
        assert required in src, required


def test_wakeservice_uses_bluetooth_mic_route_and_stays_under_limit():
    wake = (POCKET / "WakeService.java").read_text(encoding="utf-8")
    assert "BluetoothMicRoute" in wake
    assert wake.count("\n") <= 2480, wake.count("\n")


def test_build_sh_runs_bluetooth_assist_plan_check():
    build = (ROOT / "android/build.sh").read_text(encoding="utf-8")
    assert "BluetoothAssistPlanCheck" in build
