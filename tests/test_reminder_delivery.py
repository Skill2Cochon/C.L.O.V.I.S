"""Lot S1, partie B : dire un rappel. Horloge simulée, vrai serveur HTTP sur 127.0.0.1 (port libre), faux modèle.

Deux chemins, un seul « dit » : la liste du copilote (`/api/copilot/pending`, type `message`, puis `/api/copilot/deliver`)
et le filet par le code (le premier tour après l'échéance commence par le rappel). Textes et noms inventés."""
import json
import threading

import pytest

from jarvis import agent as agent_module
from jarvis import attachments, journal, notes, phone, reminders, server
from jarvis.copilot import Copilot
from tests.test_budget import T0, Clock, ListPhone, scripted
from tests.test_copilot import deliver_body, request
from tests.test_notes import notes_call

TEXT = "appeler le garage"
DUE = T0 + 600          # 10 h 10
LATER = DUE + 1


@pytest.fixture
def box(monkeypatch, tmp_path):
    """(clé, agent, copilote, magasin, horloge, événements, journal) : le serveur est le vrai, le modèle est simulé."""
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(phone, "contacts", lambda: [])
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    server.save_config({**server.load_config(), "deepseek_key": "k", "portal_token": "t"})
    ListPhone(monkeypatch)
    bus, clock, events = server.EventBus(), Clock(), []

    def emit(kind, data):
        events.append((kind, data))
        bus.emit(kind, data)

    j = journal.Journal(tmp_path / "journal", server.load_config, clock)
    store = reminders.Reminders(tmp_path / reminders.FILE_NAME, server.load_config, clock)
    notes_store = notes.NotesStore(tmp_path / notes.FILE_NAME, server.load_config, clock)
    agent = agent_module.Agent(server.load_config, emit, clock, journal_obj=j, notes_store=notes_store)
    agent._reminders = store
    cop = Copilot(server.load_config, bus.emit, tmp_path / "copilot.json", clock)
    server.JarvisHandler.bus, server.JarvisHandler.agent = bus, agent
    server.JarvisHandler.copilot, server.JarvisHandler.reminder_store = cop, store
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.JarvisHandler)   # port libre au hasard
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"], agent, cop, store, clock, events, j
    httpd.shutdown()
    httpd.server_close()
    server.JarvisHandler.copilot = None
    server.JarvisHandler.reminder_store = None


def pending(key):
    status, raw = request("/api/copilot/pending?since=0&wait=0", key)
    assert status == 200
    return json.loads(raw)


def spoken(events):
    return [data["text"] for kind, data in events if kind == "reply"]


def due_reminder(store, clock, due=DUE):
    entry, _ = store.add(due, TEXT)
    clock.now = due + 1
    return entry["id"]


def plain_turn(monkeypatch, agent, request_text="quelle heure est-il"):
    scripted(monkeypatch, [{"role": "assistant", "content": "Il est dix heures."}], [])
    agent.handle(request_text)


def test_due_reminder_wakes_the_poll_and_is_listed_as_a_message(box):
    key, agent, cop, store, clock, events, _ = box
    entry, _ = store.add(DUE, TEXT)
    watcher = server.NotificationWatcher(server.EventBus(), cop, store)
    bumps = []
    cop.bump = lambda: bumps.append(1)
    clock.now = DUE - 5
    watcher._wake_for_reminders()
    assert bumps == [] and pending(key)["ready"] == []
    clock.now = LATER
    watcher._wake_for_reminders()
    watcher._wake_for_reminders()
    assert bumps == [1]   # une seule fois par rappel
    body = pending(key)
    assert [(r["id"], r["kind"]) for r in body["ready"]] == [(entry["id"], "message")]
    assert set(body["ready"][0]) == {"id", "kind", "rev", "age_s"} and body["ready"][0]["age_s"] == 1
    assert TEXT not in json.dumps(body) and server.BRIEFING_ID.fullmatch(entry["id"])


def test_bump_really_wakes_the_long_poll(box):
    key, agent, cop, store, clock, events, _ = box
    before = pending(key)["rev"]
    cop.bump()
    assert pending(key)["rev"] > before


def test_deliver_says_the_reminder_once(box):
    key, agent, cop, store, clock, events, j = box
    rid = due_reminder(store, clock)
    status, raw = request("/api/copilot/deliver", key, deliver_body(rid))
    assert status == 202 and json.loads(raw) == {"ok": True}
    assert spoken(events) == ["Monsieur, votre rappel de 10 h 10 : appeler le garage"]
    assert store.get(rid)["state"] == "dit"
    assert request("/api/copilot/deliver", key, deliver_body(rid))[0] == 404
    assert pending(key)["ready"] == []


