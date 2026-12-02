"""1.51 : le bureau du topo (`TopoDesk`) : relève complète avec un faux Drive, contrôles, purge, droits, décisions, journal.

Aucun réseau, aucune horloge réelle : Drive, compte et horloges sont simulés."""
from __future__ import annotations

import hashlib
import json
import logging
import os
import re
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest

from clovis import topo, topo_rules
from clovis.google_auth import GoogleError

TZ = timezone(timedelta(hours=1))
DAY = "2026-11-28"
MP3 = (b"ID3" + bytes(range(256)) * 600)[:150_000]
SHA = hashlib.sha256(MP3).hexdigest()
FACTS = {"ringer": "normal", "dnd": False, "call": False, "music": False, "volume_zero": False, "copilot_quiet": ""}
CONFIG = {"copilot": "on"}


def at(hour: int, minute: int = 0, day: int = 28) -> datetime:
    return datetime(2026, 11, day, hour, minute, tzinfo=TZ)


class Clock:
    def __init__(self, moment: datetime) -> None:
        self.moment = moment

    def __call__(self) -> float:
        return self.moment.timestamp()

    def set(self, hour: int, minute: int = 0, day: int = 28) -> None:
        self.moment = at(hour, minute, day)


class Mono:
    def __init__(self) -> None:
        self.t = 1000.0

    def __call__(self) -> float:
        return self.t


class Bus:
    def __init__(self) -> None:
        self.events: list[tuple[str, dict]] = []

    def emit(self, kind: str, data: dict) -> None:
        self.events.append((kind, data))


class FakeHub:
    def __init__(self, drive: bool = True, linked: bool = True) -> None:
        self.auth, self.drive, self.linked = object(), drive, linked

    def connected(self) -> bool:
        return self.linked

    def has_scope(self, service: str) -> bool:
        return self.drive and service == "drive"


class FakeDrive:
    """Drive simulé : un dossier, des fichiers par nom ; trace de tous les appels."""

    def __init__(self) -> None:
        self.folder: str | None = "FOLDER"
        self.files: dict[str, dict] = {}
        self.calls: list[tuple] = []
        self.fail: dict[str, GoogleError] = {}

    def put(self, name: str, data: bytes, **entry) -> None:
        self.files[name] = {"id": "id-" + name, "name": name, "data": data, "size": str(len(data)), **entry}

    def publish(self, date: str = DAY, mp3: bytes = MP3, made: str = "2026-11-28T06:30:00+01:00", card: dict | None = None,
                mp3_entry: dict | None = None) -> None:
        fields = {"date": date, "fabriqué_à": made, "sha256": hashlib.sha256(mp3).hexdigest(), "octets": len(mp3),
                  "durée_s": 600, **(card or {})}
        self.put(f"topo-{date}.mp3", mp3, **(mp3_entry or {}))
        self.put(f"topo-{date}.json", json.dumps(fields, ensure_ascii=False).encode("utf-8"))

    def find_folder(self, auth):
        self.calls.append(("find",))
        self._maybe_fail("find")
        return self.folder

    def list_day(self, auth, folder_id, date):
        self.calls.append(("list", date))
        self._maybe_fail("list")
        pick = lambda name: ({k: v for k, v in self.files[name].items() if k != "data"} if name in self.files else None)
        return {"json": pick(f"topo-{date}.json"), "mp3": pick(f"topo-{date}.mp3")}

    def download(self, auth, file_id, max_bytes, sink, stream_fetch=None):
        self.calls.append(("download", file_id))
        self._maybe_fail("download")
        data = next(v["data"] for v in self.files.values() if v["id"] == file_id)
        if len(data) > max_bytes:
            raise GoogleError("trop_gros")
        for start in range(0, len(data), 65536):
            sink.write(data[start:start + 65536])
        return len(data)

    def _maybe_fail(self, where: str) -> None:
        if where in self.fail:
            raise self.fail[where]

    def downloads(self) -> list[str]:
        return [call[1] for call in self.calls if call[0] == "download"]


class World:
    def __init__(self, tmp_path: Path, config: dict | None = None, hub: FakeHub | None = None, hour: int = 8) -> None:
        self.drive, self.bus, self.mono = FakeDrive(), Bus(), Mono()
        self.clock = Clock(at(hour))
        self.config = dict(CONFIG if config is None else config)
        self.hub = hub or FakeHub()
        self.directory = tmp_path / "topo"
        self.desk = self.new_desk()
        self.desk.note_offset(at(hour))

    def new_desk(self) -> topo.TopoDesk:
        desk = topo.TopoDesk(self.directory, self.hub, lambda: self.config, self.bus, clock=self.clock, mono=self.mono,
                             drive=self.drive)
        desk.locked = lambda: False   # Reprise 2 : non branché = verrouillé ; les essais partent d'un téléphone ouvert
        return desk

    def fetch(self, cause: str = "minuteur"):
        return self.desk.fetch(cause, wait=True)

    def result(self) -> str:
        return self.desk.state_view()["last_fetch"]["result"]

    def file(self, date: str = DAY) -> Path:
        return self.directory / f"topo-{date}.mp3"


