"""Tests 2.18 : libération du bail Parakeet (~1 Go) au repos et du MediaPlayer Topo après pause prolongée."""
from pathlib import Path

ROOT = Path(__file__).parent.parent


def test_parakeet_lease_released_when_idle_and_wake_service_stays_under_cap():
    plan = (ROOT / "android/src/app/clovis/pocket/SttLeasePlan.java").read_text(encoding="utf-8")
    check = (ROOT / "android/check/app/clovis/pocket/SttLeasePlanCheck.java").read_text(encoding="utf-8")
    wake = (ROOT / "android/src/app/clovis/pocket/WakeService.java").read_text(encoding="utf-8")
    attach_block = wake[wake.index("private void attach()"):wake.index("private void onPowerChanged()")]

    assert "static boolean wakeWantsLease(boolean wakeWordActive, boolean standbyActive, boolean powerSaver)" in plan
    assert "SttLeasePlan.wakeWantsLease(" in check
    assert "SttLeasePlan.wakeWantsLease(" in wake
    assert "syncSttLease();" in attach_block
    assert "stt.acquire(SttLeasePlan.Owner.WAKE);" not in attach_block
    assert "private void syncSttLease()" in wake
    assert "if (!destroyed && stt != null) stt.acquire(SttLeasePlan.Owner.WAKE);" in wake
    assert len(wake.splitlines()) < 2500


def test_topo_player_releases_media_player_after_long_pause_and_reopens_on_resume():
    gate = (ROOT / "android/src/app/clovis/pocket/TopoGate.java").read_text(encoding="utf-8")
    check = (ROOT / "android/check/app/clovis/pocket/TopoGateCheck.java").read_text(encoding="utf-8")
    player = (ROOT / "android/src/app/clovis/pocket/TopoPlayer.java").read_text(encoding="utf-8")

    assert "static final long PAUSE_RELEASE_MS = 5L * 60_000L;" in gate
    assert "static boolean shouldReleasePaused(long pausedMs)" in gate
    assert "TopoGate.shouldReleasePaused(" in check
    assert "TopoGate.PAUSE_RELEASE_MS" in player
    assert "private void releaseIdlePlayer()" in player
    assert "mp.release();" in player and "abandonFocus();" in player
    assert "pausedFile" in player and "pausedPosS" in player
    assert "return file != null && file.isFile() && start(file, fromS);" in player
