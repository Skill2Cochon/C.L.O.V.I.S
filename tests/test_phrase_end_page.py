"""1.28 : réglage « Patience de fin de phrase » dans la page (réglage de l'app, même chemin qu'address_form)."""
import re
from pathlib import Path

PAGE = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html"


def _entry() -> str:
    html = PAGE.read_text(encoding="utf-8")
    starts = [m.start() for m in re.finditer(r'key: "phrase_end_patience"', html)]
    assert len(starts) == 1, "l'entrée phrase_end_patience doit exister une seule fois"
    begin = html.rfind("{", 0, starts[0])
    # L'entrée tient sur trois lignes et finit par son « hint ».
    end = html.index("\n", html.index("hint:", starts[0]))
    return html[begin:end]


def test_entry_is_app_enum_with_three_choices() -> None:
    entry = _entry()
    assert 'where: "app"' in entry
    assert 'kind: "enum"' in entry
    for value in ("courte", "normale", "longue"):
        assert value + ":" in entry


def test_hint_is_plain_text() -> None:
    entry = _entry()
    hint = re.search(r'hint: "([^"]*)"', entry)
    assert hint is not None
    assert "<" not in hint.group(1)
    assert "Clovis" in hint.group(1)
