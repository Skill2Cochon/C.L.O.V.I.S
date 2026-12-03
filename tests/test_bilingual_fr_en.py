"""Tests bilingues français / anglais (1.90) : verdicts vocaux, ordres d'arrêt, ordres explicites, porte de provenance et TTS."""
from __future__ import annotations

from pathlib import Path

import pytest

from clovis import agent_prompt, i18n, policy

SAM = frozenset({"sam"})


@pytest.mark.parametrize("phrase,expected", [
    ("oui", True), ("d'accord", True), ("vas-y", True),
    ("yes", True), ("yeah", True), ("go ahead", True), ("confirm", True), ("yes send it", True),
    ("non", False), ("annule", False), ("pas d'accord", False),
    ("no", False), ("nope", False), ("cancel", False), ("don't send", False), ("do not confirm", False),
    ("never mind", False), ("not now", False),
    ("send a message to Sam", None),
])
def test_spoken_verdict_bilingual(phrase, expected):
    assert policy.spoken_verdict(phrase) is expected


@pytest.mark.parametrize("phrase,expected", [
    ("stop", "stop"), ("annule", "stop"), ("laisse tomber", "stop"),
    ("cancel", "stop"), ("cancel that", "stop"), ("never mind", "stop"), ("forget it", "stop"),
    ("annule tout", "tout"), ("cancel everything", "tout"), ("stop all", "tout"), ("cancel all", "tout"),
    ("Clovis, cancel everything please", "tout"),
    ("silence", "silence"), ("be quiet", "silence"), ("shut up", "silence"),
])
def test_stop_order_bilingual(phrase, expected):
    assert policy.stop_order(phrase) == expected


def test_explicit_order_and_provenance_work_in_english():
    assert policy.explicit_order("send", "Send a message to Sam", True, "send a message to Sam", SAM) is True
    assert policy.explicit_order("call", "Call Sam right now", True, "call Sam", SAM) is True
    assert policy.explicit_order("send", "Don't send a message to Sam", True, "send a message to Sam", SAM) is False
    assert policy.explicit_order("call", "Do not call Sam", True, "call Sam", SAM) is False
    assert policy.explicit_order("send", "Send 50 dollars to Sam", True, "send 50 dollars to Sam", SAM) is False

    assert policy.ordered_send("Send Sam that I am on my way", SAM, "I am on my way", False) is True
    assert policy.ordered_send("Tell him that I am late", frozenset(), "I am late", True) is True
    assert policy.ordered_send("Don't tell Sam I am late", SAM, "I am late", False) is False
    assert policy.ordered_bare_reply("Reply yes I am coming", "yes I am coming") is True
    assert policy.ordered_call("Call Sam", SAM, False) is True
    assert policy.ordered_call("Don't call Sam", SAM, False) is False
    assert policy.ordered_link("Open example dot org", "https://example.org") is True
    assert policy.ordered_wallpaper("Set wallpaper https://example.org/a.png", "https://example.org/a.png") is True


def test_system_prompt_supports_fr_and_en():
    fr = agent_prompt.system_prompt({"ui_lang": "fr"})
    en = agent_prompt.system_prompt({"ui_lang": "en"})
    assert "langue du message de l'utilisateur" in fr
    assert "English" in en
    assert i18n.tr("reply_sent", "fr", name="Sam") == "Message envoyé à Sam."
    assert i18n.tr("reply_sent", "en", name="Sam") == "Message sent to Sam."


def test_android_voice_catalog_checks_locale_on_apply():
    java = Path("android/src/app/clovis/pocket/VoiceCatalog.java").read_text(encoding="utf-8")
    assert "if (chosen != null && isFrench(chosen))" in java
