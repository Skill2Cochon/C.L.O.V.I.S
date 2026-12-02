"""Lot S1 (16/11/2026), partie A : forme des modules neufs (fins de ligne LF, taille, phrase de rôle, imports) et fins de
ligne gardées telles quelles dans les fichiers touchés (`agent.py` reste en CRLF, tout le reste en LF)."""
import ast
import subprocess
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
JARVIS = ROOT / "jarvis"
NEW_MODULES = ("self_accounts", "agent_self", "agent_pending", "note_claim", "note_words")
TOUCHED_LF = ("agent_loop", "notes", "journal", "people", "copilot", "copilot_analysis", "server")
LINE_LIMIT = 800
CR, LF, CRLF = bytes([13]), bytes([10]), bytes([13, 10])


@pytest.mark.unit
@pytest.mark.parametrize("name", NEW_MODULES)
def test_each_new_module_is_small_lf_without_bom_and_says_its_role(name):
    data = (JARVIS / (name + ".py")).read_bytes()
    assert data.count(LF) <= LINE_LIMIT and CR not in data and not data.startswith(b"\xef\xbb\xbf")
    doc = ast.get_docstring(ast.parse(data.decode("utf-8")))
    assert doc and doc.splitlines()[0].strip().endswith(".")


@pytest.mark.unit
@pytest.mark.parametrize("name", TOUCHED_LF)
def test_touched_modules_stay_in_lf(name):
    assert CR not in (JARVIS / (name + ".py")).read_bytes()


@pytest.mark.unit
@pytest.mark.parametrize("name", ("agent_self", "agent_pending"))
def test_agent_modules_import_agent_only_for_type_checking(name):
    tree = ast.parse((JARVIS / (name + ".py")).read_text(encoding="utf-8"))
    guarded = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.If) and isinstance(node.test, ast.Name) and node.test.id == "TYPE_CHECKING":
            guarded |= {id(child) for child in ast.walk(node)}
    for node in ast.walk(tree):
        if isinstance(node, ast.ImportFrom) and node.level == 1 and node.module == "agent":
            assert id(node) in guarded, name


@pytest.mark.unit
@pytest.mark.parametrize("name", ("agent", *NEW_MODULES))
def test_each_module_imports_alone_in_a_fresh_interpreter(name):
    done = subprocess.run([sys.executable, "-c", "import jarvis.%s" % name], cwd=ROOT, capture_output=True,
                          text=True, timeout=60)
    assert done.returncode == 0, done.stderr[-2000:]


@pytest.mark.unit
def test_agent_py_has_only_the_few_hooks_and_keeps_its_crlf():
    """`agent.py` (CRLF) n'a gagné que l'import, quatre attributs, la remise à zéro du tour et l'appel d'interception."""
    data = (JARVIS / "agent.py").read_bytes()
    assert data.count(CRLF) == data.count(LF) == data.count(CR)   # chaque fin de ligne est CRLF
    text = data.decode("utf-8")
    assert "if not (agent_self.intercept(self) or agent_drive.intercept(self)):" in text and text.count("_note_outcome") == 2
    assert text.count("_self_ask") == 1 and text.count("_pending_info") == 1 and text.count("self.self_accounts") == 1
