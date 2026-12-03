"""Accueil v2 (section 8) : ledger `~/.clovis/intro.json` (`clovis/intro_store.py`) et table des nouveautés."""
import json
import os
import time

import pytest

from clovis import intro, intro_store, whatsnew

TODAY = time.strftime("%Y-%m-%d")


def make(tmp_path, done=True, clock=time.time):
    config = {"onboarding_done": "on" if done else "off"}
    return intro_store.IntroStore(tmp_path / intro_store.FILE_NAME, lambda: config, clock), config, tmp_path / intro_store.FILE_NAME


def test_absent_file_of_an_installed_user_is_created_migrated_with_the_eight_ids_done(tmp_path):
    store, _, path = make(tmp_path)
    led = store.snapshot()
    assert led["migrated"] is True and led["first_day"] == TODAY and path.exists()
    assert {i for i in intro.IDS if led["items"][i]["state"] == "done"} == set(intro.INSTALLED_DONE)
    assert all(led["items"][i]["state"] == "todo" for i in intro.IDS if i not in intro.INSTALLED_DONE)


def test_a_new_install_keeps_a_virtual_ledger_until_the_welcome_ends_then_creates_it_not_migrated(tmp_path):
    store, config, path = make(tmp_path, done=False)
    store.mutate(lambda led, today: ({**led, "voice_today": 1}, None))
    assert not path.exists()   # jamais écrit pendant l'accueil
    config["onboarding_done"] = "on"
    assert store.start_fresh() is True and path.exists()
    fresh = store.snapshot()
    assert fresh["migrated"] is False and fresh["voice_today"] == 0
    assert all(fresh["items"][i]["state"] == "todo" for i in intro.IDS)
    assert store.start_fresh() is False   # déjà là : jamais remis à zéro


def test_virtual_ledger_is_migrated_if_the_welcome_ended_without_start_fresh(tmp_path):
    store, config, path = make(tmp_path, done=False)
    store.snapshot()
    config["onboarding_done"] = "on"
    assert store.snapshot()["migrated"] is True and path.exists()


def test_file_is_private_atomic_and_small(tmp_path):
    store, _, path = make(tmp_path)
    store.mutate(lambda led, today: (intro.hold(led, "google"), None))
    assert len(path.read_bytes()) <= intro_store.MAX_BYTES and b"\r" not in path.read_bytes()
    assert [p.name for p in tmp_path.iterdir()] == [intro_store.FILE_NAME]   # aucun fichier temporaire
    if os.name != "nt":
        assert path.stat().st_mode & 0o777 == 0o600


def test_damaged_file_starts_empty_and_migrated(tmp_path):
    store, _, path = make(tmp_path)
    path.write_text("{pas du json", encoding="utf-8")
    led = store.snapshot()
    assert led["migrated"] is True and json.loads(path.read_text(encoding="utf-8"))["version"] == 1


@pytest.mark.parametrize("content", ['{"version": 7}', "[]", '{"version": 1, "items": 3}', "x" * 9000])
def test_unknown_shape_or_oversized_file_starts_empty(tmp_path, content):
    store, _, path = make(tmp_path)
    path.write_text(content, encoding="utf-8")
    assert store.snapshot()["migrated"] is True


def test_unknown_ids_are_dropped_on_load(tmp_path):
    store, _, path = make(tmp_path)
    store.snapshot()
    raw = json.loads(path.read_text(encoding="utf-8"))
    raw["items"]["bidon"] = {"state": "done", "until": ""}
    raw["held"] = ["bidon", "drive"]
    path.write_text(json.dumps(raw), encoding="utf-8")
    store.reload()
    led = store.snapshot()
    assert "bidon" not in led["items"] and led["held"] == ["drive"]


def test_the_file_never_holds_a_request_text_a_name_a_number_or_a_package(tmp_path):
    store, _, path = make(tmp_path)
    secret = "Appelle Zorbanette au 0475 12 34 56 sur com.exemple.prive et regarde mon agenda"
    turn = intro.Turn(source="voix", phrase=intro.padded(secret))
    item = store.mutate(lambda led, today: _judge(led, turn, today, store))
    assert item is not None   # un signal a bien servi, puis il a été oublié
    saved = path.read_text(encoding="utf-8")
    for word in ("Zorbanette", "0475", "com.exemple", "agenda", "Appelle"):
        assert word not in saved
    assert set(json.loads(saved)) == {"version", "first_day", "migrated", "items", "day", "shown_today", "access_today",
                                      "voice_today", "pending", "held", "parle_wake", "reduced_later"}
    assert set(json.loads(saved)["pending"]) == {"id", "voice", "at", "exchange"}


def _judge(led, turn, today, store):
    item = intro.judge_turn(led, turn, intro.Facts(), today)
    return (intro.propose(led, item, True, 7, store.now()), item) if item else (led, None)


def test_day_counters_roll_over_with_the_clock(tmp_path):
    now = [time.mktime((2026, 11, 29, 10, 0, 0, 0, 0, -1))]
    store, _, _ = make(tmp_path, clock=lambda: now[0])
    store.mutate(lambda led, today: ({**led, "shown_today": 2, "access_today": True}, None))
    assert store.snapshot()["shown_today"] == 2
    now[0] += 86400
    assert store.snapshot()["shown_today"] == 0 and store.snapshot()["access_today"] is False


# ---------------------------------------------------------------- table des nouveautés

def test_versions_are_increasing_with_three_lines_at_most_and_release_is_the_last_entry():
    versions = [whatsnew.parse(v) for v, _ in whatsnew.ENTRIES]
    assert None not in versions and versions == sorted(versions) and len(set(versions)) == len(versions)
    assert all(1 <= len(lines) <= whatsnew.MAX_LINES for _, lines in whatsnew.ENTRIES)
    assert whatsnew.parse(whatsnew.ENTRIES[-1][0]) <= whatsnew.parse(whatsnew.RELEASE)   # 1.66 : RELEASE = clovis/VERSION
    assert whatsnew.parse(whatsnew.PREVIOUS) < whatsnew.parse(whatsnew.RELEASE)


def test_versions_compare_as_numbers_not_text():
    assert whatsnew.parse("1.9") < whatsnew.parse("1.10") < whatsnew.parse("2.0")
    for bad in ("1.", "1.1000", "0.1", "1.x", "", None, 1.5, "1.٣"):
        assert whatsnew.parse(bad) is None and not whatsnew.valid(bad)


def test_due_entries_follow_the_seen_version():
    assert [e["version"] for e in whatsnew.due("1.60")] == ["1.61"]
    assert whatsnew.due("1.61") == [] and whatsnew.due("1.99") == []
    assert [e["version"] for e in whatsnew.due("n'importe quoi")] == ["1.61"]
    assert whatsnew.view("1.60")["release"] == whatsnew.RELEASE and whatsnew.view("1.60")["seen"] == "1.60"


def test_the_three_lines_of_the_cahier_and_nothing_promised_beyond_the_replay():
    lines = whatsnew.ENTRIES[-1][1]
    assert lines[0] == "Je vous présente mes fonctions au moment où vous en avez besoin."
    assert lines[1] == "Tout ce que je sais faire est dans les Réglages, « Ce que je sais faire »."
    assert "contacts, aux appels ou aux SMS" in lines[2] and "je reprends votre demande" in lines[2]
