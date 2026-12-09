"""Réglages du serveur (cahier 1.15 §2.1, décision 12) : GET /api/settings, POST /api/config, `source` de /api/chat."""
import json
import threading
import urllib.error
import urllib.request

import pytest

from clovis import agent as agent_module
from clovis import attachments, journal, phone, policy, server, whatsnew

NEW_KEYS = {"memory_mode", "memory_days", "journal_mode", "journal_raw_days", "journal_days", "action_mode",
            "action_fixed", "action_ceiling", "copilot_apps", "copilot_cross", "copilot_ask_window_s",
            "address_form", "home_country", "copilot_proposals", "wait_timeout_s", "reply_when_locked",
            "reply_auto_channel", "reply_channel_hours", "phone_backend", "access_nag",
            # lot 4 S1 (spec v2-lot4 §3.1)
            "onboarding_done", "onboarding_step", "onboarding_replay", "welcome_read", "whatsnew_seen", "ui_lang", "assistant_name", "wake_form", "llm_provider",
            "llm_model", "llm_base_url", "llm_backup", "listen_mode", "listen_when", "stt_download_wifi_only", "pc_link",
            "pc_call",  # 1.41 f
            "gesture_wait_ms",  # lot L3 (I11)
            "notes_mode",  # lot L4 (I17)
            "reminders_mode", "memory_open_hours",  # lot S1, partie B
            "style_mode", "style_ask_register",  # 1.35
            "mute_listen", "mute_listen_auto", "mute_listen_start", "mute_listen_beep", "mute_listen_llm_provider",  # 1.36
            "mute_listen_llm_model", "mute_listen_keep", "mute_listen_apps", "mute_listen_max_min",
            "mute_listen_silence_min",
            "notif_levels", "server_wakelock", "listen_auto_actions",   # 1.48 : niveaux, verrou de veille, actions d'office
            "topo_mode", "topo_quiet_ask", "topo_vibrate", "drive_mode",
            "topo_auto", "topo_format", "topo_length", "topo_news_topics", "topo_news_queries",   # 19.5 + 1.90 + 2.8
            "topo_mails", "voice_cloud_tts",
            "routine_bonjour", "topo_locked_voice", "copilot_locked_voice",   # 1.51 + 1.57 : topo audio du matin
            "routines_mode", "routines_private",   # 1.53 : moteur de routines
            "routines_voice",   # 1.58 : routines créées et modifiées à la voix
            "routines_events",   # 1.57 : signaux de l'app (chargeur, casque, déverrouillage)
            "media_phrases", "media_app", "volume_step", "volume_ring_zero", "clock_skip_ui", "maps_mode"}   # 1.52
HOME_COUNTRIES = ["32", "33", "41", "352", "31", "49", "44", "34", "39", "1", "212", "213", "216", "961"]
MUTE_APPS = ["com.google.android.dialer", "com.whatsapp", "com.whatsapp.w4b", "com.discord",
             "org.telegram.messenger", "org.thoughtcrime.securesms", "com.facebook.orca"]
LEGACY_KEYS = {"confirm_mode", "follow_up_mode", "copilot"}
ALL_APPS = ["com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging", "org.telegram.messenger",
            "org.thoughtcrime.securesms", "com.facebook.orca", "com.instagram.android", "com.google.android.gm"]
NOTIF_DEFAULTS = {p: "inform" for p in (*ALL_APPS, "com.google.android.dialer")}


@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    bus = server.EventBus()
    server.ClovisHandler.bus = bus
    server.ClovisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.ClovisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)  # port libre : 8765 peut être pris
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"]
    httpd.shutdown()
    httpd.server_close()


def call(path, key=None, body=None):
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                 data=None if body is None else json.dumps(body).encode(),
                                 method="GET" if body is None else "POST")
    if key:
        req.add_header("X-Clovis-Key", key)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


# ---------------------------------------------------------------- lecture (validateurs communs)

