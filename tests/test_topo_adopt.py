"""19.4 / 19.6 : adoption d'un topo fabriqué ici (`TopoDesk.adopt`), cohabitation avec la relève du PC, un seul départ par jour.

Aucun réseau : Drive, compte, topo autonome et horloges sont simulés."""
from __future__ import annotations

import hashlib
import logging
from datetime import datetime
from pathlib import Path

import pytest

from jarvis import topo, topo_rules
from jarvis.topo_rules import Card
from tests.test_topo_store import DAY, FACTS, FakeHub, World, at

AUDIO = (b"ID3" + bytes(range(256)) * 600)[:150_000]
SHA = hashlib.sha256(AUDIO).hexdigest()


class AutoHub(FakeHub):
    """Compte relié ; l'accès Drive du PC est réglable."""

    def has_scope(self, service: str) -> bool:
        return self.drive and service == "drive"


class FakeAuto:
    """Le crochet `desk.auto` : trace des kicks, fabrication simulée par `making_now`."""

    def __init__(self) -> None:
        self.kicks: list[str] = []
        self.making_now = False
        self.boom = False

    def kick(self, cause: str) -> None:
        self.kicks.append(cause)
        if self.boom:
            raise RuntimeError("texte prive")

    def holding(self, cause: str) -> bool:
        return self.making_now and cause in ("minuteur", "ecran")

    def making(self) -> bool:
        return self.making_now

    def view(self) -> dict:
        return {"on": True, "etat": "ecriture", "code": "", "drive": ""}


def card_of(data: bytes = AUDIO, made: datetime | None = None, duree: int = 300, date: str = DAY) -> Card:
    return Card(date, made or at(7, 30), hashlib.sha256(data).hexdigest(), len(data), duree)


def make_world(tmp_path: Path, scope: bool = False, auto_on: bool = True, hour: int = 8) -> World:
    config = {"copilot": "on", "topo_auto": "on" if auto_on else "off"}
    w = World(tmp_path, config=config, hub=AutoHub(drive=scope), hour=hour)
    w.desk.auto = FakeAuto()
    return w


def audio_file(w: World, data: bytes = AUDIO, name: str = "essai.part") -> Path:
    path = w.directory / name
    path.write_bytes(data)
    return path


@pytest.fixture
def w(tmp_path):
    return make_world(tmp_path)


def day_of(w: World) -> dict:
    return w.desk._day(DAY)


