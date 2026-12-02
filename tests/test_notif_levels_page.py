"""1.48 L1 : page « Notifications », niveau par application.

Les attentes viennent de notes internes (L1), pas du code. Fonctions pures de la page lancées par node.
"""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent / "clovis" / "ui"
PAGE = ROOT / "index.html"
HTML = PAGE.read_text(encoding="utf-8")
SOURCE = (ROOT / "src" / "js" / "notifs.js").read_text(encoding="utf-8")   # 1.69 : les fonctions pures se lisent à la source
SHELL = (ROOT / "src" / "page.html").read_text(encoding="utf-8")
NODE = shutil.which("node")


def _between(begin: str, end: str) -> str:
    start = HTML.index(begin)
    return HTML[start:HTML.index(end, start)]


def _pure(expression: str):
    if NODE is None:
        pytest.skip("node absent")
    start = SOURCE.index("// v148-pure:begin")
    code = SOURCE[start:SOURCE.index("// v148-pure:end", start)]
    script = "%s\nprocess.stdout.write(JSON.stringify(%s));" % (code, expression)
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True, timeout=30, check=True)
    return json.loads(out.stdout.decode("utf-8"))


def _fn(name: str) -> str:
    start = HTML.index(name)
    return HTML[start:HTML.index("\n  }\n", start)]


def test_levels_are_the_four_contract_values_with_french_labels():
    assert _pure("NOTIF_LEVELS") == [["ignore", "Ignorer"], ["silent", "Sans parler"], ["inform", "Annoncer"], ["important", "Important"]]


def test_view_and_category_exist_and_stay_hidden_without_notif_levels():
    assert 'data-view="notifs"' in HTML and 'data-cat="notifs"' in HTML and 'id="grp-notifs"' in HTML
    assert 'row("notifs").hidden = !notifsAvailable()' in HTML
    assert "serverSchema.notif_levels !== undefined" in HTML


def test_copilot_apps_row_is_replaced_only_when_the_server_knows_notif_levels():
    entry = _between('key: "copilot_apps"', 'key: "copilot_cross"')
    assert 'hideIfServerHas: "notif_levels"' in entry          # un serveur 1.47 garde la liste d'avant
    assert "def.hideIfServerHas && serverSchema !== null && serverSchema[def.hideIfServerHas] !== undefined" in HTML


def test_search_system_checkbox_and_packages_route():
    assert 'id="notif-search"' in HTML and 'id="notif-system"' in HTML
    assert 'api("/api/packages")' in HTML
    assert 'id="notif-system" type="checkbox" aria-label' in HTML          # décochée par défaut (pas d'attribut checked)


def test_503_text_and_known_levels_only():
    assert "Liste des applis indisponible" in HTML
    assert _pure('notifCleanApps("pas une liste")') is None
    rows = _pure('notifRows([], {"com.whatsapp": "inform", "org.x.y": "ignore"}, "", false)')
    assert [(r["package"], r["label"], r["level"]) for r in rows] == [("com.whatsapp", "com.whatsapp", "inform")]   # 1.69 : décochée et jamais vue = masquée
    rows = _pure('notifRows([], {"com.whatsapp": "inform", "org.x.y": "ignore"}, "x.y", false)')
    assert [(r["package"], r["level"]) for r in rows] == [("org.x.y", "ignore")]


def test_rows_search_system_and_package_missing_from_the_list():
    apps = json.dumps([{"package": "com.whatsapp", "label": "WhatsApp", "system": False},
                       {"package": "com.android.chrome", "label": "Chrome", "system": True},
                       {"package": "com.google.android.dialer", "label": "Téléphone", "system": True}])
    levels = json.dumps({"com.google.android.dialer": "inform", "org.gone.app": "important"})
    names = [r["label"] for r in _pure("notifRows(%s, %s, '', false)" % (apps, levels))]
    assert "Chrome" not in names                                   # système masqué par défaut
    assert "Téléphone" in names                                    # système mais déjà réglé : reste réglable
    assert "org.gone.app" in names                                 # paquet du dict absent de la liste : ligne gardée, libellé = paquet
    assert [r["label"] for r in _pure("notifRows(%s, %s, '', true, ['com.android.chrome'])" % (apps, levels))].count("Chrome") == 1
    assert [r["label"] for r in _pure("notifRows(%s, %s, 'WHATS', true)" % (apps, levels))] == ["WhatsApp"]
    assert [r["label"] for r in _pure("notifRows(%s, %s, 'chrome', true)" % (apps, levels))] == ["Chrome"]   # recherche aussi sur le paquet


APPS169 = json.dumps([{"package": "com.whatsapp", "label": "WhatsApp", "system": False},
                      {"package": "com.microsoft.office.outlook", "label": "Outlook", "system": False},
                      {"package": "com.exemple.jeu", "label": "Jeu", "system": False},
                      {"package": "com.exemple.vue", "label": "Vue", "system": False},
                      {"package": "com.android.chrome", "label": "Chrome", "system": True}])
LEVELS169 = json.dumps({"com.whatsapp": "inform"})


def _labels(query, seen, show_system="false"):
    return [r["label"] for r in _pure("notifRows(%s, %s, %s, %s, %s)" % (APPS169, LEVELS169, json.dumps(query), show_system, seen))]


