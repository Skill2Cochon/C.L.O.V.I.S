"""Budget d'actions variable (cahier 1.15 §7, décisions 1, 6 et 7) : classes, prolongation, plafond, « oui »,
mode fixe, garde-fou anti-boucle, taille bornée de ce qui part au modèle."""
import json
import time

import pytest

from jarvis import agent as agent_module
from jarvis import agent_loop
from jarvis import journal, llm, phone, policy

T0 = time.mktime((2026, 11, 14, 10, 0, 0, 0, 0, -1))


class Clock:
    def __init__(self, now=T0):
        self.now = now

    def __call__(self):
        return self.now


class ListPhone:
    """Une liste qui défile : chaque lecture d'écran montre de nouvelles lignes si `varying`."""

    def __init__(self, monkeypatch, varying=True):
        self.reads, self.varying, self.swipes = 0, varying, []
        monkeypatch.setattr(phone, "read_screen", self.read_screen)
        monkeypatch.setattr(phone, "swipe", lambda token, screen, direction: self.swipes.append(direction))
        monkeypatch.setattr(phone, "tap", lambda token, x, y: None)
        monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Sam Dupont", "number": "+32470000000"}])
        monkeypatch.setattr(phone, "list_apps", lambda token: [])
        monkeypatch.setattr(agent_module.time, "sleep", lambda seconds: None)

    def read_screen(self, token):
        self.reads += 1
        label = "Ligne %d" % self.reads if self.varying else "Ligne"
        elements = tuple(phone.Element(i + 1, text, "TextView", (100, 100 * (i + 1)))
                         for i, text in enumerate((label, "12:30", "Suivant", "Retour")))
        return phone.Screen("com.example.liste", "Main", elements, 1280, 2856)


def tool_call(tool, call_id="c1", **args):
    return {"role": "assistant", "content": None,
            "tool_calls": [{"id": call_id, "type": "function", "function": {"name": tool, "arguments": json.dumps(args)}}]}


def swipes(count):
    return [tool_call("swipe", "c%d" % i, direction="down" if i % 2 else "up") for i in range(count)]


def scripted(monkeypatch, replies, seen=None):
    queue = list(replies)

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        if seen is not None:
            seen.append(messages)
        return queue.pop(0) if queue else {"role": "assistant", "content": "Terminé."}

    monkeypatch.setattr(llm, "chat", fake_chat)


def make_agent(tmp_path, clock=None, **config):
    clock = clock or Clock()
    settings = {"deepseek_key": "k", "portal_token": "t", **config}
    j = journal.Journal(tmp_path / "journal", lambda: settings, clock)
    events = []
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: events.append((kind, data)), clock,
                                journal_obj=j)
    return jarvis, events, j


def budget_lines(j):
    path = j.file_for(T0)
    lines = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()] if path.exists() else []
    return [(line["limit"], line["used"], line["reason"]) for line in lines if line["kind"] == "budget"]


def replies(events):
    return [data for kind, data in events if kind == "reply"]


# ---------------------------------------------------------------- règles pures (policy)

@pytest.mark.parametrize("text,expected", [
    ("Quelle heure est-il ?", ("simple", 12)), ("ouvre WhatsApp", ("simple", 12)), ("Allume la lampe", ("simple", 12)),
    ("envoie un message à Sam", ("message", 25)), ("lis le dernier message", ("message", 25)),
    ("appelle Sam", ("message", 25)), ("cherche les vols et compare les prix", ("longue", 60)),
    ("ouvre la liste de courses", ("longue", 60)), ("bonjour", ("standard", 25)), ("", ("standard", 25)),
])
def test_budget_class_is_deterministic_and_highest_wins(text, expected):
    assert policy.budget_class(text) == expected


def test_extension_is_half_the_starting_budget_capped_by_the_ceiling():
    assert policy.extended_limit(12, 12, 150) == 18 and policy.extended_limit(18, 12, 150) == 24
    assert policy.extended_limit(25, 25, 150) == 38 and policy.extended_limit(140, 60, 150) == 150


def test_action_key_ignores_order_fields_and_key_order():
    assert policy.action_key("tap", {"index": 3, "user_ordered": True, "order_quote": "x"}) == 'tap {"index": 3}'
    assert policy.action_key("x", {"b": 1, "a": 2}) == policy.action_key("x", {"a": 2, "b": 1})


def test_fingerprint_ignores_clock_and_counters():
    first = policy.screen_fingerprint("p", "A", ["Messages", "12:30", "3", "45 %"])
    assert first == policy.screen_fingerprint("p", "A", ["Messages", "12:31", "4", "46 %"])
    assert first != policy.screen_fingerprint("p", "A", ["Réglages", "12:30"])
    assert first != policy.screen_fingerprint("p", "B", ["Messages"])


