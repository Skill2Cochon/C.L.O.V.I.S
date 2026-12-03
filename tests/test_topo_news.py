"""Tests du module d'actualités OSINT gratuites (`topo_news.py`, 1.90) et de son branchement réglages / onboarding."""
from __future__ import annotations

from pathlib import Path
from types import SimpleNamespace

import pytest

from clovis import policy, topo_maker, topo_news

SAMPLE_RSS = b"""<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0"><channel><title>Tech Feed</title>
<item>
  <title>Nouveau processeur mobile &lt;b&gt;open source&lt;/b&gt;</title>
  <description>Visitez https://spam.example/x ou appelez 0470123456. Un bond d'efficacite en 2026.</description>
</item>
<item>
  <title>Sujet exclu politique</title>
  <description>Un article a filtrer.</description>
</item>
</channel></rss>"""

SAMPLE_ATOM = b"""<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom">
  <entry><title>Moto electrique 2026</title><summary>Autonomie record sur route.</summary></entry>
</feed>"""


def test_parse_rss_and_atom_sanitizes_html_urls_and_numbers():
    rss = topo_news.parse_feed(SAMPLE_RSS, limit=2)
    assert len(rss) == 2
    assert "<b>" not in rss[0][0]
    assert "https://" not in rss[0][1]
    assert "0470123456" not in rss[0][1]
    assert "2026" in rss[0][1]   # année conservée
    atom = topo_news.parse_feed(SAMPLE_ATOM, limit=2)
    assert atom == [("Moto electrique 2026", "Autonomie record sur route.")]


def test_http_get_rejects_unlisted_hosts():
    with pytest.raises(OSError):
        topo_news.http_get("https://evil.example.org/feed.xml")
    with pytest.raises(OSError):
        topo_news.http_get("http://www.france24.com/fr/rss")


def test_collect_respects_topics_language_and_exclusions():
    seen = []

    def transport(url, timeout, max_bytes):
        seen.append(url)
        return (200, SAMPLE_ATOM if "moto" in url or "rideapart" in url else SAMPLE_RSS)

    briefs = topo_news.collect(("tech", "moto"), lang="fr", excluded=("politique",), transport=transport)
    assert len(seen) == 2
    assert any("numerama.com" in u for u in seen)
    assert any("motoblouz.com" in u for u in seen)
    assert len(briefs) == 2
    assert all("politique" not in b.titre.lower() for b in briefs)
    assert briefs[0].source == "Numerama"
    assert briefs[1].source == "Motoblouz"


def test_collect_english_uses_english_feeds():
    seen = []
    topo_news.collect(("monde", "auto"), lang="en", transport=lambda u, t, m: (seen.append(u) or (200, SAMPLE_RSS)))
    assert any("bbci.co.uk" in u for u in seen)
    assert any("motor1.com" in u for u in seen)


def test_policy_setting_topo_news_topics():
    assert policy.SETTINGS["topo_news_topics"].values == topo_news.TOPICS
    assert policy.setting({}, "topo_news_topics") == []
    assert policy.check_setting("topo_news_topics", ["tech", "sante", "auto", "moto"]) == (
        ["tech", "sante", "auto", "moto"], None)
    assert policy.check_setting("topo_news_topics", ["inconnu"])[1] is not None


def test_ui_contains_settings_checkboxes_and_onboarding_news_chips():
    html = Path("clovis/ui/index.html").read_text(encoding="utf-8")
    assert 'key: "topo_news_topics"' in html
    assert "TOPO_NEWS_LABELS" in html
    assert 'chip("news-topic"' in html
    assert "Motos" in html
