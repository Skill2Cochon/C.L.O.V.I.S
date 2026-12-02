"""1.32 : réglage « Masquer la carte d'accord quand le téléphone est verrouillé » dans la page (réglage de l'app, même chemin que
assist_stops_speech : getAppSettings / setAppSetting)."""
import re
from pathlib import Path

PAGE = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html"


def _entry() -> str:
    html = PAGE.read_text(encoding="utf-8")
    starts = [m.start() for m in re.finditer(r'key: "hide_confirm_when_locked"', html)]
    assert len(starts) == 1, "l'entrée hide_confirm_when_locked doit exister une seule fois"
    begin = html.rfind("{", 0, starts[0])
    end = html.index(chr(10), html.index("hint:", starts[0]))
    return html[begin:end]


def test_entry_is_app_bool() -> None:
    entry = _entry()
    assert 'where: "app"' in entry
    assert 'kind: "bool"' in entry


def test_label_names_the_option() -> None:
    label = re.search(r'label: "([^"]*)"', _entry())
    assert label is not None
    assert label.group(1) == "Masquer la carte d'accord quand le téléphone est verrouillé"


def test_hint_is_short_plain_and_informal() -> None:
    hint = re.search(r'hint: "([^"]*)"', _entry())
    assert hint is not None
    text = hint.group(1)
    assert "<" not in text
    assert len(text) <= 220
    assert "vous" not in text.lower().split()   # tutoiement
    assert "déverrouille" in text.lower()
    assert "Oui" in text and "Non" in text


def test_group_exists_in_settings_containers() -> None:
    html = PAGE.read_text(encoding="utf-8")
    group = re.search(r'group: "(\w+)"', _entry()).group(1)
    assert f'$("fields-{group}")' in html
