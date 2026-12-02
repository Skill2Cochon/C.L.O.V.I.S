"""Accueil v2 (cahier 4.1, 4.2, 4.3, 8) : événement `intro` à la fin d'un tour, « bonjour » (moment c), livraisons du copilote,
signaux sans demande. Faux modèle, faux téléphone, aucun réseau."""
import json
import logging
import time

import pytest

from jarvis import agent_intro, intro, intro_store, notes
from tests.test_access import (Phone, answer_cards, contacts_refused, make_agent, scripted, screen, tool_call)

FIRST_DAY = "2026-11-26"   # installation neuve ancienne : les replis fixes valent


def build(monkeypatch, tmp_path, migrated=False, phone_kwargs=None, **settings):
    Phone(monkeypatch, screen("org.exemple.notes"), **(phone_kwargs or {}))
    jarvis, events, bridge, mono = make_agent(monkeypatch)
    config = jarvis._get_config()
    config.update({"onboarding_done": "on", **settings})
    store = intro_store.IntroStore(tmp_path / intro_store.FILE_NAME, jarvis._get_config)
    path = tmp_path / intro_store.FILE_NAME
    store.mutate(lambda led, today: (intro.empty(FIRST_DAY, migrated), None))
    jarvis.intro = store
    jarvis._notes = notes.NotesStore(tmp_path / "notes.json", jarvis._get_config)
    return jarvis, events, store, path


def intro_events(events):
    return [data for kind, data in events if kind == "intro"]


