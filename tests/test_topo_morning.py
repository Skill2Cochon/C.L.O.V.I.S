"""19.4 : le topo du matin fabriqué ici (`TopoMorning`). Faux fabricant, moteur, étagère Drive, horloges : aucun réseau."""
from __future__ import annotations

import json
import logging
import os
import threading
from datetime import date
from pathlib import Path
from types import SimpleNamespace

import pytest

from clovis import topo_engine, topo_morning
from clovis.google_auth import GoogleError
from tests.test_topo_adopt import AUDIO, AutoHub, make_world
from tests.test_topo_store import DAY, at

SCRIPT = SimpleNamespace(mails=2, repliques=[SimpleNamespace(qui="A", texte="Bonjour Alex", ton="neutre", partie="ouverture"),
                                             SimpleNamespace(qui="B", texte="Ah, la pluie", ton="curieux", partie="meteo")])


class Hub(AutoHub):
    """Compte relié, droit `drivefile` réglable, retraits notés."""

    def __init__(self) -> None:
        super().__init__(drive=False)
        self.file_scope, self.dropped = False, []

    def has_scope(self, service: str) -> bool:
        return self.file_scope if service == "drivefile" else super().has_scope(service)

    def drop_scope(self, service: str) -> None:
        self.dropped.append(service)
        self.file_scope = False


class Maker:
    def __init__(self) -> None:
        self.calls, self.code, self.error, self.gate = [], "", None, None
        self.scripts = {}

    def make(self, day, city="", now_local=None, excluded=(), mode="duo", on_demand=True, format="analyse", length="defaut"):
        self.calls.append({"day": day, "city": city, "now": now_local, "excluded": excluded, "on_demand": on_demand,
                           "format": format, "length": length})
        if self.gate is not None:
            self.gate.wait(5)
        if self.error is not None:
            raise self.error
        if self.code:
            return SimpleNamespace(state="failed", code=self.code)
        self.scripts[day.isoformat()] = SCRIPT
        return SimpleNamespace(state="scripted", code="")

    def script_of(self, day):
        return self.scripts.get(day)


class Engine:
    name = "fake"

    def __init__(self) -> None:
        self.calls, self.error, self.kind, self.during = [], None, "mp3", None

    def render(self, lines, out_path, config, workdir, today):
        self.calls.append({"lines": lines, "out": Path(out_path), "workdir": Path(workdir), "today": today})
        if self.during:
            self.during()
        if self.error:
            raise topo_engine.EngineError(self.error)
        Path(out_path).write_bytes(AUDIO)
        return topo_engine.AudioResult(Path(out_path), self.kind, 300, len(AUDIO), 7500, 0.07, 2)


class Shelf:
    def __init__(self) -> None:
        self.calls, self.fail = [], []

    def store(self, day, audio_path, kind, card, folders):
        self.calls.append({"day": day, "path": Path(audio_path), "kind": kind, "card": card, "folders": dict(folders),
                           "exists": Path(audio_path).is_file()})
        if self.fail:
            error = self.fail.pop(0)
            error.folders = {"root": "R"}
            raise error
        return {"code": "ok", "octets": len(AUDIO)}, {"root": "R", "topos": "T"}


class Rig:
    def __init__(self, tmp_path: Path, hour: int = 6, minute: int = 0, scope: bool = False) -> None:
        self.w = make_world(tmp_path, hour=hour)
        self.w.hub.file_scope = False
        self.w.desk._hub = self.hub = Hub()
        self.hub.file_scope = scope
        self.w.clock.set(hour, minute)
        self.maker, self.engine, self.shelf, self.zone = Maker(), Engine(), Shelf(), "Europe/Brussels"
        self.has_key, self.engine_ok = True, True
        self.auto = self.build()

    def build(self) -> topo_morning.TopoMorning:
        auto = topo_morning.TopoMorning(self.w.desk, self.hub, lambda: self.maker, lambda cfg: self.engine if self.engine_ok else None,
                                        lambda: self.shelf, self.w.clock, self.w.mono, lambda: self.zone,
                                        has_key=lambda cfg: self.has_key)
        self.w.desk.auto = auto
        return auto

    def kick(self, cause: str = "minuteur") -> None:
        self.auto.kick(cause)
        self.auto.join(10)

    def at(self, hour: int, minute: int = 0, day: int = 28) -> None:
        self.w.clock.set(hour, minute, day)

    @property
    def st(self) -> dict:
        return self.auto._st

    @property
    def dir(self) -> Path:
        return self.w.directory / "auto"


