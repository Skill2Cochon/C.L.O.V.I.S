"""Croisement par personne (cahier 1.15 §6, décision 9) : identité, notes, bornes, vie privée de people.json."""
import json
import os
import time

import pytest

from jarvis import people

T0 = time.mktime((2026, 11, 14, 10, 0, 0, 0, 0, -1))
DAY = 86400
BOOK = [
    {"name": "Léa Martin", "number": "0470 11 22 33"},
    {"name": "Léa Martin", "number": "+32 2 345 67 89"},
    {"name": "Paul", "number": "0470 00 00 00"},
]


class Clock:
    def __init__(self, now=T0):
        self.now = now

    def __call__(self):
        return self.now


def make_store(tmp_path, clock=None, **config):
    settings = dict(config)
    return people.People(tmp_path / "people.json", lambda: settings, clock or Clock()), settings


def read(tmp_path):
    return json.loads((tmp_path / "people.json").read_text(encoding="utf-8"))


# ---------------------------------------------------------------- identité

def test_name_match_gives_stable_id_and_all_numbers():
    first = people.resolve("Léa Martin", "", "com.whatsapp", BOOK)
    assert first.known and first.name == "Léa Martin" and first.id.startswith("c:") and len(first.id) == 18
    assert set(first.numbers) == {"470112233", "223456789"}
    assert people.resolve("Léa Martin", "", "org.telegram.messenger", BOOK).id == first.id


def test_sms_number_and_whatsapp_name_give_the_same_person():
    by_number = people.resolve("0470 11 22 33", "470112233", "com.google.android.apps.messaging", BOOK)
    by_name = people.resolve("Léa Martin", "", "com.whatsapp", BOOK)
    by_call = people.resolve("", "223456789", "", BOOK)
    assert by_number.id == by_name.id == by_call.id and by_number.known


def test_name_counter_is_ignored_and_accents_too():
    assert people.resolve("lea martin (2 messages)", "", "com.whatsapp", BOOK).id == people.resolve(
        "Léa Martin", "", "com.whatsapp", BOOK).id


def test_two_contacts_with_the_same_name_merge():
    book = [{"name": "Jean", "number": "0470 00 00 01"}, {"name": "Jean", "number": "0470 00 00 02"}]
    assert people.resolve("Jean", "", "com.whatsapp", book).numbers == ("470000001", "470000002")


def test_unknown_person_is_app_and_plain_name_and_cannot_cross():
    ident = people.resolve("Zoé Inconnue", "", "com.whatsapp", BOOK)
    assert not ident.known and ident.id == "com.whatsapp|zoe inconnue" and ident.numbers == ()


def test_unknown_numeric_sender_never_puts_the_number_in_the_id():
    ident = people.resolve("+32 499 12 34 56", "499123456", "com.google.android.apps.messaging", BOOK)
    assert "499" not in ident.id and ident.name == "numéro inconnu" and not ident.known


def test_display_name():
    assert people.display_name("lea martin", "message", "", BOOK) == "Léa Martin"
    assert people.display_name("+32 499 12 34 56", "message", "499123456", BOOK) == "numéro inconnu"
    assert people.display_name("", "call", "", BOOK) == "numéro masqué"
    assert people.display_name("", "call", "499123456", BOOK) == "numéro inconnu"
    assert people.display_name("Zoé <<<x>>>", "message", "", None) == "Zoé «x»"


# ---------------------------------------------------------------- notes

def test_note_is_written_with_the_contract_shape(tmp_path):
    store, _ = make_store(tmp_path)
    ident = people.resolve("Léa Martin", "", "com.whatsapp", BOOK)
    stamp = store.add_note(ident, "WhatsApp", "Léa propose un café demain.", "livre")
    data = read(tmp_path)
    entry = data["people"][ident.id]
    assert data["version"] == 1 and entry["name"] == "Léa Martin" and set(entry["numbers"]) == set(ident.numbers)
    assert entry["notes"] == [{"t": stamp, "channel": "WhatsApp", "summary": "Léa propose un café demain.",
                               "outcome": "livre"}]
    assert list(entry["channels"]) == ["WhatsApp"] and entry["channels"]["WhatsApp"] == stamp


