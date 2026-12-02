"""1.51 : règles pures du topo (fiche, admission R3, décision, phrases). Aucune E/S, aucune horloge réelle."""
from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone

import pytest

from clovis import topo_rules
from clovis.topo_rules import Card

TZ = timezone(timedelta(hours=1))
DAY = "2026-11-28"
SHA = "a" * 64


def at(hour: int, minute: int = 0, day: int = 28) -> datetime:
    return datetime(2026, 11, day, hour, minute, tzinfo=TZ)


def card(made: datetime | None = None, sha: str = SHA, date: str = DAY) -> Card:
    return Card(date, made or at(6, 30), sha, 2_000_000, 600)


def raw(**changes) -> bytes:
    fields = {"date": DAY, "fabriqué_à": "2026-11-28T06:30:00+01:00", "sha256": SHA, "octets": 2_000_000, "durée_s": 600}
    fields.update(changes)
    return json.dumps({k: v for k, v in fields.items() if v is not ...}, ensure_ascii=False).encode("utf-8")


# ---------------------------------------------------------------- fiche
def test_a_valid_card_is_read_with_accented_keys_exactly():
    result = topo_rules.parse_card(raw(), DAY)
    assert isinstance(result, Card) and result.octets == 2_000_000 and result.duree_s == 600 and result.sha256 == SHA


def test_ascii_spelling_of_the_accented_keys_is_refused():
    plain = json.dumps({"date": DAY, "fabrique_a": "2026-11-28T06:30:00+01:00", "sha256": SHA, "octets": 2_000_000,
                        "duree_s": 600}).encode()
    assert topo_rules.parse_card(plain, DAY) == "champs"


@pytest.mark.parametrize("missing", ["date", "fabriqué_à", "sha256", "octets", "durée_s"])
def test_a_missing_key_is_refused(missing):
    assert topo_rules.parse_card(raw(**{missing: ...}), DAY) == "champs"


def test_one_key_too_many_is_refused():
    assert topo_rules.parse_card(raw(extra="x"), DAY) == "champs"


def test_card_size_limit_is_4096_bytes():
    base = raw()
    ok = base[:-1] + b" " * (4096 - len(base)) + b"}"
    assert len(ok) == 4096 and isinstance(topo_rules.parse_card(ok, DAY), Card)
    assert topo_rules.parse_card(ok[:-1] + b" }", DAY) == "champs"   # 4 097 octets


@pytest.mark.parametrize("payload", [b"", b"pas du json", b"[]", b"\xff\xfe", b'"x"'])
def test_garbage_is_refused_as_champs(payload):
    assert topo_rules.parse_card(payload, DAY) == "champs"


def test_card_date_must_equal_the_file_name_date():
    assert topo_rules.parse_card(raw(date="2026-11-27"), DAY) == "date"
    assert topo_rules.parse_card(raw(date="2026-13-45"), "2026-13-45") == "date"


@pytest.mark.parametrize("made", ["2026-11-28T06:30:00", "pas une date", "2026-11-27T23:00:00+01:00", 12, "2026-11-29T00:10:00+01:00"])
def test_made_at_needs_an_offset_and_the_same_local_day(made):
    assert topo_rules.parse_card(raw(**{"fabriqué_à": made}), DAY) == "fabrication"


@pytest.mark.parametrize("sha", ["A" * 64, "a" * 63, "a" * 65, "g" * 64, 5])
def test_sha_is_64_lowercase_hex(sha):
    assert topo_rules.parse_card(raw(sha256=sha), DAY) == "empreinte"


@pytest.mark.parametrize("octets,ok", [(99_999, False), (100_000, True), (41_943_040, True), (41_943_041, False),
                                       (True, False), ("2000000", False), (2.5, False)])
def test_octets_bounds(octets, ok):
    result = topo_rules.parse_card(raw(octets=octets), DAY)
    assert (isinstance(result, Card)) is ok and (ok or result == "taille")


@pytest.mark.parametrize("seconds,ok", [(29, False), (30, True), (107, True), (240, True), (1200, True), (1201, False), (False, False), (600.0, False)])
def test_duration_bounds(seconds, ok):
    result = topo_rules.parse_card(raw(**{"durée_s": seconds}), DAY)
    assert (isinstance(result, Card)) is ok and (ok or result == "duree")


def test_card_round_trips_through_its_dict():
    original = card()
    assert Card.from_dict(original.to_dict()) == original
    assert Card.from_dict({"date": DAY}) is None and Card.from_dict("x") is None


