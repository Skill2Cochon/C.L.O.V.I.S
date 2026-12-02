"""Lecteur d'ELF64 en Python pur : alignement des segments PT_LOAD, NEEDED, SONAME.

Usage : python elf_align.py fichier.so [...]  -> code 1 si un fichier n'est pas ELF64 aarch64 ou a un alignement < 16384.
Ne fait que LIRE les fichiers (jamais d'exécution).
"""
import struct
import sys
from dataclasses import dataclass
from pathlib import Path

MIN_ALIGN = 16384
EM_AARCH64 = 183
PT_LOAD, PT_DYNAMIC = 1, 2
DT_NULL, DT_NEEDED, DT_STRTAB, DT_SONAME = 0, 1, 5, 14


class ElfError(Exception):
    pass


@dataclass(frozen=True)
class ElfInfo:
    machine: int
    max_align: int
    needed: tuple
    soname: object  # str ou None


def _cstr(data: bytes, offset: int) -> str:
    end = data.find(b"\0", offset)
    if offset < 0 or end < 0:
        raise ElfError("chaîne hors du fichier")
    return data[offset:end].decode("utf-8", "replace")


def _program_headers(data: bytes):
    if len(data) < 64 or data[:4] != b"\x7fELF":
        raise ElfError("pas un fichier ELF")
    if data[4] != 2 or data[5] != 1:
        raise ElfError("pas un ELF64 petit-boutiste")
    machine = struct.unpack_from("<H", data, 18)[0]
    phoff = struct.unpack_from("<Q", data, 32)[0]
    phentsize, phnum = struct.unpack_from("<HH", data, 54)
    if phnum == 0 or phentsize < 56 or phoff + phnum * phentsize > len(data):
        raise ElfError("table des segments absente ou hors du fichier")
    headers = []
    for i in range(phnum):
        p_type, _flags, p_offset, p_vaddr, _pa, p_filesz, _memsz, p_align = struct.unpack_from(
            "<IIQQQQQQ", data, phoff + i * phentsize)
        headers.append((p_type, p_offset, p_vaddr, p_filesz, p_align))
    return machine, headers


def _vaddr_to_offset(loads, vaddr: int) -> int:
    for _t, offset, seg_vaddr, filesz, _a in loads:
        if seg_vaddr <= vaddr < seg_vaddr + filesz:
            return offset + vaddr - seg_vaddr
    raise ElfError("adresse hors des segments chargés")


def _dynamic_strings(data: bytes, headers):
    loads = [h for h in headers if h[0] == PT_LOAD]
    dyn = [h for h in headers if h[0] == PT_DYNAMIC]
    if not dyn:
        return (), None
    _t, offset, _v, size, _a = dyn[0]
    if offset + size > len(data):
        raise ElfError("section dynamique hors du fichier")
    entries = []
    for pos in range(offset, offset + size - 15, 16):
        tag, val = struct.unpack_from("<qQ", data, pos)
        if tag == DT_NULL:
            break
        entries.append((tag, val))
    strtab = [v for t, v in entries if t == DT_STRTAB]
    if not strtab:
        return (), None
    base = _vaddr_to_offset(loads, strtab[0])
    needed = tuple(_cstr(data, base + v) for t, v in entries if t == DT_NEEDED)
    sonames = [_cstr(data, base + v) for t, v in entries if t == DT_SONAME]
    return needed, (sonames[0] if sonames else None)


def read_elf(path) -> ElfInfo:
    data = Path(path).read_bytes()
    machine, headers = _program_headers(data)
    aligns = [h[4] for h in headers if h[0] == PT_LOAD]
    if not aligns:
        raise ElfError("aucun segment PT_LOAD")
    needed, soname = _dynamic_strings(data, headers)
    return ElfInfo(machine=machine, max_align=max(aligns), needed=needed, soname=soname)


def problem_of(path):
    """Texte du problème, ou None si le fichier est un ELF64 aarch64 aligné sur 16 Ko."""
    try:
        info = read_elf(path)
    except (ElfError, OSError, struct.error) as err:
        return f"illisible ({err})"
    if info.machine != EM_AARCH64:
        return f"architecture {info.machine}, pas aarch64"
    if info.max_align < MIN_ALIGN:
        return f"alignement {info.max_align} < {MIN_ALIGN}"
    return None


def main(argv) -> int:
    if not argv:
        print("usage : elf_align.py fichier.so [...]", file=sys.stderr)
        return 2
    failed = 0
    for name in argv:
        problem = problem_of(name)
        if problem:
            failed += 1
            print(f"ERREUR {name} : {problem}", file=sys.stderr)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
