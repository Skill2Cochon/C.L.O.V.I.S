"""Budget d'actions estimé par Jarvis (mode auto) : outil `estimate_actions`, règle d'octroi, points d'étape, tranches.
Le serveur accorde, borne et surveille ; le mode fixe, le plafond, l'anti-boucle et STOP restent ceux de la 1.28."""
import json
import logging

import pytest

from jarvis import agent as agent_module
from jarvis import agent_budget, journal, llm, phone, policy
from tests.test_budget import (ListPhone, SeesawPhone, T0, _valid, budget_lines, make_agent, replies, scripted,
                               swipes, tool_call)

AB = agent_budget
STANDARD = "parcours la page"
DONE = {"role": "assistant", "content": "Fini."}


def budget_rows(j):
    path = j.file_for(T0)
    lines = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()] if path.exists() else []
    return [line for line in lines if line["kind"] == "budget"]


def gesture_rows(j, tool):
    path = j.file_for(T0)
    lines = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]
    return [line for line in lines if line["kind"] == "geste" and line.get("tool") == tool]


def grouped(actions, call_id="e1", direction="up", swipe_id="s0"):
    """Un message assistant à deux appels : l'estimation en premier, puis un geste."""
    return {"role": "assistant", "content": None, "tool_calls": [
        {"id": call_id, "type": "function",
         "function": {"name": policy.ESTIMATE_TOOL, "arguments": json.dumps({"actions": actions})}},
        {"id": swipe_id, "type": "function",
         "function": {"name": "swipe", "arguments": json.dumps({"direction": direction})}}]}


def estimate_call(actions, call_id="e1"):
    return tool_call(policy.ESTIMATE_TOOL, call_id, actions=actions)


def capture_tools(monkeypatch, replies_list):
    """Comme `scripted`, mais garde aussi les outils et le message système reçus à chaque appel."""
    queue, seen = list(replies_list), []

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        seen.append((messages, tools))
        return queue.pop(0) if queue else {"role": "assistant", "content": "Terminé."}

    monkeypatch.setattr(llm, "chat", fake_chat)
    return seen


def test_standard_request_is_standard():
    assert policy.budget_class(STANDARD) == ("standard", 25)
    assert policy.budget_class("ouvre l'appli") == ("simple", 12)


# ---------------------------------------------------------------- 1 à 6 : règles pures

@pytest.mark.parametrize("value,expected", [(30, 30), (30.0, 30), ("30", 30), ("0030", 30), (1, 1), (1000, 1000)])
def test_parse_estimate_accepts_whole_numbers(value, expected):
    assert AB.parse_estimate(value) == expected


@pytest.mark.parametrize("value", [0, -1, 12.5, "30 actions", " 30", "", "12345", True, False, None, [3], {"a": 1},
                                   1001, float("nan"), float("inf")])
def test_parse_estimate_rejects_everything_else(value):
    assert AB.parse_estimate(value) is None


def test_margin():
    assert [AB.margin(n) for n in (1, 8, 30, 150)] == [2, 2, 8, 38]


def test_decide_cases():
    d = AB.decide(30, 0, 25, 25, 150, 0, 0, 0, False)
    assert (d.reason, d.asked, d.limit, d.planned, d.next_check) == ("estime", 30, 38, 38, 25)
    d = AB.decide(3, 0, 12, 12, 150, 0, 0, 0, False)
    assert (d.reason, d.limit, d.planned, d.next_check) == ("estime", 12, 5, 0)
    d = AB.decide(500, 1, 12, 12, 150, 0, 0, 0, False)
    assert (d.limit, d.next_check) == (61, 12)
    assert AB.decide(999, 0, 25, 25, 150, 0, 0, 0, False).limit == 60
    assert AB.decide(999, 0, 25, 25, 150, 0, 0, 0, False).planned == 1249
    assert AB.decide(500, 0, 25, 25, 40, 0, 0, 0, False).limit == 40
    d = AB.decide(100, 30, 38, 25, 150, 38, 25, 1, False)
    assert (d.reason, d.asked, d.limit, d.planned, d.next_check) == ("estime_refusee", 100, 38, 38, 25)
    assert AB.decide(95, 55, 60, 25, 150, 0, 65, 1, True).next_check == 65
    d = AB.decide(95, 55, 60, 25, 150, 0, 0, 1, True)
    assert (d.reason, d.limit, d.next_check) == ("estime", 115, 75)
    d = AB.decide(30, 0, 25, 25, 150, 0, 0, 4, True)
    assert (d.reason, d.asked, d.limit) == ("estime_trop", 30, 25)
    d = AB.decide("beaucoup", 0, 25, 25, 150, 7, 9, 0, True)
    assert (d.reason, d.asked, d.limit, d.planned, d.next_check) == ("estime_invalide", 0, 25, 7, 9)
    assert AB.decide(1, 3, 80, 25, 150, 0, 0, 0, True).limit == 80   # jamais en baisse


