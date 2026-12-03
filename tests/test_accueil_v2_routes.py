"""Accueil v2 (section 8) : routes `/api/intro*`, réglages `welcome_read` et `whatsnew_seen`, démarrage, ledger à la fin de
l'accueil, compteur de demandes, « bonjour » dans `_chat`. Serveur de test sur un port libre, modèle simulé."""
import json
import threading
import time
import urllib.error
import urllib.request

import pytest

from clovis import agent as agent_module
from clovis import attachments, intro, intro_store, llm, phone, policy, server, whatsnew

FIRST_DAY = "2026-11-26"


def call(path, key=None, body=None, raw=None):
    data = raw if raw is not None else (None if body is None else json.dumps(body).encode())
    request = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path), data=data,
                                     method="GET" if data is None else "POST")
    if key:
        request.add_header("X-Clovis-Key", key)
    try:
        with urllib.request.urlopen(request, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


class Collector:
    def __init__(self):
        self.events = []

    def __call__(self, kind, data):
        self.events.append((kind, data))


@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    monkeypatch.setattr(llm, "chat", lambda api_key, messages, tools, model=llm.DEFAULT_MODEL:
                        {"role": "assistant", "content": "D'accord."})
    bus = server.EventBus()
    server.ClovisHandler.bus = bus
    server.ClovisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.ClovisHandler.copilot = None
    server.ClovisHandler.topo_desk = None
    server.ClovisHandler.trial = server.onboarding_trial.TrialLock()
    config = server.load_config()
    config.update({"onboarding_done": "on", "deepseek_key": "sk-essai"})
    server.save_config(config)
    store = intro_store.IntroStore(tmp_path / intro_store.FILE_NAME, server.load_config)
    store.mutate(lambda led, today: (intro.empty(FIRST_DAY, False), None))   # installation neuve ancienne
    server.ClovisHandler.agent.intro = store
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield config["pair_key"], store, bus, tmp_path
    httpd.shutdown()
    httpd.server_close()
    server.ClovisHandler.agent.intro = None


GETS = ("/api/intro?moment=open", "/api/intro?moment=poll")
POSTS = (("/api/intro/shown", {"id": "battery"}), ("/api/intro/decide", {"id": "battery", "choice": "later"}),
         ("/api/intro/ask", {"id": "voice"}), ("/api/intro/reduced_later", {}), ("/api/onboarding/trial", {"on": True}))


def test_every_route_needs_the_key(srv):
    for path in GETS:
        assert call(path)[0] == 401 and call(path, "mauvaise")[0] == 401
    for path, body in POSTS:
        assert call(path, body=body)[0] == 401 and call(path, "mauvaise", body)[0] == 401


def test_get_shape_and_unknown_moment(srv):
    key, store, _, _ = srv
    status, view = call("/api/intro?moment=poll", key)
    assert status == 200 and set(view) == {"pending", "items", "per_day", "shown_today", "reduced_later", "whatsnew"}
    assert view["per_day"] == 2 and view["shown_today"] == 0 and view["pending"] is None
    assert [row["id"] for row in view["items"]] == list(intro.IDS) and {row["state"] for row in view["items"]} == {"todo"}
    assert set(view["whatsnew"]) == {"release", "seen", "entries"} and view["whatsnew"]["release"] == whatsnew.RELEASE
    assert call("/api/intro?moment=bizarre", key)[0] == 400
    assert call("/api/intro", key)[0] == 200   # sans moment : « poll », jamais un jugement


def test_whatsnew_is_due_until_the_user_says_got_it(srv):
    key, _, _, _ = srv
    config = server.load_config()
    server.save_config({**config, "whatsnew_seen": "1.60"})
    entries = call("/api/intro?moment=poll", key)[1]["whatsnew"]["entries"]
    assert [e["version"] for e in entries] == ["1.61"] and len(entries[0]["lines"]) == 3
    assert call("/api/config", key, {"whatsnew_seen": whatsnew.RELEASE})[0] == 200
    assert call("/api/intro?moment=poll", key)[1]["whatsnew"]["entries"] == []


def test_open_judges_the_fixed_fallbacks_once_and_keeps_the_same_card_until_it_is_shown(srv, monkeypatch):
    key, store, _, _ = srv
    monkeypatch.setattr("clovis.agent_intro.facts", lambda agent: intro.Facts(hour=21))
    status, view = call("/api/intro?moment=open", key)
    assert status == 200 and view["pending"]["id"] == "battery" and view["pending"]["voice"] is False
    assert view["pending"]["subject"] == "la batterie"
    assert view["pending"]["spoken"] == "Je vous ai mis une carte à l'écran, Monsieur : la batterie."
    again = call("/api/intro?moment=open", key)[1]
    assert again["pending"]["id"] == "battery"   # une seule carte par ouverture : celle qui attend
    assert call("/api/intro/shown", key, {"id": "battery"}) == (200, {"ok": True, "shown_today": 1})
    nxt = call("/api/intro?moment=open", key)[1]
    assert nxt["pending"]["id"] == "voiceprint" and nxt["shown_today"] == 1


def test_open_during_the_welcome_judges_nothing(srv, monkeypatch):
    key, _, _, _ = srv
    monkeypatch.setattr("clovis.agent_intro.facts", lambda agent: intro.Facts(hour=21))
    server.save_config({**server.load_config(), "onboarding_done": "off"})
    assert call("/api/intro?moment=open", key)[1]["pending"] is None


def test_open_for_an_installed_user_proposes_no_fixed_fallback(srv, monkeypatch):
    key, store, _, _ = srv
    store.mutate(lambda led, today: (intro.empty(FIRST_DAY, True), None))
    monkeypatch.setattr("clovis.agent_intro.facts", lambda agent: intro.Facts(hour=21))
    assert call("/api/intro?moment=open", key)[1]["pending"] is None


def test_the_spoken_line_follows_address_form(srv, monkeypatch):
    key, store, _, _ = srv
    store.mutate(lambda led, today: (intro.propose(led, "drive", True, 5, store.now()), None))
    server.save_config({**server.load_config(), "address_form": "madame"})
    pending = call("/api/intro?moment=poll", key)[1]["pending"]
    assert pending == {"id": "drive", "voice": True, "exchange": 5, "subject": "le Drive",
                       "spoken": "Je vous ai mis une carte à l'écran, Madame : le Drive."}
    server.save_config({**server.load_config(), "address_form": "aucune"})
    assert call("/api/intro?moment=poll", key)[1]["pending"]["spoken"] == "Je vous ai mis une carte à l'écran : le Drive."


def test_shown_conflict_cap_and_bad_id(srv):
    key, store, _, _ = srv
    assert call("/api/intro/shown", key, {"id": "battery"})[0] == 409   # rien n'attend
    assert call("/api/intro/shown", key, {"id": "inconnu"})[0] == 400
    assert call("/api/intro/shown", key, {})[0] == 400
    assert call("/api/intro/shown", key, raw=b"pas du json")[0] == 400
    store.mutate(lambda led, today: (intro.propose({**led, "shown_today": 2}, "battery", False, 0, store.now()), None))
    status, body = call("/api/intro/shown", key, {"id": "battery"})
    assert status == 429 and store.snapshot()["held"] == ["battery"] and store.snapshot()["pending"] is None
    assert store.snapshot()["shown_today"] == 2


def test_decide_choices_and_errors(srv):
    key, store, _, _ = srv
    assert call("/api/intro/decide", key, {"id": "inconnu", "choice": "later"})[0] == 400
    assert call("/api/intro/decide", key, {"id": "battery", "choice": "peut-etre"})[0] == 400
    assert call("/api/intro/decide", key, {"id": "battery"})[0] == 400
    status, body = call("/api/intro/decide", key, {"id": "battery", "choice": "later"})
    assert status == 200 and {"id": "battery", "state": "later"} in body["items"] and len(body["items"]) == 22
    assert {"id": "battery", "state": "parked"} in call("/api/intro/decide", key, {"id": "battery", "choice": "later"})[1]["items"]
    assert {"id": "drive", "state": "never"} in call("/api/intro/decide", key, {"id": "drive", "choice": "never"})[1]["items"]
    assert {"id": "drive", "state": "todo"} in call("/api/intro/decide", key, {"id": "drive", "choice": "reopen"})[1]["items"]
    assert {"id": "notes", "state": "done"} in call("/api/intro/decide", key, {"id": "notes", "choice": "done"})[1]["items"]


def test_never_on_an_access_line_calls_note_never_for_every_access_behind_it(srv):
    key, _, _, _ = srv
    desk = server.ClovisHandler.agent.access
    asked = []
    desk.note_never = lambda access_id: asked.append(access_id)
    call("/api/intro/decide", key, {"id": "calls_sms", "choice": "never"})
    call("/api/intro/decide", key, {"id": "accessibility", "choice": "never"})
    call("/api/intro/decide", key, {"id": "battery", "choice": "never"})   # pas une ligne d'accès
    call("/api/intro/decide", key, {"id": "contacts", "choice": "later"})   # « Plus tard » n'éteint rien
    assert asked == ["call", "call_log", "sms_read", "sms_send", "accessibility", "restricted"]


def test_decide_reset_reopens_only_what_is_not_switched_off(srv):
    key, store, _, _ = srv
    call("/api/intro/decide", key, {"id": "voiceprint", "choice": "done"})
    call("/api/intro/decide", key, {"id": "parle", "choice": "never"})
    call("/api/intro/decide", key, {"id": "voiceprint", "choice": "reopen", "reset": True})
    call("/api/intro/decide", key, {"id": "parle", "choice": "reopen", "reset": True})
    call("/api/intro/decide", key, {"id": "notes", "choice": "done"})
    call("/api/intro/decide", key, {"id": "notes", "choice": "reopen", "reset": True})   # hors voix : inchangé
    states = {row["id"]: row["state"] for row in intro.items_view(store.snapshot())}
    assert (states["voiceprint"], states["parle"], states["notes"]) == ("todo", "never", "done")


def test_ask_is_voice_only_and_allowed_once(srv):
    key, store, _, _ = srv
    assert call("/api/intro/ask", key, {"id": "battery"})[0] == 400
    assert call("/api/intro/ask", key, {})[0] == 400
    assert call("/api/intro/ask", key, {"id": "voice"}) == (200, {"allowed": True})
    assert call("/api/intro/ask", key, {"id": "voice"}) == (200, {"allowed": False})
    assert store.snapshot()["shown_today"] == 0   # le lien ne compte pas dans les deux par jour


def test_ask_is_refused_when_the_user_switched_voice_off(srv):
    key, _, _, _ = srv
    call("/api/intro/decide", key, {"id": "voice", "choice": "never"})
    assert call("/api/intro/ask", key, {"id": "voice"}) == (200, {"allowed": False})


def test_reduced_later_is_bounded_to_two(srv):
    key, _, _, _ = srv
    assert [call("/api/intro/reduced_later", key, {})[1]["reduced_later"] for _ in range(4)] == [1, 2, 2, 2]
    assert call("/api/intro?moment=poll", key)[1]["reduced_later"] == 2


# ---------------------------------------------------------------- réglages et démarrage

def test_settings_welcome_read_and_whatsnew_seen_are_read_and_validated(srv):
    key, _, _, _ = srv
    settings = call("/api/settings", key)[1]
    assert "welcome_read" in settings["settings"] and "whatsnew_seen" in settings["settings"]
    assert settings["schema"]["welcome_read"]["values"] == ["on", "off"]
    assert settings["schema"]["whatsnew_seen"] == {"type": "text", "min": 3, "max": 5, "default": whatsnew.RELEASE}
    assert call("/api/config", key, {"welcome_read": "on", "whatsnew_seen": "1.9"})[0] == 200
    assert call("/api/config", key, {"whatsnew_seen": "2.0"})[0] == 200
    for bad in ("1.", "1.x", "0.1", "1.1000", "1", "", "v1.61", "1.6100"):
        assert call("/api/config", key, {"whatsnew_seen": bad})[0] == 400, bad
    assert call("/api/config", key, {"welcome_read": "peut-etre"})[0] == 400


def test_settle_welcome_for_an_installed_user_writes_once(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    server.save_config({**server.load_config(), "deepseek_key": "sk-essai"})
    server.settle_onboarding()
    server.settle_welcome()
    config = server.load_config()
    assert config["onboarding_done"] == "on" and config["welcome_read"] == "on" and config["whatsnew_seen"] == "1.60"
    assert whatsnew.due(config["whatsnew_seen"])   # la carte de mise à jour est due
    # « Rejouer l'accueil » : onboarding_done repasse à off, les deux clés ne bougent plus
    server.save_config({**config, "onboarding_done": "off", "onboarding_step": 0, "onboarding_replay": "on"})
    server.settle_welcome()
    assert policy.setting(server.load_config(), "welcome_read") == "on"
    assert server.load_config()["whatsnew_seen"] == "1.60"
    server.save_config({**server.load_config(), "whatsnew_seen": "1.61"})
    server.settle_welcome()
    assert server.load_config()["whatsnew_seen"] == "1.61"


def test_settle_welcome_for_a_new_install_writes_only_the_release(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    server.load_config()
    server.settle_onboarding()
    server.settle_welcome()
    config = server.load_config()
    assert config["onboarding_done"] == "off" and "welcome_read" not in config and config["whatsnew_seen"] == whatsnew.RELEASE
    assert policy.setting(config, "welcome_read") == "off" and whatsnew.due(config["whatsnew_seen"]) == []


def test_defaults_without_the_keys(monkeypatch):
    assert policy.setting({}, "welcome_read") == "off" and policy.setting({}, "whatsnew_seen") == whatsnew.RELEASE
    assert policy.setting({"whatsnew_seen": "n'importe"}, "whatsnew_seen") == whatsnew.RELEASE


# ---------------------------------------------------------------- fin de l'accueil, rejeu

def test_a_new_install_gets_its_ledger_at_the_end_of_the_welcome_and_not_at_a_replay(srv, tmp_path):
    key, store, _, folder = srv
    path = folder / intro_store.FILE_NAME
    path.unlink()
    store.reload()
    server.save_config({**server.load_config(), "onboarding_done": "off", "onboarding_replay": "off"})
    assert call("/api/intro?moment=open", key)[1]["pending"] is None and not path.exists()   # virtuel pendant l'accueil
    assert call("/api/config", key, {"onboarding_done": "on"})[0] == 200
    assert path.exists() and json.loads(path.read_text(encoding="utf-8"))["migrated"] is False
    # un rejeu ne remet rien à zéro : le ledger reste, `reduced_later` repart de 0
    call("/api/intro/reduced_later", key, {})
    assert call("/api/config", key, {"onboarding_done": "off", "onboarding_replay": "on", "onboarding_step": 0})[0] == 200
    assert call("/api/intro?moment=poll", key)[1]["reduced_later"] == 0
    first_day = json.loads(path.read_text(encoding="utf-8"))["first_day"]
    assert call("/api/config", key, {"onboarding_done": "on"})[0] == 200
    assert json.loads(path.read_text(encoding="utf-8"))["first_day"] == first_day


def test_without_a_store_the_routes_answer_503(srv):
    key, _, _, _ = srv
    server.ClovisHandler.agent.intro = None
    assert call("/api/intro?moment=poll", key)[0] == 503 and call("/api/intro/shown", key, {"id": "battery"})[0] == 503


# ---------------------------------------------------------------- compteur de demandes (section 6, garde 3)

def test_the_request_counter_moves_for_chat_stop_and_deliver(srv):
    key, _, _, _ = srv
    agent = server.ClovisHandler.agent
    before = agent.requests
    assert call("/api/chat", key, {"text": "suivant"})[0] == 202
    assert agent.requests == before + 1
    deadline = time.time() + 5
    while agent.busy and time.time() < deadline:
        time.sleep(0.01)
    call("/api/stop", key, {})
    assert agent.requests == before + 2
    call("/api/copilot/deliver", key, {"id": "b1", "locked": False, "via": "wake"})   # 503 : copilote absent, compté quand même
    assert agent.requests == before + 3


# ---------------------------------------------------------------- « bonjour » pris par le topo dans _chat

class FakeTopo:
    def __init__(self):
        self.said = []

    def cancel_wait(self):
        return None

    def voice(self, text, deferred=False, check=None, greet=True):
        self.said.append(text)
        return True

    def is_active(self):
        return False


def test_bonjour_taken_by_the_topo_raises_the_card_after_the_202(srv, monkeypatch):
    key, store, bus, _ = srv
    server.ClovisHandler.topo_desk = FakeTopo()
    try:
        assert call("/api/chat", key, {"text": "Bonjour", "source": "voix"}) == (202, {"ok": True, "topo": True})
        deadline = time.time() + 5   # l'événement part juste après la réponse 202
        while time.time() < deadline and not [e for e in bus.since(0, 0) if e["type"] == "intro"]:
            time.sleep(0.01)
        events = [e for e in bus.since(0, 0) if e["type"] == "intro"]
        assert [e["data"]["id"] for e in events] == ["drive"] and events[0]["data"]["voice"] is True
        assert call("/api/chat", key, {"text": "bonjour tout le monde", "source": "page"})[0] == 202
        time.sleep(0.2)
        assert len([e for e in bus.since(0, 0) if e["type"] == "intro"]) == 1   # pas réduit à « bonjour » : aucune carte
    finally:
        server.ClovisHandler.topo_desk = None
