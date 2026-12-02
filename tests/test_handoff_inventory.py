"""Passation : liste blanche, filtrage, empreinte du manifeste (fonctions pures) et test 22 (AST de tout `clovis/`)."""
import ast
import json
import os
import re
import stat
from pathlib import Path
from types import SimpleNamespace

import pytest

from clovis import handoff_files as hf

CLOVIS = Path(__file__).resolve().parent.parent / "clovis"
CONTRACT = json.loads((Path(__file__).parent / "fixtures" / "handoff_contract.json").read_text(encoding="utf-8"))

# ---------------------------------------------------------------- test 22 : noms de fichiers de clovis/, classés

_CONSTANTS = {"FILE_NAME", "STATE_FILE_NAME", "STATE_FILE", "FICHIER"}
_DERIVING = {"with_name", "with_suffix", "mkstemp"}
_EXTENSION = re.compile(r"[.][A-Za-z0-9]{1,6}$")


def _strings(expr: ast.AST) -> set[str]:
    return {node.value for node in ast.walk(expr) if isinstance(node, ast.Constant) and isinstance(node.value, str)}


def _targets(node: ast.AST) -> list[str]:
    raw = node.targets if isinstance(node, ast.Assign) else [node.target]
    return [t.id for t in raw if isinstance(t, ast.Name)]


def _wanted_name(name: str) -> bool:
    if name.startswith("ENV_"):   # nom d'une variable d'environnement, pas d'un fichier
        return False
    return name in _CONSTANTS or name.endswith(("_FILE_NAME", "_DIR_NAME", "_DIR"))


def _derived_from_policy_or_file(call: ast.Call) -> bool:
    """`policy.with_name(texte, …)` est une phrase, `Path(__file__).with_name` le dossier du code : pas des données."""
    receiver = call.func.value if isinstance(call.func, ast.Attribute) else None
    if isinstance(receiver, ast.Name) and receiver.id == "policy":
        return True
    return receiver is not None and any(isinstance(n, ast.Name) and n.id == "__file__" for n in ast.walk(receiver))


def _template(expr: ast.AST) -> str | None:
    """Texte d'un nom construit : constante, f-string (`{}` pour chaque trou), format `%` (gauche constante)."""
    if isinstance(expr, ast.Constant) and isinstance(expr.value, str):
        return expr.value
    if isinstance(expr, ast.JoinedStr):
        return "".join(p.value if isinstance(p, ast.Constant) else "{}" for p in expr.values)
    if isinstance(expr, ast.BinOp) and isinstance(expr.op, ast.Mod):
        return _template(expr.left)
    return None


def _module_constants(tree: ast.AST) -> dict[str, str]:
    """`NOM = "x"` au niveau du module ou d'une classe : un nom passé ensuite à `/` est un nom de fichier."""
    found: dict[str, str] = {}
    for body in [tree.body] + [n.body for n in ast.walk(tree) if isinstance(n, ast.ClassDef)]:
        for node in body:
            if isinstance(node, ast.Assign) and isinstance(node.value, ast.Constant) and isinstance(node.value.value, str):
                found.update({name: node.value.value for name in _targets(node)})
    return found


def _derived_args(node: ast.Call) -> set[str]:
    found: set[str] = set()
    for arg in [*node.args, *(k.value for k in node.keywords)]:
        built = _template(arg)
        found |= _strings(arg) if built is None or isinstance(arg, ast.Constant) else {built}
    return found


def _call_names(node: ast.Call) -> set[str]:
    func = node.func
    label = func.attr if isinstance(func, ast.Attribute) else getattr(func, "id", "")
    if label in _DERIVING and not _derived_from_policy_or_file(node):
        return _derived_args(node)
    first = _template(node.args[0]) if node.args else None
    is_open = (isinstance(func, ast.Name) and func.id == "open") or (
        isinstance(func, ast.Attribute) and label == "open" and isinstance(func.value, ast.Name) and func.value.id == "os")
    if first is not None and (is_open or (label == "strftime" and _EXTENSION.search(first))):
        return {first}
    return set()


def names_in(tree: ast.AST) -> set[str]:
    """Noms de fichiers ou de dossiers que ce module écrit : constantes, suffixes dérivés, `dossier / "nom"` (constante,
    f-string, format `%` ou constante de module), formats `strftime` à extension, `open(...)` et `os.open(...)`."""
    found: set[str] = set()
    constants = _module_constants(tree)
    for node in ast.walk(tree):
        if isinstance(node, (ast.Assign, ast.AnnAssign)) and node.value is not None:
            if any(_wanted_name(name) for name in _targets(node)) and _template(node.value) is not None:
                found.add(_template(node.value))
        elif isinstance(node, ast.Call):
            found |= _call_names(node)
        elif isinstance(node, ast.BinOp) and isinstance(node.op, ast.Div):
            built = _template(node.right)
            if built is not None:
                found.add(built)
            elif isinstance(node.right, ast.Name) and node.right.id in constants:
                found.add(constants[node.right.id])
    return found


