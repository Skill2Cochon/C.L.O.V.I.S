"""Client du pont local de l'app Jarvis (lot 3 ; spec notes internes §2, §3, §5).

Le pont écoute sur 127.0.0.1:8766 dans l'app. Chaque requête est signée (HMAC-SHA256 du secret du pont), chaque
réponse aussi : une réponse non signée ou mal signée n'est jamais lue. Le secret arrive par `jarvis-bridge-register`
(intention RUN_COMMAND vers Termux, jamais par TCP) dans `~/.jarvis/bridge.pending.json` ; il n'est adopté
(`bridge.json`) qu'après un `GET /v1/hello` dont la preuve est bonne. Contrat figé : tests/fixtures/bridge_contract.json.

Journal : route, statut, classe d'erreur seulement ; jamais le secret, une signature, un corps, un nom ni un numéro.
"""
import base64
import hashlib
import hmac
import http.client
import json
import logging
import os
import re
import secrets
import socket
import stat
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from pathlib import Path

from . import access, policy, runtime
from .phone import PhoneError

log = logging.getLogger("jarvis.phone_bridge")

BRIDGE_URL = "http://127.0.0.1:8766"
CONFIG_DIR = runtime.data_dir()
SECRET_FILE_NAME = "bridge.json"
PENDING_FILE_NAME = "bridge.pending.json"
SECRET_PATTERN = re.compile(r"[A-Za-z0-9_-]{43}=?")
PROTOCOL_VERSION = 1
HELLO_PATH = "/v1/hello"
HELLO_CACHE_S = 10
TIMEOUT_S = 15
LONG_TIMEOUT_S = 25          # SMS (accusé d'envoi 20 s) et capture
MAX_RESPONSE_BYTES = 24 * 1024 * 1024
LIMIT_MIN, LIMIT_MAX = 1, 500
WALLPAPER_MAX_BYTES = 11 * 1024 * 1024
WALLPAPER_TIMEOUT_S = 15
WALLPAPER_REDIRECTS = 3
SCHEME = re.compile(r"^[A-Za-z][A-Za-z0-9+.-]*:")

DOWN_MESSAGE = ("Le pont de Jarvis ne répond pas. Ouvrez l'app Jarvis (notification « Pont du téléphone ») puis "
                "réessayez.")
PERMISSION_MESSAGE = "Permission manquante pour Jarvis : %s. Ouvrez Jarvis, Réglages, Autorisations."
UNREADABLE_MESSAGE = "Le pont de Jarvis a renvoyé une réponse illisible."
A11Y_MESSAGE = ("L'accessibilité de Jarvis n'est pas activée. Ouvrez Jarvis, Réglages, Autorisations, ligne "
                "Accessibilité, puis activez Jarvis dans l'écran Accessibilité d'Android.")
LISTENER_MESSAGE = ("L'accès aux notifications de Jarvis n'est pas accordé. Ouvrez Jarvis, Réglages, Autorisations, "
                    "ligne Accès aux notifications.")
MIC_MESSAGE = "Le micro n'est pas autorisé pour Jarvis. Ouvrez Jarvis, Réglages, Autorisations, ligne Micro."
POST_NOTIFICATIONS_MESSAGE = ("Les notifications de Jarvis sont coupées. Ouvrez Jarvis, Réglages, Autorisations, "
                              "ligne Notifications de Jarvis.")
# Refus des gardes de l'app (lot 4 §2.2 et raccourcis R0) : jamais rejoués, phrase claire pour le modèle.
SYSTEM_SCREEN_MESSAGE = ("Écran d'autorisation d'Android au premier plan : Jarvis n'y appuie pas, n'y écrit pas et n'y "
                         "fait aucun geste. L'utilisateur décide lui-même.")
SHADE_MESSAGE = ("Volet ouvert, fermez-le d'abord. Jarvis ne lit pas le volet et n'y appuie pas ; les notifications se "
                 "lisent par list_notifications.")
# 1.29 : lecture d'écran impossible (écran protégé ou fenêtre en transition). Ce n'est PAS un manque d'accès.
UNREADABLE_SCREEN_MESSAGE = ("Écran protégé ou momentanément illisible : ce n'est pas un manque d'accès, l'accès à "
                             "l'écran est accordé. Rien n'a été fait. Tu peux réessayer read_screen une fois, ou proposer "
                             "Retour ou une autre page ; ne dis jamais que l'écran est illisible en général ni qu'un accès "
                             "manque.")
