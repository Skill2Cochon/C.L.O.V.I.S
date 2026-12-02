"""Les « mains » de Clovis : tout accès au téléphone passe par ce fichier.

Deux canaux, tous deux locaux au téléphone :
- Portal (service d'accessibilité) pour lire l'écran et toucher les apps, via HTTP sur 127.0.0.1.
- Termux:API pour les notifications, appels, SMS, fond d'écran et réglages courants.

Lot 3 (spec notes internes §5) : réglage serveur `phone_backend`. `termux` = ces deux canaux (ancien moteur), rien
d'autre. `app` (défaut depuis la 1.66) = le pont de l'app Clovis (phone_bridge.py) pour chaque route qu'il annonce dans son hello ; le reste
garde l'ancien chemin. Noms et signatures publiques inchangés.
"""
import base64
import binascii
import json
import logging
import subprocess
import threading
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field, replace

from . import policy, runtime

log = logging.getLogger("clovis.phone")

PORTAL_URL = "http://127.0.0.1:8080"
PORTAL_TIMEOUT_S = 15
TERMUX_TIMEOUT_S = 25

GLOBAL_ACTIONS = {"back": 1, "home": 2, "recents": 3, "notifications": 4}
KEY_CODES = {"enter": 66, "delete": 67, "tab": 61}
SWIPES = {  # fractions de l'écran : (x1, y1, x2, y2)
    "up": (0.5, 0.72, 0.5, 0.28),
    "down": (0.5, 0.28, 0.5, 0.72),
    "left": (0.82, 0.5, 0.18, 0.5),
    "right": (0.18, 0.5, 0.82, 0.5),
}


class PhoneError(Exception):
    """Erreur lisible lors d'une action sur le téléphone."""


class PortalNotFound(PhoneError):
    """Portal a répondu 404 : la route n'existe pas dans la version installée."""


# ---------------------------------------------------------------- moteur du téléphone (lot 3)

_backend = policy.PHONE_APP   # 1.66 : même défaut que le réglage `phone_backend`
_fallback_logged = False


def set_backend(config: object) -> str:
    """Lit `phone_backend` dans la configuration (défaut `app` si absent ou invalide) ; appelé à chaque requête."""
    global _backend
    _backend = policy.setting(config, "phone_backend")
    return _backend


def backend() -> str:
    return _backend


def _fallback(path: str) -> None:
    """Lecture repliée sur l'ancien chemin : dit une fois tant que le pont ne revient pas, route seule."""
    global _fallback_logged
    if not _fallback_logged:
        _fallback_logged = True
        log.warning("pont du téléphone indisponible (%s) : ancien chemin pour les lectures", path)


_route = threading.local()   # chemin pris par le dernier _dispatch de CE fil (lu par read_screen)


def _dispatch(name: str, legacy, *args: object, bridge_args: tuple | None = None) -> object:
    """Aiguillage d'une fonction : ancien chemin en `termux` ; en `app`, pont si la route est dans un hello valable.

    Pont injoignable ou preuve fausse : lecture -> ancien chemin ; écriture déjà vue -> PhoneError, sans repli
    (un SMS ne doit jamais partir deux fois). Erreur signée du pont -> PhoneError telle quelle, sans repli.
    `bridge_args` : arguments donnés au pont quand ils diffèrent de ceux de l'ancien chemin (sans jeton du Portal)."""
    global _fallback_logged
    _route.legacy = False
    if _backend != policy.PHONE_APP:
        return _via_legacy(legacy, *args)
    from . import phone_bridge   # import tardif : phone_bridge importe phone
    route = phone_bridge.ROUTES.get(name)
    if route is None:
        return _via_legacy(legacy, *args)
    hello = phone_bridge.hello(fresh=route.write)   # POST : hello neuf, jamais le cache
    if hello is None:
        if route.write and phone_bridge.seen(route.path):
            raise PhoneError(phone_bridge.DOWN_MESSAGE)
        if not route.write:
            _fallback(route.path)
        return _via_legacy(legacy, *args)
    if route.path not in hello.routes:
        return _via_legacy(legacy, *args)
    try:
        result = phone_bridge.invoke(name, *(args if bridge_args is None else bridge_args))
    except phone_bridge.BridgeDown:
        if route.write:
            raise PhoneError(phone_bridge.DOWN_MESSAGE)
        phone_bridge.forget()
        _fallback(route.path)
        return _via_legacy(legacy, *args)
    _fallback_logged = False
    return result


def _via_legacy(legacy, *args: object) -> object:
    _route.legacy = True
    return legacy(*args)


