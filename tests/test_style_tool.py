"""1.35 : l'outil `style` (set_register, add_example, status) et ses gardes (D9). Textes et noms inventés."""
import json

import pytest

from jarvis import agent as agent_module
from jarvis import agent_style, journal, phone, style, style_store
from tests.test_budget import T0, Clock, ListPhone, scripted, tool_call

BOOK = [{"name": "Quentin Lumbago", "number": "+32470112233"}]


def make(tmp_path, monkeypatch, **config):
    clock = Clock()
    settings = {"deepseek_key": "k", "portal_token": "t", **config}
    book = journal.Journal(tmp_path / "journal", lambda: settings, clock)
    store = style_store.StyleStore(tmp_path / "data" / style.FILE_NAME, lambda: settings, clock)
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: None, clock, journal_obj=book)
    jarvis._style = store
    monkeypatch.setattr(phone, "contacts", lambda: list(BOOK))
    return jarvis, book, store, clock


def style_call(call_id="s1", **args):
    return tool_call(agent_style.TOOL_NAME, call_id, **args)


def say(monkeypatch, jarvis, request, script, **kwargs):
    seen = []
    scripted(monkeypatch, script, seen)
    jarvis.handle(request, **kwargs)
    return [m["content"] for m in seen[-1] if m.get("role") == "tool"] if seen else []


def quentin_key():
    return style.person_key(agent_style.people.resolve("Quentin Lumbago", "", "x", BOOK), "")


def journal_text(book):
    path = book.file_for(T0)
    return path.read_text(encoding="utf-8") if path.exists() else ""


# ---------------------------------------------------------------- set_register

def test_set_register_with_the_name_and_a_word_of_the_register(tmp_path, monkeypatch):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    store.add("", "salut toi", "sms", quentin_key())
    out = say(monkeypatch, jarvis, "Quentin Lumbago, c'est un ami", [
        style_call(action="set_register", contact="Quentin", register="ami"), {"role": "assistant", "content": "Noté."}])
    assert out == ["Registre enregistré : ami."]
    assert store.register_of(quentin_key()) == "ami" and [e["t"] for e in store.register_examples("ami")] == ["salut toi"]


@pytest.mark.parametrize("request_text, contact, register, why", [
    ("c'est un ami", "Quentin", "ami", "le nom du contact n'est pas dans la demande"),
    ("Quentin c'est quelqu'un", "Quentin", "ami", "aucun mot du registre"),
    ("Quentin n'est pas un ami", "Quentin", "ami", "registre nié"),
    ("Quentin c'est un pote", "Quentin", "pro", "mauvais registre"),
    ("Quentin c'est un ami", "Quentin", "copain", "registre invalide"),
])
def test_set_register_refusals(tmp_path, monkeypatch, request_text, contact, register, why):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    out = say(monkeypatch, jarvis, request_text, [style_call(action="set_register", contact=contact, register=register)])
    assert out and out[0].startswith("Refusé") and store.register_of(quentin_key()) == "", why


def test_set_register_unknown_to_the_book_is_already_the_unknown_register(tmp_path, monkeypatch):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    out = say(monkeypatch, jarvis, "Zoé Fantôme, c'est une amie", [
        style_call(action="set_register", contact="Zoé Fantôme", register="ami")])
    assert "registre inconnu" in out[0] and store.person_count() == 0


def test_the_answer_to_a_pending_question_needs_no_name(tmp_path, monkeypatch):
    jarvis, book, store, clock = make(tmp_path, monkeypatch)
    jarvis._style_pending = {quentin_key(): ("Quentin Lumbago", clock())}
    out = say(monkeypatch, jarvis, "Ami", [style_call(action="set_register", contact="Quentin Lumbago", register="ami")])
    assert out == ["Registre enregistré : ami. Renvoie le message."] and store.register_of(quentin_key()) == "ami"
    assert jarvis._style_pending == {}


def test_a_stale_question_no_longer_counts(tmp_path, monkeypatch):
    jarvis, book, store, clock = make(tmp_path, monkeypatch)
    jarvis._style_pending = {quentin_key(): ("Quentin Lumbago", clock() - agent_style.PENDING_S - 1)}
    out = say(monkeypatch, jarvis, "Ami", [style_call(action="set_register", contact="Quentin Lumbago", register="ami")])
    assert out[0].startswith("Refusé") and store.register_of(quentin_key()) == ""


def test_refused_in_a_turn_created_by_the_server(tmp_path, monkeypatch):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    out = say(monkeypatch, jarvis, "Quentin Lumbago, c'est un ami", [
        style_call(action="set_register", contact="Quentin", register="ami")], disk_text="[demande du serveur]")
    assert out[0].startswith("Refusé") and store.person_count() == 0


def test_refused_after_the_turn_read_the_screen_or_a_notification(tmp_path, monkeypatch):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    ListPhone(monkeypatch)
    monkeypatch.setattr(phone, "contacts", lambda: list(BOOK))
    out = say(monkeypatch, jarvis, "Quentin Lumbago, c'est un ami", [
        tool_call("read_screen", "r1"), style_call("s1", action="set_register", contact="Quentin", register="ami")])
    assert out[-1].startswith("Refusé") and store.person_count() == 0
    monkeypatch.setattr(phone, "notifications", lambda: [{"packageName": "com.whatsapp", "title": "x", "content": "y"}])
    out = say(monkeypatch, jarvis, "Quentin Lumbago, c'est un ami", [
        tool_call("list_notifications", "n1"), style_call("s2", action="set_register", contact="Quentin", register="ami")])
    assert out[-1].startswith("Refusé") and store.person_count() == 0


