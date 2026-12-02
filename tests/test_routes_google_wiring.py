"""1.48 L6 (branchement serveur-coeur) : routes /api/google/*, tri des mails sur la notification Gmail, import tardif et
protégé des modules de serveur-google. Aucun réseau : modules et compte simulés."""
import json
import logging
import re
import threading
import time
from types import SimpleNamespace

import pytest

from clovis import copilot_rules, google_wiring, llm, notif_ledger, server
from clovis.copilot import State
from tests import notif_harness as nh

CLIENT_ID = "123456789012-abcdefgh12345678.apps.googleusercontent.com"
GM = copilot_rules.GMAIL


class GErr(Exception):
    def __init__(self, code):
        super().__init__(code)
        self.code = code


class FakeAuth:
    def __init__(self, connected=False):
        self.on, self.begun, self.closed, self.revoked, self.fail = connected, [], False, True, None

    def connected(self):
        return self.on

    def has_scope(self, service):
        return self.on

    def status(self):
        return {"connected": self.on, "client_set": True, "pending": False, "scopes": ["gmail.modify"], "since": 5, "error": ""}

    def begin(self, client_id, secret):
        if self.fail:
            raise GErr(self.fail)
        self.begun.append((client_id, secret))
        return {"auth_url": "https://accounts.google.com/o/oauth2/v2/auth?x=1", "expires_s": 600}

    def disconnect(self):
        self.on = False
        return self.revoked

    def close(self):
        self.closed = True


def fake_hub(harness, connected=False, mail=None):
    hub = google_wiring.GoogleHub(server.CONFIG_DIR, server.load_config, harness.copilot, server.ClovisHandler.ledger,
                                  harness.copilot.cached_names)
    hub.auth = FakeAuth(connected)
    hub._auth_mod = SimpleNamespace(CLIENT_ID_RE=re.compile(r"^[0-9]{6,20}-[a-z0-9]{8,64}\.apps\.googleusercontent\.com$"),
                                    CLIENT_SECRET_RE=re.compile(r"^[\x21-\x7e]{0,100}$"), GoogleError=GErr)
    hub._mail_mod = mail
    server.ClovisHandler.google = hub
    return hub


