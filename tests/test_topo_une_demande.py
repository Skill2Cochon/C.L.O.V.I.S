"""29/11/2026 : « mon topo » en UNE demande. Fichier du jour absent du téléphone : Clovis dit « Je vais le chercher. »,
lance la relève à la demande et LIT le topo dès son arrivée (mécanisme de « bonjour », pas dupliqué) ; issue claire quand
rien n'arrive ; phrases tolérantes à la dictée. Aucun réseau, aucune horloge réelle."""
from __future__ import annotations

import threading
import time

import pytest

from clovis import agent_notifs, server, topo, topo_rules
from clovis.google_auth import GoogleError
from tests import notif_harness as nh
from tests.test_topo_store import DAY, FACTS, World, at
from tests.test_topo_voice import events, received
from tests.test_topo_voice import say as _say

BAD = {"sha256": "0" * 64}   # fiche dont l'empreinte ne correspond pas au MP3 : refusée à la réception


# ---------------------------------------------------------------- phrases tolérantes (règles pures)
@pytest.mark.parametrize("text", [
    "mon topo", "Hey Jarvis, mon topo", "mon topos", "mon topot", "le topau", "mon topeau", "mon to po", "Hey Jarvis mon to po",
    "jarvis, lance le topo du matin", "c'est quoi mon topo", "je veux mon topo", "ouvre le topo", "mon top", "le top",
    "Hey Jarvis, le top", "TOPO", "hey topo"])
def test_a_short_phrase_with_the_word_topo_or_its_dictation_variants_means_play(text):
    assert topo_rules.phrase(text, False) == "play" and topo_rules.phrase(text, True) == "play"


@pytest.mark.parametrize("text", [
    "mon todo", "lis mon toto", "ma photo", "le tempo", "ma moto", "mon topographe", "lis moi ma photo du matin",
    "c'est le top", "mon top niveau", "le top des ventes", "top", "le tapo", "mon po"])
def test_false_friends_and_a_loose_top_are_not_the_topo(text):
    assert topo_rules.phrase(text, False) is None and topo_rules.phrase(text, True) is None


def test_a_long_phrase_goes_to_the_model():
    assert topo_rules.phrase("lis moi mon topo du matin svp", False) is None      # 7 mots
    assert topo_rules.phrase("lis moi mon topo du matin", False) == "play"        # 6 mots
    assert topo_rules.phrase("lis moi mon topo du matin s'il te plait", False) is None


@pytest.mark.parametrize("text", ["mon topo de demain", "le topo d'hier", "je ne veux pas mon topo", "jamais mon topo",
                                  "sans le topo"])
def test_a_negation_or_another_day_is_not_a_request_to_play_today(text):
    assert topo_rules.phrase(text, False) is None


@pytest.mark.parametrize("text", ["arrête le topo", "stop topo", "mon topo pause", "coupe le topo", "Hey Jarvis, arrête mon topo",
                                  "pause mon topo", "stoppe mon topo", "mon topo stop"])
def test_a_stop_word_with_the_topo_stops_it_only_when_one_is_active(text):
    assert topo_rules.phrase(text, True) == "stop"
    assert topo_rules.phrase(text, False) is None   # jamais « play » : le mot d'arrêt l'emporte
    assert topo_rules.stop_phrase(text) is True


def test_the_exact_phrases_keep_their_meaning():
    assert topo_rules.phrase("stop", True) == "stop" and topo_rules.phrase("stop", False) is None
    assert topo_rules.phrase("pause", True) == "stop"
    for text in ("lis mon topo", "joue mon topo", "mets mon topo", "reprends mon topo", "le topo"):
        assert topo_rules.phrase(text, False) == "play"


def test_the_assistant_name_is_stripped_like_clovis():
    assert topo_rules.phrase("Ada, mon topo", False, "Ada") == "play"
    assert topo_rules.phrase("hey Ada mon topos", False, "Ada") == "play"
    assert topo_rules.phrase("Ada, mon todo", False, "Ada") is None