# Texte de l'app 1.28 pour une racine absente (code internal, JarvisAccessibilityService.java:219).
APP_NO_WINDOW_PREFIX = "Aucune fenêtre lisible"
# 1.52 : codes neufs (musique, horloge, guidage) et phrases dites au modèle.
NO_MEDIA_MESSAGE = "Rien ne joue."
NO_APP_MESSAGE = "Aucune app ne sait le faire."
LOCKED_MESSAGE = "Téléphone verrouillé : déverrouillez."
CLOCK_PERMISSION_MESSAGE = "Android refuse l'alarme : vérifiez l'app Horloge."
LOCKED_ROUTES = frozenset({"media_search", "clock", "maps"})   # 423 `locked` : phrase fixe (les autres routes gardent celle de l'app)
QUERY_MAX, LABEL_MAX = 200, 40
TIMER_SECONDS_MAX = 86400
MEDIA_ACTIONS = ("play", "pause", "toggle", "next", "previous")
CLOCK_KINDS = ("timer", "alarm")
MAPS_MODES = ("d", "w", "b", "l")
CODE_MESSAGES = {"a11y_off": A11Y_MESSAGE, "listener_off": LISTENER_MESSAGE, "mic_off": MIC_MESSAGE,
                 "post_notifications_off": POST_NOTIFICATIONS_MESSAGE, "system_screen": SYSTEM_SCREEN_MESSAGE,
                 "shade": SHADE_MESSAGE, "unreadable": UNREADABLE_SCREEN_MESSAGE,
                 "no_media": NO_MEDIA_MESSAGE, "no_app": NO_APP_MESSAGE}
UNSUPPORTED_MESSAGE = "Cette version de l'app Jarvis ne sert pas encore cette route."
TEXT_MAX_CHARS = 4000


class BridgeDown(PhoneError):
    """Pont inutilisable : injoignable, ou il ne prouve pas qu'il connaît le secret. Les lectures se replient."""


class BridgeUnreachable(BridgeDown):
    """Aucune réponse (connexion refusée, délai dépassé)."""


class BridgeRefused(BridgeDown):
    """Réponse absente de signature, mal signée, preuve fausse, ou 401 : ce n'est pas (ou plus) notre pont."""


class BridgeError(PhoneError):
    """Erreur signée du pont (enveloppe `status: error`), rendue telle quelle, sans repli.

    `need` : id d'accès manquant (jarvis/access.py) pour `permission`, `a11y_off`, `listener_off`, `mic_off`,
    `post_notifications_off` ; "" sinon. `route` : nom de la route de phone.py qui a échoué."""

    def __init__(self, message: str, status: int, code: str, need: str = "", route: str = "") -> None:
        super().__init__(message)
        self.status = status
        self.code = code
        self.need = need
        self.route = route


class BridgeUnsupported(PhoneError):
    """Le pont répond mais son hello n'annonce pas cette route (app plus ancienne) : rien n'a été envoyé."""


@dataclass(frozen=True)
class Hello:
    """Réponse valable de `/v1/hello` : routes servies par cette version de l'app et état des accès."""

    routes: frozenset
    app: str
    a11y: bool
    listener: bool
    permissions: dict
    access_version: int | None = None   # lot 4 (A1, app 1.24+) : change à chaque modification d'un accès


@dataclass(frozen=True)
class Route:
    """Une fonction de phone.py servie par le pont. `write` : jamais de repli une fois vue dans un hello."""

    name: str
    method: str
    path: str
    write: bool
    timeout_s: float = TIMEOUT_S