@pytest.fixture
def rig(tmp_path):
    return Rig(tmp_path)


# ---------------------------------------------------------------- conditions
def test_switch_off_means_nothing_at_all(rig):
    rig.w.config["topo_auto"] = "off"
    rig.kick()
    rig.w.config["topo_auto"] = "on"
    rig.w.config["topo_mode"] = "off"
    rig.kick()
    assert rig.maker.calls == [] and not (rig.w.directory / "topo-auto-etat.json").exists()


@pytest.mark.parametrize("hour,minute,cause,started", [(5, 14, "minuteur", False), (5, 15, "minuteur", True),
                                                       (11, 59, "ecran", True), (12, 0, "minuteur", False),
                                                       (3, 59, "demande", False), (4, 0, "demande", True),
                                                       (13, 30, "demande", True), (4, 30, "minuteur", False)])
def test_the_time_window_and_the_voice_exception(tmp_path, hour, minute, cause, started):
    rig = Rig(tmp_path, hour, minute)
    rig.kick(cause)
    assert bool(rig.maker.calls) is started
    if started:
        assert rig.maker.calls[0]["on_demand"] is (cause == "demande")


def test_prerequisites_in_order_without_burning_an_attempt(rig):
    rig.hub.linked, rig.has_key, rig.engine_ok = False, False, False
    for code, fix in (("non_relie", lambda: setattr(rig.hub, "linked", True)),
                      ("pas_de_modele", lambda: setattr(rig, "has_key", True)),
                      ("pas_de_cle", lambda: setattr(rig, "engine_ok", True))):
        rig.kick()
        assert (rig.st["etat"], rig.st["code"], rig.st["tentatives"]) == ("echec", code, 0) and rig.maker.calls == []
        fix()
    rig.kick()
    assert rig.st["etat"] == "pret" and rig.st["tentatives"] == 1 and len(rig.maker.calls) == 1


def test_a_missing_maker_is_an_unlinked_account(rig):
    rig.auto._maker_of = lambda: None
    rig.kick()
    assert (rig.st["etat"], rig.st["code"], rig.st["tentatives"]) == ("echec", "non_relie", 0)


def test_no_making_when_a_card_of_the_day_exists(rig):
    from tests.test_topo_adopt import audio_file, card_of
    rig.w.desk.adopt(card_of(), audio_file(rig.w))
    rig.kick()
    assert rig.maker.calls == [] and rig.engine.calls == []