def test_empty_search_lists_checked_apps_plus_seen_apps_only():
    assert _labels("", "[]") == ["WhatsApp"]                                   # rien de vu : seulement les cochées
    assert _labels("", "undefined") == ["WhatsApp"]                            # `seen` absent = ensemble vide
    assert _labels("", '["com.microsoft.office.outlook", "com.exemple.vue"]') == ["Outlook", "Vue", "WhatsApp"]
    assert _labels("", '["com.exemple.vue", "com.exemple.vue"]') == ["Vue", "WhatsApp"]   # pas de doublon
    assert _labels("", '["com.android.chrome"]') == ["WhatsApp"]               # vue mais système : masquée par défaut
    assert _labels("", '["com.android.chrome"]', "true") == ["Chrome", "WhatsApp"]


def test_non_empty_search_lists_every_app():
    assert _labels("jeu", "[]") == ["Jeu"] and _labels("outlook", "[]") == ["Outlook"]
    assert _labels("com.exemple", "[]") == ["Jeu", "Vue"]


def test_a_seen_package_missing_from_the_list_gets_a_row_labelled_by_its_package():
    rows = _pure("notifRows([], {}, '', false, ['org.x.y', 'pas un paquet'])")
    assert [(r["package"], r["label"], r["level"], r["known"]) for r in rows] == [("org.x.y", "org.x.y", "ignore", False)]


def test_a_row_is_checked_when_its_level_is_not_ignore():
    assert _pure('notifChecked({"a.b": "silent"}, "a.b")') is True
    assert _pure('notifChecked({"a.b": "ignore"}, "a.b")') is False and _pure('notifChecked({}, "a.b")') is False


def test_unchecking_writes_ignore_and_checking_writes_inform_through_the_single_path():
    assert _pure('notifToggleLevel(true)') == "inform" and _pure('notifToggleLevel(false)') == "ignore"
    start = SOURCE.index("function buildNotifRow")
    body = SOURCE[start:SOURCE.index("\n  }\n", start)]
    assert 'type = "checkbox"' in body and "notifSetLevel(row.package, notifToggleLevel(box.checked)" in body
    assert "NOTIF_CHOICES" in body and "select.hidden = !box.checked" in body    # les 3 autres niveaux, si cochée
    assert _pure("NOTIF_CHOICES.map((pair) => pair[0])") == ["silent", "inform", "important"]


def test_label_and_help_of_the_pane_say_applications_that_clovis_manages():
    assert "Applications que <span data-an>Clovis</span> gère" in SHELL or "Applications que Clovis gère" in SHELL
    assert "Niveau par application" not in SHELL
    assert "Décochée" in SHELL and "ne lit, ne dit, ne range et n'envoie rien" in SHELL
    assert 'nativeJson("getNotifSeen", [])' in SOURCE


def test_unknown_level_in_the_dict_reads_as_ignore():
    assert _pure('notifLevelOf({"a.b": "loud"}, "a.b")') == "ignore"
    assert _pure('notifLevelOf({}, "a.b")') == "ignore"
    assert _pure('notifLevelOf({"a.b": "silent"}, "a.b")') == "silent"
    assert _pure('notifLevelOf({}, "__proto__")') == "ignore"


def test_next_levels_sends_the_whole_dict_without_touching_the_old_one():
    out = _pure('(() => { const old = {"a.b": "inform"}; const r = notifNextLevels(old, "c.d", "silent", 500); return [old, r]; })()')
    assert out[0] == {"a.b": "inform"}
    assert out[1] == {"levels": {"a.b": "inform", "c.d": "silent"}}
    assert _pure('notifNextLevels({"a.b": "inform"}, "a.b", "ignore", 500)') == {"levels": {}}   # Ignorer = absent (règle de lecture)


def test_next_levels_refuses_bad_package_bad_level_and_too_many_entries():
    assert "error" in _pure('notifNextLevels({}, "pasunpaquet", "inform", 500)')
    assert "error" in _pure('notifNextLevels({}, "a.b", "fort", 500)')
    assert "error" in _pure('notifNextLevels({"a.b": "inform"}, "c.d", "inform", 1)')
    assert "error" not in _pure('notifNextLevels({"a.b": "inform"}, "a.b", "important", 1)')       # remplacer ne dépasse pas


def test_summary_counts_followed_apps():
    assert _pure("notifsSummary({})") == "Aucune appli suivie"
    assert _pure('notifsSummary({"a.b": "inform"})') == "1 appli suivie"
    assert _pure('notifsSummary({"a.b": "inform", "c.d": "silent", "e.f": "ignore"})') == "2 applis suivies"


def test_write_goes_through_the_single_settings_path_and_is_serialised():
    body = _fn("function notifSetLevel")
    assert 'writeSetting({ where: "server", key: "notif_levels" }, next.levels)' in body
    assert "notifs.queue = notifs.queue.then(" in body                     # deux changements rapides : jamais deux écritures croisées
    assert "revert()" in body                                               # refus du serveur : l'ancien niveau revient


def test_page_still_works_without_the_packages_route():
    body = _fn("async function loadNotifApps")
    assert "catch (error) { data = null; }" in body and "notifs.unavailable = apps === null" in body


def test_new_texts_use_tutoiement():
    text = _between("// v148:begin", "// v148:end")
    assert not re.search(r"\b(vous|votre|vos|Vous|Votre)\b", text)
