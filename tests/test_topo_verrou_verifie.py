"""1.58 (filet du verrou) : le topo ne refuse plus « verrouillé » sur la foi d'un état peut-être périmé.

Quand l'état connu est « verrouillé » (ou inconnu), le serveur relit l'écran par le pont de l'app avant de refuser
(même mécanisme que les réponses retenues, 1.37) : un seul essai par demande, 2 s au plus, jamais sous le verrou du
bureau du topo. Seul un écran réellement rendu (paquet autre que systemui, pas l'ancien chemin) lève le verrou ; erreur,
délai ou réponse vide : on reste verrouillé. Aucun réseau, aucun téléphone."""
from __future__ import annotations

import inspect
import logging
import threading
import time

import pytest

from jarvis import lock_check, outbox, phone, policy, server, topo
from tests.test_topo_store import DAY, SHA, World
from tests.test_topo_voice import received

APP_SCREEN = phone.Screen(package="com.example.app", activity="", elements=(), width=0, height=0)
SYSTEM_SCREEN = phone.Screen(package="com.android.systemui", activity="", elements=(), width=0, height=0)
LEGACY_SCREEN = phone.Screen(package="com.example.app", activity="", elements=(), width=0, height=0, legacy=True)
VERIFIED = "appareil : déverrouillé (vérifié par l'écran)"


def locked_lock() -> outbox.DeviceLock:
    lock = outbox.DeviceLock()
    lock.update(True)
    return lock


# ---------------------------------------------------------------- vérification bornée (module commun)
def test_a_rendered_screen_lifts_a_stale_lock_and_logs_without_content(caplog):
    caplog.set_level(logging.INFO, logger="jarvis.lock")
    lock = locked_lock()
    assert lock_check.verify_unlocked(lock, lambda: APP_SCREEN) is True
    assert lock.locked is False
    messages = [r.getMessage() for r in caplog.records]
    assert messages == [VERIFIED]
    assert "com.example" not in " ".join(messages)


@pytest.mark.parametrize("screen", [SYSTEM_SCREEN, LEGACY_SCREEN, None,
                                    phone.Screen(package="", activity="", elements=(), width=0, height=0)])
def test_the_system_screen_the_old_path_or_an_empty_answer_keep_the_lock(screen):
    lock = locked_lock()
    assert lock_check.verify_unlocked(lock, lambda: screen) is False
    assert lock.locked is True


def test_an_error_of_the_bridge_keeps_the_lock():
    def refused():
        raise phone.PhoneError("Écran verrouillé.")
    lock = locked_lock()
    assert lock_check.verify_unlocked(lock, refused) is False
    assert lock.locked is True


def test_a_slow_bridge_is_abandoned_and_its_late_answer_never_lifts_the_lock():
    release = threading.Event()

    def slow():
        release.wait(2)
        return APP_SCREEN
    lock = locked_lock()
    started = time.monotonic()
    assert lock_check.verify_unlocked(lock, slow, timeout_s=0.05) is False
    assert time.monotonic() - started < 1.0
    release.set()
    time.sleep(0.1)
    assert lock.locked is True   # réponse tardive : jetée


def test_a_state_posted_by_the_app_during_the_read_wins():
    lock = locked_lock()

    def read():
        time.sleep(0.05)    # horloge de Windows : l'envoi de l'app arrive après l'instant noté
        lock.update(True)   # l'app poste « verrouillé » pendant la lecture : elle a le dernier mot
        return APP_SCREEN
    assert lock_check.verify_unlocked(lock, read) is False
    assert lock.locked is True


def test_an_unknown_state_is_verified_too():
    lock = outbox.DeviceLock()
    assert lock.locked is None
    assert lock_check.verify_unlocked(lock, lambda: APP_SCREEN) is True
    assert lock.locked is False


def test_an_unlocked_state_needs_no_read():
    lock = outbox.DeviceLock()
    lock.update(False)

    def never():
        raise AssertionError("aucune lecture")
    assert lock_check.verify_unlocked(lock, never) is True


def test_the_default_bound_is_two_seconds_at_most():
    assert 0 < lock_check.VERIFY_TIMEOUT_S <= 2.0


def test_the_screen_verifier_never_reads_outside_the_app_bridge(monkeypatch):
    monkeypatch.setattr(phone, "backend", lambda: policy.PHONE_TERMUX)
    monkeypatch.setattr(phone, "read_screen", lambda token: (_ for _ in ()).throw(AssertionError("Portal")))
    lock = locked_lock()
    assert lock_check.screen_verifier(lock, lambda: {})() is False
    assert lock.locked is True


def test_the_screen_verifier_reads_through_the_bridge_in_app_mode(monkeypatch):
    calls: list[str] = []
    monkeypatch.setattr(phone, "backend", lambda: policy.PHONE_APP)
    monkeypatch.setattr(phone, "read_screen", lambda token: calls.append("lu") or APP_SCREEN)
    lock = locked_lock()
    assert lock_check.screen_verifier(lock, lambda: {})() is True
    assert calls == ["lu"] and lock.locked is False


def test_the_server_wires_the_verifier_on_the_topo_desk():
    source = inspect.getsource(server.wire_notifications)
    assert "desk.verify_unlock = lock_check.screen_verifier(agent_obj.desk.lock" in source


def test_the_reply_path_keeps_the_same_proof():
    """Réponses retenues (1.37) : même preuve d'écran, le module commun n'est pas dupliqué."""
    from jarvis import agent_reply
    source = inspect.getsource(agent_reply.note_unlocked)
    assert "lock_check.lift_by_screen" in source