def record(key, screen, acting=True):
    return policy.ActionRecord(key, screen, acting)


def test_progress_needs_two_screens_and_no_repeated_pair():
    assert policy.made_progress([record("a", "s1"), record("b", "s2")])
    assert not policy.made_progress([record("a", "s1"), record("b", "s1")])
    assert not policy.made_progress([record("a", "s1"), record("a", "s2")])
    assert not policy.made_progress([record("f1", None, False), record("f2", None, False)])
    old_repeat = [record("a", "s1"), record("a", "s1")] + [record("k%d" % i, "s%d" % i) for i in range(6)]
    assert policy.made_progress(old_repeat)  # seules les 6 dernières comptent


def test_back_and_forth_is_not_progress_but_list_browsing_is():
    # Relecture 1.15, défaut 7 : un va-et-vient A <-> B ne fait que répéter des couples (action, écran) déjà vus.
    seesaw = [record("tap 5", "s2"), record("read", "s2", False), record("back", "s1"), record("read", "s1", False)] * 3
    assert not policy.made_progress(seesaw)
    assert not policy.made_progress([record("swipe down", "B"), record("swipe up", "A")] * 6)
    browsing = []
    for item in range(4):   # liste -> fiche -> retour : le retour répète, mais chaque fiche est nouvelle
        browsing += [record("tap %d" % item, "fiche%d" % item), record("read", "fiche%d" % item, False),
                     record("back", "liste"), record("read", "liste", False)]
    assert policy.made_progress(browsing)
    assert policy.made_progress([record("tap %d" % i, "f%d" % i) if i % 2 == 0 else record("back", "liste")
                                 for i in range(12)])


def test_loop_rules():
    assert policy.loop_detected([record("swipe down", "s1")] * 3)
    assert not policy.loop_detected([record("swipe down", "s%d" % i) for i in range(3)])  # la liste défile
    taps = [record("tap %d" % i, "s1") for i in range(4)]
    assert policy.loop_detected(taps)  # 4 gestes, écran inchangé
    with_reads = [taps[0], record("read", "s1", False), taps[1], record("read", "s1", False), taps[2]]
    assert not policy.loop_detected(with_reads)  # relire l'écran n'est pas un geste
    assert policy.loop_detected([record("find a", None, False)] * 3)
    assert not policy.loop_detected([record("x", "s1"), record("y", "s1"), record("x", "s1")])


# ---------------------------------------------------------------- l'agent

def test_budget_is_extended_while_progress_is_made(tmp_path, monkeypatch):
    fake = ListPhone(monkeypatch)
    scripted(monkeypatch, swipes(20) + [{"role": "assistant", "content": "Trouvé."}])
    jarvis, events, j = make_agent(tmp_path)
    jarvis.handle("ouvre la première ligne")
    assert len(fake.swipes) == 20 and replies(events)[-1]["text"] == "Trouvé."
    assert budget_lines(j) == [(18, 12, "prolonge"), (24, 18, "prolonge")]


class SeesawPhone:
    """Deux écrans : « down » montre B, « up » ramène A (un va-et-vient sur un vrai téléphone)."""

    def __init__(self, monkeypatch):
        self.current, self.swipes = "A", []
        monkeypatch.setattr(phone, "read_screen", self.read_screen)
        monkeypatch.setattr(phone, "swipe", self.swipe)
        monkeypatch.setattr(agent_module.time, "sleep", lambda seconds: None)

    def swipe(self, token, screen, direction):
        self.swipes.append(direction)
        self.current = "B" if direction == "down" else "A"

    def read_screen(self, token):
        elements = (phone.Element(1, "Écran %s" % self.current, "TextView", (100, 100)),)
        return phone.Screen("com.example.liste", "Main", elements, 1280, 2856)


def test_back_and_forth_stops_at_the_budget(tmp_path, monkeypatch):
    fake = SeesawPhone(monkeypatch)
    scripted(monkeypatch, swipes(30))
    jarvis, events, j = make_agent(tmp_path)
    jarvis.handle("ouvre la première ligne")
    assert len(fake.swipes) == 12 and budget_lines(j) == [(12, 12, "sans_progres")]
    assert replies(events)[-1]["text"] == "Je n'avance plus : j'ai fait 12 actions, je m'arrête ici."


