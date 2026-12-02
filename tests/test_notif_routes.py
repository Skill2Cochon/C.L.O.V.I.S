"""1.48 L2 : registre en route, outil `notifications`, accusé dit au serveur, écoute de suite imposée, carte « En attente »."""
import pytest

from clovis import agent_notifs, agent_tools, notif_ledger, server
from clovis.agent_briefing import ActiveBriefing
from tests import notif_harness as nh


@pytest.fixture
def h(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    yield harness
    harness.close()


def fill(ledger):
    a = ledger.note("a", "com.whatsapp", "inform", notif_ledger.NEW)
    b = ledger.note("b", "com.microsoft.office.outlook", "silent", notif_ledger.SORTED, "niveau_silent")
    c = ledger.note("c", "com.whatsapp", "important", notif_ledger.NEW)
    ledger.mark_said(c)
    return a, b, c


# ------------------------------------------------------------------ route

def test_the_ledger_route_needs_the_key_and_gives_counts_and_entries(h):
    assert h.call("/api/notifications/ledger", key=None)[0] == 401
    a, b, c = fill(server.ClovisHandler.ledger)
    status, body = h.call("/api/notifications/ledger")
    assert status == 200 and body["counts"] == {"nouvelle": 1, "dite": 1, "accusee": 0, "rangee": 1, "expiree": 0}
    assert [e["id"] for e in body["entries"]] == [c, b, a]          # la plus récente d'abord
    row = body["entries"][1]
    assert set(row) == {"id", "package", "label", "level", "state", "at", "reminders", "reason"}
    assert row["package"] == "com.microsoft.office.outlook" and row["label"] == "Outlook" and row["reason"] == "niveau_silent"
    assert body["entries"][0]["label"] == "WhatsApp"


def test_the_ledger_route_filters_by_state_and_limits(h):
    fill(server.ClovisHandler.ledger)
    status, body = h.call("/api/notifications/ledger?state=rangee&limit=1")
    assert status == 200 and [e["state"] for e in body["entries"]] == ["rangee"]
    assert len(h.call("/api/notifications/ledger?limit=2")[1]["entries"]) == 2


@pytest.mark.parametrize("query", ["state=vue", "limit=0", "limit=201", "limit=abc", "state=&limit=-1"])
def test_the_ledger_route_refuses_bad_parameters(h, query):
    assert h.call("/api/notifications/ledger?" + query) == (400, {"error": "paramètres invalides"})


def test_the_ledger_never_carries_a_text(h):
    fill(server.ClovisHandler.ledger)
    text = open(server.CONFIG_DIR / notif_ledger.FILE_NAME, encoding="utf-8").read() + str(h.call(
        "/api/notifications/ledger")[1])
    for forbidden in ("titre", "texte", "sender", "expéditeur"):
        assert forbidden not in text


# ------------------------------------------------------------------ outil

def run_tool(h, args):
    return agent_tools.dispatch(h.agent, "notifications", args, "")


def test_the_tool_is_offered_with_the_copilot_on_and_a_ledger_only(h):
    assert [t["function"]["name"] for t in agent_notifs.tools(h.agent)] == ["notifications"]
    h.call("/api/config", {"copilot": "off"})
    assert agent_notifs.tools(h.agent) == []
    h.call("/api/config", {"copilot": "on"})
    h.agent._ledger = None
    assert agent_notifs.tools(h.agent) == []


def test_list_gives_counts_by_state_and_by_app_and_detail_gives_the_entries(h):
    fill(server.ClovisHandler.ledger)
    summary = run_tool(h, {"action": "list"})
    assert summary.splitlines()[0] == "Registre : 1 nouvelle, 1 dite, 1 rangee"
    assert "- WhatsApp : 1 nouvelle, 1 dite" in summary and "- Outlook : 1 rangee" in summary
    detail = run_tool(h, {"action": "detail", "state": "rangee"})
    assert detail.startswith("- Outlook | silent | rangee | il y a ") and detail.count("\n") == 0
    assert run_tool(h, {"action": "detail", "state": "expiree"}) == "Aucune entrée."
    assert run_tool(h, {"action": "detail"}).count("\n") == 2


def test_the_tool_refuses_an_unknown_action_or_state(h):
    assert run_tool(h, {"action": "supprimer"}).startswith("Erreur")
    assert run_tool(h, {"action": "detail", "state": "vue"}).startswith("Erreur")


def test_the_tool_is_not_a_budgeted_action_and_does_not_mark_a_content_read(h):
    from clovis import policy
    assert "notifications" in policy.UNBUDGETED_TOOLS
    h.agent._read_data = False
    call = {"id": "c1", "function": {"name": "notifications", "arguments": '{"action": "list"}'}}
    from clovis import agent_loop
    agent_loop.record(h.agent, call, "Aucune notification dans le registre.")
    assert h.agent._read_data is False


# ------------------------------------------------------------------ accusé dit au serveur

def test_a_spoken_ack_closes_the_important_entry_and_answers_noted(h, monkeypatch):
    submitted = []
    monkeypatch.setattr(h.agent, "submit", lambda *a, **k: submitted.append(a))
    ledger = server.ClovisHandler.ledger
    _, _, important = fill(ledger)
    status, body = h.call("/api/chat", {"text": "Merci."})
    assert (status, body) == (202, {"ok": True, "ack": True}) and submitted == []
    assert ledger.get(important)["state"] == "accusee"
    events = [(e["type"], e["data"].get("text")) for e in h.bus.since(0, 0)]
    assert ("user", "Merci.") in events and ("reply", "Noté.") in events


def test_the_same_word_without_an_entry_to_acknowledge_goes_the_normal_way(h, monkeypatch):
    submitted = []
    monkeypatch.setattr(h.agent, "submit", lambda *a, **k: submitted.append(a))
    assert h.call("/api/chat", {"text": "merci"}) == (202, {"ok": True})
    assert len(submitted) == 1


def test_an_ack_after_120_seconds_is_not_one(h, monkeypatch):
    submitted = []
    monkeypatch.setattr(h.agent, "submit", lambda *a, **k: submitted.append(a))
    ledger = server.ClovisHandler.ledger
    ident = ledger.note("z", "com.whatsapp", "important")
    ledger.mark_said(ident)
    ledger._clock = lambda: __import__("time").time() + 121
    assert h.call("/api/chat", {"text": "merci"}) == (202, {"ok": True}) and len(submitted) == 1
    assert ledger.get(ident)["state"] == "dite"


def test_ack_is_tested_after_the_verdict_and_before_parle(h, monkeypatch):
    submitted = []
    monkeypatch.setattr(h.agent, "submit", lambda *a, **k: submitted.append(a))
    fill(server.ClovisHandler.ledger)
    assert h.call("/api/chat", {"text": "parle"}) == (202, {"ok": True, "delivered": False, "nothing": True})
    assert submitted == []


# ------------------------------------------------------------------ écoute de suite et carte « En attente »

def active(expects):
    return ActiveBriefing(briefing_id="b1", kind="notice", package="com.microsoft.office.outlook", app_label="Outlook",
                          sender="Facture", number="", proposals=(), data_block="", locked=False, delivered_at=1.0,
                          turn_id=0, expects=expects)


@pytest.mark.parametrize("expects,follow,expected", [(True, "never", True), (False, "always", False),
                                                     (None, "always", True), (None, "never", False)])
def test_an_important_dossier_listens_after_the_reading_and_a_notice_does_not(h, expects, follow, expected):
    h.call("/api/config", {"follow_up_mode": follow})
    since = h.bus.last_id
    assert h.agent.deliver_briefing(active(expects), "Notification de Outlook : Facture.")
    replies = [e["data"] for e in h.bus.since(since, 0) if e["type"] == "reply"]
    assert replies == [{"text": "Notification de Outlook : Facture.", "expects_answer": expected}]


def test_events_carry_the_number_of_dossiers_waiting(h):
    assert h.call("/api/events?wait=0")[1]["copilot_ready"] == 0
    from clovis.copilot import Briefing, State
    from clovis.copilot_analysis import Analysis
    now = h.copilot._clock()
    h.copilot._briefings["b1"] = Briefing(
        id="b1", kind="message", conv_key="c", notif_keys=frozenset(), package="com.whatsapp", sender="Paul", digits="",
        number="", missing=0, withheld=False, texts=("x",), missed=0, first_at=now, last_at=now, call_at=0.0,
        state=State.READY, dirty=False, analysis=Analysis(False, "autre", "normal", "r", (), "llm"), rev=1,
        final_at=0.0, ready_at=now)
    assert h.call("/api/events?wait=0")[1]["copilot_ready"] == 1