def test_defaults_are_the_choices_of_owner():
    view = policy.settings_view({})
    assert view == {"confirm_mode": "money_system", "follow_up_mode": "question", "copilot": "on",
                    "memory_mode": "on", "memory_days": 30, "journal_mode": "on", "journal_raw_days": 3,
                    "journal_days": 30, "action_mode": "auto", "action_fixed": 25, "action_ceiling": 150,
                    "copilot_apps": ALL_APPS, "copilot_cross": "on", "copilot_ask_window_s": 120,
                    "address_form": "monsieur", "home_country": "32", "copilot_proposals": "sur_demande",
                    "wait_timeout_s": 60, "reply_when_locked": "on", "reply_auto_channel": "on",
                    "reply_channel_hours": 24, "phone_backend": "app",
                    "access_nag": "daily",
                    "onboarding_done": "off", "onboarding_step": 0, "onboarding_replay": "off",
                    "welcome_read": "off", "whatsnew_seen": whatsnew.RELEASE, "ui_lang": "auto", "assistant_name": "Jarvis",
                    "wake_form": "hey_name", "llm_provider": "deepseek", "llm_model": "deepseek-flash",
                    "llm_base_url": "", "llm_backup": [], "listen_mode": "continuous", "listen_when": "unlocked",
                    "stt_download_wifi_only": "on", "pc_link": "off", "pc_call": "off", "gesture_wait_ms": 800,
                    "notes_mode": "on", "reminders_mode": "on", "memory_open_hours": 12,
                    "style_mode": "exemples", "style_ask_register": "on",
                    "mute_listen": "off", "mute_listen_auto": "off", "mute_listen_start": "bouton_voix", "mute_listen_beep": "on",
                    "mute_listen_llm_provider": "mistral", "mute_listen_llm_model": "",
                    "mute_listen_keep": "acceptees", "mute_listen_apps": [], "mute_listen_max_min": 90,
                    "mute_listen_silence_min": 5,
                    "notif_levels": NOTIF_DEFAULTS, "server_wakelock": "off", "listen_auto_actions": "safe",
                    "topo_mode": "on", "topo_quiet_ask": "oui", "topo_vibrate": "demande", "drive_mode": "off",
                    "topo_auto": "off", "topo_format": "analyse", "topo_length": "defaut", "topo_news_topics": [],
                    "topo_news_queries": "", "topo_mails": "on", "voice_cloud_tts": "off",
                    "routine_bonjour": "on", "topo_locked_voice": "voix_reconnue", "copilot_locked_voice": "toujours",
                    "routines_mode": "on", "routines_private": "nombres", "routines_voice": "on", "routines_events": "off",
                    "media_phrases": "on", "media_app": "com.google.android.apps.youtube.music", "volume_step": 2,
                    "volume_ring_zero": "refuse", "clock_skip_ui": "on", "maps_mode": "d"}


@pytest.mark.parametrize("stored", [True, False, "30", 30.0, 7.5, 0, 366, None, [7], {"v": 7}])
def test_invalid_stored_int_gives_the_default(stored):
    assert policy.setting({"memory_days": stored}, "memory_days") == 30
    assert policy.setting({"memory_days": 7}, "memory_days") == 7


@pytest.mark.parametrize("stored", ["", "ON", " on", 1, None])
def test_invalid_stored_enum_gives_the_default(stored):
    assert policy.setting({"memory_mode": stored}, "memory_mode") == "on"
    assert policy.setting({"action_mode": "fixe"}, "action_mode") == "fixe"


def test_stored_app_list_keeps_only_known_packages():
    assert policy.setting({"copilot_apps": ["com.whatsapp", "com.inconnu", "com.whatsapp"]}, "copilot_apps") == [
        "com.whatsapp"]
    for bad in ([], "com.whatsapp", ["com.inconnu"], None, [1]):
        assert policy.setting({"copilot_apps": bad}, "copilot_apps") == ALL_APPS
    assert policy.setting("pas un dict", "memory_days") == 30


def test_legacy_readers_agree_with_the_settings():
    for value in ("never", "always", "x", None):
        config = {"confirm_mode": value, "follow_up_mode": value, "copilot": value}
        assert policy.setting(config, "confirm_mode") == policy.confirm_mode(value)
        assert policy.setting(config, "follow_up_mode") == policy.follow_up_mode(value)
        assert policy.setting(config, "copilot") == policy.copilot_mode(value)


# ---------------------------------------------------------------- GET /api/settings