# Sous-lots L2 à L5 (spec §3). Une route absente du hello garde l'ancien chemin (Termux ou Portal).
ROUTES = {route.name: route for route in (
    Route("battery", "GET", "/v1/battery", False),
    Route("set_volume", "POST", "/v1/volume", True),
    Route("torch", "POST", "/v1/torch", True),
    Route("set_clipboard", "POST", "/v1/clipboard", True),
    Route("set_wallpaper", "POST", "/v1/wallpaper", True),
    Route("contacts", "GET", "/v1/contacts", False),
    Route("call_log", "GET", "/v1/call-log", False),
    Route("sms_list", "GET", "/v1/sms", False),
    Route("notifications", "GET", "/v1/notifications", False),
    Route("send_sms", "POST", "/v1/sms/send", True, LONG_TIMEOUT_S),
    Route("read_screen", "GET", "/v1/state", False),
    Route("tap", "POST", "/v1/tap", True),
    Route("swipe", "POST", "/v1/swipe", True),
    Route("type_text", "POST", "/v1/text", True),
    Route("press_global", "POST", "/v1/global", True),
    Route("press_key", "POST", "/v1/key", True),
    Route("list_apps", "GET", "/v1/packages", False),
    Route("open_app", "POST", "/v1/app", True),
    Route("open_link", "POST", "/v1/link", True),
    Route("call", "POST", "/v1/call", True),
    Route("screenshot", "GET", "/v1/screenshot", False, LONG_TIMEOUT_S),
    Route("access", "GET", "/v1/access", False),             # lot 4, sous-lot A1 (contrat écrit par S2)
    Route("access_open", "POST", "/v1/access/open", True),
    # 1.52 : /v1/media et /v1/volume servent GET et POST (l'app aiguille selon la méthode) ; 4 chemins neufs au hello.
    Route("media_state", "GET", "/v1/media", False),
    Route("media_control", "POST", "/v1/media", True),
    Route("media_search", "POST", "/v1/media/search", True),
    Route("media_key", "POST", "/v1/media/key", True),       # 1.61 : touche Lecture (corps {"action": "play"})
    Route("volume_levels", "GET", "/v1/volume", False),
    Route("clock", "POST", "/v1/clock", True),
    Route("maps", "POST", "/v1/maps", True),
)}
_NO_BODY = frozenset({"battery", "contacts", "notifications", "read_screen", "list_apps", "screenshot", "access",
                      "media_state", "volume_levels"})


# ---------------------------------------------------------------- signature (formules du contrat)

def body_hash(body: bytes) -> str:
    return hashlib.sha256(body).hexdigest()


def _mac(secret: str, message: str) -> str:
    return hmac.new(secret.encode("ascii"), message.encode("utf-8"), hashlib.sha256).hexdigest()


def request_signature(secret: str, method: str, path_query: str, time_ms: str, nonce: str, body: bytes) -> str:
    return _mac(secret, "%s\n%s\n%s\n%s\n%s" % (method.upper(), path_query, time_ms, nonce, body_hash(body)))


def response_signature(secret: str, nonce: str, status: int, body: bytes) -> str:
    return _mac(secret, "resp\n%s\n%d\n%s" % (nonce, status, body_hash(body)))


def hello_proof(secret: str, nonce: str) -> str:
    return _mac(secret, "hello\n" + nonce)


# ---------------------------------------------------------------- état (cache du hello, routes vues, secret)

_lock = threading.RLock()
_state: dict = {"hello": None, "at": 0.0, "seen": frozenset(), "secret": None}


def _monotonic() -> float:
    return time.monotonic()


def reset() -> None:
    """Oublie tout l'état en mémoire (tests, rechargement)."""
    global _state
    with _lock:
        _state = {"hello": None, "at": 0.0, "seen": frozenset(), "secret": None}


def forget() -> None:
    """Vide le cache du hello (première erreur de connexion) ; les routes déjà vues restent connues."""
    global _state
    with _lock:
        _state = {**_state, "hello": None, "at": 0.0}


def seen(path: str) -> bool:
    """Vrai si un hello valable de ce processus a déjà annoncé cette route (une écriture vue ne se replie plus)."""
    with _lock:
        return path in _state["seen"]


def _read_secret(path: Path) -> str | None:
    try:
        payload = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    value = payload.get("secret") if isinstance(payload, dict) else None
    return value if isinstance(value, str) and SECRET_PATTERN.fullmatch(value) else None


