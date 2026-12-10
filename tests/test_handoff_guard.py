"""Passation : gardes de structure (tests 23 à 25) — qui importe `handoff`, crochets de `server.py`, permissions."""
import ast
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CLOVIS = ROOT / "clovis"
SERVER_LINES_BEFORE = 1994   # 2.14 : routes modulaires + /api/home/cast/*


def _imports_handoff(tree: ast.AST) -> bool:
    for node in ast.walk(tree):
        if isinstance(node, ast.Import) and any(a.name.split(".")[-1].startswith("handoff") for a in node.names):
            return True
        if isinstance(node, ast.ImportFrom):
            if (node.module or "").split(".")[-1].startswith("handoff"):
                return True
            if any(a.name.startswith("handoff") for a in node.names):
                return True
    return False


def importers(root: Path, patterns: tuple[str, ...]) -> list[str]:
    found = []
    for pattern in patterns:
        for path in sorted(root.glob(pattern)):
            if _imports_handoff(ast.parse(path.read_text(encoding="utf-8"))):
                found.append(path.name)
    return found


def test_agent_modules_never_import_handoff():
    assert importers(CLOVIS, ("agent*.py", "copilot*.py", "routine*.py")) == []


def test_only_the_server_imports_handoff():
    others = [n for n in importers(CLOVIS, ("*.py",)) if not n.startswith("handoff")]   # handoff importe handoff_files
    assert others == ["server.py"]


def test_the_check_sees_an_import(tmp_path):
    (tmp_path / "agent_x.py").write_text("from . import handoff\n", encoding="utf-8")
    (tmp_path / "copilot_y.py").write_text("import clovis.handoff_files\n", encoding="utf-8")
    (tmp_path / "routine_z.py").write_text("from .handoff import handle\n", encoding="utf-8")
    assert importers(tmp_path, ("agent*.py", "copilot*.py", "routine*.py")) == [
        "agent_x.py", "copilot_y.py", "routine_z.py"]


def _method(tree: ast.AST, name: str) -> ast.FunctionDef:
    return next(n for n in ast.walk(tree) if isinstance(n, ast.FunctionDef) and n.name == name)


def _first_statement_is_hook(function: ast.FunctionDef, hook: str) -> bool:
    first = function.body[0]
    if not isinstance(first, ast.If) or not isinstance(first.test, ast.Call):
        return False
    func = first.test.func
    named = isinstance(func, ast.Attribute) and isinstance(func.value, ast.Name) and \
        (func.value.id, func.attr) == ("handoff", hook)
    return named and len(first.body) == 1 and isinstance(first.body[0], ast.Return)


def test_hooks_before_authorized_and_server_grows_5_lines_max():
    text = (ROOT / "clovis" / "server.py").read_text(encoding="utf-8")
    assert len(text.splitlines()) <= SERVER_LINES_BEFORE + 5
    assert b"\r" not in (ROOT / "clovis" / "server.py").read_bytes()
    tree = ast.parse(text)
    assert _first_statement_is_hook(_method(tree, "do_POST"), "handle")
    assert _first_statement_is_hook(_method(tree, "do_GET"), "frozen")
    assert "from . import lifecycle, pairing_pending, runtime" not in text   # l'import a été modifié, pas ajouté
    assert re.search(r"^from \. import .*\bhandoff\b", text, re.M)
    serve = _method(tree, "serve")
    source = ast.get_source_segment(text, serve)
    assert "handoff.arm(stop, CONFIG_DIR)" in source
    assert source.index("stop = threading.Event()") < source.index("handoff.arm(stop, CONFIG_DIR)") \
        < source.index("clovis-watch")


def test_hooks_come_before_the_authorization():
    text = (ROOT / "clovis" / "server.py").read_text(encoding="utf-8")
    for method in ("do_GET", "do_POST"):
        source = ast.get_source_segment(text, _method(ast.parse(text), method))
        assert source.index("handoff.") < source.index("_authorized()")


def test_manifest_still_18_permissions():
    manifest = (ROOT / "android" / "AndroidManifest.xml").read_text(encoding="utf-8")
    perms = re.findall(r'<uses-permission\b[^>]*android:name="([^"]+)"', manifest)
    assert len(perms) == 17   # 2.0 : -3 SMS/CallLog -> 15 ; 2.14 : +2 Wi-Fi Cast (ACCESS_WIFI_STATE, CHANGE_WIFI_MULTICAST_STATE)
    for restricted in ("READ_SMS", "SEND_SMS", "READ_CALL_LOG"):
        assert f"android.permission.{restricted}" not in perms, restricted


def test_new_files_are_lf_and_within_the_size_limits():
    for name in ("handoff.py", "handoff_files.py", "handoff_auth.py"):
        data = (CLOVIS / name).read_bytes()
        assert b"\r" not in data, name
        tree = ast.parse(data.decode("utf-8"))
        assert len(data.decode("utf-8").splitlines()) < 400, name
        for node in ast.walk(tree):
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
                assert node.end_lineno - node.lineno + 1 < 50, (name, node.name)
    for name in ("handoff_contract.json",):
        assert b"\r" not in (ROOT / "tests" / "fixtures" / name).read_bytes()
