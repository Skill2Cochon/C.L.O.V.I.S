"""1.52 : « suivant », « pause », « allume la lampe » pris par le code, sans modèle (contrat § 6).

Ordre dans `server._chat` : topo (garde « pause » et « stop » quand il joue) -> média -> « parle » -> modèle.
Seulement quand une musique joue (lampe : toujours), jamais pendant un tour, une carte d'accord ou une pièce jointe.
Un topo qui joue : rien n'est intercepté sauf la lampe. Pont en panne ou en retard : le modèle décide.
"""
import logging
import time

import pytest

from clovis import agent_media, phone, server
from tests import notif_harness as nh
from tests.test_topo_voice import env as topo_env  # noqa: F401  (fixture : bureau du topo branché)
from tests.test_topo_voice import events, played, received

PLAYING = {"active": True, "state": "playing", "package": "p", "app": "A", "title": "Titre Inventé", "artist": "Artiste",
           "position_s": 3, "duration_s": 100}
NOTHING = {"active": False, "state": "none", "package": "", "app": "", "title": "", "artist": "", "position_s": 0,
           "duration_s": 0}


class FakePhone:
    def __init__(self, monkeypatch, state=PLAYING):
        self.state = state
        self.reads = 0
        self.calls: list[tuple] = []
        self.read_error: Exception | None = None
        self.control_error: Exception | None = None
        self.delay = 0.0
        self.levels = {"music": {"level": 6, "max": 15}, "ring": {"level": 3, "max": 7}, "alarm": {"level": 3, "max": 7}}
        monkeypatch.setattr(phone, "media_state", self.media_state)
        monkeypatch.setattr(phone, "media_control", self.media_control)
        monkeypatch.setattr(phone, "volume_levels", lambda: self.levels)
        monkeypatch.setattr(phone, "set_volume", lambda stream, level: self.calls.append(("set_volume", stream, level)))
        monkeypatch.setattr(phone, "torch", lambda on: self.calls.append(("torch", on)))

    def media_state(self):
        self.reads += 1
        time.sleep(self.delay)
        if self.read_error is not None:
            raise self.read_error
        return self.state

    def media_control(self, action):
        self.calls.append(("media_control", action))
        if self.control_error is not None:
            raise self.control_error
        return {"state": "paused", "package": "p"}