# ---------------------------------------------------------------- une demande, un topo qui arrive
@pytest.fixture
def w(tmp_path):
    world = World(tmp_path)
    world.desk.say_fixed = lambda user, spoken: world.bus.emit("reply", {"text": spoken}) or True
    return world


def said(world: World) -> list[str]:
    return [data["text"] for kind, data in world.bus.events if kind == "reply"]


def command(world: World):
    return world.desk.wait_part()["command"]


def done(world: World) -> None:
    deadline = time.time() + 5
    while world.desk._running and time.time() < deadline:
        time.sleep(0.01)
    assert not world.desk._running


def gate(world: World) -> threading.Event:
    """La relève reste suspendue (liste du dossier) jusqu'à `set()` : l'état du téléphone peut changer entre-temps."""
    release, original = threading.Event(), world.drive.list_day

    def slow(auth, folder_id, date):
        assert release.wait(5)
        return original(auth, folder_id, date)

    world.drive.list_day = slow
    return release


def test_one_request_says_one_short_phrase_fetches_and_plays_on_arrival(w):
    w.drive.publish()
    assert w.desk.voice("mon topo") is True
    done(w)
    assert said(w) == ["Je vais le chercher."]
    cmd = command(w)
    assert cmd["action"] == "play" and cmd["cause"] == "voix" and cmd["date"] == DAY and cmd["position_s"] == 0
    assert w.desk._last_fetch["cause"] == "demande" and w.desk._bonjour_wait is None


def test_the_arrival_marks_the_topo_played_so_the_unlock_does_not_play_it_twice(w):
    w.drive.publish()
    w.desk.voice("mon topo")
    done(w)
    assert command(w)["action"] == "play"
    assert w.desk.decide("deverrouillage", FACTS, at(8))["decision"] == "none"


def test_a_tolerant_phrase_takes_the_same_path(w):
    w.drive.publish()
    assert w.desk.voice("Hey Jarvis, mon topos") is True
    done(w)
    assert said(w) == ["Je vais le chercher."] and command(w)["action"] == "play"


def test_it_works_in_the_afternoon_on_demand(w):
    w.clock.set(15, 30)
    w.drive.publish()
    w.desk.voice("mon topo")
    done(w)
    assert command(w)["action"] == "play"


def test_a_topo_already_on_the_phone_plays_at_once_without_a_search(w):
    received(w)
    calls = len(w.drive.calls)
    assert w.desk.voice("mon topo") is True
    assert said(w) == [] and command(w)["action"] == "play" and len(w.drive.calls) == calls


# ---------------------------------------------------------------- issue claire quand rien n'arrive
def test_no_file_today_says_so_in_one_fixed_sentence(w):
    w.desk.voice("mon topo")
    done(w)
    assert said(w) == ["Je vais le chercher.", "Pas de topo aujourd'hui dans votre Drive."]
    assert command(w) is None and w.desk._bonjour_wait is None


@pytest.mark.parametrize("code", ["api_coupee", "portee", "http_403", "revoked", "bad_client"])
def test_a_google_failure_says_the_real_reason(w, code):
    w.drive.publish()
    w.drive.fail["list"] = GoogleError(code)
    w.desk.voice("mon topo")
    done(w)
    assert said(w) == ["Je vais le chercher.", topo.FAILURE_PHRASES[code]]
    assert topo.NOT_READY not in said(w) and topo.NOT_YET not in said(w) and command(w) is None


def test_a_quota_failure_and_an_unreachable_drive_have_their_own_sentences(w):
    for code, phrase in (("quota", topo.QUOTA), ("network", topo.UNREACHABLE), ("http_500", topo.UNREACHABLE)):
        w.bus.events.clear()
        w.desk._failure = None
        w.mono.t += 5000
        w.drive.publish()
        w.drive.fail["list"] = GoogleError(code)
        w.desk.voice("mon topo")
        done(w)
        assert said(w) == ["Je vais le chercher.", phrase], code
    assert len({topo.QUOTA, topo.UNREACHABLE, *topo.FAILURE_PHRASES.values()}) == 7
    assert not any("http_" in text or "403" in text for text in (topo.QUOTA, topo.UNREACHABLE))


