"""1.35 : récolte des SMS ENVOYÉS (D3a). Textes et numéros inventés, aucun téléphone."""
import logging
import re
import threading
import time

import pytest

from jarvis import people, phone, style, style_harvest, style_store

T0 = time.mktime((2026, 11, 19, 10, 0, 0, 0, 0, -1))
BOOK = [{"name": "Quentin Lumbago", "number": "+32470112233"}]
NUMBER = "0470112233"
STRANGER = "+32471556677"


def row(kind="sent", address=NUMBER, body="wesh frr j'arrive", received="2026-11-18 21:05:00", **extra):
    return {"_id": 1, "address": address, "body": body, "number": address, "read": 1, "received": received,
            "threadid": 3, "type": kind, "sender": "You", **extra}


def make_store(tmp_path, **config):
    return style_store.StyleStore(tmp_path / "style.json", lambda: config, lambda: T0)


def serve_rows(monkeypatch, rows):
    monkeypatch.setattr(phone, "sms_list", lambda limit=50: list(rows))


def test_only_sent_messages_are_kept(tmp_path, monkeypatch):
    store = make_store(tmp_path)
    serve_rows(monkeypatch, [row("inbox", body="message reçu"), row("outbox", body="en attente"),
                             row("failed", body="raté"), row("draft", body="brouillon"), row("queued", body="file"),
                             row("sent", body="wesh frr j'arrive"), row("SENT", body="ok à ce soir")])
    assert style_harvest.harvest_once(store, lambda: BOOK, lambda: T0) == (2, 2, 1)
    texts = {e["t"] for e in store.person_examples(style.person_key(people.resolve("", NUMBER, "tel", BOOK), NUMBER))}
    assert texts == {"wesh frr j'arrive", "ok à ce soir"}
    assert "message reçu" not in str(store._view())


def test_short_codes_groups_and_secrets_are_not_kept(tmp_path, monkeypatch):
    store = make_store(tmp_path)
    serve_rows(monkeypatch, [row(address="1234"), row(address="Proximus"), row(address="+32470112233,+32470998877"),
                             row(body="mon mot de passe est zorblax42"), row(body="x"), row(body="y" * 301),
                             row(body="appelle le 0470123456")])
    assert style_harvest.harvest_once(store, lambda: BOOK, lambda: T0)[1] == 0
    assert store.total() == 0


def test_known_person_goes_unsorted_or_to_their_register_and_a_stranger_to_unknown(tmp_path, monkeypatch):
    store = make_store(tmp_path)
    serve_rows(monkeypatch, [row(body="salut toi"), row(address=STRANGER, body="bonjour monsieur")])
    style_harvest.harvest_once(store, lambda: BOOK, lambda: T0)
    assert [e["t"] for e in store.register_examples("inconnu")] == ["bonjour monsieur"]
    key = style.person_key(people.resolve("", NUMBER, "tel", BOOK), NUMBER)
    assert [e["t"] for e in store.person_examples(key)] == ["salut toi"] and store.register_examples("ami") == []
    store.set_register(key, "ami")
    serve_rows(monkeypatch, [row(body="nouveau message ami")])
    style_harvest.harvest_once(store, lambda: BOOK, lambda: T0)
    assert "nouveau message ami" in [e["t"] for e in store.register_examples("ami")]


def test_second_pass_adds_no_duplicate(tmp_path, monkeypatch):
    store = make_store(tmp_path)
    serve_rows(monkeypatch, [row(body="wesh frr j'arrive"), row(body="wesh frr j'arrive")])
    assert style_harvest.harvest_once(store, lambda: BOOK, lambda: T0)[1] == 1
    assert style_harvest.harvest_once(store, lambda: BOOK, lambda: T0)[1] == 0
    assert store.total() == 1 and len(store.seen_set()) == 1


def test_sms_sent_by_jarvis_are_never_harvested(tmp_path, monkeypatch):
    store = make_store(tmp_path)
    store.mark_own(style.fingerprint("", "Je serai là ce soir"))
    serve_rows(monkeypatch, [row(body="Je serai là ce soir"), row(body="un vrai message")])
    assert style_harvest.harvest_once(store, lambda: BOOK, lambda: T0)[1] == 1
    assert [e["t"] for e in store.person_examples(style.person_key(people.resolve("", NUMBER, "tel", BOOK), NUMBER))] \
        == ["un vrai message"]


