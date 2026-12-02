"""1.69 : le Python 3.14.10 d'Android entre dans l'APK (lecteur d'ELF, découpe de la bibliothèque standard, garde du build).

Le paquet (android/libs/python-3.14.10-android/) est une donnée NON FIABLE : ces tests ne l'exécutent jamais, ils le lisent.
"""
import ast
import hashlib
import importlib.util
import io
import re
import struct
import tarfile
import zipfile
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / "tools" / "python-embarque"
PKG = ROOT / "android" / "libs" / "python-3.14.10-android"
TARBALL = PKG / "python-3.14.10-aarch64-linux-android.tar.gz"
PREFIX = PKG / "extrait" / "prefix"
STDLIB = PREFIX / "lib" / "python3.14"
TARBALL_SHA = "423c80b957330cf0ebb92b9b20f2294c292144a441bdb0ceb8c69d14928e569b"

needs_package = pytest.mark.skipif(not (TARBALL.is_file() and PREFIX.is_dir()), reason="paquet Python Android absent")


def load(name):
    spec = importlib.util.spec_from_file_location(name, TOOLS / (name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


@pytest.fixture(scope="module")
def elf():
    return load("elf_align")


@pytest.fixture(scope="module")
def cut():
    import sys
    sys.path.insert(0, str(TOOLS))  # decoupe_stdlib importe elf_align
    try:
        return load("decoupe_stdlib")
    finally:
        sys.path.remove(str(TOOLS))


def fake_elf(align=16384, machine=183, klass=2, with_load=True):
    """ELF64 minimal : en-tête + une seule entrée de programme PT_LOAD."""
    ident = b"\x7fELF" + bytes([klass, 1, 1, 0]) + bytes(8)
    header = ident + struct.pack("<HHIQQQIHHHHHH", 3, machine, 1, 0, 64, 0, 0, 64, 56, 1 if with_load else 0, 64, 0, 0)
    phdr = struct.pack("<IIQQQQQQ", 1, 5, 0, 0, 0, 0, 0, align) if with_load else b""
    return header + phdr


# ---------- elf_align ----------

def test_elf_reader_on_synthetic_file(elf, tmp_path):
    path = tmp_path / "a.so"
    path.write_bytes(fake_elf(16384))
    info = elf.read_elf(path)
    assert info.max_align == 16384 and info.machine == 183 and info.needed == () and info.soname is None


def test_elf_cli_accepts_16k_and_refuses_4k(elf, tmp_path):
    good, bad = tmp_path / "good.so", tmp_path / "bad.so"
    good.write_bytes(fake_elf(16384))
    bad.write_bytes(fake_elf(4096))
    assert elf.main([str(good)]) == 0
    assert elf.main([str(good), str(bad)]) != 0


def test_elf_cli_refuses_other_arch_class_and_non_elf(elf, tmp_path):
    cases = {"x86.so": fake_elf(machine=62), "elf32.so": fake_elf(klass=1), "text.so": b"pas un elf" * 10,
             "vide.so": b"", "nuls.so": fake_elf(with_load=False)}
    for name, data in cases.items():
        path = tmp_path / name
        path.write_bytes(data)
        assert elf.main([str(path)]) != 0, name
    assert elf.main([str(tmp_path / "absent.so")]) != 0
    assert elf.main([]) != 0


@needs_package
def test_elf_reader_on_real_files(elf):
    lib = PREFIX / "lib"
    py = elf.read_elf(lib / "libpython3.14.so")
    assert py.max_align >= 16384 and py.soname == "libpython3.14.so" and "libc.so" in py.needed
    assert "libcrypto_python.so" in elf.read_elf(lib / "libssl_python.so").needed
    ssl = elf.read_elf(next((STDLIB / "lib-dynload").glob("_ssl.*.so")))
    assert {"libssl_python.so", "libcrypto_python.so"} <= set(ssl.needed)
    assert elf.main([str(lib / "libpython3.14.so"), str(lib / "libcrypto_python.so")]) == 0


@needs_package
def test_every_package_so_is_aligned_16k_aarch64(elf):
    files = sorted(PREFIX.rglob("*.so"))
    assert len(files) > 60
    assert elf.main([str(f) for f in files]) == 0


# ---------- decoupe_stdlib : gardes ----------

def test_path_checker_refuses_unsafe_names(cut):
    for bad in ("", "/etc/passwd", "a/../b", "..", "C:/x", "a\\b", "a//b", "./a"):
        with pytest.raises(cut.PackageError):
            cut.check_rel_path(bad)
    assert cut.check_rel_path("lib/python3.14/os.py") == "lib/python3.14/os.py"


# Modules natifs retirés : le serveur ne les importe jamais (mpdecimal, libffi, bzip2, xz, zstd, SQLite, expat).
UNUSED_NATIVE = ("_decimal", "_ctypes", "_bz2", "_lzma", "_zstd", "_sqlite3", "pyexpat", "_elementtree")


def test_exclusion_rules(cut):
    ex = cut.is_excluded_stdlib
    for rel in ("test/support/x.py", "idlelib/a.py", "tkinter/__init__.py", "turtledemo/a.py", "ensurepip/a.py", "venv/a.py",
                "pydoc_data/topics.py", "site-packages/README.txt", "json/__pycache__/a.cpython-314.pyc", "config-3.14-aarch64-linux-android/Makefile",
                "os.pyc", "a/b.pyo", "lib-dynload/_testcapi.cpython-314-aarch64-linux-android.so",
                "lib-dynload/_ctypes_test.cpython-314-aarch64-linux-android.so", "lib-dynload/xxlimited.cpython-314-aarch64-linux-android.so",
                "lib-dynload/xxlimited_35.cpython-314-aarch64-linux-android.so", "lib-dynload/_xxtestfuzz.cpython-314-aarch64-linux-android.so",
                "lib-dynload/xxsubtype.cpython-314-aarch64-linux-android.so",
                *(f"lib-dynload/{m}.cpython-314-aarch64-linux-android.so" for m in UNUSED_NATIVE)):
        assert ex(rel), rel
    for rel in ("os.py", "encodings/utf_8.py", "json/__init__.py", "lib-dynload/_ssl.cpython-314-aarch64-linux-android.so",
                "lib-dynload/_codecs_jp.cpython-314-aarch64-linux-android.so", "unittest/case.py", "LICENSE.txt"):
        assert not ex(rel), rel


def test_server_exclusions(cut, tmp_path):
    for rel in ("__init__.py", "guichet_client.py", "__pycache__/a.pyc", "VERSION", "ui/index.html", "ui/src/page.html",
                "ui/src/js/a.js", "ui/guichet.js", "a.pyc"):
        path = tmp_path / "jarvis" / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b"x")
    names = set(cut.server_entries(tmp_path / "jarvis"))
    assert names == {"app/jarvis/__init__.py", "app/jarvis/VERSION", "app/jarvis/ui/index.html"}


def test_tree_check_detects_mismatch_with_the_tarball(cut, tmp_path):
    data = b"contenu"
    tar_path = tmp_path / "p.tar.gz"
    with tarfile.open(tar_path, "w:gz") as tar:
        info = tarfile.TarInfo("./prefix/lib/a.txt")
        info.size = len(data)
        tar.addfile(info, io.BytesIO(data))
    prefix = tmp_path / "prefix"
    (prefix / "lib").mkdir(parents=True)
    (prefix / "lib" / "a.txt").write_bytes(data)
    cut.verify_tree_matches_tarball(tar_path, prefix, {"lib/a.txt": prefix / "lib" / "a.txt"})
    (prefix / "lib" / "a.txt").write_bytes(b"contenu modifie")
    with pytest.raises(cut.PackageError):
        cut.verify_tree_matches_tarball(tar_path, prefix, {"lib/a.txt": prefix / "lib" / "a.txt"})
    (prefix / "lib" / "a.txt").write_bytes(b"contenu")
    with pytest.raises(cut.PackageError):  # fichier absent de l'archive
        cut.verify_tree_matches_tarball(tar_path, prefix, {"lib/b.txt": prefix / "lib" / "a.txt"})


def test_tarball_hash_is_checked(cut, tmp_path):
    other = tmp_path / "autre.tar.gz"
    other.write_bytes(b"pas le bon paquet")
    with pytest.raises(cut.PackageError):
        cut.verify_tarball_sha(other, cut.TARBALL_SHA256)
    assert cut.TARBALL_SHA256 == TARBALL_SHA


def test_symlink_is_refused(cut, tmp_path):
    root = tmp_path / "p"
    root.mkdir()
    (root / "ok.py").write_bytes(b"x")
    try:
        (root / "lien.py").symlink_to(tmp_path / "dehors.py")
    except (OSError, NotImplementedError):
        pytest.skip("liens symboliques non permis ici")
    with pytest.raises(cut.PackageError):
        cut.list_files(root)


# ---------- decoupe_stdlib : construction réelle ----------

@pytest.fixture(scope="module")
def built(cut, tmp_path_factory):
    if not (TARBALL.is_file() and PREFIX.is_dir()):
        pytest.skip("paquet Python Android absent")
    out1 = tmp_path_factory.mktemp("sortie1")
    out2 = tmp_path_factory.mktemp("sortie2")
    res = cut.build(PREFIX, ROOT / "jarvis", out1, TARBALL)
    cut.build(PREFIX, ROOT / "jarvis", out2, TARBALL)
    return out1, out2, res


def names_of(out):
    with zipfile.ZipFile(out / "py" / "runtime.zip") as z:
        return z.namelist()


def test_archive_content_and_exclusions(built):
    out, _, _ = built
    names = names_of(out)
    assert names == sorted(names)
    must = ["lib/python3.14/os.py", "lib/python3.14/encodings/__init__.py", "lib/python3.14/encodings/utf_8.py",
            "app/jarvis/__main__.py", "app/jarvis/VERSION", "app/jarvis/ui/index.html"]
    for name in must + [f"lib/python3.14/lib-dynload/{m}.cpython-314-aarch64-linux-android.so"
                        for m in ("_ssl", "_socket", "_hashlib", "select", "zlib", "_json", "_struct", "binascii", "math", "unicodedata",
                                  "_random", "_bisect", "_heapq", "_queue", "_posixsubprocess", "_zoneinfo", "_codecs_jp")]:
        assert name in names, name
    for name in names:
        assert not name.startswith("/") and ".." not in name.split("/") and "\\" not in name, name
        assert not name.endswith((".pyc", ".pyo")) and "__pycache__" not in name, name
        assert "ui/src" not in name and "guichet" not in name, name
        assert not name.startswith(("lib/python3.14/test/", "lib/python3.14/idlelib/", "lib/python3.14/tkinter/",
                                    "lib/python3.14/turtledemo/", "lib/python3.14/ensurepip/", "lib/python3.14/venv/",
                                    "lib/python3.14/pydoc_data/", "lib/python3.14/site-packages/", "lib/python3.14/config-3.14-")), name
        assert re.match(r"^(lib/python3\.14|app/jarvis)/", name), name
        base = name.rsplit("/", 1)[-1]
        assert base.split(".", 1)[0] not in UNUSED_NATIVE or not base.endswith(".so"), name
        assert not base.startswith(("_test", "_ctypes_test", "_xxtestfuzz", "xxlimited", "xxsubtype")), name


def test_dates_and_permissions_are_frozen(built):
    out, _, _ = built
    with zipfile.ZipFile(out / "py" / "runtime.zip") as z:
        assert z.testzip() is None
        assert {i.date_time for i in z.infolist()} == {(1980, 1, 1, 0, 0, 0)}


def test_manifest_matches_real_archive(built):
    out, _, _ = built
    raw = (out / "py" / "MANIFEST.sha256").read_bytes()
    assert b"\r" not in raw and raw.endswith(b"\n")
    lines = raw.decode("utf-8").split("\n")[:-1]
    assert lines == sorted(lines, key=lambda l: l.split("  ", 1)[1])
    with zipfile.ZipFile(out / "py" / "runtime.zip") as z:
        real = {n: hashlib.sha256(z.read(n)).hexdigest() for n in z.namelist()}
    parsed = {}
    for line in lines:
        assert re.fullmatch(r"[0-9a-f]{64}  \S.*", line), line
        digest, path = line.split("  ", 1)
        parsed[path] = digest
    assert parsed == real and len(lines) == len(real)


def test_stamp_format(built):
    out, _, _ = built
    version = (ROOT / "jarvis" / "VERSION").read_text(encoding="utf-8").strip()
    manifest_hash = hashlib.sha256((out / "py" / "MANIFEST.sha256").read_bytes()).hexdigest()[:8]
    assert (out / "py" / "STAMP").read_bytes() == f"{version}-{manifest_hash}\n".encode()


def test_build_is_reproducible(built):
    out1, out2, _ = built
    for rel in ("py/runtime.zip", "py/MANIFEST.sha256", "py/STAMP"):
        assert (out1 / rel).read_bytes() == (out2 / rel).read_bytes(), rel
    libs1 = sorted(p.name for p in (out1 / "lib" / "arm64-v8a").iterdir())
    assert libs1 == sorted(p.name for p in (out2 / "lib" / "arm64-v8a").iterdir())


def test_native_libraries_follow_the_needed_entries(built, elf):
    out, _, _ = built
    libs = sorted(p.name for p in (out / "lib" / "arm64-v8a").iterdir())
    assert libs == ["libcrypto_python.so", "libpython3.14.so", "libssl_python.so"]
    assert elf.main([str(out / "lib" / "arm64-v8a" / n) for n in libs]) == 0
    # chaque dépendance des extensions gardées est soit livrée, soit une bibliothèque du système
    system = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so"}
    with zipfile.ZipFile(out / "py" / "runtime.zip") as z:
        for name in z.namelist():
            if name.endswith(".so"):
                tmp = out / "check.so"
                tmp.write_bytes(z.read(name))
                for need in elf.read_elf(tmp).needed:
                    assert need in libs or need in system, (name, need)
    for n in libs:
        for need in elf.read_elf(out / "lib" / "arm64-v8a" / n).needed:
            assert need in libs or need in system, (n, need)


def test_extensions_are_aligned_16k_in_the_archive(built, elf):
    out, _, _ = built
    with zipfile.ZipFile(out / "py" / "runtime.zip") as z:
        so = [n for n in z.namelist() if n.endswith(".so")]
        assert len(so) > 40
        for name in so:
            tmp = out / "ext.so"
            tmp.write_bytes(z.read(name))
            assert elf.read_elf(tmp).max_align >= 16384, name


# Modules de jarvis/*.py introuvables en fichier : intégrés à libpython3.14.so (liste de config.c du paquet, vérifiée plus bas).
BUILTIN = {"errno", "faulthandler", "itertools", "sys", "time"}


def test_every_import_of_the_server_is_in_the_archive(built):
    out, _, _ = built
    names = set(names_of(out))
    found = set()
    for path in sorted((ROOT / "jarvis").glob("*.py")):
        for node in ast.walk(ast.parse(path.read_text(encoding="utf-8"))):
            if isinstance(node, ast.Import):
                found.update(alias.name for alias in node.names)
            elif isinstance(node, ast.ImportFrom) and node.level == 0 and node.module:
                found.add(node.module)
    assert found
    unresolved = set()
    for mod in sorted(found):
        parts = mod.split(".")
        base = "lib/python3.14/" + "/".join(parts)
        if base + ".py" in names or base + "/__init__.py" in names:
            continue
        if len(parts) == 1 and any(n.startswith(f"lib/python3.14/lib-dynload/{mod}.cpython-314-") for n in names):
            continue
        if mod == "collections.abc":  # 3.14 : collections/__init__.py l'enregistre dans sys.modules
            assert "lib/python3.14/collections/__init__.py" in names
            continue
        unresolved.add(mod)
    assert unresolved <= BUILTIN, unresolved - BUILTIN


@needs_package
def test_builtin_list_is_proved_by_the_package_inittab():
    config_c = (STDLIB / "config-3.14-aarch64-linux-android" / "config.c").read_text(encoding="utf-8", errors="replace")
    inittab = set(re.findall(r'\{"(\w+)",\s*(?:PyInit_\w+|PyMarshal_Init|_PyWarnings_Init|NULL)\}', config_c))
    assert BUILTIN <= inittab, BUILTIN - inittab
    lib = (PREFIX / "lib" / "libpython3.14.so").read_bytes()
    for name in BUILTIN - {"sys"}:
        assert b"PyInit_" + name.encode() in lib, name  # sys n'a pas de PyInit : il est dans l'inittab avec NULL


def test_build_result_reports_sizes(built):
    out, _, res = built
    assert res["files"] == len(names_of(out))
    assert res["zip_bytes"] == (out / "py" / "runtime.zip").stat().st_size
    assert res["libs"] == ["libcrypto_python.so", "libpython3.14.so", "libssl_python.so"]
    assert res["stamp"] == (out / "py" / "STAMP").read_text().strip()


def test_build_script_wires_the_step_and_guards():
    script = (ROOT / "android" / "build.sh").read_text(encoding="utf-8")
    for needle in ("decoupe_stdlib.py", "elf_align.py", "lib/arm64-v8a/libpython3.14.so", "assets/py/runtime.zip",
                   "assets/py/MANIFEST.sha256", "assets/py/STAMP"):
        assert needle in script, needle
    assert b"\r" not in script.encode("utf-8")
