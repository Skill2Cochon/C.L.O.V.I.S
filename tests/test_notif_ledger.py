"""1.48 L2 : le registre durable des notifications (600, atomique, 500 entrées, 7 jours, jamais un texte)."""
import json
import os
import stat

import pytest

from clovis import notif_ledger as nl

T0 = 1_764_320_000


class Clock:
    def __init__(self, now=T0):
        self.now = now

    def __call__(self):
        return self.now


@pytest.fixture
def clock():
    return Clock()


@pytest.fixture
def ledger(tmp_path, clock):
    return nl.Ledger(tmp_path / "notif_ledger.json", clock)


def test_the_id_is_n_and_twelve_hex_of_the_sha256_never_the_raw_key():
    ident = nl.make_id("0|com.whatsapp|1|+32470123456|10123")
    assert len(ident) == 13 and ident[0] == "n" and "32470123456" not in ident and "whatsapp" not in ident
    assert int(ident[1:], 16) >= 0
    assert nl.make_id("a") == nl.make_id("a") != nl.make_id("b")


def test_the_id_cannot_be_brute_forced_without_the_installation_salt(tmp_path):
    import hashlib
    key = "0|com.whatsapp|1|+32470123456|10123"
    nl.Ledger(tmp_path / "notif_ledger.json")
    ident = nl.make_id(key)
    assert ident != "n" + hashlib.sha256(key.encode()).hexdigest()[:12]      # plus un SHA-256 nu
    salt_file = tmp_path / "notif_ledger.salt"
    assert salt_file.exists() and (os.name == "nt" or stat.S_IMODE(salt_file.stat().st_mode) == 0o600)
    nl.Ledger(tmp_path / "notif_ledger.json")                                 # même sel après redémarrage
    assert nl.make_id(key) == ident
    other = tmp_path / "autre"
    other.mkdir()
    nl.Ledger(other / "notif_ledger.json")
    assert nl.make_id(key) != ident                                           # autre installation, autre id


def test_note_creates_one_entry_and_a_repost_keeps_it(ledger, clock):
    first = ledger.note("clé", "com.whatsapp", "inform")
    clock.now += 30
    assert ledger.note("clé", "com.whatsapp", "inform") == first
    entries = ledger.entries()
    assert len(entries) == 1 and entries[0]["at"] == T0 + 30 and entries[0]["state"] == "nouvelle"


def test_a_repost_never_downgrades_an_advanced_state_unless_the_text_is_fresh(ledger):
    ident = ledger.note("k", "com.whatsapp", "important")
    ledger.mark_said(ident)
    ledger.note("k", "com.whatsapp", "important")
    assert ledger.get(ident)["state"] == "dite"
    ledger.note("k", "com.whatsapp", "important", fresh=True)
    assert ledger.get(ident)["state"] == "nouvelle" and ledger.get(ident)["reminders"] == 0


def test_the_file_is_private_atomic_and_holds_no_text(ledger, tmp_path):
    ledger.note("0|com.whatsapp|1|tag-secret|1", "com.whatsapp", "inform", nl.SORTED, "groupe")
    path = tmp_path / "notif_ledger.json"
    assert not path.with_suffix(".tmp").exists()
    if os.name != "nt":
        assert stat.S_IMODE(path.stat().st_mode) == 0o600
    data = json.loads(path.read_text(encoding="utf-8"))
    assert data["version"] == 1 and set(data["entries"][0]) == {
        "id", "package", "level", "at", "state", "said_at", "reminders", "next_at", "briefing", "reason"}
    assert "tag-secret" not in path.read_text(encoding="utf-8")


def test_it_survives_a_restart(tmp_path, clock):
    first = nl.Ledger(tmp_path / "notif_ledger.json", clock)
    ident = first.note("k", "com.whatsapp", "inform")
    first.link(ident, "b12")
    again = nl.Ledger(tmp_path / "notif_ledger.json", clock)
    assert again.get(ident)["briefing"] == "b12" and again.by_briefing("b12")["id"] == ident
    assert again.startup_line() == "registre : 1 entrées (1 nouvelles, 0 dites, 0 accusées, 0 rangées, 0 expirées)"


