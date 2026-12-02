"""1.63 : apprentissage du portrait (échéance, un calcul à la fois, modèle ou chiffres, journal sans texte)."""
import json
import logging
import threading
import time

import pytest

from jarvis import llm, style_learn, style_store

NOW = 1_764_500_000.0
GOOD = json.dumps({"lignes": ["Tu écris court et direct.", "Tu tutoies toujours tes proches.",
                              "Tu mets rarement un point final."]})
SECRET_WORDS = ["pizza", "banane", "voiture", "tracteur", "fenetre", "cuisine", "bateau", "montagne", "chapeau", "valise"]


def fill(store, register="ami", count=10):
    items = [(register, "salut on mange une %s ce soir" % SECRET_WORDS[i % 10] + " " * 0 + str(i)[:0], "sms", "", NOW - i)
             for i in range(count)]
    items = [(r, t.replace("ce soir", "ce soir ok" + "x" * i), s, k, ts) for (r, t, s, k, ts), i in zip(items, range(count))]
    return store.add_many(items)


@pytest.fixture
def store(tmp_path):
    return style_store.StyleStore(tmp_path / "style.json", lambda: {}, lambda: NOW)


@pytest.fixture
def fake(monkeypatch):
    calls = []
    state = {"raw": GOOD, "key": True, "sleep": 0.0, "error": None}

    def chat(config, messages, max_tokens=600):
        calls.append(messages)
        time.sleep(state["sleep"])
        if state["error"]:
            raise state["error"]
        return state["raw"]
    monkeypatch.setattr(llm, "chat_json_config", chat)
    monkeypatch.setattr(llm, "has_key", lambda config: state["key"])
    return calls, state


def test_due_rules():
    info = {"at": 0, "try": 0, "fresh": 0}
    assert style_learn.due(info, False, True, NOW) is True
    assert style_learn.due(info, False, False, NOW) is False
    assert style_learn.due({**info, "try": NOW - 23 * 3600}, False, True, NOW) is False
    assert style_learn.due({**info, "at": NOW, "fresh": 14}, True, True, NOW) is False
    assert style_learn.due({**info, "at": NOW, "fresh": 15}, True, True, NOW) is True
    old = NOW - 7 * 24 * 3600
    assert style_learn.due({"at": old, "try": old, "fresh": 0}, True, True, NOW) is False
    assert style_learn.due({"at": old, "try": old, "fresh": 1}, True, True, NOW) is True


def test_valid_answer_gives_a_model_portrait(store, fake):
    calls, _ = fake
    fill(store)
    result = style_learn.learn_once(store, lambda: {}, None, lambda: NOW)
    assert result["registres"] == 1 and result["modele"] == 2 and result["chiffres"] == 0   # + portrait général
    entry = store.portraits()["ami"]
    assert entry["how"] == "modele" and entry["n"] == 10 and len(calls) == 2 and "general" in store.portraits()
    assert store.learn_info()["at"] == int(NOW) and store.learn_info()["fresh"] == 0


@pytest.mark.parametrize("what", ["error", "json", "invalid", "nokey"])
def test_failures_fall_back_to_numbers(store, fake, what):
    calls, state = fake
    if what == "error":
        state["error"] = OSError("réseau")
    elif what == "json":
        state["raw"] = "pas du json"
    elif what == "invalid":
        state["raw"] = json.dumps({"lignes": ["court", "Tu écris court et direct.", "Tu tutoies toujours."]})
    else:
        state["key"] = False
    fill(store)
    result = style_learn.learn_once(store, lambda: {}, None, lambda: NOW)
    assert result["chiffres"] == 2 and store.portraits()["ami"]["how"] == "chiffres"
    assert store.portraits()["ami"]["l"]
    assert (len(calls) == 0) == (what == "nokey")   # registre + général


def test_slow_call_then_next_registers_without_new_call(store, fake, monkeypatch):
    calls, state = fake
    state["sleep"] = 0.6
    monkeypatch.setattr(style_learn, "CALL_WAIT_S", 0.2)
    fill(store, "pro")
    fill(store, "ami")
    result = style_learn.learn_once(store, lambda: {}, None, lambda: NOW)
    assert result["chiffres"] == 3 and len(calls) == 1   # pro, ami, général


def test_register_of_seven_texts_gets_no_portrait(store, fake):
    fill(store, "ami", 7)
    result = style_learn.learn_once(store, lambda: {}, None, lambda: NOW)
    assert (result or {}).get("registres", 0) == 0 and store.portraits() == {}


def test_off_mode_does_nothing(tmp_path, fake):
    calls, _ = fake
    off = style_store.StyleStore(tmp_path / "s.json", lambda: {"style_mode": "off"}, lambda: NOW)
    fill(off)
    assert style_learn.learn_once(off, lambda: {"style_mode": "off"}, None, lambda: NOW) is None and not calls


def test_two_concurrent_calls_make_one_computation(store, fake):
    calls, state = fake
    state["sleep"] = 0.4
    fill(store)
    results = []
    threads = [threading.Thread(target=lambda: results.append(style_learn.learn_once(store, lambda: {}, None, lambda: NOW)))
               for _ in range(2)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert len(calls) == 2 and sorted(r is None for r in results) == [False, True]


def test_second_try_within_24h_is_refused(store, fake):
    fill(store)
    assert style_learn.learn_once(store, lambda: {}, None, lambda: NOW)
    fill(store, "pro")   # nouveaux textes : un 2e essai à moins de 24 h reste refusé
    assert style_learn.learn_once(store, lambda: {}, None, lambda: NOW + 3600) is None


def test_log_has_no_text_nor_portrait_line(store, fake, caplog):
    fill(store)
    with caplog.at_level(logging.INFO, logger="jarvis.style"):
        style_learn.learn_once(store, lambda: {}, None, lambda: NOW)
    text = "\n".join(r.getMessage() for r in caplog.records)
    assert "portraits appris, 1 registres, un portrait général, 2 par le modèle" in text
    for word in ("salut", "Tu écris", "Tu tutoies", "pizza"):
        assert word not in text


def test_forget_during_the_call_writes_nothing(store, fake):
    calls, state = fake
    state["sleep"] = 0.4
    fill(store)
    out = []
    t = threading.Thread(target=lambda: out.append(style_learn.learn_once(store, lambda: {}, None, lambda: NOW)))
    t.start()
    time.sleep(0.15)
    store.forget_all()
    t.join()
    assert out == [None] and store.portraits() == {}


def test_loop_never_dies(store, monkeypatch):
    stop = threading.Event()
    seen = []

    def boom(*a, **k):
        seen.append(1)
        if len(seen) >= 2:
            stop.set()
        raise RuntimeError("x")
    monkeypatch.setattr(style_learn, "learn_once", boom)
    style_learn.loop(store, stop, lambda: {}, None, lambda: NOW, first_s=0.0, every_s=0.0)
    assert len(seen) >= 2
