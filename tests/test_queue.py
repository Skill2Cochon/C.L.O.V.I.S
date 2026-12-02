"""File de demandes (2.0) : mise en file, priorité, remplacement d'une demande qui attend, abandon sans réponse."""
import json
import threading
import time
import urllib.error
import urllib.request

import pytest

from jarvis import agent as agent_module
from jarvis import journal, llm, phone, policy, server


# ---------------------------------------------------------------- outils de test

def make_screen(package="com.whatsapp", labels=("Rechercher", "Envoyer")):
    elements = tuple(phone.Element(index=i + 1, label=label, kind="Button", center=(100, 100 * (i + 1)))
                     for i, label in enumerate(labels))
    return phone.Screen(package=package, activity="Main", elements=elements, width=1280, height=2856)


class FakePhone:
    def __init__(self, monkeypatch):
        self.taps, self.calls, self.sms = [], [], []
        monkeypatch.setattr(phone, "read_screen", lambda token: make_screen())
        monkeypatch.setattr(phone, "tap", lambda token, x, y: self.taps.append((x, y)))
        monkeypatch.setattr(phone, "call", self.calls.append)
        monkeypatch.setattr(phone, "send_sms", lambda number, text: self.sms.append((number, text)))
        monkeypatch.setattr(phone, "contacts", lambda: [])
        monkeypatch.setattr(agent_module.time, "sleep", lambda seconds: None)


def tool_call(name, **args):
    return {"role": "assistant", "content": None,
            "tool_calls": [{"id": "c1", "type": "function", "function": {"name": name, "arguments": json.dumps(args)}}]}


def say(text):
    return {"role": "assistant", "content": text}


def _last_request(messages):
    for message in reversed(messages):
        if message.get("role") != "user":
            continue
        content = message.get("content")
        if isinstance(content, str):
            return content
        if isinstance(content, list):
            return " ".join(part.get("text", "") for part in content if part.get("type") == "text")
    return ""


class ScriptedLLM:
    """Réponses scriptées PAR DEMANDE ; `hold(text)` bloque le premier appel de cette demande jusqu'à `release`."""

    def __init__(self, monkeypatch, scripts):
        self.scripts = {text: list(replies) for text, replies in scripts.items()}
        self.gates: dict[str, threading.Event] = {}
        self.calls: list[str] = []
        self.entered: list[str] = []
        monkeypatch.setattr(llm, "chat", self.chat)

    def hold(self, text):
        self.gates[text] = threading.Event()

    def release(self, text):
        self.gates[text].set()

    def chat(self, api_key, messages, tools, model=llm.DEFAULT_MODEL):
        text = _last_request(messages)
        self.entered.append(text)
        gate = self.gates.get(text)
        if gate is not None:
            gate.wait(5)
        self.calls.append(text)
        queue = self.scripts.get(text) or []
        return queue.pop(0) if queue else say("Fait pour %s." % text)


def make_agent(**config):
    events = []
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_ALWAYS, **config}
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: events.append((kind, data)))
    return jarvis, events


def wait_until(condition, timeout_s=5.0):
    deadline = time.monotonic() + timeout_s
    while not condition() and time.monotonic() < deadline:
        time.sleep(0.01)
    return condition()


def of_kind(events, kind):
    return [data for k, data in list(events) if k == kind]


def replies(events):
    return [data["text"] for data in of_kind(events, "reply")]


# ---------------------------------------------------------------- policy : priorité et ordres d'arrêt

@pytest.mark.unit
@pytest.mark.parametrize("text,expected", [
    ("C'est urgent, appelle Zorg", policy.PRIORITY_HIGH),
    ("Appelle les secours", policy.PRIORITY_HIGH),
    ("ouvre la carte tout de suite", policy.PRIORITY_HIGH),
    ("Immédiatement, coupe la musique", policy.PRIORITY_HIGH),
    ("maintenant envoie le message à Plume", policy.PRIORITY_HIGH),
    ("vite, la lampe", policy.PRIORITY_HIGH),
    ("au secours", policy.PRIORITY_HIGH),
    ("appelle une ambulance", policy.PRIORITY_HIGH),
    ("quelle heure est-il", policy.PRIORITY_NORMAL),
    ("ce n'est pas urgent, regarde la météo", policy.PRIORITY_NORMAL),
    ("rien d'urgent : lis mes messages", policy.PRIORITY_NORMAL),
    ("", policy.PRIORITY_NORMAL),
])
def test_request_priority_is_deterministic(text, expected):
    assert policy.request_priority(text) == expected