def test_settings_route_needs_the_key_and_lists_every_setting(srv):
    assert call("/api/settings")[0] == 401
    call("/api/config", srv, {"deepseek_key": "sk-secret-zz", "portal_token": "tok-zz", "model": "m"})
    status, body = call("/api/settings", srv)
    assert status == 200
    assert set(body["settings"]) == NEW_KEYS | LEGACY_KEYS and set(body["schema"]) == NEW_KEYS | LEGACY_KEYS
    text = json.dumps(body)
    for secret in ("sk-secret-zz", "tok-zz", srv, "deepseek_key", "portal_token", "pair_key"):
        assert secret not in text
    schema = body["schema"]
    assert schema["memory_days"] == {"type": "int", "min": 1, "max": 365, "default": 30}
    assert schema["journal_raw_days"] == {"type": "int", "min": 0, "max": 30, "default": 3}
    assert schema["action_fixed"] == {"type": "int", "min": 5, "max": 200, "default": 25}
    assert schema["action_ceiling"] == {"type": "int", "min": 20, "max": 300, "default": 150}
    assert schema["copilot_ask_window_s"] == {"type": "int", "min": 30, "max": 900, "default": 120}
    assert schema["memory_open_hours"] == {"type": "int", "min": 1, "max": 72, "default": 12}
    assert schema["style_mode"] == {"type": "enum", "values": ["exemples", "profil", "off"], "default": "exemples"}
    assert schema["style_ask_register"] == {"type": "enum", "values": ["on", "off"], "default": "on"}
    assert schema["reminders_mode"] == {"type": "enum", "values": ["on", "off"], "default": "on"}
    assert schema["action_mode"] == {"type": "enum", "values": ["auto", "fixe"], "default": "auto"}
    assert schema["confirm_mode"]["values"] == ["never", "money_system", "always"]
    assert schema["copilot_apps"] == {"type": "list", "choices": ALL_APPS, "default": ALL_APPS}
    assert schema["mute_listen_apps"] == {"type": "list", "choices": MUTE_APPS, "default": [], "allow_empty": True}
    assert schema["mute_listen_max_min"] == {"type": "int", "min": 15, "max": 180, "default": 90}
    assert schema["mute_listen_llm_model"] == {"type": "text", "min": 0, "max": 100, "default": ""}
    assert schema["notif_levels"] == {"type": "map", "values": ["ignore", "silent", "inform", "important"],
                                      "default": NOTIF_DEFAULTS, "max": 500}
    assert schema["server_wakelock"] == {"type": "enum", "values": ["on", "off"], "default": "off"}
    assert schema["listen_auto_actions"] == {"type": "enum", "values": ["off", "safe"], "default": "safe"}


# ---------------------------------------------------------------- POST /api/config

def test_config_accepts_bounded_ints_and_answers_with_all_settings(srv):
    status, body = call("/api/config", srv, {"memory_days": 7, "action_mode": "fixe", "action_fixed": 40,
                                             "journal_raw_days": 0})
    assert status == 200 and body["ok"] is True
    assert body["settings"]["memory_days"] == 7 and body["settings"]["action_fixed"] == 40
    assert body["settings"]["journal_raw_days"] == 0 and body["settings"]["action_mode"] == "fixe"
    assert body["confirm_mode"] == "money_system" and body["follow_up_mode"] == "question" and body["copilot"] == "on"
    saved = server.load_config()
    assert saved["memory_days"] == 7 and saved["action_mode"] == "fixe"
    assert call("/api/settings", srv)[1]["settings"]["action_fixed"] == 40


