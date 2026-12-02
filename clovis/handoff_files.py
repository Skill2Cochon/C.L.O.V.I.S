"""Passation des données (cahier notes internes § 1, § 2, § 4.4) : inventaire, liste blanche, filtrage.

Fonctions pures : elles lisent le dossier de données (jamais d'écriture) et rendent des noms, des tailles et des
empreintes. Liste blanche, jamais une liste noire : tout nom inconnu est ignoré et compté, jamais nommé.
"""
import hashlib
import json
import os
import re
import stat
from dataclasses import dataclass, replace
from pathlib import Path

MAX_FILES = 5000
MAX_TOTAL = 512 * 1024 * 1024
BLOCK = 1024 * 1024
COUNT_MAX = 4 * 1024 * 1024   # au-delà, le nombre d'entrées n'est pas relevé
CONFIG_NAME = "config.json"
DROPPED_KEYS = ("pair_key", "portal_token")   # § 2 : clés de Termux, jamais copiées

# Premier niveau copié (§ 1). `google.json` et le couple `notif_ledger.*` ont une règle propre (voir `scan`).
TOP_FILES = (
    "config.json", "memory.json", "people.json", "style.json", "notes.json", "reminders.json", "routines.json",
    "routines-events.json", "routines.json.bad", "self.json", "intro.json", "listen-notes.json",
    "listen-notes.json.bad", "access.json", "copilot.json", "notif_ledger.json", "notif_ledger.salt", "google.json",
    "pc_link_etat.json",
)
_LEDGER = ("notif_ledger.json", "notif_ledger.salt")
# chiffres ASCII seulement (comme côté Java) : le motif « backslash-d » accepterait tout chiffre Unicode
_JOURNAL = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}\.jsonl")
_MP3 = re.compile(r"topo-[0-9]{4}-[0-9]{2}-[0-9]{2}\.mp3")

# Classement de chaque nom de fichier ou suffixe que le code de `clovis/` écrit (test d'inventaire, AST).
_COPIED = frozenset(TOP_FILES) | {"journal", "topo", "state.json", ".bad", "-events.json", "%Y-%m-%d.jsonl", "topo-{}.mp3"}
_EXCLUDED = frozenset({
    "bridge.json", "bridge.pending.json", "pair.pending.json", "key_health.json", "server.log", "crash.log",
    "topo-auto-jour.json",   # compteur du jour du topo autonome : repart de zéro, rien à copier
    "topo-auto-cout.json", "topo-auto-etat.json", "auto", "topo-{}.{}",   # 19.4 : compteurs et travail du topo autonome
    "no-autostart", "uploads", "tmp", ".tmp", ".illisible-", ".pc_link-", ".access.%s.tmp", ".clovis",
    "ui", "index.html", "lu.pdf",   # page livrée avec le code ; PDF d'un dossier temporaire de lecture : hors données
    ".bridge.%s.tmp", "topo-{}.part",   # temporaires du pont et de topo (topo/tmp/)
    "%s-%s",                            # pièces jointes : uploads/<id>-<nom>
    "clovis-capture-%Y%m%d-%H%M%S.png",  # capture d'écran du téléphone, lue (jamais écrite) dans le dossier de données
})


def classify(name: str) -> str | None:
    """« copie », « exclu » ou None (inconnu : le test d'inventaire échoue)."""
    if name in _COPIED:
        return "copie"
    return "exclu" if name in _EXCLUDED else None


class Ceiling(Exception):
    """Plafond de fichiers ou d'octets dépassé."""


class Changed(Exception):
    """Un fichier a changé (taille, date ou inode) ou n'est plus un fichier ordinaire."""


@dataclass(frozen=True)
class Entry:
    name: str
    path: str
    size: int
    mtime_ns: int
    ino: int


@dataclass(frozen=True)
class Scan:
    entries: list
    ignored: int
    google: str


@dataclass(frozen=True)
class Done:
    size: int
    sha256: str
    entries: int | None
    mtime_ns: int
    ino: int


@dataclass(frozen=True)
class Snapshot:
    """Configuration filtrée, figée en mémoire à l'open ; `key` = (taille, mtime_ns, inode) de l'original."""
    data: bytes
    forced: bool
    key: tuple


def _lstat(path):
    return os.lstat(path)


def key_of(info) -> tuple:
    return (info.st_size, info.st_mtime_ns, info.st_ino)


def is_regular(info) -> bool:
    return stat.S_ISREG(info.st_mode)


def _entry(name: str, path: str, info) -> Entry:
    return Entry(name, path, info.st_size, info.st_mtime_ns, info.st_ino)


def google_state(root) -> str:
    """« copie » (client intégré), « colle » (client collé ou doute : jamais copié) ou « absent »."""
    path = str(Path(root) / "google.json")
    try:
        info = _lstat(path)
    except FileNotFoundError:
        return "absent"
    except OSError:
        return "colle"
    if not is_regular(info) or info.st_size > BLOCK:
        return "colle"
    try:
        data = _read_checked(path, info)
    except (OSError, Changed):
        return "colle"
    return "copie" if is_builtin(data) else "colle"


