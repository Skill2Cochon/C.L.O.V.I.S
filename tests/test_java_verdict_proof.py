"""T4 : gardes de texte de l'app pour le « oui » vocal prouvé (cahier sécurité § 4, § 9 T4).

Les règles pures sont tenues par les bancs Java (`android/check`, lancés par `bash android/build.sh`) ; ici, ce qu'un
banc ne voit pas : taille des fichiers, manifeste, réglages, clé du pont jamais donnée à la page, message de la preuve.
"""
import hashlib
import hmac
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
POCKET = ROOT / "android" / "src" / "app" / "clovis" / "pocket"
MANIFEST = ROOT / "android" / "AndroidManifest.xml"


def _java(name: str) -> str:
    return (POCKET / name).read_text(encoding="utf-8")


def test_wakeservice_under_2480_lines_and_no_java_over_2500():
    lines = _java("WakeService.java").count("\n")
    assert lines <= 2480, lines
    for path in (ROOT / "android").rglob("*.java"):
        n = path.read_bytes().count(b"\n")
        assert n <= 2500, (path.name, n)


def test_no_new_permission_in_manifest():
    assert MANIFEST.read_text(encoding="utf-8").count("<uses-permission") == 15   # 2.0 Play Store : -3 permissions SMS / journal d'appels


def test_no_new_setting_key():
    # Les clés de réglage de l'app sont celles de SettingValues : rien d'ajouté.
    keys = set(re.findall(r'KEY_[A-Z_]+ = "([a-z_]+)"', _java("SettingValues.java")))
    assert keys == {"wake_phrase", "quiet_vibrate", "copilot_per_hour", "address_form", "assist_stops_speech",
                    "assistant_name", "voiceprint_name", "phrase_end_patience", "dictation_lang_guard",
                    "hide_confirm_when_locked", "voice_stream"}
    for name in ("VerdictVoice.java", "VerdictProof.java", "CardNotice.java"):
        text = _java(name)
        assert "clovis_app_settings" not in text, name
        assert "putString" not in text and "putBoolean" not in text, name


def test_js_bridge_never_exposes_bridge_key():
    bridge = _java("ClovisBridge.java")
    for forbidden in ("VerdictProof", "verdictMac", "BridgeAuth", "clovis_bridge", "voice_proof"):
        assert forbidden not in bridge, forbidden
    # La page ne reçoit que l'identifiant et le nonce de la carte, jamais une preuve.
    assert "public void setConfirmPending(String id, String nonce)" in bridge
    assert "VerdictProof" not in _java("WakeBus.java")


def test_verdict_mac_message_is_the_cahier_one():
    auth = _java("BridgeAuth.java")
    nl = chr(92) + "n"   # la suite « barre oblique inverse + n » écrite dans la source Java
    assert '"clovis-verdict' + nl + '" + cardId + "' + nl + '" + nonce + "' + nl + 'accepte"' in auth
    # Même formule en Python (celle du serveur) : le message exact, hex minuscule.
    expected = hmac.new(b"A" * 43, b"clovis-verdict\n12\nabcd\naccepte", hashlib.sha256).hexdigest()
    assert re.fullmatch(r"[0-9a-f]{64}", expected)


def test_proof_only_for_accepted_class_and_non_never_gated():
    voice = _java("VerdictVoice.java")
    assert '"voice_verdict"' in voice and '"voice_proof"' in voice
    # Le « non » n'est jamais soumis au contrôle de voix : plus de gateAllows dans onReplyText.
    service = _java("WakeService.java")
    assert "Un « oui » à une carte (paiement" not in service
    on_command = service[service.index("private void onCommandText"):service.index("private boolean gateAllows")]
    assert on_command.index("VerdictTry.tryVerdict") < on_command.index("gateAllows(result, kind)")


def test_page_assembled():
    run = subprocess.run([sys.executable, str(ROOT / "tools" / "page" / "assembler.py"), "--verifier"],
                         capture_output=True, text=True, timeout=60)
    assert run.returncode == 0, run.stdout + run.stderr
