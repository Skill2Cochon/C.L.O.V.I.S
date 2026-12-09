"""Tests du mode solo masculin de secours (sans clé Gemini) et de la bascule vers Gemini duo."""
from __future__ import annotations

import json
from datetime import date

from clovis import topo_engine, topo_facts, topo_formats, topo_local, topo_morning
from clovis.topo_engine import AudioResult, EngineError, Line
from tests.test_topo_morning import AUDIO, Maker, Rig
from tests.test_topo_store import DAY


class ModeRecordingMaker(Maker):
    def make(self, day, city="", now_local=None, excluded=(), mode="duo", on_demand=True, format="analyse", length="defaut"):
        res = super().make(day, city=city, now_local=now_local, excluded=excluded, mode=mode,
                           on_demand=on_demand, format=format, length=length)
        self.calls[-1]["mode"] = mode
        return res


class QuotaFailPrimary:
    name = "gemini"

    def ready(self, config: dict) -> str:
        return "" if (config.get("keys") or {}).get("gemini") else "pas_de_cle"

    def estimate(self, lines, today):
        return topo_engine.Estimate(10.0, 0.01)

    def render(self, lines, out_path, config, workdir, today):
        raise EngineError("quota")


def test_topo_formats_solo_styles_have_no_two_hosts():
    for fmt in ("analyse", "critique", "debat", "briefing"):
        s = topo_formats.style(fmt, "discussion2", mode="solo")
        assert "deux hôtes" not in s and "B " not in s and "B defend" not in s.lower()
    assert "deux hôtes" in topo_formats.style("analyse", "discussion1", mode="duo")


def test_local_script_engine_forces_solo_A_even_after_duo_fallback(tmp_path):
    primary = QuotaFailPrimary()
    local = topo_local.LocalScriptEngine()
    fb = topo_local.FallbackEngine(primary, local)
    lines = (
        Line("A", "Bonjour, voici ton programme.", "neutre"),
        Line("B", "Exactement, et coté météo il pleut.", "curieux"),
    )
    out = tmp_path / "topo.part"
    res = fb.render(lines, out, {"keys": {"gemini": "cle-test"}}, tmp_path, date(2026, 11, 28))
    assert res.kind == "script"
    doc = json.loads(out.read_bytes().decode("utf-8").strip())
    assert doc["clovis_script"] == 1
    assert doc["mode"] == "solo"
    assert [line["qui"] for line in doc["lines"]] == ["A", "A"]


def test_topo_morning_uses_solo_mode_with_local_engine(tmp_path):
    rig = Rig(tmp_path)
    rig.maker = ModeRecordingMaker()
    local = topo_local.LocalScriptEngine()
    rig.auto._engine_of = lambda _cfg: local
    rig.kick("minuteur")
    assert rig.maker.calls[0]["mode"] == "solo"
    assert rig.st["etat"] == "pret"
    assert rig.st["kind"] == "script"
    assert rig.auto.is_local_today(DAY) is True
    assert rig.w.desk.file_path(DAY).read_bytes().startswith(topo_local.SCRIPT_HEADER)


def test_play_now_upgrades_local_backup_when_gemini_becomes_ready(tmp_path, monkeypatch):
    rig = Rig(tmp_path)
    rig.maker = ModeRecordingMaker()
    local = topo_local.LocalScriptEngine()
    rig.auto._engine_of = lambda _cfg: local
    rig.kick("minuteur")
    assert rig.auto.is_local_today(DAY) is True
    assert rig.w.desk._day(DAY)["card"] is not None

    # Sans clé Gemini -> play_now rejoue le secours local existant (200 playing)
    monkeypatch.setattr(topo_engine, "choose", lambda cfg, directory=None: None)
    status, body = rig.w.desk.play_now()
    assert status == 200 and body["state"] == "playing"

    # Avec clé Gemini prête -> play_now purge le secours local et relance en duo (202 preparing)
    class FakeStudio:
        name = "gemini"

        def ready(self, cfg):
            return ""

        def render(self, lines, out_path, cfg, workdir, today):
            out_path.write_bytes(AUDIO)
            return AudioResult(out_path, "mp3", 300, len(AUDIO), 1000, 0.01, 1)

    studio = FakeStudio()
    rig.auto._engine_of = lambda _cfg: studio
    monkeypatch.setattr(topo_engine, "choose", lambda cfg, directory=None: studio)
    status2, body2 = rig.w.desk.play_now()
    assert status2 == 202 and body2["state"] == "preparing"
    rig.auto.join(10)
    assert rig.maker.calls[-1]["mode"] == "duo"
    assert rig.st["etat"] == "pret" and rig.st["kind"] == "mp3"
    assert rig.auto.is_local_today(DAY) is False


def test_source_names_and_city_aliases_not_dropped_by_reply_ok():
    from clovis import topo_script
    from clovis.topo_facts import AgendaItem, TaskItem
    from clovis.topo_weather import WeatherDay
    facts = topo_facts.build_facts(
        date(2026, 12, 9),
        (WeatherDay("2026-12-09", "Brussels", 3, 10, 20, "nuageux"),),
        (AgendaItem("2026-12-09", "10:00", "11:00", "Point"),),
        (TaskItem("Appeler le plombier", ""),),
        (),
    )
    allowed = topo_script.allowed_for(facts)
    assert topo_script.reply_ok("Dans ton Google Tasks, tu as une tâche sans date pour appeler le plombier.", allowed)
    assert topo_script.reply_ok("Sur Google Agenda, tu as un Point à 10 h à Bruxelles.", allowed)
    assert not topo_script.reply_ok("On retrouve Lucien à Berlin demain.", allowed)


