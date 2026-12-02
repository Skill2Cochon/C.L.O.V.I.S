"""Garde des sources Java de la passation (cahier notes internes § 4.5, § 7, § 9 n° 26, 27 et 30).

Lecture de texte seulement : aucune compilation, aucun Android. Les bancs Java se lancent à part (android/build.sh)."""
from __future__ import annotations

import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
POCKET = ROOT / "android/src/app/jarvis/pocket"
CHECKS = ROOT / "android/check/app/jarvis/pocket"
BUILD = ROOT / "android/build.sh"
CLASSES = ("HandoffWire.java", "HandoffPlan.java")
BENCHES = ("HandoffWireCheck", "HandoffPlanCheck")


def java(name: str) -> str:
    return (POCKET / name).read_text(encoding="utf-8")


def python(name: str) -> str:
    return (ROOT / "jarvis" / name).read_text(encoding="utf-8")


def strings(block: str) -> list[str]:
    return re.findall(r'"([^"]*)"', block)


def python_top_files() -> list[str]:
    match = re.search(r"^TOP_FILES = \((.*?)\)", python("handoff_files.py"), re.DOTALL | re.MULTILINE)
    assert match, "TOP_FILES introuvable côté Python"
    return strings(match.group(1))


def java_top_files() -> list[str]:
    match = re.search(r"TOP_FILES = Arrays\.asList\((.*?)\);", java("HandoffPlan.java"), re.DOTALL)
    assert match, "TOP_FILES introuvable côté Java"
    return strings(match.group(1))


def java_constant(name: str) -> str:
    match = re.search(r"static final String %s = \"((?:[^\"\\]|\\.)*)\";" % name, java("HandoffPlan.java"))
    assert match, name
    return match.group(1).replace("\\\\", "\\")   # texte Java -> texte de l'expression régulière


def number(expression: str) -> int:
    product = 1
    for factor in expression.split("*"):
        product *= int(factor.strip().rstrip("L"))
    return product


def test_java_whitelist_equals_python():
    python_names, java_names = python_top_files(), java_top_files()
    assert len(python_names) == 19
    assert java_names == python_names   # même contenu, même ordre


def test_java_patterns_equal_python():
    text = python("handoff_files.py")
    journal = re.search(r'^_JOURNAL = re\.compile\(r"(.*)"\)$', text, re.MULTILINE)
    mp3 = re.search(r'^_MP3 = re\.compile\(r"(.*)"\)$', text, re.MULTILINE)
    state = re.search(r'\(_MP3, \("([^"]+)",\)\)', text)
    assert journal and mp3 and state
    assert java_constant("JOURNAL_PATTERN") == journal.group(1)
    assert java_constant("MP3_PATTERN") == mp3.group(1)
    assert java_constant("TOPO_STATE") == state.group(1)


def test_python_patterns_use_ascii_digits_only():
    """C2 : le motif « backslash-d » vaut tout chiffre Unicode en Python, seulement l'ASCII en Java : `[0-9]` des deux côtés."""
    for name in ("handoff.py", "handoff_files.py", "handoff_auth.py"):
        assert "\\d" not in python(name), name
    assert "\\d" not in java_constant("JOURNAL_PATTERN") + java_constant("MP3_PATTERN") + java("HandoffWire.java")


def test_java_subfolders_are_journal_and_topo_only():
    text = java("HandoffPlan.java")
    assert 'name.startsWith("journal/")' in text and 'name.startsWith("topo/")' in text
    assert set(re.findall(r'startsWith\("([^"]*)"\)', text)) == {"journal/", "topo/"}   # aucun autre sous-dossier
    assert "journal" in python("handoff_files.py") and '("journal", "topo")' in python("handoff_files.py")


def test_java_ceilings_and_chunk_equal_python():
    text = python("handoff_files.py")
    max_files = int(re.search(r"^MAX_FILES = (\d+)", text, re.MULTILINE).group(1))
    max_total = number(re.search(r"^MAX_TOTAL = ([\d* ]+)", text, re.MULTILINE).group(1))
    chunk = number(re.search(r"^CHUNK_MAX = ([\d* ]+)", python("handoff.py"), re.MULTILINE).group(1))
    wire, plan = java("HandoffWire.java"), java("HandoffPlan.java")
    assert max_files == number(re.search(r"int MAX_FILES = ([\d*L ]+);", wire).group(1)) == 5000
    assert max_total == number(re.search(r"long MAX_TOTAL = ([\d*L ]+);", wire).group(1)) == 512 * 1024 * 1024
    assert chunk == number(re.search(r"long CHUNK = ([\d*L ]+);", plan).group(1)) == 1024 * 1024


def test_java_formulas_equal_python_prefixes():
    wire, py = java("HandoffWire.java"), python("handoff.py") + python("handoff_auth.py")   # formules : handoff_auth
    for prefix in ("handoff-req", "handoff-resp", "jarvis-handoff-v1"):
        assert prefix in wire and prefix in py
    assert 'PREFIX = "/api/handoff/"' in wire and 'PREFIX = "/api/handoff/"' in py


def test_no_log_call_in_the_two_classes():
    for name in CLASSES:
        text = java(name)
        assert not re.search(r"\bLog\.", text), name
        assert "android.util" not in text, name


def test_no_android_import_nor_dependency():
    for name in CLASSES:
        imports = re.findall(r"^import ([\w.]+)", java(name), re.MULTILINE)
        assert imports, name
        assert not [i for i in imports if i.startswith(("android.", "org.json", "androidx."))], name
        assert all(i.startswith("java") for i in imports), (name, imports)   # java.* et javax.crypto seuls


def test_wire_reuses_bridge_primitives():
    text = java("HandoffWire.java")
    assert "BridgeAuth.sha256Hex(" in text and "BridgeAuth.sameHex(" in text and "BridgeJson.parse(" in text
    assert "MessageDigest" not in text   # pas de SHA-256 recopié


def test_sources_are_lf_and_end_with_newline():
    paths = [POCKET / n for n in CLASSES] + [CHECKS / (b + ".java") for b in BENCHES] + [Path(__file__)]
    for path in paths:
        raw = path.read_bytes()
        assert b"\r" not in raw, path.name
        assert raw.endswith(b"\n"), path.name


def test_benches_exist_and_are_in_build_sh():
    build = BUILD.read_text(encoding="utf-8")
    compiled = [line for line in build.splitlines() if line.startswith("for c in") and "BridgeServeCheck" in line]
    assert len(compiled) == 1   # la boucle de compilation de check-bridge
    for bench in BENCHES:
        assert (CHECKS / (bench + ".java")).is_file()
        assert re.search(r"\b%s\b" % bench, compiled[0]), bench
    run = re.search(r"for c in (HandoffWireCheck HandoffPlanCheck); do\n(.*?)\ndone", build, re.DOTALL)
    assert run, "exécution des bancs de la passation absente de build.sh"
    assert 'app.jarvis.pocket.$c' in run.group(2) and "tests/fixtures" in run.group(2)


def test_benches_read_the_contract_and_stay_pure():
    for bench in BENCHES:
        text = (CHECKS / (bench + ".java")).read_text(encoding="utf-8")
        assert '"handoff_contract.json"' in text
        assert "import android." not in text and "org.json" not in text
        assert "Files.write" not in text   # le contrat est lu, jamais écrit
