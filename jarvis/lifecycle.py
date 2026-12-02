"""1.68 : journal du serveur selon son hôte, arrêt demandé par code, ligne « autorités TLS ».
1.69 : arrêt du mode `app` (SIGTERM, route d'arrêt, plafond de 5 s puis sortie sèche).

En mode `termux` aucun gestionnaire de signal n'est posé et la route d'arrêt n'existe pas ; le journal reste sur stderr
(le script shell le redirige vers server.log) : rien ne s'écrit sur disque.
"""
from __future__ import annotations

import faulthandler
import logging
import os
import signal
import sys
import threading
import traceback
from logging.handlers import RotatingFileHandler
from pathlib import Path
from types import TracebackType
from typing import Callable

from . import runtime

LOG_FORMAT = "%(asctime)s %(name)s %(levelname)s %(message)s"
LOG_MAX_BYTES = 1_000_000
LOG_BACKUPS = 1
STOP_CEILING_S = 5.0   # au-delà, sortie sèche : un arrêt qui traîne ne doit pas laisser un serveur à moitié mort
_PEM_BEGIN = "-----BEGIN CERTIFICATE-----"
_TLS_READ_MAX = 4_000_000

_state_lock = threading.Lock()
_stopper: Callable[[], None] | None = None
_crash_file = None   # gardé ouvert : faulthandler écrit dedans au plantage
_hard_exit = os._exit   # indirection : les tests la remplacent
_log = logging.getLogger("jarvis")


def _marked(handler: logging.Handler) -> logging.Handler:
    handler._jarvis_lifecycle = True   # type: ignore[attr-defined]
    handler.setFormatter(logging.Formatter(LOG_FORMAT))
    return handler


def _already_configured(root: logging.Logger) -> bool:
    return any(getattr(h, "_jarvis_lifecycle", False) for h in root.handlers)


def open_private(path: str | os.PathLike):
    """Ouvre en ajout, fichier CRÉÉ en 0600 d'emblée (os.open, pas de chmod après coup)."""
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
    if os.name != "nt":
        os.fchmod(fd, 0o600)   # un fichier déjà là avec des droits plus larges
    return os.fdopen(fd, "a", encoding="utf-8")


class _PrivateRotatingHandler(RotatingFileHandler):
    def _open(self):   # appelé aussi par doRollover : le fichier neuf garde 0600
        return open_private(self.baseFilename)


def describe_exception(exc_type: type, tb: TracebackType | None) -> str:
    """Type et pile (fichier:ligne fonction) seulement : jamais le message ni les arguments."""
    frames = " > ".join("%s:%d %s" % (os.path.basename(f.filename), f.lineno, f.name) for f in traceback.extract_tb(tb))
    return "%s [%s]" % (exc_type.__name__, frames)


def log_failure(context: str, exc_type: type, tb: TracebackType | None) -> None:
    logging.getLogger("jarvis").error("%s : %s", context, describe_exception(exc_type, tb))


def _thread_hook(args) -> None:
    if args.exc_type is not SystemExit:
        name = args.thread.name if args.thread is not None else "?"
        log_failure("exception non rattrapée (fil %s)" % name, args.exc_type, args.exc_traceback)


def _main_hook(exc_type, exc, tb) -> None:
    log_failure("exception non rattrapée", exc_type, tb)


def _private_file_handler(data_dir: Path) -> logging.Handler:
    data_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
    return _PrivateRotatingHandler(data_dir / "server.log", maxBytes=LOG_MAX_BYTES, backupCount=LOG_BACKUPS,
                                   encoding="utf-8")


def _enable_crash_log(data_dir: Path) -> None:
    global _crash_file
    if _crash_file is None:
        _crash_file = open_private(data_dir / "crash.log")
    faulthandler.enable(_crash_file)


def configure_logging(host: str, data_dir: Path) -> None:
    """Idempotent. `termux` : un gestionnaire stderr, niveau INFO, rien sur disque, aucun hook. `app` : server.log
    tournant (1 Mo, 1 sauvegarde, 0600 dès la création), pas de stderr, `faulthandler` vers crash.log, et les
    exceptions non rattrapées (fils, fil principal) journalisées par type et pile seulement."""
    root = logging.getLogger()
    if _already_configured(root):
        return
    if host == runtime.HOST_APP:
        root.addHandler(_marked(_private_file_handler(data_dir)))
        _enable_crash_log(data_dir)
        threading.excepthook = _thread_hook
        sys.excepthook = _main_hook
    else:
        root.addHandler(_marked(logging.StreamHandler()))
    root.setLevel(logging.INFO)


def set_stopper(fn: Callable[[], None] | None) -> None:
    global _stopper
    with _state_lock:
        _stopper = fn


def request_stop() -> bool:
    """Demande l'arrêt du serveur depuis un fil neuf (`shutdown()` bloque). Faux s'il n'y a pas d'arrêteur."""
    with _state_lock:
        fn = _stopper
    if fn is None:
        return False
    threading.Thread(target=fn, name="jarvis-stop", daemon=True).start()
    return True


def stop_with_ceiling(reason: str) -> None:
    """Journalise « arrêt demandé (reason) », demande l'arrêt et arme la sortie sèche (fil démon) après le plafond."""
    _log.info("arrêt demandé (%s)", reason)
    request_stop()
    timer = threading.Timer(STOP_CEILING_S, lambda: _hard_exit(0))
    timer.daemon = True
    timer.name = "jarvis-stop-ceiling"
    timer.start()


def install_signal_handler() -> bool:
    """SIGTERM -> arrêt avec plafond, en mode `app` et sur le fil principal seulement. Ne lève jamais."""
    if runtime.server_host() != runtime.HOST_APP:
        return False
    if threading.current_thread() is not threading.main_thread():
        _log.info("SIGTERM : gestionnaire non posé (hors du fil principal)")
        return False
    try:
        signal.signal(signal.SIGTERM, lambda signum, frame: stop_with_ceiling("signal"))
    except (ValueError, OSError, RuntimeError) as error:
        _log.info("SIGTERM : gestionnaire non posé (%s)", type(error).__name__)
        return False
    return True


def tls_summary(ca_file: str | None) -> str:
    """« défaut d'OpenSSL », « fichier (N) » ou « fichier illisible (0) » : jamais un chemin ni un nom. Ne lève jamais."""
    if ca_file is None:
        return "défaut d'OpenSSL"
    try:
        if not os.path.isfile(ca_file):
            return "fichier illisible (0)"
        with open(ca_file, "r", encoding="ascii", errors="replace") as handle:
            count = handle.read(_TLS_READ_MAX).count(_PEM_BEGIN)
    except (OSError, ValueError):
        return "fichier illisible (0)"
    return "fichier (%d)" % count if count else "fichier illisible (0)"