# ---------------------------------------------------------------- entrée Drive
def test_entry_must_match_size_and_checksum_when_present():
    c = card()
    assert topo_rules.check_entry(c, {"size": "2000000"}) == ""
    assert topo_rules.check_entry(c, {"size": "2000000", "sha256Checksum": SHA.upper()}) == ""
    assert topo_rules.check_entry(c, {"size": "2000001"}) == "taille"
    assert topo_rules.check_entry(c, {}) == "taille"
    assert topo_rules.check_entry(c, {"size": "2000000", "sha256Checksum": "b" * 64}) == "empreinte"


# ---------------------------------------------------------------- R3
def test_yesterdays_card_is_never_admitted_even_at_00h01():
    assert topo_rules.admit(card(date="2026-11-27", made=at(7, 0, day=27)), at(0, 1), set()) == "veille"
    assert topo_rules.admit(card(date="2026-11-27", made=at(7, 0, day=27)), at(8, 0), set()) == "veille"


def test_made_before_04h00_is_refused():
    assert topo_rules.admit(card(made=at(3, 58)), at(3, 59), set()) == "trop_tot"
    assert topo_rules.admit(card(made=at(3, 59)), at(8, 0), set()) == "trop_tot"
    assert topo_rules.admit(card(made=at(4, 0)), at(8, 0), set()) == ""


def test_made_in_the_future_beyond_ten_minutes_is_refused():
    assert topo_rules.admit(card(made=at(8, 10)), at(8, 0), set()) == ""
    assert topo_rules.admit(card(made=at(8, 11)), at(8, 0), set()) == "futur"


def test_a_checksum_already_played_alone_is_refused():
    assert topo_rules.admit(card(), at(8, 0), {SHA}) == "deja_joue"
    assert topo_rules.admit(card(), at(8, 0), {"b" * 64}) == ""


def test_noon_cut_off():
    assert topo_rules.admit(card(), at(11, 59), set()) == ""
    assert topo_rules.admit(card(), at(12, 0), set()) == "apres_midi"


def test_made_at_is_compared_in_the_phone_time_zone():
    made_in_utc = datetime(2026, 11, 28, 3, 30, tzinfo=timezone.utc)   # 04 h 30 à +01:00
    assert topo_rules.admit(card(made=made_in_utc), at(8, 0), set()) == ""


# ---------------------------------------------------------------- décision
FACTS = {"ringer": "normal", "dnd": False, "call": False, "music": False, "volume_zero": False, "copilot_quiet": ""}
SETTINGS = {"topo_mode": "on", "topo_quiet_ask": "oui", "topo_vibrate": "demande", "copilot": "on", "connected": True,
            "has_drive": True}


def day(**over) -> dict:
    return {"card": card(), "ready": True, "auto_played": set(), "proposed_sha": "", "notified_sha": "", **over}


def decide(facts=None, d="unset", settings=None, trigger="deverrouillage", now=None, unlock=None, mono=100.0):
    return topo_rules.decide(trigger, {**FACTS, **(facts or {})}, day() if d == "unset" else d,
                             {**SETTINGS, **(settings or {})}, now or at(8, 0), unlock, mono)


def test_plain_unlock_plays():
    assert decide() == ("play", "deverrouillage")


@pytest.mark.parametrize("settings,reason", [({"topo_mode": "off"}, "off"), ({"connected": False}, "non_relie"),
                                             ({"has_drive": False}, "drive_scope")])
def test_inactive_comes_first(settings, reason):
    assert decide(settings=settings, facts={"call": True}) == ("none", reason)


def test_no_topo_gives_absent():
    assert decide(d=None) == ("none", "absent")
    assert decide(d=day(ready=False)) == ("none", "absent")
    assert decide(d=day(card=None)) == ("none", "absent")


def test_admission_refusal_wins_over_phone_facts():
    assert decide(now=at(12, 0), facts={"call": True}) == ("none", "apres_midi")
    assert decide(d=day(auto_played={SHA})) == ("none", "deja_joue")


def test_relieve_only_counts_within_90_seconds_of_the_unlock():
    assert decide(trigger="releve", unlock=10.0, mono=100.0) == ("play", "releve_90s")
    assert decide(trigger="releve", unlock=10.0, mono=101.0) == ("none", "hors_delai")
    assert decide(trigger="releve", unlock=None) == ("none", "hors_delai")


def test_call_music_and_zero_volume_notify_even_when_quiet_ask_is_on():
    assert decide(facts={"call": True}) == ("notify", "appel")
    assert decide(facts={"music": True}) == ("notify", "musique")
    assert decide(facts={"volume_zero": True}) == ("notify", "volume0")
    assert decide(facts={"call": True, "music": True}) == ("notify", "appel")


