"""Découpe le Python 3.14.10 d'Android pour l'APK Jarvis (1.69).

Sorties dans <sortie> :
  py/runtime.zip      lib/python3.14/** (bibliothèque standard élaguée) + app/jarvis/** (serveur), reproductible
  py/MANIFEST.sha256  "<sha256>  <chemin>" par fichier de l'archive, trié
  py/STAMP            "<jarvis/VERSION>-<8 hex du SHA-256 du manifeste>"
  lib/arm64-v8a/*.so  libpython3.14.so + bibliothèques demandées (NEEDED) par les extensions gardées

Le paquet est une donnée non fiable : il est LU, jamais exécuté. Usage :
  python decoupe_stdlib.py <prefix> <dossier jarvis> <sortie> <archive .tar.gz>
"""
import hashlib
import shutil
import sys
import tarfile
import zipfile
from pathlib import Path, PurePosixPath

sys.path.insert(0, str(Path(__file__).resolve().parent))
import elf_align  # noqa: E402

TARBALL_SHA256 = "423c80b957330cf0ebb92b9b20f2294c292144a441bdb0ceb8c69d14928e569b"
STDLIB_DIR = "lib/python3.14"
MAIN_LIB = "libpython3.14.so"
# Bibliothèques fournies par Android : jamais embarquées.
SYSTEM_LIBS = frozenset({"libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so", "libandroid.so"})
EXCLUDED_DIRS = frozenset({"test", "idlelib", "tkinter", "turtledemo", "ensurepip", "venv", "pydoc_data",
                           "site-packages", "__pycache__"})
EXCLUDED_DYNLOAD_PREFIXES = ("_test", "_ctypes_test", "_xxtestfuzz", "xxlimited", "xxsubtype")
# Modules que le serveur n'importe jamais : sans eux, plus de mpdecimal, libffi, bzip2, xz, zstd, SQLite ni expat dans l'APK.
EXCLUDED_DYNLOAD = frozenset({"_decimal", "_ctypes", "_bz2", "_lzma", "_zstd", "_sqlite3", "pyexpat", "_elementtree"})
ZIP_DATE = (1980, 1, 1, 0, 0, 0)
ZIP_MODE = 0o644 << 16


class PackageError(Exception):
    pass


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def check_rel_path(rel: str) -> str:
    parts = rel.split("/")
    bad = (not rel or rel.startswith("/") or "\\" in rel or ":" in parts[0]
           or any(p in ("", ".", "..") for p in parts))
    if bad:
        raise PackageError(f"chemin refusé : {rel!r}")
    return rel


def verify_tarball_sha(tarball: Path, expected: str) -> None:
    if not tarball.is_file():
        raise PackageError(f"archive du paquet introuvable : {tarball}")
    actual = sha256_file(tarball)
    if actual != expected:
        raise PackageError(f"SHA-256 de l'archive {actual} différent de {expected}")


def list_files(root: Path) -> list:
    """Chemins relatifs (/) de tous les fichiers sous root, triés. Refuse tout lien symbolique."""
    found = []
    stack = [root]
    while stack:
        folder = stack.pop()
        for entry in folder.iterdir():
            if entry.is_symlink():
                raise PackageError(f"lien symbolique refusé : {entry}")
            if entry.is_dir():
                stack.append(entry)
            else:
                found.append(check_rel_path(entry.relative_to(root).as_posix()))
    return sorted(found)


def is_excluded_stdlib(rel: str) -> bool:
    """rel est relatif à lib/python3.14."""
    parts = rel.split("/")
    if any(p in EXCLUDED_DIRS or p.startswith("config-3.14-") for p in parts[:-1]):
        return True
    name = parts[-1]
    if name.endswith((".pyc", ".pyo")):
        return True
    if parts[0] != "lib-dynload" or len(parts) != 2:
        return False
    return name.startswith(EXCLUDED_DYNLOAD_PREFIXES) or name.split(".", 1)[0] in EXCLUDED_DYNLOAD


def stdlib_entries(prefix: Path) -> dict:
    root = prefix / STDLIB_DIR
    return {f"{STDLIB_DIR}/{rel}": root / rel for rel in list_files(root) if not is_excluded_stdlib(rel)}


def server_entries(jarvis: Path) -> dict:
    entries = {}
    for rel in list_files(jarvis):
        parts = rel.split("/")
        if "__pycache__" in parts or rel.endswith((".pyc", ".pyo")):
            continue
        if parts[-1].startswith("guichet") or rel.startswith("ui/src/"):
            continue
        entries[f"app/jarvis/{rel}"] = jarvis / rel
    return entries


def needed_libraries(prefix: Path, extension_paths) -> list:
    """Fermeture des NEEDED (libpython3.14.so + extensions gardées) parmi les .so de prefix/lib. Les bibliothèques du système sont ignorées."""
    libdir = prefix / "lib"
    keep, todo = set(), [libdir / MAIN_LIB]
    todo.extend(extension_paths)
    seen = set()
    while todo:
        path = todo.pop()
        if path in seen:
            continue
        seen.add(path)
        for need in elf_align.read_elf(path).needed:
            if need in SYSTEM_LIBS:
                continue
            candidate = libdir / need
            if not candidate.is_file() or candidate.is_symlink():
                raise PackageError(f"{path.name} dépend de {need}, absente du paquet et pas une bibliothèque du système connue")
            keep.add(need)
            todo.append(candidate)
    keep.add(MAIN_LIB)
    return sorted(keep)


