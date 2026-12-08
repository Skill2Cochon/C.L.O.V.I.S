"""Tests du mode solo masculin de secours (sans clé Gemini) et de la bascule vers Gemini duo."""
from __future__ import annotations

import json
from datetime import date

from clovis import topo_engine, topo_formats, topo_local, topo_morning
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