@pytest.fixture
def world(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    submitted: list[str] = []
    monkeypatch.setattr(harness.agent, "submit", lambda text, ids=(), source="page": submitted.append(text))
    harness.submitted = submitted
    fake = FakePhone(monkeypatch)
    yield harness, fake
    harness.close()


def say(harness, text, **extra):
    return harness.call("/api/chat", {"text": text, **extra})


def replies(harness):
    return [data["text"] for kind, data in events(harness) if kind == "reply"]


# ---------------------------------------------------------------- intercepté quand une musique joue

@pytest.mark.parametrize("text,call,spoken", [
    ("pause", ("media_control", "pause"), "Pause."), ("mets en pause", ("media_control", "pause"), "Pause."),
    ("coupe la musique", ("media_control", "pause"), "Pause."), ("suivant", ("media_control", "next"), "Suivant."),
    ("chanson suivante", ("media_control", "next"), "Suivant."), ("passe", ("media_control", "next"), "Suivant."),
    ("précédent", ("media_control", "previous"), "Précédent."), ("reprends", ("media_control", "play"), "Lecture."),
    ("remets la musique", ("media_control", "play"), "Lecture.")])
def test_music_phrases_are_taken_without_the_model(world, text, call, spoken):
    harness, fake = world
    assert say(harness, text) == (202, {"ok": True, "media": True})
    assert harness.submitted == [] and fake.calls == [call]
    assert [kind for kind, _ in events(harness)] == ["user", "reply", "idle"] and replies(harness) == [spoken]
    assert events(harness)[0][1]["text"] == text


@pytest.mark.parametrize("text,stream_level", [("monte le son", 8), ("plus fort", 8), ("baisse le son", 4), ("moins fort", 4)])
def test_volume_phrases_move_the_music_stream_by_the_step(world, text, stream_level):
    harness, fake = world
    assert say(harness, text)[1] == {"ok": True, "media": True}
    assert fake.calls == [("set_volume", "music", stream_level)] and harness.submitted == []


def test_volume_by_phrase_never_touches_the_ring_or_the_alarm(world):
    harness, fake = world
    for text in ("baisse le son", "moins fort", "baisse le son", "moins fort", "baisse le son"):
        say(harness, text)
    assert {call[1] for call in fake.calls} == {"music"}


@pytest.mark.parametrize("text,on,spoken", [("allume la lampe", True, "Lampe allumée."), ("éteins la lampe", False, "Lampe éteinte.")])
def test_the_lamp_is_taken_without_reading_the_session(world, text, on, spoken):
    harness, fake = world
    fake.state = NOTHING
    assert say(harness, text)[1] == {"ok": True, "media": True}
    assert fake.calls == [("torch", on)] and fake.reads == 0 and replies(harness) == [spoken]


def test_the_assistant_name_in_front_is_fine(world):
    harness, fake = world
    assert say(harness, "Hey Jarvis, suivant")[1] == {"ok": True, "media": True}


# ---------------------------------------------------------------- laissé au modèle

def test_a_longer_phrase_goes_to_the_model_without_reading_the_session(world):
    harness, fake = world
    for text in ("mets du Stromae", "emmène-moi à la gare", "réveille-moi à 7 h", "quel est ce titre ?", "lampe", "lecture"):
        assert say(harness, text) == (202, {"ok": True})
    assert harness.submitted[0] == "mets du Stromae" and len(harness.submitted) == 6
    assert fake.reads == 0 and fake.calls == []


def test_nothing_playing_leaves_music_phrases_to_the_model(world):
    harness, fake = world
    fake.state = NOTHING
    assert say(harness, "suivant") == (202, {"ok": True})
    assert harness.submitted == ["suivant"] and fake.calls == [] and fake.reads == 1


def test_a_paused_session_allows_play_and_previous_only(world):
    harness, fake = world
    fake.state = {**PLAYING, "state": "paused"}
    assert say(harness, "reprends")[1] == {"ok": True, "media": True}
    assert say(harness, "précédent")[1] == {"ok": True, "media": True}
    for text in ("pause", "suivant", "monte le son", "baisse le son"):
        assert say(harness, text)[1] == {"ok": True}
    assert harness.submitted == ["pause", "suivant", "monte le son", "baisse le son"]
    assert fake.calls == [("media_control", "play"), ("media_control", "previous")]


def test_a_stopped_session_is_not_a_session(world):
    harness, fake = world
    fake.state = {**PLAYING, "state": "stopped"}
    assert say(harness, "reprends")[1] == {"ok": True}


def test_a_failing_bridge_leaves_it_to_the_model_and_nothing_is_done(world):
    harness, fake = world
    fake.read_error = phone.PhoneError("pont en panne")
    assert say(harness, "suivant")[1] == {"ok": True}
    assert harness.submitted == ["suivant"] and fake.calls == []


def test_a_slow_bridge_leaves_it_to_the_model(world, monkeypatch):
    harness, fake = world
    monkeypatch.setattr(agent_media, "STATE_TIMEOUT_S", 0.1)
    fake.delay = 0.6
    started = time.monotonic()
    assert say(harness, "suivant")[1] == {"ok": True}
    assert time.monotonic() - started < 0.55 and harness.submitted == ["suivant"] and fake.calls == []


def test_the_setting_turns_the_phrases_off_even_for_the_lamp(world):
    harness, fake = world
    server.save_config({**server.load_config(), "media_phrases": "off"})
    assert say(harness, "suivant")[1] == {"ok": True} and say(harness, "allume la lampe")[1] == {"ok": True}
    assert harness.submitted == ["suivant", "allume la lampe"] and fake.calls == [] and fake.reads == 0


def test_a_running_turn_keeps_the_phrase_for_the_model(world):
    harness, fake = world
    harness.agent._busy.acquire()
    try:
        assert say(harness, "suivant")[1] == {"ok": True} and say(harness, "allume la lampe")[1] == {"ok": True}
    finally:
        harness.agent._busy.release()
    assert harness.submitted == ["suivant", "allume la lampe"] and fake.calls == [] and fake.reads == 0


def test_a_confirmation_card_keeps_the_phrase_for_the_model(world):
    harness, fake = world
    harness.agent._awaiting_confirmation = True
    try:
        assert say(harness, "suivant")[1] == {"ok": True}
    finally:
        harness.agent._awaiting_confirmation = False
    assert harness.submitted == ["suivant"] and fake.calls == []


def test_an_attachment_keeps_the_phrase_for_the_model(world):
    harness, fake = world
    assert say(harness, "suivant", attachments=["inconnu"])[0] == 400
    assert fake.calls == [] and fake.reads == 0


def test_a_failed_gesture_is_said_and_not_replayed_by_the_model(world):
    harness, fake = world
    fake.control_error = phone.PhoneError("Rien ne joue.")
    assert say(harness, "pause") == (202, {"ok": True, "media": True})
    assert harness.submitted == [] and fake.calls == [("media_control", "pause")] and replies(harness) == ["Je n'ai pas pu."]


# ---------------------------------------------------------------- le topo d'abord

def test_a_playing_topo_keeps_pause_and_the_other_phrases_away_from_the_music(topo_env, monkeypatch):
    harness, world_ = topo_env
    fake = FakePhone(monkeypatch)
    received(world_)
    played(world_, "start", 0)
    assert say(harness, "pause") == (202, {"ok": True, "topo": True})   # le topo garde « pause »
    assert fake.reads == 0 and fake.calls == []
    for text in ("suivant", "monte le son", "baisse le son", "reprends"):
        assert say(harness, text) == (202, {"ok": True})
    assert harness.submitted == ["suivant", "monte le son", "baisse le son", "reprends"]
    assert fake.reads == 0 and fake.calls == []


def test_a_playing_topo_does_not_stop_the_lamp(topo_env, monkeypatch):
    harness, world_ = topo_env
    fake = FakePhone(monkeypatch)
    received(world_)
    played(world_, "start", 0)
    assert say(harness, "allume la lampe") == (202, {"ok": True, "media": True})
    assert fake.calls == [("torch", True)] and harness.submitted == []


def test_without_a_topo_playing_the_music_phrases_work_again(topo_env, monkeypatch):
    harness, world_ = topo_env
    fake = FakePhone(monkeypatch)
    received(world_)
    played(world_, "start", 0)
    played(world_, "stop", 30)
    assert say(harness, "suivant")[1] == {"ok": True, "media": True} and fake.calls == [("media_control", "next")]


# ---------------------------------------------------------------- journaux

def test_the_server_log_has_the_action_and_numbers_only(world, caplog):
    harness, fake = world
    caplog.set_level(logging.INFO)
    say(harness, "suivant")
    fake.state = NOTHING
    say(harness, "pause")
    messages = [record.getMessage() for record in caplog.records if "média" in record.getMessage()]
    assert any(m.startswith("média : phrase next sans modèle (session oui, ") and m.endswith(" ms)") for m in messages)
    assert "média : phrase laissée au modèle (aucune_session)" in messages
    text = " ".join(messages)
    assert "Titre Inventé" not in text and "Artiste" not in text


def test_the_log_names_the_topo_as_the_reason(topo_env, monkeypatch, caplog):
    harness, world_ = topo_env
    FakePhone(monkeypatch)
    received(world_)
    played(world_, "start", 0)
    caplog.set_level(logging.INFO)
    say(harness, "suivant")
    assert any("phrase laissée au modèle (topo)" in record.getMessage() for record in caplog.records)


# ---------------------------------------------------------------- 1.52 reprise : une phrase courte peut être une réponse

def test_a_live_copilot_briefing_leaves_music_phrases_to_the_model(world):
    harness, fake = world
    harness.agent._briefing_alive = lambda: True
    for text in ("passe", "suivant", "pause", "monte le son"):
        assert say(harness, text) == (202, {"ok": True})
    assert harness.submitted == ["passe", "suivant", "pause", "monte le son"]
    assert fake.calls == [] and fake.reads == 0


def test_a_recent_question_leaves_music_phrases_to_the_model(world):
    harness, fake = world
    harness.agent._question_at = harness.agent._clock()
    assert say(harness, "passe") == (202, {"ok": True})
    assert harness.submitted == ["passe"] and fake.calls == [] and fake.reads == 0


def test_an_old_question_no_longer_holds_music_phrases_back(world):
    harness, fake = world
    harness.agent._question_at = harness.agent._clock() - 1000
    assert say(harness, "passe")[1] == {"ok": True, "media": True}
    assert fake.calls == [("media_control", "next")]


def test_the_lamp_stays_free_during_a_briefing_or_a_question(world):
    harness, fake = world
    harness.agent._briefing_alive = lambda: True
    harness.agent._question_at = harness.agent._clock()
    assert say(harness, "allume la lampe")[1] == {"ok": True, "media": True}
    assert fake.calls == [("torch", True)]