def test_an_unexpected_error_says_the_drive_is_unreachable(w, monkeypatch):
    w.drive.publish()
    monkeypatch.setattr(w.drive, "list_day", lambda *a: (_ for _ in ()).throw(RuntimeError("boom")))
    w.desk.voice("mon topo")
    done(w)
    assert said(w) == ["Je vais le chercher.", topo.UNREACHABLE]


def test_a_spoiled_card_says_the_topo_is_damaged(w):
    w.drive.publish(card=BAD)
    w.desk.voice("mon topo")
    done(w)
    assert said(w) == ["Je vais le chercher.", "Le topo du jour est abîmé."] and command(w) is None


def test_a_second_request_during_a_durable_error_gets_the_reason_at_once(w):
    w.drive.publish()
    w.drive.fail["list"] = GoogleError("api_coupee")
    w.desk.voice("mon topo")
    done(w)
    calls = len(w.drive.calls)
    w.desk.voice("mon topo")
    assert said(w) == ["Je vais le chercher.", topo.FAILURE_PHRASES["api_coupee"], topo.FAILURE_PHRASES["api_coupee"]]
    assert len(w.drive.calls) == calls and w.desk._bonjour_wait is None


def test_an_inactive_topo_says_why_and_searches_nothing(w):
    w.config["topo_mode"] = "off"
    w.desk.voice("mon topo")
    assert said(w) == [topo.INACTIVE] and w.drive.calls == []
    w.config["topo_mode"] = "on"
    w.hub.drive = False
    w.desk.voice("mon topo")
    assert said(w)[-1] == topo.NO_DRIVE and w.drive.calls == []


def test_the_fixed_sentences_hold_no_code_and_no_content():
    for text in (topo.SEARCHING, topo.NO_TOPO_TODAY, topo.DAMAGED, topo.QUOTA, topo.UNREACHABLE, topo.UNLINKED, topo.LATE):
        assert text and len(text) <= 80 and "http" not in text
    assert topo.SEARCHING == "Je vais le chercher."
    assert topo.NO_TOPO_TODAY == "Pas de topo aujourd'hui dans votre Drive."
    assert topo.DAMAGED == "Le topo du jour est abîmé."


# ---------------------------------------------------------------- mêmes garde-fous que « bonjour »
def test_a_locked_phone_without_an_attested_voice_does_not_play_and_says_so(w):
    w.desk.locked = lambda: True
    w.drive.publish()
    w.desk.voice("mon topo")
    done(w)
    assert said(w) == [topo.LOCKED] and command(w) is None and w.desk._bonjour_wait is None


def test_a_locked_phone_with_an_attested_voice_plays_on_arrival(w):
    w.desk.locked = lambda: True
    w.drive.publish()
    w.desk.voice("mon topo", check="accepte")
    done(w)
    assert said(w) == ["Je vais le chercher."] and command(w)["action"] == "play"


def test_a_phone_locked_meanwhile_does_not_play_and_says_so(w):
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    w.desk.locked = lambda: True   # l'écran s'est verrouillé pendant la recherche
    release.set()
    done(w)
    assert said(w) == ["Je vais le chercher.", topo.LOCKED] and command(w) is None


def test_a_stop_said_meanwhile_cancels_the_wait(w):
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    assert w.desk._bonjour_wait is not None
    assert w.desk.voice("stop") is False   # rien ne joue : « stop » suit son chemin habituel
    assert w.desk._bonjour_wait is None
    release.set()
    done(w)
    assert command(w) is None and said(w) == ["Je vais le chercher."]


