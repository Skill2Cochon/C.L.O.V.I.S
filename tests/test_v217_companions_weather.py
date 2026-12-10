"""Tests 2.17 : compagnons kawaii (« Tamagotchi inversé »), teintes gemmes et synchronisation météo Kumo."""
import json
from pathlib import Path

from clovis import topo, topo_weather

ROOT = Path(__file__).parent.parent
HTML = (ROOT / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")


def test_weather_kind_and_summary_cover_all_kumo_states():
    assert topo_weather.weather_kind(0) == "sun"
    assert topo_weather.weather_kind(2) == "partly"
    assert topo_weather.weather_kind(3) == "cloudy"
    assert topo_weather.weather_kind(45) == "fog"
    assert topo_weather.weather_kind(61) == "rain"
    assert topo_weather.weather_kind(75) == "snow"
    assert topo_weather.weather_kind(95) == "storm"
    assert topo_weather.weather_kind("bad") == "cloudy"

    assert topo_weather.kind_from_summary("Averses modérées · 11 °C") == "rain"
    assert topo_weather.kind_from_summary("Orages forts") == "storm"
    assert topo_weather.kind_from_summary("Chute de neige") == "snow"
    assert topo_weather.kind_from_summary("Brouillard matinal") == "fog"
    assert topo_weather.kind_from_summary("Partiellement nuageux") == "partly"
    assert topo_weather.kind_from_summary("Soleil généreux") == "sun"
    assert topo_weather.kind_from_summary("") == "cloudy"


def test_weather_current_parses_open_meteo_payload():
    def fake_transport(url: str, timeout: float, max_bytes: int) -> tuple[int, bytes]:
        if "geocoding-api" in url:
            body = {"results": [{"name": "Zaventem", "latitude": 50.88, "longitude": 4.47}]}
        else:
            body = {"current": {"weather_code": 63, "temperature_2m": 11.4, "is_day": 0}}
        return 200, json.dumps(body).encode("utf-8")

    cur = topo_weather.current("Zaventem", transport=fake_transport, lang="fr")
    assert cur == {"kind": "rain", "wmo": 63, "temp": 11, "day": False, "label": "pluie"}


def test_topo_desk_weather_now_falls_back_to_brief_weather_card(tmp_path):
    desk = topo.TopoDesk(tmp_path, hub=None, get_config=lambda: {"assistant_language": "fr"}, bus=None)
    fallback = desk._weather_now_view([
        {"kind": "agenda", "title": "Réunion"},
        {"kind": "weather", "title": "Averses éparses sur Bruxelles"},
    ])
    assert fallback is not None
    assert fallback["kind"] == "rain"
    assert isinstance(fallback["day"], bool)


def test_ui_exposes_all_eight_companions_and_four_gemstone_tints():
    for style in ("D", "A", "B", "C", "E", "F", "G", "H"):
        assert f'name="orb-style" value="{style}"' in HTML
    for tint in ("ruby", "amber", "emerald", "amethyst"):
        assert f'name="orb-tint" value="{tint}"' in HTML
    assert "head_180" in HTML and "tail_chase" in HTML and "hat_tip" in HTML and "paintKumoWeatherFx" in HTML
