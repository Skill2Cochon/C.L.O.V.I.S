"""1.27 : le micro écoute dès la fin de la question.

La page annonce l'écoute de suite à l'app (expectFollowUp) au lieu d'attendre la fin de la parole puis 400 ms ; avec une
app plus ancienne (méthode absente), le minuteur d'avant reste. Ces tests lisent la page et le pont Java comme du texte."""
import re
from pathlib import Path

import pytest

ROOT = Path(__file__).parent.parent
HTML = (ROOT / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
BRIDGE = (ROOT / "android" / "src" / "app" / "clovis" / "pocket" / "ClovisBridge.java").read_text(encoding="utf-8")


def _function(name: str) -> str:
    start = HTML.index(f"function {name}(")
    return HTML[start:HTML.index("\n  }\n", start)]


@pytest.mark.unit
def test_new_app_gets_the_follow_up_announced_before_any_timer():
    body = _function("followUpAfterSpeech")
    announce = body.index('nativeCall("expectFollowUp") === true')
    assert announce < body.index("followUpWanted = true") < body.index("setTimeout(fireFollowUp")
    assert 'if (spoken && nativeCall("expectFollowUp") === true) return;' in body


@pytest.mark.unit
def test_old_app_keeps_the_previous_timer():
    assert "const FOLLOW_UP_SETTLE_MS = 400, FOLLOW_UP_MAX_WAIT_MS = 30000;" in HTML
    assert "followUpTimer = setTimeout(fireFollowUp, FOLLOW_UP_SETTLE_MS)" in HTML
    assert 'function fireFollowUp() { cancelFollowUp(); nativeCall("listenFollowUp"); }' in HTML


@pytest.mark.unit
def test_every_cancel_also_drops_the_announcement():
    assert ('function cancelFollowUp() { followUpWanted = false; clearTimeout(followUpTimer); '
            'nativeCall("dropFollowUp"); }') in HTML
    # Envoyer, bouton micro : passent par cancelFollowUp (aucun appel retiré).
    assert HTML.count("cancelFollowUp();") >= 4


@pytest.mark.unit
def test_bridge_exposes_both_methods_to_the_page():
    for name, kind in (("expectFollowUp", "boolean"), ("dropFollowUp", "void")):
        assert re.search(r"@JavascriptInterface\s+public " + kind + r" " + name + r"\(\)", BRIDGE), name
    # nativeCall protège une app ancienne : la méthode absente rend undefined, donc le minuteur d'avant.
    assert 'typeof native[name] === "function" ? native[name](...args) : undefined' in HTML