def is_builtin(data: bytes) -> bool:
    """Vrai si ces octets sont le `google.json` d'un client intégré (`client_source` = `builtin`)."""
    try:
        payload = json.loads(data.decode("utf-8"))
    except ValueError:
        return False
    return isinstance(payload, dict) and payload.get("client_source") == "builtin"


def _sub_entries(folder: Path, prefix: str, pattern, extra: tuple = ()) -> tuple[list, int]:
    found, ignored = [], 0
    for child in sorted(os.listdir(folder)):
        path = str(folder / child)
        info = _lstat(path)
        if (pattern.fullmatch(child) or child in extra) and is_regular(info):
            found.append(_entry(prefix + child, path, info))
        else:
            ignored += 1
    return found, ignored


def _directory(path: str) -> bool:
    try:
        return stat.S_ISDIR(_lstat(path).st_mode)
    except OSError:
        return False


def scan(root) -> Scan:
    """Liste blanche du dossier. Ignorés comptés : tout autre nom, lien, fichier spécial, dossier inconnu."""
    root = Path(root)
    google = google_state(root)
    entries, ignored, ledger = [], 0, []
    for name in sorted(os.listdir(root)):
        path = str(root / name)
        if name in ("journal", "topo") and _directory(path):
            pattern, extra = (_JOURNAL, ()) if name == "journal" else (_MP3, ("state.json",))
            found, skipped = _sub_entries(root / name, name + "/", pattern, extra)
            entries += found
            ignored += skipped
        elif name in TOP_FILES and name != CONFIG_NAME:
            info = _lstat(path)
            if name in _LEDGER and is_regular(info):
                ledger.append(_entry(name, path, info))
            elif name in _LEDGER:
                ignored += 1
            elif is_regular(info) and (name != "google.json" or google == "copie"):
                entries.append(_entry(name, path, info))
            else:
                ignored += 1
        elif name != CONFIG_NAME:
            ignored += 1
    if len(ledger) == len(_LEDGER):
        entries += ledger
    else:
        ignored += len(ledger)   # le registre et son sel vont ensemble ou pas du tout
    if len(entries) > MAX_FILES:
        raise Ceiling("fichiers")
    return Scan(sorted(entries, key=lambda e: e.name), ignored, google)


def filter_config(data: bytes) -> tuple[bytes, bool]:
    """Réglages filtrés (§ 2) : sans `pair_key` ni `portal_token`, `phone_backend` = `app`. ValueError si illisible."""
    config = json.loads(data.decode("utf-8"))
    if not isinstance(config, dict):
        raise ValueError("configuration : objet JSON attendu")
    for name in DROPPED_KEYS:
        config.pop(name, None)
    forced = config.get("phone_backend") != "app"
    config["phone_backend"] = "app"
    return json.dumps(config, indent=2).encode("utf-8"), forced


def read_config(root) -> Snapshot:
    """Lit la configuration SANS l'écrire, la filtre en mémoire. OSError ou ValueError si illisible."""
    path = str(Path(root) / CONFIG_NAME)
    before = _lstat(path)
    if not is_regular(before) or before.st_size > BLOCK:
        raise ValueError("configuration : fichier ordinaire attendu")
    try:
        data = _read_checked(path, before)
    except Changed as error:
        raise ValueError("configuration : changée pendant la lecture") from error
    if key_of(_lstat(path)) != key_of(before):
        raise ValueError("configuration : changée pendant la lecture")
    filtered, forced = filter_config(data)
    return Snapshot(filtered, forced, key_of(before))


def open_regular(path: str) -> int:
    """Ouvre en lecture seule, sans suivre un lien ni bloquer sur une FIFO si le système le permet."""
    flags = os.O_RDONLY | getattr(os, "O_BINARY", 0) | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0)
    return os.open(path, flags)


def _check_descriptor(descriptor: int, key: tuple, name: str) -> None:
    """Le descripteur ouvert est un fichier ordinaire de la même clé que le `lstat` : sinon `Changed`."""
    info = os.fstat(descriptor)
    if not is_regular(info) or key_of(info) != key:
        raise Changed(name)


def _read_checked(path: str, before) -> bytes:
    """Lit tout un fichier ordinaire par un descripteur contrôlé (`fstat` égal au `lstat` de `before`)."""
    descriptor = open_regular(path)
    try:
        _check_descriptor(descriptor, key_of(before), path)
        parts = []
        while block := os.read(descriptor, BLOCK):
            parts.append(block)
    finally:
        os.close(descriptor)
    return b"".join(parts)


def _count_entries(parts: list) -> int | None:
    try:
        value = json.loads(b"".join(parts).decode("utf-8"))
    except ValueError:
        return None
    return len(value) if isinstance(value, (dict, list)) else None


