"""Topo autonome A : météo Open-Meteo. Transport injecté : AUCUNE requête réseau n'est faite par ces tests."""
from __future__ import annotations

import json
import urllib.error
import urllib.parse

import pytest

from clovis import topo_weather

GEO = {"results": [{"name": "Liège", "latitude": 50.6326, "longitude": 5.5797, "country": "Belgique"}]}
FORECAST = {"daily": {"time": ["2026-12-02", "2026-12-03", "2026-12-04"], "weather_code": [61, 0, 95],
                      "temperature_2m_max": [9.4, 6.0, 8.5], "temperature_2m_min": [3.2, 1.0, 4.0],
                      "precipitation_probability_max": [40, 0, None]}}


class Wire:
    """Faux transport : répond selon l'hôte et garde chaque adresse demandée."""

    def __init__(self, geo=GEO, forecast=FORECAST, status=200) -> None:
        self.geo, self.forecast, self.status, self.urls = geo, forecast, status, []

    def __call__(self, url: str, timeout: float, max_bytes: int):
        self.urls.append((url, timeout, max_bytes))
        host = urllib.parse.urlsplit(url).hostname
        data = self.geo if host == topo_weather.GEOCODE_HOST else self.forecast
        return self.status, json.dumps(data).encode()


def test_three_days_with_french_summaries():
    wire = Wire()
    days = topo_weather.forecast("Liège", wire)
    assert [(d.jour, d.tmin, d.tmax, d.pluie_pct, d.resume) for d in days] == [
        ("2026-12-02", 3, 9, 40, "pluie faible"), ("2026-12-03", 1, 6, 0, "ciel dégagé"), ("2026-12-04", 4, 8, None, "orage")]
    assert {d.ville for d in days} == {"Liège"}


def test_only_the_two_exact_hosts_https_and_only_the_city_is_sent():
    wire = Wire()
    topo_weather.forecast("Liège", wire)
    assert [urllib.parse.urlsplit(u).hostname for u, _, _ in wire.urls] == ["geocoding-api.open-meteo.com", "api.open-meteo.com"]
    assert all(u.startswith("https://") for u, _, _ in wire.urls)
    geo_query = urllib.parse.parse_qs(urllib.parse.urlsplit(wire.urls[0][0]).query)
    assert geo_query["name"] == ["Liège"] and set(geo_query) == {"name", "count", "language", "format"}
    fc_query = urllib.parse.parse_qs(urllib.parse.urlsplit(wire.urls[1][0]).query)
    assert set(fc_query) == {"latitude", "longitude", "timezone", "forecast_days", "daily"}
    assert fc_query["latitude"] == ["50.63"] and fc_query["longitude"] == ["5.58"]   # coordonnées de la ville, arrondies
    assert all(timeout <= 10 and max_bytes <= 128 * 1024 for _, timeout, max_bytes in wire.urls)   # délai court, taille bornée


@pytest.mark.parametrize("city", ["", "a@b.example", "0475123456", "Liège 4000 rue du Pont", "x" * 80, "Liège\nPOST /", "<script>"])
def test_an_unclean_city_sends_nothing(city):
    wire = Wire()
    assert topo_weather.forecast(city, wire) is None and wire.urls == []


@pytest.mark.parametrize("wire", [
    Wire(geo={"results": []}), Wire(geo={}), Wire(geo={"results": [{"name": "X", "latitude": 999, "longitude": 1}]}),
    Wire(forecast={}), Wire(forecast={"daily": {"time": ["2026-12-02"]}}), Wire(status=500),
    Wire(forecast={"daily": {"time": ["pas une date"], "weather_code": [1], "temperature_2m_max": [1],
                             "temperature_2m_min": [0], "precipitation_probability_max": [0]}}),
    Wire(forecast={"daily": {"time": ["2026-12-02"], "weather_code": [1], "temperature_2m_max": ["chaud"],
                             "temperature_2m_min": [0], "precipitation_probability_max": [0]}}),
])
def test_bad_answers_give_no_weather(wire):
    assert topo_weather.forecast("Liège", wire) is None


def test_network_error_and_oversized_answer_give_no_weather():
    def down(url, timeout, max_bytes):
        raise OSError("coupé")
    assert topo_weather.forecast("Liège", down) is None

    def junk(url, timeout, max_bytes):
        return 200, b"\xff\xfe pas du json"
    assert topo_weather.forecast("Liège", junk) is None


# ---------------------------------------------------------------- transport réel : refus avant toute requête
class NoRequest:
    def open(self, *args, **kwargs):
        raise AssertionError("aucune requête ne devait partir")


@pytest.mark.parametrize("url", [
    "https://evil.example/v1/search", "http://api.open-meteo.com/v1/forecast", "https://api.open-meteo.com.evil.example/x",
    "https://evil.example@api.open-meteo.com/x", "https://api.open-meteo.com:8443/x", "https://open-meteo.com/x",
    "https://customer-api.open-meteo.com/x", "ftp://api.open-meteo.com/x", "https://geocoding-api.open-meteo.com@evil.example/"])
def test_http_get_refuses_other_hosts_before_any_request(monkeypatch, url):
    monkeypatch.setattr(topo_weather, "_OPENER", NoRequest())
    with pytest.raises(OSError):
        topo_weather.http_get(url)


class Response:
    def __init__(self, body: bytes, status: int = 200) -> None:
        self.body, self.status = body, status

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def read(self, size: int = -1):
        return self.body[:size] if size >= 0 else self.body


class Opener:
    def __init__(self, result) -> None:
        self.result, self.requests = result, []

    def open(self, request, timeout=None):
        self.requests.append((request.full_url, request.get_method(), dict(request.header_items()), timeout))
        if isinstance(self.result, Exception):
            raise self.result
        return self.result


def test_http_get_sends_a_plain_get_with_short_timeout_and_no_identity(monkeypatch):
    opener = Opener(Response(b'{"ok": 1}'))
    monkeypatch.setattr(topo_weather, "_OPENER", opener)
    assert topo_weather.http_get("https://api.open-meteo.com/v1/forecast?latitude=1") == (200, b'{"ok": 1}')
    (url, verb, headers, timeout), = opener.requests
    assert verb == "GET" and timeout <= 10 and set(headers) == {"Accept"}


def test_http_get_never_follows_a_redirect(monkeypatch):
    redirect = urllib.error.HTTPError("https://api.open-meteo.com/x", 302, "Found", {"Location": "https://evil.example/"}, None)
    monkeypatch.setattr(topo_weather, "_OPENER", Opener(redirect))
    assert topo_weather.http_get("https://api.open-meteo.com/x") == (302, b"")
    assert topo_weather.forecast("Liège", topo_weather.http_get) is None


def test_the_redirect_handler_refuses_every_redirect():
    handler = topo_weather._NoRedirect()
    assert handler.redirect_request(None, None, 302, "Found", {}, "https://evil.example/") is None


def test_http_get_bounds_the_size(monkeypatch):
    monkeypatch.setattr(topo_weather, "_OPENER", Opener(Response(b"x" * 5000)))
    with pytest.raises(OSError):
        topo_weather.http_get("https://api.open-meteo.com/x", 5.0, 1000)