def _current_secret() -> str | None:
    """Secret adopté, relu quand le fichier change (date de modification et taille)."""
    global _state
    path = CONFIG_DIR / SECRET_FILE_NAME
    try:
        info = path.stat()
    except OSError:
        return None
    key = (str(path), info.st_mtime_ns, info.st_size)
    with _lock:
        cached = _state["secret"]
        if cached and cached[0] == key:
            return cached[1]
        value = _read_secret(path)
        _state = {**_state, "secret": (key, value)}
        return value


def app_mac(message: str) -> str | None:
    """HMAC-SHA256 (hex) du message par la clé courante du pont ; None sans pont. Sert à vérifier une preuve que
    seule l'app peut produire (« oui » vocal) : la clé ne sort jamais d'ici."""
    key = _current_secret()
    return _mac(key, message) if key else None


# ---------------------------------------------------------------- transport signé

class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):   # le pont ne redirige jamais : une redirection n'est pas suivie
        return None


_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}), _NoRedirect())


def _read_capped(response) -> bytes:
    data = response.read(MAX_RESPONSE_BYTES + 1)
    if len(data) > MAX_RESPONSE_BYTES:
        raise BridgeRefused("Réponse du pont trop grosse.")
    return data


def _exchange(secret: str, method: str, path_query: str, payload: object, timeout_s: float,
              nonce: str | None = None) -> tuple[int, bytes]:
    """Une requête signée ; rend (statut, corps) seulement si la réponse est signée avec notre secret."""
    body = b"" if payload is None else json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    nonce = nonce or secrets.token_hex(16)
    stamp = str(int(time.time() * 1000))
    request = urllib.request.Request(BRIDGE_URL + path_query, data=body if method == "POST" else None, method=method)
    request.add_header("X-Bridge-Time", stamp)
    request.add_header("X-Bridge-Nonce", nonce)
    request.add_header("X-Bridge-Sig", request_signature(secret, method, path_query, stamp, nonce, body))
    if method == "POST":
        request.add_header("Content-Type", "application/json")
    try:
        try:
            with _OPENER.open(request, timeout=timeout_s) as response:
                status, headers, raw = response.status, response.headers, _read_capped(response)
        except urllib.error.HTTPError as error:
            status, headers, raw = error.code, error.headers, _read_capped(error)
    except BridgeDown:
        raise
    except (urllib.error.URLError, http.client.HTTPException, OSError, ValueError):
        raise BridgeUnreachable(DOWN_MESSAGE)
    offered = (headers.get("X-Bridge-Sig") or "") if headers is not None else ""
    if not hmac.compare_digest(offered.encode("ascii", "replace"),
                               response_signature(secret, nonce, status, raw).encode("ascii")):
        raise BridgeRefused(DOWN_MESSAGE)
    return status, raw


def _decode(status: int, raw: bytes, route: str = "") -> object:
    """Enveloppe du pont -> `result`, ou exception (401 = le pont nous refuse ; autre erreur = telle quelle).

    Les manques d'accès (`permission`, `a11y_off`, `listener_off`, `mic_off`, `post_notifications_off`) passent par
    une seule branche : message clair et `need` (id de jarvis/access.py, lu dans l'enveloppe ou déduit de la route)."""
    try:
        payload = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        raise PhoneError(UNREADABLE_MESSAGE)
    if not isinstance(payload, dict):
        raise PhoneError(UNREADABLE_MESSAGE)
    if payload.get("status") == "success" and 200 <= status < 300:
        return payload.get("result")
    if payload.get("status") != "error":
        raise PhoneError(UNREADABLE_MESSAGE)
    code = str(payload.get("code") or "")
    text = str(payload.get("error") or "erreur du pont")[:200]
    if status == 401 or code == "signature":
        raise BridgeRefused(DOWN_MESSAGE)
    offered = payload.get("need")
    need = access.need_of(code, offered if isinstance(offered, str) else "", route, text) or ""
    if code == "permission" and route == "clock":   # 1.52 : l'horloge n'a pas d'id d'accès, donc jamais de `need`
        raise BridgeError(CLOCK_PERMISSION_MESSAGE, status, code, "", route)
    if code == "permission":
        raise BridgeError(PERMISSION_MESSAGE % text, status, code, need, route)
    if code == "locked" and route in LOCKED_ROUTES:
        raise BridgeError(LOCKED_MESSAGE, status, code, need, route)
    if code == "internal" and text.startswith(APP_NO_WINDOW_PREFIX):   # app 1.28 : racine absente
        raise BridgeError(UNREADABLE_SCREEN_MESSAGE, status, code, need, route)
    raise BridgeError(CODE_MESSAGES.get(code, text), status, code, need, route)