def test_no_progress_stops_at_the_budget(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    scripted(monkeypatch, [tool_call("find_contact", "c%d" % i, name="n%d" % (i % 2)) for i in range(30)])
    jarvis, events, j = make_agent(tmp_path)
    jarvis.handle("ouvre l'appli")
    assert replies(events)[-1] == {"text": "Je n'avance plus : j'ai fait 12 actions, je m'arrête ici.",
                                   "expects_answer": False}
    assert budget_lines(j) == [(12, 12, "sans_progres")]
    assert jarvis._continuation is None


def test_ceiling_asks_and_a_strict_yes_resumes_with_a_fresh_budget(tmp_path, monkeypatch):
    fake = ListPhone(monkeypatch)
    seen = []
    scripted(monkeypatch, swipes(25), seen)
    jarvis, events, j = make_agent(tmp_path, action_ceiling=20)
    jarvis.handle("cherche le message de Sam")
    assert len(fake.swipes) == 20
    assert replies(events)[-1] == {"text": "J'ai fait 20 actions. Je continue ?", "expects_answer": True}
    assert budget_lines(j) == [(20, 20, "plafond")] and jarvis._continuation is not None
    stopped_turn = jarvis._continuation.turn
    scripted(monkeypatch, swipes(5) + [{"role": "assistant", "content": "Trouvé."}], seen)
    jarvis.handle("oui")
    assert len(fake.swipes) == 25 and replies(events)[-1]["text"] == "Trouvé."
    assert jarvis._request_text == "oui" and jarvis._continues == stopped_turn
    sent = seen[-1]
    users = [m["content"] for m in sent if m["role"] == "user"][:2]
    assert users[0].startswith("cherche le message de Sam") and "swipe → écran" in users[0] and users[1] == "oui"
    assert any(m.get("content") == "J'ai fait 20 actions. Je continue ?" for m in sent if m["role"] == "assistant")
    assert not any("swipe" in str(m.get("content")) for m in sent if m["role"] == "assistant" and m.get("content"))


@pytest.mark.parametrize("answer", ["oui mais non", "ok", "vas-y envoie le message", "non"])
def test_anything_but_a_strict_yes_is_a_normal_request(tmp_path, monkeypatch, answer):
    ListPhone(monkeypatch)
    scripted(monkeypatch, swipes(20))
    jarvis, events, j = make_agent(tmp_path, action_ceiling=20)
    jarvis.handle("cherche le message de Sam")
    scripted(monkeypatch, [])
    jarvis.handle(answer)
    assert jarvis._continues == "" and jarvis._budget.start == policy.budget_class(answer)[1]


def test_continuation_expires_and_is_cleared_by_other_turns(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clock = Clock()
    scripted(monkeypatch, swipes(20))
    jarvis, _, _ = make_agent(tmp_path, clock, action_ceiling=20)
    jarvis.handle("cherche le message de Sam")
    clock.now += agent_module.CONTINUATION_S + 1
    scripted(monkeypatch, [])
    jarvis.handle("oui")
    assert jarvis._continues == "" and jarvis._continuation is None
    scripted(monkeypatch, swipes(20))
    jarvis.handle("cherche le message de Sam")
    jarvis.reset()
    assert jarvis._continuation is None


def test_fixed_mode_keeps_the_old_message_and_never_resumes(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    scripted(monkeypatch, swipes(10))
    jarvis, events, j = make_agent(tmp_path, action_mode="fixe", action_fixed=5)
    jarvis.handle("cherche partout")
    assert replies(events)[-1] == {"text": "J'ai atteint la limite de 5 actions. Je m'arrête ici.",
                                   "expects_answer": False}
    assert budget_lines(j) == [(5, 5, "fixe")] and jarvis._continuation is None


def test_ceiling_below_the_starting_budget_applies_from_the_start(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    scripted(monkeypatch, swipes(30))
    jarvis, events, _ = make_agent(tmp_path, action_ceiling=20)
    jarvis.handle("compare tous les prix")
    assert jarvis._budget.limit == 20 and replies(events)[-1]["text"] == "J'ai fait 20 actions. Je continue ?"


def test_refused_and_failed_calls_count_and_the_rest_of_a_batch_is_not_run(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    captured = []
    original = agent_module.compact_turn
    monkeypatch.setattr(agent_module, "compact_turn",
                        lambda history, *args: captured.append(list(history)) or original(history, *args))
    failing = [tool_call("open_app", "c%d" % i, name="Inconnue %d" % i) for i in range(4)]
    batch = {"role": "assistant", "content": None, "tool_calls": [
        {"id": "b%d" % i, "type": "function", "function": {"name": "open_app", "arguments": json.dumps({"name": str(i)})}}
        for i in range(3)]}
    scripted(monkeypatch, failing + [batch])
    jarvis, events, j = make_agent(tmp_path, action_mode="fixe", action_fixed=5)
    jarvis.handle("fais-le")
    results = [m["content"] for m in captured[-1] if m["role"] == "tool"]
    assert results[:5] == ["Erreur : aucune app nommée « %s »." % name for name in
                           ("Inconnue 0", "Inconnue 1", "Inconnue 2", "Inconnue 3", "0")]
    assert results[5:] == [agent_module.NOT_RUN, agent_module.NOT_RUN]
    assert budget_lines(j) == [(5, 5, "fixe")]


def test_loop_guard_stops_in_both_modes(tmp_path, monkeypatch):
    for mode in ("auto", "fixe"):
        ListPhone(monkeypatch, varying=False)
        scripted(monkeypatch, [tool_call("swipe", direction="down")] * 10)
        jarvis, events, j = make_agent(tmp_path / mode, action_mode=mode)
        jarvis.handle("descends")
        assert replies(events)[-1] == {"text": "Je tourne en rond sur Liste : je m'arrête.", "expects_answer": False}
        assert budget_lines(j)[-1][2] == "boucle"


def test_scrolling_a_changing_list_is_not_a_loop(tmp_path, monkeypatch):
    fake = ListPhone(monkeypatch)
    scripted(monkeypatch, [tool_call("swipe", direction="down")] * 6 + [{"role": "assistant", "content": "Fini."}])
    jarvis, events, _ = make_agent(tmp_path)
    jarvis.handle("descends")
    assert len(fake.swipes) == 6 and replies(events)[-1]["text"] == "Fini."


def test_max_steps_stays_a_safety_net():
    assert policy.MAX_STEPS == 300


# ---------------------------------------------------------------- ce qui part au modèle (décision 1)

def _valid(messages):
    pending = set()
    for message in messages:
        role = message["role"]
        if pending and role != "tool":
            return False
        if role == "tool":
            if message["tool_call_id"] not in pending:
                return False
            pending.discard(message["tool_call_id"])
        if role == "assistant":
            pending = {c["id"] for c in message.get("tool_calls") or []}
    return not pending


def test_150_actions_keep_the_request_and_a_bounded_size(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    seen = []
    scripted(monkeypatch, [{"role": "assistant", "content": "Avant."}], seen)
    jarvis, _, _ = make_agent(tmp_path, action_mode="fixe", action_fixed=200)
    jarvis.handle("bonjour")
    scripted(monkeypatch, swipes(150) + [{"role": "assistant", "content": "Fini."}], seen)
    jarvis.handle("descends jusqu'en bas")
    turn = seen[1:]
    assert len(turn) == 151
    sizes = [len(json.dumps(messages, ensure_ascii=False)) for messages in turn]
    assert max(sizes[40:]) <= sizes[30] + 600  # au-delà de 12 blocs, la taille ne grandit plus
    for messages in turn:
        users = [m["content"] for m in messages if m["role"] == "user"]
        assert users[:2] == ["bonjour", "descends jusqu'en bas"] and _valid(messages[1:])
        assert not any(key.startswith("_") for m in messages for key in m)
    last = turn[-1]
    assert sum(1 for m in last if m.get("tool_calls")) == 12
    note = next(m["content"] for m in last if str(m.get("content")).startswith("Gestes DÉJÀ FAITS"))
    assert "(et 126 gestes plus anciens)" in note and "écran com.example.liste" in note and "Ligne" not in note
    position = [m.get("content") for m in last].index(note)
    assert last[position + 1]["content"] == "Continue la demande sans refaire ce qui est déjà fait."
    assert jarvis._history[-1]["content"].startswith("Fini.") and len(jarvis._history) == 4


def test_raw_turn_stays_in_history_until_its_end(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    lengths = []

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        lengths.append(len(jarvis._history))
        return tool_call("swipe", "c%d" % len(lengths), direction="down" if len(lengths) % 2 else "up") \
            if len(lengths) <= 20 else {"role": "assistant", "content": "Fini."}

    monkeypatch.setattr(llm, "chat", fake_chat)
    jarvis, _, _ = make_agent(tmp_path, action_mode="fixe", action_fixed=50)
    jarvis.handle("descends")
    assert lengths[-1] == 1 + 2 * 20  # demande + 20 blocs bruts, jamais réduits dans _history
    assert [m["role"] for m in jarvis._history] == ["user", "assistant"]


# ---------------------------------------------------------------- 22/11 (C4) : fin de liste prise pour une boucle

def scripted_with_tools(monkeypatch, replies_list):
    queue, calls = list(replies_list), []

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        calls.append((messages, tools))
        return queue.pop(0) if queue else {"role": "assistant", "content": "Terminé."}

    monkeypatch.setattr(llm, "chat", fake_chat)
    return calls


def test_end_of_list_gives_the_model_one_last_call_without_tools(tmp_path, monkeypatch):
    fake = ListPhone(monkeypatch, varying=False)
    calls = scripted_with_tools(monkeypatch, [tool_call("swipe", "c%d" % i, direction="down") for i in range(3)]
                                + [{"role": "assistant", "content": "Voici ce que j'ai lu : trois applis."}])
    jarvis, events, j = make_agent(tmp_path)
    jarvis.handle("liste mes applis et donne ton avis")
    assert replies(events)[-1]["text"] == "Voici ce que j'ai lu : trois applis."
    assert len(fake.swipes) == 3 and len(calls) == 4 and calls[-1][1] == [] and calls[0][1]
    assert any("fin de la liste" in str(m.get("content")) for m in calls[-1][0])
    assert budget_lines(j)[-1][2] == "boucle"


def test_end_of_list_asking_for_a_gesture_again_gives_the_fixed_phrase(tmp_path, monkeypatch):
    ListPhone(monkeypatch, varying=False)
    calls = scripted_with_tools(monkeypatch, [tool_call("swipe", "c%d" % i, direction="down") for i in range(6)])
    jarvis, events, _ = make_agent(tmp_path)
    jarvis.handle("descends")
    assert replies(events)[-1] == {"text": "Je tourne en rond sur Liste : je m'arrête.", "expects_answer": False}
    assert len(calls) == 4


def test_other_loops_do_not_get_the_extra_call(tmp_path, monkeypatch):
    ListPhone(monkeypatch, varying=False)
    calls = scripted_with_tools(monkeypatch, [tool_call("press", "c%d" % i, key="back") for i in range(6)])
    jarvis, events, _ = make_agent(tmp_path)
    jarvis.handle("reviens")
    assert replies(events)[-1]["text"].startswith("Je tourne en rond") and len(calls) == 3


def test_end_of_list_keeps_tools_off_after_a_guard_retry(tmp_path, monkeypatch):
    """Relecture 22/11 : une relance de garde après la note de fin de liste ne rend pas les outils."""
    from tests.test_notes import make
    ListPhone(monkeypatch, varying=False)
    calls = scripted_with_tools(monkeypatch, [tool_call("swipe", "c%d" % i, direction="down") for i in range(3)]
                                + [{"role": "assistant", "content": "C'est noté."}, tool_call("tap", "t1", index=1),
                                   {"role": "assistant", "content": "Voilà."}])
    jarvis, events, _, _, _ = make(tmp_path)
    jarvis.handle("liste mes applis et note-les")
    assert len(calls) >= 5 and all(tools == [] for _, tools in calls[3:])


def test_end_of_list_note_is_given_on_the_last_allowed_step(tmp_path, monkeypatch):
    ListPhone(monkeypatch, varying=False)
    monkeypatch.setattr(policy, "MAX_STEPS", 3)
    calls = scripted_with_tools(monkeypatch, [tool_call("swipe", "c%d" % i, direction="down") for i in range(3)]
                                + [{"role": "assistant", "content": "Voici ce que j'ai lu."}])
    jarvis, events, _ = make_agent(tmp_path)
    jarvis.handle("liste mes applis")
    assert replies(events)[-1]["text"] == "Voici ce que j'ai lu."


def test_end_of_list_note_survives_the_flattened_retry_after_a_tool_history_400(tmp_path, monkeypatch):
    ListPhone(monkeypatch, varying=False)
    queue, calls = [tool_call("swipe", "c%d" % i, direction="down") for i in range(3)], []

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        calls.append((messages, tools))
        if len(calls) == 4:
            raise llm.LLMError("Le modèle a répondu 400 : Messages with role 'tool' must be a response to a preceding message with 'tool_calls'")
        return queue.pop(0) if queue else {"role": "assistant", "content": "Voici la liste."}

    monkeypatch.setattr(llm, "chat", fake_chat)
    jarvis, events, _ = make_agent(tmp_path)
    jarvis.handle("liste mes applis")
    assert len(calls) == 5 and calls[4][1] == [] and replies(events)[-1]["text"] == "Voici la liste."
    assert calls[4][0][-1]["content"] == agent_loop.END_OF_LIST_NOTE
