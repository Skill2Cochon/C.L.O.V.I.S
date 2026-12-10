"""Topo autonome (version A) : météo sur 3 jours par Open-Meteo. Bibliothèque standard seule.

Deux hôtes EXACTS, en HTTPS : `geocoding-api.open-meteo.com` (nom de ville -> coordonnées) puis `api.open-meteo.com`
(prévisions). Aucune donnée personnelle ne part : le nom de la ville, puis les coordonnées de cette ville. Aucune clé, aucun
en-tête d'identité. Aucune redirection suivie, délai court, taille bornée. Le transport est injectable : les tests ne font
aucune requête. Open-Meteo : usage non commercial, données sous licence CC-BY 4.0 (attribution à garder dans la documentation).
"""
from __future__ import annotations

import http.client
import json
import logging
import re
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from typing import Callable

log = logging.getLogger("clovis.topo")

GEOCODE_HOST, FORECAST_HOST = "geocoding-api.open-meteo.com", "api.open-meteo.com"
HOSTS = frozenset({GEOCODE_HOST, FORECAST_HOST})
TIMEOUT_S = 6.0
MAX_BYTES = 64 * 1024
DAYS = 3
CITY_RE = re.compile(r"^[^\W\d_](?:[^\W\d_]|['’ .-]){0,59}$")
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
Transport = Callable[[str, float, int], "tuple[int, bytes]"]   # (url, délai, taille max) -> (statut, corps)

WMO = {0: "ciel dégagé", 1: "plutôt dégagé", 2: "partiellement nuageux", 3: "couvert", 45: "brouillard", 48: "brouillard givrant",
       51: "bruine légère", 53: "bruine", 55: "bruine forte", 56: "bruine verglaçante", 57: "bruine verglaçante forte",
       61: "pluie faible", 63: "pluie", 65: "pluie forte", 66: "pluie verglaçante", 67: "pluie verglaçante forte",
       71: "neige faible", 73: "neige", 75: "neige forte", 77: "grains de neige", 80: "averses faibles", 81: "averses",
       82: "averses violentes", 85: "averses de neige", 86: "fortes averses de neige", 95: "orage", 96: "orage avec grêle",
       99: "orage violent avec grêle"}


@dataclass(frozen=True)
class WeatherDay:
    jour: str
    ville: str
    tmin: int
    tmax: int
    pluie_pct: int | None
    resume: str

    def as_dict(self) -> dict:
        return {"jour": self.jour, "ville": self.ville, "tmin": self.tmin, "tmax": self.tmax,
                "pluie_pct": self.pluie_pct, "resume": self.resume}


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):   # noqa: D102
        return None   # le 30x est rendu tel quel, jamais suivi


_OPENER = urllib.request.build_opener(_NoRedirect)


def http_get(url: str, timeout: float = TIMEOUT_S, max_bytes: int = MAX_BYTES) -> tuple[int, bytes]:
    """GET HTTPS réel. Hôte hors des deux permis, schéma autre que https, port ou identifiants dans l'adresse : OSError, sans
    aucune requête. Corps plus long que `max_bytes` : OSError."""
    parts = urllib.parse.urlsplit(url)
    if (parts.scheme != "https" or parts.hostname not in HOSTS or parts.port is not None or parts.username is not None
            or "@" in parts.netloc):
        raise OSError("hôte non permis")
    request = urllib.request.Request(url, headers={"Accept": "application/json"}, method="GET")
    try:
        with _OPENER.open(request, timeout=timeout) as response:  # noqa: S310 (hôte contrôlé ci-dessus)
            body = response.read(max_bytes + 1)
            status = response.status
    except urllib.error.HTTPError as error:
        try:
            return error.code, b""
        finally:
            error.close()
    if len(body) > max_bytes:
        raise OSError("réponse trop longue")
    return status, body


def valid_city(text: object) -> str:
    """Nom de ville propre (60 caractères au plus, lettres seulement, espaces, tiret, apostrophe, point) ou « »."""
    value = " ".join(str(text or "").split())
    return value if CITY_RE.fullmatch(value) else ""