def test_summary_is_redacted_and_bounded(tmp_path):
    store, _ = make_store(tmp_path)
    ident = people.resolve("Paul", "", "com.whatsapp", BOOK)
    store.add_note(ident, "WhatsApp", "Son code est 482913 ou appelez 0470 11 22 33 " + "x" * 400, "annule")
    summary = read(tmp_path)["people"][ident.id]["notes"][0]["summary"]
    assert "482913" not in summary and "0470 11 22 33" not in summary and len(summary) <= 300


def test_outcome_must_be_known(tmp_path):
    store, _ = make_store(tmp_path)
    ident = people.resolve("Paul", "", "com.whatsapp", BOOK)
    assert store.add_note(ident, "WhatsApp", "x", "bizarre") is None
    assert not (tmp_path / "people.json").exists()


def test_at_most_twelve_notes_per_person(tmp_path):
    clock = Clock()
    store, _ = make_store(tmp_path, clock)
    ident = people.resolve("Paul", "", "com.whatsapp", BOOK)
    for number in range(15):
        clock.now += 1
        store.add_note(ident, "WhatsApp", "note %d" % number, "livre")
    notes = read(tmp_path)["people"][ident.id]["notes"]
    assert len(notes) == 12 and notes[0]["summary"] == "note 3" and notes[-1]["summary"] == "note 14"


def test_old_notes_expire_after_memory_days(tmp_path):
    clock = Clock()
    store, _ = make_store(tmp_path, clock, memory_days=2)
    ident = people.resolve("Paul", "", "com.whatsapp", BOOK)
    store.add_note(ident, "WhatsApp", "vieille", "livre")
    clock.now += 3 * DAY
    store.add_note(ident, "WhatsApp", "récente", "livre")
    assert [n["summary"] for n in read(tmp_path)["people"][ident.id]["notes"]] == ["récente"]


def test_old_notes_are_never_read_back_and_the_purge_clears_the_disk(tmp_path):
    # Relecture 1.15, défaut 5 : sans nouvelle note, une note trop vieille ne revient ni à l'enquête ni à recall.
    clock = Clock()
    store, settings = make_store(tmp_path, clock)
    paul = people.resolve("Paul", "", "com.whatsapp", BOOK)
    lea = people.resolve("Léa Martin", "", "com.whatsapp", BOOK)
    store.add_note(paul, "WhatsApp", "Paul demande le budget.", "livre")
    clock.now += 2 * DAY
    store.add_note(lea, "SMS", "Léa demande le budget aussi.", "livre")
    settings["memory_days"] = 1
    clock.now += DAY / 2
    assert store.get(paul.id) is None and len(store.get(lea.id)["notes"]) == 1
    lines = store.search("budget")
    assert len(lines) == 1 and "Léa" in lines[0]
    assert store.purge() is True and list(read(tmp_path)["people"]) == [lea.id]
    assert store.purge() is False


def test_purge_without_file_writes_nothing(tmp_path):
    store, _ = make_store(tmp_path)
    assert store.purge() is False and not (tmp_path / "people.json").exists()


def test_a_person_without_recent_note_disappears(tmp_path):
    clock = Clock()
    store, _ = make_store(tmp_path, clock, memory_days=2)
    store.add_note(people.resolve("Paul", "", "com.whatsapp", BOOK), "WhatsApp", "vieille", "livre")
    clock.now += 3 * DAY
    store.add_note(people.resolve("Léa Martin", "", "com.whatsapp", BOOK), "WhatsApp", "récente", "livre")
    assert len(read(tmp_path)["people"]) == 1