# ---------------------------------------------------------------- hello et adoption du secret

def _hello_with(secret: str) -> Hello:
    nonce = secrets.token_hex(16)
    status, raw = _exchange(secret, "GET", "%s?nonce=%s" % (HELLO_PATH, nonce), None, TIMEOUT_S, nonce=nonce)
    try:
        result = _decode(status, raw)
    except BridgeError:
        # Erreur bien signée (429 rate, 500, 503…) : le pont connaît ce secret mais ne peut pas répondre maintenant.
        # Rien à juger : le secret en attente est gardé. Le 401 lève BridgeRefused dans `_decode`.
        raise BridgeUnreachable(DOWN_MESSAGE)
    except BridgeDown:
        raise
    except PhoneError:
        raise BridgeRefused(DOWN_MESSAGE)   # signée mais illisible : pas un pont du contrat
    if not isinstance(result, dict) or result.get("version") != PROTOCOL_VERSION:
        raise BridgeRefused(DOWN_MESSAGE)
    proof = result.get("proof")
    if not isinstance(proof, str) or not hmac.compare_digest(proof.encode("ascii", "replace"),
                                                              hello_proof(secret, nonce).encode("ascii")):
        raise BridgeRefused(DOWN_MESSAGE)
    routes = result.get("routes")
    permissions = result.get("permissions")
    return Hello(
        routes=frozenset(item for item in routes if isinstance(item, str)) if isinstance(routes, list) else frozenset(),
        app=str(result.get("app") or "")[:40],
        a11y=result.get("a11y") is True,
        listener=result.get("listener") is True,
        permissions={str(k): v is True for k, v in permissions.items()} if isinstance(permissions, dict) else {},
        access_version=_access_version(result.get("access_version")),
    )


def _access_version(value: object) -> int | None:
    """`access_version` du hello (A1) : entier positif, sinon None (app 1.23 : absent)."""
    return value if type(value) is int and value >= 0 else None


def _drop_pending(pending: Path, candidate: str) -> None:
    """Efface le fichier en attente seulement s'il porte encore `candidate` (un secret neuf déposé entre-temps reste)."""
    if _read_secret(pending) == candidate:
        pending.unlink(missing_ok=True)


def _adopt(pending: Path, candidate: str) -> None:
    """Écrit le secret VÉRIFIÉ (jamais le fichier en attente tel quel, qui a pu changer pendant le hello), en 600."""
    target = CONFIG_DIR / SECRET_FILE_NAME
    temporary = CONFIG_DIR / (".bridge.%s.tmp" % secrets.token_hex(8))
    descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, stat.S_IRUSR | stat.S_IWUSR)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as handle:
            handle.write(json.dumps({"secret": candidate}) + "\n")
        os.replace(temporary, target)
    except OSError:
        temporary.unlink(missing_ok=True)
        raise
    try:
        os.chmod(target, stat.S_IRUSR | stat.S_IWUSR)
    except OSError:
        pass
    _drop_pending(pending, candidate)
    log.info("pont : secret en attente adopté")


def _handshake() -> Hello | None:
    """Hello signé : d'abord avec le secret en attente s'il y en a un (adoption ou rejet), sinon avec l'adopté."""
    pending = CONFIG_DIR / PENDING_FILE_NAME
    candidate = _read_secret(pending) if pending.exists() else None
    if pending.exists() and candidate is None:
        pending.unlink(missing_ok=True)
        log.warning("pont : secret en attente illisible, effacé")
    current = _current_secret()
    if candidate is not None and candidate == current:
        _drop_pending(pending, candidate)
        candidate = None
    if candidate is not None:
        try:
            hello = _hello_with(candidate)
        except BridgeUnreachable:
            return None                     # rien à juger : le fichier attend
        except BridgeRefused:
            _drop_pending(pending, candidate)
            log.warning("pont : secret en attente refusé (preuve fausse), ancien secret gardé")
        else:
            try:
                _adopt(pending, candidate)
            except OSError:
                log.warning("pont : adoption du secret impossible (écriture), nouvel essai au prochain hello")
                return None
            return hello
    if current is None:
        return None
    try:
        return _hello_with(current)
    except BridgeDown:
        return None