SCREENSHOT_MAX_BYTES = 12 * 1024 * 1024
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


@dataclass(frozen=True)
class Element:
    """Un élément visible à l'écran, tel que Clovis le voit."""

    index: int
    label: str
    kind: str
    center: tuple[int, int]


@dataclass(frozen=True)
class Screen:
    """Photo textuelle de l'écran à un instant donné."""

    package: str
    activity: str
    elements: tuple[Element, ...]
    width: int
    height: int
    legacy: bool = field(default=False, compare=False)   # lu par l'ancien chemin (Portal/Termux), pas par le pont : ne prouve pas le déverrouillage

    def find(self, index: int) -> Element | None:
        return next((element for element in self.elements if element.index == index), None)

    def describe(self, limit: int = 90) -> str:
        lines = ["App au premier plan : %s" % (self.package or "inconnue")]
        for element in self.elements[:limit]:
            lines.append("[%d] %s « %s »" % (element.index, element.kind, element.label))
        if len(self.elements) > limit:
            lines.append("… %d éléments de plus (fais défiler)" % (len(self.elements) - limit))
        return "\n".join(lines)


# ---------------------------------------------------------------- Portal (écran)

def _portal(token: str, path: str, params: dict | None = None, post: bool = False) -> object:
    url = PORTAL_URL + path
    data = None
    if params and post:
        data = urllib.parse.urlencode(params).encode("utf-8")
    elif params:
        url += "?" + urllib.parse.urlencode(params)
    request = urllib.request.Request(url, data=data, method="POST" if post else "GET")
    request.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(request, timeout=PORTAL_TIMEOUT_S) as response:
            raw = response.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as error:
        if error.code in (401, 403):
            raise PhoneError("Portal refuse le jeton. Relance l'appairage.")
        if error.code == 404:
            raise PortalNotFound("Portal a répondu 404 sur %s" % path)
        raise PhoneError("Portal a répondu %s sur %s" % (error.code, path))
    except (urllib.error.URLError, TimeoutError, ConnectionError):
        raise PhoneError("Portal injoignable. Vérifie que son service d'accessibilité et son serveur HTTP sont activés.")
    try:
        payload = json.loads(raw)
    except json.JSONDecodeError:
        return raw
    if isinstance(payload, dict) and payload.get("status") == "error":
        raise PhoneError("Portal : %s" % (payload.get("error") or payload.get("message") or "erreur"))
    result = payload.get("result", payload) if isinstance(payload, dict) else payload
    if isinstance(result, str) and result[:1] in "[{":
        try:
            return json.loads(result)
        except json.JSONDecodeError:
            return result
    return result


def _portal_alive(token: str) -> bool:
    try:
        _portal(token, "/version")
        return True
    except PhoneError:
        return False


def screen_status(token: str) -> tuple[bool, str]:
    """(écran utilisable, phrase d'aide). Mode `app` : pont prêt et accessibilité de Clovis active, sans jeton du
    Portal ; pont muet ou sans `/v1/state` : Portal, seulement s'il y a un jeton. Mode `termux` : Portal seul."""
    if _backend != policy.PHONE_APP:
        return (bool(token) and _portal_alive(token)), ""
    from . import phone_bridge
    hello = phone_bridge.hello(fresh=False)
    if hello is not None and phone_bridge.ROUTES["read_screen"].path in hello.routes:
        return (True, "") if hello.a11y else (False, phone_bridge.A11Y_MESSAGE)
    return (bool(token) and _portal_alive(token)), ""


def portal_alive(token: str) -> bool:
    if _backend == policy.PHONE_APP:
        return screen_status(token)[0]
    return _portal_alive(token)