def test_a_tolerant_stop_phrase_also_cancels_the_wait(w):
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    w.desk.voice("arrête mon topo")
    release.set()
    done(w)
    assert command(w) is None


def test_during_an_agent_turn_the_request_is_taken_silently_and_does_not_wait(w):
    w.drive.publish()
    assert w.desk.voice("mon topo", deferred=True) is True
    done(w)
    assert said(w) == [] and w.desk._bonjour_wait is None and command(w) is None
    assert ("find",) in w.drive.calls   # la relève a bien été lancée


def test_an_agent_turn_started_before_the_arrival_blocks_the_reading(w):
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    w.desk.busy = lambda: True
    release.set()
    done(w)
    assert command(w) is None and said(w) == ["Je vais le chercher."]
    w.desk.cancel_wait()   # 29/11 : la lecture attend maintenant la fin du tour ; on coupe le nouvel essai du test


def test_a_topo_arriving_after_90_seconds_of_fetch_is_still_played(w):
    """29/11 (M2) : le délai de 90 s ne compte plus le temps de la relève (avant : annoncé seulement, il fallait redemander)."""
    release = gate(w)
    w.drive.publish()
    w.desk.voice("mon topo")
    w.mono.t += topo.BONJOUR_WAIT_S + 1
    release.set()
    done(w)
    assert command(w)["action"] == "play" and said(w) == ["Je vais le chercher."]


def test_the_wait_is_used_once(w):
    w.drive.publish()
    w.desk.voice("mon topo")
    done(w)
    seq = command(w)["seq"]
    w.drive.publish(mp3=b"ID3" + bytes(range(256)) * 700)   # un autre dépôt, reçu plus tard : l'attente a déjà servi
    w.fetch("demande")
    assert command(w)["seq"] == seq


def test_bonjour_keeps_its_own_behaviour_and_no_second_speech(w):
    w.drive.publish()
    assert w.desk.voice("bonjour") is True
    done(w)
    assert said(w) == ["Bonjour Monsieur. " + topo.NOT_READY]   # inchangé : la phrase « pas prêt » de « bonjour »
    assert command(w)["cause"] == "bonjour"


def test_the_journal_holds_no_content(w, caplog):
    import logging
    caplog.set_level(logging.INFO)
    w.drive.publish()
    w.desk.voice("mon topo")
    done(w)
    text = " ".join(r.getMessage() for r in caplog.records)
    assert "topo : voix (arrivee)" in text and DAY not in text.replace("reçu " + DAY, "")


# ---------------------------------------------------------------- par la route du serveur
@pytest.fixture
def env(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    world = World(tmp_path / "world")
    world.desk._bus = harness.bus
    world.desk.say_fixed = lambda user, spoken: agent_notifs.say_fixed(harness.agent, user, spoken)
    server.ClovisHandler.topo_desk = world.desk
    submitted: list[str] = []
    monkeypatch.setattr(harness.agent, "submit", lambda text, ids=(), source="page": submitted.append(text))
    harness.submitted = submitted
    yield harness, world
    harness.close()


def say(harness, text: str, **extra):
    return _say(harness, text, **{"source": "voix", **extra})


def test_the_route_answers_once_and_never_sends_the_phrase_to_the_model(env):
    harness, world = env
    world.drive.publish()
    assert say(harness, "Hey Jarvis, mon topos") == (202, {"ok": True, "topo": True})
    done(world)
    assert [kind for kind, _ in events(harness)] == ["user", "reply", "idle"]
    assert events(harness)[1][1]["text"] == "Je vais le chercher." and harness.submitted == []
    assert world.desk.wait_part()["command"]["action"] == "play"


def test_a_long_phrase_or_another_day_still_goes_to_the_model(env):
    harness, world = env
    received(world)
    for text in ("lis mon topo de demain", "peux-tu me dire ce que contient mon topo du matin s'il te plait"):
        assert say(harness, text) == (202, {"ok": True})
    assert len(harness.submitted) == 2 and world.desk.wait_part()["command"] is None