def unclassified(root: Path) -> dict[str, set[str]]:
    """Pour chaque module de `root` : les noms trouvés que `handoff_files.classify` ne connaît pas."""
    result: dict[str, set[str]] = {}
    for path in sorted(root.rglob("*.py")):
        tree = ast.parse(path.read_text(encoding="utf-8"), filename=str(path))
        unknown = {name for name in names_in(tree) if hf.classify(name) is None}
        if unknown:
            result[path.name] = unknown
    return result


def test_every_file_constant_is_classified():
    assert unclassified(CLOVIS) == {}


def test_unknown_name_in_a_fake_module_fails_the_check(tmp_path):
    (tmp_path / "faux.py").write_text('FILE_NAME = "inconnu-xyz.json"\n', encoding="utf-8")
    (tmp_path / "faux2.py").write_text('def f(p):\n    return p.with_suffix(".nouveau")\n', encoding="utf-8")
    (tmp_path / "faux3.py").write_text('def f(d):\n    return d / "autre-fichier.dat"\n', encoding="utf-8")
    assert unclassified(tmp_path) == {"faux.py": {"inconnu-xyz.json"}, "faux2.py": {".nouveau"},
                                      "faux3.py": {"autre-fichier.dat"}}


def test_derived_names_are_seen_by_the_check(tmp_path):
    source = ("import tempfile\n"
              "def f(p):\n"
              "    p.with_name(p.name + '.zzz')\n"
              "    tempfile.mkstemp(prefix='.pfx-', suffix='.sfx')\n")
    (tmp_path / "m.py").write_text(source, encoding="utf-8")
    assert unclassified(tmp_path) == {"m.py": {".zzz", ".pfx-", ".sfx"}}


def test_built_names_are_seen_by_the_check(tmp_path):
    """C1 : f-string, format `%`, `strftime`, constante `*_DIR`, nom passé par une constante de module, `open`."""
    (tmp_path / "f.py").write_text('def f(d, an):\n    return d / f"agenda-{an}.json"\n', encoding="utf-8")
    (tmp_path / "p.py").write_text('def f(d, x):\n    return d / ("%s.sauve" % x)\n', encoding="utf-8")
    (tmp_path / "d.py").write_text('XXX_DIR = "dossier-neuf"\n', encoding="utf-8")
    (tmp_path / "n.py").write_text('NOM = "nom-neuf.json"\ndef f(d):\n    return d / NOM\n', encoding="utf-8")
    (tmp_path / "s.py").write_text('def f(now):\n    return now.strftime("%Y-%m-%d.zzz")\n', encoding="utf-8")
    (tmp_path / "o.py").write_text('import os\ndef f():\n    open("ecrit.dat", "w")\n    os.open("bas.dat", 0)\n',
                                   encoding="utf-8")
    assert unclassified(tmp_path) == {
        "f.py": {"agenda-{}.json"}, "p.py": {"%s.sauve"}, "d.py": {"dossier-neuf"}, "n.py": {"nom-neuf.json"},
        "s.py": {"%Y-%m-%d.zzz"}, "o.py": {"ecrit.dat", "bas.dat"}}


ARABIC_DAY = "\u0662\u0660\u0662\u0666-12-01"   # « 2026-12-01 » en chiffres arabo-indiens : `\d` Python les accepterait


def test_c2_non_ascii_digits_are_not_names_nor_numbers(tmp_path):
    from clovis import handoff_auth
    assert not hf._JOURNAL.fullmatch(ARABIC_DAY + ".jsonl") and not hf._MP3.fullmatch("topo-" + ARABIC_DAY + ".mp3")
    assert hf._JOURNAL.fullmatch("2026-12-01.jsonl") and hf._MP3.fullmatch("topo-2026-12-01.mp3")
    for _, pattern in handoff_auth.FORMATS:
        assert not pattern.fullmatch("\u0661\u0667"), pattern.pattern
    _make(tmp_path, {"journal/" + ARABIC_DAY + ".jsonl": b"x", "topo/topo-" + ARABIC_DAY + ".mp3": b"x"})
    scan = hf.scan(tmp_path)
    assert scan.entries == [] and scan.ignored == 2