@pytest.fixture
def h(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    harness.copilot.cached_names = lambda: frozenset({"paul"})
    yield harness
    harness.close()


# ------------------------------------------------------------------ routes

def test_every_google_route_needs_the_pairing_key(h):
    for path, body in (("/api/google/status", None), ("/api/google/mail/log", None), ("/api/google/connect", {}),
                       ("/api/google/disconnect", {}), ("/api/google/mail/undo", {}),
                       ("/api/google/callback", {"state": "s"})):
        assert h.call(path, body, key=None)[0] == 401


def test_status_is_the_one_of_the_auth_module(h):
    fake_hub(h, connected=True)
    assert h.call("/api/google/status") == (200, {"connected": True, "client_set": True, "pending": False,
                                                  "scopes": ["gmail.modify"], "since": 5, "error": "",
                                                  "builtin": False})   # 1.49 : client intégré (absent ici)


def test_connect_checks_the_client_id_and_the_secret_then_gives_the_auth_url(h):
    hub = fake_hub(h)
    assert h.call("/api/google/connect", {"client_id": "pas-un-id", "client_secret": "s"}) == (400, {"error": "client_id invalide"})
    assert h.call("/api/google/connect", {"client_id": CLIENT_ID, "client_secret": "avec espace"})[0] == 400
    assert h.call("/api/google/connect", {"client_id": CLIENT_ID, "client_secret": "x" * 101})[0] == 400
    assert h.call("/api/google/connect", {"client_secret": "s"})[0] == 400
    assert hub.auth.begun == []
    status, body = h.call("/api/google/connect", {"client_id": CLIENT_ID, "client_secret": "GOCSPX-secret"})
    assert status == 200 and body["expires_s"] == 600 and body["auth_url"].startswith("https://accounts.google.com/")
    assert hub.auth.begun == [(CLIENT_ID, "GOCSPX-secret")]
    assert "GOCSPX-secret" not in json.dumps(body)


def test_connect_with_an_empty_secret_is_allowed_and_a_connected_account_is_a_409(h):
    hub = fake_hub(h)
    assert h.call("/api/google/connect", {"client_id": CLIENT_ID, "client_secret": ""})[0] == 200
    hub.auth.on = True
    assert h.call("/api/google/connect", {"client_id": CLIENT_ID, "client_secret": "s"}) == (409, {"error": "deja"})


def test_connect_failures_are_400_for_a_bad_client_and_502_otherwise(h):
    hub = fake_hub(h)
    hub.auth.fail = "bad_client"
    assert h.call("/api/google/connect", {"client_id": CLIENT_ID, "client_secret": "s"}) == (400, {"error": "client_id invalide"})
    hub.auth.fail = "network"
    assert h.call("/api/google/connect", {"client_id": CLIENT_ID, "client_secret": "s"}) == (502, {"error": "google"})


def test_disconnect_says_whether_the_revocation_worked(h):
    hub = fake_hub(h, connected=True)
    assert h.call("/api/google/disconnect", {}) == (200, {"ok": True, "revoked": True})
    hub.auth.revoked = False
    assert h.call("/api/google/disconnect", {}) == (200, {"ok": True, "revoked": False})


def test_the_mail_log_and_the_undo_go_to_the_gmail_module(h):
    mail = SimpleNamespace(sorted_log=lambda auth, limit: [{"id": "g00000001", "action": "pub_archive", "at": 5,
                                                              "undone": False}][:limit],
                           undo=lambda auth, entry: {"g00000001": 200, "g00000002": 404, "g00000003": 409,
                                                     "g00000004": 502}[entry])
    hub = fake_hub(h, connected=True, mail=mail)
    assert h.call("/api/google/mail/log") == (200, {"connected": True, "entries": [
        {"id": "g00000001", "action": "pub_archive", "at": 5, "undone": False}]})
    for bad in ("limit=0", "limit=101", "limit=x"):
        assert h.call("/api/google/mail/log?" + bad)[0] == 400
    hub.auth.on = False
    assert h.call("/api/google/mail/log") == (200, {"connected": False, "entries": []})
    assert h.call("/api/google/mail/undo", {"id": "g00000001"}) == (200, {"ok": True})
    assert h.call("/api/google/mail/undo", {"id": "g00000002"})[0] == 404
    assert h.call("/api/google/mail/undo", {"id": "g00000003"})[0] == 409
    assert h.call("/api/google/mail/undo", {"id": "g00000004"}) == (502, {"error": "google"})
    assert h.call("/api/google/mail/undo", {"id": 5})[0] == 400


def test_the_real_modules_answer_not_connected_without_any_network(h):
    status, body = h.call("/api/google/status")
    assert status == 200 and body["connected"] is False and body["pending"] is False
    assert h.call("/api/google/connect", {"client_id": "pas-un-id", "client_secret": ""})[0] in (400, 503)
    assert h.call("/api/google/mail/log")[1] == {"connected": False, "entries": []}


# ------------------------------------------------------------------ modules absents : le serveur démarre quand même

def test_a_missing_module_never_stops_the_server_and_every_route_says_unavailable(monkeypatch, tmp_path, caplog):
    caplog.set_level(logging.WARNING, logger="clovis.google")
    monkeypatch.setattr(google_wiring, "_load", lambda name: None)
    harness = nh.start(monkeypatch, tmp_path)
    try:
        hub = server.ClovisHandler.google
        assert not hub.available and not hub.connected()
        assert harness.call("/api/google/status")[1]["connected"] is False
        assert harness.call("/api/google/connect", {"client_id": CLIENT_ID, "client_secret": "s"}) == (
            503, {"error": "google indisponible"})
        assert harness.call("/api/google/disconnect", {}) == (503, {"error": "google indisponible"})
        assert harness.call("/api/google/mail/undo", {"id": "g1"}) == (503, {"error": "google indisponible"})
        assert harness.call("/api/google/callback", {"state": "s"}) == (503, {"error": "google indisponible"})
        assert harness.call("/api/google/mail/log")[1] == {"connected": False, "entries": []}
        hub.request_sync()                                        # rien ne part
        assert harness.copilot.google_connected() is False
    finally:
        harness.close()


def test_a_module_that_fails_to_import_is_a_warning_not_a_crash(caplog):
    caplog.set_level(logging.WARNING, logger="clovis.google")
    assert google_wiring._load("module_qui_n_existe_pas") is None
    assert "module module_qui_n_existe_pas indisponible (ModuleNotFoundError)" in caplog.text


# ------------------------------------------------------------------ la notification Gmail déclenche le tri

def gmail_push(title="Boutique", key="0|com.google.android.gm|1||10"):
    now = int(time.time() * 1000)
    return {"event": "posted", "key": key, "package": GM, "tag": "", "posted_at": now, "title": title,
            "text": "Nouveau message", "conversation": "", "group": False,
            "messages": [{"sender": title, "text": "Nouveau message", "time": now, "self": False}]}


def test_a_gmail_notification_with_a_connected_account_starts_the_sort_and_makes_no_dossier(h):
    called = []
    h.copilot.gmail_trigger = lambda: called.append(1)
    h.copilot.google_connected = lambda: True
    h.copilot.queue_push(gmail_push("Paul"))
    h.copilot.process_pushes()
    assert called == [1] and not h.copilot._briefings
    assert h.copilot.tally.snapshot()[2] == 0                    # aucun appel au modèle


def test_an_ignored_gmail_never_starts_anything(h):
    called = []
    h.copilot.gmail_trigger = lambda: called.append(1)
    h.copilot.google_connected = lambda: True
    h.call("/api/config", {"notif_levels": {GM: "ignore"}})
    h.copilot.queue_push(gmail_push("Paul"))
    h.copilot.process_pushes()
    assert called == [] and [e["reason"] for e in server.ClovisHandler.ledger.entries()] == ["niveau_ignore"]


def test_without_a_google_account_an_unknown_sender_is_filed_by_the_old_rule(h):
    h.copilot.queue_push(gmail_push("Boutique"))
    h.copilot.process_pushes()
    assert not h.copilot._briefings and [e["reason"] for e in server.ClovisHandler.ledger.entries()] == ["hors_carnet"]


def item(identifier="m1", sender="Paul <paul@exemple.be>", subject="Dîner samedi", snippet="On se voit ?", category="perso"):
    return SimpleNamespace(id=identifier, thread_id="t", sender=sender, subject=subject, snippet=snippet, category=category)


def sync_with(h, personal=(), notices=(), error="", level="inform"):
    mail = SimpleNamespace(sync=lambda auth, known, doubt: SimpleNamespace(
        personal=tuple(personal), notices=tuple(notices), ads=0, to_model=0, error=error))
    hub = fake_hub(h, connected=True, mail=mail)
    h.call("/api/config", {"notif_levels": {GM: level}})
    hub._sync_once()
    return hub


def test_a_personal_mail_becomes_a_copilot_dossier_like_a_message(h):
    sync_with(h, personal=[item()])
    (briefing,) = h.copilot._briefings.values()
    assert briefing.kind == "message" and briefing.package == GM and briefing.sender == "Paul"
    assert briefing.state is State.COLLECTING and briefing.texts == ("Dîner samedi : On se voit ?",)


def test_a_notification_mail_is_filed_at_inform_and_silent_and_announced_at_important(h):
    sync_with(h, notices=[item("m2", subject="Votre colis est parti", category="notif")], level="inform")
    sync_with(h, notices=[item("m3", subject="Nouvelle connexion", category="notif")], level="silent")
    entries = {e["reason"]: e for e in server.ClovisHandler.ledger.entries()}
    assert set(entries) == {"", "niveau_silent"} and all(e["state"] == "rangee" for e in entries.values())
    assert not h.copilot._briefings
    sync_with(h, notices=[item("m4", subject="Facture à payer", category="notif")], level="important")
    (notice,) = h.copilot._briefings.values()
    assert notice.kind == "notice" and notice.analysis.summary == "Notification de Gmail : Facture à payer."
    assert server.ClovisHandler.ledger.by_briefing(notice.id)["level"] == "important"


def test_a_sync_error_changes_nothing(h):
    sync_with(h, personal=[item()], error="network")
    assert not h.copilot._briefings and server.ClovisHandler.ledger.entries() == []


def test_a_sensitive_mail_is_never_spoken_nor_made_a_dossier(h):
    sync_with(h, personal=[item(subject="Votre code de vérification", snippet="Le code est 483920")],
              notices=[item("m5", subject="Code de vérification 123456", category="notif")], level="important")
    assert not h.copilot._briefings


def test_only_one_sync_runs_at_a_time_and_a_request_made_meanwhile_runs_again(h):
    started, release, runs = threading.Event(), threading.Event(), []

    def slow_sync(auth, known, doubt):
        runs.append(1)
        started.set()
        release.wait(5)
        return SimpleNamespace(personal=(), notices=(), ads=0, to_model=0, error="")

    hub = fake_hub(h, connected=True, mail=SimpleNamespace(sync=slow_sync))
    hub.request_sync()
    assert started.wait(3)
    hub.request_sync()
    hub.request_sync()
    release.set()
    deadline = time.monotonic() + 3
    while time.monotonic() < deadline and hub._running:
        time.sleep(0.02)
    assert runs == [1, 1] and not hub._running


def test_a_sync_that_raises_does_not_leave_the_hub_stuck(h, caplog):
    caplog.set_level(logging.ERROR, logger="clovis.google")

    def boom(auth, known, doubt):
        raise RuntimeError("réseau")

    hub = fake_hub(h, connected=True, mail=SimpleNamespace(sync=boom))
    hub.request_sync()
    deadline = time.monotonic() + 3
    while time.monotonic() < deadline and hub._running:
        time.sleep(0.02)
    assert not hub._running and "gmail : passage en échec (RuntimeError)" in caplog.text


def test_a_display_name_alone_never_makes_a_known_sender(h):
    hub = fake_hub(h, connected=True)
    # le nom affiché est libre : « Paul » au carnet ne suffit pas, le mail va au doute
    assert not hub._known_sender("Paul <paul@exemple.be>") and not hub._known_sender('"Maman" <phish@evil.example>')
    assert not hub._known_sender("Boutique <promo@x.be>")


def test_a_known_sender_is_an_address_of_the_book(h):
    hub = fake_hub(h, connected=True)
    hub._addresses = lambda: frozenset({"paul@exemple.be"})
    assert hub._known_sender("Paul <Paul@Exemple.be>") and hub._known_sender("paul@exemple.be")
    assert not hub._known_sender('"Paul" <phish@evil.example>')


# ------------------------------------------------------------------ le doute envoyé au modèle : bornes strictes

def test_the_doubt_sends_bounded_fields_only_and_falls_back_to_notification(h, monkeypatch):
    hub = fake_hub(h)
    sent = []

    def chat(config, messages, max_tokens=0):
        sent.append(messages)
        return json.dumps({"category": "pub"})

    monkeypatch.setattr(llm, "chat_json_config", chat)
    monkeypatch.setattr(llm, "has_key", lambda config: True)
    long = item(sender="S" * 500, subject="O" * 500, snippet="E" * 900)
    assert hub.classify_doubt(long) == "pub"
    user = sent[0][1]["content"]
    assert user.count("S") <= 120 + 1 and user.count("O") <= 200 + 1 and user.count("E") <= 300 + 2
    assert re.search(r"<<<MAIL-[0-9a-f]{8}>>>", user) and "thread" not in user
    monkeypatch.setattr(llm, "chat_json_config", lambda *a, **k: "n'importe quoi")
    assert hub.classify_doubt(item()) == "notif"

    def broken(*a, **k):
        raise llm.LLMError("x")

    monkeypatch.setattr(llm, "chat_json_config", broken)
    assert hub.classify_doubt(item()) == "notif"
    monkeypatch.setattr(llm, "has_key", lambda config: False)
    assert hub.classify_doubt(item()) == "notif"


def test_the_agenda_port_used_by_the_listening_desk_reaches_the_calendar_module(h):
    hub = fake_hub(h, connected=True)
    seen = []
    hub._cal_mod = SimpleNamespace(create_event=lambda auth, title, start, end=None, minutes=60: seen.append(
        ("create", title, start, end, minutes)) or {"id": "ev"}, delete_event=lambda auth, event_id: seen.append(
        ("delete", event_id)) or True, list_events=lambda auth, start, days=1, limit=20: [])
    assert hub.create("Dentiste", "2026-12-02T14:30", 45) == {"id": "ev"} and hub.delete("ev") is True
    assert hub.create_event_until("Fin", "2026-12-02T10:00", "2026-12-02T11:00") == {"id": "ev"}
    assert seen == [("create", "Dentiste", "2026-12-02T14:30", None, 45), ("delete", "ev"),
                    ("create", "Fin", "2026-12-02T10:00", "2026-12-02T11:00", 60)]