def test_user_prompt_carries_context_notes_without_context_split_break():
    from clovis import topo_script
    from clovis.topo_facts import AgendaItem, TaskItem
    from clovis.topo_weather import WeatherDay
    facts = topo_facts.build_facts(
        date(2026, 12, 9),
        (WeatherDay("2026-12-09", "Brussels", 3, 10, 20, "nuageux"),),
        (AgendaItem("2026-12-09", "10:00", "11:00", "Point"),),
        (TaskItem("Acheter du café", ""),),
        (),
    )
    plans = topo_script.plan_parts(facts)
    disc = [p for p in plans if p.name == "discussion1"][0]
    prompt = topo_script._user(disc, facts, "abcd1234", [("A", "Bonjour.", "neutre")], ["ouverture"])
    assert "Repères de contexte :" in prompt
    assert "Date du jour : mercredi 2026-12-09" in prompt
    assert "Google Tasks" in prompt and "sans date précise" in prompt
    assert "chaleureux" not in prompt and "curieux" not in prompt


def test_news_prefix_and_play_now_force_regenerate(tmp_path, monkeypatch):
    from clovis import topo_script
    pref_news = topo_script._prefix("France 24", [("A", "Un accord vient d'être trouvé.", "neutre")], kind="news")
    assert pref_news[0][1].startswith("Côté actualité, d'après France 24, ")
    pref_mail = topo_script._prefix("La Lettre", [("A", "Un sujet utile.", "neutre")], kind="newsletter")
    assert pref_mail[0][1].startswith("D'après la lettre de La Lettre, ")

    rig = Rig(tmp_path)
    rig.maker = ModeRecordingMaker()
    class FakeStudio:
        name = "gemini"
        def ready(self, cfg):
            return ""
        def render(self, lines, out_path, cfg, workdir, today):
            out_path.write_bytes(AUDIO)
            return AudioResult(out_path, "mp3", 300, len(AUDIO), 1000, 0.01, 1)
    studio = FakeStudio()
    rig.auto._engine_of = lambda _cfg: studio
    monkeypatch.setattr(topo_engine, "choose", lambda cfg, directory=None: studio)
    rig.kick("minuteur")
    assert rig.w.desk._day(DAY)["card"] is not None

    s1, b1 = rig.w.desk.play_now(force=False)
    assert s1 == 200 and b1["state"] == "playing"

    s2, b2 = rig.w.desk.play_now(force=True)
    assert s2 == 202 and b2["state"] == "preparing"
    rig.auto.join(10)
    assert len(rig.maker.calls) == 2 and rig.st["etat"] == "pret"


def test_asymmetric_duo_anti_parrot_prompts_and_expressive_tones():
    from clovis import topo_facts, topo_gemini, topo_prompts
    assert "anti-perroquet" in topo_prompts.SYSTEM.lower()
    assert "ne répète" in topo_prompts.SYSTEM.lower()
    assert "brainstorment" in topo_prompts.VOICES["duo"] and "taquine" in topo_prompts.VOICES["duo"]
    assert "pompeux" in topo_prompts.SYSTEM.lower() and "pompeux" in topo_prompts.PART_TEXT["discussion2"].lower()
    assert "brève" in topo_prompts.PART_TEXT["discussion2"].lower() and "ping-pong" in topo_prompts.SYSTEM.lower()
    assert "\u2014" not in topo_prompts.SYSTEM
    for val in topo_gemini.TONS.values():
        assert len(val) > 10 and "\u2014" not in val and "<" not in val
        assert not topo_facts.is_sensitive(val)
    assert "pince-sans-rire" in topo_gemini.TONS["amuse"]


def test_context_notes_include_duo_dynamic_only_for_duo_debates():
    from clovis import topo_script
    from clovis.topo_facts import AgendaItem, TaskItem
    from clovis.topo_weather import WeatherDay
    facts_duo = topo_facts.build_facts(
        date(2026, 12, 9),
        (WeatherDay("2026-12-09", "Brussels", 3, 10, 20, "nuageux"),),
        (AgendaItem("2026-12-09", "10:00", "11:00", "Point"),),
        (TaskItem("Acheter du café", ""),),
        (),
        mode="duo",
    )
    plans_duo = topo_script.plan_parts(facts_duo)
    disc_duo = [p for p in plans_duo if p.name == "discussion1"][0]
    notes_duo = topo_script._context_notes(disc_duo, facts_duo)
    assert "Réflexe brainstorming" in notes_duo and "zéro broderie" in notes_duo
    assert "chaleureux" not in notes_duo and "curieux" not in notes_duo

    facts_solo = topo_facts.build_facts(
        date(2026, 12, 9),
        (WeatherDay("2026-12-09", "Brussels", 3, 10, 20, "nuageux"),),
        (AgendaItem("2026-12-09", "10:00", "11:00", "Point"),),
        (TaskItem("Acheter du café", ""),),
        (),
        mode="solo",
    )
    plans_solo = topo_script.plan_parts(facts_solo)
    disc_solo = [p for p in plans_solo if p.name == "discussion1"][0]
    notes_solo = topo_script._context_notes(disc_solo, facts_solo)
    assert "Dynamique duo" not in notes_solo
