"""1.60 : ce que l'app 1.59 sait faire, lu dans ses sources Java (rien n'est compilé). La route de la page ne pose que des
commandes que l'app comprend déjà ; un événement `audio` ne perturbe pas l'exécution sans interface."""
from __future__ import annotations

from pathlib import Path

SRC = Path(__file__).resolve().parent.parent / "android" / "src" / "app" / "jarvis" / "pocket"


def source(name: str) -> str:
    return (SRC / (name + ".java")).read_text(encoding="utf-8")


def test_app_parses_pause_command():
    text = source("TopoWire")
    assert all('"%s".equals(action)' % name in text for name in ("play", "pause", "stop"))


def test_app_executes_pause_play_stop():
    text = source("TopoCoordinator")
    start = text.index("private void execute(TopoWire.Command c, boolean copied)")
    body = text[start:start + 2500]
    assert '"play".equals(c.action)' in body and '"pause".equals(c.action)' in body and '"stop".equals(c.action)' in body
    assert "pause(TopoPlayState.CAUSE_VOICE)" in body and 'stopPlayback("voix")' in body


def test_headless_ignores_audio_event():
    follow, deadline = source("EventFollow"), source("RunDeadline")
    start = follow.index("private static int kindOf")
    assert "return NONE;" in follow[start:start + 1500]   # type inconnu : rien
    assert '"audio"' not in follow and '"audio"' not in deadline
    start = deadline.index("static boolean extendsRun")
    assert "default:\n                return false;" in deadline[start:start + 600].replace("\r", "")