# ---------------------------------------------------------------- bureau du topo
class Verifier:
    """Faux vérificateur : compte les appels, lève (ou non) le verrou du serveur."""

    def __init__(self, lock: outbox.DeviceLock, lifts: bool) -> None:
        self.lock, self.lifts, self.calls, self.owned = lock, lifts, 0, []
        self.desk: topo.TopoDesk | None = None

    def __call__(self) -> bool:
        self.calls += 1
        if self.desk is not None:
            self.owned.append(self.desk._lock._is_owned())
        if self.lifts:
            self.lock.update(False)
        return self.lock.locked is False


@pytest.fixture
def w(tmp_path):
    world = World(tmp_path)
    world.lock = locked_lock()
    world.desk.locked = lambda: world.lock.assumed_locked
    world.desk.say_fixed = lambda user, spoken: world.bus.emit("reply", {"text": spoken}) or True
    return world


def arm(world: World, lifts: bool) -> Verifier:
    verifier = Verifier(world.lock, lifts)
    verifier.desk = world.desk
    world.desk.verify_unlock = verifier
    return verifier


def said(world: World) -> list[str]:
    return [data["text"] for kind, data in world.bus.events if kind == "reply"]


def command(world: World):
    return world.desk.wait_part()["command"]


def test_mon_topo_plays_when_the_screen_proves_the_phone_is_open(w):
    received(w)
    verifier = arm(w, lifts=True)
    assert w.desk.voice("Hey Jarvis, mon topo") is True
    assert verifier.calls == 1 and verifier.owned == [False]
    assert command(w)["action"] == "play" and topo.LOCKED not in said(w)


def test_mon_topo_still_refuses_when_the_screen_confirms_the_lock(w):
    received(w)
    verifier = arm(w, lifts=False)
    assert w.desk.voice("mon topo") is True
    assert verifier.calls == 1
    assert said(w) == [topo.LOCKED] and command(w) is None


def test_the_model_tool_verifies_once_before_refusing(w):
    received(w)
    verifier = arm(w, lifts=True)
    assert w.desk.tool_play()[0] == "lecture"
    assert verifier.calls == 1 and verifier.owned == [False]


def test_the_model_tool_refuses_when_still_locked(w):
    received(w)
    arm(w, lifts=False)
    assert w.desk.tool_play() == ("verrouille", topo.LOCKED)


def test_bonjour_verifies_before_refusing(w):
    received(w)
    verifier = arm(w, lifts=True)
    assert w.desk.voice("bonjour") is True
    assert verifier.calls == 1 and verifier.owned == [False]
    assert command(w)["action"] == "play"


def test_parle_on_the_proposal_verifies_without_a_hint(w):
    received(w)
    now = w.desk._mono()
    w.desk._proposal = {"date": DAY, "sha": SHA, "created": now, "until": now + 120}   # « Monsieur ? » posé
    verifier = arm(w, lifts=True)
    assert w.desk.deliver(topo.topo_id(DAY))[0] == 202
    assert verifier.calls == 1


def test_the_app_saying_locked_in_the_request_is_not_second_guessed(w):
    received(w)
    verifier = arm(w, lifts=True)
    w.desk.deliver(topo.topo_id(DAY), locked_hint=True)
    assert verifier.calls == 0


def test_no_read_when_the_phone_is_known_open(w):
    received(w)
    w.lock.update(False)
    verifier = arm(w, lifts=True)
    assert w.desk.voice("mon topo") is True
    assert verifier.calls == 0 and command(w)["action"] == "play"


def test_no_read_for_a_phrase_that_is_not_for_the_topo(w):
    received(w)
    verifier = arm(w, lifts=True)
    assert w.desk.voice("quelle heure est-il") is False
    assert verifier.calls == 0


@pytest.mark.parametrize("mode,check", [("toujours", None), ("voix_reconnue", "accepte")])
def test_no_read_when_the_gate_would_open_anyway(w, mode, check):
    received(w)
    w.config["topo_locked_voice"] = mode
    verifier = arm(w, lifts=False)
    assert w.desk.voice("mon topo", check=check) is True
    assert verifier.calls == 0 and command(w)["action"] == "play"


def test_jamais_still_reads_because_a_stale_lock_would_refuse(w):
    received(w)
    w.config["topo_locked_voice"] = "jamais"
    verifier = arm(w, lifts=True)
    assert w.desk.voice("mon topo") is True
    assert verifier.calls == 1 and command(w)["action"] == "play"


def test_never_waits_on_a_thread_that_holds_the_desk_lock(w):
    received(w)
    verifier = arm(w, lifts=True)
    with w.desk._lock:
        w.desk._verify_unlock(None)
    assert verifier.calls == 0


def test_a_failing_verifier_keeps_the_refusal(w, caplog):
    caplog.set_level(logging.WARNING, logger="jarvis.topo")
    received(w)

    def broken() -> bool:
        raise RuntimeError("panne")
    w.desk.verify_unlock = broken
    assert w.desk.voice("mon topo") is True
    assert said(w) == [topo.LOCKED]
    assert any("vérification du verrou en échec (RuntimeError)" in r.getMessage() for r in caplog.records)


def test_without_a_verifier_the_old_behaviour_stays(w):
    received(w)
    assert w.desk.voice("mon topo") is True
    assert said(w) == [topo.LOCKED]
