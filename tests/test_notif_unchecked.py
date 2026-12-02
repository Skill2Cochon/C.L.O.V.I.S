"""1.69 L3 : une application décochée (niveau `ignore`) = silence complet. Ni « lis mes notifications », ni une poussée de
l'app, ni la synchro Gmail ne laissent son contenu atteindre le fil, la voix, le modèle ou le topo (le sondage : voir
`test_notif_watch.py`)."""
import logging
import time
from types import SimpleNamespace

import pytest

from clovis import agent_drive, agent_tools, copilot_analysis, llm, notif_ledger, phone, power, server
from clovis.copilot import Copilot

OUTLOOK, TEAMS, GMAIL, WA = "com.microsoft.office.outlook", "com.microsoft.teams", "com.google.android.gm", "com.whatsapp"
T0 = time.mktime(time.strptime("2026-11-30 12:00:00", "%Y-%m-%d %H:%M:%S"))


def notice(package, title="Titre-secret", text="Texte-secret"):
    return {"packageName": package, "title": title, "content": text, "id": 1}


def agent_with(config):
    return SimpleNamespace(_get_config=lambda: config, _third_party=False)


@pytest.fixture(autouse=True)
def no_drive_turn(monkeypatch):
    monkeypatch.setattr(agent_drive, "marked", lambda agent: False)


def list_notifications(monkeypatch, config, items):
    monkeypatch.setattr(phone, "notifications", lambda: items)
    agent = agent_with(config)
    return agent_tools.dispatch(agent, "list_notifications", {}, "jeton"), agent


def test_list_notifications_leaves_out_unchecked_apps(monkeypatch):
    config = {"notif_levels": {WA: "inform", GMAIL: "silent"}}
    text, agent = list_notifications(monkeypatch, config, [notice(OUTLOOK, "Facture"), notice(WA, "Paul", "salut"),
                                                           notice(TEAMS, "Réunion"), notice(GMAIL, "Mail")])
    assert "Facture" not in text and "Réunion" not in text and OUTLOOK not in text and TEAMS not in text
    # 1.76 : bloc NOTIFS (en-tête et deux bornes) ; deux notifications = deux lignes « - … », rien d'autre
    assert "Paul" in text and "Mail" in text
    assert [line for line in text.splitlines() if line.startswith("- ")] == [
        "- %s | Paul | salut" % WA, "- %s | Mail | Texte-secret" % GMAIL]
    assert len(text.splitlines()) == 2 + 3
    assert agent._third_party is True


def test_list_notifications_with_only_unchecked_apps_says_nothing_is_waiting_and_marks_nothing(monkeypatch):
    text, agent = list_notifications(monkeypatch, {"notif_levels": {WA: "inform"}}, [notice(OUTLOOK), notice(TEAMS)])
    assert text == "Aucune notification en attente." and agent._third_party is False


def test_list_notifications_follows_a_recheck_of_outlook(monkeypatch):
    text, _ = list_notifications(monkeypatch, {"notif_levels": {OUTLOOK: "inform"}}, [notice(OUTLOOK, "Facture")])
    assert "Facture" in text


def test_list_notifications_logs_no_content(monkeypatch, caplog):
    caplog.set_level(logging.DEBUG)
    list_notifications(monkeypatch, {"notif_levels": {WA: "inform"}}, [notice(OUTLOOK, "Titre-secret", "Texte-secret")])
    assert "secret" not in caplog.text.lower()


# ------------------------------------------------------------------ poussée de l'app et Gmail

def push(package, key="k1"):
    when = int(T0 * 1000)
    return {"event": "posted", "key": key, "package": package, "tag": "t1", "posted_at": when, "title": "Titre-secret",
            "text": "Texte-secret", "conversation": "", "group": False,
            "messages": [{"sender": "Titre-secret", "text": "Texte-secret", "time": when, "self": False}]}


@pytest.fixture
def cop(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(llm, "chat_json_config", lambda *a, **k: calls.append("chat") or "{}")
    monkeypatch.setattr(llm, "chat_json", lambda *a, **k: calls.append("chat") or "{}")
    monkeypatch.setattr(copilot_analysis, "analyze", lambda *a, **k: calls.append("analyze"))
    monkeypatch.setattr(phone, "contacts", lambda: [])
    config = {"notif_levels": {WA: "inform"}}   # Outlook, Teams, Gmail décochés
    monkeypatch.setattr(server, "load_config", lambda: config)
    cop = Copilot(lambda: config, lambda kind, data: cop.events.append((kind, data)), tmp_path / "copilot.json",
                  lambda: T0, launcher=lambda job: job())
    cop.events, cop.model_calls = [], calls
    cop.ledger = notif_ledger.Ledger(tmp_path / "notif_ledger.json", lambda: T0)
    cop.power = power.PowerState()
    cop.cached_names = lambda: frozenset()
    return cop


@pytest.mark.parametrize("package", [OUTLOOK, TEAMS, "com.exemple.jeu"])
def test_a_push_from_an_unchecked_app_makes_no_briefing_no_event_and_no_model_call(cop, package):
    cop.queue_push(push(package))
    cop.process_pushes()
    assert not cop._briefings and cop.events == [] and cop.model_calls == []
    assert [e["reason"] for e in cop.ledger.entries()] == ["niveau_ignore"]   # registre sans contenu


def test_an_unchecked_gmail_never_asks_for_a_sync(cop):
    asked = []
    cop.google_connected = lambda: True
    cop.gmail_trigger = lambda: asked.append(1)
    cop.queue_push(push(GMAIL))
    cop.process_pushes()
    assert asked == [] and cop.model_calls == []


def test_a_checked_gmail_does_ask_for_a_sync(cop):
    asked = []
    cop._get_config()["notif_levels"][GMAIL] = "inform"
    cop.google_connected = lambda: True
    cop.gmail_trigger = lambda: asked.append(1)
    cop.queue_push(push(GMAIL))
    cop.process_pushes()
    assert asked == [1]


# ------------------------------------------------------------------ constat 3 : le registre suit un dossier annulé (décoché)

def test_unchecking_an_app_after_a_briefing_was_made_retires_its_registry_entry_silently(cop):
    cop.queue_push(push(WA))
    cop.process_pushes()
    assert [e["state"] for e in cop.ledger.entries()] == [notif_ledger.NEW]
    before = len(cop.events)
    cop._get_config()["notif_levels"] = {}                         # WhatsApp décoché
    assert cop.drop_packages({WA}) == 1
    assert [e["state"] for e in cop.ledger.entries()] == [notif_ledger.SORTED]
    assert cop.ledger.counts()[notif_ledger.NEW] == 0 and len(cop.events) == before


def test_the_unchecked_sweep_of_pending_retires_the_registry_entry_too(cop):
    cop.queue_push(push(WA))
    cop.process_pushes()
    cop._get_config()["notif_levels"] = {}
    cop.pending(-1, 0.0)
    assert [e["state"] for e in cop.ledger.entries()] == [notif_ledger.SORTED]
