"""Lot 3 (29/11/2026) : D2 de l'audit média. Un volume demandé est relu après le réglage : si Android l'a gardé ailleurs
(Ne pas déranger), Clovis le dit au lieu d'annoncer « Volume réglé »."""
from __future__ import annotations

import pytest

from clovis import agent_media, agent_tools, phone


class FakePhoneVolume:
    """Réglage de volume simulé : `kept` est le niveau que l'appareil garde réellement."""

    def __init__(self, kept=None, level=3, high=7):
        self.kept, self.level, self.high, self.sets = kept, level, high, []

    def set_volume(self, stream, level):
        self.sets.append((stream, level))
        self.level = level if self.kept is None else self.kept

    def volume_levels(self):
        return {"ring": {"level": self.level, "max": self.high}, "music": {"level": self.level, "max": 15},
                "alarm": {"level": self.level, "max": self.high}}


@pytest.fixture
def fake(monkeypatch):
    def install(**kwargs):
        stub = FakePhoneVolume(**kwargs)
        monkeypatch.setattr(phone, "set_volume", stub.set_volume)
        monkeypatch.setattr(phone, "volume_levels", stub.volume_levels)
        return stub
    return install


def test_a_set_volume_kept_by_android_is_told(fake):
    stub = fake(kept=0)
    text = agent_tools.device({"action": "volume", "stream": "ring", "level": 5}, {}, False, False)
    assert stub.sets == [("ring", 5)] and "Volume réglé." not in text
    assert "gardé le volume à 0" in text and "Ne pas déranger" in text


def test_a_set_volume_that_took_effect_says_so(fake):
    fake()
    assert agent_tools.device({"action": "volume", "stream": "ring", "level": 5}, {}, False, False).startswith("Volume réglé.")


def test_a_relative_volume_kept_by_android_is_told_with_the_real_level(fake):
    fake(kept=3, level=3)
    text = agent_media._volume_step(True, "ring", {})
    assert "Volume sonnerie : 5 sur 7." not in text and "gardé le volume à 3" in text


def test_a_relative_volume_that_took_effect_keeps_its_sentence(fake):
    fake(level=3)
    assert agent_media._volume_step(True, "ring", {}).startswith("Volume sonnerie : 5 sur 7.")


def test_an_unreadable_level_after_the_change_never_breaks_the_answer(monkeypatch, fake):
    fake()
    monkeypatch.setattr(phone, "volume_levels", lambda: (_ for _ in ()).throw(phone.PhoneError("x")))
    assert agent_tools.device({"action": "volume", "stream": "ring", "level": 5}, {}, False, False).startswith("Volume réglé.")