def _bounds_center(bounds: object) -> tuple[int, int] | None:
    if isinstance(bounds, str):
        numbers = [int(part) for part in bounds.replace(" ", "").split(",") if part.lstrip("-").isdigit()]
    elif isinstance(bounds, dict):
        numbers = [int(bounds.get(key, 0)) for key in ("left", "top", "right", "bottom")]
    elif isinstance(bounds, (list, tuple)):
        numbers = [int(value) for value in bounds]
    else:
        return None
    if len(numbers) != 4:
        return None
    return ((numbers[0] + numbers[2]) // 2, (numbers[1] + numbers[3]) // 2)


def _flatten(node: object, out: list[Element]) -> None:
    if isinstance(node, list):
        for child in node:
            _flatten(child, out)
        return
    if not isinstance(node, dict):
        return
    center = _bounds_center(node.get("bounds"))
    text = "" if node.get("password") is True else node.get("text")   # pont : un mot de passe n'est jamais lu
    label = str(text or node.get("contentDescription") or node.get("resourceId") or "").strip()
    index = node.get("index")
    kind = str(node.get("className") or node.get("type") or "").split(".")[-1]
    # Portal met le nom de la classe comme texte des conteneurs vides : on les écarte, ce sont du bruit.
    if center and isinstance(index, int) and label and label != kind:
        out.append(Element(index=index, label=label[:120], kind=kind, center=center))
    for key in ("children", "nodes"):
        _flatten(node.get(key), out)


def read_screen(token: str) -> Screen:
    state = _dispatch("read_screen", _portal_state, token, bridge_args=())
    return replace(screen_of(state), legacy=bool(getattr(_route, "legacy", False)))


def _portal_state(token: str) -> object:
    return _portal(token, "/state")


def screen_of(state: object) -> Screen:
    """Screen lu dans un état d'écran : même forme par le Portal et par le pont (fixture, section `screen`)."""
    if not isinstance(state, dict):
        raise PhoneError("Le téléphone n'a pas renvoyé l'état de l'écran.")
    phone = state.get("phone_state") or {}
    device = state.get("device_context") or {}
    size = device.get("screen_bounds") or {}
    elements: list[Element] = []
    _flatten(state.get("a11y_tree"), elements)
    return Screen(
        package=str(phone.get("packageName") or ""),
        activity=str(phone.get("activityName") or phone.get("currentApp") or ""),
        elements=tuple(elements),
        width=int(size.get("width") or 1280),
        height=int(size.get("height") or 2856),
    )


def _portal_tap(token: str, x: int, y: int) -> None:
    _portal(token, "/tap", {"x": x, "y": y}, post=True)


def tap(token: str, x: int, y: int) -> None:
    _dispatch("tap", _portal_tap, token, x, y, bridge_args=(x, y))


def _portal_swipe(token: str, start_x: int, start_y: int, end_x: int, end_y: int, duration: int) -> None:
    _portal(token, "/swipe", {
        "startX": start_x, "startY": start_y, "endX": end_x, "endY": end_y, "duration": duration,
    }, post=True)


def swipe(token: str, screen: Screen, direction: str) -> None:
    if direction not in SWIPES:
        raise PhoneError("Direction inconnue : %s" % direction)
    x1, y1, x2, y2 = SWIPES[direction]
    stroke = (int(x1 * screen.width), int(y1 * screen.height), int(x2 * screen.width), int(y2 * screen.height), 300)
    _dispatch("swipe", _portal_swipe, token, *stroke, bridge_args=stroke)


def _portal_type_text(token: str, text: str, clear: bool) -> None:
    encoded = base64.b64encode(text.encode("utf-8")).decode("ascii")
    _portal(token, "/keyboard/input", {"base64_text": encoded, "clear": str(clear).lower()}, post=True)


def type_text(token: str, text: str, clear: bool = True) -> None:
    _dispatch("type_text", _portal_type_text, token, text, clear, bridge_args=(text, clear))


def _portal_global(token: str, key: str) -> None:
    _portal(token, "/global", {"action": GLOBAL_ACTIONS[key]}, post=True)


def _portal_key(token: str, key: str) -> None:
    _portal(token, "/keyboard/key", {"key_code": KEY_CODES[key]}, post=True)


def press(token: str, key: str) -> None:
    if key in GLOBAL_ACTIONS:
        _dispatch("press_global", _portal_global, token, key, bridge_args=(GLOBAL_ACTIONS[key],))
    elif key in KEY_CODES:
        _dispatch("press_key", _portal_key, token, key, bridge_args=(key,))
    else:
        raise PhoneError("Touche inconnue : %s" % key)


def _portal_packages(token: str) -> object:
    return _portal(token, "/packages")


def list_apps(token: str) -> list[dict]:
    result = _dispatch("list_apps", _portal_packages, token, bridge_args=())
    if isinstance(result, dict):
        result = result.get("packages") or []
    return [app for app in result if isinstance(app, dict)] if isinstance(result, list) else []


def _portal_open_app(token: str, package: str) -> None:
    _portal(token, "/app", {"package": package}, post=True)


def open_app(token: str, package: str) -> None:
    _dispatch("open_app", _portal_open_app, token, package, bridge_args=(package,))


def _portal_open_link(token: str, link: str) -> None:
    _portal(token, "/app/deep-link", {"deepLink": link}, post=True)


def open_link(token: str, link: str) -> None:
    _dispatch("open_link", _portal_open_link, token, link, bridge_args=(link,))


def _portal_screenshot(token: str) -> object:
    return _portal(token, "/screenshot", {"hideOverlay": "true"})


def screenshot(token: str) -> bytes:
    """Capture de l'écran : Portal (`GET /screenshot?hideOverlay=true`, PNG en base64 dans `result`) ou pont
    (`GET /v1/screenshot` : `image` et `packageName` ; un paquet de la liste noire est refusé ici aussi).

    L'image reste en mémoire : jamais écrite sur le disque de Termux, jamais envoyée au modèle ni au journal.
    PortalNotFound si la version installée du Portal n'a pas cette route."""
    result = _dispatch("screenshot", _portal_screenshot, token, bridge_args=())
    if isinstance(result, dict):
        if policy.is_blocked(str(result.get("packageName") or "")):
            raise PhoneError("App protégée à l'écran : Clovis n'en fait pas de capture.")
        result = result.get("result") or result.get("image") or ""
    if not isinstance(result, str) or not result:
        raise PhoneError("Le téléphone n'a pas renvoyé d'image.")
    if len(result) > SCREENSHOT_MAX_BYTES * 4 // 3 + 8:
        raise PhoneError("Capture trop grosse (12 Mo au plus).")
    try:
        data = base64.b64decode(result.strip(), validate=True)
    except (binascii.Error, ValueError):
        raise PhoneError("Capture illisible (base64 invalide).")
    if not data.startswith(PNG_SIGNATURE):
        raise PhoneError("Capture illisible (ce n'est pas une image PNG).")
    if len(data) > SCREENSHOT_MAX_BYTES:
        raise PhoneError("Capture trop grosse (12 Mo au plus).")
    return data


# ---------------------------------------------------------------- Termux:API

def _termux(command: str, *args: str, stdin: str | None = None) -> str:
    if runtime.server_host() == runtime.HOST_APP:
        raise PhoneError("%s : commande Termux indisponible dans le serveur intégré." % command)
    try:
        done = subprocess.run(
            [command, *args], input=stdin, capture_output=True, text=True, timeout=TERMUX_TIMEOUT_S,
        )
    except FileNotFoundError:
        raise PhoneError("Commande %s absente : installe le paquet termux-api." % command)
    except subprocess.TimeoutExpired:
        raise PhoneError("%s n'a pas répondu (permission à accorder sur le téléphone ?)." % command)
    if done.returncode != 0:
        raise PhoneError("%s a échoué : %s" % (command, (done.stderr or done.stdout).strip()[:200]))
    return done.stdout.strip()


def _termux_json(command: str, *args: str) -> object:
    raw = _termux(command, *args)
    try:
        payload = json.loads(raw) if raw else []
    except json.JSONDecodeError:
        raise PhoneError("%s : réponse illisible (%s)" % (command, raw[:120]))
    # Termux:API signale un refus par un objet {"error": ...} avec un code de sortie 0.
    if isinstance(payload, dict) and payload.get("error"):
        if "permission" in str(payload["error"]).lower():
            raise PhoneError(
                "permission manquante pour Termux:API. L'utilisateur doit l'accorder dans "
                "Réglages → Applis → Termux:API → Autorisations (Contacts, Téléphone ou SMS selon le cas).")
        raise PhoneError("%s : %s" % (command, str(payload["error"])[:200]))
    return payload


def _termux_notifications() -> list[dict]:
    items = _termux_json("termux-notification-list")
    return [item for item in items if isinstance(item, dict)] if isinstance(items, list) else []


def _termux_contacts() -> list[dict]:
    items = _termux_json("termux-contact-list")
    return [item for item in items if isinstance(item, dict)] if isinstance(items, list) else []


def _termux_call_log(limit: int = 30) -> list[dict]:
    items = _termux_json("termux-call-log", "-l", str(limit))
    return [item for item in items if isinstance(item, dict)] if isinstance(items, list) else []


def _termux_sms_list(limit: int = 50) -> list[dict]:
    items = _termux_json("termux-sms-list", "-l", str(limit), "-t", "all")
    return [item for item in items if isinstance(item, dict)] if isinstance(items, list) else []


def _termux_send_sms(number: str, text: str) -> None:
    _termux("termux-sms-send", "-n", number, text)


def _termux_set_wallpaper(source: str, lockscreen: bool = False) -> None:
    flag = "-u" if source.startswith(("http://", "https://")) else "-f"
    args = [flag, source] + (["-l"] if lockscreen else [])
    _termux("termux-wallpaper", *args)


def _termux_battery() -> dict:
    status = _termux_json("termux-battery-status")
    return status if isinstance(status, dict) else {}


def _termux_set_volume(stream: str, level: int) -> None:
    _termux("termux-volume", stream, str(level))


def _termux_torch(on: bool) -> None:
    _termux("termux-torch", "on" if on else "off")


def _termux_set_clipboard(text: str) -> None:
    _termux("termux-clipboard-set", stdin=text)


# ---------------------------------------------------------------- façade (aiguillée par phone_backend)

def notifications() -> list[dict]:
    return _dispatch("notifications", _termux_notifications)


def contacts() -> list[dict]:
    return _dispatch("contacts", _termux_contacts)


def call_log(limit: int = 30) -> list[dict]:
    """Derniers appels : entrées {date, duration, name, phone_number, sim_id, type} (type MISSED, INCOMING…)."""
    return _dispatch("call_log", _termux_call_log, limit)


def sms_list(limit: int = 50) -> list[dict]:
    """Derniers SMS, reçus et envoyés : entrées {address, body, number, read, received, threadid, type}."""
    return _dispatch("sms_list", _termux_sms_list, limit)


def _termux_call(number: str) -> None:
    _termux("termux-telephony-call", number)


def call(number: str) -> None:
    _dispatch("call", _termux_call, number)


def send_sms(number: str, text: str) -> None:
    _dispatch("send_sms", _termux_send_sms, number, text)


def set_wallpaper(source: str, lockscreen: bool = False) -> None:
    _dispatch("set_wallpaper", _termux_set_wallpaper, source, lockscreen)


def battery() -> dict:
    return _dispatch("battery", _termux_battery)


def set_volume(stream: str, level: int) -> None:
    _dispatch("set_volume", _termux_set_volume, stream, level)


def torch(on: bool) -> None:
    _dispatch("torch", _termux_torch, on)


def set_clipboard(text: str) -> None:
    _dispatch("set_clipboard", _termux_set_clipboard, text)


# ---------------------------------------------------------------- 1.52 : musique, volume lu, horloge, guidage
# Aucun ancien chemin : Termux:API est retiré. En moteur `termux`, ou avec une app qui ne sert pas encore la route
# (hello sans le chemin), `_dispatch` appelle `_app_only` : phrase claire, rien n'est envoyé.

APP_ONLY_MESSAGE = "Cette action est réservée au moteur Application Clovis (app à jour)."


def _app_only(*args: object) -> object:
    raise PhoneError(APP_ONLY_MESSAGE)


def media_state() -> dict:
    """Session média active : {active, state, package, app, title, artist, position_s, duration_s}. Rien ne joue = 200
    `active: false`. `title` et `artist` partent au serveur pour être dits ; jamais journalisés."""
    return _dispatch("media_state", _app_only)


def media_control(action: str) -> dict:
    """play, pause, toggle, next, previous (TransportControls : aucun écran, permis verrouillé) -> {state, package}."""
    return _dispatch("media_control", _app_only, action)


def media_search(query: str, package: str = "") -> dict:
    """Lance une recherche musicale (session active, sinon intention) -> {via, package}. `package` vide = réglage."""
    return _dispatch("media_search", _app_only, query, package)


def media_key() -> dict:
    """Touche Lecture envoyée à la dernière app de musique (1.61, `POST /v1/media/key`) -> {via: key}. Seulement après un
    409 `no_media` sur `play`, et seulement si le hello annonce la route (voir `agent_media.media`)."""
    return _dispatch("media_key", _app_only)


def volume_levels() -> dict:
    """Niveaux de volume : {music, ring, alarm}, chacun {level, max} (lecture seule). Une app 1.51 annonce `/v1/volume`
    mais seulement en POST : sans `/v1/media` dans le hello (marque d'une app 1.52), rien n'est envoyé."""
    if _backend == policy.PHONE_APP:
        from . import phone_bridge   # import tardif : phone_bridge importe phone
        hello = phone_bridge.hello(fresh=False)
        if hello is not None and "/v1/media" not in hello.routes:
            raise PhoneError(APP_ONLY_MESSAGE)
    return _dispatch("volume_levels", _app_only)


def clock(kind: str, seconds: int = 0, hour: int = 0, minute: int = 0, label: str = "", skip_ui: bool = True) -> dict:
    """Minuteur (`timer`, secondes) ou alarme (`alarm`, heure et minute) -> {kind}. `skip_ui` : sans ouvrir l'Horloge."""
    return _dispatch("clock", _app_only, kind, seconds, hour, minute, label, skip_ui)


def maps(query: str, mode: str) -> dict:
    """Guidage Maps vers un lieu (mode d, w, b ou l) -> {via: maps | geo}. La recherche d'un lieu passe par open_link."""
    return _dispatch("maps", _app_only, query, mode)