def test_received_time_becomes_the_example_time(tmp_path, monkeypatch):
    store = make_store(tmp_path)
    serve_rows(monkeypatch, [row(body="un vrai message", received="2026-11-18 21:05:00")])
    style_harvest.harvest_once(store, lambda: BOOK, lambda: T0)
    stamp = time.mktime(time.strptime("2026-11-18 21:05:00", "%Y-%m-%d %H:%M:%S"))
    assert store.register_examples("inconnu") == [] and [e["ts"] for e in store.person_examples(
        style.person_key(people.resolve("", NUMBER, "tel", BOOK), NUMBER))] == [int(stamp)]


def test_log_line_has_numbers_only(tmp_path, monkeypatch, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.style")
    store = make_store(tmp_path)
    serve_rows(monkeypatch, [row(body="wesh frr j'arrive"), row(address=STRANGER, body="salut Zorblax")])
    style_harvest.harvest_once(store, lambda: BOOK, lambda: T0)
    lines = [r.getMessage() for r in caplog.records if r.name == "jarvis.style"]
    assert lines == ["style : 2 SMS envoyés lus, 2 exemples gardés, 2 personnes"]
    assert store.harvest_info()["read"] == 2 and "wesh" not in caplog.text and "Zorblax" not in caplog.text


def test_unreadable_phone_is_a_single_line_and_a_retry_later(tmp_path, monkeypatch, caplog):
    store = make_store(tmp_path)

    def broken(limit=50):
        raise phone.PhoneError("termux muet : contenu secret")
    monkeypatch.setattr(phone, "sms_list", broken)
    assert style_harvest.harvest_once(store, lambda: BOOK, lambda: T0) is None
    assert "style : lecture impossible (PhoneError)" in caplog.text and "secret" not in caplog.text


def test_off_reads_nothing(tmp_path, monkeypatch):
    store = make_store(tmp_path, style_mode="off")
    reads = []
    monkeypatch.setattr(phone, "sms_list", lambda limit=50: reads.append(limit) or [])
    assert style_harvest.harvest_once(store, lambda: BOOK, lambda: T0) is None and reads == []


def test_a_broken_book_does_not_stop_the_harvest(tmp_path, monkeypatch):
    store = make_store(tmp_path)
    serve_rows(monkeypatch, [row(body="wesh frr j'arrive")])

    def book():
        raise OSError("carnet")
    assert style_harvest.harvest_once(store, book, lambda: T0)[1] == 1
    assert store.register_examples("inconnu")[0]["t"] == "wesh frr j'arrive"


class FakeStop:
    """Faux `threading.Event` : `wait` note la durée demandée et répond « arrêté » après `rounds` attentes."""

    def __init__(self, rounds):
        self.rounds, self.waits = rounds, []

    def wait(self, seconds):
        self.waits.append(seconds)
        return len(self.waits) > self.rounds


def test_loop_starts_after_60_s_then_every_6_h(tmp_path, monkeypatch):
    store = make_store(tmp_path)
    reads = []
    monkeypatch.setattr(phone, "sms_list", lambda limit=50: reads.append(limit) or [])
    stop = FakeStop(rounds=3)
    style_harvest.loop(store, stop, lambda: BOOK, lambda: T0)
    assert stop.waits == [60.0, 6 * 3600.0, 6 * 3600.0, 6 * 3600.0] and len(reads) == 3


def test_loop_returns_at_once_when_stopped(tmp_path, monkeypatch):
    reads = []
    monkeypatch.setattr(phone, "sms_list", lambda limit=50: reads.append(limit) or [])
    stop = threading.Event()
    stop.set()
    thread = threading.Thread(target=style_harvest.loop, args=(make_store(tmp_path), stop, lambda: BOOK), daemon=True)
    thread.start()
    thread.join(2)
    assert not thread.is_alive() and reads == []


def test_loop_survives_an_unexpected_error(tmp_path, monkeypatch, caplog):
    def boom(limit=50):
        raise RuntimeError("inattendu")
    monkeypatch.setattr(phone, "sms_list", boom)
    stop = FakeStop(rounds=2)
    style_harvest.loop(make_store(tmp_path), stop, lambda: BOOK, lambda: T0)
    assert len(stop.waits) == 3 and "récolte en échec (RuntimeError)" in caplog.text


def test_off_loop_stays_idle(tmp_path, monkeypatch):
    reads = []
    monkeypatch.setattr(phone, "sms_list", lambda limit=50: reads.append(limit) or [])
    stop = FakeStop(rounds=2)
    style_harvest.loop(make_store(tmp_path, style_mode="off"), stop, lambda: BOOK, lambda: T0)
    assert reads == []