@pytest.mark.unit
@pytest.mark.parametrize("text,expected", [
    ("stop", "stop"), ("Arrête !", "stop"), ("Jarvis, annule", "stop"), ("hey jarvis stop", "stop"),
    ("arrête-toi", "stop"), ("laisse tomber", "stop"),
    ("annule tout", "tout"), ("Arrête tout", "tout"), ("stop tout", "tout"), ("Jarvis, annule tout !", "tout"),
    ("annule le rendez-vous de demain", None), ("arrête la musique", None), ("non", None), ("oui", None),
    ("", None),
    # 18/11 (1.32) : abandons dits à voix haute, phrase entière seulement
    ("Non, rien, oublie", "stop"), ("oublie", "stop"), ("Jarvis, oublie", "stop"), ("rien", "stop"),
    ("non rien", "stop"), ("abandonne", "stop"), ("tais-toi", "silence"), ("non rien oublie s'il te plaît", "stop"),
    ("j'abandonne", "stop"), ("non c'est rien", "stop"), ("rien du tout", "stop"),
    ("oublie pas d'appeler Paul", None), ("n'oublie pas mon rendez-vous", None), ("annule mon rendez-vous", None),
    ("rien de spécial sur mon écran ?", None), ("oublie le rendez-vous", None), ("c'est bon", None),
    ("oui c'est bon", None), ("non merci", None), ("tu peux oublier ça demain ?", None),
])
def test_stop_orders_are_whole_phrases(text, expected):
    assert policy.stop_order(text) == expected


@pytest.mark.unit
def test_no_stop_phrase_can_ever_be_an_agreement():
    """Invariant de sécurité : un abandon ne vaut jamais un accord de carte."""
    for phrase in policy.STOP_PHRASES | policy.STOP_ALL_PHRASES:
        assert policy.spoken_verdict(phrase) is not True, phrase
        assert not policy.bare_agreement(phrase), phrase


@pytest.mark.unit
@pytest.mark.parametrize("form,suffix", [("monsieur", ", monsieur"), ("madame", ", madame"), ("aucune", ""),
                                         ("n'importe quoi", ", monsieur"), (None, ", monsieur")])
def test_abandon_reply_rotates_over_three_formulas(form, suffix):
    seen = [policy.abandon_reply(form, n) for n in range(6)]
    assert seen[:3] == ["Compris%s." % suffix, "Très bien%s." % suffix, "À vos ordres%s." % suffix]
    assert seen[3:] == seen[:3]


FORMULAS = {"Compris, monsieur.", "Très bien, monsieur.", "À vos ordres, monsieur."}


@pytest.mark.unit
def test_wait_timeout_setting_is_bounded_with_sixty_seconds_by_default():
    spec = policy.SETTINGS["wait_timeout_s"]
    assert (spec.kind, spec.default, spec.low, spec.high) == ("int", 60, 20, 300)
    assert policy.setting({}, "wait_timeout_s") == 60
    assert policy.setting({"wait_timeout_s": 301}, "wait_timeout_s") == 60
    assert policy.check_setting("wait_timeout_s", 19)[1] is not None
    assert policy.check_setting("wait_timeout_s", 45) == (45, None)
    assert policy.settings_schema()["wait_timeout_s"] == {"type": "int", "min": 20, "max": 300, "default": 60}


@pytest.mark.unit
def test_wait_timeout_follows_the_setting_under_the_hard_cap(monkeypatch):
    jarvis, _ = make_agent(wait_timeout_s=25)
    assert jarvis._wait_timeout() == 25
    assert make_agent()[0]._wait_timeout() == 60
    monkeypatch.setattr(agent_module, "CONFIRM_TIMEOUT_S", 0.05)
    assert jarvis._wait_timeout() == 0.05


