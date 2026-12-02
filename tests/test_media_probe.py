"""1.52 : `python -m jarvis.media_probe` ne rend que des nombres, des codes et des états fixes (contrat § 14)."""
import pytest

from jarvis import media_probe, phone, phone_bridge

TITLE = "Titre Inventé Zorba"


@pytest.fixture
def fake(monkeypatch):
    sent = []
    monkeypatch.setattr(phone, "media_state", lambda: {"active": True, "state": "playing", "title": TITLE, "artist": TITLE,
                                                       "app": TITLE, "position_s": 12, "duration_s": 200})
    monkeypatch.setattr(phone, "media_control", lambda action: sent.append(action) or {"state": "paused", "package": TITLE})
    monkeypatch.setattr(phone, "volume_levels", lambda: {"music": {"level": 5, "max": 15}, "ring": {"level": 3, "max": 7},
                                                         "alarm": {"level": 4, "max": 7}})
    monkeypatch.setattr(phone, "set_volume", lambda stream, level: sent.append((stream, level)))
    monkeypatch.setattr(phone, "media_search", lambda query, package="": {"via": "session", "package": TITLE})
    monkeypatch.setattr(phone, "clock", lambda *a, **k: sent.append(("clock", k)) or {"kind": "timer"})
    monkeypatch.setattr(phone, "maps", lambda query, mode: {"via": "maps"})
    return sent


def test_state_has_numbers_and_fixed_words_only(fake, capsys):
    assert media_probe.main(["state"]) == 0
    out = capsys.readouterr().out
    assert out.strip() == "média : active oui, état playing, position 12 s, durée 200 s" and TITLE not in out


def test_levels_and_the_floor(fake, capsys):
    assert media_probe.main(["levels"]) == 0 and media_probe.main(["ring0"]) == 0
    out = capsys.readouterr().out
    assert "music 5 sur 15" in out and "écrite à 1, garde oui" in out and fake == [("ring", 1)]


def test_search_and_maps_report_the_length_never_the_text(fake, capsys):
    assert media_probe.main(["search", TITLE]) == 0 and media_probe.main(["maps", TITLE]) == 0
    out = capsys.readouterr().out
    assert TITLE not in out and "%d caractères" % len(TITLE) in out


def test_gestures_and_clock(fake, capsys):
    assert [media_probe.main([c]) for c in ("pause", "next")] == [0, 0]
    assert media_probe.main(["timer", "30"]) == 0 and media_probe.main(["alarm", "7", "5"]) == 0
    out = capsys.readouterr().out
    assert "action pause, état paused" in out and "timer 30 s lancé" in out and "alarm 07 h 05 lancée" in out
    assert TITLE not in out


def test_a_bridge_error_prints_class_and_code_only(monkeypatch, capsys):
    def boom():
        raise phone_bridge.BridgeError("texte " + TITLE, 503, "listener_off", "notifications", "media_state")

    monkeypatch.setattr(phone, "media_state", boom)
    assert media_probe.main(["state"]) == 1
    out = capsys.readouterr().out
    assert out.strip() == "erreur BridgeError code listener_off" and TITLE not in out


def test_unknown_case_and_missing_argument(capsys):
    assert media_probe.main(["coucou"]) == 2 and media_probe.main(["search"]) == 2 and media_probe.main([]) == 2
    assert "cas :" in capsys.readouterr().out
    assert media_probe.main(["timer", "abc"]) == 1
