"""1.71 L1-b : « pas parti » = Jarvis parle. Une lecture demandée (voix, bonjour, routine) sans `start` de l'app en 10 s fait
dire « Le topo n'a pas démarré. ». Aucun minuteur réel : `threading.Timer` est remplacé, aucun sommeil."""
from __future__ import annotations

import logging

import pytest

from jarvis import server, topo
from tests.test_topo_store import DAY, SHA, World


class FakeTimer:
    made: list["FakeTimer"] = []

    def __init__(self, interval, function, args=(), kwargs=None):
        self.interval, self.function, self.args, self.kwargs = interval, function, tuple(args), kwargs or {}
        self.cancelled = self.started = False
        self.daemon = False
        FakeTimer.made.append(self)

    def start(self):
        self.started = True

    def cancel(self):
        self.cancelled = True

    def fire(self):
        self.function(*self.args, **self.kwargs)


@pytest.fixture
def w(tmp_path, monkeypatch):
    FakeTimer.made = []
    monkeypatch.setattr(topo.threading, "Timer", FakeTimer)
    world = World(tmp_path)
    world.bus = server.EventBus(clock=world.mono)
    world.desk._bus = world.bus
    world.config["routine_bonjour"] = "on"
    world.desk.say_fixed = lambda user, spoken: world.bus.emit("reply", {"text": spoken}) or True
    world.drive.publish()
    world.fetch()
    return world


def said(world) -> list[str]:
    return [e["data"]["text"] for e in world.bus._events if e["type"] == "reply"]


def checks() -> list[FakeTimer]:
    return [t for t in FakeTimer.made if t.interval == topo.START_CHECK_S and not t.cancelled]


def played(world, event: str, position: int = 0) -> None:
    assert world.desk.played({"date": DAY, "sha256": SHA, "event": event, "position_s": position, "cause": "auto"})[0] == 202


def test_the_delay_is_ten_seconds():
    assert topo.START_CHECK_S == 10 and topo.NOT_STARTED == "Le topo n'a pas démarré."