def hello(fresh: bool) -> Hello | None:
    """Dernier hello valable (cache de 10 s si `fresh` est faux), ou None si le pont est injoignable ou refusé."""
    global _state
    with _lock:
        cached = _state["hello"]
        if not fresh and cached is not None and _monotonic() - _state["at"] < HELLO_CACHE_S:
            return cached
    answer = _handshake()        # hors du verrou : un pont figé (15 s) ne met pas les autres appels en file
    reconnected = False
    with _lock:
        if answer is None:
            _state = {**_state, "hello": None, "at": 0.0, "down": True}
        else:
            reconnected = bool(_state.get("down"))
            _state = {**_state, "hello": answer, "at": _monotonic(), "seen": _state["seen"] | answer.routes,
                      "down": False}
    if reconnected:   # 1.48 L3 : un hello réussi APRÈS un échec (le serveur relit alors les notifications une fois)
        for hook in list(_reconnect_hooks):
            try:
                hook()
            except Exception as error:   # un abonné en échec ne casse pas le pont
                log.error("pont : abonné à la reconnexion en échec (%s)", type(error).__name__)
    return answer


_reconnect_hooks: list = []


def on_reconnect(callback) -> None:
    """Rappel appelé (hors verrou) à chaque hello réussi qui suit un échec ; pas au tout premier hello."""
    _reconnect_hooks.append(callback)


# ---------------------------------------------------------------- routes

def _limit(value: object, default: int) -> int:
    try:
        number = int(value)
    except (TypeError, ValueError):
        number = default
    return min(max(number, LIMIT_MIN), LIMIT_MAX)


def _objects(result: object) -> list[dict]:
    return [item for item in result if isinstance(item, dict)] if isinstance(result, list) else []


REDIRECT_CODES = (301, 302, 303, 307, 308)


def _wallpaper_opener():
    """Ouvreur sans proxy ni redirection automatique : chaque saut est vérifié ici avant d'être suivi."""
    return urllib.request.build_opener(urllib.request.ProxyHandler({}), _NoRedirect())


def _check_public(link: str) -> None:
    """Refuse tout lien qui n'est pas https public, puis toute résolution vers une adresse non publique."""
    refusal = policy.wallpaper_refusal(link)
    if refusal:
        raise PhoneError(refusal)
    parts = urllib.parse.urlsplit(link)
    try:
        found = socket.getaddrinfo(parts.hostname, parts.port or 443, type=socket.SOCK_STREAM)
    except (OSError, UnicodeError):
        raise PhoneError("Image du fond d'écran injoignable.")
    if not found or any(policy.host_is_private(str(item[4][0])) for item in found):
        raise PhoneError(policy.WALLPAPER_REFUSAL)


def _download(link: str) -> bytes:
    """Télécharge une image https publique : au plus WALLPAPER_REDIRECTS redirections, chacune https et publique."""
    opener = _wallpaper_opener()
    for _hop in range(WALLPAPER_REDIRECTS + 1):
        _check_public(link)
        try:
            with opener.open(urllib.request.Request(link, method="GET"), timeout=WALLPAPER_TIMEOUT_S) as response:
                data = response.read(WALLPAPER_MAX_BYTES + 1)
        except urllib.error.HTTPError as error:
            location = error.headers.get("Location") if error.code in REDIRECT_CODES and error.headers else None
            if not location:
                raise PhoneError("Image du fond d'écran injoignable.")
            link = urllib.parse.urljoin(link, location)   # le saut suivant est revérifié en haut de boucle
            continue
        except PhoneError:
            raise
        except (urllib.error.URLError, http.client.HTTPException, OSError, ValueError):
            raise PhoneError("Image du fond d'écran injoignable.")
        if len(data) > WALLPAPER_MAX_BYTES:
            raise PhoneError("Image du fond d'écran trop grosse (11 Mo au plus).")
        return data
    raise PhoneError("Image du fond d'écran injoignable : trop de redirections.")