def test_two_refusals_at_most_per_request(tmp_path, monkeypatch):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    bad = [style_call("s%d" % i, action="set_register", contact="Quentin" + "e" * i, register="ami") for i in range(3)]
    out = say(monkeypatch, jarvis, "c'est un ami", bad)
    assert [o.startswith("Refusé") for o in out[:2]] == [True, True] and "deux refus" in out[-1]


# ---------------------------------------------------------------- add_example

def test_add_example_dictated_word_for_word(tmp_path, monkeypatch):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    out = say(monkeypatch, jarvis, "garde cet exemple pour mes amis : wesh frr t'es où", [
        style_call(action="add_example", register="ami", text="wesh frr t'es où")])
    assert out == ["Exemple gardé (ami)."] and store.manual()["ami"] == ["wesh frr t'es où"]
    written = journal_text(book)
    assert "wesh" not in written and "demande de note, non journalisée" in written
    assert jarvis._read_data is False


@pytest.mark.parametrize("request_text, register, text", [
    ("garde un exemple pour mes amis", "ami", "wesh frr t'es où"),                           # pas dans la demande
    ("garde cet exemple : wesh frr t'es où", "ami", "wesh frr t'es la"),                      # pas mot pour mot
    ("garde cet exemple : mon mot de passe est zorblax42", "ami", "mon mot de passe est zorblax42"),   # secret
    ("garde cet exemple : wesh frr", "copain", "wesh frr"),                                   # registre invalide
    ("garde cet exemple : a", "ami", "a"),                                                    # trop court
])
def test_add_example_refusals(tmp_path, monkeypatch, request_text, register, text):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    out = say(monkeypatch, jarvis, request_text, [style_call(action="add_example", register=register, text=text)])
    assert out[0].startswith("Refusé") and store.total() == 0


def test_add_example_after_que_is_accepted(tmp_path, monkeypatch):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    out = say(monkeypatch, jarvis, "retiens que wesh frr t'es où est un exemple pour mes amis", [
        style_call(action="add_example", register="ami", text="wesh frr t'es où")])
    assert out == ["Exemple gardé (ami)."]


def test_add_example_refused_during_a_dossier_or_after_reading(tmp_path, monkeypatch):
    jarvis, book, store, clock = make(tmp_path, monkeypatch)
    from tests.test_reply_capture import briefing_of
    jarvis._briefing = briefing_of(now=clock())
    out = say(monkeypatch, jarvis, "garde cet exemple : wesh frr t'es où", [
        style_call(action="add_example", register="ami", text="wesh frr t'es où")])
    assert out[0].startswith("Refusé") and store.total() == 0
    jarvis._briefing = None
    ListPhone(monkeypatch)
    out = say(monkeypatch, jarvis, "garde cet exemple : wesh frr t'es où", [
        tool_call("read_screen", "r1"), style_call("s1", action="add_example", register="ami", text="wesh frr t'es où")])
    assert out[-1].startswith("Refusé") and store.total() == 0


# ---------------------------------------------------------------- status, journal, offre

def test_status_gives_numbers_only(tmp_path, monkeypatch):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    store.add("ami", "wesh frr t'es où", "sms")
    store.set_register("pk", "pro")
    out = say(monkeypatch, jarvis, "où en est mon style", [style_call(action="status")])
    assert out == ["Exemples gardés : professionnel 0, privé 0, ami 1, amoureux 0, inconnu 0. Personnes classées : 1."]
    assert "wesh" not in out[0]


def test_journal_lines_have_no_name_and_no_text(tmp_path, monkeypatch):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    say(monkeypatch, jarvis, "Quentin Lumbago, c'est un ami", [
        style_call(action="set_register", contact="Quentin", register="ami"), {"role": "assistant", "content": "ok"}])
    lines = [json.loads(line) for line in journal_text(book).splitlines()]
    assert [(l["kind"], l["event"], l["status"]) for l in lines if l["kind"] == "style"] == [("style", "set_register", "ok")]
    gestures = [l for l in lines if l["kind"] == "geste" and l["tool"] == "style"]
    assert gestures and json.loads(gestures[0]["args"]) == {"action": "set_register"}


def test_tool_and_section_are_offered_only_when_style_is_on(tmp_path, monkeypatch):
    jarvis, book, store, _ = make(tmp_path, monkeypatch)
    assert [t["function"]["name"] for t in agent_style.tools(jarvis)] == ["style"]
    assert agent_style.system_extra(jarvis) == "\n\n" + agent_style.SECTION and len(agent_style.SECTION) <= 560
    off, _, _, _ = make(tmp_path / "x", monkeypatch, style_mode="off")
    assert agent_style.tools(off) == [] and agent_style.system_extra(off) == ""
    out = say(monkeypatch, off, "Quentin Lumbago, c'est un ami", [
        style_call(action="set_register", contact="Quentin", register="ami")])
    assert out and out[0].startswith("Erreur : outil inconnu")