def test_500_entries_and_7_days_at_most(tmp_path, clock):
    ledger = nl.Ledger(tmp_path / "notif_ledger.json", clock)
    for number in range(520):
        ledger.note("k%d" % number, "com.whatsapp", "inform")
        clock.now += 1
    assert sum(ledger.counts().values()) == 500
    assert ledger.get(nl.make_id("k0")) is None and ledger.get(nl.make_id("k519")) is not None
    clock.now += 8 * 24 * 3600
    ledger.note("neuve", "com.whatsapp", "inform")
    assert sum(ledger.counts().values()) == 1


def test_a_damaged_file_is_ignored(tmp_path, clock):
    (tmp_path / "notif_ledger.json").write_text("{pas du json", encoding="utf-8")
    assert nl.Ledger(tmp_path / "notif_ledger.json", clock).entries() == []
    (tmp_path / "notif_ledger.json").write_text(json.dumps({"version": 1, "entries": [{"id": "x"}, 5]}), encoding="utf-8")
    assert nl.Ledger(tmp_path / "notif_ledger.json", clock).entries() == []


def test_an_ack_closes_only_the_important_entry_read_less_than_120_s_ago(ledger, clock):
    plain = ledger.note("a", "com.whatsapp", "inform")
    important = ledger.note("b", "com.whatsapp", "important")
    ledger.mark_said(plain)
    ledger.mark_said(important)
    assert ledger.get(plain)["next_at"] == 0 and ledger.get(important)["next_at"] == T0 + 300
    clock.now += 119
    assert ledger.ack_latest() == important
    assert ledger.get(important)["state"] == "accusee" and ledger.get(plain)["state"] == "dite"
    assert ledger.ack_latest() == ""


def test_an_ack_after_120_s_is_too_late(ledger, clock):
    ident = ledger.note("b", "com.whatsapp", "important")
    ledger.mark_said(ident)
    clock.now += 121
    assert ledger.ack_latest() == ""
    assert ledger.get(ident)["state"] == "dite"


def test_reminders_come_at_5_20_and_60_minutes_then_the_entry_expires(ledger, clock):
    ident = ledger.note("b", "com.whatsapp", "important")
    ledger.mark_said(ident)
    assert ledger.due_reminders() == []
    clock.now += 300
    assert [e["id"] for e in ledger.due_reminders()] == [ident]
    assert ledger.advance(ident) == ("rappel", 1) and ledger.get(ident)["next_at"] == T0 + 1200
    clock.now = T0 + 1200
    assert ledger.advance(ident) == ("rappel", 2) and ledger.get(ident)["next_at"] == T0 + 3600
    clock.now = T0 + 3600
    assert ledger.advance(ident) == ("rappel", 3) and ledger.get(ident)["reminders"] == 3
    assert ledger.due_reminders() == []
    clock.now += nl.LAST_GRACE_S
    assert [e["id"] for e in ledger.due_reminders()] == [ident]
    assert ledger.advance(ident) == ("expiree", 3) and ledger.get(ident)["state"] == "expiree"
    assert ledger.due_reminders() == []


def test_the_saver_pushes_reminders_back_without_expiring_anything(ledger, clock):
    ident = ledger.note("b", "com.whatsapp", "important")
    ledger.mark_said(ident)
    clock.now += 400
    assert ledger.drop_important_reminders() == 1
    assert ledger.due_reminders() == [] and ledger.get(ident)["reminders"] == 0 and ledger.get(ident)["state"] == "dite"
    clock.now += 60
    assert len(ledger.due_reminders()) == 1


def test_entries_filter_and_limit_and_counts(ledger):
    for number in range(5):
        ledger.note("k%d" % number, "com.whatsapp", "inform", nl.SORTED if number % 2 else nl.NEW)
    assert ledger.counts() == {"nouvelle": 3, "dite": 0, "accusee": 0, "rangee": 2, "expiree": 0}
    assert len(ledger.entries("rangee")) == 2 and len(ledger.entries(None, 3)) == 3
    assert ledger.entries()[0]["id"] == nl.make_id("k4")   # la plus récente d'abord