def _wallpaper_bytes(source: str) -> bytes:
    if source.lower().startswith(("http://", "https://")):
        return _download(source)
    if SCHEME.match(source) and not re.match(r"^[A-Za-z]:[\\/]", source):
        raise PhoneError("Lien du fond d'écran refusé : http ou https seulement.")
    path = Path(source)
    try:
        info = path.stat()
    except OSError:
        raise PhoneError("Image du fond d'écran introuvable.")
    if not stat.S_ISREG(info.st_mode):
        raise PhoneError("Le fond d'écran doit être un fichier ordinaire.")
    if info.st_size > WALLPAPER_MAX_BYTES:
        raise PhoneError("Image du fond d'écran trop grosse (11 Mo au plus).")
    with path.open("rb") as handle:
        data = handle.read(WALLPAPER_MAX_BYTES + 1)
    if len(data) > WALLPAPER_MAX_BYTES:
        raise PhoneError("Image du fond d'écran trop grosse (11 Mo au plus).")
    return data


def _request_of(name: str, args: tuple) -> tuple[str, object]:
    """(chemin et requête, corps JSON ou None) de la fonction `name` de phone.py, mêmes arguments."""
    path = ROUTES[name].path
    if name in _NO_BODY:
        return path, None
    if name == "call_log":
        return "%s?limit=%d" % (path, _limit(args[0] if args else 30, 30)), None
    if name == "sms_list":
        return "%s?limit=%d" % (path, _limit(args[0] if args else 50, 50)), None
    if name == "set_volume":
        return path, {"stream": str(args[0]), "level": int(args[1])}
    if name == "torch":
        return path, {"on": bool(args[0])}
    if name == "set_clipboard":
        return path, {"text": str(args[0])}
    if name == "send_sms":
        return path, {"number": str(args[0]), "text": str(args[1])}
    if name == "set_wallpaper":
        image = base64.b64encode(_wallpaper_bytes(str(args[0]))).decode("ascii")
        return path, {"image_base64": image, "lockscreen": bool(args[1]) if len(args) > 1 else False}
    return path, _screen_body(name, args)


def _screen_body(name: str, args: tuple) -> dict:
    """Corps des écritures d'écran (L5), mêmes arguments que la fonction de phone.py sans le jeton du Portal."""
    if name == "tap":
        return {"x": int(args[0]), "y": int(args[1])}
    if name == "swipe":
        return dict(zip(("startX", "startY", "endX", "endY", "duration"), (int(value) for value in args[:5])))
    if name == "type_text":
        text = str(args[0])
        if len(text) > TEXT_MAX_CHARS:
            raise PhoneError("Texte trop long pour une saisie (%d caractères au plus)." % TEXT_MAX_CHARS)
        return {"text": text, "clear": bool(args[1]) if len(args) > 1 else True}
    if name == "press_global":
        return {"action": int(args[0])}
    if name == "press_key":
        return {"key": str(args[0])}
    if name == "open_app":
        return {"package": str(args[0])}
    if name == "open_link":
        return {"link": str(args[0])}
    if name == "call":
        return {"number": str(args[0])}
    if name in _MEDIA_BODIES:
        return _MEDIA_BODIES[name](args)
    if name == "access_open":
        access_id = str(args[0])
        if access_id not in access.BY_ID:
            raise PhoneError("Accès inconnu : %s" % access_id[:40])
        return {"id": access_id}
    raise PhoneError("Route du pont inconnue : %s" % name)


def _text_arg(value: object, what: str, minimum: int = 1, maximum: int = QUERY_MAX) -> str:
    """Texte borné, sans caractère de contrôle ; PhoneError (rien n'est envoyé) sinon. Le texte n'entre jamais dans un message."""
    text = value.strip() if isinstance(value, str) else ""
    if not minimum <= len(text) <= maximum or any(ord(char) < 32 or ord(char) == 127 for char in text):
        raise PhoneError("%s refusé : %d à %d caractères, sans caractère de contrôle." % (what, minimum, maximum))
    return text


def _enum_arg(value: object, allowed: tuple, what: str) -> str:
    if value not in allowed:
        raise PhoneError("%s inconnu (%s)." % (what, ", ".join(allowed)))
    return str(value)


