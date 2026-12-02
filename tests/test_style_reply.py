"""1.35 : le style branché sur reply_message et send_sms (D4 à D7, D11). Textes et noms inventés, faux modèle."""
import dataclasses
import json
import logging
import threading
import time

import pytest

from clovis import agent_style, journal, llm, outbox, phone, style, style_store
from clovis import agent as agent_module
from tests.test_reply_capture import (SMS, WA, FakeApp, FakeLLM, briefing_of, fake_phone, fast_outbox,  # noqa: F401
                                      make_agent, phone_says_locked, tool_call, wait_until)

SLANG = ["wesh frr t'es où", "wesh j'arrive ouiii", "ok frr à ce soir 😂", "wesh tkt 😂", "j'arrive frr 🔥"]
NUMBER = "+32470112233"
BOOK = [{"name": "Quentin Lumbago", "number": NUMBER}]
ORIGINAL = "Je serai là ce soir"
FINAL = "wesh j'serai là ce soir frr"


class Rewriter:
    """Faux `llm.chat_json_config` : rend `draft`, ou une erreur, et note les appels (et l'ordre global)."""

    def __init__(self, monkeypatch, draft=FINAL, error=None, order=None):
        self.calls, self.draft, self.error, self.order = [], draft, error, order
        monkeypatch.setattr(llm, "chat_json_config", self.chat)

    def chat(self, config, messages, max_tokens=600):
        self.calls.append(messages)
        if self.order is not None:
            self.order.append("rewrite")
        if self.error:
            raise self.error
        return json.dumps({"text": self.draft})


def build(tmp_path, monkeypatch, examples=SLANG, register="inconnu", contacts=(), draft=FINAL, error=None, **config):
    sent = fake_phone(monkeypatch, contacts=contacts)
    clovis, events, settings = make_agent(**{"confirm_mode": "never", **config})
    store = style_store.StyleStore(tmp_path / "style.json", lambda: settings)
    for text in examples:
        store.add(register, text, "sms")
    clovis._style = store
    return clovis, events, sent, store, Rewriter(monkeypatch, draft, error)


def reply(monkeypatch, clovis, request="dis-lui que je serai là ce soir", text=ORIGINAL, name=""):
    fake = FakeLLM(monkeypatch, [tool_call("reply_message", name=name, text=text)])
    clovis.handle(request)
    return fake.results[-1] if fake.results else ""


def sms_briefing(clovis, **kwargs):
    clovis._briefing = briefing_of(package=SMS, number=NUMBER, **kwargs)


def test_rewrite_then_card_then_one_send_and_the_card_shows_the_final_text(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, confirm_mode="always")
    order = []
    model.order = order
    monkeypatch.setattr(phone, "send_sms", lambda number, text: (order.append("send"), sent["sms"].append((number, text))))
    emit = clovis._emit
    clovis._emit = lambda kind, data: (order.append(kind) if kind == "confirm" else None, emit(kind, data))[1]
    sms_briefing(clovis)
    FakeLLM(monkeypatch, [tool_call("reply_message", name="", text=ORIGINAL)])
    thread = threading.Thread(target=clovis.handle, args=("dis-lui que je serai là ce soir",))
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action"):
        thread.start()
        assert wait_until(lambda: clovis.awaiting_confirmation)
        card = [d for k, d in events if k == "confirm"][-1]
        assert FINAL in card["summary"] and ORIGINAL not in card["summary"]
        assert clovis.answer_confirmation(card["id"], True)
        thread.join(5)
    assert order == ["rewrite", "confirm", "send"]
    assert sent["sms"] == [(NUMBER, FINAL)] and len(model.calls) == 1
    assert store.is_own(style.fingerprint("", FINAL))
    assert [e for e in store.person_examples(style.person_key(
        agent_style.people.resolve("", NUMBER, "tel", None), NUMBER))] == []   # pas dicté : aucun exemple


def test_a_refused_card_sends_nothing(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, confirm_mode="always")
    sms_briefing(clovis)
    FakeLLM(monkeypatch, [tool_call("reply_message", name="", text=ORIGINAL)])
    thread = threading.Thread(target=clovis.handle, args=("dis-lui que je serai là ce soir",))
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action") as app:
        thread.start()
        assert wait_until(lambda: clovis.awaiting_confirmation)
        clovis.answer_pending(False)
        thread.join(5)
    assert sent["sms"] == [] and app.taken == []