@pytest.fixture
def w(tmp_path):
    return World(tmp_path)


# ---------------------------------------------------------------- relève complète
def test_a_full_fetch_receives_checks_and_keeps_the_mp3(w, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    w.drive.publish()
    before = w.desk.rev
    assert w.fetch() == (202, {"started": True})
    assert w.result() == "nouveau" and w.file().read_bytes() == MP3 and w.desk.rev == before + 1
    view = w.desk.state_view()
    assert view["enabled"] is True and view["reason"] == "" and view["rev"] == w.desk.rev
    assert view["today"]["date"] == DAY and view["today"]["sha256"] == SHA and view["today"]["octets"] == len(MP3)
    assert view["today"]["durée_s"] == 600 and view["today"]["taken"] is False and view["today"]["auto_played"] is False
    assert view["last_fetch"]["cause"] == "minuteur" and list((w.directory / "tmp").iterdir()) == []
    messages = [r.getMessage() for r in caplog.records]
    assert any(re.fullmatch(r"topo : reçu 2026-11-28, %d octets, [\d.]+ s, empreinte ok" % len(MP3), m) for m in messages)
    assert "topo : relève (cause minuteur) : nouveau" in messages


def test_the_mp3_is_downloaded_after_the_card_and_only_what_the_contract_lists(w):
    w.drive.publish()
    w.fetch()
    assert [c[0] for c in w.drive.calls] == ["find", "list", "download", "download"]
    assert w.drive.downloads() == [f"id-topo-{DAY}.json", f"id-topo-{DAY}.mp3"]


def test_the_same_checksum_again_is_deja_without_a_download(w):
    w.drive.publish()
    w.fetch("demande")
    count = len(w.drive.downloads())
    rev = w.desk.rev
    w.fetch("demande")
    assert w.result() == "deja" and len(w.drive.downloads()) == count + 1 and w.desk.rev == rev   # la fiche seulement


def test_a_second_scheduled_fetch_is_skipped_once_the_day_is_settled(w):
    w.drive.publish()
    w.fetch()
    calls = len(w.drive.calls)
    assert w.fetch() == (200, {"started": False, "reason": "deja_recu"}) and len(w.drive.calls) == calls


def test_a_card_refused_by_r3_keeps_the_fetch_open(w):
    w.drive.publish(made="2026-11-28T03:00:00+01:00")   # fabriqué avant 04 h 00
    w.fetch()
    assert w.result() == "nouveau"
    assert w.fetch()[0] == 202   # pas « deja_recu » : une fiche corrigée pourrait arriver


# ---------------------------------------------------------------- contrôles
def test_wrong_checksum_in_the_card_keeps_nothing(w, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    w.drive.publish(card={"sha256": "0" * 64})
    w.fetch()
    assert w.result() == "refuse" and not w.file().exists() and list((w.directory / "tmp").iterdir()) == []
    assert "topo : refusé 2026-11-28 (empreinte)" in [r.getMessage() for r in caplog.records]
    assert w.desk.state_view()["today"] is None


def test_wrong_byte_count_keeps_nothing_and_is_caught_before_the_download(w):
    w.drive.publish(card={"octets": len(MP3) + 5})
    w.fetch()
    assert w.result() == "refuse" and w.drive.downloads() == [f"id-topo-{DAY}.json"]   # refus AVANT le MP3
    assert not w.file().exists()


def test_a_drive_checksum_that_differs_is_refused_before_the_download(w):
    w.drive.publish(mp3_entry={"sha256Checksum": "f" * 64})
    w.fetch()
    assert w.result() == "refuse" and w.drive.downloads() == [f"id-topo-{DAY}.json"]


def test_a_lying_size_in_the_drive_listing_is_caught_after_the_download(w):
    data = MP3[:-10]   # le Drive annonce la bonne taille mais livre moins d'octets
    w.drive.publish()
    w.drive.files[f"topo-{DAY}.mp3"]["data"] = data
    w.fetch()
    assert w.result() == "refuse" and not w.file().exists() and list((w.directory / "tmp").iterdir()) == []


def test_a_corrupted_mp3_with_the_right_size_is_refused_on_the_checksum(w):
    bad = bytearray(MP3)
    bad[10] ^= 0xFF
    w.drive.publish()
    w.drive.files[f"topo-{DAY}.mp3"]["data"] = bytes(bad)
    w.fetch()
    assert w.result() == "refuse" and not w.file().exists()


def test_a_card_that_is_not_valid_is_refused(w):
    w.drive.publish(card={"extra": 1})
    w.fetch()
    assert w.result() == "refuse"


def test_three_refusals_stop_the_day(w):
    for n in (0, 1, 2):   # lot 3 : un refus compte par fiche différente, pas par relève de la même fiche
        w.drive.publish(card={"sha256": str(n) * 64})
        w.fetch("demande")
    calls = len(w.drive.calls)
    assert w.fetch("minuteur") == (200, {"started": False, "reason": "abime"}) and len(w.drive.calls) == calls
    assert w.fetch("ecran") == (200, {"started": False, "reason": "abime"})
    w.clock.set(8, 0, day=29)   # le lendemain : nouveau jour, nouveau départ
    w.drive.publish(date="2026-11-29", made="2026-11-29T06:30:00+01:00")
    assert w.fetch()[0] == 202 and w.result() == "nouveau"


def test_a_card_without_an_mp3_and_an_mp3_without_a_card_are_absent(w):
    w.drive.publish()
    del w.drive.files[f"topo-{DAY}.mp3"]
    w.fetch()
    assert w.result() == "absent"
    w.drive.publish()
    del w.drive.files[f"topo-{DAY}.json"]
    w.fetch()
    assert w.result() == "absent" and not w.file().exists()


def test_folder_missing_is_absent_and_searched_once_a_day(w, caplog):
    w.drive.folder = None
    w.fetch()
    assert w.result() == "absent"
    w.fetch()
    assert [c for c in w.drive.calls if c[0] == "find"] == [("find",)]   # une seule recherche
    w.clock.set(8, 0, day=29)
    w.fetch()
    assert len([c for c in w.drive.calls if c[0] == "find"]) == 2


def test_the_folder_id_is_kept_after_the_first_search(w):
    w.drive.publish()
    w.fetch()
    w.drive.files.clear()
    w.fetch()
    assert len([c for c in w.drive.calls if c[0] == "find"]) == 1 and w.desk._state["folder_id"] == "FOLDER"


# ---------------------------------------------------------------- Drive et portée
def test_missing_scope_account_or_setting_stop_before_any_call(tmp_path):
    for hub, config, error in ((FakeHub(drive=False), CONFIG, "drive_scope"), (FakeHub(linked=False), CONFIG, "google_non_relie"),
                               (FakeHub(), {"topo_mode": "off"}, "topo_off")):
        world = World(tmp_path / error, config=config, hub=hub)
        assert world.desk.fetch("demande", wait=True) == (503, {"error": error}) and world.drive.calls == []


def test_state_says_why_it_is_inactive(tmp_path):
    assert World(tmp_path / "a", hub=FakeHub(drive=False)).desk.state_view()["reason"] == "drive_scope"
    assert World(tmp_path / "b", hub=FakeHub(linked=False)).desk.state_view()["reason"] == "non_relie"
    assert World(tmp_path / "c", config={"topo_mode": "off"}).desk.state_view()["reason"] == "off"
    broken = World(tmp_path / "d")
    broken.desk._hub = None
    assert broken.desk.state_view()["reason"] == "google_indisponible"


@pytest.mark.parametrize("where,error,result", [
    ("list", GoogleError("http_401"), "erreur http_401"), ("list", GoogleError("http_403"), "erreur http_403"),
    ("list", GoogleError("http_404"), "erreur http_404"), ("list", GoogleError("drive_scope"), "drive_scope"),
    ("list", GoogleError("not_connected"), "non_relie"), ("download", GoogleError("redirection"), "erreur redirection"),
    ("find", GoogleError("network"), "erreur network")])
def test_drive_errors_become_a_short_result_and_never_stop_the_desk(w, where, error, result):
    w.drive.publish()
    w.drive.fail[where] = error
    w.fetch()
    assert w.result() == result and w.desk._running is False
    w.drive.fail.clear()
    w.mono.t += 4000   # lot 3 : une erreur qui dure (403, jeton…) n'est pas retentée en boucle, mais elle finit par l'être
    w.fetch()
    assert w.result() == "nouveau"


def test_a_404_on_the_list_forgets_the_folder_id(w):
    w.drive.publish()
    w.fetch()
    w.drive.fail["list"] = GoogleError("http_404")
    w.fetch("demande")
    assert w.desk._state["folder_id"] == "" and w.desk._state["folder_day"] == ""


def test_an_unexpected_exception_is_a_result_not_a_dead_thread(w):
    w.drive.fail["list"] = RuntimeError("boom")
    w.fetch()
    assert w.result().startswith("erreur ") and w.desk._running is False


def test_a_oversized_mp3_is_refused_as_taille(w):
    w.drive.publish()
    w.drive.files[f"topo-{DAY}.mp3"]["data"] = b"x" * (42 * 1024 * 1024)
    w.drive.files[f"topo-{DAY}.mp3"]["size"] = str(len(MP3))
    w.fetch()
    assert w.result() == "refuse" and not w.file().exists()


# ---------------------------------------------------------------- plage et accès concurrent
@pytest.mark.parametrize("hour,minute,started", [(6, 59, False), (7, 0, True), (11, 59, True), (12, 0, False)])
def test_scheduled_and_screen_fetches_only_run_between_07h_and_12h(tmp_path, hour, minute, started):
    world = World(tmp_path, hour=hour)
    world.clock.set(hour, minute)
    status, body = world.desk.fetch("ecran", wait=True)
    assert (status == 202) is started and (started or body == {"started": False, "reason": "hors_plage"})


def test_a_request_on_demand_works_outside_the_window(tmp_path):
    world = World(tmp_path, hour=15)
    world.drive.publish()
    assert world.desk.fetch("demande", wait=True)[0] == 202 and world.result() == "nouveau"


def test_a_second_fetch_during_one_is_409(w):
    w.desk._running = True
    assert w.desk.fetch("minuteur") == (409, {"error": "en_cours"})


def test_the_screen_cause_records_the_unlock_moment(w):
    w.mono.t = 4242.0
    w.desk.fetch("ecran", wait=True)
    assert w.desk._unlock_at == 4242.0


def test_threaded_fetch_starts_a_thread_and_finishes(w):
    w.drive.publish()
    assert w.desk.fetch("demande") == (202, {"started": True})
    deadline = time.time() + 5
    while w.desk._running and time.time() < deadline:
        time.sleep(0.01)
    assert w.result() == "nouveau"


# ---------------------------------------------------------------- pris par l'app, purge
def test_taken_deletes_the_server_copy(w, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    w.drive.publish()
    w.fetch()
    assert w.desk.taken(DAY, "0" * 64) == (409, {"error": "empreinte"}) and w.file().exists()
    assert w.desk.taken("2026-01-01", SHA)[0] == 404
    assert w.desk.taken(DAY, SHA) == (200, {"ok": True}) and not w.file().exists()
    assert w.desk.taken(DAY, SHA) == (200, {"ok": True})   # idempotent
    assert w.desk.state_view()["today"]["taken"] is True and w.desk.file_path(DAY) is None
    assert "topo : pris par l'app 2026-11-28" in [r.getMessage() for r in caplog.records]
    assert w.fetch()[1].get("reason") == "deja_recu"


def test_never_more_than_three_mp3_nor_three_days_of_state(w):
    for day in range(25, 29):
        w.clock.set(8, 0, day=day)
        w.desk.note_offset(w.clock.moment)
        w.drive.publish(date=f"2026-11-{day}", made=f"2026-11-{day}T06:30:00+01:00", mp3=MP3 + bytes([day]))
        w.fetch("demande")
    names = sorted(p.name for p in w.directory.glob("topo-*.mp3"))
    assert names == ["topo-2026-11-26.mp3", "topo-2026-11-27.mp3", "topo-2026-11-28.mp3"]
    assert sorted(w.desk._state["days"]) == ["2026-11-26", "2026-11-27", "2026-11-28"]


def test_start_purges_partial_files_older_than_24_hours(w, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    old, recent = w.directory / "tmp" / "topo-old.part", w.directory / "tmp" / "topo-new.part"
    old.write_bytes(b"x")
    recent.write_bytes(b"y")
    stamp = w.clock() - 25 * 3600
    os.utime(old, (stamp, stamp))
    os.utime(recent, (w.clock() - 3600, w.clock() - 3600))
    w.desk.start()
    w.desk.close()
    assert not old.exists() and recent.exists()
    assert "topo : purge 0 fichier(s), 1 partiel(s)" in [r.getMessage() for r in caplog.records]


def test_a_stale_mp3_of_a_taken_day_is_purged(w):
    w.drive.publish()
    w.fetch()
    w.desk.taken(DAY, SHA)
    w.file().write_bytes(b"reste")
    w.desk._purge()
    assert not w.file().exists()


@pytest.mark.skipif(sys.platform == "win32", reason="droits POSIX invérifiables sous Windows")
def test_private_modes(w):
    w.drive.publish()
    w.fetch()
    mode = lambda p: p.stat().st_mode & 0o777
    assert mode(w.directory) == 0o700 and mode(w.directory / "tmp") == 0o700
    assert mode(w.file()) == 0o600 and mode(w.directory / "state.json") == 0o600


# ---------------------------------------------------------------- journal et vie privée
def test_logs_never_carry_a_file_name_a_checksum_or_a_folder_id(w, caplog):
    caplog.set_level(logging.DEBUG, logger="clovis.topo")
    w.drive.publish()
    w.fetch()
    w.desk.decide("deverrouillage", FACTS, at(8))
    w.desk.taken(DAY, SHA)
    w.drive.publish(card={"sha256": "0" * 64}, made="2026-11-28T06:31:00+01:00")
    w.desk._state["days"][DAY]["card"] = None
    w.fetch("demande")
    text = "\n".join(r.getMessage() for r in caplog.records)
    assert text and not re.search(r"\.(mp3|json|part)\b", text) and SHA not in text and "FOLDER" not in text and "id-topo" not in text
    assert all(re.fullmatch(r"[\w:%,.()àéèçùâêîôû' -]+", r.getMessage()) for r in caplog.records)


def test_the_state_file_never_holds_audio_names_or_tokens(w):
    w.drive.publish()
    w.fetch()
    text = (w.directory / "state.json").read_text(encoding="utf-8")
    state = json.loads(text)
    assert set(state) == {"version", "folder_id", "folder_day", "tz_offset_min", "rev", "cmd_seq", "days"}
    assert "Bearer" not in text and ".mp3" not in text
    assert set(state["days"][DAY]) >= {"card", "received_at", "taken", "auto_played_sha", "proposed_sha", "notified_sha",
                                       "position_s", "playing", "paused", "refusals"}


def test_state_survives_a_restart(w):
    w.drive.publish()
    w.fetch()
    w.desk.decide("deverrouillage", FACTS, at(8))
    again = w.new_desk()
    assert again.rev == w.desk.rev and again.state_view()["today"]["sha256"] == SHA
    assert again.state_view()["today"]["auto_played"] is True and again.file_path(DAY) == w.file()


def test_a_corrupted_state_file_starts_clean(w):
    (w.directory / "state.json").write_text("{pas du json", encoding="utf-8")
    assert w.new_desk().rev == 0


# ---------------------------------------------------------------- décision (R3, R4, 90 s)
def received(w):
    w.drive.publish()
    w.fetch()
    return w.desk


def test_decide_play_marks_the_checksum_before_answering_and_never_plays_twice(w):
    desk = received(w)
    answer = desk.decide("deverrouillage", FACTS, at(8))
    assert answer == {"decision": "play", "reason": "deverrouillage", "date": DAY, "sha256": SHA, "position_s": 0}
    assert SHA in desk._state["days"][DAY]["auto_played_sha"]
    again = desk.decide("deverrouillage", FACTS, at(8, 5))
    assert again["decision"] == "none" and again["reason"] == "deja_joue" and again["sha256"] is None


def test_decide_without_a_topo_is_absent_and_never_reads_the_drive(w):
    assert w.desk.decide("deverrouillage", FACTS, at(8))["reason"] == "absent" and w.drive.calls == []


@pytest.mark.parametrize("hour,minute,made,reason", [
    (0, 1, "2026-11-28T06:30:00+01:00", "futur"), (3, 59, "2026-11-28T03:58:00+01:00", "trop_tot"),
    (4, 0, "2026-11-28T04:00:00+01:00", ""), (11, 59, "2026-11-28T06:30:00+01:00", ""),
    (12, 0, "2026-11-28T06:30:00+01:00", "apres_midi")])
def test_decide_applies_r3_at_the_edges(tmp_path, hour, minute, made, reason):
    world = World(tmp_path)
    world.drive.publish(made=made)
    world.fetch("demande")
    now = at(hour, minute)
    world.clock.moment = now
    answer = world.desk.decide("deverrouillage", FACTS, now)
    assert (answer["decision"] == "play") is (reason == "") and (reason == "" or answer["reason"] == reason)


def test_decide_does_not_play_yesterdays_topo(tmp_path):
    world = World(tmp_path)
    world.drive.publish(date="2026-11-27", made="2026-11-27T06:30:00+01:00")
    world.clock.set(8, 0, day=27)
    world.fetch()
    world.clock.set(8, 0, day=28)
    assert world.desk.decide("deverrouillage", FACTS, at(8))["reason"] == "absent"   # le jour d'hier n'est pas celui du jour


def test_the_relieve_rule_of_90_seconds(w):
    w.drive.publish()
    w.mono.t = 500.0
    w.desk.fetch("ecran", wait=True)   # déverrouillage à t = 500
    w.mono.t = 589.0
    assert w.desk.decide("releve", FACTS, at(8))["reason"] == "releve_90s"
    other = World(w.directory.parent / "bis")
    other.drive.publish()
    other.mono.t = 500.0
    other.desk.fetch("ecran", wait=True)
    other.mono.t = 591.0
    assert other.desk.decide("releve", FACTS, at(8)) == {"decision": "none", "reason": "hors_delai", "date": None,
                                                       "sha256": None, "position_s": 0}


def test_decide_follows_the_phone_facts(tmp_path):
    cases = [({"call": True}, "notify", "appel"), ({"music": True}, "notify", "musique"),
             ({"volume_zero": True}, "notify", "volume0"), ({"ringer": "silencieux"}, "propose", "sonnerie"),
             ({"dnd": True}, "propose", "ne-pas-deranger"), ({"ringer": "vibreur"}, "propose", "vibreur"),
             ({"ringer": "silencieux", "copilot_quiet": "appel"}, "notify", "sonnerie")]
    for index, (facts, action, reason) in enumerate(cases):
        world = World(tmp_path / str(index))
        received(world)
        answer = world.desk.decide("deverrouillage", {**FACTS, **facts}, at(8))
        assert (answer["decision"], answer["reason"]) == (action, reason)
        assert SHA not in world.desk._state["days"][DAY]["auto_played_sha"]   # propose et notify ne comptent pas comme lecture


def test_a_notified_topo_still_plays_at_the_next_unlock_outside_quiet(w):
    desk = received(w)
    assert desk.decide("deverrouillage", {**FACTS, "call": True}, at(8))["decision"] == "notify"
    assert desk.decide("deverrouillage", {**FACTS, "call": True}, at(8, 1))["reason"] == "deja_propose"
    assert desk.decide("deverrouillage", FACTS, at(8, 2))["decision"] == "play"


def test_decide_follows_the_settings(tmp_path):
    for config, facts, expected in (({"topo_quiet_ask": "non"}, {"ringer": "silencieux"}, "notify"),
                                    ({"copilot": "off"}, {"ringer": "silencieux"}, "notify"),
                                    ({"topo_vibrate": "joue"}, {"ringer": "vibreur"}, "play"),
                                    ({"topo_mode": "off"}, {}, "none")):
        world = World(tmp_path / expected / str(sorted(config)), config={**CONFIG, **config})
        if config.get("topo_mode") != "off":
            received(world)
        assert world.desk.decide("deverrouillage", {**FACTS, **facts}, at(8))["decision"] == expected


def test_decide_keeps_the_phone_offset_for_the_timer(w):
    w.desk.decide("deverrouillage", FACTS, datetime(2026, 11, 28, 8, 0, tzinfo=timezone(timedelta(hours=2))))
    assert w.desk._state["tz_offset_min"] == 120


def test_clock_check_allows_five_minutes(w):
    assert w.desk.clock_ok(at(8, 4)) and not w.desk.clock_ok(at(8, 6))
    assert not w.desk.clock_ok(datetime(2026, 11, 28, 8, 0))


# ---------------------------------------------------------------- proposition, accord, commandes
def propose(w):
    desk = received(w)
    answer = desk.decide("deverrouillage", {**FACTS, "ringer": "silencieux"}, at(8))
    assert answer["decision"] == "propose"
    return desk


def test_a_proposal_publishes_a_b7_row_for_120_seconds(w):
    published = []
    w.desk.publish = lambda: published.append(1)
    desk = propose(w)
    assert published == [1]
    rows = desk.pending_rows()
    assert rows[0]["id"] == "b720261128" and rows[0]["kind"] == "message" and re.fullmatch(topo_rules.TOPO_ID_RE, rows[0]["id"])
    w.mono.t += 119
    assert len(desk.pending_rows()) == 1


def test_an_expired_proposal_becomes_a_notify_command(w, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    desk = propose(w)
    w.mono.t += 121
    assert desk.pending_rows() == []
    part = desk.wait_part()
    assert part["command"]["action"] == "notify" and part["command"]["cause"] == "proposition" and part["command"]["date"] == DAY
    assert desk._state["days"][DAY]["notified_sha"] == SHA
    assert "topo : commande notify (cause proposition)" in [r.getMessage() for r in caplog.records]


def test_accept_before_noon_gives_play_and_marks_it_played(w):
    desk = propose(w)
    assert desk.accept(DAY, SHA, "notification") == (200, {"decision": "play", "reason": "proposition", "position_s": 0})
    assert SHA in desk._state["days"][DAY]["auto_played_sha"] and desk.pending_rows() == []
    assert desk.accept("2026-01-01", SHA, "parle")[0] == 404 and desk.accept(DAY, "0" * 64, "parle")[0] == 404


def test_accept_after_noon_is_409(w):
    desk = propose(w)
    w.clock.set(12, 0)
    assert desk.accept(DAY, SHA, "notification") == (409, {"error": "apres_midi"})


def test_deliver_by_parle_queues_a_play_command_then_idle(w):
    desk = propose(w)
    assert desk.deliver("b720261128") == (202, {"ok": True, "topo": "play"})
    command = desk.wait_part()["command"]
    assert command["action"] == "play" and command["cause"] == "proposition" and command["position_s"] == 0
    assert w.bus.events[-1] == ("idle", {})
    assert desk.deliver("b720261128")[0] == 404


def test_deliver_with_another_id_or_after_noon(w):
    desk = propose(w)
    assert desk.deliver("b720261129")[0] == 404
    w.clock.set(12, 5)
    assert desk.deliver("b720261128")[0] == 404 and desk.pending_rows() == []   # la proposition tombe à midi ; /accept dit 409


def test_commands_expire_after_a_minute_and_numbers_keep_growing(w):
    desk = received(w)
    desk._command_set("play", "voix", DAY, 12)
    first = desk.wait_part()["command"]
    assert first["seq"] == 1 and first["position_s"] == 12
    w.mono.t += 61
    assert desk.wait_part()["command"] is None
    desk._command_set("stop", "voix", DAY, 12)
    assert desk.wait_part()["command"]["seq"] == 2 and w.new_desk()._state["cmd_seq"] == 2


def test_wait_part_shows_ready_until_the_app_took_it(w):
    desk = received(w)
    part = desk.wait_part()
    assert part["ready"] == {"date": DAY, "sha256": SHA, "octets": len(MP3), "durée_s": 600} and part["rev"] == desk.rev
    desk.taken(DAY, SHA)
    assert desk.wait_part()["ready"] is None


def test_every_revision_wakes_the_wait_channel(w):
    pokes = []
    w.desk.waker = type("Waker", (), {"poke": lambda self: pokes.append(1)})()
    received(w)
    assert pokes


# ---------------------------------------------------------------- événements de lecture
def test_played_events_update_the_position_and_validate_the_body(w):
    desk = received(w)
    ok = lambda event, position, cause="auto": desk.played({"date": DAY, "sha256": SHA, "event": event, "position_s": position,
                                                              "cause": cause})
    assert ok("start", 0) == (202, {"ok": True})
    assert desk._state["days"][DAY]["playing"] is True
    ok("position", 30)
    ok("pause", 41, "appel")
    day = desk._state["days"][DAY]
    assert day["position_s"] == 41 and day["paused"] is True and day["playing"] is False
    ok("end", 590)
    assert desk._state["days"][DAY]["finished"] is True and desk._state["days"][DAY]["position_s"] == 0
    view = desk.state_view()["today"]
    assert view["finished"] is True and view["position_s"] == 0


@pytest.mark.parametrize("change", [{"event": "danse"}, {"position_s": -1}, {"position_s": "3"}, {"position_s": True},
                                    {"position_s": 90000}, {"cause": "Pas Bien!"}, {"date": 5}])
def test_played_refuses_a_bad_body(w, change):
    desk = received(w)
    body = {"date": DAY, "sha256": SHA, "event": "start", "position_s": 0, "cause": "auto", **change}
    assert desk.played(body)[0] == 400


def test_played_for_an_unknown_topo_is_404(w):
    desk = received(w)
    assert desk.played({"date": DAY, "sha256": "0" * 64, "event": "start", "position_s": 0})[0] == 404


def test_played_logs_only_numbers_and_short_causes(w, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    desk = received(w)
    desk.played({"date": DAY, "sha256": SHA, "event": "pause", "position_s": 41, "cause": "appel"})
    assert "topo : lecture 2026-11-28 pause (position 41 s, cause appel)" in [r.getMessage() for r in caplog.records]


# ---------------------------------------------------------------- minuteur
def test_tick_fetches_once_per_slot_inside_the_window_only(tmp_path):
    world = World(tmp_path, hour=7)
    world.drive.publish(made="2026-11-28T06:30:00+01:00")
    world.drive.folder = None
    world.clock.set(7, 0)
    world.desk.tick()
    world.desk.tick()   # même créneau : rien de plus
    assert world.desk.state_view()["last_fetch"]["cause"] == "minuteur" and world.drive.calls == [("find",)]
    world.drive.folder = "FOLDER"
    world.clock.set(7, 5)
    world.desk._state["folder_day"] = ""
    world.desk.tick()
    assert world.result() == "nouveau"
    calls = len(world.drive.calls)
    world.clock.set(12, 5)
    world.desk.tick()
    world.clock.set(6, 55)
    world.desk.tick()
    assert len(world.drive.calls) == calls   # aucun réseau hors de 07:00 – 12:00


def test_tick_stops_for_the_day_once_the_topo_is_settled(tmp_path):
    world = World(tmp_path, hour=7)
    world.drive.publish()
    world.clock.set(7, 0)
    world.desk.tick()
    calls = len(world.drive.calls)
    for minute in (5, 10, 15):
        world.clock.set(7, minute)
        world.desk.tick()
    assert len(world.drive.calls) == calls


def test_the_thread_starts_and_closes(w):
    w.desk.start()
    assert w.desk._thread.is_alive() and w.desk._thread.name == "clovis-topo"
    w.desk.close()
    assert not w.desk._thread.is_alive()


def test_next_wait_never_exceeds_a_minute_and_follows_a_proposal(w):
    assert 1.0 <= w.desk._next_wait() <= 60.0
    propose(w)
    assert w.desk._next_wait() <= 60.0


# ---------------------------------------------------------------- reprise 1.51 après relectures adverses
def test_a_play_decision_withdraws_a_live_proposal(w):
    desk = propose(w)
    published = []
    desk.publish = lambda: published.append(1)
    assert desk.decide("deverrouillage", FACTS, at(8, 1))["decision"] == "play"
    assert desk.pending_rows() == [] and published == [1]
    w.mono.t += 121
    desk.tick()
    assert desk.wait_part()["command"] is None   # jamais de « Topo du matin prêt » après une lecture


def test_a_proposal_survives_a_server_restart(w):
    propose(w)
    again = w.new_desk()
    assert [row["id"] for row in again.pending_rows()] == ["b720261128"]
    w.mono.t += 121
    assert again.pending_rows() == []
    command = again.wait_part()["command"]
    assert command["action"] == "notify" and command["cause"] == "proposition"


def test_a_restart_after_the_proposal_expired_notifies_once_and_a_played_one_is_not_restored(w):
    desk = propose(w)
    w.clock.moment = at(8, 5)
    again = w.new_desk()
    again.tick()
    assert again.wait_part()["command"]["action"] == "notify"
    third = w.new_desk()
    assert third._proposal is None   # déjà notifiée
    other = World(w.directory.parent / "bis")
    propose(other)
    other.desk.accept(DAY, SHA, "notification")
    assert other.new_desk()._proposal is None


def test_a_timer_fetch_within_90_seconds_of_an_empty_screen_fetch_is_not_the_first_unlock(tmp_path):
    world = World(tmp_path)
    world.mono.t = 500.0
    world.desk.fetch("ecran", wait=True)
    assert world.result() == "absent"
    world.drive.publish()
    world.mono.t = 540.0
    world.desk.fetch("minuteur", wait=True)
    assert world.result() == "nouveau"
    assert world.desk.decide("releve", FACTS, at(8))["reason"] == "hors_delai"


def test_a_refused_screen_fetch_does_not_open_the_90_seconds_window(tmp_path):
    world = World(tmp_path)
    world.mono.t = 500.0
    world.desk._running = True
    assert world.desk.fetch("ecran")[0] == 409
    world.desk._running = False
    assert world.desk._unlock_at is None


class RevokableHub(FakeHub):
    def drop_scope(self, service: str) -> None:
        self.drive = False


def test_a_revoked_drive_scope_turns_the_topo_inactive_and_stops_the_fetches(tmp_path):
    world = World(tmp_path, hub=RevokableHub())
    world.drive.publish()
    world.drive.fail["list"] = GoogleError("drive_scope")
    world.fetch()
    assert world.result() == "drive_scope"
    view = world.desk.state_view()
    assert view["enabled"] is False and view["reason"] == "drive_scope"
    calls = len(world.drive.calls)
    assert world.desk.fetch("minuteur", wait=True)[0] == 503 and len(world.drive.calls) == calls
