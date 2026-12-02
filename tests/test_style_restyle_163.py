"""1.63 : le portrait sert à la réécriture ; sans portrait rien ne change ; un texte dicté n'est jamais réécrit."""
import json

import pytest

from jarvis import llm, style, style_portrait, style_restyle
from tests.test_style_reply import FINAL, ORIGINAL, SLANG, build, reply, sms_briefing
from tests.test_style_restyle import CONFIG, TEXT, FakeModel, batch_of, free_lock  # noqa: F401
from tests.test_reply_capture import FakeApp, briefing_of

PORTRAIT = "Tu écris court / Tu tutoies / Tu finis souvent par un émoji"


@pytest.mark.parametrize("mode", ["exemples", "profil"])
def test_empty_portrait_gives_the_same_messages_as_before(mode):
    batch = batch_of()
    assert style_restyle.build_messages(TEXT, batch, "ab12cd34", mode, "") == \
        style_restyle.build_messages(TEXT, batch, "ab12cd34", mode)
    assert "Portrait" not in json.dumps(style_restyle.build_messages(TEXT, batch, "ab12cd34", mode))


@pytest.mark.parametrize("mode", ["exemples", "profil"])
def test_portrait_rule_in_system_and_line_right_after_the_profile(mode):
    system, user = [m["content"] for m in style_restyle.build_messages(TEXT, batch_of(), "ab12cd34", mode, PORTRAIT)]
    assert style_restyle.PORTRAIT_RULE.replace("{nonce}", "ab12cd34") in system
    lines = user.split("\n")
    at = next(i for i, line in enumerate(lines) if line.startswith("Profil : "))
    assert lines[at + 1] == "<<<PORTRAIT-ab12cd34>>>" and lines[at + 2] == "Portrait : " + PORTRAIT
    assert lines[at + 3] == "<<<FIN-PORTRAIT-ab12cd34>>>" and lines[at + 4].startswith("<<<TEXTE-")


def test_portrait_line_is_bounded():
    user = style_restyle.build_messages(TEXT, batch_of(), "ab12cd34", "exemples", "x " * 450)[1]["content"]
    line = next(l for l in user.split("\n") if l.startswith("Portrait : "))
    assert len(line) <= len("Portrait : ") + style_portrait.PROMPT_MAX == 611


def test_restyle_passes_the_portrait_to_the_model(monkeypatch):
    fake = FakeModel(monkeypatch, json.dumps({"text": "wesh j'arrive ce soir frr"}))
    assert style_restyle.restyle(CONFIG, TEXT, batch_of(), TEXT, PORTRAIT)[1] == "ok"
    assert "Portrait : " + PORTRAIT in fake.calls[0][0][1]["content"]


def test_empty_batch_with_a_portrait_leaves_the_text_alone(monkeypatch):
    fake = FakeModel(monkeypatch, json.dumps({"text": "autre"}))
    empty = style.Batch(register="ami")
    assert style_restyle.restyle(CONFIG, TEXT, empty, TEXT, PORTRAIT) == (TEXT, "sans_lot") and fake.calls == []


def _with_portrait(store):
    gen = store.begin_learn(1.0)
    store.set_portraits({"inconnu": {"l": ["Tu écris court."], "n": 9, "at": 1, "how": "chiffres"}}, gen)


def test_agent_sends_the_portrait_to_the_rewrite(tmp_path, monkeypatch):
    jarvis, events, sent, store, model = build(tmp_path, monkeypatch)
    _with_portrait(store)
    jarvis._briefing = briefing_of()
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent"):
        reply(monkeypatch, jarvis)
    assert model.calls and "Portrait : Tu écris court." in model.calls[0][1]["content"]


def test_dictated_text_is_never_rewritten_even_with_a_portrait(tmp_path, monkeypatch):
    jarvis, events, sent, store, model = build(tmp_path, monkeypatch)
    _with_portrait(store)
    jarvis._briefing = briefing_of()
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent") as app:
        reply(monkeypatch, jarvis, request="réponds : Je serai là ce soir", text=ORIGINAL)
    assert model.calls == [] and app.taken[0]["text"] == ORIGINAL