@pytest.mark.parametrize("facts,reason", [({"ringer": "silencieux"}, "sonnerie"), ({"dnd": True}, "ne-pas-deranger"),
                                          ({"ringer": "vibreur"}, "vibreur")])
def test_quiet_phone_proposes_when_the_copilot_may_speak(facts, reason):
    assert decide(facts=facts) == ("propose", reason)


@pytest.mark.parametrize("settings,facts", [({"topo_quiet_ask": "non"}, {}), ({"copilot": "off"}, {}),
                                            ({}, {"copilot_quiet": "appel"})])
def test_quiet_phone_notifies_when_it_may_not_ask(settings, facts):
    assert decide(facts={"ringer": "silencieux", **facts}, settings=settings) == ("notify", "sonnerie")


def test_vibrate_plays_when_the_setting_says_so():
    assert decide(facts={"ringer": "vibreur"}, settings={"topo_vibrate": "joue"}) == ("play", "deverrouillage")
    assert decide(facts={"ringer": "silencieux"}, settings={"topo_vibrate": "joue"}) == ("propose", "sonnerie")


def test_already_proposed_or_notified_for_this_checksum_gives_none():
    assert decide(facts={"ringer": "silencieux"}, d=day(proposed_sha=SHA)) == ("none", "deja_propose")
    assert decide(facts={"call": True}, d=day(notified_sha=SHA)) == ("none", "deja_propose")
    assert decide(facts={"call": True}, d=day(notified_sha="b" * 64)) == ("notify", "appel")
    assert decide(d=day(notified_sha=SHA)) == ("play", "deverrouillage")   # plus de silence : lecture


# ---------------------------------------------------------------- phrases
@pytest.mark.parametrize("text", ["mon topo", "Lis mon topo", "joue mon topo", "Mets mon topo !", "reprends mon topo", "le topo",
                                  "Hey Jarvis, mon topo"])
def test_play_phrases(text):
    assert topo_rules.phrase(text) == "play"


@pytest.mark.parametrize("text", ["stop", "arrête", "Arrête le topo", "stop le topo", "pause"])
def test_stop_phrases_need_an_active_topo(text):
    assert topo_rules.phrase(text) is None
    assert topo_rules.phrase(text, active=True) == "stop"


@pytest.mark.parametrize("text", ["lis mon topo de demain", "", "stop tout", "lis moi mon topo du matin s'il te plait"])
def test_other_sentences_are_not_for_the_topo(text):
    assert topo_rules.phrase(text, active=True) is None


def test_ids_and_names_never_cross_other_rows():
    import re
    assert re.fullmatch(topo_rules.TOPO_ID_RE, "b720261128")
    assert not re.fullmatch(topo_rules.TOPO_ID_RE, "b820261128") and not re.fullmatch(topo_rules.TOPO_ID_RE, "b920261128")
    assert re.fullmatch(topo_rules.NAME_RE, "topo-2026-11-28.mp3") and re.fullmatch(topo_rules.NAME_RE, "topo-2026-11-28.json")
    assert not re.fullmatch(topo_rules.NAME_RE, "topo-2026-11-28.wav")


def test_a_deeply_nested_card_is_refused_as_champs_not_a_crash():
    assert topo_rules.parse_card(b"[" * 4000, "2026-11-28") == "champs"
    assert topo_rules.parse_card(b'{"a":' * 1000, "2026-11-28") == "champs"


# ---------------------------------------------------------------- 1.71 : pourquoi la règle a laissé passer (journal)
@pytest.mark.parametrize("text,active,reason", [
    ("lis moi mon topo du matin s'il te plait", False, "longue"),
    ("je ne veux pas mon topo", False, "negation"),
    ("mon topo de demain", False, "negation"),
    ("envoie le topo à Paul", False, "autre_demande"),
    ("c'est quoi un topo", False, "question"),
    ("arrête le topo", False, "arret_inactif"),
    ("mon topo pause", False, "arret_inactif"),
    ("mon topo", False, None),             # prise par la règle : rien à expliquer
    ("arrête le topo", True, None),
    ("mon todo", False, None),             # aucun mot de topo
    ("stop", False, None),
    ("", False, None)])
def test_left_reason_names_why_the_rule_let_the_phrase_go(text, active, reason):
    assert topo_rules.left_reason(text, active) == reason


def test_left_reason_never_returns_the_text():
    reason = topo_rules.left_reason("je ne veux pas mon topo secret", False)
    assert reason in {"longue", "negation", "autre_demande", "question", "arret_inactif"}
