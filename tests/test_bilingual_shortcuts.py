"""Tests 1.95 : parité vocale anglaise des raccourcis sans modèle (média/lampe, topo/bonjour, parle/copilote, routines)."""
from __future__ import annotations

import pytest

from clovis import agent_pending, media_phrases, routine_rules, topo_rules


@pytest.mark.parametrize("text, expected", [
    ("Pause music", "pause"),
    ("Hey Jarvis, pause the music", "pause"),
    ("Resume", "play"),
    ("Play the music", "play"),
    ("Next", "next"),
    ("Skip song", "next"),
    ("Next track", "next"),
    ("Previous song", "previous"),
    ("Volume up", "volume_up"),
    ("Turn up the volume", "volume_up"),
    ("Louder", "volume_up"),
    ("Volume down", "volume_down"),
    ("Quieter", "volume_down"),
    ("Flashlight on", "torch_on"),
    ("Turn on the flashlight", "torch_on"),
    ("Torch on", "torch_on"),
    ("Flashlight off", "torch_off"),
    ("Turn off the flashlight", "torch_off"),
    # Jamais ambigu ni mot d'arrêt
    ("Stop", None),
    ("Flashlight", None),
    ("Play something by Daft Punk", None),
])
def test_english_media_and_flashlight_shortcuts(text, expected):
    assert media_phrases.phrase(text) == expected


@pytest.mark.parametrize("text, active, expected", [
    ("Play my briefing", False, "play"),
    ("My morning briefing", False, "play"),
    ("Read my briefing", False, "play"),
    ("Stop the briefing", True, "stop"),
    ("Stop my briefing", False, None),
    ("Pause the briefing", True, "stop"),
    ("Resume my briefing", True, "play"),
    ("Don't play my briefing", False, None),
    ("Yesterday's briefing", False, None),
    ("Send my briefing to Paul", False, None),
    ("What is a briefing?", False, None),
])
def test_english_briefing_phrases(text, active, expected):
    assert topo_rules.phrase(text, active=active) == expected


@pytest.mark.parametrize("text, expected", [
    ("Good morning", True),
    ("Hey Jarvis, good morning", True),
    ("Hello", True),
    ("Hi Jarvis", True),
    ("Morning", True),
    ("Good morning, send a message to Paul", False),
    ("Hello everyone", False),
])
def test_english_greetings(text, expected):
    assert topo_rules.greeting(text) is expected


@pytest.mark.parametrize("text, expected", [
    ("Speak", True),
    ("Hey Jarvis, speak", True),
    ("Talk to me", True),
    ("I'm listening", True),
    ("Speak please", True),
    ("Speak now", True),
    ("Speak about the weather", False),
])
def test_english_parle_phrases(text, expected):
    assert agent_pending.is_parle_like(text) is expected


@pytest.mark.parametrize("text, expected", [
    ("Run the bedtime routine", ("bedtime",)),
    ("Start my morning routine", ("morning",)),
    ("Launch routine workout", ("workout",)),
    ("Run the routine good night", ("good", "night")),
    ("Hey Jarvis, run the good night routine", ("good", "night")),
    ("Run", None),
    ("Run routine", None),
])
def test_english_routine_launch_phrases(text, expected):
    assert routine_rules.launch_key(text) == expected
