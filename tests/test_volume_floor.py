"""1.52 : la sonnerie et l'alarme ne passent jamais à zéro en silence (`policy.volume_floor`), aux DEUX points d'entrée :
`agent_media.device_extra` (volume_up / volume_down) et la branche `volume` de `agent_tools.device` (appel direct)."""
import pytest

from jarvis import agent as agent_module
from jarvis import agent_media, agent_tools, phone, policy

RING_PHRASE = "Je laisse la sonnerie au plus bas ; pour le silencieux, dites-le."


# ---------------------------------------------------------------- la garde seule

@pytest.mark.parametrize("stream", ["ring", "alarm"])
def test_zero_becomes_one_and_the_phrase_says_so(stream):
    level, phrase = policy.volume_floor(stream, 0, {})
    assert level == 1 and phrase and "plus bas" in phrase and "silencieux" in phrase


def test_the_ring_phrase_is_the_one_of_the_contract():
    assert policy.volume_floor("ring", 0, {}) == (1, RING_PHRASE)
    assert "alarme" in policy.volume_floor("alarm", 0, {})[1]


@pytest.mark.parametrize("stream", ["ring", "alarm"])
def test_other_levels_pass_untouched(stream):
    assert policy.volume_floor(stream, 1, {}) == (1, None)
    assert policy.volume_floor(stream, 5, {}) == (5, None)


def test_a_negative_level_is_a_zero():
    assert policy.volume_floor("ring", -3, {}) == (1, RING_PHRASE)


@pytest.mark.parametrize("stream", ["music", "notification", "call", "system"])
def test_other_streams_may_go_to_zero(stream):
    assert policy.volume_floor(stream, 0, {}) == (0, None)


def test_allow_setting_lets_the_ring_go_to_zero():
    assert policy.volume_floor("ring", 0, {"volume_ring_zero": "allow"}) == (0, None)
    assert policy.volume_floor("alarm", 0, {"volume_ring_zero": "allow"}) == (0, None)
    assert policy.volume_floor("ring", 0, {"volume_ring_zero": "refuse"})[0] == 1
    assert policy.volume_floor("ring", 0, {"volume_ring_zero": "n'importe quoi"})[0] == 1   # invalide : refuse
    assert policy.volume_floor("ring", 0, None)[0] == 1


# ---------------------------------------------------------------- les deux points d'entrée

class FakePhone:
    def __init__(self, monkeypatch, levels=None):
        self.levels = levels or {"music": {"level": 6, "max": 15}, "ring": {"level": 2, "max": 7},
                                 "alarm": {"level": 2, "max": 7}}
        self.writes: list[tuple[str, int]] = []
        monkeypatch.setattr(phone, "volume_levels", lambda: self.levels)
        monkeypatch.setattr(phone, "set_volume", lambda stream, level: self.writes.append((stream, level)))


@pytest.fixture
def fake(monkeypatch):
    return FakePhone(monkeypatch)


def new_agent(config=None):
    cfg = dict(config or {})
    return agent_module.Agent(lambda: cfg, lambda kind, data: None)


def test_entry_one_volume_down_to_zero_on_the_ring_is_floored(fake):
    answer = agent_media.device_extra({"action": "volume_down", "stream": "ring"}, {"volume_step": 2})
    assert fake.writes == [("ring", 1)] and "plus bas" in answer


def test_entry_one_volume_down_to_zero_on_the_alarm_is_floored(fake):
    agent_media.device_extra({"action": "volume_down", "stream": "alarm"}, {})
    assert fake.writes == [("alarm", 1)]


def test_entry_one_music_goes_to_zero(fake):
    fake.levels["music"]["level"] = 1
    answer = agent_media.device_extra({"action": "volume_down", "stream": "music"}, {})
    assert fake.writes == [("music", 0)] and "plus bas" not in answer


def test_entry_two_direct_volume_zero_on_the_ring_is_floored(fake):
    answer = agent_tools.device({"action": "volume", "stream": "ring", "level": 0}, {})
    assert fake.writes == [("ring", 1)] and "plus bas" in answer


def test_entry_two_direct_volume_zero_on_the_alarm_is_floored_and_music_is_not(fake):
    agent_tools.device({"action": "volume", "stream": "alarm", "level": 0}, {})
    agent_tools.device({"action": "volume", "stream": "music", "level": 0}, {})
    assert fake.writes == [("alarm", 1), ("music", 0)]


def test_entry_two_through_the_agent_dispatch(fake):
    agent = new_agent()
    answer = agent_tools.dispatch(agent, "device", {"action": "volume", "stream": "ring", "level": 0}, "")
    assert fake.writes == [("ring", 1)] and "plus bas" in answer


def test_both_entries_obey_the_allow_setting(fake):
    config = {"volume_ring_zero": "allow"}
    agent_tools.device({"action": "volume", "stream": "ring", "level": 0}, config)
    agent_media.device_extra({"action": "volume_down", "stream": "ring"}, config)
    assert fake.writes == [("ring", 0), ("ring", 0)]


def test_the_default_stream_of_a_direct_volume_stays_music(fake):
    agent_tools.device({"action": "volume", "level": 0}, {})
    assert fake.writes == [("music", 0)]


def test_the_zero_guard_does_not_read_the_levels(monkeypatch):
    """Seule la montée ou la descente relative lit les niveaux avant d'écrire."""
    writes = []
    monkeypatch.setattr(phone, "set_volume", lambda stream, level: writes.append((stream, level)))
    monkeypatch.setattr(phone, "volume_levels", lambda: (_ for _ in ()).throw(AssertionError("lu")))
    agent_tools.device({"action": "volume", "stream": "ring", "level": 0}, {})
    assert writes == [("ring", 1)]
