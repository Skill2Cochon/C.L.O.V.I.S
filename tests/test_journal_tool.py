"""Tests de tools/clovis-journal.py (JSONL inventé, adb simulé)."""
import importlib.util
import json
from datetime import date
from pathlib import Path

_PATH = Path(__file__).resolve().parent.parent / "tools" / "clovis-journal.py"
_spec = importlib.util.spec_from_file_location("clovis_journal", _PATH)
jj = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(jj)

DAY = date(2026, 11, 14)


def _line(**kw):
    return json.dumps(kw, ensure_ascii=False)


SAMPLE = [
    _line(t="2026-11-14T09:00:01", kind="demande", topic="s1", src="voix", text="range le salon"),
    _line(t="2026-11-14T09:00:05", kind="geste", topic="s1", src="agent", tool="tap", args="x", result="ok"),
    _line(t="2026-11-14T09:00:09", kind="reponse", topic="s1", src="agent", text="fait", expects_answer=True),
    _line(t="2026-11-14T09:01:00", kind="carte", topic="s1", summary="Envoyer", answer="oui"),
    _line(t="2026-11-14T09:01:10", kind="budget", topic="s1", limit=25, used=30, reason="prolonge"),
    _line(t="2026-11-14T09:02:00", kind="copilote", topic="", event="recu", app="wa", person="Alice", summary="salut"),
    _line(t="2026-11-14T09:03:00", kind="traite", topic="s0", title="Vieux", summary="ok",
          counts={"demandes": 2, "reponses": 2, "gestes": 4}),
    _line(t="2026-11-14T09:04:00", kind="nouveau_type", topic="s1", foo="bar"),
]


def test_parse_skips_invalid_lines():
    events, skipped = jj.parse_lines(SAMPLE + ["{pas du json", "[1,2]", ""])
    assert len(events) == len(SAMPLE)
    assert skipped == 2


def test_render_groups_by_topic_and_speakers():
    events, _ = jj.parse_lines(SAMPLE)
    md = jj.render_markdown(DAY, events)
    assert "# Journal Clovis du 2026-11-14" in md
    assert "## s1" in md and f"## {jj.NO_TOPIC}" in md and "## s0" in md
    assert "09:00:01 **Utilisateur** : range le salon" in md
    assert "09:00:09 **Clovis** : fait (attend une réponse)" in md
    assert "    - 09:00:05 geste `tap`" in md
    assert "carte d'accord : Envoyer -> oui" in md
    assert "30/25 (prolonge)" in md
    assert "copilote recu (wa, Alice)" in md
    assert "traité « Vieux »" in md and "4 gestes" in md


def test_unknown_kind_rendered_generically():
    events, _ = jj.parse_lines([_line(t="2026-11-14T10:00:00", kind="zzz", topic="a", foo="bar")])
    md = jj.render_markdown(DAY, events)
    assert "zzz : foo=bar" in md


def test_logcat_filter_by_day():
    text = ("11-14 09:00:00.1 I/ClovisWake( 1): mot d'éveil reconnu\n"
            "11-13 09:00:00.1 I/ClovisWake( 1): ancien\n"
            "11-14 09:00:01.1 I/Autre( 1): hors sujet\n")
    lines = jj.filter_logcat(text, DAY)
    assert len(lines) == 1 and "reconnu" in lines[0]
    md = jj.render_markdown(DAY, [], lines)
    assert "## Mot d'éveil (logcat)" in md


def test_export_with_fake_adb(tmp_path, capsys):
    calls = []

    def fake_adb(args, serial=None):
        calls.append(args)
        if "cat" in args and args[-1].endswith("2026-11-14.jsonl"):
            return "\n".join(SAMPLE + ["cassé"]) + "\n"
        if args[0] == "logcat":
            return "11-14 09:00:00.1 I/ClovisWake( 1): x\n"
        return ""

    written, lines, skipped = jj.export(3, True, None, today=DAY, adb=fake_adb, out_dir=tmp_path)
    assert [p.name for p in written] == ["2026-11-14.md"]
    assert lines == len(SAMPLE) and skipped == 1
    assert "ClovisWake" in (tmp_path / "2026-11-14.md").read_text(encoding="utf-8")
    assert b"\r" not in (tmp_path / "2026-11-14.md").read_bytes()
    assert capsys.readouterr().out == ""
    assert any(c[0] == "logcat" for c in calls)


def test_export_adb_failure_is_not_fatal(tmp_path):
    written, lines, skipped = jj.export(2, False, None, today=DAY, adb=lambda a, s=None: "", out_dir=tmp_path)
    assert written == [] and lines == 0 and skipped == 0


# ---------------------------------------------------------------- chemin d'adb (relecture 1.15, 2e passe)

def test_adb_path_order_option_then_environment_then_defaults():
    def present(path):
        return True

    def absent(path):
        return False

    def no_path(name):
        return None

    env = {"CLOVIS_ADB": "E:/outils/adb.exe"}
    assert jj.adb_path("D:/sdk/adb.exe", env, present, no_path) == "D:/sdk/adb.exe"
    assert jj.adb_path(None, env, present, no_path) == "E:/outils/adb.exe"
    assert jj.adb_path("  ", {"CLOVIS_ADB": " "}, present, no_path) == str(jj.SIBLING_ADB)
    assert jj.adb_path(None, {}, absent, lambda name: "/opt/android/adb") == "/opt/android/adb"
    assert jj.adb_path(None, {}, absent, no_path) == str(jj.SIBLING_ADB)        # dernier recours
    assert jj.SIBLING_ADB.parent == jj.ROOT.parent / "platform-tools"


def test_no_user_folder_is_written_in_the_tool():
    assert "C:\\Users" not in _PATH.read_text(encoding="utf-8")


def test_main_passes_the_chosen_adb_to_the_export(monkeypatch, capsys):
    seen = []
    monkeypatch.setattr(jj, "export", lambda days, logcat, serial, adb: seen.append(adb) or ([], 0, 0))
    assert jj.main(["--adb", "D:/sdk/adb.exe"], {"CLOVIS_ADB": "E:/autre/adb.exe"}) == 0
    assert jj.main([], {"CLOVIS_ADB": "E:/outils/adb.exe"}) == 0
    assert [runner.keywords["exe"] for runner in seen] == ["D:/sdk/adb.exe", "E:/outils/adb.exe"]
    assert "0 jour(s)" in capsys.readouterr().out
