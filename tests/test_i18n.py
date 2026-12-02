"""Langues : règle unique de résolution (clovis/i18n.py) et catalogues de la page (clovis/ui/src/i18n/*.json)."""
import json
import re
from pathlib import Path

import pytest

from clovis import i18n, policy

SRC = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "src"
CAT = {code: json.loads((SRC / "i18n" / (code + ".json")).read_text(encoding="utf-8")) for code in ("en", "fr")}


@pytest.mark.unit
@pytest.mark.parametrize("ui_lang,system,expected", [
    ("auto", "fr-BE", "fr"), ("auto", "fr", "fr"), ("auto", "en-US", "en"), ("auto", "pt-PT", "pt-BR"), ("auto", "pt_BR", "pt-BR"),
    ("auto", "zh-TW", "zh-CN"), ("auto", "zh-Hans-CN", "zh-CN"), ("auto", "ar", "en"), ("auto", "", "en"), ("auto", None, "en"),
    ("auto", "es-MX", "es"), ("auto", "id", "id"), ("auto", "in", "id"), ("auto", "ja-JP", "ja"), ("auto", "de-CH", "de"),
    ("fr", "en-US", "fr"), ("en", "fr-FR", "en"), ("pt-BR", "fr", "pt-BR"), ("bogus", "fr-BE", "fr"), (None, "ru-RU", "ru"),
])
def test_resolve_lang(ui_lang, system, expected):
    assert i18n.resolve_lang(ui_lang, system) == expected


@pytest.mark.unit
def test_ui_lang_setting_is_auto_plus_the_ten_codes():
    assert policy.setting({}, "ui_lang") == "auto"
    for code in ("auto",) + i18n.LANGS:
        assert policy.check_setting("ui_lang", code) == (code, None)
    assert policy.check_setting("ui_lang", "xx")[1]
    assert len(i18n.LANGS) == 10


@pytest.mark.unit
def test_tr_falls_back_to_english_then_to_the_key(monkeypatch):
    monkeypatch.setitem(i18n.T["en"], "t_hello", "Hello {name}")
    monkeypatch.setitem(i18n.T["fr"], "t_hello", "Bonjour {name}")
    assert i18n.tr("t_hello", "fr", name="A") == "Bonjour A"
    assert i18n.tr("t_hello", "ja", name="A") == "Hello A"
    assert i18n.tr("t_absent", "fr") == "t_absent"


@pytest.mark.unit
def test_every_catalog_key_exists_in_both_languages():
    assert set(CAT["fr"]) == set(CAT["en"])
    assert all(isinstance(v, str) and v for v in CAT["fr"].values()) and all(isinstance(v, str) and v for v in CAT["en"].values())


@pytest.mark.unit
def test_placeholders_match_between_languages():
    for key, fr in CAT["fr"].items():
        assert set(re.findall(r"\{(\w+)\}", fr)) == set(re.findall(r"\{(\w+)\}", CAT["en"][key])), key


@pytest.mark.unit
def test_every_key_used_by_the_page_is_in_the_catalogs():
    used = set()
    for path in [SRC / "page.html", *(SRC / "js").glob("*.js")]:
        source = path.read_bytes().decode("utf-8")   # source brute : read_text rend la page « lue en français » (tests/_page_fr.py)
        used |= set(re.findall(r'\bt\("([a-z0-9_]+)"', source))
        used |= set(re.findall(r'data-i18n(?:-\w+)?="([a-z0-9_]+)"', source))
    assert used - set(CAT["fr"]) == set()
    assert set(CAT["fr"]) - used == set(), "clés orphelines"


@pytest.mark.unit
def test_static_texts_in_the_shell_are_the_french_catalog_word_for_word():
    html = (SRC / "page.html").read_bytes().decode("utf-8")
    for key, text in re.findall(r'data-i18n="([a-z0-9_]+)">([^<]*)<', html):
        assert text == CAT["fr"][key], key
    for tag in re.findall(r"<[^<>]*data-i18n-(?:aria|placeholder)=[^<>]*>", html):
        pairs = dict(re.findall(r'(?<![\w-])(aria-label|placeholder)="([^"]*)"', tag))
        keys = dict(re.findall(r'data-i18n-(aria|placeholder)="([a-z0-9_]+)"', tag))
        for kind, key in keys.items():
            assert pairs["aria-label" if kind == "aria" else "placeholder"] == CAT["fr"][key], key


@pytest.mark.unit
def test_assembled_page_embeds_both_catalogs_without_network():
    html = (SRC.parent / "index.html").read_bytes().decode("utf-8")
    assert "window.CLOVIS_I18N = " in html
    start = html.index("window.CLOVIS_I18N = ") + len("window.CLOVIS_I18N = ")
    embedded = json.loads(html[start:html.index(";</script>", start)].replace("<\/", "</"))
    assert embedded == {f.stem: json.loads(f.read_text(encoding="utf-8")) for f in (SRC / "i18n").glob("*.json")}