# ---------------------------------------------------------------- file : prise, ordre, plafond

@pytest.mark.unit
def test_request_during_a_turn_is_queued_then_runs(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {"première": [say("Un.")], "deuxième": [say("Deux.")]})
    model.hold("première")
    jarvis, events = make_agent()
    jarvis.submit("première")
    assert wait_until(lambda: "première" in model.entered)
    jarvis.submit("deuxième")
    assert of_kind(events, "queued") == [{"text": "deuxième", "position": 1, "priority": policy.PRIORITY_NORMAL}]
    assert jarvis.queue_size == 1
    model.release("première")
    assert wait_until(lambda: "Deux." in replies(events) and not jarvis.busy)
    assert replies(events) == ["Un.", "Deux."] and jarvis.queue_size == 0
    assert not any("Je termine d'abord" in str(data) for _, data in events)


@pytest.mark.unit
def test_urgent_request_goes_to_the_head_of_the_queue(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    model.hold("lis mes messages")
    jarvis, events = make_agent()
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    jarvis.submit("regarde la météo")
    jarvis.submit("et le calendrier")
    jarvis.submit("urgent : allume la lampe")
    jarvis.submit("vite, coupe le son")
    queued = of_kind(events, "queued")
    assert [(q["text"], q["position"], q["priority"]) for q in queued] == [
        ("regarde la météo", 1, "normale"), ("et le calendrier", 2, "normale"),
        ("urgent : allume la lampe", 1, "haute"), ("vite, coupe le son", 2, "haute")]
    model.release("lis mes messages")
    assert wait_until(lambda: len(model.calls) == 5 and not jarvis.busy)
    assert model.calls == ["lis mes messages", "urgent : allume la lampe", "vite, coupe le son",
                           "regarde la météo", "et le calendrier"]


@pytest.mark.unit
def test_queue_is_capped_at_five(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    model.hold("en cours")
    jarvis, events = make_agent()
    jarvis.submit("en cours")
    assert wait_until(lambda: model.entered)
    for index in range(6):
        jarvis.submit("demande numéro %d" % index)
    assert jarvis.queue_size == agent_module.QUEUE_MAX == 5
    assert of_kind(events, "dropped") == [{"reason": "file_pleine", "text": "demande numéro 5"}]
    assert agent_module.QUEUE_FULL_SPOKEN in replies(events)
    model.release("en cours")
    assert wait_until(lambda: not jarvis.busy and len(model.calls) == 6)
    assert "demande numéro 5" not in model.calls


@pytest.mark.unit
def test_urgent_request_on_a_full_queue_evicts_the_last_normal_one(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    model.hold("en cours")
    jarvis, events = make_agent()
    jarvis.submit("en cours")
    assert wait_until(lambda: model.entered)
    for index in range(5):
        jarvis.submit("demande numéro %d" % index)
    jarvis.submit("urgent, appelle les secours")
    assert of_kind(events, "dropped") == [{"reason": "file_pleine", "text": "demande numéro 4"}]
    assert of_kind(events, "queued")[-1] == {"text": "urgent, appelle les secours", "position": 1,
                                             "priority": "haute"}
    assert jarvis.queue_size == 5
    model.release("en cours")
    assert wait_until(lambda: not jarvis.busy)


@pytest.mark.unit
def test_long_texts_are_cut_to_eighty_characters_in_events(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    model.hold("en cours")
    jarvis, events = make_agent()
    jarvis.submit("en cours")
    assert wait_until(lambda: model.entered)
    jarvis.submit("x" * 300)
    assert len(of_kind(events, "queued")[0]["text"]) <= 80
    model.release("en cours")
    assert wait_until(lambda: not jarvis.busy)


# ---------------------------------------------------------------- carte en attente : remplacement

def _card_pending(monkeypatch, first="envoie le message", **config):
    fake = FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {first: [tool_call("read_screen"), tool_call("tap", index=2)],
                                      "regarde la météo": [say("Il fait beau.")]})
    jarvis, events = make_agent(**config)
    jarvis.submit(first)
    assert wait_until(lambda: jarvis.awaiting_confirmation)
    return fake, model, jarvis, events


@pytest.mark.unit
def test_new_request_while_a_card_waits_replaces_the_pending_request(monkeypatch):
    fake, model, jarvis, events = _card_pending(monkeypatch)
    jarvis.submit("regarde la météo")
    assert wait_until(lambda: "Il fait beau." in replies(events) and not jarvis.busy)
    assert fake.taps == []
    assert of_kind(events, "dropped") == [{"reason": "remplacee", "text": "envoie le message"}]
    assert "Arrêté." not in replies(events)  # la demande remplacée se tait
    assert model.calls.count("envoie le message") == 2  # jamais rappelée après le remplacement
    assert not of_kind(events, "queued")


@pytest.mark.unit
def test_a_verdict_given_through_submit_answers_the_card(monkeypatch):
    fake, model, jarvis, events = _card_pending(monkeypatch)
    jarvis.submit("oui")
    assert wait_until(lambda: fake.taps == [(100, 200)] and not jarvis.busy)
    assert not of_kind(events, "dropped") and not of_kind(events, "queued")


@pytest.mark.unit
def test_a_bare_agreement_neither_answers_nor_replaces_the_card(monkeypatch):
    fake, model, jarvis, events = _card_pending(monkeypatch)
    jarvis.submit("ok")
    assert jarvis.awaiting_confirmation and fake.taps == [] and not of_kind(events, "dropped")
    jarvis.stop()
    assert wait_until(lambda: not jarvis.busy)
    assert fake.taps == []


@pytest.mark.unit
def test_first_answer_wins_over_a_replacement(monkeypatch):
    fake, model, jarvis, events = _card_pending(monkeypatch)
    assert jarvis.answer_confirmation(jarvis.confirm_id, True)
    jarvis.submit("regarde la météo")
    assert wait_until(lambda: "Il fait beau." in replies(events) and not jarvis.busy)
    assert fake.taps == [(100, 200)] and not of_kind(events, "dropped")


@pytest.mark.unit
def test_replaced_card_is_journaled_without_execution(monkeypatch, tmp_path):
    fake = FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"envoie le message": [tool_call("read_screen"), tool_call("tap", index=2)]})
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_ALWAYS}
    j = journal.Journal(tmp_path / "journal", lambda: settings)
    events = []
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: events.append((kind, data)), journal_obj=j)
    jarvis.submit("envoie le message")
    assert wait_until(lambda: jarvis.awaiting_confirmation)
    jarvis.submit("regarde la météo")
    assert wait_until(lambda: not jarvis.busy and len(replies(events)) >= 2)
    lines = _journal_lines(tmp_path)
    assert fake.taps == []
    assert [line["answer"] for line in lines if line["kind"] == "carte"] == ["remplacee"]
    assert any(line["kind"] == "file" and line["event"] == "dropped" and line["reason"] == "remplacee"
               for line in lines)