def test_first_voice_request_raises_one_intro_event_after_the_final_reply(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    scripted(monkeypatch, [])
    jarvis.handle("salut", source="voix")
    kinds = [kind for kind, _ in events]
    assert intro_events(events) == [{"id": "voiceprint", "voice": True, "exchange": jarvis._turn}]
    assert kinds.index("intro") > kinds.index("reply")   # après le `reply` final du tour
    assert type(jarvis._turn) is int
    assert store.snapshot()["pending"]["id"] == "voiceprint"


def test_a_written_request_without_signal_raises_nothing_and_voice_is_false_for_the_page(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    scripted(monkeypatch, [])
    jarvis.handle("salut", source="page")
    assert intro_events(events) == []
    jarvis.handle("regarde mon agenda", source="page")
    assert intro_events(events) == [{"id": "google", "voice": False, "exchange": jarvis._turn}]


def test_no_new_card_while_one_waits_and_two_a_day_at_most(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    scripted(monkeypatch, [])
    jarvis.handle("mon agenda")
    assert len(intro_events(events)) == 1
    jarvis.handle("mon drive")
    assert len(intro_events(events)) == 1   # la première attend : jamais deux en attente
    for item in ("google", "drive"):
        store.mutate(lambda led, today, i=item: (intro.mark_shown(intro.propose(led, i, False, 1, 1.0), i)[0], None))
    jarvis.handle("tous les jours à huit heures")
    assert len(intro_events(events)) == 1   # deux montrées aujourd'hui : plus rien
    assert store.snapshot()["shown_today"] == 2


def test_a_server_made_request_or_an_open_welcome_raises_no_card(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    scripted(monkeypatch, [])
    jarvis.handle("mon agenda", disk_text="[demande du serveur]")   # demande créée par le serveur : aucune carte
    assert intro_events(events) == []
    jarvis._get_config()["onboarding_done"] = "off"   # accueil plein écran ouvert : aucune carte
    jarvis.handle("mon agenda")
    assert intro_events(events) == []


def test_an_access_card_turn_raises_no_presentation_and_marks_the_day(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path, phone_kwargs={"contacts": contacts_refused()})
    scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    answer_cards(jarvis, events, [False])
    jarvis.handle("trouve Zorbanette dans mon agenda", source="voix")
    assert intro_events(events) == []
    led = store.snapshot()
    assert led["access_today"] is True and led["pending"] is None


def test_the_day_with_an_access_card_allows_a_single_presentation(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    store.mutate(lambda led, today: (intro.note_access_card(led), None))
    scripted(monkeypatch, [])
    jarvis.handle("mon agenda")
    assert len(intro_events(events)) == 1
    store.mutate(lambda led, today: (intro.mark_shown(led, "google")[0], None))
    jarvis.handle("mon drive")
    assert len(intro_events(events)) == 1


def test_notes_first_write_raises_the_notes_card_but_a_read_does_not(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    scripted(monkeypatch, [tool_call("notes", action="list")])
    jarvis.handle("liste mes notes")
    assert intro_events(events) == []
    scripted(monkeypatch, [tool_call("notes", action="write_note", name="Courses", text="du lait")])
    jarvis.handle("note du lait dans courses")
    assert [e["id"] for e in intro_events(events)] == ["notes"]


def test_the_style_flag_and_the_plain_card_flag_come_from_the_turn(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    scripted(monkeypatch, [])
    original = jarvis.handle

    def handle_with_style(text, *args, **kwargs):
        jarvis._style_rewrote = True   # `agent_style._prepare` pose ce drapeau pendant le tour
        return original(text, *args, **kwargs)

    jarvis.handle = handle_with_style
    jarvis.handle("écris à Sam")
    assert intro_events(events) == []   # le drapeau est remis à zéro au début du tour : un drapeau posé AVANT ne compte pas


def test_a_plain_confirmation_card_is_the_signal_of_the_confirm_card(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path, confirm_mode="always")
    scripted(monkeypatch, [tool_call("send_sms", number="+32475123456", text="Salut")])
    answer_cards(jarvis, events, [False])
    jarvis.handle("envoie un sms")
    assert [e["id"] for e in intro_events(events)] == ["confirm"]


def test_restyled_message_raises_the_style_card(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    scripted(monkeypatch, [])
    real_begin = agent_intro.begin_turn

    def begin_then_flag(agent, text, attached):
        real_begin(agent, text, attached)
        agent._style_rewrote = True   # comme `agent_style._prepare` au milieu du tour

    monkeypatch.setattr(agent_intro, "begin_turn", begin_then_flag)
    jarvis.handle("écris à Sam")
    assert [e["id"] for e in intro_events(events)] == ["style"]


def test_the_ledger_holds_no_text_after_a_turn(monkeypatch, tmp_path):
    jarvis, events, store, path = build(monkeypatch, tmp_path)
    scripted(monkeypatch, [])
    jarvis.handle("regarde l'agenda de Zorbanette, numéro 0475 12 34 56", source="voix")
    saved = path.read_text(encoding="utf-8")
    assert "Zorbanette" not in saved and "0475" not in saved and "agenda" not in saved
    assert json.loads(saved)["pending"]["exchange"] == jarvis._turn


# ---------------------------------------------------------------- signaux sans demande

def test_second_wake_delivery_raises_the_parle_card_once(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    agent_intro.note_wake_delivery(jarvis)
    assert intro_events(events) == []
    agent_intro.note_wake_delivery(jarvis)
    assert intro_events(events) == [{"id": "parle", "voice": True, "exchange": jarvis._turn}]
    agent_intro.note_wake_delivery(jarvis)
    assert len(intro_events(events)) == 1 and store.snapshot()["parle_wake"] == 2


def test_speaker_check_only_on_a_missing_check_never_on_a_refusal_and_once_a_day(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    agent_intro.note_locked_read(jarvis, "refus")
    agent_intro.note_locked_read(jarvis, "jamais")
    assert store.snapshot()["held"] == []
    agent_intro.note_locked_read(jarvis, "controle_eteint")
    assert store.snapshot()["held"] == ["speaker_check"]
    store.mutate(lambda led, today: (intro.mark_shown(intro.propose(led, "speaker_check", False, 0, 1.0),
                                                       "speaker_check")[0], None))
    agent_intro.note_locked_read(jarvis, "controle_eteint")
    assert store.snapshot()["held"] == []   # montrée : plus de signal


def test_speaker_check_signal_is_not_repeated_the_same_day(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    agent_intro.note_locked_read(jarvis, "controle_eteint")
    store.mutate(lambda led, today: ({**led, "held": []}, None))
    agent_intro.note_locked_read(jarvis, "controle_eteint")
    assert store.snapshot()["held"] == []   # une fois par jour au plus


def test_unknown_package_holds_notif_levels_without_keeping_the_package(monkeypatch, tmp_path):
    jarvis, events, store, path = build(monkeypatch, tmp_path)
    known = next(iter(jarvis._get_config().get("notif_levels", {"com.whatsapp": "important"})))
    jarvis._get_config()["notif_levels"] = {known: "important"}
    agent_intro.note_unknown_package(jarvis, known)
    assert store.snapshot()["held"] == []
    agent_intro.note_unknown_package(jarvis, "org.exemple.inconnu")
    assert store.snapshot()["held"] == ["notif_levels"]
    assert "org.exemple" not in path.read_text(encoding="utf-8")


def test_signals_do_nothing_while_the_welcome_is_open(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path, onboarding_done="off")
    agent_intro.note_locked_read(jarvis, "controle_eteint")
    agent_intro.note_wake_delivery(jarvis)
    agent_intro.note_wake_delivery(jarvis)
    assert store.snapshot()["held"] == [] and intro_events(events) == []


def test_after_turn_never_raises(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    monkeypatch.setattr(agent_intro, "facts", lambda agent: 1 / 0)
    scripted(monkeypatch, [])
    jarvis.handle("salut", source="voix")   # la panne du second accueil ne change ni la réponse ni l'état
    assert any(kind == "reply" for kind, _ in events) and intro_events(events) == []


# ---------------------------------------------------------------- « bonjour » (moment c)

def test_bonjour_alone_judged_after_the_topo_without_the_agent(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    agent_intro.after_bonjour(jarvis, "Bonjour", "voix")
    assert intro_events(events) == [{"id": "drive", "voice": True, "exchange": jarvis._turn}]
    agent_intro.after_bonjour(jarvis, "bonjour tout le monde", "voix")   # pas réduit à « bonjour » : rien
    assert len(intro_events(events)) == 1


def test_bonjour_with_the_drive_before_noon_proposes_the_topo_card(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    monkeypatch.setattr(agent_intro, "facts", lambda agent: intro.Facts(drive_granted=True, hour=8))
    agent_intro.after_bonjour(jarvis, "bonjour", "page")
    assert intro_events(events) == [{"id": "topo", "voice": False, "exchange": jarvis._turn}]


def test_the_two_cards_of_a_day_apply_to_bonjour_too(monkeypatch, tmp_path):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    store.mutate(lambda led, today: ({**led, "shown_today": 2}, None))
    agent_intro.after_bonjour(jarvis, "bonjour", "voix")
    assert intro_events(events) == []


def test_logs_carry_ids_only(monkeypatch, tmp_path, caplog):
    jarvis, events, store, _ = build(monkeypatch, tmp_path)
    scripted(monkeypatch, [])
    with caplog.at_level(logging.INFO, logger="jarvis.intro"):
        jarvis.handle("regarde mon agenda de Zorbanette")
    assert "accueil : carte google proposée" in caplog.text and "Zorbanette" not in caplog.text
