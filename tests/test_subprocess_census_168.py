"""1.68 : recensement par AST des sous-processus (5 lieux connus, chacun gardé DANS le corps de sa fonction) et de
l'environnement (runtime.py seul)."""
import ast
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CALLS = {"run", "Popen", "call", "check_call", "check_output", "system", "popen", "execv", "execve", "execvp",
         "execvpe", "execl", "execle", "execlp", "execlpe", "spawnv", "spawnve", "spawnvp", "spawnvpe", "spawnl",
         "spawnle", "spawnlp", "spawnlpe", "posix_spawn", "posix_spawnp"}
EXPECTED = {
    ("__main__.py", "_open_paired_page"): "server_host",
    ("power.py", "_run"): "server_host",
    ("phone.py", "_termux"): "server_host",
    ("attachments.py", "read_pdf_text"): "which",
    ("google_drive.py", "_pdf_text"): "which",
}
# Lieu dont la garde vit dans l'UNIQUE appelant (`_pdf_text` n'est atteinte que par `read`, qui teste `shutil.which`).
GUARDED_BY_CALLER = {("google_drive.py", "_pdf_text"): "read"}
FUNCTIONS = (ast.FunctionDef, ast.AsyncFunctionDef)


def sources():
    for path in sorted((ROOT / "clovis").glob("*.py")):
        yield path, path.read_text(encoding="utf-8")


def _is_spawn(node) -> bool:
    f = node.func if isinstance(node, ast.Call) else None
    return (isinstance(f, ast.Attribute) and f.attr in CALLS and isinstance(f.value, ast.Name)
            and f.value.id in ("subprocess", "os"))


def _walk_places(node, enclosing, places):
    here = node.name if isinstance(node, FUNCTIONS) else enclosing
    if _is_spawn(node):
        places.add(here)
    for child in ast.iter_child_nodes(node):
        _walk_places(child, here, places)


def spawning_functions(text: str) -> set:
    """Noms des fonctions qui lancent un sous-processus ; `<module>` pour un appel au niveau du module."""
    places = set()
    _walk_places(ast.parse(text), "<module>", places)
    return places


def has_guard(text: str, func_name: str, guard: str) -> bool:
    """Vrai si le CORPS de la fonction nomme la garde (attribut ou nom), pas seulement quelque part dans le fichier."""
    for func in ast.walk(ast.parse(text)):
        if isinstance(func, FUNCTIONS) and func.name == func_name:
            return any((isinstance(n, ast.Attribute) and n.attr == guard) or (isinstance(n, ast.Name) and n.id == guard)
                       for n in ast.walk(func))
    return False


def test_subprocess_calls_are_the_five_known_places():
    found = set()
    for path, text in sources():
        found |= {(path.name, name) for name in spawning_functions(text)}
    assert found == set(EXPECTED)


def test_each_place_has_its_guard_inside_the_function_body():
    texts = {path.name: text for path, text in sources()}
    for (filename, func), guard in EXPECTED.items():
        where = GUARDED_BY_CALLER.get((filename, func), func)
        assert has_guard(texts[filename], where, guard), (filename, func, guard)


def test_the_caller_guarded_place_has_a_single_caller():
    text = dict((p.name, t) for p, t in sources())["google_drive.py"]
    callers = {f.name for f in ast.walk(ast.parse(text)) if isinstance(f, FUNCTIONS)
               and any(isinstance(n, ast.Call) and isinstance(n.func, ast.Name) and n.func.id == "_pdf_text"
                       for n in ast.walk(f))}
    assert callers == {"read"}


def test_the_guard_check_sees_a_guard_that_is_only_elsewhere_in_the_file():
    text = "def a():\n    return runtime.server_host()\n\ndef b():\n    subprocess.run(['x'])\n"
    assert has_guard(text, "a", "server_host") and not has_guard(text, "b", "server_host")


def test_the_census_sees_module_level_and_exec_style_calls():
    assert spawning_functions("import os\nos.execv('x', [])\n") == {"<module>"}
    assert spawning_functions("import os\ndef f():\n    os.posix_spawn('x', [], {})\n") == {"f"}


def test_no_one_imports_names_out_of_subprocess():
    offenders = []
    for path, text in sources():
        for node in ast.walk(ast.parse(text)):
            if isinstance(node, ast.ImportFrom) and node.module == "subprocess":
                offenders.append((path.name, node.lineno))
    assert offenders == []


def test_environment_is_read_only_in_runtime():
    offenders = []
    for path, text in sources():
        if path.name == "runtime.py":
            continue
        for node in ast.walk(ast.parse(text)):
            if isinstance(node, ast.Attribute) and node.attr in ("environ", "getenv", "putenv"):
                offenders.append((path.name, node.lineno))
            elif isinstance(node, ast.Name) and node.id in ("environ", "getenv"):
                offenders.append((path.name, node.lineno))
            elif isinstance(node, ast.ImportFrom) and node.module == "os" and any(
                    alias.name in ("environ", "getenv") for alias in node.names):
                offenders.append((path.name, node.lineno))
    assert offenders == []