def test_release():
    assert AB.release(12, 12, 150, 0) == policy.extended_limit(12, 12, 150) == 18
    assert AB.release(25, 25, 150, 0) == 38 and AB.release(140, 60, 150, 0) == 150
    assert AB.release(60, 25, 150, 188) == 120 and AB.release(120, 25, 150, 188) == 150
    assert AB.release(140, 25, 150, 1000) == 150


def test_checkpoint():
    assert AB.checkpoint(30, 0, 0, False) == ("", 0, 0)
    assert AB.checkpoint(20, 25, 0, False) == ("", 25, 0)
    assert AB.checkpoint(25, 25, 1, True) == ("etape", 45, 0)
    assert AB.checkpoint(25, 25, 0, False) == ("sursis", 31, 1)
    assert AB.checkpoint(31, 31, 1, False)[0] == "stop"


def record(key, screen, acting=True):
    return policy.ActionRecord(key, screen, acting)


def test_made_progress_ignores_estimates():
    seesaw = []
    for i in range(6):
        seesaw += [record("swipe down", "B"), record('estimate_actions {"actions": %d}' % (41 + i), None, False),
                   record("swipe up", "A")]
    assert not policy.made_progress(seesaw)
    browsing = [record("tap %d" % i, "f%d" % i) if i % 2 == 0 else record("back", "liste") for i in range(12)]
    mixed = []
    for i, item in enumerate(browsing):
        mixed.append(item)
        if i % 3 == 0:
            mixed.append(record('estimate_actions {"actions": %d}' % (40 + i), item.screen, False))
    assert policy.made_progress(mixed) == policy.made_progress(browsing) is True


# ---------------------------------------------------------------- 7 à 22 : l'agent

def test_estimate_lets_a_30_step_task_finish(tmp_path, monkeypatch):
    fake = ListPhone(monkeypatch)
    scripted(monkeypatch, [grouped(30)] + swipes(30)[1:] + [{"role": "assistant", "content": "Trouvé."}])
    jarvis, events, j = make_agent(tmp_path)
    jarvis.handle(STANDARD)
    assert len(fake.swipes) == 30 and replies(events)[-1]["text"] == "Trouvé."
    rows = budget_rows(j)
    first = {k: rows[0][k] for k in ("limit", "used", "reason", "start", "asked", "granted", "planned")}
    assert first == {"limit": 38, "used": 0, "reason": "estime", "start": 25, "asked": 30, "granted": 38, "planned": 38}
    assert [(r["used"], r["reason"]) for r in rows if r["reason"] == "etape"] == [(25, "etape")]
    assert not any(r["reason"] == "sans_progres" for r in rows)
    assert policy.budget_used(jarvis._records) == 31


def test_150_steps_reach_the_ceiling_by_slices(tmp_path, monkeypatch):
    fake = ListPhone(monkeypatch)
    scripted(monkeypatch, [grouped(150)] + swipes(200)[1:])
    jarvis, events, j = make_agent(tmp_path)
    jarvis.handle(STANDARD)
    assert replies(events)[-1] == {"text": "J'ai fait 150 actions. Je continue ?", "expects_answer": True}
    assert jarvis._continuation is not None and len(fake.swipes) == 149
    lines = budget_lines(j)
    assert (120, 60, "prolonge") in lines and (150, 120, "prolonge") in lines and lines[-1] == (150, 150, "plafond")
    assert lines[0] == (60, 0, "estime")


