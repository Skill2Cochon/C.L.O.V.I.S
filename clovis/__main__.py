"""Point d'entrée : `python -m clovis` démarre le serveur, `--open` ouvre aussi l'interface appairée."""
import logging
import subprocess
import sys
import threading
from collections.abc import Callable, Mapping, Sequence
from pathlib import Path

from . import lifecycle, runtime

log = logging.getLogger("clovis")


def _open_paired_page() -> None:
    if runtime.server_host() == runtime.HOST_APP:   # garde : pas de sous-processus dans le serveur intégré
        return
    from . import server
    key = server.load_config()["pair_key"]
    # La clé voyage dans le fragment (#…) : elle n'est jamais envoyée au serveur ni journalisée.
    url = "http://%s:%d/#k=%s" % (server.HOST, server.PORT, key)
    try:
        subprocess.run(["termux-open-url", url], timeout=15, check=False)
    except (FileNotFoundError, subprocess.TimeoutExpired):
        sys.stderr.write("Impossible d'ouvrir le navigateur automatiquement.\n")


def _load_serve() -> Callable[[], None]:
    from . import server
    return server.serve


def _run(serve: Callable[[], None] | None, host: str) -> None:
    """En mode `app` seulement, toute exception est journalisée (type et pile, jamais le message) puis relancée."""
    try:
        (serve if serve is not None else _load_serve())()
    except Exception as error:
        if host == runtime.HOST_APP:
            lifecycle.log_failure("arrêt sur erreur", type(error), error.__traceback__)
        raise


def main(argv: Sequence[str] | None = None, *, serve: Callable[[], None] | None = None, data_dir: Path | None = None,
         env: Mapping[str, str] | None = None) -> int:
    host = runtime.server_host(env)
    lifecycle.configure_logging(host, data_dir if data_dir is not None else runtime.data_dir(env=env))
    args = sys.argv[1:] if argv is None else argv
    if "--open" in args:
        if host == runtime.HOST_APP:
            log.info("--open ignoré : l'application ouvre sa page")
        else:
            threading.Timer(1.5, _open_paired_page).start()
    _run(serve, host)
    return 0


if __name__ == "__main__":
    sys.exit(main())