# ---------------------------------------------------------------- abandon sans réponse

@pytest.mark.unit
def test_unanswered_card_is_dropped_with_a_short_sentence(monkeypatch):
    monkeypatch.setattr(agent_module, "CONFIRM_TIMEOUT_S", 0.2)
    fake, model, jarvis, events = _card_pending(monkeypatch)
    assert wait_until(lambda: not jarvis.busy, 3)
    assert of_kind(events, "dropped") == [{"reason": "sans_reponse", "text": "envoie le message"}]
    assert replies(events)[-1] == agent_module.NO_ANSWER_SPOKEN == "Sans réponse, j'abandonne."
    assert fake.taps == [] and model.calls == ["envoie le message", "envoie le message"]  # le modèle n'est plus rappelé


@pytest.mark.unit
def test_after_a_timeout_the_next_queued_request_runs(monkeypatch):
    monkeypatch.setattr(agent_module, "CONFIRM_TIMEOUT_S", 0.2)
    fake = FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {"envoie le message": [tool_call("read_screen"), tool_call("tap", index=2)],
                                      "regarde la météo": [say("Il fait beau.")]})
    model.hold("envoie le message")
    jarvis, events = make_agent()
    jarvis.submit("envoie le message")
    assert wait_until(lambda: model.entered)
    jarvis.submit("regarde la météo")  # mise en file AVANT la carte : elle attend son tour
    model.release("envoie le message")
    assert wait_until(lambda: "Il fait beau." in replies(events) and not jarvis.busy)
    assert fake.taps == []
    assert [d["reason"] for d in of_kind(events, "dropped")] == ["sans_reponse"]
    said = replies(events)
    assert said.index(agent_module.NO_ANSWER_SPOKEN) < said.index("Il fait beau.")


