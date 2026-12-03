"""Tests bilingues rappels et notes en anglais (1.91) : `reminders.parse_when` et `note_claim.asks_to_save`."""
from __future__ import annotations

from datetime import datetime

import pytest

from clovis import note_claim, reminders

NOW = datetime(2026, 12, 3, 10, 0, 0).timestamp()


@pytest.mark.parametrize("phrase,delta_s", [
    ("Remind me in 10 minutes to call Sam", 600),
    ("Remind me in 2 hours", 7200),
    ("Remind me in an hour", 3600),
    ("Remind me in half an hour", 1800),
    ("Remind me in a quarter of an hour", 900),
    ("Remind me in 1 hour and 30 minutes", 5400),
    ("Remind me in 45 seconds", 45),
    ("Rappelle-moi dans 10 minutes", 600),
])
def test_english_and_french_delays(phrase, delta_s):
    due, reason = reminders.parse_when(phrase, NOW)
    assert reason == "" and due == NOW + delta_s


@pytest.mark.parametrize("phrase,exp_day,exp_h,exp_m", [
    ("Remind me at 3pm", 3, 15, 0),
    ("Remind me at 6:30 pm", 3, 18, 30),
    ("Remind me at noon", 3, 12, 0),
    ("Remind me tomorrow at 9am", 4, 9, 0),
    ("Remind me the day after tomorrow at 8:15", 5, 8, 15),
])
def test_english_clocks_and_tomorrow(phrase, exp_day, exp_h, exp_m):
    due, reason = reminders.parse_when(phrase, NOW)
    assert reason == "" and due is not None
    dt = datetime.fromtimestamp(due)
    assert (dt.day, dt.hour, dt.minute) == (exp_day, exp_h, exp_m)


@pytest.mark.parametrize("phrase,expected", [
    ("Remind me every day at 9am", "recurrent"),
    ("Remind me daily at 8", "recurrent"),
    ("Remind me on Monday at 10am", "jour"),
    ("Remind me next week at 9am", "jour"),
])
def test_english_limits_return_exact_reason(phrase, expected):
    due, reason = reminders.parse_when(phrase, NOW)
    assert due is None and reason == expected


@pytest.mark.parametrize("phrase", [
    "Remind me in 10 minutes to call Sam",
    "Add milk to my shopping list",
    "Save a note: buy coffee",
    "Remember to check the tire pressure",
])
def test_english_saving_intent_recognized(phrase):
    assert note_claim.asks_to_save(phrase) is True
