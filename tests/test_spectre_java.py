"""Spectre mel du détecteur : le calcul Java est le SEUL. Marqueur `java` : sauté sans JDK.

- `MelSpectrumCheck` (android/check/app/jarvis/pocket) est compilé avec les sources seules (aucun ONNX Runtime, aucun
  android.jar) puis lancé ; code de sortie 0 attendu.
- `MelEquivalenceCheck` lit l'ancien modèle dans tools/spectre-reference (référence de banc PC, hors APK et hors dépôt
  public) : test sauté proprement si elle manque.
- Gardes de texte : les trois appelants utilisent `HotwordDetector(embedding, wake)`, aucun « melspectrogram.onnx » dans
  android/src ni android/assets, les classes de l'ancien interrupteur sont parties, `WakeService.java` ne dépasse pas
  2 498 lignes, aucune écriture d'audio.
Noms et textes inventés.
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
POCKET = ANDROID / "src" / "app" / "jarvis" / "pocket"
CHECKS = ANDROID / "check" / "app" / "jarvis" / "pocket"
SOURCES = ANDROID / "src"
MAX_LINES = 400
WAKE_SERVICE_LIMIT = 2498
PURE = ("MelSource", "MelJava", "MelSpectrum")
NEW_SOURCES = PURE
REMOVED = ("MelSwitch", "MelMode", "MelModeStore", "MelModeChooser", "MelCompareStats", "MelLog", "MelSources")


def _jdk_bin() -> Path | None:
    java_home = os.environ.get("JAVA_HOME")
    if java_home and (Path(java_home) / "bin" / "javac").with_suffix(".exe" if os.name == "nt" else "").exists():
        return Path(java_home) / "bin"
    javac = shutil.which("javac")
    return Path(javac).parent if javac else None


JDK = _jdk_bin()
needs_jdk = pytest.mark.skipif(JDK is None, reason="JDK absent")


def _text(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def _compile_and_run(check: str, out: Path) -> None:
    sourcepath = os.pathsep.join([str(SOURCES), str(ANDROID / "check")])
    done = subprocess.run([str(JDK / "javac"), "-encoding", "UTF-8", "-sourcepath", sourcepath, "-d", str(out),
                           str(CHECKS / (check + ".java"))], capture_output=True, text=True, timeout=300,
                          encoding="utf-8", errors="replace")
    assert done.returncode == 0, done.stderr[-2000:]
    done = subprocess.run([str(JDK / "java"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-cp", str(out), "app.jarvis.pocket." + check],
                          capture_output=True, text=True, timeout=300, encoding="utf-8", errors="replace")
    assert done.returncode == 0, (done.stdout + done.stderr)[-3000:]
    assert "ECHEC" not in done.stdout


@needs_jdk
def test_spectrum_check_passes(tmp_path):
    _compile_and_run("MelSpectrumCheck", tmp_path)


def test_callers_build_the_detector_with_the_java_spectrum():
    for name in ("WakeService", "ParleMic", "VoiceEnroller"):
        text = _text(POCKET / (name + ".java"))
        assert "new HotwordDetector(" in text and "MelSources" not in text, name
        assert "melspectrogram" not in text, name
    assert "new HotwordDetector(embedding, wake)" in _text(POCKET / "ParleMic.java")
    assert "new HotwordDetector(embedding, wake)" in _text(POCKET / "VoiceEnroller.java")
    wake = _text(POCKET / "WakeService.java")
    assert "new HotwordDetector(readAsset(MODEL_EMBEDDING), readAsset(MODEL_WAKE))" in wake
    assert wake.count('"JarvisSpectre", "spectre : calcul Java"') == 1


def test_old_model_is_gone_from_the_app():
    assert not any("melspectrogram.onnx" in _text(p) for p in SOURCES.rglob("*.java"))
    assert not (MODELS / "melspectrogram.onnx").exists()
    assert not list(MODELS.rglob("melspectrogram*"))
    for name in REMOVED:
        assert not (POCKET / (name + ".java")).exists(), name
    for name in ("MelSwitchCheck", "MelSwitchGuardCheck"):
        assert not (CHECKS / (name + ".java")).exists(), name
    assert (CHECKS / "MelModel.java").exists() and not (POCKET / "MelModel.java").exists()
    banned = re.compile("(?<![A-Za-z])(" + "|".join(REMOVED + ("MelModel",)) + ")(?![A-Za-z])")
    for path in SOURCES.rglob("*.java"):
        assert not banned.search(_text(path)), path.name


def test_server_host_box_has_no_spectrum_button():
    text = _text(POCKET / "ServerHostChooser.java")
    assert "Spectre" not in text and "spectrum" not in text


def test_wake_service_does_not_grow():
    assert len(_text(POCKET / "WakeService.java").splitlines()) <= WAKE_SERVICE_LIMIT


def test_pure_classes_do_not_touch_onnx_or_android():
    for name in PURE:
        text = _text(POCKET / (name + ".java"))
        assert "ai.onnxruntime" not in text, name
        assert "import android." not in text, name


def test_no_audio_is_written_by_the_spectrum_code():
    banned = re.compile(r"FileOutputStream|FileWriter|RandomAccessFile|Files\.write|AudioTrack|MediaRecorder|writeWav",
                        re.IGNORECASE)
    paths = [POCKET / (name + ".java") for name in NEW_SOURCES] + sorted(CHECKS.glob("Mel*.java"))
    for path in paths:
        assert not banned.search(_text(path)), path.name


def test_files_stay_small_and_use_lf():
    paths = [POCKET / (name + ".java") for name in NEW_SOURCES] + sorted(CHECKS.glob("Mel*.java"))
    paths += [POCKET / "HotwordDetector.java", ANDROID / "build.sh", ANDROID / "ort-bench.sh", POCKET / "ServerHostChooser.java",
              CHECKS / "MelModel.java"]
    for path in paths:
        data = path.read_bytes()
        assert b"\r" not in data, path.name
        if path.suffix == ".java" and path.name != "WakeService.java":
            assert len(data.decode("utf-8").splitlines()) < MAX_LINES, path.name


def test_build_script_runs_the_benches_and_guards_the_apk():
    script = _text(ANDROID / "build.sh")
    assert " MelSpectrumCheck" in script and "MelSwitchCheck" not in script
    assert "MelEquivalenceCheck" in script
    assert 'source "$ROOT/ort-bench.sh"' in script and "ort_jdk_bin" in script and "run_ort_bench" in script
    helper = _text(ANDROID / "ort-bench.sh")
    assert "ORT_JDK_BIN" in helper and "jdk-17.0.15.6-hotspot" in helper and "jdk-21*-hotspot" in helper
    assert "-XX:ErrorFile=" in helper and "hs_err_" in helper and "ignoré : JVM plantée" in helper
    assert "| tail" not in helper.split("run_ort_bench()")[1], "aucune pipe sur java (pipefail)"
    assert "tools/onnxruntime-desktop/onnxruntime-1.31.1.jar" in script
    assert "tools/spectre-reference" in script and 'MEL_REFERENCE/melspectrogram.onnx' in script
    skipped = script.split('MEL_REFERENCE/melspectrogram.onnx" ]; then')[1].split("fi" + chr(10))[0]
    assert "(ignoré" in skipped and "dépôt public" in skipped
    guard = script.split("garde de l'APK final")[1]
    assert "melspectrogram" in guard and "APK_LIST" in guard and "exit 1" in guard


def test_detector_has_the_production_and_the_bench_constructors():
    text = _text(POCKET / "HotwordDetector.java")
    assert "public HotwordDetector(byte[] embeddingModel, byte[] wakeModel)" in text
    assert "this(new MelJava(), embeddingModel, wakeModel)" in text
    assert chr(10) + "    HotwordDetector(MelSource melSource, byte[] embeddingModel, byte[] wakeModel)" in text
    assert "byte[] melModel" not in text
    assert not (CHECKS / "MelChainRig.java").exists()


@pytest.mark.skipif(not (ANDROID / "libs" / "SOURCES.txt").exists(), reason="android/libs absent (dépôt)")
def test_sources_file_marks_the_reference_as_pc_bench_only():
    lines = _text(ANDROID / "libs" / "SOURCES.txt").splitlines()
    start = next(i for i, line in enumerate(lines) if line.startswith("openWakeWord v0.5.1"))
    assert not any("melspectrogram" in line for line in lines[start:start + 4])
    index = next(i for i, line in enumerate(lines) if "*melspectrogram.onnx" in line)
    note = lines[index - 1]
    assert "tools/spectre-reference" in note and "jamais dans l'APK" in note and "licence inconnue" in note


ORT_JAR = ROOT / "tools" / "onnxruntime-desktop" / "onnxruntime-1.31.1.jar"
MODELS = ANDROID / "assets" / "wake"
REFERENCE = ROOT / "tools" / "spectre-reference"
ADOPTIUM = Path("C:/Program Files/Eclipse Adoptium")


def _has_javac(bin_dir: Path) -> bool:
    return any((bin_dir / name).exists() for name in ("javac", "javac.exe"))


def _ort_jdk() -> Path:
    """JDK du banc ONNX, choisi comme android/ort-bench.sh (ort_jdk_bin) : ORT_JDK_BIN ; sinon Temurin 17.0.15.6 puis 21
    s'ils existent ; sinon le JDK des autres bancs. Le PATH n'est PAS consulté (build.sh ne le fait pas non plus) :
    ONNX Runtime bureau fait planter la JVM en natif sous certains JDK (Corretto 21.0.7)."""
    chosen = os.environ.get("ORT_JDK_BIN")
    if chosen:
        match = re.match(r"^/([a-zA-Z])/(.*)$", chosen)  # forme Git Bash -> forme Windows
        return Path(match.group(1).upper() + ":/" + match.group(2)) if match and os.name == "nt" else Path(chosen)
    if os.name == "nt":
        for candidate in [ADOPTIUM / "jdk-17.0.15.6-hotspot"] + sorted(ADOPTIUM.glob("jdk-21*-hotspot")):
            if _has_javac(candidate / "bin"):
                return candidate / "bin"
    return JDK


def _compile_equivalence(out: Path, jdk: Path) -> None:
    sourcepath = os.pathsep.join([str(SOURCES), str(ANDROID / "check")])
    done = subprocess.run([str(jdk / "javac"), "-encoding", "UTF-8", "-sourcepath", sourcepath, "-cp", str(ORT_JAR),
                           "-d", str(out), str(CHECKS / "MelEquivalenceCheck.java")], capture_output=True, text=True,
                          timeout=300, encoding="utf-8", errors="replace")
    assert done.returncode == 0, done.stderr[-2000:]


def _run_equivalence(out: Path, *props: str) -> subprocess.CompletedProcess:
    """Lance le banc complet (props : -Dmel.shift=... pour une mutation). Saute le test si la JVM plante en natif
    (hs_err dans le dossier de sortie) : ce n'est pas un échec du banc, il n'a rien mesuré."""
    jdk = _ort_jdk()
    _compile_equivalence(out, jdk)
    classpath = os.pathsep.join([str(out), str(ORT_JAR)])
    done = subprocess.run([str(jdk / "java"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-XX:ErrorFile=" + str(out / "hs_err_%p.log"),
                           *props, "-cp", classpath, "app.jarvis.pocket.MelEquivalenceCheck", str(REFERENCE), str(MODELS)],
                          capture_output=True, text=True, timeout=300, encoding="utf-8", errors="replace", cwd=out)
    measured = any(word in done.stdout for word in ("ECHEC", "HORS", "MelEquivalenceCheck : "))
    if list(out.glob("hs_err_*.log")) and not measured:   # un échec déjà écrit n'est jamais caché par un plantage
        pytest.skip("JVM plantée en natif avec " + str(jdk) + " (ONNX Runtime bureau) ; autre JDK possible par ORT_JDK_BIN")
    return done


needs_ort = pytest.mark.skipif(
    not ORT_JAR.exists() or not (REFERENCE / "melspectrogram.onnx").exists() or not (MODELS / "embedding_model.onnx").exists(),
    reason="jar ONNX Runtime bureau, référence tools/spectre-reference ou modèles absents (la référence n'est pas dans le dépôt public)")


@needs_jdk
@needs_ort
def test_equivalence_bench_full_witness_passes(tmp_path):
    """Témoin : le banc COMPLET (trames, référence exacte, détecteur, constructeur de production), sans -Dmel.shift -> code 0."""
    control = _run_equivalence(tmp_path)
    assert control.returncode == 0, (control.stdout + control.stderr)[-3000:]
    assert "(mutation)" not in control.stdout
    assert "MelDetectorCheck : critères tenus" in control.stdout
    assert "cosinus des embeddings ancien/Java" in control.stdout


@needs_jdk
@needs_ort
@pytest.mark.parametrize("props", [("-Dmel.shift=0.002",), ("-Dmel.shift=0.002", "-Dmel.band=17")],
                         ids=["toutes les bandes", "une seule bande"])
def test_equivalence_bench_refuses_a_shifted_java_output(tmp_path, props):
    """Mutation : sortie Java décalée de 0,002 sur toutes les bandes, ou sur UNE seule (la 17) -> code 1."""
    mutant = _run_equivalence(tmp_path, *props)
    assert mutant.returncode == 1, (mutant.stdout + mutant.stderr)[-3000:]
    assert "(mutation) : refus" in mutant.stdout


def test_review_fixes_are_in_the_sources():
    detector = _text(POCKET / "HotwordDetector.java")
    assert "initCause(e)" in detector
    assert "Garde historique" in detector.split("MIN_MEL_SAMPLES = 400")[0].rsplit("/**", 1)[1]


def test_voiceprint_benches_do_not_ask_for_the_old_model():
    for check in ("HotwordCheck", "PhraseVoiceprintCheck", "PresenceVoiceprintCheck", "VoiceprintCheck"):
        text = _text(CHECKS / (check + ".java"))
        assert "melspectrogram" not in text and "new HotwordDetector(" in text, check


@needs_jdk
@pytest.mark.skipif(not ORT_JAR.exists(), reason="jar ONNX Runtime bureau absent")
@pytest.mark.parametrize("check", ["HotwordCheck", "PresenceVoiceprintCheck", "VoiceprintCheck"])
def test_voiceprint_benches_compile_with_the_production_detector(tmp_path, check):
    """Compilation avec le détecteur de production (PhraseVoiceprintCheck exige en plus les jars Vosk : hors de ce test)."""
    sourcepath = os.pathsep.join([str(SOURCES), str(ANDROID / "check")])
    done = subprocess.run([str(JDK / "javac"), "-encoding", "UTF-8", "-sourcepath", sourcepath, "-cp", str(ORT_JAR),
                           "-d", str(tmp_path), str(CHECKS / (check + ".java"))], capture_output=True, text=True,
                          timeout=100, encoding="utf-8", errors="replace")
    assert done.returncode == 0, done.stderr[-2000:]