# ---------------------------------------------------------------- ordres d'arrêt

@pytest.mark.unit
def test_stop_order_cuts_the_current_request_and_keeps_the_queue(monkeypatch):
    fake = FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {"lis mes messages": [tool_call("read_screen"), say("Deux messages.")],
                                      "regarde la météo": [say("Il fait beau.")]})
    model.hold("lis mes messages")
    jarvis, events = make_agent()
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    jarvis.submit("regarde la météo")
    jarvis.submit("stop")
    assert jarvis.queue_size == 1
    model.release("lis mes messages")
    assert wait_until(lambda: "Il fait beau." in replies(events) and not jarvis.busy)
    assert FORMULAS & set(replies(events)) and "Arrêté." not in replies(events)
    assert "Deux messages." not in replies(events)
    assert fake.taps == []


@pytest.mark.unit
def test_cancel_all_empties_the_queue(monkeypatch, tmp_path):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    model.hold("lis mes messages")
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_ALWAYS}
    j = journal.Journal(tmp_path / "journal", lambda: settings)
    events = []
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: events.append((kind, data)), journal_obj=j)
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    jarvis.submit("regarde la météo")
    jarvis.submit("et le calendrier")
    jarvis.submit("Jarvis, annule tout")
    assert jarvis.queue_size == 0
    model.release("lis mes messages")
    assert wait_until(lambda: not jarvis.busy)
    assert model.calls == ["lis mes messages"]
    assert agent_module.CANCEL_ALL_SPOKEN in replies(events)
    assert any(line["kind"] == "file" and line["event"] == "videe" for line in _journal_lines(tmp_path))


@pytest.mark.unit
def test_stop_order_during_a_card_refuses_it(monkeypatch):
    fake, model, jarvis, events = _card_pending(monkeypatch)
    jarvis.submit("annule")
    assert wait_until(lambda: not jarvis.busy)
    assert fake.taps == [] and FORMULAS & set(replies(events)) and "Arrêté." not in replies(events)


@pytest.mark.unit
def test_cancel_all_between_two_queued_requests_is_still_spoken(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {"lis mes messages": [say("Deux messages.")]})
    jarvis, events = make_agent()
    between, resume = threading.Event(), threading.Event()
    original = jarvis._next_queued

    def paused_next():  # la demande en cours est finie, la suivante n'est pas encore prise
        between.set()
        resume.wait(5)
        return original()

    monkeypatch.setattr(jarvis, "_next_queued", paused_next)
    model.hold("lis mes messages")
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    jarvis.submit("regarde la météo")
    model.release("lis mes messages")
    assert between.wait(5)
    jarvis.submit("annule tout")
    resume.set()
    assert wait_until(lambda: not jarvis.busy)
    assert model.calls == ["lis mes messages"]
    assert replies(events)[-1] == agent_module.CANCEL_ALL_SPOKEN


