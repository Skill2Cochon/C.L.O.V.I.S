"""Tests v2.8 : débat post-topo (`topo read`), sujets ciblés (`topo_news_queries`), outil `clovis_settings`,
personnalité majordome anglais FR/EN + topo bilingue, et Google Cloud TTS Chirp 3 HD `Charon`."""
from __future__ import annotations

import base64
import json
import threading
import time
import urllib.error
import urllib.request
from datetime import date, datetime
from pathlib import Path

from clovis import (agent as agent_module, agent_prompt, agent_settings, agent_tools, agent_topo,
                    cloud_tts, policy, server, topo_facts, topo_formats, topo_gemini, topo_morning,
                    topo_news, topo_prompts, topo_script)
from clovis.topo_engine import Line
from tests.test_topo_morning import Maker, Rig
from tests.test_topo_store import DAY, World


def test_topo_read_saves_script_and_marks_provenance(tmp_path):
    rig = Rig(tmp_path)
    rig.kick("minuteur")
    script_file = tmp_path / "topo" / "auto" / f"topo-{DAY}-script.json"
    assert script_file.is_file()
    raw = json.loads(script_file.read_text(encoding="utf-8"))
    assert raw["date"] == DAY and raw["lines"]

    bot = agent_module.Agent(lambda: {"topo_mode": "on"}, lambda k, d: None)
    bot._topo = rig.w.desk
    bot._from_user = True
    out = agent_tools.dispatch(bot, "topo", {"action": "read"}, "")
    assert "<<<TOPO-" in out and "<<<FIN-TOPO-" in out
    assert "web_search" in out
    assert bot._third_party is True and bot._read_data is True

    # Nettoyage au changement de jour
    rig.auto._sweep("2026-12-10")
    assert not script_file.exists()


def test_topo_read_empty_and_refused_without_user(tmp_path):
    world = World(tmp_path)
    bot = agent_module.Agent(lambda: world.config, lambda k, d: None)
    bot._topo = world.desk
    assert "aucun texte disponible" in agent_tools.dispatch(bot, "topo", {"action": "read"}, "")
    bot._from_user = False
    assert agent_tools.dispatch(bot, "topo", {"action": "read"}, "") == agent_topo.REFUSALS["systeme"]


def test_topo_news_targeted_queries_and_validation():
    assert topo_news.parse_queries("Google, Claude Anthropic ; Anderlecht\nGoogle") == (
        "Google", "Claude Anthropic", "Anderlecht"
    )
    assert "hl=fr&gl=BE&ceid=BE:fr" in topo_news.query_url("Claude Anthropic", "fr")
    assert "hl=en-GB&gl=GB&ceid=GB:en" in topo_news.query_url("Claude Anthropic", "en")
    assert policy.check_setting("topo_news_queries", "Google, Claude Anthropic")[1] is None
    assert policy.check_setting("topo_news_queries", "https://bad.example")[1] is not None

    rss = (
        b'<?xml version="1.0"?><rss><channel>'
        b'<item><title>Claude 4 launched</title><source>TechCrunch</source>'
        b'<description>New Anthropic release this morning.</description></item>'
        b'<item><title>Confidential bank account ibans</title><description>Secret bank transfer.</description></item>'
        b'</channel></rss>'
    )
    briefs = topo_news.collect_queries("Claude Anthropic", lang="en", transport=lambda u, t, m: (200, rss))
    assert len(briefs) == 1
    assert briefs[0].source == "TechCrunch"
    assert briefs[0].titre == "Claude 4 launched"
    assert briefs[0].kind == "news"


def test_agent_settings_tool_reads_writes_and_guards():
    saved: list[dict] = []
    cfg = {"copilot": "on", "topo_news_queries": "Google"}
    bot = agent_module.Agent(lambda: dict(cfg), lambda k, d: None, save_config=lambda c: saved.append(dict(c)) or c)
    assert agent_settings.TOOL in bot._tools()

    listed = agent_tools.dispatch(bot, "clovis_settings", {"action": "list"}, "")
    assert "topo_news_queries: Google" in listed
    assert "confirm_mode" not in listed

    res = agent_tools.dispatch(bot, "clovis_settings", {"action": "add_news_query", "query": "Claude Anthropic"}, "")
    assert "topo_news_queries" in res and "Claude Anthropic" in saved[-1]["topo_news_queries"]
    cfg.update(saved[-1])

    res_del = agent_tools.dispatch(bot, "clovis_settings", {"action": "remove_news_query", "query": "google"}, "")
    assert "Claude Anthropic" in res_del and "Google" not in saved[-1]["topo_news_queries"]

    refused = agent_tools.dispatch(bot, "clovis_settings", {"action": "set", "key": "confirm_mode", "value": "never"}, "")
    assert "Refusé" in refused

    bot._third_party = True
    blocked = agent_tools.dispatch(bot, "clovis_settings", {"action": "set", "key": "topo_auto", "value": "on"}, "")
    assert "Refusé" in blocked


