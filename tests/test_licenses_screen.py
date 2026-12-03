"""1.88 : écran natif « Licences » (À propos) et traductions des écrans À propos / Ce que je sais faire."""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def test_about_page_has_licenses_button_and_bridge_binding():
    page = (ROOT / "clovis" / "ui" / "src" / "page.html").read_bytes().decode("utf-8")
    acces = (ROOT / "clovis" / "ui" / "src" / "js" / "acces.js").read_bytes().decode("utf-8")
    bridge = (ROOT / "android" / "src" / "app" / "clovis" / "pocket" / "ClovisBridge.java").read_text(encoding="utf-8")
    build = (ROOT / "android" / "build.sh").read_text(encoding="utf-8")
    assert 'id="open-licenses"' in page and 'data-i18n="about_licenses"' in page
    assert "native.openLicenses" in acces
    assert "public void openLicenses()" in bridge and "LicensesDialog.show(activity)" in bridge
    assert "LicenseCatalogCheck" in build


def test_about_and_capabilities_labels_are_translated_in_english():
    en = json.loads((ROOT / "clovis" / "ui" / "src" / "i18n" / "en.json").read_text(encoding="utf-8"))
    assert en["about_licenses"] == "Licenses"
    assert en["about_report"] == "Report a problem"
    assert en["cat_advanced"] == "Advanced"
    assert en["cap_row_accessibility"] == "Act on screen"
    assert en["cap_row_restricted"] == "Android restricted settings"
    assert en["cap_btn_open"] == "Open page"