@pytest.mark.unit
def test_cancel_all_before_the_first_request_starts_cancels_it(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    jarvis, events = make_agent()
    gate = threading.Event()
    original = jarvis.handle

    def late_handle(*args, **kwargs):  # le fil est parti mais la demande n'a pas encore commencé
        gate.wait(5)
        return original(*args, **kwargs)

    monkeypatch.setattr(jarvis, "handle", late_handle)
    jarvis.submit("lis mes messages")
    jarvis.submit("annule tout")
    gate.set()
    assert wait_until(lambda: not jarvis.busy)
    assert model.calls == []
    assert agent_module.CANCEL_ALL_SPOKEN in replies(events)


@pytest.mark.unit
@pytest.mark.parametrize("form,formulas", [
    ("monsieur", FORMULAS),
    ("madame", {"Compris, madame.", "Très bien, madame.", "À vos ordres, madame."}),
    ("aucune", {"Compris.", "Très bien.", "À vos ordres."}),
])
@pytest.mark.parametrize("text", ["Non, rien, oublie", "oublie", "laisse tomber"])
def test_an_abandon_to_a_free_agent_gets_a_short_formula_without_the_model(monkeypatch, form, formulas, text):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    jarvis, events = make_agent(address_form=form)
    jarvis.submit(text)
    kinds = [k for k, _ in events]
    assert kinds == ["reply", "idle"] and of_kind(events, "reply")[0]["text"] in formulas
    assert of_kind(events, "reply")[0]["expects_answer"] is False
    assert model.entered == [] and not jarvis.busy
    jarvis.submit("regarde la météo")  # la demande suivante n'est pas coupée
    assert wait_until(lambda: "Fait pour regarde la météo." in replies(events) and not jarvis.busy)


@pytest.mark.unit
def test_abandon_during_a_request_says_a_formula_and_cancel_all_keeps_its_phrase(monkeypatch):
    fake = FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {"lis mes messages": [tool_call("read_screen"), say("Deux messages.")]})
    model.hold("lis mes messages")
    jarvis, events = make_agent()
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    jarvis.submit("Non, rien, oublie")
    model.release("lis mes messages")
    assert wait_until(lambda: not jarvis.busy)
    assert FORMULAS & set(replies(events)) and "Arrêté." not in replies(events)
    assert "Deux messages." not in replies(events) and fake.taps == []
    # l'ordre ne reste pas posé : un arrêt par bouton garde « Arrêté. »
    jarvis.stop()
    jarvis.submit("regarde la météo")
    assert wait_until(lambda: not jarvis.busy)
    assert "Arrêté." not in replies(events) and replies(events)[-1] == "Fait pour regarde la météo."


@pytest.mark.unit
@pytest.mark.parametrize("text", ["non rien oublie", "oublie", "stop"])
def test_abandon_during_a_card_refuses_it_with_a_single_formula(monkeypatch, text):
    fake, model, jarvis, events = _card_pending(monkeypatch)
    before = len(replies(events))
    jarvis.submit(text)
    assert wait_until(lambda: not jarvis.busy)
    spoken = replies(events)[before:]
    assert fake.taps == [] and len(spoken) == 1 and spoken[0] in FORMULAS


@pytest.mark.unit
def test_the_stop_button_keeps_its_own_phrase(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {"lis mes messages": [say("Deux messages.")]})
    model.hold("lis mes messages")
    jarvis, events = make_agent()
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    jarvis.stop()
    model.release("lis mes messages")
    assert wait_until(lambda: not jarvis.busy)
    assert "Arrêté." in replies(events) and not FORMULAS & set(replies(events))


