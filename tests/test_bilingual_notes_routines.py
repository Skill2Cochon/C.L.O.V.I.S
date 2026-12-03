"""Tests 1.94 : parité bilingue anglais des notes/listes (`clovis/notes.py`) et routines vocales (`clovis/routine_voice.py`)."""
from __future__ import annotations

import pytest

from clovis import notes, routine_voice


@pytest.mark.parametrize("action, request_text", [
    ("delete", "Delete my shopping list"),
    ("delete", "Clear the groceries list"),
    ("remove_item", "Remove milk from my shopping list"),
    ("remove_item", "Delete bread from groceries"),
    ("check", "Check off milk on my shopping list"),
    ("check", "Mark milk as bought on my shopping list"),
    ("uncheck", "Uncheck milk on my shopping list"),
    ("uncheck", "Untick bread on groceries"),
])
def test_english_notes_destructive_verbs_accepted(action, request_text):
    assert notes.asked_verb(action, request_text) is True


def test_english_notes_negation_and_cancel_guards():
    assert notes.asked_verb("delete", "Don't delete my shopping list") is False
    assert notes.asked_verb("remove_item", "Do not remove milk") is False
    assert notes.cancels("Cancel that") is True
    assert notes.cancels("Never mind") is True
    assert notes.cancels("Forget it") is True
    assert notes.cancels("Don't save that") is True
    # "Don't forget" n'annule PAS : c'est un rappel positif
    assert notes.cancels("Don't forget to buy milk") is False
    assert notes.negation_dropped("call Marc", "Do not call Marc") is True
    assert notes.negation_dropped("not call Marc", "Do not call Marc") is False
    assert notes.asks_to_write("Add milk to my shopping list") is True
    assert notes.asks_to_write("Save this note") is True
    assert notes.asks_to_write("Actually put eggs instead") is True


@pytest.mark.parametrize("action, request_text", [
    ("create", "Create a bedtime routine"),
    ("create", "Add a new morning routine"),
    ("create", "Make a workout routine"),
    ("update", "Edit the morning routine"),
    ("update", "Update my bedtime routine"),
    ("update", "Remove the flashlight from the bedtime routine"),
    ("enable", "Enable the good night routine"),
    ("enable", "Turn on the good night routine"),
    ("enable", "Switch on my morning routine"),
    ("disable", "Disable the good night routine"),
    ("disable", "Turn off the good night routine"),
    ("disable", "Pause my morning routine"),
    ("delete", "Delete the bedtime routine"),
    ("delete", "Remove my test routine"),
])
def test_english_routine_voice_verbs_accepted(action, request_text):
    assert routine_voice.asked_verb(action, request_text) is True


def test_english_routine_voice_guard_distinctions():
    # "Remove the flashlight from the routine" modifie, ne supprime PAS la routine !
    assert routine_voice.asked_verb("delete", "Remove the flashlight from the routine") is False
    # "Create a routine that turns on the flashlight" crée, n'allume PAS une routine !
    assert routine_voice.asked_verb("enable", "Create a routine that turns on the flashlight") is False
    # "Turn off the routine" désactive, n'active PAS !
    assert routine_voice.asked_verb("enable", "Turn off the good night routine") is False
    # Négation respectée
    assert routine_voice.asked_verb("delete", "Don't delete the bedtime routine") is False
    assert routine_voice.asked_verb("enable", "Never enable the test routine") is False