def test_notification_channel_sends_the_final_text_once(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    clovis._briefing = briefing_of()
    with FakeApp(clovis.desk.outbox, lambda kind: "sent") as app:
        result = reply(monkeypatch, clovis)
    assert "Message envoyé" in result and [t["text"] for t in app.taken] == [FINAL] and sent["sms"] == []


def test_dictated_text_is_never_rewritten_then_becomes_an_example_after_success(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    clovis._briefing = briefing_of()
    with FakeApp(clovis.desk.outbox, lambda kind: "sent") as app:
        reply(monkeypatch, clovis, request="réponds : Je serai là ce soir", text=ORIGINAL)
    assert model.calls == [] and app.taken[0]["text"] == ORIGINAL
    assert [e["t"] for e in store.register_examples("inconnu") if e["s"] == "dicte"] == [ORIGINAL]


@pytest.mark.parametrize("status", ["error", "unknown"])
def test_no_example_after_an_uncertain_send(tmp_path, monkeypatch, status):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    clovis._briefing = briefing_of()
    with FakeApp(clovis.desk.outbox, lambda kind: status):
        result = reply(monkeypatch, clovis, request="réponds : Je serai là ce soir")
    assert "incertain" in result and store.counts()["inconnu"]["dicte"] == 0


def test_no_example_when_the_reply_is_held(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    phone_says_locked(monkeypatch)   # vraiment verrouillé : le pont refuse la lecture de l'écran
    clovis._briefing = briefing_of()
    with FakeApp(clovis.desk.outbox, lambda kind: "gone", locked=True):
        result = reply(monkeypatch, clovis, request="réponds : Je serai là ce soir")
    assert "retenue" in result and store.counts()["inconnu"]["dicte"] == 0
    assert [h.text for h in clovis.desk.held.pending()] == [ORIGINAL]


def test_indirect_speech_is_rewritten(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    clovis._briefing = briefing_of(package=SMS, number=NUMBER)
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action"):
        reply(monkeypatch, clovis, request="dis-lui que Je serai là ce soir")
    assert len(model.calls) == 1 and sent["sms"] == [(NUMBER, FINAL)]


def test_a_proposal_of_the_dossier_is_never_rewritten(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    # 1.76 (§ 2.3) : une proposition choisie part sans carte seulement si elle a été DITE à l'utilisateur
    clovis._briefing = dataclasses.replace(briefing_of(), proposals_spoken=True)
    with FakeApp(clovis.desk.outbox, lambda kind: "sent") as app:
        reply(monkeypatch, clovis, request="oui envoie", text="Oui, à demain.")   # 1.76 : phrase de choix reconnue
    assert model.calls == [] and app.taken[0]["text"] == "Oui, à demain."
    assert store.counts()["inconnu"]["dicte"] == 0


def test_need_register_once_per_person_then_the_unknown_register(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, register="ami", contacts=BOOK)
    sms_briefing(clovis)
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action") as app:
        first = reply(monkeypatch, clovis)
        assert "NEED_REGISTER" in first and "Quentin Lumbago, c'est pro, privé, ami ou amour ?" in first
        assert sent["sms"] == [] and app.taken == [] and model.calls == []
        second = reply(monkeypatch, clovis)
    assert "NEED_REGISTER" not in second and sent["sms"] == [(NUMBER, ORIGINAL)]   # lot « inconnu » vide : inchangé
    assert model.calls == []


def test_registered_person_gets_the_lot_of_the_register(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, register="ami", contacts=BOOK)
    key = style.person_key(agent_style.people.resolve("Quentin Lumbago", "", "x", BOOK), "")
    assert store.set_register(key, "ami")
    sms_briefing(clovis)
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action"):
        result = reply(monkeypatch, clovis)
    assert "NEED_REGISTER" not in result and sent["sms"] == [(NUMBER, FINAL)]
    assert "wesh frr t'es où" in model.calls[0][1]["content"]


def test_ask_register_off_never_asks(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, register="ami", contacts=BOOK,
                                               style_ask_register="off")
    sms_briefing(clovis)
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action"):
        result = reply(monkeypatch, clovis)
    assert "NEED_REGISTER" not in result and sent["sms"] == [(NUMBER, ORIGINAL)]


@pytest.mark.parametrize("kwargs", [{"error": llm.LLMError("panne")}, {"draft": "Je serai là ce soir à 19h"},
                                    {"draft": "Je serais ravi de venir"}, {"draft": ""}])
def test_model_failure_or_failed_guard_sends_the_original_normally(tmp_path, monkeypatch, kwargs):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, **kwargs)
    sms_briefing(clovis)
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action"):
        result = reply(monkeypatch, clovis)
    assert "envoyé" in result and sent["sms"] == [(NUMBER, ORIGINAL)]


def test_send_sms_tool_uses_the_same_path(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    fake = FakeLLM(monkeypatch, [tool_call("send_sms", number="+32471556677", text=ORIGINAL)])
    clovis.handle("envoie un sms à ce numéro pour dire que je serai là ce soir")
    assert sent["sms"] == [("+32471556677", FINAL)] and "SMS envoyé" in fake.results[-1]
    assert store.is_own(style.fingerprint("", FINAL))


def test_send_sms_dictated_stays_as_is(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    FakeLLM(monkeypatch, [tool_call("send_sms", number="+32471556677", text=ORIGINAL)])
    clovis.handle("envoie un sms au +32471556677 : Je serai là ce soir")
    assert model.calls == [] and sent["sms"] == [("+32471556677", ORIGINAL)]
    assert store.counts()["inconnu"]["dicte"] == 1


def test_gesture_fallback_carries_the_final_text(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, reply_when_locked="off")
    clovis._briefing = briefing_of()
    result = reply(monkeypatch, clovis)
    assert "open_app" in result and "Texte exact à taper : « %s »" % FINAL in result


def test_gesture_fallback_without_rewrite_is_the_old_instruction(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, reply_when_locked="off", examples=())
    clovis._briefing = briefing_of()
    result = reply(monkeypatch, clovis)
    assert "open_app" in result and "Texte exact" not in result


def test_empty_store_behaves_exactly_as_before(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, examples=(), contacts=BOOK)
    sms_briefing(clovis)
    contacts_calls = []
    monkeypatch.setattr(phone, "contacts", lambda: (contacts_calls.append(1), list(BOOK))[1])
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action"):
        result = reply(monkeypatch, clovis)
    assert "NEED_REGISTER" not in result and model.calls == [] and sent["sms"] == [(NUMBER, ORIGINAL)]
    runs = {}
    # 1.76 : les deux appels comparés sont des tours SANS lecture (dossier et historique du tour lu retirés) : la porte
    # de provenance ne joue pas, seul le magasin de style change
    clovis._briefing, clovis._history = None, []
    for label, store_in_use in (("avant", None), ("apres", store)):   # même appel, avec et sans magasin
        clovis._style = store_in_use
        contacts_calls.clear()
        FakeLLM(monkeypatch, [tool_call("send_sms", number="+32471556677", text=ORIGINAL)])
        clovis.handle("envoie un sms à ce numéro pour dire que je serai là")
        runs[label] = (sent["sms"][-1], len(contacts_calls))
    assert runs["avant"] == runs["apres"] == (("+32471556677", ORIGINAL), runs["avant"][1]) and model.calls == []


def test_style_off_changes_nothing(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, style_mode="off")
    sms_briefing(clovis)
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action"):
        reply(monkeypatch, clovis)
    assert model.calls == [] and sent["sms"] == [(NUMBER, ORIGINAL)]
    assert agent_style.tools(clovis) == [] and agent_style.system_extra(clovis) == ""


def test_prepare_twice_in_a_turn_rewrites_once(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    clovis._exchange, clovis._request_text = "t-1", "dis-lui que je serai là"
    first = agent_style.prepare(clovis, "Zoé", "+32471556677", WA, ORIGINAL, [])
    second = agent_style.prepare(clovis, "Zoé", "+32471556677", WA, ORIGINAL, [])
    assert first == second and first.restyled and first.text == FINAL and len(model.calls) == 1


def test_nothing_private_in_the_journal_or_the_logs(tmp_path, monkeypatch, caplog):
    caplog.set_level(logging.DEBUG)
    sent = fake_phone(monkeypatch, contacts=BOOK)
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": "never"}
    book = journal.Journal(tmp_path / "journal", lambda: settings)
    clovis = agent_module.Agent(lambda: settings, lambda kind, data: None, journal_obj=book)
    store = style_store.StyleStore(tmp_path / "style.json", lambda: settings)
    for text in SLANG:
        store.add("ami", text, "sms")
    clovis._style = store
    Rewriter(monkeypatch)
    sms_briefing(clovis)
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action"):
        reply(monkeypatch, clovis)             # NEED_REGISTER
        reply(monkeypatch, clovis)             # inconnu : lot vide
    store.add("inconnu", "wesh frr salut", "manuel")
    with FakeApp(clovis.desk.outbox, lambda kind: "no_action"):
        reply(monkeypatch, clovis)             # réécrit
    written = "".join(p.read_text(encoding="utf-8") for p in (tmp_path / "journal").glob("*.jsonl"))
    style_lines = "".join(line for line in written.splitlines(True) if '"kind": "style"' in line)
    style_logs = " ".join(r.getMessage() for r in caplog.records if r.name == "clovis.style")
    assert style_lines and style_logs
    for secret in ("wesh", "ouiii", "Quentin", "Lumbago", "serai", NUMBER, "470112233"):
        assert secret not in style_lines and secret not in style_logs, secret
    for secret in ("wesh", "ouiii", "j'serai"):   # ni un exemple ni le texte réécrit nulle part
        assert secret not in written and secret not in caplog.text, secret