@pytest.mark.parametrize("body,key", [
    ({"memory_days": True}, "memory_days"), ({"memory_days": "30"}, "memory_days"),
    ({"memory_days": 7.5}, "memory_days"), ({"memory_days": 0}, "memory_days"), ({"memory_days": 366}, "memory_days"),
    ({"action_ceiling": 301}, "action_ceiling"), ({"action_ceiling": 19}, "action_ceiling"),
    ({"action_fixed": 4}, "action_fixed"), ({"journal_raw_days": -1}, "journal_raw_days"),
    ({"journal_days": 400}, "journal_days"), ({"copilot_ask_window_s": 29}, "copilot_ask_window_s"),
    ({"memory_open_hours": 0}, "memory_open_hours"), ({"memory_open_hours": 73}, "memory_open_hours"),
    ({"memory_open_hours": "12"}, "memory_open_hours"), ({"style_mode": "oui"}, "style_mode"),
    ({"style_ask_register": "peut-être"}, "style_ask_register"), ({"reminders_mode": "oui"}, "reminders_mode"),
    ({"memory_mode": "peut-être"}, "memory_mode"), ({"journal_mode": True}, "journal_mode"),
    ({"action_mode": "AUTO"}, "action_mode"), ({"copilot_cross": 1}, "copilot_cross"),
    ({"copilot_apps": "com.whatsapp"}, "copilot_apps"), ({"copilot_apps": ["com.evil.app"]}, "copilot_apps"),
    ({"copilot_apps": [1]}, "copilot_apps"), ({"deepseek_key": 5}, "deepseek_key"),
    ({"memory_days": 9, "action_fixed": 999}, "action_fixed"),
])
def test_invalid_value_is_refused_with_its_key_and_nothing_is_written(srv, body, key):
    status, answer = call("/api/config", srv, body)
    assert status == 400 and key in answer["error"]
    saved = server.load_config()
    assert all(name not in saved for name in body)


def test_address_form_and_home_country_are_server_settings(srv):
    # Relecture 1.15, 2e passe : la forme d'adresse et le pays sont des réglages.
    schema = call("/api/settings", srv)[1]["schema"]
    assert schema["address_form"] == {"type": "enum", "values": ["monsieur", "madame", "aucune"], "default": "monsieur"}
    assert schema["home_country"] == {"type": "enum", "values": HOME_COUNTRIES, "default": "32"}
    status, body = call("/api/config", srv, {"address_form": "aucune", "home_country": " 41 "})
    assert status == 200 and body["settings"]["address_form"] == "aucune" and body["settings"]["home_country"] == "41"
    assert server.load_config()["home_country"] == "41"
    for bad in ({"address_form": "Monsieur"}, {"address_form": "mademoiselle"}, {"home_country": 41},
                {"home_country": "99"}, {"home_country": "+41"}):
        status, answer = call("/api/config", srv, bad)
        assert status == 400 and next(iter(bad)) in answer["error"]
    assert policy.setting({"home_country": 33}, "home_country") == "32"
    assert policy.setting({"address_form": "madame"}, "address_form") == "madame"


def test_empty_app_list_is_refused_with_the_contract_message(srv):
    status, answer = call("/api/config", srv, {"copilot_apps": []})
    assert status == 400
    assert answer == {"error": "copilot_apps : au moins une appli (pour tout couper : interrupteur Copilote)"}


def test_mute_listen_apps_accepts_an_empty_list_and_only_that_list(srv):
    status, body = call("/api/config", srv, {"mute_listen_apps": ["com.discord", "com.discord", "com.whatsapp"]})
    assert status == 200 and body["settings"]["mute_listen_apps"] == ["com.whatsapp", "com.discord"]
    status, body = call("/api/config", srv, {"mute_listen_apps": []})
    assert status == 200 and body["settings"]["mute_listen_apps"] == []
    assert server.load_config()["mute_listen_apps"] == []      # vide lu tel quel, jamais remplacé par le défaut
    assert policy.setting({"mute_listen_apps": []}, "mute_listen_apps") == []
    assert policy.setting({"mute_listen_apps": "com.discord"}, "mute_listen_apps") == []
    assert policy.setting({"mute_listen_apps": ["com.inconnu"]}, "mute_listen_apps") == []
    assert call("/api/config", srv, {"mute_listen_apps": ["com.evil.app"]})[0] == 400
    assert call("/api/config", srv, {"copilot_apps": []})[0] == 400      # les autres listes restent non vides


def test_mute_listen_model_may_be_empty_and_is_bounded(srv):
    assert call("/api/config", srv, {"mute_listen_llm_model": ""})[0] == 200
    assert call("/api/config", srv, {"mute_listen_llm_model": "mistral-large-latest"})[0] == 200
    for bad in ("a b", "x" * 101, "é"):
        assert call("/api/config", srv, {"mute_listen_llm_model": bad})[0] == 400
    assert call("/api/config", srv, {"mute_listen": "on", "mute_listen_max_min": 14})[0] == 400
    assert call("/api/config", srv, {"mute_listen_silence_min": 16})[0] == 400
    assert policy.setting({}, "mute_listen") == "off"


