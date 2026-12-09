"""1.51 : aiguillage des routes /api/topo/* vers `TopoDesk`. Aucune logique ici, seulement la validation des corps.

GET  state, file?date=AAAA-MM-JJ
POST fetch, decide, taken, played, accept
POST essai (topo autonome, version A : route de TEST) : lance la fabrication du script en mémoire dans un fil d'arrière-plan
     et rend tout de suite `202` + l'état et des NOMBRES, jamais le script ni un texte ; `409` si une fabrication tourne déjà,
     `200` si rien n'est à faire (script déjà écrit, 2 tentatives prises) ; on relit l'état en rappelant la route ;
     corps `{date?, city?, now_local?, mode?, excluded?, format?, length?}` ; `date` = aujourd'hui ou demain (jour du serveur).
`handle` rend `(statut, charge utile)`, `(HANDLED, {})` quand la route a écrit elle-même sa réponse (le MP3), ou None si
le chemin n'est pas une route du topo. Appelé après le contrôle de la clé d'appairage et de l'hôte (`ClovisHandler`).
"""
from __future__ import annotations

import logging
import re
from datetime import date as Date, datetime, timedelta
from urllib.parse import parse_qs

from . import llm, topo_city, topo_formats, topo_maker, topo_quota, topo_rules, topo_weather
from .topo import TopoDesk

log = logging.getLogger("clovis.topo")

PREFIX = "/api/topo/"
HANDLED = -1
CHUNK = 64 * 1024
CAUSES = ("ecran", "minuteur", "demande")
VIAS = ("notification", "parle")
RANGE_RE = re.compile(r"^bytes=(\d+)-$")
SHA_RE = re.compile(r"^[0-9a-f]{64}$")
QUIET_MAX = 64
INVALID = (400, {"error": "corps invalide"})
Reply = "tuple[int, dict]"
ESSAI_KEYS = frozenset({"date", "city", "now_local", "mode", "excluded", "format", "length"})
MAKER_FACTORY = None   # injectable : (desk, handler) -> TopoMaker | None ; défaut `shared_maker(desk, handler.google)`
_made: "tuple[int, topo_maker.TopoMaker] | None" = None   # le fabricant du serveur : en mémoire, comme son script


def valid_date(value: object) -> bool:
    if not isinstance(value, str) or not re.fullmatch(r"\d{4}-\d{2}-\d{2}", value):
        return False
    try:
        Date.fromisoformat(value)
    except ValueError:
        return False
    return True


def _now_local(value: object) -> "datetime | None":
    if not isinstance(value, str) or len(value) > 40:
        return None
    try:
        moment = datetime.fromisoformat(value)
    except ValueError:
        return None
    return moment if moment.tzinfo is not None and moment.utcoffset() is not None else None


def _facts(value: object) -> "dict | None":
    if not isinstance(value, dict) or value.get("ringer") not in topo_rules.RINGERS:
        return None
    if not all(type(value.get(key)) is bool for key in ("dnd", "call", "music", "volume_zero")):
        return None
    quiet = value.get("copilot_quiet", "")
    if not isinstance(quiet, str) or len(quiet) > QUIET_MAX:
        return None
    return {"ringer": value["ringer"], "dnd": value["dnd"], "call": value["call"], "music": value["music"],
            "volume_zero": value["volume_zero"], "copilot_quiet": quiet}


def _fetch(desk: TopoDesk, body: dict) -> "tuple[int, dict]":
    cause = body.get("cause")
    if cause not in CAUSES:
        return INVALID
    now = None
    if body.get("now_local") is not None:
        now = _now_local(body["now_local"])
        if now is None:
            return INVALID
        if not desk.clock_ok(now):
            return 400, {"error": "horloge"}
    return desk.fetch(cause, now)


def _decide(desk: TopoDesk, body: dict) -> "tuple[int, dict]":
    trigger, facts, now = body.get("trigger"), _facts(body.get("facts")), _now_local(body.get("now_local"))
    if trigger not in topo_rules.TRIGGERS or facts is None or now is None:
        return INVALID
    if not desk.clock_ok(now):
        return 400, {"error": "horloge"}
    return 200, desk.decide(trigger, facts, now)