def _tar_index(tarball: Path) -> dict:
    index = {}
    with tarfile.open(tarball, "r:gz") as tar:
        for member in tar:
            name = member.name[2:] if member.name.startswith("./") else member.name
            if not name.startswith("prefix/") or not member.isreg():
                continue
            digest = hashlib.sha256()
            handle = tar.extractfile(member)
            for block in iter(lambda: handle.read(1 << 20), b""):
                digest.update(block)
            index[name[len("prefix/"):]] = (member.size, digest.hexdigest())
    return index


def verify_tree_matches_tarball(tarball: Path, prefix: Path, files: dict) -> None:
    """files : chemin relatif à prefix -> fichier extrait. Taille et SHA-256 doivent égaler le membre du tar."""
    index = _tar_index(tarball)
    for rel, path in sorted(files.items()):
        if rel not in index:
            raise PackageError(f"{rel} n'est pas dans l'archive du paquet")
        size, digest = index[rel]
        if path.stat().st_size != size or sha256_file(path) != digest:
            raise PackageError(f"{rel} diffère du membre de l'archive (arbre extrait modifié ?)")


def write_zip(entries: dict, out_zip: Path) -> dict:
    """Écrit l'archive (ordre trié, dates et droits figés). Rend chemin -> SHA-256 des octets écrits."""
    digests = {}
    with zipfile.ZipFile(out_zip, "w") as archive:
        for name in sorted(entries):
            check_rel_path(name)
            data = entries[name].read_bytes()
            info = zipfile.ZipInfo(name, ZIP_DATE)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3
            info.external_attr = ZIP_MODE
            archive.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
            digests[name] = sha256_bytes(data)
    return digests


def manifest_bytes(digests: dict) -> bytes:
    return "".join(f"{digests[name]}  {name}\n" for name in sorted(digests)).encode("utf-8")


def stamp_text(version: str, manifest: bytes) -> str:
    return f"{version}-{sha256_bytes(manifest)[:8]}\n"


def build(prefix: Path, jarvis: Path, out: Path, tarball: Path) -> dict:
    prefix, jarvis, out, tarball = Path(prefix), Path(jarvis), Path(out), Path(tarball)
    verify_tarball_sha(tarball, TARBALL_SHA256)
    version_file = jarvis / "VERSION"
    if not version_file.is_file():
        raise PackageError("jarvis/VERSION manque")
    version = version_file.read_text(encoding="utf-8").strip()
    stdlib = stdlib_entries(prefix)
    extensions = [path for name, path in stdlib.items() if name.startswith(f"{STDLIB_DIR}/lib-dynload/") and name.endswith(".so")]
    libs = needed_libraries(prefix, extensions)
    lib_sources = {f"lib/{name}": prefix / "lib" / name for name in libs}
    verify_tree_matches_tarball(tarball, prefix, {**{name: path for name, path in stdlib.items()}, **lib_sources})
    for path in extensions + list(lib_sources.values()):
        problem = elf_align.problem_of(path)
        if problem:
            raise PackageError(f"{path.name} : {problem}")
    entries = {**stdlib, **server_entries(jarvis)}
    if "app/jarvis/__main__.py" not in entries:
        raise PackageError("jarvis/__main__.py manque")
    if out.exists():
        shutil.rmtree(out)
    (out / "py").mkdir(parents=True)
    (out / "lib" / "arm64-v8a").mkdir(parents=True)
    digests = write_zip(entries, out / "py" / "runtime.zip")
    manifest = manifest_bytes(digests)
    (out / "py" / "MANIFEST.sha256").write_bytes(manifest)
    stamp = stamp_text(version, manifest)
    (out / "py" / "STAMP").write_bytes(stamp.encode("utf-8"))
    for name, source in sorted(lib_sources.items()):
        shutil.copyfile(source, out / "lib" / "arm64-v8a" / PurePosixPath(name).name)
    return {"files": len(digests), "zip_bytes": (out / "py" / "runtime.zip").stat().st_size, "libs": libs,
            "stamp": stamp.strip(), "extensions": len(extensions)}


def main(argv) -> int:
    if len(argv) != 4:
        print("usage : decoupe_stdlib.py <prefix> <dossier jarvis> <sortie> <archive .tar.gz>", file=sys.stderr)
        return 2
    try:
        result = build(Path(argv[0]), Path(argv[1]), Path(argv[2]), Path(argv[3]))
    except (PackageError, elf_align.ElfError, OSError) as err:
        print(f"ERREUR décоupe Python : {err}", file=sys.stderr)
        return 1
    print(f"runtime.zip : {result['files']} fichiers, {result['zip_bytes']} octets, {result['extensions']} extensions ; "
          f"libs : {' '.join(result['libs'])} ; STAMP {result['stamp']}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
