"""1.81 : fin du mot d'éveil dans la dictée (WakeTail), garde de langue sûre (LangGuard, confiance Vosk), annuleur d'écho
allumé seulement pendant la parole (EchoGate), rappel dans un micro ouvert (WakeRecall). Marqueur `java` : sauté sans JDK.

- Les bancs purs (WakeTailCheck, EchoGateCheck, WakeRecallCheck, LangGuardCheck, RequestTraceCheck) sont compilés avec
  android.jar seul (comme la boucle de build.sh) puis lancés ; code de sortie 0 attendu.
- Gardes de texte : WakeService reste sous 2 500 lignes, build.sh lance les bancs neufs, aucun texte ni audio dans les
  journaux ou sur disque des classes neuves, aucune permission, aucun réglage, aucune dépendance de plus.
Textes inventés.
"""
import os
import re
import shutil
import subprocess
from pathlib import Path

import pytest

pytestmark = pytest.mark.java

ROOT = Path(__file__).resolve().parent.parent
ANDROID = ROOT / "android"
POCKET = ANDROID / "src" / "app" / "clovis" / "pocket"
CHECKS = ANDROID / "check" / "app" / "clovis" / "pocket"
NEW_CLASSES = ("WakeTail", "EchoGate", "WakeRecall")
NEW_CHECKS = ("WakeTailCheck", "EchoGateCheck", "WakeRecallCheck")


def _jdk_bin() -> Path | None:
    java_home = os.environ.get("JAVA_HOME")
    if java_home and (Path(java_home) / "bin" / "javac").with_suffix(".exe" if os.name == "nt" else "").exists():
        return Path(java_home) / "bin"
    javac = shutil.which("javac")
    return Path(javac).parent if javac else None


JDK = _jdk_bin()
needs_jdk = pytest.mark.skipif(JDK is None, reason="JDK absent")
ANDROID_JAR = ROOT / "_tmp" / "android.jar"


def _text(path: Path) -> str:
    return path.read_text(encoding="utf-8")


@needs_jdk
@pytest.mark.skipif(not ANDROID_JAR.exists(), reason="_tmp/android.jar absent")
@pytest.mark.parametrize("check", NEW_CHECKS + ("LangGuardCheck", "RequestTraceCheck", "BargeInCheck"))
def test_pure_check_passes(check, tmp_path):
    sourcepath = os.pathsep.join([str(ANDROID / "src"), str(ANDROID / "check")])
    done = subprocess.run([str(JDK / "javac"), "-encoding", "UTF-8", "-sourcepath", sourcepath, "-classpath", str(ANDROID_JAR),
                           "-d", str(tmp_path), str(CHECKS / (check + ".java"))], capture_output=True, text=True,
                          timeout=100, encoding="utf-8", errors="replace")
    assert done.returncode == 0, done.stderr[-2000:]
    done = subprocess.run([str(JDK / "java"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-cp", str(tmp_path),
                           "app.clovis.pocket." + check], capture_output=True, text=True, timeout=100, encoding="utf-8",
                          errors="replace")
    assert done.returncode == 0, (done.stdout + done.stderr)[-3000:]


def test_wake_service_stays_under_its_limit():
    assert _text(POCKET / "WakeService.java").count("\n") <= 2500


def test_build_script_runs_the_new_benches():
    script = _text(ANDROID / "build.sh")
    for check in NEW_CHECKS:
        assert " " + check + " " in script, check
    assert b"\r" not in (ANDROID / "build.sh").read_bytes()


def test_new_classes_are_pure_and_small():
    for name in NEW_CLASSES:
        text = _text(POCKET / (name + ".java"))
        assert "import android." not in text and "org.vosk" not in text and "ai.onnxruntime" not in text, name
        assert len(text.splitlines()) < 400 and "\r" not in text, name


def test_new_classes_write_neither_audio_nor_text():
    banned = re.compile(r"FileOutputStream|FileWriter|RandomAccessFile|Files\.write|AudioTrack|MediaRecorder|writeWav|SharedPreferences")
    for name in NEW_CLASSES:
        assert not banned.search(_text(POCKET / (name + ".java"))), name
    # Les journaux de la classe d'écho et du rappel ne citent que des constantes, des nombres et un nom de classe.
    for name in ("EchoGate", "WakeRecall"):
        for line in re.findall(r"(?:journal\.accept|Log\.[iwe])\((.*)\);", _text(POCKET / (name + ".java"))):
            assert "audio" not in line.lower() and "text" not in line.lower().replace("getsimplename", ""), (name, line)


def test_echo_is_parked_at_attach_and_driven_by_the_gate():
    echo = _text(POCKET / "EchoCancel.java")
    assert "gate.park()" in echo and "static void want(" in echo
    service = _text(POCKET / "WakeService.java")
    assert "EchoCancel.want(echo, !liveNow && WakeBus.bargeListening)" in service
    assert "EchoCancel.want(echo, false)" in service
    # La décision d'écouter pendant la parole (BargePlan -> BargeIn.denial) lit toujours EchoCancel.active(), inchangé.
    assert "EchoCancel.active()" in _text(POCKET / "BargePlan.java")


def test_wake_clip_keeps_the_original_tail():
    service = _text(POCKET / "WakeService.java")
    assert "keepWakeClip(attemptId, tail);" in service
    assert "WakeTail.clean(tail, verdict.endGapCs)" in service


def test_transcriber_asks_for_word_confidences_on_the_free_recognizer_only():
    text = _text(POCKET / "CommandTranscriber.java")
    start = text.index("recognizer = new Recognizer(model, SAMPLE_RATE);")
    assert "setWords(true)" in text[start:start + 200]
    assert "public double freeConfidence()" in text
