"""1.48 L1 : niveaux de notification par application (réglage `notif_levels`, migration, ancienne liste `copilot_apps`)."""
import json
import threading
import urllib.error
import urllib.request
from http.server import ThreadingHTTPServer

import pytest

from jarvis import notif_levels, phone, policy, server

KEY = "cle-de-test"
DEFAULTS = {p: "inform" for p in ("com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging",
                                  "org.telegram.messenger", "org.thoughtcrime.securesms", "com.facebook.orca",
                                  "com.instagram.android", "com.google.android.gm", "com.google.android.dialer")}
OUTLOOK, TEAMS = "com.microsoft.office.outlook", "com.microsoft.teams"


def test_defaults_are_the_nine_packages_at_inform_and_any_other_package_is_ignored():
    assert notif_levels.default_levels() == DEFAULTS and len(DEFAULTS) == 9
    assert notif_levels.level({}, OUTLOOK) == "ignore"   # 1.69 : Outlook n'est plus un défaut
    assert notif_levels.level({}, "com.whatsapp") == "inform"
    assert notif_levels.level({}, "com.exemple.jeu") == "ignore"
    assert notif_levels.level({"notif_levels": {"com.exemple.jeu": "important"}}, "com.whatsapp") == "ignore"


def test_active_apps_leave_out_ignore_only():
    config = {"notif_levels": {"com.a.b": "ignore", "com.c.d": "silent", "com.e.f": "important"}}
    assert notif_levels.active_apps(config) == {"com.c.d": "silent", "com.e.f": "important"}


@pytest.mark.parametrize("value,fragment", [
    ({"pas un paquet": "inform"}, "nom de paquet"), ({"com.a.b": "bruyant"}, "niveau inconnu"),
    ({"com": "inform"}, "nom de paquet"), ({"com.a.b": 3}, "niveau inconnu"), (["com.a.b"], "dictionnaire"),
    ({"c" + "o" * 200 + ".a": "inform"}, "nom de paquet"),
    ({"com.a%d.b" % i: "inform" for i in range(501)}, "500"),
])
def test_check_refuses_with_a_message_that_names_the_setting(value, fragment):
    cleaned, error = policy.check_setting("notif_levels", value)
    assert cleaned is None and error.startswith("notif_levels : ") and fragment in error


def test_check_keeps_a_complete_dict_and_the_setting_reads_back():
    value = {"com.whatsapp": "important", "com.exemple.jeu": "silent"}
    assert policy.check_setting("notif_levels", value) == (value, None)
    assert policy.setting({"notif_levels": value}, "notif_levels") == value
    assert policy.setting({"notif_levels": "n'importe quoi"}, "notif_levels") == DEFAULTS   # illisible : les défauts


def test_schema_describes_the_map():
    schema = policy.settings_schema()["notif_levels"]
    assert schema == {"type": "map", "values": ["ignore", "silent", "inform", "important"], "default": DEFAULTS, "max": 500}


def test_migration_writes_defaults_once_and_applies_a_valid_copilot_apps():
    updated, count, ignored = notif_levels.migrate({"copilot_apps": ["com.whatsapp", "org.telegram.messenger"]})
    levels = updated["notif_levels"]
    assert count == 9 and ignored == 6
    assert levels["com.whatsapp"] == "inform" and levels["org.telegram.messenger"] == "inform"
    assert levels["com.google.android.gm"] == "ignore" and levels["com.instagram.android"] == "ignore"
    assert OUTLOOK not in levels and levels["com.google.android.dialer"] == "inform"
    assert notif_levels.migrate(updated) == (None, 0, 0)   # une seule fois


@pytest.mark.parametrize("bad", [[], "x", [1, 2], None])
def test_migration_ignores_an_invalid_copilot_apps(bad):
    updated, count, ignored = notif_levels.migrate({"copilot_apps": bad})
    assert updated["notif_levels"] == DEFAULTS and (count, ignored) == (9, 0)


def test_without_notif_levels_the_levels_are_derived_from_the_old_list():
    assert notif_levels.level({"copilot_apps": ["org.telegram.messenger"]}, "com.whatsapp") == "ignore"
    assert notif_levels.level({"copilot_apps": ["org.telegram.messenger"]}, "org.telegram.messenger") == "inform"


