"""1.68 : clovis/*.py n'importe que des modules présents dans le Python d'Android (liste fermée, décidée)."""
import ast
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ALLOW = {line.strip() for line in (ROOT / "tests" / "fixtures" / "android_stdlib_allow.txt").read_text(
    encoding="utf-8").splitlines() if line.strip() and not line.startswith("#")}
FORBIDDEN = {"multiprocessing", "curses", "readline", "ctypes", "tkinter", "sqlite3", "zoneinfo"}


def imported_modules():
    found = {}
    for path in sorted((ROOT / "clovis").glob("*.py")):
        for node in ast.walk(ast.parse(path.read_text(encoding="utf-8"))):
            names = []
            if isinstance(node, ast.Import):
                names = [alias.name for alias in node.names]
            elif isinstance(node, ast.ImportFrom) and node.level == 0 and node.module:
                names = [node.module]
            for name in names:
                found.setdefault(name, set()).add(path.name)
    return found


def test_imports_are_allowed():
    found = imported_modules()
    outside = {name: sorted(files) for name, files in found.items() if name not in ALLOW}
    assert outside == {}
    assert not {name for name in found if name.split(".")[0] in FORBIDDEN}


def test_allow_list_has_no_third_party_package():
    import sys
    assert all(name.split(".")[0] in sys.stdlib_module_names for name in ALLOW)
