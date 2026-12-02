"""1.69 (R8) : imports dynamiques interdits (sauf « clovis.<nom> ») et liste des modules permis en égalité stricte."""
import ast

from tests.test_android_stdlib_168 import ALLOW, ROOT, imported_modules


def _is_clovis_prefix(arg) -> bool:
    return (isinstance(arg, ast.BinOp) and isinstance(arg.op, ast.Add) and isinstance(arg.left, ast.Constant)
            and arg.left.value == "clovis.")


def test_no_dynamic_import_outside_the_clovis_package():
    offenders = []
    for path in sorted((ROOT / "clovis").glob("*.py")):
        for node in ast.walk(ast.parse(path.read_text(encoding="utf-8"))):
            if not isinstance(node, ast.Call):
                continue
            func = node.func
            name = func.id if isinstance(func, ast.Name) else func.attr if isinstance(func, ast.Attribute) else ""
            if name == "__import__":
                offenders.append((path.name, node.lineno))
            elif name == "import_module" and not (node.args and _is_clovis_prefix(node.args[0])):
                offenders.append((path.name, node.lineno))
    assert offenders == []


def test_allow_list_is_exactly_the_imported_modules():
    assert set(imported_modules()) == ALLOW
