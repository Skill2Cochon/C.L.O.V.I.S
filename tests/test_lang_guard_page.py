"""1.30 : réglage « Garde de langue de la dictée » dans la page (réglage de l'app, même chemin que phrase_end_patience)."""
import re
from pathlib import Path

PAGE = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html"


def _entry() -> str:
    html = PAGE.read_text(encoding="utf-8")
    starts = [m.start() for m in re.finditer(r'key: "dictation_lang_guard"', html)]
    assert len(starts) == 1, "l'entrée dictation_lang_guard doit exister une seule fois"
    begin = html.rfind("{", 0, starts[0])
    # L'entrée tient sur une ligne et finit par son « hint ».
    end = html.index(chr(10), html.index("hint:", starts[0]))
    return html[begin:end]


def test_entry_is_app_bool_in_wake_group() -> None:
    entry = _entry()
    assert 'where: "app"' in entry
    assert 'kind: "bool"' in entry
    assert 'group: "wake"' in entry


def test_hint_is_plain_text() -> None:
    entry = _entry()
    hint = re.search(r'hint: "([^"]*)"', entry)
    assert hint is not None
    assert "<" not in hint.group(1)
    assert "Clovis" in hint.group(1)


def test_hint_states_the_known_limit() -> None:
    """Relecture 1.30 : la règle du cahier fait basculer un message dicté en anglais ; l'aide le dit."""
    hint = re.search(r'hint: "([^"]*)"', _entry()).group(1)
    assert "Limite connue" in hint and "anglais" in hint and "coupe la garde" in hint