def _int_arg(value: object, low: int, high: int, what: str) -> int:
    if type(value) is not int or not low <= value <= high:
        raise PhoneError("%s hors limites (%d à %d)." % (what, low, high))
    return value


def _clock_body(args: tuple) -> dict:
    """(genre, secondes, heure, minute, étiquette, skip_ui) : les bornes du contrat, avant tout envoi."""
    kind, seconds, hour, minute, label, skip_ui = (*args, *("", 0, 0, 0, "", True)[len(args):])[:6]
    kind = _enum_arg(kind, CLOCK_KINDS, "Genre d'horloge")
    if kind == "timer":
        seconds, hour, minute = _int_arg(seconds, 1, TIMER_SECONDS_MAX, "Durée du minuteur"), 0, 0
    else:
        seconds, hour, minute = 0, _int_arg(hour, 0, 23, "Heure"), _int_arg(minute, 0, 59, "Minute")
    return {"kind": kind, "seconds": seconds, "hour": hour, "minute": minute,
            "label": _text_arg(label, "Étiquette", 0, LABEL_MAX), "skip_ui": bool(skip_ui)}


_MEDIA_BODIES = {
    "media_control": lambda args: {"action": _enum_arg(args[0] if args else None, MEDIA_ACTIONS, "Action")},
    "media_key": lambda args: {"action": "play"},
    "media_search": lambda args: {"query": _text_arg(args[0] if args else None, "Recherche"),
                                  "package": _package_arg(args[1] if len(args) > 1 else "")},
    "maps": lambda args: {"query": _text_arg(args[0] if args else None, "Lieu"),
                          "mode": _enum_arg(args[1] if len(args) > 1 else None, MAPS_MODES, "Mode")},
    "clock": _clock_body,
}


def _package_arg(value: object) -> str:
    text = value.strip() if isinstance(value, str) else ""
    if text and not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+", text):
        raise PhoneError("Nom de paquet refusé.")
    return text


def _result_of(name: str, result: object) -> object:
    if name in ("contacts", "call_log", "sms_list", "notifications"):
        return _objects(result)
    if name in ("battery", "access", "access_open", "media_state", "media_control", "media_search", "media_key",
                "volume_levels", "clock", "maps"):
        return result if isinstance(result, dict) else {}
    if name in ("read_screen", "list_apps", "screenshot"):
        return result   # forme du Portal : phone.py la lit comme celle du Portal
    return None   # écritures : phone.py ne rend rien


def invoke(name: str, *args: object) -> object:
    """Appelle la route du pont de la fonction `name`. BridgeDown : pont inutilisable ; PhoneError : refus du pont."""
    route = ROUTES[name]
    secret = _current_secret()
    if secret is None:
        raise BridgeUnreachable(DOWN_MESSAGE)
    path_query, payload = _request_of(name, args)
    started = _monotonic()
    status = 0
    try:
        status, raw = _exchange(secret, route.method, path_query, payload, route.timeout_s)
        result = _decode(status, raw, name)
    except BridgeDown as error:
        forget()
        log.warning("pont : %s %s en échec (%s, statut %d)", route.method, route.path, type(error).__name__, status)
        raise
    except PhoneError as error:
        log.info("pont : %s %s refusé (statut %d, %s)", route.method, route.path, status,
                 getattr(error, "code", "") or type(error).__name__)
        raise
    log.info("pont : %s %s statut %d en %d ms", route.method, route.path, status, (_monotonic() - started) * 1000)
    return _result_of(name, result)


def call_listed(name: str, *args: object) -> object:
    """Route sans ancien chemin (accès du lot 4) : seulement si un hello valable l'annonce, jamais de repli.

    BridgeUnreachable : pont muet ou refusé ; BridgeUnsupported : app trop ancienne (rien n'est envoyé) ; sinon comme
    `invoke`. Une écriture prend toujours un hello neuf."""
    route = ROUTES[name]
    answer = hello(fresh=route.write)
    if answer is None:
        raise BridgeUnreachable(DOWN_MESSAGE)
    if route.path not in answer.routes:
        raise BridgeUnsupported(UNSUPPORTED_MESSAGE)
    return invoke(name, *args)
