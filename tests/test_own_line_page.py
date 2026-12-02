"""1.69 lot 2 : la page écrit la ligne « own » (lecture des sources, aucun navigateur)."""
import re
from pathlib import Path

SRC = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "src"


def test_reply_case_sets_the_own_class():
    js = (SRC / "js" / "parole-envoi.js").read_text(encoding="utf-8")
    assert 'add(d.own === true ? "msg clovis own" : "msg clovis", d.text);' in js


def test_quiet_events_are_still_not_read_aloud():
    js = (SRC / "js" / "parole-envoi.js").read_text(encoding="utf-8")
    case = js[js.index('case "reply":'):]
    assert case.index("if (d.quiet === true) break;") < case.index("speak(d.text")


def test_css_rule_exists_and_matches_dropped_rendering():
    html = (SRC / "page.html").read_text(encoding="utf-8")
    own = re.search(r"\.msg\.clovis\.own \{([^}]*)\}", html)
    dropped = re.search(r"\.msg\.dropped \{([^}]*)\}", html)
    assert own and dropped
    for token in ("color: var(--muted)", "font-size: 13px", "box-shadow: inset 2px 0 0 var(--line)"):
        assert token in own.group(1) and token in dropped.group(1)