def digest_entry(entry: Entry) -> Done:
    """SHA-256 d'un fichier encadré de deux `lstat` égaux ; sinon `Changed`."""
    before = _lstat(entry.path)
    if not is_regular(before):
        raise Changed(entry.name)
    countable = entry.name.endswith(".json") and before.st_size <= COUNT_MAX
    digest, parts, total = hashlib.sha256(), [], 0
    descriptor = open_regular(entry.path)
    try:
        _check_descriptor(descriptor, key_of(before), entry.name)
        while block := os.read(descriptor, BLOCK):
            digest.update(block)
            total += len(block)
            if countable:
                parts.append(block)
    finally:
        os.close(descriptor)
    if key_of(_lstat(entry.path)) != key_of(before) or total != before.st_size:
        raise Changed(entry.name)
    if entry.name == "google.json" and not (countable and is_builtin(b"".join(parts))):
        raise Changed(entry.name)   # le mot « google » vient des octets hachés : un client collé n'est jamais copié
    return Done(total, digest.hexdigest(), _count_entries(parts) if countable else None, before.st_mtime_ns,
                before.st_ino)


def check_unchanged(path: str, key: tuple) -> None:
    """`lstat` revérifié : fichier ordinaire et (taille, mtime_ns, inode) égaux, sinon `Changed`."""
    try:
        info = _lstat(path)
    except OSError as error:
        raise Changed(path) from error
    if not is_regular(info) or key_of(info) != key:
        raise Changed(path)


def read_range(entry: Entry, offset: int, length: int) -> bytes:
    """Un morceau : `lstat` avant, `fstat` du descripteur, lecture, `lstat` après ; tout écart = `Changed`."""
    key = (entry.size, entry.mtime_ns, entry.ino)
    check_unchanged(entry.path, key)
    descriptor = open_regular(entry.path)
    try:
        if key_of(os.fstat(descriptor)) != key:
            raise Changed(entry.name)
        os.lseek(descriptor, offset, os.SEEK_SET)
        wanted, out = min(length, entry.size - offset), b""
        while len(out) < wanted:
            block = os.read(descriptor, wanted - len(out))
            if not block:
                break
            out += block
    finally:
        os.close(descriptor)
    check_unchanged(entry.path, key)
    if len(out) != wanted:
        raise Changed(entry.name)
    return out


def canonical_manifest(files: list) -> str:
    """JSON canonique de la liste `files` triée par `name` (règle du contrat)."""
    ordered = sorted(files, key=lambda item: item["name"])
    return json.dumps(ordered, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def manifest_digest(files: list) -> str:
    return hashlib.sha256(canonical_manifest(files).encode("utf-8")).hexdigest()


@dataclass(frozen=True)
class Manifest:
    files: list
    records: dict
    counts: dict
    snapshot: Snapshot
    ignored: int
    total: int
    google: str


def build(root, snapshot: Snapshot) -> Manifest:
    """Inventaire, plafonds, empreintes. `Ceiling`, `Changed` ou OSError : l'appelant met fin à la session."""
    found = scan(root)
    if sum(e.size for e in found.entries) + len(snapshot.data) > MAX_TOTAL:
        raise Ceiling("octets")
    records, counts, files = {}, {}, []
    for entry in found.entries:
        done = digest_entry(entry)
        records[entry.name] = replace(entry, size=done.size, mtime_ns=done.mtime_ns, ino=done.ino)
        counts[entry.name] = done.entries
        files.append({"name": entry.name, "size": done.size, "sha256": done.sha256})
    config = {"name": CONFIG_NAME, "size": len(snapshot.data), "sha256": hashlib.sha256(snapshot.data).hexdigest()}
    counts[CONFIG_NAME] = _count_entries([snapshot.data])
    files = sorted([*files, config], key=lambda item: item["name"])
    total = sum(item["size"] for item in files)
    if total > MAX_TOTAL or len(files) > MAX_FILES:
        raise Ceiling("octets")
    return Manifest(files, records, counts, snapshot, found.ignored, total, found.google)


def describe(manifest: Manifest) -> list[str]:
    """Lignes de journal (§ 4.4, arbitrage 12) : noms de liste blanche de premier niveau, nombres, empreinte ; jamais un
    nom du journal personnel, une valeur ni un chemin."""
    lines, journal, topo = [], [0, 0], [0, 0]
    for item in manifest.files:
        name = item["name"]
        group = journal if name.startswith("journal/") else topo if name.startswith("topo/") else None
        if group is not None:
            group[0] += 1
            group[1] += item["size"]
            continue
        count = manifest.counts.get(name)
        lines.append("%s, %d octets" % (name, item["size"]) + ("" if count is None else ", %d entrées" % count))
    if journal[0]:
        lines.append("journal, %d jours, %d octets" % tuple(journal))
    if topo[0]:
        lines.append("topo, %d fichiers, %d octets" % tuple(topo))
    lines.append("réglages, empreinte " + hashlib.sha256(manifest.snapshot.data).hexdigest()[:12])
    lines.append("réglages, phone_backend " + ("forcé" if manifest.snapshot.forced else "déjà app"))
    if manifest.google != "absent":
        lines.append("google, " + ("copié" if manifest.google == "copie" else "client collé, non copié"))
    lines.append("%d fichiers, %d octets, %d ignorés" % (len(manifest.files), manifest.total, manifest.ignored))
    return lines