def test_a_voice_play_without_a_start_says_it_once(w, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.topo")
    assert w.desk.voice("mon topo") is True
    (check,) = checks()
    before = len(said(w))
    check.fire()
    assert said(w)[before:] == ["Le topo n'a pas démarré."]
    assert any(r.getMessage() == "topo : commande sans départ (10 s, dite)" for r in caplog.records)
    check.fire()   # déjà consommée : rien de plus
    assert said(w)[before:] == ["Le topo n'a pas démarré."]


def test_the_spoken_line_is_not_quiet(w):
    w.desk.voice("mon topo")
    checks()[0].fire()
    last = w.bus._events[-2]   # `reply` puis `idle`
    assert last["type"] == "reply" and "quiet" not in last["data"]


def test_a_start_from_the_app_cancels_the_check(w):
    w.desk.voice("mon topo")
    (check,) = checks()
    played(w, "start")
    assert check.cancelled
    before = len(said(w))
    check.fire()   # même si le minuteur partait quand même (course) : rien
    assert len(said(w)) == before


def test_a_stop_or_a_cancel_before_ten_seconds_says_nothing(w):
    w.desk.voice("mon topo")
    (check,) = checks()
    w.desk.cancel_wait()
    before = len(said(w))
    check.fire()
    assert len(said(w)) == before and check.cancelled


def test_a_new_command_replaces_the_check(w):
    w.desk.voice("mon topo")
    first = checks()[0]
    w.desk._command_set("stop", "voix", DAY, 0)
    assert first.cancelled and checks() == []
    before = len(said(w))
    first.fire()
    assert len(said(w)) == before


def test_an_open_listening_session_says_nothing_but_logs(w, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.topo")
    w.desk.listening = lambda: True
    w.desk.voice("mon topo")
    before = len(said(w))
    checks()[0].fire()
    assert len(said(w)) == before
    assert any(r.getMessage() == "topo : commande sans départ (10 s, ecoute_ouverte)" for r in caplog.records)


@pytest.mark.parametrize("cause", ["page", "proposition", "notify"])
def test_other_causes_arm_no_check(w, cause):
    w.desk._command_set("play", cause, DAY, 0)
    assert checks() == []


@pytest.mark.parametrize("cause", ["voix", "bonjour", "routine"])
def test_the_three_causes_arm_one_check(w, cause):
    w.desk._command_set("play", cause, DAY, 0)
    assert len(checks()) == 1


def test_bonjour_arms_the_check(w):
    assert w.desk.voice("bonjour") is True
    assert len(checks()) == 1


def test_a_busy_agent_at_ten_seconds_speaks_after_the_turn(w):
    state = {"busy": True}
    w.desk.busy = lambda: state["busy"]
    w.desk._command_set("play", "voix", DAY, 0)
    before = len(said(w))
    checks()[0].fire()
    assert len(said(w)) == before
    retry = FakeTimer.made[-1]
    assert retry.interval == topo.TELL_RETRY_S
    state["busy"] = False
    retry.fire()
    assert said(w)[before:] == ["Le topo n'a pas démarré."]


def test_a_start_while_the_agent_is_busy_says_nothing(w):   # 1.71 C2 : le nouvel essai se relit, `played` l'annule
    state = {"busy": True}
    w.desk.busy = lambda: state["busy"]
    w.desk._command_set("play", "voix", DAY, 0)
    checks()[0].fire()
    retry = FakeTimer.made[-1]
    played(w, "start")
    assert retry.cancelled
    state["busy"] = False
    before = len(said(w))
    retry.fire()   # course : même tiré, il ne dit rien
    assert len(said(w)) == before


def test_close_cancels_a_pending_check(w):
    w.desk.voice("mon topo")
    (check,) = checks()
    w.desk.close()
    assert check.cancelled


# ---------------------------------------------------------------- 1.71 C1 : jamais d'armement quand le topo joue déjà
@pytest.mark.parametrize("event", ["start", "position"])
def test_voice_on_a_playing_topo_arms_no_check(w, event):
    played(w, event, 3)
    assert w.desk.voice("mon topo") is True
    assert checks() == [] and not any("démarré" in t for t in said(w))


def test_the_play_tool_on_a_playing_topo_arms_no_check(w):
    played(w, "start", 3)
    assert w.desk.tool_play()[0] == "lecture"
    assert checks() == []


def test_a_paused_topo_still_arms_the_check(w):   # la reprise renvoie un `start` : la vérification a un sens
    played(w, "start", 3)
    played(w, "pause", 4)
    w.desk.voice("mon topo")
    assert len(checks()) == 1


def test_a_stale_playing_state_still_arms_the_check(w):
    played(w, "start", 3)
    w.clock.moment = w.clock.moment.replace(hour=w.clock.moment.hour + 1)   # plus de 30 min sans signe de vie
    w.desk._command_set("play", "voix", DAY, 0)
    assert len(checks()) == 1


def test_a_position_event_cancels_the_check(w):
    w.desk.voice("mon topo")
    (check,) = checks()
    played(w, "position", 30)
    assert check.cancelled


def test_a_life_sign_seen_at_the_due_time_says_nothing(w):   # filet : lecture vue en cours au tir
    w.desk.voice("mon topo")
    (check,) = checks()
    day = w.desk._day(DAY)
    day["playing"], day["event_at"] = True, w.clock()   # signe de vie arrivé sans passer par `played`
    before = len(said(w))
    check.fire()
    assert len(said(w)) == before


# ---------------------------------------------------------------- 1.71 C2 : la vérification attend la voix et le travail
def test_the_check_lasts_at_most_forty_seconds():
    assert topo.START_CHECK_MAX_S == 40.0


def test_a_sentence_said_before_the_delay_postpones_the_check(w):
    w.desk._command_set("play", "voix", DAY, 0)
    (check,) = checks()
    w.mono.t += 8
    w.bus.emit("reply", {"text": "Voilà."})
    w.mono.t += 2   # 10 s après la commande, la phrase date de 2 s
    before = len(said(w))
    check.fire()
    assert len(said(w)) == before
    retry = FakeTimer.made[-1]
    assert retry is not check and retry.interval == topo.TELL_RETRY_S and not retry.cancelled
    played(w, "start")   # le topo démarre pendant l'attente : rien ne sera dit
    assert retry.cancelled
    retry.fire()
    assert len(said(w)) == before


def test_without_a_start_one_sentence_after_the_voice_is_over(w, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.topo")
    w.desk._command_set("play", "voix", DAY, 0)
    (check,) = checks()
    w.mono.t += 8
    w.bus.emit("reply", {"text": "Voilà."})
    before = len(said(w))
    w.mono.t += 2
    check.fire()
    assert len(said(w)) == before   # la phrase de Jarvis est toute fraîche : rien encore
    w.mono.t += 9   # la phrase a 11 s
    FakeTimer.made[-1].fire()
    assert said(w)[before:] == ["Le topo n'a pas démarré."]
    again = len(said(w))
    for timer in FakeTimer.made:
        timer.fire()
    assert len(said(w)) == again   # une seule phrase
    assert sum(1 for r in caplog.records if r.getMessage() == "topo : commande sans départ (10 s, dite)") == 1


def test_a_busy_agent_keeps_postponing_until_the_cap_then_gives_up(w, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.topo")
    w.desk.busy = lambda: True
    w.desk._command_set("play", "voix", DAY, 0)
    before = len(said(w))
    w.mono.t += topo.START_CHECK_S
    checks()[0].fire()
    last = FakeTimer.made[-1]
    w.mono.t += topo.START_CHECK_MAX_S - topo.START_CHECK_S - 1
    last.fire()   # 39 s : encore reporté
    assert FakeTimer.made[-1] is not last and len(said(w)) == before
    w.mono.t += 2
    FakeTimer.made[-1].fire()   # 41 s : plafond, l'agent travaille toujours : rien n'est dit
    assert len(said(w)) == before
    assert any(r.getMessage() == "topo : phrase non dite (occupe)" for r in caplog.records)


def test_at_the_cap_a_recent_sentence_does_not_delay_it_again(w):
    w.desk._command_set("play", "voix", DAY, 0)
    (check,) = checks()
    w.mono.t += topo.START_CHECK_MAX_S - 1
    w.bus.emit("reply", {"text": "Encore."})
    before = len(said(w))
    w.mono.t += 2
    check.fire()   # 41 s, phrase de 2 s : au plafond, la phrase est dite
    assert said(w)[before:] == ["Le topo n'a pas démarré."]


def test_a_new_command_resets_the_cap(w):
    w.desk._command_set("play", "voix", DAY, 0)
    w.mono.t += 30
    w.desk._command_set("play", "voix", DAY, 0)
    w.bus.emit("reply", {"text": "Voilà."})
    w.mono.t += 5
    before = len(said(w))
    checks()[0].fire()   # 5 s après la 2e commande : reporté, pas plafonné
    assert len(said(w)) == before and FakeTimer.made[-1].interval == topo.TELL_RETRY_S