def test_listen_mode_of_the_wake_loop_is_untouched():
    assert policy.setting({}, "listen_mode") == "continuous"
    assert policy.SETTINGS["listen_mode"].values == ("continuous", "conditional", "on_demand")


def test_app_list_is_a_deduplicated_subset(srv):
    status, body = call("/api/config", srv, {"copilot_apps": ["com.google.android.gm", " com.whatsapp", "com.whatsapp"]})
    assert status == 200 and body["settings"]["copilot_apps"] == ["com.whatsapp", "com.google.android.gm"]
    assert server.load_config()["copilot_apps"] == ["com.whatsapp", "com.google.android.gm"]


def test_unknown_keys_alone_are_refused_and_never_written(srv):
    status, _ = call("/api/config", srv, {"pair_key": "pirate", "inconnu": 1})
    assert status == 400 and server.load_config()["pair_key"] == srv
    assert call("/api/config", srv, {"memory_mode": "off", "pair_key": "pirate"})[0] == 200
    assert server.load_config()["pair_key"] == srv and server.load_config()["memory_mode"] == "off"


def test_legacy_error_messages_are_unchanged():
    assert server.config_changes({"confirm_mode": "x"})[1] == "confirm_mode doit valoir never, money_system ou always"
    assert server.config_changes({"follow_up_mode": "x"})[1] == "follow_up_mode doit valoir never, question ou always"
    assert server.config_changes({"copilot": "x"})[1] == "copilot doit valoir on ou off"
    assert server.config_changes({"confirm_mode": " never "}) == ({"confirm_mode": "never"}, None)


# ---------------------------------------------------------------- source de /api/chat

@pytest.mark.parametrize("body,expected", [({"source": "voix"}, "voix"), ({"source": "page"}, "page"),
                                           ({"source": "autre"}, "page"), ({"source": 3}, "page"), ({}, "page")])
def test_chat_source_is_passed_to_the_agent(srv, monkeypatch, body, expected):
    seen = []
    monkeypatch.setattr(server.ClovisHandler.agent, "submit", lambda text, ids, source: seen.append(source))
    status, _ = call("/api/chat", srv, {"text": "bonjour", **body})
    assert status == 202 and seen == [expected]