def test_from_copilot_apps_keeps_other_packages_and_a_higher_level():
    current = {**DEFAULTS, "com.whatsapp": "important", "com.exemple.jeu": "silent"}
    levels = notif_levels.from_copilot_apps(["com.whatsapp"], current)
    assert levels["com.whatsapp"] == "important" and levels["com.exemple.jeu"] == "silent"
    assert levels["org.telegram.messenger"] == "ignore"


# ------------------------------------------------------------------ 1.69 : applications que Jarvis gère

def test_pro_packages_are_outlook_and_teams():
    assert notif_levels.PRO_PACKAGES == (OUTLOOK, TEAMS)


def test_handled_is_any_level_but_ignore_and_an_absent_package_is_not_handled():
    config = {"notif_levels": {"com.a.b": "silent", "com.c.d": "ignore", "com.e.f": "important"}}
    assert notif_levels.handled(config, "com.a.b") and notif_levels.handled(config, "com.e.f")
    assert not notif_levels.handled(config, "com.c.d") and not notif_levels.handled(config, "com.absent.app")
    assert not notif_levels.handled({"notif_levels": {"com.a.b": "inform"}}, None)
    assert notif_levels.handled({}, "com.whatsapp") and not notif_levels.handled({}, OUTLOOK)   # défauts


def test_keep_handled_keeps_order_counts_the_dropped_and_survives_odd_items():
    config = {"notif_levels": {"com.a.b": "inform", "com.e.f": "silent"}}
    items = [{"packageName": "com.e.f", "n": 1}, {"packageName": OUTLOOK, "n": 2}, {"packageName": "com.a.b", "n": 3},
             {"n": 4}, {"packageName": None, "n": 5}, {"packageName": "com.x.y", "n": 6}]
    kept, dropped = notif_levels.keep_handled(config, items)
    assert [i["n"] for i in kept] == [1, 3] and dropped == 4
    assert notif_levels.keep_handled(config, []) == ([], 0)
    assert items[0] == {"packageName": "com.e.f", "n": 1} and len(items) == 6   # entrée intacte


def test_migrate_pro_unchecks_outlook_and_teams_once_and_sets_the_marker():
    config = {"pair_key": "x", "notif_levels": {**DEFAULTS, OUTLOOK: "inform", TEAMS: "silent"}}
    updated = notif_levels.migrate_pro(config)
    assert OUTLOOK not in updated["notif_levels"] and TEAMS not in updated["notif_levels"]
    assert updated["notif_levels"]["com.whatsapp"] == "inform" and updated["pair_key"] == "x"
    assert updated["notif_levels_pro"] == 1
    assert OUTLOOK in config["notif_levels"]                      # la configuration reçue n'est pas modifiée
    assert notif_levels.migrate_pro(updated) is None              # deuxième appel : rien


def test_after_the_marker_outlook_checked_again_stays_checked():
    config = notif_levels.migrate_pro({"notif_levels": {**DEFAULTS, OUTLOOK: "inform"}})
    again = {**config, "notif_levels": {**config["notif_levels"], OUTLOOK: "inform"}}
    assert notif_levels.migrate_pro(again) is None
    assert notif_levels.handled(again, OUTLOOK)


def test_migrate_pro_handles_a_config_without_notif_levels_and_marks_it():
    updated = notif_levels.migrate_pro({})
    assert updated["notif_levels_pro"] == 1 and OUTLOOK not in updated["notif_levels"]
    assert updated["notif_levels"] == DEFAULTS
    assert notif_levels.migrate_pro({"notif_levels": {}})["notif_levels"] == {}


def test_startup_migration_pro_logs_a_count_only_and_runs_once(tmp_path, monkeypatch, caplog):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    server.save_config({"notif_levels": {**DEFAULTS, OUTLOOK: "inform", TEAMS: "inform"}})
    with caplog.at_level("INFO", logger="jarvis.server"):
        server.migrate_pro_apps()
        server.migrate_pro_apps()
    lines = [r.getMessage() for r in caplog.records if "applis pro" in r.getMessage()]
    assert lines == ["réglages : applis pro décochées (2)"]
    saved = server.load_config()
    assert OUTLOOK not in saved["notif_levels"] and saved["notif_levels_pro"] == 1


# ------------------------------------------------------------------ routes

@pytest.fixture
def srv(tmp_path, monkeypatch):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(phone, "set_backend", lambda config: policy.PHONE_TERMUX)
    server.save_config({"pair_key": KEY})
    http = ThreadingHTTPServer(("127.0.0.1", 0), server.JarvisHandler)
    monkeypatch.setattr(server.JarvisHandler, "waker", None)
    thread = threading.Thread(target=http.serve_forever, daemon=True)
    thread.start()
    yield http
    http.shutdown()
    http.server_close()


