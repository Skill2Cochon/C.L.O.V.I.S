"""1.35 : forme des modules du style (LF, taille, rôle dit, imports sans cycle) et fins de ligne des fichiers existants."""
import ast
import subprocess
import sys
from pathlib import Path

import pytest

from clovis import agent_style

ROOT = Path(__file__).resolve().parent.parent
CLOVIS = ROOT / "clovis"
STYLE_MODULES = ("style", "style_guard", "style_store", "style_restyle", "style_harvest", "agent_style", "style_portrait",
                 "style_learn")
CRLF_FILES = ("agent.py", "policy.py")


@pytest.mark.parametrize("name", STYLE_MODULES)
def test_module_is_lf_small_and_says_its_role(name):
    path = CLOVIS / (name + ".py")
    data = path.read_bytes()
    assert b"\r" not in data and not data.startswith(b"\xef\xbb\xbf")
    assert data.count(b"\n") < 400
    doc = ast.get_docstring(ast.parse(data.decode("utf-8")))
    assert doc and doc.splitlines()[0].strip().endswith(".")


@pytest.mark.parametrize("name", STYLE_MODULES)
def test_every_function_has_annotations_and_stays_short(name):
    tree = ast.parse((CLOVIS / (name + ".py")).read_text(encoding="utf-8"))
    for node in ast.walk(tree):
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
            assert node.returns is not None or node.name == "__init__", (name, node.name)
            assert node.end_lineno - node.lineno < 60, (name, node.name)


@pytest.mark.parametrize("name", STYLE_MODULES)
def test_agent_is_imported_for_type_checking_only(name):
    tree = ast.parse((CLOVIS / (name + ".py")).read_text(encoding="utf-8"))
    guarded = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.If) and isinstance(node.test, ast.Name) and node.test.id == "TYPE_CHECKING":
            guarded |= {id(child) for child in ast.walk(node)}
    for node in ast.walk(tree):
        if isinstance(node, ast.ImportFrom) and node.level == 1 and node.module == "agent":
            assert id(node) in guarded, name
        if isinstance(node, ast.ImportFrom) and node.level == 1 and node.module is None:
            assert "agent" not in {alias.name for alias in node.names}, name


@pytest.mark.parametrize("name", STYLE_MODULES)
def test_module_imports_alone_in_a_fresh_interpreter(name):
    done = subprocess.run([sys.executable, "-c", "import clovis.%s" % name], cwd=ROOT, capture_output=True, text=True,
                          timeout=60)
    assert done.returncode == 0, done.stderr[-2000:]


@pytest.mark.parametrize("name", CRLF_FILES)
def test_agent_and_policy_stay_crlf(name):
    data = (CLOVIS / name).read_bytes()
    assert data.count(b"\n") == data.count(b"\r\n") == data.count(b"\r")


def test_agent_py_stays_small():
    assert (CLOVIS / "agent.py").read_bytes().count(b"\n") <= 800


@pytest.mark.parametrize("name", ("agent_reply.py", "agent_tools.py", "agent_loop.py", "copilot_analysis.py", "server.py",
                                  "journal.py", "ui/index.html"))
def test_other_edited_files_stay_lf(name):
    assert b"\r" not in (CLOVIS / name).read_bytes()


def test_section_stays_short():
    assert len(agent_style.SECTION) <= 560