def _json(status: int, body: bytes) -> dict | None:
    if status != 200:
        return None
    try:
        data = json.loads(body.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        return None
    return data if isinstance(data, dict) else None


# Langue des noms de lieux demandée à Open-Meteo (code de langue de l'interface -> code ISO 639-1 de l'API).
GEO_LANGUAGE = {"en": "en", "fr": "fr", "es": "es", "pt-BR": "pt", "hi": "hi", "id": "id", "zh-CN": "zh", "ru": "ru",
                "de": "de", "ja": "ja"}


def _number(value: object) -> float | None:
    return float(value) if isinstance(value, (int, float)) and not isinstance(value, bool) else None


def geocode(city: str, transport: Transport, lang: str = "fr") -> tuple[str, float, float] | None:
    """(nom, latitude, longitude) du premier résultat, ou None. Seul le nom de la ville est envoyé."""
    name = valid_city(city)
    if not name:
        return None
    query = urllib.parse.urlencode({"name": name, "count": "1", "language": GEO_LANGUAGE.get(lang, "en"), "format": "json"})
    try:
        data = _json(*transport(f"https://{GEOCODE_HOST}/v1/search?{query}", TIMEOUT_S, MAX_BYTES))
    except (OSError, ValueError, http.client.HTTPException):
        return None
    results = data.get("results") if data else None
    first = results[0] if isinstance(results, list) and results and isinstance(results[0], dict) else None
    if first is None:
        return None
    lat, lon = _number(first.get("latitude")), _number(first.get("longitude"))
    if lat is None or lon is None or not (-90 <= lat <= 90 and -180 <= lon <= 180):
        return None
    label = valid_city(first.get("name")) or name
    return label, lat, lon


def forecast(city: str, transport: Transport | None = None, lang: str = "fr") -> tuple[WeatherDay, ...] | None:
    """Prévisions du jour et des 2 jours suivants pour `city`, ou None (ville inconnue, réseau, réponse illisible)."""
    send = transport or http_get
    place = geocode(city, send, lang)
    if place is None:
        return None
    name, lat, lon = place
    query = urllib.parse.urlencode({
        "latitude": f"{lat:.2f}", "longitude": f"{lon:.2f}", "timezone": "auto", "forecast_days": str(DAYS),
        "daily": "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"})
    try:
        data = _json(*send(f"https://{FORECAST_HOST}/v1/forecast?{query}", TIMEOUT_S, MAX_BYTES))
    except (OSError, ValueError, http.client.HTTPException):
        return None
    daily = data.get("daily") if data else None
    if not isinstance(daily, dict):
        return None
    columns = [daily.get(key) for key in ("time", "weather_code", "temperature_2m_max", "temperature_2m_min",
                                          "precipitation_probability_max")]
    if not all(isinstance(c, list) for c in columns) or not columns[0]:
        return None
    days = []
    for i, date in enumerate(columns[0][:DAYS]):
        if not isinstance(date, str) or not DATE_RE.fullmatch(date) or any(i >= len(c) for c in columns):
            return None
        code, tmax, tmin, rain = columns[1][i], _number(columns[2][i]), _number(columns[3][i]), _number(columns[4][i])
        if tmax is None or tmin is None:
            return None
        pct = None if rain is None else max(0, min(100, round(rain)))
        days.append(WeatherDay(date, name, round(tmin), round(tmax), pct, WMO.get(code, "temps variable")
                               if isinstance(code, int) and not isinstance(code, bool) else "temps variable"))
    return tuple(days) or None


def weather_kind(code: object) -> str:
    """2.17 : catégorie visuelle simple du code WMO pour le compagnon Kumo (`sun`, `partly`, `cloudy`, `fog`, `rain`, `snow`, `storm`)."""
    if not isinstance(code, int) or isinstance(code, bool):
        return "cloudy"
    if code in (0, 1):
        return "sun"
    if code == 2:
        return "partly"
    if code in (45, 48):
        return "fog"
    if code in (95, 96, 99):
        return "storm"
    if code in (71, 73, 75, 77, 85, 86):
        return "snow"
    if 51 <= code <= 67 or 80 <= code <= 82:
        return "rain"
    return "cloudy"


def kind_from_summary(text: object) -> str:
    """2.17 : déduit `weather_kind` depuis un libellé météo FR/EN de carte (repli hors ligne)."""
    s = str(text or "").strip().lower()
    if not s:
        return "cloudy"
    if any(w in s for w in ("orage", "grêle", "grele", "storm", "thunder", "lightning")):
        return "storm"
    if any(w in s for w in ("neige", "snow", "sleet")):
        return "snow"
    if any(w in s for w in ("pluie", "bruine", "averse", "rain", "drizzle", "shower")):
        return "rain"
    if any(w in s for w in ("brouillard", "brume", "fog", "mist")):
        return "fog"
    if any(w in s for w in ("partiellement", "partly", "éclairc", "eclairc")):
        return "partly"
    if any(w in s for w in ("dégagé", "degage", "soleil", "ensoleil", "clear", "sun")):
        return "sun"
    return "cloudy"


def current(city: str, transport: Transport | None = None, lang: str = "fr") -> dict | None:
    """2.17 : météo instantanée Open-Meteo pour la synchronisation visuelle du compagnon Kumo (`kind`, `wmo`, `temp`, `day`, `label`)."""
    send = transport or http_get
    place = geocode(city, send, lang)
    if place is None:
        return None
    _, lat, lon = place
    query = urllib.parse.urlencode({
        "latitude": f"{lat:.2f}", "longitude": f"{lon:.2f}", "timezone": "auto",
        "current": "weather_code,temperature_2m,is_day",
    })
    try:
        data = _json(*send(f"https://{FORECAST_HOST}/v1/forecast?{query}", TIMEOUT_S, MAX_BYTES))
    except (OSError, ValueError, http.client.HTTPException):
        return None
    cur = data.get("current") if data else None
    if not isinstance(cur, dict):
        return None
    raw_code = cur.get("weather_code")
    code = raw_code if isinstance(raw_code, int) and not isinstance(raw_code, bool) else -1
    temp = _number(cur.get("temperature_2m"))
    is_day = cur.get("is_day")
    day = bool(is_day) if isinstance(is_day, (int, bool)) else True
    return {
        "kind": weather_kind(code),
        "wmo": code,
        "temp": round(temp) if temp is not None else None,
        "day": day,
        "label": WMO.get(code, "temps variable"),
    }