def test_butler_personality_and_bilingual_topo():
    fr = agent_prompt.system_prompt({"ui_lang": "fr"})
    en = agent_prompt.system_prompt({"ui_lang": "en"})
    assert "majordome cultivé" in fr and "vocabulaire recherché" in fr
    assert "British butler" in en and "refined vocabulary" in en and "English" in en

    facts_en = topo_facts.build_facts(date(2026, 12, 9), None, (), (), (), mode="duo", lang="en")
    assert facts_en.lang == "en" and facts_en.jour == "Wednesday"
    assert "brainstorming" in topo_prompts.for_lang("en")["voices"]["duo"]
    assert "British" in topo_gemini.TONS_EN["neutre"]
    assert len(topo_gemini.TONS_EN) == 10
    for val in topo_gemini.TONS_EN.values():
        assert len(val) > 10 and "\u2014" not in val and "<" not in val
    assert topo_script._prefix("BBC News", [("A", "A match ended.", "neutre")], kind="news", lang="en")[0][1].startswith(
        "In the news, from BBC News, "
    )
    style_en = topo_formats.style("analyse", "discussion1", mode="duo", lang="en")
    assert "brainstorming" in style_en and "zero pompous tone" in style_en


def test_cloud_tts_chirp3_cap_cache_and_http_routes(tmp_path, monkeypatch):
    calls: list[dict] = []

    def fake_transport(url, headers, body, timeout):
        calls.append({"url": url, "headers": headers, "body": json.loads(body)})
        return 200, json.dumps({"audioContent": base64.b64encode(b"ID3-MP3-TEST").decode()}).encode()

    book = cloud_tts.UsageBook(tmp_path / "usage.json", cap=60)
    tts = cloud_tts.CloudTts(book, transport=fake_transport)
    cfg = {"voice_cloud_tts": "chirp3", "keys": {"gemini": "gk-test-123"}, "ui_lang": "fr"}

    mp3, reason = tts.synthesize("Bonjour monsieur.", cfg, lang_hint="fr")
    assert mp3 == b"ID3-MP3-TEST" and reason == "ok"
    assert calls[-1]["body"]["voice"]["name"] == "fr-FR-Chirp3-HD-Charon"

    # Cache hit : 0 appel réseau, 0 caractère ajouté
    mp3_2, reason_2 = tts.synthesize("Bonjour monsieur.", cfg, lang_hint="fr")
    assert mp3_2 == b"ID3-MP3-TEST" and reason_2 == "cache" and len(calls) == 1

    # Anglais britannique
    mp3_en, reason_en = tts.synthesize("Good morning sir, your schedule is clear.", cfg, lang_hint="en")
    assert mp3_en == b"ID3-MP3-TEST" and reason_en == "ok"
    assert calls[-1]["body"]["voice"]["name"] == "en-GB-Chirp3-HD-Charon"

    # Plafond atteint (cap=60) -> repli propre sans appel réseau
    mp3_cap, reason_cap = tts.synthesize("Une autre phrase longue qui dépasse le plafond.", cfg, lang_hint="fr")
    assert mp3_cap is None and reason_cap == "cap" and len(calls) == 2

    # Erreur HTTP 403 -> refund
    book2 = cloud_tts.UsageBook(tmp_path / "usage2.json", cap=100)
    tts_err = cloud_tts.CloudTts(book2, transport=lambda u, h, b, t: (403, b"forbidden"))
    assert tts_err.synthesize("Test erreur.", cfg) == (None, "api_disabled")
    assert book2.status()["used_chars"] == 0

    # Test route serveur GET /api/voice/cloud_status & POST /api/voice/synthesize
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    server.save_config({"voice_cloud_tts": "off", "ui_lang": "en"})
    server.ClovisHandler.cloud_tts_client = cloud_tts.CloudTts(book, transport=fake_transport)
    pair_key = server.load_config()["pair_key"]
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)
    port = httpd.server_address[1]
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    try:
        req = urllib.request.Request(f"http://127.0.0.1:{port}/api/voice/cloud_status",
                                     headers={"X-Clovis-Key": pair_key})
        with urllib.request.urlopen(req, timeout=5) as resp:
            st = json.loads(resp.read().decode())
        assert st["mode"] == "off" and st["cap_chars"] == 60
    finally:
        httpd.shutdown()
        httpd.server_close()
