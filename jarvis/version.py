"""Numéro de version unique de Jarvis (30/11/2026) : application, serveur et page portent le même.

Source : le fichier `jarvis/VERSION` (une ligne « majeur.mineur »), lu par ce module et par `android/build.sh`.
Pur : seule lecture du fichier, une fois, à l'import.
"""
from __future__ import annotations

import re
from pathlib import Path

VERSION_FILE = Path(__file__).with_name("VERSION")
_FORM = re.compile(r"^([0-9]+)\.([0-9]+)$")
CODE_PER_MAJOR = 1000   # 1.65 -> 65 ; 2.0 -> 1000 : toujours croissant


def parse(text: str) -> tuple[int, int]:
    """(majeur, mineur) d'un numéro « 1.65 » ; ValueError si la forme est mauvaise."""
    found = _FORM.match(text.strip()) if isinstance(text, str) else None
    if not found or int(found.group(2)) >= CODE_PER_MAJOR or int(found.group(1)) < 1:
        raise ValueError("numéro de version mal formé : " + repr(text))
    return int(found.group(1)), int(found.group(2))


def version_code(version: str) -> int:
    """versionCode Android : (majeur - 1) * 1000 + mineur."""
    major, minor = parse(version)
    return (major - 1) * CODE_PER_MAJOR + minor


def read(path: Path = VERSION_FILE) -> str:
    text = path.read_text(encoding="utf-8").strip()
    parse(text)
    return text


VERSION = read()