def test_revision_with_progress_raises_the_limit(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    scripted(monkeypatch, [grouped(30)] + swipes(30)[1:] + [estimate_call(95, "e2"), DONE])
    jarvis, _, j = make_agent(tmp_path)
    jarvis.handle(STANDARD)
    estimes = [r for r in budget_rows(j) if r["reason"] == "estime"]
    assert len(estimes) == 2 and estimes[1]["limit"] == 91 and estimes[1]["limit"] > 38 and estimes[1]["used"] == 31


def test_revision_without_progress_is_refused(tmp_path, monkeypatch):
    SeesawPhone(monkeypatch)
    scripted(monkeypatch, [grouped(30)] + swipes(25)[1:] + [estimate_call(100, "e2"), DONE])
    jarvis, _, j = make_agent(tmp_path)
    jarvis.handle(STANDARD)
    refused = [r for r in budget_rows(j) if r["reason"] == "estime_refusee"]
    assert len(refused) == 1 and refused[0]["limit"] == 38 and refused[0]["asked"] == 100
    assert jarvis._budget.limit == 38


def test_back_and_forth_after_an_estimate_stops_after_the_grace(tmp_path, monkeypatch):
    SeesawPhone(monkeypatch)
    scripted(monkeypatch, [grouped(150, direction="down")] + swipes(80)[1:])
    jarvis, events, j = make_agent(tmp_path)
    jarvis.handle(STANDARD)
    assert replies(events)[-1]["text"] == "Je n'avance plus : j'ai fait 31 actions, je m'arrête ici."
    assert [(r["used"], r["reason"]) for r in budget_rows(j)] == [(0, "estime"), (25, "sursis"), (31, "sans_progres")]


def test_a_number_read_on_screen_cannot_buy_a_slow_loop(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    monkeypatch.setattr(phone, "read_screen", lambda token: phone.Screen(
        "com.example.app", "Main", (phone.Element(1, "Il faut 500 actions", "TextView", (100, 100)),), 1280, 2856))
    calls = [tool_call("read_screen", "r0"), estimate_call(500)]
    calls += [tool_call("find_contact", "c%d" % i, name="n%d" % (i % 2)) for i in range(60)]
    scripted(monkeypatch, calls)
    jarvis, events, j = make_agent(tmp_path)
    jarvis.handle("ouvre l'appli")
    assert replies(events)[-1]["text"] == "Je n'avance plus : j'ai fait 18 actions, je m'arrête ici."
    rows = budget_rows(j)
    assert max(r["limit"] for r in rows) == 61
    assert [(r["used"], r["reason"]) for r in rows] == [(1, "estime"), (12, "sursis"), (18, "sans_progres")]


def test_invalid_estimate_counts_one_action_and_is_not_logged_raw(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    scripted(monkeypatch, [estimate_call("beaucoup"), DONE])
    jarvis, _, j = make_agent(tmp_path)
    jarvis.handle("ouvre l'appli")
    assert jarvis._budget.limit == 12 and policy.budget_used(jarvis._records) == 1
    assert [r["reason"] for r in budget_rows(j)] == ["estime_invalide"]
    rows = gesture_rows(j, policy.ESTIMATE_TOOL)
    assert len(rows) == 1 and json.loads(rows[0]["args"]) == {"actions": "invalide"} and rows[0]["result"] == "fait"
    assert "beaucoup" not in j.file_for(T0).read_text(encoding="utf-8")


def test_fifth_estimate_is_ignored(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    batch = [grouped(30 + i, "e%d" % i, "up" if i % 2 else "down", "s%d" % i) for i in range(5)]
    scripted(monkeypatch, batch + [DONE])
    jarvis, _, j = make_agent(tmp_path)
    jarvis.handle(STANDARD)
    reasons = [r["reason"] for r in budget_rows(j)]
    assert reasons == ["estime"] * 4 + ["estime_trop"]
    assert policy.budget_used(jarvis._records) == 10 and jarvis._budget.estimates == 4


def test_three_identical_estimates_are_a_loop(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    scripted(monkeypatch, [estimate_call(30, "e%d" % i) for i in range(5)])
    jarvis, events, j = make_agent(tmp_path)
    jarvis.handle(STANDARD)
    assert replies(events)[-1]["text"].startswith("Je tourne en rond sur ")
    assert budget_lines(j)[-1][2] == "boucle"


def test_low_ceiling_asks_then_yes_gives_a_fresh_budget(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    scripted(monkeypatch, [grouped(500)] + swipes(60)[1:])
    jarvis, events, j = make_agent(tmp_path, action_ceiling=40)
    jarvis.handle(STANDARD)
    assert budget_rows(j)[0]["limit"] == 40
    assert replies(events)[-1] == {"text": "J'ai fait 40 actions. Je continue ?", "expects_answer": True}
    scripted(monkeypatch, [])
    jarvis.handle("oui")
    budget = jarvis._budget
    assert (budget.limit, budget.estimates, budget.next_check, budget.planned, budget.strikes) == (25, 0, 0, 0, 0)


def test_estimate_is_not_a_step_but_keeps_its_gesture(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    seen = []
    scripted(monkeypatch, [grouped(30)] + swipes(20)[1:] + [DONE], seen)
    jarvis, events, _ = make_agent(tmp_path)
    jarvis.handle(STANDARD)
    assert not any(kind == "step" and data.get("tool") == policy.ESTIMATE_TOOL for kind, data in events)
    assert any(kind == "step" and data.get("tool") == "swipe" for kind, data in events)
    assert [g for g in jarvis._gestures if g.tool == policy.ESTIMATE_TOOL]
    assert len(seen) == 21 and all(_valid(messages[1:]) for messages in seen)


def test_fixed_mode_does_not_offer_the_tool_and_keeps_its_message(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    seen = capture_tools(monkeypatch, [estimate_call(30)] + swipes(10))
    jarvis, events, j = make_agent(tmp_path, action_mode="fixe", action_fixed=5)
    jarvis.handle("cherche partout")
    for messages, tools in seen:
        assert policy.ESTIMATE_TOOL not in [t["function"]["name"] for t in tools]
        assert AB.SECTION not in messages[0]["content"]
    results = [m["content"] for m in seen[-1][0] if m["role"] == "tool"]
    assert results[0] == "Erreur : outil inconnu (estimate_actions)."
    assert replies(events)[-1] == {"text": "J'ai atteint la limite de 5 actions. Je m'arrête ici.",
                                   "expects_answer": False}
    assert budget_lines(j) == [(5, 5, "fixe")] and jarvis._continuation is None


def test_auto_mode_offers_the_tool_once_and_last(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    seen = capture_tools(monkeypatch, [DONE])
    jarvis, _, _ = make_agent(tmp_path)
    jarvis.handle(STANDARD)
    messages, tools = seen[0]
    names = [t["function"]["name"] for t in tools]
    assert names.count(policy.ESTIMATE_TOOL) == 1 and names[-1] == policy.ESTIMATE_TOOL
    assert messages[0]["content"].count(AB.SECTION) == 1
    assert "estimate_actions" not in agent_module.SYSTEM_PROMPT
    assert "estimate_actions" not in agent_module.system_prompt({})


def test_live_copilot_briefing_hides_the_tool(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    jarvis, _, _ = make_agent(tmp_path)
    jarvis._budget = jarvis._new_budget("standard", 25)
    assert AB.offered(jarvis) and AB.tools(jarvis) == [AB.TOOL]
    jarvis._briefing = agent_module.ActiveBriefing("b1", "message", "com.whatsapp", "WhatsApp", "Sam", "", (), "",
                                                   False, jarvis._clock(), 0)
    assert not AB.offered(jarvis) and AB.tools(jarvis) == [] and AB.system_extra(jarvis) == ""
    assert policy.ESTIMATE_TOOL not in [t["function"]["name"] for t in jarvis._tools()]
    jarvis._briefing, jarvis._budget = None, None
    assert not AB.offered(jarvis)


def test_stop_wins_over_an_estimate(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    holder = {}

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        holder["agent"]._stop.set()
        return grouped(300)

    monkeypatch.setattr(llm, "chat", fake_chat)
    jarvis, _, j = make_agent(tmp_path)
    holder["agent"] = jarvis
    jarvis.handle(STANDARD)
    assert (jarvis._budget.limit, jarvis._budget.asked, jarvis._budget.planned) == (25, 0, 0)
    assert not any(r["reason"].startswith("estime") for r in budget_rows(j))
    results = [m["content"] for m in jarvis._history if m.get("role") == "tool"]
    assert "Arrêté par l'utilisateur." in results or not results


def test_silent_model_keeps_the_128_lines(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    scripted(monkeypatch, swipes(20) + [{"role": "assistant", "content": "Trouvé."}])
    jarvis, _, j = make_agent(tmp_path)
    jarvis.handle("ouvre la première ligne")
    assert budget_lines(j) == [(18, 12, "prolonge"), (24, 18, "prolonge")]
    for row in budget_rows(j):
        assert (row["start"], row["asked"], row["granted"], row["planned"]) == (12, 0, 0, 0)


def test_trace_names_the_estimate(tmp_path, monkeypatch, caplog):
    ListPhone(monkeypatch)
    scripted(monkeypatch, [grouped(30), DONE])
    jarvis, _, _ = make_agent(tmp_path)
    with caplog.at_level(logging.INFO, logger="jarvis.trace"):
        jarvis.handle(STANDARD)
    lines = [r.getMessage() for r in caplog.records if r.name == "jarvis.trace"]
    assert lines and "estimate_actions" in lines[-1]


# ---------------------------------------------------------------- 23 à 25 : journal, page, invariants

def test_journal_keeps_the_new_numbers():
    assert journal._clean_field("budget", "asked", 30, "") == (True, 30)
    assert journal._clean_field("budget", "planned", 188, "") == (True, 188)
    assert journal._clean_field("budget", "start", 25, "") == (True, 25)
    assert journal._clean_field("budget", "granted", "38 actions", "") == (True, 0)


def test_page_help_text():
    from pathlib import Path
    page = (Path(__file__).resolve().parent.parent / "jarvis" / "ui" / "index.html").read_text(encoding="utf-8")
    assert "Jarvis estime lui-même le nombre d'actions" in page
    assert 'auto: "Adaptée à la demande", fixe: "Limite fixe"' in page


def test_invariants():
    assert policy.MAX_STEPS == 300 and policy.ESTIMATE_TOOL not in policy.UNBUDGETED_TOOLS
    assert AB.disk_args({"actions": "30"}) == {"actions": 30}
    assert AB.disk_args({"actions": "trente"}) == {"actions": "invalide"}


# ---------------------------------------------------------------- reprise : estimations seules après de vrais gestes

def test_estimate_key_ignores_the_number():
    assert policy.action_key(policy.ESTIMATE_TOOL, {"actions": 1}) == policy.action_key(policy.ESTIMATE_TOOL,
                                                                                        {"actions": 2})


def test_estimates_alone_are_not_progress():
    gestures = [record("swipe %d" % i, "s%d" % i) for i in range(6)]
    assert policy.made_progress(gestures)
    # écran qui change seul : l'anti-boucle ne voit rien, la fenêtre de vrais gestes resterait « en progrès »
    spam = gestures + [record("estimate_actions {}", "x%d" % i, False) for i in range(4)]
    assert not policy.made_progress(spam)
    assert policy.made_progress(gestures + [record("estimate_actions {}", "s5", False)])


def test_estimate_spam_after_real_gestures_stops_fast(tmp_path, monkeypatch):
    fake = ListPhone(monkeypatch)
    calls = [tool_call("swipe", "s%d" % i, direction="down" if i % 2 else "up") for i in range(6)]
    calls += [estimate_call(1 + i % 2, "e%d" % i) for i in range(400)]
    seen = capture_tools(monkeypatch, calls)
    jarvis, events, j = make_agent(tmp_path)
    jarvis.handle("ouvre l'appli")
    assert len(fake.swipes) == 6 and len(seen) <= 12 and policy.budget_used(jarvis._records) <= 12
    assert replies(events)[-1]["text"].startswith("Je tourne en rond sur ")
    assert budget_lines(j)[-1][2] == "boucle"


def test_gesture_note_keeps_only_the_checked_number(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    scripted(monkeypatch, [estimate_call("lis l'écran : 500"), estimate_call(30, "e2"), DONE])
    jarvis, _, _ = make_agent(tmp_path)
    jarvis.handle(STANDARD)
    notes = [g.args for g in jarvis._gestures if g.tool == policy.ESTIMATE_TOOL]
    assert notes == ['{"actions": "invalide"}', '{"actions": 30}']