@pytest.mark.unit
def test_stop_order_to_a_free_agent_starts_nothing(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    jarvis, events = make_agent()
    jarvis.submit("stop")
    jarvis.submit("Jarvis, annule tout")
    time.sleep(0.1)
    assert model.entered == [] and not jarvis.busy
    assert of_kind(events, "idle")  # la page et l'app sortent de « réfléchit »
    jarvis.submit("regarde la météo")  # un arrêt resté en suspens ne coupe pas la demande suivante
    assert wait_until(lambda: "Fait pour regarde la météo." in replies(events) and not jarvis.busy)


# ---------------------------------------------------------------- sécurité : ordre lié à SA demande

@pytest.mark.unit
def test_explicit_order_of_a_queued_request_never_serves_the_running_one(monkeypatch):
    fake = FakePhone(monkeypatch)
    ordered_tap = tool_call("tap", index=2, user_ordered=True, order_quote="envoie le message à Plume")
    model = ScriptedLLM(monkeypatch, {"lis l'écran": [tool_call("read_screen"), ordered_tap]})
    model.hold("lis l'écran")
    jarvis, events = make_agent()
    jarvis.submit("lis l'écran")
    assert wait_until(lambda: model.entered)
    jarvis.submit("envoie le message à Plume")  # en file : son ordre ne vaut pas pour la demande en cours
    model.release("lis l'écran")
    assert wait_until(lambda: jarvis.awaiting_confirmation)
    assert fake.taps == [] and not of_kind(events, "auto")
    jarvis.answer_pending(False)
    assert wait_until(lambda: not jarvis.busy)


# ---------------------------------------------------------------- journal et mémoire

def _journal_lines(tmp_path):
    lines = []
    for path in sorted((tmp_path / "journal").glob("*.jsonl")):
        lines.extend(json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip())
    return lines


@pytest.mark.unit
def test_queue_events_are_journaled_redacted_and_each_request_is_its_own_turn(monkeypatch, tmp_path):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    model.hold("lis mes messages")
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_ALWAYS}
    j = journal.Journal(tmp_path / "journal", lambda: settings)
    events = []
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: events.append((kind, data)), journal_obj=j)
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    secret = "appelle le 0470 12 34 56 78 " + "z" * 200
    jarvis.submit(secret)
    model.release("lis mes messages")
    assert wait_until(lambda: not jarvis.busy and len(model.calls) == 2)
    lines = _journal_lines(tmp_path)
    queued = [line for line in lines if line["kind"] == "file" and line["event"] == "queued"]
    assert len(queued) == 1 and queued[0]["position"] == 1 and queued[0]["priority"] == "normale"
    assert len(queued[0]["text"]) <= 80 and "0470" not in queued[0]["text"]
    turns = [line["turn"] for line in lines if line["kind"] == "demande"]
    assert len(turns) == 2 and len(set(turns)) == 2


# ---------------------------------------------------------------- serveur

@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    server.save_config({**server.load_config(), "confirm_mode": policy.CONFIRM_ALWAYS, "deepseek_key": "k"})
    bus = server.EventBus()
    server.JarvisHandler.bus = bus
    server.JarvisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.JarvisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.JarvisHandler)  # port libre : 8765 peut être pris
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"]
    httpd.shutdown()
    httpd.server_close()


def request(path, key=None, body=None):
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                 data=None if body is None else json.dumps(body).encode(),
                                 method="GET" if body is None else "POST")
    if key:
        req.add_header("X-Jarvis-Key", key)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


@pytest.mark.integration
def test_events_report_the_queue_and_chat_queues_while_busy(srv, monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    model.hold("lis mes messages")
    agent = server.JarvisHandler.agent
    assert request("/api/events?since=0&wait=0", srv)[1]["queue"] == 0
    assert request("/api/chat", srv, {"text": "lis mes messages"})[0] == 202
    assert wait_until(lambda: model.entered)
    assert request("/api/chat", srv, {"text": "regarde la météo"})[0] == 202
    state = request("/api/events?since=0&wait=0", srv)[1]
    assert state["queue"] == 1 and state["busy"] is True
    assert any(e["type"] == "queued" and e["data"]["position"] == 1 for e in state["events"])
    model.release("lis mes messages")
    assert wait_until(lambda: not agent.busy and len(model.calls) == 2)
    assert request("/api/events?since=0&wait=0", srv)[1]["queue"] == 0


@pytest.mark.integration
def test_cancel_all_through_chat_during_a_card(srv, monkeypatch):
    fake = FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"envoie le message": [tool_call("read_screen"), tool_call("tap", index=2)]})
    agent = server.JarvisHandler.agent
    assert request("/api/chat", srv, {"text": "envoie le message"})[0] == 202
    assert wait_until(lambda: agent.awaiting_confirmation)
    status, body = request("/api/chat", srv, {"text": "annule tout"})
    assert status == 202 and body.get("stopped") is True
    assert wait_until(lambda: not agent.busy)
    assert fake.taps == [] and agent.queue_size == 0