def test_at_most_500_people(tmp_path, monkeypatch):
    monkeypatch.setattr(people, "MAX_PEOPLE", 5)
    clock = Clock()
    store, _ = make_store(tmp_path, clock)
    for number in range(8):
        clock.now += 1
        store.add_note(people.resolve("Inconnu %d" % number, "", "com.whatsapp", []), "WhatsApp", "n", "livre")
    kept = read(tmp_path)["people"]
    assert len(kept) == 5 and "com.whatsapp|inconnu 7" in kept and "com.whatsapp|inconnu 0" not in kept
    assert people.MAX_PEOPLE == 5


def test_default_limit_is_500():
    import importlib
    assert importlib.reload(people).MAX_PEOPLE == 500


def test_cross_off_writes_nothing(tmp_path):
    store, _ = make_store(tmp_path, copilot_cross="off")
    assert store.add_note(people.resolve("Paul", "", "com.whatsapp", BOOK), "WhatsApp", "x", "livre") is None
    assert not (tmp_path / "people.json").exists()


def test_set_outcome_updates_the_note(tmp_path):
    store, _ = make_store(tmp_path)
    ident = people.resolve("Paul", "", "com.whatsapp", BOOK)
    stamp = store.add_note(ident, "WhatsApp", "x", "livre")
    assert store.set_outcome(ident.id, stamp, "repondu") is True
    assert read(tmp_path)["people"][ident.id]["notes"][0]["outcome"] == "repondu"
    assert store.set_outcome(ident.id, "2000-01-01T00:00:00", "repondu") is False
    assert store.set_outcome("inconnu", stamp, "repondu") is False
    assert store.set_outcome(ident.id, stamp, "bizarre") is False


def test_get_returns_a_copy_and_reload_survives_restart(tmp_path):
    store, _ = make_store(tmp_path)
    ident = people.resolve("Paul", "", "com.whatsapp", BOOK)
    store.add_note(ident, "WhatsApp", "x", "livre")
    got = store.get(ident.id)
    got["notes"].clear()
    assert len(store.get(ident.id)["notes"]) == 1
    again, _ = make_store(tmp_path)
    assert len(again.get(ident.id)["notes"]) == 1 and again.get("inconnu") is None


def test_corrupt_file_is_replaced_not_fatal(tmp_path):
    (tmp_path / "people.json").write_text("{pas du json", encoding="utf-8")
    store, _ = make_store(tmp_path)
    ident = people.resolve("Paul", "", "com.whatsapp", BOOK)
    assert store.get(ident.id) is None
    assert store.add_note(ident, "WhatsApp", "x", "livre")
    assert len(read(tmp_path)["people"]) == 1


@pytest.mark.skipif(os.name == "nt", reason="droits POSIX")
def test_file_is_private(tmp_path):
    store, _ = make_store(tmp_path)
    store.add_note(people.resolve("Paul", "", "com.whatsapp", BOOK), "WhatsApp", "x", "livre")
    assert (tmp_path / "people.json").stat().st_mode & 0o777 == 0o600


def test_search_finds_notes_by_name_or_summary_and_is_bounded(tmp_path):
    store, _ = make_store(tmp_path)
    lea = people.resolve("Léa Martin", "", "com.whatsapp", BOOK)
    for number in range(12):
        store.add_note(lea, "WhatsApp", "dossier du garage %d" % number, "livre")
    store.add_note(people.resolve("Paul", "", "com.whatsapp", BOOK), "SMS", "Paul demande le budget.", "annule")
    lines = store.search("lea")
    assert 0 < len(lines) <= 8 and all("Léa Martin" in line for line in lines)
    assert any("budget" in line for line in store.search("budget")) and store.search("zzz") == []
    assert store.search("") == []


def test_search_is_empty_when_cross_is_off(tmp_path):
    store, settings = make_store(tmp_path)
    store.add_note(people.resolve("Paul", "", "com.whatsapp", BOOK), "SMS", "Paul demande le budget.", "annule")
    settings["copilot_cross"] = "off"
    assert store.search("budget") == []