# ---------------------------------------------------------------- adopt
def test_adopt_stores_the_file_and_the_card_like_a_received_topo(w, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.topo")
    before = w.desk.rev
    assert w.desk.adopt(card_of(), audio_file(w)) == "ok"
    assert w.file().read_bytes() == AUDIO and not (w.directory / "essai.part").exists()
    day = day_of(w)
    assert day["source"] == "auto" and day["taken"] is False and day["received_cause"] == "auto"
    assert day["card"]["sha256"] == SHA and day["received_at"] == int(w.clock()) and w.desk.rev == before + 1
    view = w.desk.state_view()
    assert view["today"]["sha256"] == SHA and view["today"]["taken"] is False
    assert "topo auto : pret (source auto)" in [r.getMessage() for r in caplog.records]
    assert w.desk.wait_part()["ready"]["sha256"] == SHA


def test_adopt_never_replaces_an_existing_card(w):
    w.drive.publish(mp3=b"PC" * 80_000)
    w.fetch("demande")
    assert w.result() == "absent"   # sans accès Drive du PC : rien appelé
    w.desk._hub.drive = True
    w.fetch("demande")
    assert w.result() == "nouveau"
    other = audio_file(w)
    assert w.desk.adopt(card_of(), other) == "existe"
    assert other.exists() and w.file().read_bytes() == b"PC" * 80_000 and day_of(w)["source"] == "pc"


def test_adopt_refuses_a_card_already_taken_by_the_app(w):
    assert w.desk.adopt(card_of(), audio_file(w)) == "ok"
    assert w.desk.taken(DAY, SHA)[0] == 200
    again = audio_file(w, name="deux.part")
    assert w.desk.adopt(card_of(), again) == "existe" and again.exists()


@pytest.mark.parametrize("data,duree,date", [(b"x" * 10_000, 300, DAY), (AUDIO, 5, DAY), (AUDIO, 5000, DAY),
                                             (AUDIO, 300, "2026-11-27")])
def test_adopt_refuses_out_of_bounds_cards_and_keeps_the_file(w, data, duree, date):
    path = audio_file(w, data)
    assert w.desk.adopt(card_of(data, duree=duree, date=date), path) == "refuse"
    assert path.exists() and not w.file(date).exists() and w.desk._day(date) is None


def test_adopt_refuses_a_size_that_differs_or_a_missing_file(w):
    path = audio_file(w, AUDIO + b"!")
    assert w.desk.adopt(card_of(), path) == "refuse"
    assert w.desk.adopt(card_of(), w.directory / "absent.part") == "refuse"
    assert not w.file().exists()


def test_received_cause_is_ecran_only_within_90_seconds_of_an_unlock(w):
    w.desk._unlock_at = w.mono()
    w.mono.t += 60
    assert w.desk.adopt(card_of(), audio_file(w)) == "ok"
    assert day_of(w)["received_cause"] == "ecran" and w.desk._unlock_at is not None


def test_received_cause_is_auto_after_the_window(w):
    w.desk._unlock_at = w.mono()
    w.mono.t += 120
    assert w.desk.adopt(card_of(), audio_file(w)) == "ok"
    assert day_of(w)["received_cause"] == "auto"


def test_source_survives_a_restart_and_an_old_state_reads_as_pc(w):
    w.desk.adopt(card_of(), audio_file(w))
    assert w.new_desk()._day(DAY)["source"] == "auto"
    assert topo.TopoDesk._clean_day({"card": None})["source"] == "pc"
    assert topo.TopoDesk._clean_day({"card": None, "source": "x"})["source"] == "pc"


# ---------------------------------------------------------------- relève du PC
def test_a_pc_fetch_finds_the_auto_card_and_does_not_call_the_drive(w):
    w.desk.adopt(card_of(), audio_file(w))
    w.drive.publish(mp3=b"PC" * 80_000)
    w.fetch("demande")
    assert w.result() == "auto" and w.drive.calls == [] and w.file().read_bytes() == AUDIO


def test_the_auto_topo_arriving_during_a_pc_download_wins(tmp_path):
    w = make_world(tmp_path, scope=True)
    w.drive.publish(mp3=b"PC" * 80_000)
    real = w.drive.download

    def download(auth, file_id, max_bytes, sink, stream_fetch=None):
        out = real(auth, file_id, max_bytes, sink, stream_fetch)
        if file_id.endswith(".mp3") and not day_of(w):
            assert w.desk.adopt(card_of(), audio_file(w)) == "ok"
        return out
    w.drive.download = download
    w.fetch("demande")
    assert w.result() == "auto" and w.file().read_bytes() == AUDIO and day_of(w)["source"] == "auto"
    assert list((w.directory / "tmp").iterdir()) == []


def test_the_pc_fetch_is_held_during_a_making_then_freed_after_a_failure(tmp_path):
    w = make_world(tmp_path, scope=True)
    w.drive.publish(mp3=b"PC" * 80_000)
    w.desk.auto.making_now = True
    w.fetch("minuteur")
    assert w.result() == "auto_en_cours" and w.drive.calls == []
    w.fetch("ecran")
    assert w.result() == "auto_en_cours" and w.drive.calls == []
    w.desk.auto.making_now = False   # fabrication échouée : la relève du PC reprend
    w.fetch("minuteur")
    assert w.result() == "nouveau" and w.drive.calls


def test_a_voice_request_passes_through_the_hold(tmp_path):
    w = make_world(tmp_path, scope=True)
    w.drive.publish(mp3=b"PC" * 80_000)
    w.desk.auto.making_now = True
    w.fetch("demande")
    assert w.result() == "nouveau" and w.drive.calls


def test_without_the_pc_drive_scope_and_with_auto_on_the_fetch_is_absent_without_a_call(w):
    assert w.desk.inactive_reason() == ""
    w.fetch("demande")
    assert w.result() == "absent" and w.drive.calls == []


def test_without_the_pc_drive_scope_and_auto_off_the_topo_is_inactive(tmp_path):
    w = make_world(tmp_path, auto_on=False)
    assert w.desk.inactive_reason() == "drive_scope"
    w.config.pop("topo_auto")
    assert w.desk.inactive_reason() == "drive_scope"


def test_with_the_pc_scope_the_fetch_still_calls_the_drive(tmp_path):
    w = make_world(tmp_path, scope=True)
    w.drive.publish()
    w.fetch()
    assert w.result() == "nouveau"


# ---------------------------------------------------------------- décision
def test_decide_counts_an_auto_card_as_drive_access(w):
    w.desk.adopt(card_of(), audio_file(w))
    assert w.desk.decide("deverrouillage", FACTS, at(8, 1))["decision"] == "play"


def test_decide_without_card_and_scope_says_drive_scope(w):
    body = w.desk.decide("deverrouillage", FACTS, at(8, 1))
    assert (body["decision"], body["reason"]) == ("none", "drive_scope")


def test_only_one_automatic_start_per_day_whatever_the_fingerprint(w):
    w.desk.adopt(card_of(), audio_file(w))
    assert w.desk.decide("deverrouillage", FACTS, at(8, 1))["decision"] == "play"
    assert w.desk._auto_played() == {SHA}
    # une autre empreinte le même jour (simulée) : plus de départ seul
    day_of(w)["card"] = card_of(b"autre" * 40_000).to_dict()
    (w.directory / f"topo-{DAY}.mp3").write_bytes(b"autre" * 40_000)
    body = w.desk.decide("deverrouillage", FACTS, at(8, 2))
    assert (body["decision"], body["reason"]) == ("none", "deja_joue")
    assert w.desk._auto_played() == {SHA}   # intact
    assert w.desk._settled(day_of(w), at(8, 3)) is True
    assert topo.TopoDesk._day_played(day_of(w)) is True and topo.TopoDesk._day_played(None) is False


def test_a_day_without_any_playback_is_not_played():
    assert topo.TopoDesk._day_played({"auto_played_sha": []}) is False


# ---------------------------------------------------------------- minuteur, vue, voix
def test_tick_kicks_the_auto_before_the_window_test(tmp_path):
    w = make_world(tmp_path, hour=5)
    w.clock.set(5, 30)
    w.desk.tick()
    assert w.desk.auto.kicks == ["minuteur"] and w.drive.calls == []


def test_a_failing_auto_kick_never_breaks_tick_and_logs_only_its_class(w, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.topo")
    w.desk.auto.boom = True
    w.desk.tick()
    messages = [r.getMessage() for r in caplog.records]
    assert "topo : crochet auto en échec (RuntimeError)" in messages and not any("prive" in m for m in messages)


def test_fetch_kicks_the_auto_first_with_its_cause_even_when_off(w):
    w.config["topo_mode"] = "off"
    assert w.desk.fetch("ecran")[0] == 503
    w.desk.fetch("demande")
    assert w.desk.auto.kicks == ["ecran", "demande"]


def test_next_wait_wakes_at_least_every_five_minutes(w):
    for hour, minute in ((5, 15), (6, 3), (9, 59)):
        w.clock.set(hour, minute)
        assert 1.0 <= w.desk._next_wait() <= 300


def test_state_view_carries_the_auto_block(w):
    assert w.desk.state_view()["auto"] == {"on": True, "etat": "ecriture", "code": "", "drive": ""}
    w.desk.auto = None
    assert w.desk.state_view()["auto"] == {"on": True, "etat": "", "code": "", "drive": ""}
    w.config["topo_auto"] = "off"
    assert w.desk.state_view()["auto"]["on"] is False


def spoken(w: World) -> list[str]:
    return [data["text"] for kind, data in w.bus.events if kind == "reply"]


def wait_for_topo(w: World) -> None:
    w.desk._bonjour_wait = {"until": w.mono() + topo.BONJOUR_WAIT_S, "locked_ok": True, "source": "topo"}


def test_absent_while_making_says_preparing_and_keeps_the_wait(w):
    w.desk.auto.making_now = True
    wait_for_topo(w)
    w.fetch("demande")
    assert spoken(w) == [topo.PREPARING] and w.desk._bonjour_wait is not None
    w.mono.t += 60
    assert w.desk.adopt(card_of(), audio_file(w)) == "ok"
    command = w.desk.wait_part()["command"]
    assert command["action"] == "play" and command["cause"] == "voix" and command["date"] == DAY


def test_a_topo_ready_after_the_wait_is_announced_not_played(w):
    w.desk.auto.making_now = True
    wait_for_topo(w)
    w.fetch("demande")
    w.mono.t += topo.BONJOUR_WAIT_S + 10
    assert w.desk.adopt(card_of(), audio_file(w)) == "ok"
    assert w.desk.wait_part()["command"] is None and spoken(w) == [topo.PREPARING, topo.LATE]


def test_absent_without_a_making_keeps_the_old_phrase(w):
    wait_for_topo(w)
    w.fetch("demande")
    assert spoken(w) == [topo.NO_TOPO_TODAY] and w.desk._bonjour_wait is None


def test_rules_bounds_helper():
    assert topo_rules.bounds(card_of()) == ""
    assert topo_rules.bounds(card_of(b"x" * 5)) == "taille"
    assert topo_rules.bounds(card_of(duree=10)) == "duree"