def call(path, http, body=None):
    request = urllib.request.Request("http://127.0.0.1:%d%s" % (http.server_address[1], path),
                                     data=None if body is None else json.dumps(body).encode(),
                                     headers={"X-Jarvis-Key": KEY, "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=10) as reply:
            return reply.status, json.loads(reply.read())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read())


def test_settings_route_shows_the_levels_and_the_schema(srv):
    status, body = call("/api/settings", srv)
    assert status == 200 and body["settings"]["notif_levels"] == DEFAULTS
    assert body["schema"]["notif_levels"]["max"] == 500


def test_config_replaces_the_whole_dict_and_refuses_a_bad_one(srv):
    status, body = call("/api/config", srv, {"notif_levels": {"com.whatsapp": "important"}})
    assert status == 200 and body["settings"]["notif_levels"] == {"com.whatsapp": "important"}
    assert server.load_config()["notif_levels"] == {"com.whatsapp": "important"}
    status, body = call("/api/config", srv, {"notif_levels": {"com.whatsapp": "bruyant"}})
    assert status == 400 and body["error"].startswith("notif_levels : ")
    assert server.load_config()["notif_levels"] == {"com.whatsapp": "important"}   # rien n'a changé


def test_the_old_page_copilot_apps_is_translated_into_levels(srv):
    call("/api/config", srv, {"notif_levels": {**DEFAULTS, "com.exemple.jeu": "silent"}})
    status, body = call("/api/config", srv, {"copilot_apps": ["com.whatsapp"]})
    levels = body["settings"]["notif_levels"]
    assert status == 200 and levels["com.whatsapp"] == "inform" and levels["org.telegram.messenger"] == "ignore"
    assert levels["com.exemple.jeu"] == "silent" and OUTLOOK not in levels


def test_startup_migration_logs_one_line_and_writes_the_levels(srv, caplog):
    server.save_config({"pair_key": KEY, "copilot_apps": ["com.whatsapp"]})
    with caplog.at_level("INFO", logger="jarvis.server"):
        server.migrate_notif_levels()
        server.migrate_notif_levels()
    lines = [r.getMessage() for r in caplog.records if "notif_levels migré" in r.getMessage()]
    assert lines == ["réglages : notif_levels migré (9 paquets, 7 ignorés)"]
    assert server.load_config()["notif_levels"]["com.whatsapp"] == "inform"


def test_packages_route_answers_503_unless_the_engine_is_the_app(srv):
    status, body = call("/api/packages", srv)
    assert status == 503 and body == {"error": "pont indisponible"}


def test_packages_route_lists_sorted_by_label_with_a_cache(srv, monkeypatch):
    monkeypatch.setattr(phone, "set_backend", lambda config: policy.PHONE_APP)
    server.save_config({**server.load_config(), "phone_backend": "app"})
    monkeypatch.setattr(server.JarvisHandler, "packages_cache", None)
    calls = []

    def fake(token):
        calls.append(1)
        return [{"label": "Zèbre", "packageName": "com.z.z", "isSystemApp": False},
                {"label": "Agenda", "packageName": "com.a.a", "isSystemApp": True},
                {"label": "mauvais", "packageName": "pas un paquet"}]

    monkeypatch.setattr(phone, "list_apps", fake)
    status, body = call("/api/packages", srv)
    assert status == 200 and body["count"] == 2
    assert body["apps"] == [{"package": "com.a.a", "label": "Agenda", "system": True},
                            {"package": "com.z.z", "label": "Zèbre", "system": False}]
    call("/api/packages", srv)
    assert len(calls) == 1   # cache de 10 minutes
    monkeypatch.setattr(server.JarvisHandler, "packages_cache", None)


def test_packages_route_answers_503_when_the_bridge_fails(srv, monkeypatch):
    monkeypatch.setattr(phone, "set_backend", lambda config: policy.PHONE_APP)
    server.save_config({**server.load_config(), "phone_backend": "app"})
    monkeypatch.setattr(server.JarvisHandler, "packages_cache", None)

    def broken(token):
        raise phone.PhoneError("pont")

    monkeypatch.setattr(phone, "list_apps", broken)
    assert call("/api/packages", srv) == (503, {"error": "pont indisponible"})