def test_known_built_names_are_classified(tmp_path):
    (tmp_path / "ok.py").write_text('def f(d, date):\n    return d / f"topo-{date}.mp3"\n', encoding="utf-8")
    assert unclassified(tmp_path) == {}
    assert hf.classify(".bridge.%s.tmp") == "exclu" and hf.classify("%Y-%m-%d.jsonl") == "copie"


def test_whitelist_is_consistent_with_the_classification():
    for name in hf.TOP_FILES:
        assert hf.classify(name) == "copie", name
    for known in (".bad", ".illisible-", ".tmp", "-events.json", "notif_ledger.salt", "journal", "topo", "uploads"):
        assert hf.classify(known) is not None, known


# ---------------------------------------------------------------- liste blanche

def _make(root: Path, names: dict[str, bytes]) -> None:
    for name, data in names.items():
        target = root / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)


def test_scan_keeps_the_whitelist_and_counts_the_rest(tmp_path):
    _make(tmp_path, {"memory.json": b"{}", "people.json": b"[]", "journal/2026-11-30.jsonl": b"x\n",
                     "journal/notes.txt": b"?", "topo/state.json": b"{}", "topo/topo-2026-12-01.mp3": b"ID3",
                     "topo/tmp/a.part": b"p", "uploads/pj.bin": b"?", "key_health.json": b"{}", "zzz.bin": b"?"})
    scan = hf.scan(tmp_path)
    assert sorted(e.name for e in scan.entries) == ["journal/2026-11-30.jsonl", "memory.json", "people.json",
                                                    "topo/state.json", "topo/topo-2026-12-01.mp3"]
    assert scan.ignored == 5   # notes.txt, topo/tmp, uploads, key_health.json, zzz.bin


def test_ledger_and_its_salt_go_together_or_not_at_all(tmp_path):
    _make(tmp_path, {"notif_ledger.json": b"{}"})
    scan = hf.scan(tmp_path)
    assert scan.entries == [] and scan.ignored == 1
    _make(tmp_path, {"notif_ledger.salt": b"\x00" * 32})
    assert sorted(e.name for e in hf.scan(tmp_path).entries) == ["notif_ledger.json", "notif_ledger.salt"]
    (tmp_path / "notif_ledger.json").unlink()
    scan = hf.scan(tmp_path)
    assert scan.entries == [] and scan.ignored == 1


@pytest.mark.parametrize("mode, kept", [(stat.S_IFREG | 0o600, True), (stat.S_IFLNK | 0o777, False),
                                         (stat.S_IFIFO | 0o600, False), (stat.S_IFSOCK | 0o600, False),
                                         (stat.S_IFDIR | 0o700, False)])
def test_only_regular_files_are_kept(tmp_path, monkeypatch, mode, kept):
    _make(tmp_path, {"memory.json": b"{}"})
    real = os.lstat

    def fake(path, *args, **kwargs):
        info = real(path, *args, **kwargs)
        if Path(path).name != "memory.json":
            return info
        return SimpleNamespace(st_mode=mode, st_ino=info.st_ino, st_size=info.st_size, st_mtime_ns=info.st_mtime_ns)

    monkeypatch.setattr(hf, "_lstat", fake)
    scan = hf.scan(tmp_path)
    assert (len(scan.entries) == 1) is kept and scan.ignored == (0 if kept else 1)


def test_google_client_rule(tmp_path):
    assert hf.google_state(tmp_path) == "absent"
    (tmp_path / "google.json").write_text(json.dumps({"client_source": "builtin", "refresh_token": "x"}), encoding="utf-8")
    assert hf.google_state(tmp_path) == "copie"
    (tmp_path / "google.json").write_text(json.dumps({"client_source": "colle"}), encoding="utf-8")
    assert hf.google_state(tmp_path) == "colle"
    (tmp_path / "google.json").write_text("{pas du json", encoding="utf-8")
    assert hf.google_state(tmp_path) == "colle"   # dans le doute : jamais copié
    (tmp_path / "google.json").write_text("{}", encoding="utf-8")
    assert hf.google_state(tmp_path) == "colle"


def test_file_ceiling_raises(tmp_path, monkeypatch):
    _make(tmp_path, {"memory.json": b"{}", "people.json": b"[]", "notes.json": b"{}"})
    monkeypatch.setattr(hf, "MAX_FILES", 2)
    with pytest.raises(hf.Ceiling):
        hf.scan(tmp_path)


# ---------------------------------------------------------------- hachage encadré

