"""Les 8 langues de la phase 2 : mêmes clés et mêmes variables que l'anglais, côté page et côté Android."""
import json
import pathlib
import re
import xml.etree.ElementTree as ET

import pytest

ROOT = pathlib.Path(__file__).resolve().parent.parent
CODES = {"es": "values-es", "pt-BR": "values-pt-rBR", "hi": "values-hi", "id": "values-in",
         "zh-CN": "values-zh-rCN", "ru": "values-ru", "de": "values-de", "ja": "values-ja"}
VAR = re.compile(r"%(\d+\$)?[sdf]|\{[a-z_0-9]*\}")


def _web(code):
    return json.loads((ROOT / "clovis/ui/src/i18n" / f"{code}.json").read_text(encoding="utf-8"))


def _android(folder):
    root = ET.parse(ROOT / "android/res" / folder / "strings.xml").getroot()
    return {n.get("name"): "".join(n.itertext()) for n in root.iter("string")}


@pytest.mark.parametrize("code", sorted(CODES))
def test_page_catalog_matches_english(code):
    en, other = _web("en"), _web(code)
    assert set(other) == set(en)
    for key, text in en.items():
        assert sorted(VAR.findall(other[key])) == sorted(VAR.findall(text)), key


@pytest.mark.parametrize("code", sorted(CODES))
def test_android_strings_match_english(code):
    en, other = _android("values"), _android(CODES[code])
    assert set(other) == set(en)
    for key, text in en.items():
        assert sorted(VAR.findall(other[key])) == sorted(VAR.findall(text)), key
        assert other[key].strip(), key
