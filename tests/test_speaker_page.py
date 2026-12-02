"""1.48 L8 : apprentissage de la voix et réglage du contrôle du locuteur.

Les attentes viennent de notes internes (L8), pas du code. Fonctions pures de la page lancées par node.
"""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

PAGE = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html"
HTML = PAGE.read_text(encoding="utf-8")
NODE = shutil.which("node")


def _between(begin: str, end: str) -> str:
    start = HTML.index(begin)
    return HTML[start:HTML.index(end, start)]


def _pure(expression: str):
    if NODE is None:
        pytest.skip("node absent")
    code = _between("// v148-pure:begin", "// v148-pure:end")
    script = "%s\nprocess.stdout.write(JSON.stringify(%s));" % (code, expression)
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True, timeout=30, check=True)
    return json.loads(out.stdout.decode("utf-8"))


def _fn(name: str) -> str:
    start = HTML.index(name)
    return HTML[start:HTML.index("\n  }\n", start)]


BRIDGE = ("speakerEnrollStart", "speakerEnrollRecord", "speakerEnrollFinish", "speakerEnrollCancel", "getSpeakerPrint", "clearSpeakerPrint")


def test_block_is_gated_on_speaker_enroll_start_being_a_function():
    assert 'typeof native.speakerEnrollStart === "function"' in HTML
    body = _fn("function renderSpeaker")
    assert "speakerOk() ?" in body and '$("speaker-box").hidden = !info' in body        # ancienne app : bloc masqué


def test_every_bridge_call_goes_through_native_call_and_never_directly():
    for method in BRIDGE:
        assert not re.search(r"native\.%s\(" % method, HTML), method
        assert '"%s"' % method in HTML, method


def test_callbacks_are_registered_on_clovis_native_with_the_contract_names():
    assert "onSpeakerEnrollStep: (n, total, state) => speakerStep(n, total, state)" in HTML
    assert "onSpeakerEnrollDone: (info) => speakerDone(info)" in HTML


def test_setting_row_is_the_contract_one_and_hidden_when_the_app_lacks_it():
    entry = _between('key: "speaker_check"', 'key: "quiet_vibrate"')
    assert 'kind: "bool"' in entry and "Vérifier que c'est ma voix" in entry
    assert "Ne protège ni d'un enregistrement rejoué ni d'une voix clonée." in entry
    assert 'group: "wake", where: "app"' in HTML[HTML.rfind("{", 0, HTML.index('key: "speaker_check"')):HTML.index('key: "speaker_check"')]
    # un réglage de l'app absent de getAppSettings (app 1.47) n'est pas montré
    assert "appSettings[def.key] !== undefined" in _fn("function fieldAvailable")


def test_refused_switch_says_to_learn_the_voice_first():
    assert 'throw new Error(def.refusal || "Réglage refusé par l\'application.")' in HTML
    assert "Apprends d'abord ta voix" in HTML


def test_help_text_and_model_licence_are_in_the_block():
    box = _between('id="speaker-box"', 'id="speaker-forget"')
    assert "Ne protège ni d'un enregistrement rejoué ni d'une voix clonée." in box
    assert "WeSpeaker CAM++" in box and "CC-BY 4.0" in box


def test_state_text_for_every_case():
    assert "modèle de voix n'est pas dans l'application" in _pure('speakerStateText({"learned": false, "model": "absent"})')
    assert _pure('speakerStateText({"learned": true, "model": "present", "phrases": 8})') == "Empreinte apprise (8 phrases)."
    assert _pure('speakerStateText({"learned": false, "model": "present"})').startswith("Empreinte non apprise")
    assert "réapprends ta voix" in _pure('speakerStateText({"learned": false, "stale": true, "model": "present"})')
    assert _pure("speakerStateText(null)") == ""


def test_step_messages_for_every_contract_state():
    assert _pure('speakerStepText("ok")') == ""
    for state in ("court", "long", "bruit"):
        assert _pure("speakerStepText(%s)" % json.dumps(state))
    assert _pure('speakerStepText("n_importe")') == "Enregistrement refusé. Recommence."


def test_done_messages_for_every_contract_reason():
    assert "trop courtes" in _pure('speakerDoneText("court")')
    assert "modèle de voix n'est pas dans l'application" in _pure('speakerDoneText("modele_absent")')
    assert _pure('speakerDoneText("")')


def test_session_is_eight_phrases_recorded_one_at_a_time_then_finished_once():
    assert 'const sp = { phase: "closed", n: 0, total: 8 }' in HTML
    step = _fn("function speakerStep(")
    assert 'if (sp.phase !== "rec") return;' in step                           # un rappel hors séance ne fait rien
    assert step.count('nativeCall("speakerEnrollFinish")') == 1 and "sp.n >= sp.total" in step
    assert 'nativeCall("speakerEnrollRecord")' in _fn("function speakerAction")


def test_start_refused_by_the_app_says_why_and_opens_nothing():
    body = _fn("function speakerOpen")
    assert 'nativeCall("speakerEnrollStart") !== true' in body and "le modèle de voix est absent ou le micro est pris" in body
    assert body.index("le modèle de voix est absent") < body.index('classList.add("open")')


def test_cancel_and_close_tell_the_app_and_release_the_overlay():
    body = _fn("function speakerClose")
    assert 'nativeCall("speakerEnrollCancel")' in body and 'classList.remove("open")' in body


def test_forget_clears_the_print_and_rereads_the_app_settings():
    assert 'nativeCall("clearSpeakerPrint")' in HTML
    assert 'nativeJson("getAppSettings", null)' in _fn("function speakerRefresh")


def test_existing_wake_enrollment_is_untouched_when_no_speaker_session_runs():
    assert 'if (sp.phase !== "closed") speakerAction(); else enAction();' in HTML
    assert 'if (sp.phase !== "closed") speakerClose(true); else enClose();' in HTML
    assert 'enOpen("wake")' in HTML and 'enOpen("presence")' in HTML


def test_no_audio_or_score_is_read_or_displayed():
    block = _between("// --- L8 : vérification du locuteur", "// v148:end")
    for forbidden in ("threshold", "score", "getUserMedia"):
        assert forbidden not in block


def test_parle_of_the_copilot_is_said_to_be_checked():
    """1.48 lot B : « parle » passe par le contrôle de voix ; la page le dit dans l'aide du réglage."""
    assert "Le « parle » du copilote est aussi contrôlé." in HTML


def test_181_the_take_never_stays_stuck_without_an_answer_from_the_app():
    body = _fn("function speakerAction")
    assert "SPEAKER_GUARD_MS" in body and "n'a pas répondu" in body
    assert "clearTimeout(spGuard)" in _fn("function speakerStep(") and "clearTimeout(spGuard)" in _fn("function speakerClose")


def test_181_a_closing_screen_does_not_cut_the_channel_of_the_next_one():
    src = (PAGE.parent.parent.parent / "android" / "src" / "app" / "clovis" / "pocket" / "MainActivity.java").read_text(encoding="utf-8")
    destroy = src[src.index("protected void onDestroy"):]
    assert "if (ListenHub.page == pageSink)" in destroy and "if (WakeBus.pageVoiceStop == pageVoiceStop)" in destroy
    assert src.count("ListenHub.page = null") == 1 and src.count("WakeBus.pageVoiceStop = null") == 1