def _date_sha(body: dict) -> "tuple[str, str] | None":
    date, sha = body.get("date"), body.get("sha256")
    return (date, sha) if valid_date(date) and isinstance(sha, str) and SHA_RE.fullmatch(sha) else None


def _post(desk: TopoDesk, route: str, body: dict) -> "tuple[int, dict] | None":
    if route == "play_now":
        return desk.play_now(force=body.get("force") is True)
    if route == "fetch":
        return _fetch(desk, body)
    if route == "decide":
        return _decide(desk, body)
    pair = _date_sha(body)
    if route not in ("taken", "played", "accept"):
        return None
    if pair is None:
        return INVALID
    if route == "taken":
        return desk.taken(*pair)
    if route == "played":
        return desk.played(body)
    if body.get("via") not in VIAS:
        return INVALID
    return desk.accept(pair[0], pair[1], body["via"])


def _send_file(desk: TopoDesk, query: str, handler: object) -> "tuple[int, dict]":
    date = (parse_qs(query).get("date") or [""])[0]
    if not valid_date(date):
        return 400, {"error": "date invalide"}
    path = desk.file_path(date)
    if path is None:
        return 404, {"error": "inconnu"}
    try:
        size = path.stat().st_size
    except OSError:
        return 404, {"error": "inconnu"}
    header = handler.headers.get("Range")
    start = 0
    if header is not None:
        match = RANGE_RE.fullmatch(header.strip())
        if match is None or int(match.group(1)) >= size:
            _plain(handler, 416, {"Content-Range": f"bytes */{size}"})
            return HANDLED, {}
        start = int(match.group(1))
    try:
        stream = path.open("rb")
    except OSError:
        return 404, {"error": "inconnu"}
    with stream:
        wav = stream.read(4) == b"RIFF"   # 19.1 : repli WAV gardé sous le nom `.mp3`
        stream.seek(start)
        handler.send_response(206 if header is not None else 200)
        handler.send_header("Content-Type", "audio/wav" if wav else "audio/mpeg")
        handler.send_header("Content-Length", str(size - start))
        handler.send_header("Accept-Ranges", "bytes")
        if header is not None:
            handler.send_header("Content-Range", f"bytes {start}-{size - 1}/{size}")
        handler.send_header("X-Topo-Sha256", desk.card_sha(date))
        handler.send_header("Cache-Control", "no-store")
        handler.send_header("X-Content-Type-Options", "nosniff")
        handler.end_headers()
        try:
            while True:
                block = stream.read(CHUNK)
                if not block:
                    break
                handler.wfile.write(block)
        except (BrokenPipeError, ConnectionResetError, OSError):
            log.info("topo : envoi interrompu par l'app")
    return HANDLED, {}


def shared_maker(desk: TopoDesk, hub: object) -> "topo_maker.TopoMaker | None":
    """Le fabricant UNIQUE du serveur (route d'essai et topo autonome), branché sur le compte Google (`GoogleHub`), le carnet
    d'adresses et le modèle choisi.

    Le carnet est relu à CHAQUE collecte (`contacts_ok` est une fonction) ; le compteur d'appels du jour est unique au serveur
    (`topo_quota.shared`, fichier dans le dossier du bureau topo) : un nouveau fabricant ne le remet jamais à zéro."""
    global _made
    auth = getattr(hub, "auth", None)
    if auth is None:
        return None
    if _made is None or _made[0] != id(auth):
        def contacts_ok() -> bool:
            addresses = getattr(hub, "_addresses", None)
            try:
                return bool(addresses and addresses())
            except Exception:  # noqa: BLE001 (carnet illisible : aucune brève)
                return False
        _made = (id(auth), topo_maker.TopoMaker(auth, desk._config, llm.chat_json_config, None, hub._known_sender,
                                                contacts_ok, llm.has_key, clock=desk._clock,
                                                quota=topo_quota.shared(desk.dir, desk._clock)))
    return _made[1]


