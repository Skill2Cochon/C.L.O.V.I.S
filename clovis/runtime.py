"""1.68 : SEUL fichier de `clovis/` qui lit l'environnement du processus (hôte du serveur, dossier de données, autorités TLS).

Sans variable posée (le serveur lancé dans Termux, comme avant), tout vaut l'ancien comportement : hôte `termux`,
dossier de données `Path.home() / ".clovis"`, autorités TLS par défaut d'OpenSSL.
"""
from __future__ import annotations

import os
from collections.abc import Mapping
from pathlib import Path

HOST_TERMUX = "termux"
HOST_APP = "app"
ENV_HOST = "CLOVIS_SERVER_HOST"
ENV_DATA_DIR = "CLOVIS_DATA_DIR"
ENV_CA_FILE = "SSL_CERT_FILE"


def _environment(env: Mapping[str, str] | None) -> Mapping[str, str]:
    return os.environ if env is None else env


def server_host(env: Mapping[str, str] | None = None) -> str:
    """`app` si la variable vaut exactement `app` ; sinon `termux` (jamais d'autre valeur)."""
    return HOST_APP if _environment(env).get(ENV_HOST) == HOST_APP else HOST_TERMUX


def _checked_absolute(value: str | os.PathLike) -> Path:
    """Chemin absolu sans `..`, sinon `ValueError` (le message ne cite jamais la valeur)."""
    chosen = Path(value)
    if not chosen.is_absolute() or ".." in chosen.parts:
        raise ValueError("%s : chemin absolu sans « .. » exigé" % ENV_DATA_DIR)
    return chosen


def data_dir(explicit: str | os.PathLike | None = None, env: Mapping[str, str] | None = None) -> Path:
    """Dossier de données. `explicit` : chemin absolu exigé (`ValueError` sinon). Sinon `CLOVIS_DATA_DIR`, variable
    FACULTATIVE lue quel que soit l'hôte : vide ou absente = ignorée ; posée, elle doit être un chemin absolu sans `..`
    (sinon `ValueError` au démarrage, sans citer la valeur). Absente (Termux), `Path.home() / ".clovis"`, octet pour
    octet l'ancien calcul."""
    if explicit is not None:
        return _checked_absolute(explicit)
    value = _environment(env).get(ENV_DATA_DIR, "")
    if value:
        return _checked_absolute(value)
    return Path.home() / ".clovis"


def ca_file(env: Mapping[str, str] | None = None) -> str | None:
    """Fichier d'autorités TLS posé par l'app (`SSL_CERT_FILE`), ou `None`."""
    return _environment(env).get(ENV_CA_FILE) or None