def test_digest_is_framed_by_two_equal_lstat(tmp_path, monkeypatch):
    _make(tmp_path, {"memory.json": b'{"a": 1, "b": 2}'})
    entry = hf.scan(tmp_path).entries[0]
    done = hf.digest_entry(entry)
    assert done.size == 16 and done.entries == 2 and len(done.sha256) == 64
    real, calls = os.lstat, []

    def shifting(path, *args, **kwargs):
        info = real(path, *args, **kwargs)
        calls.append(1)
        if len(calls) < 2:
            return info
        return SimpleNamespace(st_mode=info.st_mode, st_ino=info.st_ino, st_size=info.st_size,
                               st_mtime_ns=info.st_mtime_ns + 5_000_000_000)

    monkeypatch.setattr(hf, "_lstat", shifting)
    with pytest.raises(hf.Changed):
        hf.digest_entry(entry)


# ---------------------------------------------------------------- C5 : lectures contrôlées par le descripteur

def _not_regular(real):
    def fake(descriptor):
        info = real(descriptor)
        return SimpleNamespace(st_mode=stat.S_IFIFO | 0o600, st_ino=info.st_ino, st_size=info.st_size,
                               st_mtime_ns=info.st_mtime_ns)
    return fake


def test_c5_reads_open_without_blocking_and_check_the_descriptor(tmp_path, monkeypatch):
    _make(tmp_path, {"memory.json": b'{"a": 1}', "config.json": b"{}", "google.json": b'{"client_source": "builtin"}'})
    flags = []
    real_open, real_fstat = os.open, os.fstat
    if not hasattr(os, "O_NONBLOCK"):
        monkeypatch.setattr(os, "O_NONBLOCK", 0x40000000, raising=False)   # Windows : drapeau fictif, retiré avant l'appel

    def spy(path, mode, *args, **kwargs):
        flags.append(mode)
        return real_open(path, mode & ~0x40000000 if os.name == "nt" else mode, *args, **kwargs)

    monkeypatch.setattr(os, "open", spy)
    entry = hf.scan(tmp_path).entries[0]
    hf.digest_entry(entry)
    hf.read_config(tmp_path)
    assert hf.google_state(tmp_path) == "copie"
    assert flags and all(mode & os.O_NONBLOCK for mode in flags), flags
    monkeypatch.setattr(os, "fstat", _not_regular(real_fstat))
    with pytest.raises(hf.Changed):
        hf.digest_entry(entry)
    with pytest.raises((ValueError, hf.Changed)):
        hf.read_config(tmp_path)
    assert hf.google_state(tmp_path) == "colle"   # dans le doute : jamais copié


def test_c5_google_word_is_decided_on_the_hashed_bytes(tmp_path, monkeypatch):
    _make(tmp_path, {"google.json": b'{"client_source": "builtin"}'})
    entry = hf.scan(tmp_path).entries[0]
    assert hf.digest_entry(entry).size == len(b'{"client_source": "builtin"}')
    (tmp_path / "google.json").write_bytes(b'{"client_source": "collee"}')   # le client collé prend la place
    info = os.lstat(entry.path)
    swapped = hf.Entry(entry.name, entry.path, info.st_size, info.st_mtime_ns, info.st_ino)
    with pytest.raises(hf.Changed):
        hf.digest_entry(swapped)


# ---------------------------------------------------------------- filtrage de la configuration

def test_filter_config_drops_and_forces():
    source = {"pair_key": "k-factice", "portal_token": "t-factice", "phone_backend": "termux", "deepseek_key": "sk-x",
              "champ_inconnu": {"a": [1, 2]}, "onboarding_done": "on"}
    data, forced = hf.filter_config(json.dumps(source).encode("utf-8"))
    out = json.loads(data)
    assert forced is True and "pair_key" not in out and "portal_token" not in out and out["phone_backend"] == "app"
    assert {k: v for k, v in out.items() if k != "phone_backend"} == {
        k: v for k, v in source.items() if k not in ("pair_key", "portal_token", "phone_backend")}
    _, forced_again = hf.filter_config(data)
    assert forced_again is False   # « déjà app »


@pytest.mark.parametrize("raw", [b"", b"{pas du json", b"[1, 2]", b"\xff\xfe", b"null"])
def test_filter_config_refuses_unreadable_json(raw):
    with pytest.raises(ValueError):
        hf.filter_config(raw)


# ---------------------------------------------------------------- empreinte du manifeste (règle du contrat)

def test_manifest_digest_matches_the_contract_vector():
    vector = CONTRACT["manifest"]
    shuffled = list(reversed(vector["files"]))
    assert hf.manifest_digest(shuffled) == vector["manifest_sha256"]
    assert hf.canonical_manifest(shuffled) == vector["canonical_json"]