def _essai(desk: TopoDesk, body: dict, handler: object) -> "tuple[int, dict]":
    """Route de test de la version A. Rend l'état et des nombres seulement (cahier § 12 « Version A »)."""
    if set(body) - ESSAI_KEYS:
        return INVALID
    raw_now = body.get("now_local")
    now = _now_local(raw_now) if raw_now is not None else desk._now_local()
    day = body.get("date")
    if now is None or (day is not None and not valid_date(day)):
        return INVALID
    server_today = desk._now_local().date()
    if day is not None and Date.fromisoformat(day) not in (server_today, server_today + timedelta(days=1)):
        return INVALID   # aujourd'hui ou demain seulement : une date de plus n'ouvre jamais de budget de plus
    city = topo_weather.valid_city(body.get("city"))
    mode = body.get("mode", "duo")
    fmt = body.get("format", "analyse")
    lng = body.get("length", "defaut")
    excluded = body.get("excluded", [])
    if (body.get("city") not in (None, "") and not city) or mode not in ("duo", "solo"):
        return INVALID
    if fmt not in topo_formats.FORMATS or lng not in topo_formats.LENGTHS:
        return INVALID
    if not isinstance(excluded, list) or len(excluded) > topo_city.EXCLUDE_MAX or not all(
            topo_city.valid_term(item) == item for item in excluded):
        return INVALID
    maker = (MAKER_FACTORY or (lambda d, h: shared_maker(d, getattr(h, "google", None))))(desk, handler)
    if maker is None:
        return 503, {"error": "google indisponible"}
    date = Date.fromisoformat(day) if day else now.date()
    outcome, state = maker.start(date, city, now, tuple(excluded), mode, format=fmt, length=lng)
    view = maker.view(date.isoformat())
    view["code"] = state.code   # « en_cours » et « tentatives » ne sont pas gardés dans l'état du jour
    return {"started": 202, "busy": 409}.get(outcome, 200), view


def _plain(handler: object, status: int, headers: dict) -> None:
    handler.send_response(status)
    for name, value in headers.items():
        handler.send_header(name, value)
    handler.send_header("Content-Length", "0")
    handler.send_header("Cache-Control", "no-store")
    handler.end_headers()


def handle(desk: "TopoDesk | None", method: str, path: str, query: str = "", body: "dict | None" = None,
           handler: object = None) -> "tuple[int, dict] | None":
    if not path.startswith(PREFIX):
        return None
    if desk is None:
        return 503, {"error": "topo indisponible"}
    route = path[len(PREFIX):]
    if method == "GET":
        if route == "state":
            return 200, desk.state_view()
        if route == "brief":   # 2.10 : cartes visuelles du topo (priv\u00e9 : titres d'agenda, exp\u00e9diteurs) ; la cl\u00e9 d'appairage est d\u00e9j\u00e0 contr\u00f4l\u00e9e
            return 200, desk.brief_view()
        if route == "file" and handler is not None:
            return _send_file(desk, query, handler)
        return 404, {"error": "inconnu"}
    if route == "essai":
        return _essai(desk, body or {}, handler)
    reply = _post(desk, route, body or {})
    return reply if reply is not None else (404, {"error": "inconnu"})


def install_auto(desk: TopoDesk, hub: object) -> TopoDesk:
    """19.4 : pose le topo autonome sur le bureau et rend le bureau. Repli automatique sur les voix locales Android
    quand aucune clé Gemini n'est configurée ou si Gemini échoue. Un échec ne coûte que le topo autonome."""
    try:
        from . import topo_drive, topo_engine, topo_local, topo_morning
        local = topo_local.LocalScriptEngine()

        def choose_engine(config: dict):
            primary = topo_engine.choose(config, directory=desk.dir)
            return topo_local.FallbackEngine(primary, local) if primary is not None else local

        desk.auto = topo_morning.TopoMorning(desk, hub, lambda: shared_maker(desk, hub),
                                             choose_engine,
                                             lambda: topo_drive.DriveShelf(hub.auth), desk._clock, desk._mono)
    except Exception as error:  # noqa: BLE001
        log.warning("topo auto : non installé (%s)", type(error).__name__)
    return desk
