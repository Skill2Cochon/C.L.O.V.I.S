"""Passation des données : authentification (formules, en-têtes, clés lues en lecture seule), cahier § 4.2.

Rien n'est écrit. `precheck` ne lit que les en-têtes ; `load_keys` ne lit le secret du pont et la clé d'appairage que pour
une requête bien formée. Aucun message d'exception, aucune valeur au journal."""
import json
import re
from pathlib import Path

from . import handoff_files as hf
from . import phone_bridge

PREFIX = "/api/handoff/"
MAX_BODY = 64 * 1024
FORBIDDEN = ("X-Jarvis-Key", "Origin", "Referer", "Transfer-Encoding")
# Chiffres ASCII seulement : « backslash-d » vaudrait tout chiffre Unicode en Python (et `int()` les convertirait).
FORMATS = (("X-Handoff-Time", re.compile(r"[0-9]{1,16}")), ("X-Handoff-Nonce", re.compile(r"[0-9a-f]{32}")),
           ("X-Handoff-Sig", re.compile(r"[0-9a-f]{64}")), ("X-Handoff-Proof", re.compile(r"[0-9a-f]{64}")),
           ("Content-Length", re.compile(r"[0-9]{1,6}")))


def derive_key(secret: str) -> str:
    """k = HMAC_SHA256(secret du pont, « jarvis-handoff-v1 »), hexadécimal : le TEXTE est la clé des MAC suivants."""
    return phone_bridge._mac(secret, "jarvis-handoff-v1")


def request_sig(key: str, method: str, path: str, time_ms: str, nonce: str, body: bytes) -> str:
    message = "handoff-req\n%s\n%s\n%s\n%s\n%s" % (method.upper(), path, time_ms, nonce, phone_bridge.body_hash(body))
    return phone_bridge._mac(key, message)


def response_sig(key: str, path: str, nonce: str, status: int, body: bytes) -> str:
    message = "handoff-resp\n%s\n%s\n%d\n%s" % (path, nonce, status, phone_bridge.body_hash(body))
    return phone_bridge._mac(key, message)


def host_allowed(handler) -> bool:
    from . import server   # import tardif : server importe handoff
    return handler.headers.get("Host") in server.allowed_hosts(handler.server.server_address[1])


def precheck(handler, routes) -> dict | None:
    """En-têtes seulement, rien d'autre n'est lu. None = laisser passer (ce n'est pas un échec compté)."""
    if handler.path not in {PREFIX + name for name in routes}:
        return None
    if any(handler.headers.get(name) is not None for name in FORBIDDEN):
        return None
    values = {}
    for name, pattern in FORMATS:
        offered = handler.headers.get_all(name) or []
        if len(offered) != 1 or not pattern.fullmatch(offered[0]):
            return None
        values[name] = offered[0]
    if int(values["Content-Length"]) > MAX_BODY or not host_allowed(handler):
        return None
    return values


def load_keys(directory) -> tuple[str, str] | None:
    """(secret du pont, clé d'appairage), en lecture seule ; illisible ou absent = None, jamais d'exception."""
    secret = phone_bridge._read_secret(Path(directory) / phone_bridge.SECRET_FILE_NAME)
    try:
        pair_key = json.loads((Path(directory) / hf.CONFIG_NAME).read_text(encoding="utf-8")).get("pair_key")
    except (OSError, ValueError, AttributeError):
        return None
    return (secret, pair_key) if secret and isinstance(pair_key, str) and pair_key else None