def test_build_agent_wires_memory_and_journal_in_the_config_dir(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    try:
        built, journal_obj = server.build_agent(server.EventBus())
        assert journal.current() is journal_obj and journal_obj.directory == tmp_path / "journal"
        assert built._memory is not None and built._memory._path == tmp_path / "memory.json"
    finally:
        journal.configure(None)
    assert journal.current().directory is None


def test_home_1_caribbean_area_codes_are_foreign():
    assert policy.is_foreign_number("+1 876 555 0123", "1") is True
    assert policy.is_foreign_number("+18095550123", "1") is True
    assert policy.is_foreign_number("+1 212 555 0123", "1") is False
    assert policy.is_foreign_number("+1 416 555 0123", "1") is False
    assert policy.is_foreign_number("+33 6 12 34 56 78", "1") is True
    assert policy.is_foreign_number("+1 876 555 0123", "32") is True


def test_copilot_proposals_setting_defaults_to_on_request_and_is_validated(srv):
    assert policy.setting({}, "copilot_proposals") == "sur_demande"
    for stored in ("", "D_OFFICE", True, 1, None):
        assert policy.setting({"copilot_proposals": stored}, "copilot_proposals") == "sur_demande"
    assert policy.setting({"copilot_proposals": "d_office"}, "copilot_proposals") == "d_office"
    schema = call("/api/settings", srv)[1]["schema"]
    assert schema["copilot_proposals"] == {"type": "enum", "values": ["sur_demande", "d_office"],
                                           "default": "sur_demande"}
    assert call("/api/settings", srv)[1]["settings"]["copilot_proposals"] == "sur_demande"
    status, body = call("/api/config", srv, {"copilot_proposals": "d_office"})
    assert status == 200 and body["settings"]["copilot_proposals"] == "d_office"
    assert server.load_config()["copilot_proposals"] == "d_office"
    for bad in ("toujours", "Sur_demande", True, 0):
        status, answer = call("/api/config", srv, {"copilot_proposals": bad})
        assert status == 400 and "copilot_proposals" in answer["error"]
    assert server.load_config()["copilot_proposals"] == "d_office"


def test_mute_listen_auto_is_off_by_default_and_validated(srv):
    assert policy.setting({}, "mute_listen_auto") == "off"
    assert policy.setting({"mute_listen_auto": "peut-etre"}, "mute_listen_auto") == "off"
    status, body = call("/api/config", srv, {"mute_listen_auto": "on"})
    assert status == 200 and body["settings"]["mute_listen_auto"] == "on"
    assert call("/api/settings", srv)[1]["settings"]["mute_listen_auto"] == "on"
    for bad in ("oui", True, 1, None, ["on"]):
        assert call("/api/config", srv, {"mute_listen_auto": bad})[0] == 400
    assert call("/api/config", srv, {"mute_listen_auto": "off"})[1]["settings"]["mute_listen_auto"] == "off"


def test_pc_call_is_off_by_default_and_validated(srv):   # 1.41 f
    assert policy.setting({}, "pc_call") == "off"
    assert policy.setting({"pc_call": "peut-etre"}, "pc_call") == "off"
    assert call("/api/settings", srv)[1]["schema"]["pc_call"] == {"type": "enum", "values": ["on", "off"], "default": "off"}
    status, body = call("/api/config", srv, {"pc_call": "on"})
    assert status == 200 and body["settings"]["pc_call"] == "on"
    for bad in ("oui", True, 1, None, ["on"]):
        assert call("/api/config", srv, {"pc_call": bad})[0] == 400
    assert call("/api/config", srv, {"pc_call": "off"})[1]["settings"]["pc_call"] == "off"


# ---------------------------------------------------------------- 1.41 : état « rejeu de l'accueil » côté serveur

def test_onboarding_replay_exists_defaults_to_off_and_is_validated():
    assert policy.settings_view({})["onboarding_replay"] == "off"
    assert policy.settings_schema()["onboarding_replay"] == {"type": "enum", "values": ["on", "off"], "default": "off"}
    assert policy.setting({"onboarding_replay": "on"}, "onboarding_replay") == "on"
    assert policy.setting({"onboarding_replay": "oui"}, "onboarding_replay") == "off"
    assert policy.check_setting("onboarding_replay", "on") == ("on", None)
    assert policy.check_setting("onboarding_replay", "peut-être")[1]


def test_onboarding_replay_is_written_and_read_back(srv):
    assert call("/api/settings", srv)[1]["settings"]["onboarding_replay"] == "off"
    status, body = call("/api/config", srv, {"onboarding_done": "off", "onboarding_step": 0, "onboarding_replay": "on"})
    assert status == 200 and body["settings"]["onboarding_replay"] == "on"
    assert server.load_config()["onboarding_replay"] == "on"
    assert call("/api/settings", srv)[1]["settings"]["onboarding_replay"] == "on"
    assert call("/api/config", srv, {"onboarding_replay": "x"})[0] == 400
    assert call("/api/settings", srv)[1]["settings"]["onboarding_replay"] == "on"


def test_finishing_the_welcome_without_the_flag_resets_the_replay_flag(srv):
    call("/api/config", srv, {"onboarding_done": "off", "onboarding_replay": "on"})
    status, body = call("/api/config", srv, {"onboarding_done": "on", "onboarding_step": 13})
    assert status == 200 and body["settings"]["onboarding_replay"] == "off"
    assert server.load_config()["onboarding_replay"] == "off"


def test_the_replay_flag_given_explicitly_is_kept_and_other_writes_leave_it_alone(srv):
    call("/api/config", srv, {"onboarding_done": "off", "onboarding_replay": "on"})
    call("/api/config", srv, {"onboarding_step": 4})
    assert server.load_config()["onboarding_replay"] == "on"           # une étape ne termine pas le rejeu
    call("/api/config", srv, {"onboarding_done": "on", "onboarding_replay": "on"})
    assert server.load_config()["onboarding_replay"] == "on"           # valeur donnée : respectée


# ---------------------------------------------------------------- 1.52 : musique, volume, horloge, guidage

@pytest.mark.parametrize("key,good,bad", [
    ("media_phrases", ["on", "off"], ["", "ON", "oui", 1, None]),
    ("volume_ring_zero", ["refuse", "allow"], ["", "refuser", "oui", None]),
    ("clock_skip_ui", ["on", "off"], ["", "non", True, None]),
    ("maps_mode", ["d", "w", "b", "l"], ["", "x", "D", "car", None]),
])
def test_media_enum_settings(key, good, bad):
    default = policy.SETTINGS[key].default
    for value in good:
        assert policy.setting({key: value}, key) == value
        assert policy.check_setting(key, value) == (value, None)
    for value in bad:
        assert policy.setting({key: value}, key) == default
        assert policy.check_setting(key, value)[1] is not None


@pytest.mark.parametrize("value,ok", [(1, True), (2, True), (5, True), (0, False), (6, False), (-1, False),
                                      (2.0, False), ("2", False), (True, False), (None, False)])
def test_volume_step_is_an_integer_from_one_to_five(value, ok):
    assert policy.setting({"volume_step": value}, "volume_step") == (value if ok else 2)
    assert (policy.check_setting("volume_step", value)[1] is None) is ok


@pytest.mark.parametrize("value,ok", [
    ("com.google.android.apps.youtube.music", True), ("com.spotify.music", True), ("deezer.android.app", True),
    ("", False), ("pas un paquet", False), ("com..x", False), ("x" * 120, False),
    ("com.exemple;rm", False), (None, False), (5, False)])
def test_media_app_is_a_package_name(value, ok):
    default = "com.google.android.apps.youtube.music"
    assert policy.setting({"media_app": value}, "media_app") == (value if ok else default)
    assert (policy.check_setting("media_app", value)[1] is None) is ok


def test_a_stored_media_app_with_spaces_is_not_valid():
    assert policy.setting({"media_app": " com.spotify.music"}, "media_app") == "com.google.android.apps.youtube.music"


def test_the_new_settings_travel_through_the_config_route(srv):
    body = {"media_phrases": "off", "media_app": "com.spotify.music", "volume_step": 4, "volume_ring_zero": "allow",
            "clock_skip_ui": "off", "maps_mode": "w"}
    status, answer = call("/api/config", srv, body)
    assert status == 200
    status, view = call("/api/settings", srv)
    assert status == 200 and {key: view["settings"][key] for key in body} == body
    assert call("/api/config", srv, {"volume_step": 9})[0] == 400
    assert call("/api/config", srv, {"maps_mode": "x"})[0] == 400


def test_the_six_new_settings_have_one_line_each_in_the_actions_group():
    from pathlib import Path

    page = (Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
    kinds = {"media_phrases": "bool", "media_app": "text", "volume_step": "int", "volume_ring_zero": "enum",
             "clock_skip_ui": "bool", "maps_mode": "enum"}
    for key, kind in kinds.items():
        lines = [line for line in page.splitlines() if 'key: "%s"' % key in line]
        assert len(lines) == 1, key
        assert 'group: "actions"' in lines[0] and 'where: "server"' in lines[0] and 'kind: "%s"' % kind in lines[0], key
    for key in ("volume_ring_zero", "maps_mode"):   # les choix de la page sont exactement les valeurs du serveur
        block = page[page.index('key: "%s"' % key):]
        block = block[:block.index("hint:")]
        values = [pair.split(":")[0].strip() for pair in block[block.index("choices: {") + 10:block.index("}")].split('",')]
        assert values == list(policy.SETTINGS[key].values), key


def test_routines_events_is_off_by_default_and_rejects_bad_values():
    assert policy.setting({}, "routines_events") == "off"
    assert policy.check_setting("routines_events", "on") == ("on", None)
    for bad in ("", "oui", True, None):
        assert policy.check_setting("routines_events", bad)[1] is not None
        assert policy.setting({"routines_events": bad}, "routines_events") == "off"


def test_routines_events_travels_through_the_config_route(srv):
    assert call("/api/config", srv, {"routines_events": "on"})[0] == 200
    assert call("/api/settings", srv)[1]["settings"]["routines_events"] == "on"
    assert call("/api/config", srv, {"routines_events": "zzz"})[0] == 400