def test_busy_agent_gives_409_and_the_reminder_stays_ready(box):
    key, agent, cop, store, clock, events, _ = box
    rid = due_reminder(store, clock)
    agent._busy.acquire()
    try:
        status, raw = request("/api/copilot/deliver", key, deliver_body(rid))
    finally:
        agent._busy.release()
    assert status == 409 and spoken(events) == [] and store.get(rid)["state"] == "pret"
    assert [r["id"] for r in pending(key)["ready"]] == [rid]
    assert request("/api/copilot/deliver", key, deliver_body(rid))[0] == 202


def test_unknown_or_not_yet_due_reminder_gives_404(box):
    key, agent, cop, store, clock, events, _ = box
    entry, _ = store.add(DUE, TEXT)
    assert request("/api/copilot/deliver", key, deliver_body(entry["id"]))[0] == 404   # pas encore prêt
    assert request("/api/copilot/deliver", key, deliver_body("b800000000"))[0] == 404


def test_copilot_off_lists_nothing_and_the_next_turn_says_it_first(box, monkeypatch):
    key, agent, cop, store, clock, events, j = box
    server.save_config({**server.load_config(), "copilot": "off"})
    rid = due_reminder(store, clock)
    assert pending(key)["ready"] == [] and pending(key)["enabled"] is False
    assert request("/api/copilot/deliver", key, deliver_body(rid))[0] == 403
    plain_turn(monkeypatch, agent)
    assert spoken(events)[-1] == "Rappel de 10 h 10 : appeler le garage. Il est dix heures."
    assert store.get(rid)["state"] == "dit"
    plain_turn(monkeypatch, agent, "et maintenant")
    assert spoken(events)[-1] == "Il est dix heures."   # dit une seule fois


def test_said_once_in_total_whichever_path(box, monkeypatch):
    key, agent, cop, store, clock, events, _ = box
    rid = due_reminder(store, clock)
    assert request("/api/copilot/deliver", key, deliver_body(rid))[0] == 202
    plain_turn(monkeypatch, agent)
    assert spoken(events) == ["Monsieur, votre rappel de 10 h 10 : appeler le garage", "Il est dix heures."]
    # l'autre ordre : le filet d'abord, puis l'app demande la livraison
    rid2 = due_reminder(store, clock, due=clock.now + 600)
    plain_turn(monkeypatch, agent, "encore")
    assert spoken(events)[-1].startswith("Rappel de ")
    assert request("/api/copilot/deliver", key, deliver_body(rid2))[0] == 404
    assert pending(key)["ready"] == []


def test_reminder_expires_after_24_hours(box, monkeypatch):
    key, agent, cop, store, clock, events, _ = box
    rid = due_reminder(store, clock)
    clock.now = DUE + 25 * 3600
    assert pending(key)["ready"] == [] and request("/api/copilot/deliver", key, deliver_body(rid))[0] == 404
    plain_turn(monkeypatch, agent)
    assert spoken(events) == ["Il est dix heures."] and store.get(rid)["state"] == "perime"


def test_disk_never_holds_the_reminder_text(box, monkeypatch, tmp_path):
    key, agent, cop, store, clock, events, j = box
    rid = due_reminder(store, clock)
    request("/api/copilot/deliver", key, deliver_body(rid))
    due_reminder(store, clock, due=clock.now + 600)
    plain_turn(monkeypatch, agent)
    path = j.file_for(T0)
    text = path.read_text(encoding="utf-8") if path.exists() else ""
    assert "garage" not in text and "[rappel dit," in text
    rows = [json.loads(line) for line in text.splitlines()]
    kinds = [(r["event"], r["status"]) for r in rows if r["kind"] == "rappel"]
    assert kinds == [("dit_copilote", "ok"), ("dit_filet", "ok")]
    assert all(set(r) <= {"t", "kind", "topic", "src", "turn", "event", "status", "rappel_id", "gap_s"}
               for r in rows if r["kind"] == "rappel")


def test_in_ten_minutes_it_rings_end_to_end(box, monkeypatch):
    """« Dans 10 min, il sonne » : demande dictée, rappel créé par le modèle, horloge avancée, sondage, livraison."""
    key, agent, cop, store, clock, events, _ = box
    request_text = "rappelle-moi dans 10 minutes que le four sonne"
    scripted(monkeypatch, [notes_call(action="remind", text="le four sonne"),
                           {"role": "assistant", "content": "C'est prévu."}], [])
    agent.handle(request_text)
    row = store.all()[0]
    assert row["due"] == T0 + 600 and row["state"] == "attente"
    watcher = server.NotificationWatcher(server.EventBus(), cop, store)
    clock.now = T0 + 599
    watcher._wake_for_reminders()
    assert pending(key)["ready"] == []
    clock.now = T0 + 601
    watcher._wake_for_reminders()
    assert [r["id"] for r in pending(key)["ready"]] == [row["id"]]
    assert request("/api/copilot/deliver", key, deliver_body(row["id"]))[0] == 202
    assert spoken(events)[-1] == "Monsieur, votre rappel de 10 h 10 : le four sonne"
