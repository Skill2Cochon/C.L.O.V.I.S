"""État de chaque clé de fournisseur (1.62, A6 et A7) : fonctionne, refusée, plus de crédit, pas de réseau...

En mémoire, et dans `~/.jarvis/key_health.json` (600) quand `configure(chemin)` a été appelé au démarrage du serveur.
Le fichier ne contient JAMAIS la clé ni son aperçu : un état, une heure (epoch, secondes) et la classe de la dernière
erreur. Les corps d'erreur des fournisseurs ne passent jamais ici."""
import json
import logging
import os
import threading
import time
from dataclasses import dataclass, replace
from pathlib import Path

from . import providers

log = logging.getLogger("jarvis.key_health")

STATES = ("ok", "bad_key", "no_credit", "network", "untested", "rate", "bad_model")
ERROR_STATES = frozenset(STATES) - {"ok", "untested"}
PERSIST_EVERY_S = 60.0   # un succès de plus ne réécrit pas le fichier plus d'une fois par minute
CLOCK = time.time


@dataclass(frozen=True)
class KeyHealth:
    """`at` = heure du dernier essai ; `last_ok_at` / `last_error_at` : 0.0 si jamais."""

    state: str = "untested"
    at: float = 0.0
    last_ok_at: float = 0.0
    last_error: str = ""
    last_error_at: float = 0.0


_lock = threading.Lock()
_entries: dict[str, KeyHealth] = {}
_path: Path | None = None
_written_at = 0.0


def _persist(force: bool) -> None:
    global _written_at
    if _path is None:
        return
    now = CLOCK()
    if not force and now - _written_at < PERSIST_EVERY_S:
        return
    data = {pid: {"state": e.state, "at": e.at, "last_ok_at": e.last_ok_at, "last_error": e.last_error,
                  "last_error_at": e.last_error_at} for pid, e in _entries.items()}
    try:
        _path.parent.mkdir(mode=0o700, exist_ok=True)
        temporary = _path.with_suffix(".tmp")
        temporary.write_text(json.dumps(data, indent=2), encoding="utf-8")
        os.chmod(temporary, 0o600)
        temporary.replace(_path)
        _written_at = now
    except OSError as error:
        log.warning("état des clés : fichier non écrit (%s)", type(error).__name__)


def _load(path: Path) -> dict[str, KeyHealth]:
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    entries = {}
    for pid, item in (raw.items() if isinstance(raw, dict) else ()):
        if pid not in providers.PROVIDER_IDS or not isinstance(item, dict) or item.get("state") not in STATES:
            continue
        numbers = [item.get(k) for k in ("at", "last_ok_at", "last_error_at")]
        if not all(type(n) in (int, float) for n in numbers):
            continue
        error = item.get("last_error") if item.get("last_error") in ERROR_STATES else ""
        entries[pid] = KeyHealth(item["state"], float(numbers[0]), float(numbers[1]), error, float(numbers[2]))
    return entries


def configure(path: Path | None) -> None:
    """Active (ou coupe, avec None) le fichier ; relit l'état gardé."""
    global _path, _written_at
    with _lock:
        _path, _written_at = path, 0.0
        if path is not None:
            _entries.clear()
            _entries.update(_load(path))


def get(provider: str) -> KeyHealth | None:
    with _lock:
        return _entries.get(provider)


def note(provider: str, code: str) -> KeyHealth | None:
    """Écrit l'état d'un essai (`ok` ou une classe d'erreur). Fournisseur inconnu : None. Code qui n'est pas un essai
    (`no_key`, inconnu) : l'état courant, inchangé."""
    if provider not in providers.PROVIDER_IDS:
        return None
    with _lock:
        current = _entries.get(provider)
        if code not in STATES or code == "untested":
            return current
        now = CLOCK()
        base = current or KeyHealth()
        if code == "ok":
            updated = replace(base, state="ok", at=now, last_ok_at=now)
        else:
            updated = replace(base, state=code, at=now, last_error=code, last_error_at=now)
        _entries[provider] = updated
        _persist(force=current is None or current.state != updated.state)
        return updated


def reset(provider: str) -> None:
    """Nouvelle clé enregistrée : « pas encore testée »."""
    if provider not in providers.PROVIDER_IDS:
        return
    with _lock:
        _entries[provider] = KeyHealth()
        _persist(force=True)


def forget(provider: str) -> None:
    with _lock:
        if _entries.pop(provider, None) is not None:
            _persist(force=True)


def reset_all() -> None:
    """Vide la mémoire (le fichier n'est pas touché). Pour les tests."""
    with _lock:
        _entries.clear()


def view(present: list[str] | tuple[str, ...]) -> dict:
    """{fournisseur: {state, at}} pour les fournisseurs donnés ; sans entrée : « untested »."""
    with _lock:
        return {pid: {"state": (_entries.get(pid) or KeyHealth()).state, "at": (_entries.get(pid) or KeyHealth()).at}
                for pid in present}
