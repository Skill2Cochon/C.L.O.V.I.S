"""1.73 (notes internes, D4, R12) : adoption de la clé d'appairage déposée par l'application.

Mode `app` seulement : le processus principal de l'application écrit `pair.pending.json` (`{"pair_key": "<43 car.>"}`
suivi d'un saut de ligne) dans le dossier de données ; `adopt` le contrôle, remplace `pair_key` de `config.json` (les autres
champs restent) puis efface le fichier. Jamais la valeur au journal : seulement des mots fixes.
"""
from __future__ import annotations

import json
import logging
import os
import re
import stat as stat_module
from pathlib import Path
from typing import Callable

FILE_NAME = "pair.pending.json"
MAX_BYTES = 512
KEY_PATTERN = re.compile(r"[A-Za-z0-9_-]{43}")
ADOPTED, ALREADY, ABSENT, REFUSED = "adoptée", "déjà là", "absente", "refusée"

log = logging.getLogger(__name__)


class _Refused(Exception):
    """Fichier à refuser ; le message est un mot fixe (jamais une valeur)."""


def _read_key(path: Path, fstat, uid, posix: bool) -> str | None:
    """Clé du fichier, `None` s'il n'existe pas, `_Refused` s'il est douteux. Jamais de lien, jamais de tube."""
    try:
        before = os.lstat(path)
    except FileNotFoundError:
        return None
    except OSError:
        raise _Refused("illisible")
    if not stat_module.S_ISREG(before.st_mode):   # lien, dossier, tube : refus avant toute ouverture
        raise _Refused("pas un fichier ordinaire")
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_BINARY", 0)
    try:
        fd = os.open(path, flags)
    except FileNotFoundError:
        return None
    except OSError:
        raise _Refused("illisible")
    with os.fdopen(fd, "rb") as handle:
        info = fstat(handle.fileno())
        if not stat_module.S_ISREG(info.st_mode):
            raise _Refused("pas un fichier ordinaire")
        if posix and (info.st_uid != uid() or info.st_mode & 0o077):
            raise _Refused("propriétaire ou droits")
        if info.st_size > MAX_BYTES:
            raise _Refused("trop gros")
        data = handle.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise _Refused("trop gros")
    try:
        payload = json.loads(data.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        raise _Refused("mal formé")
    value = payload.get("pair_key") if isinstance(payload, dict) and list(payload) == ["pair_key"] else None
    if not isinstance(value, str) or not KEY_PATTERN.fullmatch(value):
        raise _Refused("mal formé")
    return value


def _remove(path: Path) -> None:
    try:
        os.unlink(path)
    except OSError:
        pass


def _remove_if_still(path: Path, value: str, fstat, uid, posix: bool) -> None:
    """Efface seulement si le fichier porte encore la valeur adoptée (un dépôt plus récent attend son tour)."""
    try:
        if _read_key(path, fstat, uid, posix) == value:
            _remove(path)
    except _Refused:
        pass


def adopt(directory: Path, load: Callable[[], dict], save: Callable[[dict], object], *, fstat=os.fstat,
          uid: Callable[[], int] | None = None, posix: bool | None = None) -> str:
    """`adoptée`, `déjà là`, `absente` ou `refusée`. `fstat`, `uid` et `posix` : injection pour les tests."""
    posix = (os.name != "nt") if posix is None else posix
    uid = uid or getattr(os, "getuid", lambda: -1)
    path = Path(directory) / FILE_NAME
    try:
        value = _read_key(path, fstat, uid, posix)
    except _Refused as refusal:
        _remove(path)
        log.warning("clé d'appairage : fichier en attente refusé (%s) ; la clé actuelle reste", refusal)
        return REFUSED
    if value is None:
        return ABSENT
    config = load()
    if config.get("pair_key") == value:
        _remove_if_still(path, value, fstat, uid, posix)
        log.info("clé d'appairage : déjà en place")
        return ALREADY
    try:
        save({**config, "pair_key": value})
    except OSError as error:
        log.warning("clé d'appairage : écriture impossible (%s) ; fichier et clé actuelle gardés", type(error).__name__)
        return REFUSED
    _remove_if_still(path, value, fstat, uid, posix)
    log.info("clé d'appairage : adoptée")
    return ADOPTED