# ---------------------------------------------------------------- fabrication complète
def test_a_full_making_adopts_the_topo_and_logs_numbers_only(rig, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    rig.kick("minuteur")
    call = rig.maker.calls[0]
    assert (call["day"], call["city"], call["excluded"], call["format"], call["length"]) == (
        date(2026, 11, 28), "Brussels", (), "analyse", "defaut")
    assert call["now"].utcoffset() is not None
    lines = rig.engine.calls[0]["lines"]
    assert [x.texte for x in lines][0] == "Bonjour Alex" and "Ah, la pluie" in [x.texte for x in lines]
    assert any("2 messages" in x.texte for x in lines)   # la réplique fixe du nombre de mails
    assert rig.engine.calls[0]["out"] == rig.dir / f"topo-{DAY}.part" and rig.engine.calls[0]["workdir"] == rig.dir
    day = rig.w.desk._day(DAY)
    assert day["source"] == "auto" and rig.w.file().read_bytes() == AUDIO
    assert day["card"]["octets"] == len(AUDIO) and day["card"]["durée_s"] == 300
    assert (rig.st["etat"], rig.st["code"], rig.st["tentatives"], rig.st["drive"]) == ("pret", "", 1, "")
    assert rig.w.desk.state_view()["auto"] == {"on": True, "etat": "pret", "code": "", "drive": ""}
    messages = [r.getMessage() for r in caplog.records]
    assert "topo auto : audio (moteur fake, genre mp3, blocs 2, duree_s 300, octets %d, jetons 7500, millimes 70)" % len(AUDIO) in messages
    assert "topo auto : pret (source auto)" in messages
    assert not any("Bonjour" in m or "pluie" in m for m in messages)
    assert not (rig.dir / f"topo-{DAY}.part").exists() and (rig.dir / f"topo-{DAY}.audio").read_bytes() == AUDIO
    if os.name != "nt":
        assert (rig.dir / f"topo-{DAY}.audio").stat().st_mode & 0o777 == 0o600
    saved = json.loads((rig.w.directory / "topo-auto-etat.json").read_text(encoding="utf-8"))
    assert saved["date"] == DAY and saved["etat"] == "pret" and saved["tentatives"] == 1


def test_the_settings_format_and_length_reach_the_maker(rig):
    rig.w.config.update(topo_format="debat", topo_length="long")
    rig.kick()
    assert (rig.maker.calls[0]["format"], rig.maker.calls[0]["length"]) == ("debat", "long")


def test_no_double_making_and_the_hold_lasts_fifteen_minutes(rig):
    rig.maker.gate = threading.Event()
    rig.auto.kick("minuteur")
    rig.auto.kick("minuteur")
    rig.auto.kick("demande")
    assert rig.auto.holding("minuteur") and rig.auto.holding("ecran") and not rig.auto.holding("demande")
    assert rig.st["etat"] == "ecriture" and rig.auto.view()["etat"] == "ecriture"
    rig.w.mono.t += 901
    assert rig.auto.making() is False and rig.auto.holding("minuteur") is False
    rig.maker.gate.set()
    rig.auto.join(10)
    assert len(rig.maker.calls) == 1 and rig.st["etat"] == "pret" and not rig.auto.making()
    rig.kick()
    assert len(rig.maker.calls) == 1


def test_a_failure_waits_five_minutes_then_two_attempts_at_most(rig):
    rig.engine.error = "quota"
    rig.kick()
    assert (rig.st["etat"], rig.st["code"], rig.st["tentatives"]) == ("echec", "quota", 1)
    rig.kick()
    assert len(rig.engine.calls) == 1   # pas avant 5 minutes
    rig.w.mono.t += 301
    rig.kick()
    assert (rig.st["code"], rig.st["tentatives"], len(rig.engine.calls)) == ("quota", 2, 2)
    rig.w.mono.t += 3000
    rig.engine.error = None
    rig.kick()
    assert len(rig.engine.calls) == 2 and rig.st["etat"] == "echec" and rig.w.desk._day(DAY) is None


def test_maker_codes_are_kept_as_they_are(rig):
    rig.maker.code = "ecriture"
    rig.kick()
    assert (rig.st["etat"], rig.st["code"], rig.st["tentatives"]) == ("echec", "ecriture", 1) and rig.engine.calls == []


def test_a_busy_maker_costs_no_attempt(rig):
    rig.maker.code = "en_cours"
    rig.kick()
    assert (rig.st["etat"], rig.st["tentatives"]) == ("attente", 0)
    rig.maker.code = ""
    rig.kick()
    assert rig.st["etat"] == "attente"   # une minute avant de réessayer : pas de boucle de kicks
    rig.w.mono.t += topo_morning.REFUND_S + 1
    rig.kick()
    assert rig.st["etat"] == "pret" and rig.st["tentatives"] == 1


def test_an_engine_failure_code_is_kept_and_the_part_is_removed(rig):
    rig.engine.error = "taille"
    rig.kick()
    assert rig.st["code"] == "taille" and not (rig.dir / f"topo-{DAY}.part").exists()


def test_the_card_may_not_come_from_a_pc_topo_arriving_meanwhile(rig):
    from tests.test_topo_adopt import audio_file, card_of
    rig.engine.during = lambda: rig.w.desk.adopt(card_of(b"pc" * 70_000), audio_file(rig.w, b"pc" * 70_000, "pc.part"))
    rig.kick()
    assert (rig.st["etat"], rig.st["code"]) == ("echec", "existe") and not (rig.dir / f"topo-{DAY}.part").exists()
    assert rig.w.file().read_bytes() == b"pc" * 70_000


def test_an_unexpected_error_becomes_interne_and_the_class_only_is_logged(rig, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    rig.maker.error = RuntimeError("texte prive")
    rig.kick()
    assert (rig.st["etat"], rig.st["code"]) == ("echec", "interne") and not rig.auto.making()
    assert any("RuntimeError" in r.getMessage() for r in caplog.records)
    assert not any("prive" in r.getMessage() for r in caplog.records)
    rig.maker.error = None
    rig.w.mono.t += 301
    rig.kick()
    assert rig.st["etat"] == "pret"   # le verrou est bien rendu


# ---------------------------------------------------------------- Drive
def test_the_drive_gets_the_kept_copy_after_the_adoption(tmp_path):
    rig = Rig(tmp_path, scope=True)
    rig.kick()
    call = rig.shelf.calls[0]
    assert call["day"] == date(2026, 11, 28) and call["kind"] == "mp3" and call["exists"] and call["path"].name == f"topo-{DAY}.audio"
    assert call["card"]["sha256"] == rig.w.desk._day(DAY)["card"]["sha256"]
    assert (rig.st["drive"], rig.st["folders"]) == ("fait", {"root": "R", "topos": "T"}) and not call["path"].exists()
    rig.at(6, 30)
    rig.kick()
    assert len(rig.shelf.calls) == 1


def test_a_wav_result_is_stored_as_wav(tmp_path):
    rig = Rig(tmp_path, scope=True)
    rig.engine.kind = "wav"
    rig.kick()
    assert rig.shelf.calls[0]["kind"] == "wav"


def test_without_the_drive_right_nothing_is_sent_and_no_error(rig):
    rig.kick()
    rig.w.mono.t += 400
    rig.kick()
    assert rig.shelf.calls == [] and rig.st["drive"] == "" and rig.st["etat"] == "pret"


def test_the_drive_retries_five_times_five_minutes_apart_even_after_noon_then_gives_up(tmp_path):
    rig = Rig(tmp_path, scope=True)
    rig.shelf.fail = [GoogleError("network")] * 5
    rig.kick()
    assert (rig.st["drive"], rig.st["essais_drive"], rig.st["folders"]) == ("en_attente", 1, {"root": "R"})
    rig.w.mono.t += 100
    rig.kick()
    assert len(rig.shelf.calls) == 1
    rig.at(13, 0)
    for expected in (2, 3, 4):
        rig.w.mono.t += 301
        rig.kick()
        assert (len(rig.shelf.calls), rig.st["drive"]) == (expected, "en_attente")
    rig.w.mono.t += 301
    rig.kick()
    assert (len(rig.shelf.calls), rig.st["drive"], rig.st["essais_drive"]) == (5, "echec", 5)
    assert not (rig.dir / f"topo-{DAY}.audio").exists()
    rig.w.mono.t += 301
    rig.kick()
    assert len(rig.shelf.calls) == 5


def test_a_drive_right_withdrawn_by_google_is_dropped(tmp_path):
    rig = Rig(tmp_path, scope=True)
    rig.shelf.fail = [GoogleError("drive_scope")]
    rig.kick()
    assert rig.hub.dropped == ["drivefile"] and rig.st["drive"] == ""


def test_a_topo_not_kept_never_reaches_the_drive(tmp_path):
    from tests.test_topo_adopt import audio_file, card_of
    rig = Rig(tmp_path, scope=True)
    rig.engine.during = lambda: rig.w.desk.adopt(card_of(b"pc" * 70_000), audio_file(rig.w, b"pc" * 70_000, "pc.part"))
    rig.kick()
    assert rig.st["code"] == "existe" and rig.shelf.calls == [] and rig.st["drive"] == ""
    assert not (rig.dir / f"topo-{DAY}.audio").exists()


def test_the_copy_is_erased_when_the_date_has_passed(tmp_path):
    rig = Rig(tmp_path)
    rig.kick()
    assert (rig.dir / f"topo-{DAY}.audio").exists()
    rig.at(6, 0, day=29)
    rig.kick("minuteur")   # un nouveau jour : état neuf, restes d'hier effacés, nouvelle fabrication
    assert not (rig.dir / f"topo-{DAY}.audio").exists() and (rig.dir / "topo-2026-11-29.audio").exists()
    assert rig.st["date"] == "2026-11-29" and rig.st["tentatives"] == 1


# ---------------------------------------------------------------- redémarrage
def write_state(rig: Rig, **fields) -> None:
    state = {"date": DAY, "etat": "ecriture", "code": "", "tentatives": 1, "drive": "", "essais_drive": 0, "folders": {}}
    state.update(fields)
    (rig.w.directory / "topo-auto-etat.json").write_text(json.dumps(state), encoding="utf-8")


def test_a_restart_in_the_middle_counts_the_attempt_and_sweeps_old_leftovers(tmp_path):
    rig = Rig(tmp_path)
    write_state(rig, etat="audio")
    for name in ("topo-2026-11-27.part", "topo-2026-11-27.audio", f"topo-{DAY}.audio", "autre.txt"):
        (rig.dir / name).write_bytes(b"x")
    auto = rig.build()
    assert (auto._st["etat"], auto._st["tentatives"]) == ("attente", 1)
    assert sorted(p.name for p in rig.dir.iterdir()) == ["autre.txt", f"topo-{DAY}.audio"]
    rig.auto = auto
    rig.kick()
    assert rig.st["tentatives"] == 2 and rig.st["etat"] == "pret"


def test_a_restart_resumes_the_drive(tmp_path):
    rig = Rig(tmp_path, scope=True)
    rig.shelf.fail = [GoogleError("network")]
    rig.kick()
    assert rig.st["drive"] == "en_attente"
    rig.auto = rig.build()
    assert rig.st["drive"] == "en_attente" and rig.st["essais_drive"] == 1 and rig.st["card"] is not None
    rig.kick()
    assert len(rig.shelf.calls) == 2 and rig.st["drive"] == "fait"


@pytest.mark.parametrize("text", ["", "{", "[1]", '{"etat": 5, "tentatives": "x", "drive": 3, "folders": 1}'])
def test_an_unreadable_state_is_a_new_one(tmp_path, text):
    rig = Rig(tmp_path)
    (rig.w.directory / "topo-auto-etat.json").write_text(text, encoding="utf-8")
    st = rig.build()._st
    assert (st["etat"], st["tentatives"], st["drive"], st["folders"], st["code"]) == ("attente", 0, "", {}, "")


def test_view_is_neutral_for_another_day(tmp_path):
    rig = Rig(tmp_path)
    rig.kick()
    rig.at(6, 0, day=29)
    assert rig.auto.view() == {"on": True, "etat": "attente", "code": "", "drive": ""}