@pytest.mark.integration
def test_stop_through_chat_to_a_free_agent_never_reaches_the_model(srv, monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    agent = server.JarvisHandler.agent
    assert request("/api/chat", srv, {"text": "stop"})[0] == 202
    time.sleep(0.1)
    assert model.entered == [] and not agent.busy
    assert any(e["type"] == "idle" for e in request("/api/events?since=0&wait=0", srv)[1]["events"])


@pytest.mark.integration
def test_wait_timeout_setting_over_http(srv):
    status, body = request("/api/settings", srv)
    assert status == 200 and body["settings"]["wait_timeout_s"] == 60
    assert request("/api/config", srv, {"wait_timeout_s": 10})[0] == 400
    status, body = request("/api/config", srv, {"wait_timeout_s": 90})
    assert status == 200 and body["settings"]["wait_timeout_s"] == 90


# ---------------------------------------------------------------- 1.66 : ordre de silence (cahier § 3.5, T3 et T4)

@pytest.mark.unit
@pytest.mark.parametrize("text,source", [("silence", "page"), ("silence", "voix"), ("tais-toi", "voix"),
                                         ("stop", "voix"), ("Non, rien, oublie", "voix")])
def test_t3_a_silence_or_a_spoken_stop_to_a_free_agent_says_nothing(monkeypatch, text, source):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    jarvis, events = make_agent()
    jarvis.submit(text, (), source)
    assert [k for k, _ in events] == ["idle"] and model.entered == [] and not jarvis.busy
    jarvis.submit("regarde la météo")   # la demande suivante n'est pas coupée
    assert wait_until(lambda: "Fait pour regarde la météo." in replies(events) and not jarvis.busy)


@pytest.mark.unit
def test_t3_a_typed_stop_and_cancel_all_keep_their_phrase_when_free(monkeypatch):
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {})
    jarvis, events = make_agent()
    jarvis.submit("stop", (), "page")
    assert replies(events)[0] in FORMULAS
    jarvis.submit("annule tout", (), "voix")
    assert len(replies(events)) == 1   # revue 1.66 : agent libre = file vide, « annule tout » ne dit rien (table § 3.5)


@pytest.mark.unit
@pytest.mark.parametrize("text,source", [("silence", "voix"), ("silence", "page"), ("stop", "voix")])
def test_t3_a_silence_during_a_request_stops_it_without_a_word_and_keeps_the_queue(monkeypatch, text, source):
    fake = FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {"lis mes messages": [say("Deux messages.")]})
    model.hold("lis mes messages")
    jarvis, events = make_agent()
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    jarvis.submit("regarde la météo")
    assert jarvis.queue_size == 1
    jarvis.submit(text, (), source)
    assert jarvis.queue_size == 1   # la file est gardée
    model.release("lis mes messages")
    assert wait_until(lambda: "Fait pour regarde la météo." in replies(events) and not jarvis.busy)
    assert replies(events) == ["Fait pour regarde la météo."]   # aucune formule, aucun « Arrêté. », « Deux messages. » non dit
    assert {"reason": "silence", "text": "lis mes messages"} in of_kind(events, "dropped")
    assert fake.taps == []


@pytest.mark.unit
def test_t3_a_typed_stop_and_the_stop_button_and_cancel_all_keep_their_phrases(monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {"lis mes messages": [say("Deux messages.")]})
    model.hold("lis mes messages")
    jarvis, events = make_agent()
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered)
    jarvis.submit("stop", (), "page")
    model.release("lis mes messages")
    assert wait_until(lambda: not jarvis.busy)
    assert replies(events)[-1] in FORMULAS and not of_kind(events, "dropped")
    model.hold("lis mes messages")
    model.scripts["lis mes messages"] = [say("Deux messages.")]
    jarvis.submit("lis mes messages")
    assert wait_until(lambda: model.entered.count("lis mes messages") == 2)
    jarvis.submit("annule tout", (), "voix")
    model.release("lis mes messages")
    assert wait_until(lambda: not jarvis.busy)
    assert replies(events)[-1] == agent_module.CANCEL_ALL_SPOKEN


@pytest.mark.unit
@pytest.mark.parametrize("source", ["voix", "page"])
def test_t4_a_silence_during_a_card_refuses_it_and_says_nothing(monkeypatch, source):
    fake, model, jarvis, events = _card_pending(monkeypatch)
    before = len(replies(events))
    jarvis.submit("silence", (), source)
    assert wait_until(lambda: not jarvis.busy)
    assert fake.taps == [] and replies(events)[before:] == []
    assert jarvis._confirm_answer is False
