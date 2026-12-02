"""1.51 reprise 2 (serveur) : voix pendant un tour ou une carte, verrou fermé par défaut, livraison gardée, `user` sans doublon."""
from __future__ import annotations

import logging

from clovis import topo
from tests.test_topo_start_check import FakeTimer
from tests.test_topo_store import DAY, FACTS, World, at
from tests.test_topo_voice import env, events, received, say  # noqa: F401 (fixture `env`)

VIBRATE = {**FACTS, "ringer": "vibreur"}


def hold(monkeypatch, harness, *, busy: bool = False, card: bool = False) -> None:
    cls = type(harness.agent)
    monkeypatch.setattr(cls, "busy", property(lambda self: busy))
    monkeypatch.setattr(cls, "awaiting_confirmation", property(lambda self: card))


# ---------------------------------------------------------------- 1. voix pendant une carte ou un tour
def wait_for_the_end(monkeypatch, harness, world, *, busy: bool = False, card: bool = False) -> dict:
    """1.71 L1-d : minuteur de 1 s à la main (sans dormir) ; `state` dit si le tour ou la carte dure encore. Le bureau lit
    l'état de l'agent comme dans `serve()` (tour ou carte d'accord)."""
    FakeTimer.made = []
    monkeypatch.setattr(topo.threading, "Timer", FakeTimer)
    state = {"busy": busy, "card": card}
    cls = type(harness.agent)
    monkeypatch.setattr(cls, "busy", property(lambda self: state["busy"]))
    monkeypatch.setattr(cls, "awaiting_confirmation", property(lambda self: state["card"]))
    world.desk.busy = lambda: bool(state["busy"] or state["card"])
    return state


def retry_timers() -> list[FakeTimer]:
    return [t for t in FakeTimer.made if t.interval == topo.ARRIVAL_RETRY_S]


# ---------------------------------------------------------------- 1. voix pendant une carte ou un tour
def test_mon_topo_with_a_card_waiting_keeps_the_card_and_never_reaches_the_model(env, monkeypatch):
    harness, world = env
    received(world)
    state = wait_for_the_end(monkeypatch, harness, world, card=True)
    answered: list[object] = []
    monkeypatch.setattr(harness.agent, "answer_pending", lambda verdict: answered.append(verdict) or False)
    assert say(harness, "mon topo") == (202, {"ok": True, "topo": True})
    assert harness.submitted == [] and answered == []
    assert [kind for kind, _ in events(harness)] == []   # ni `user`, ni `idle` : la carte et le tour ne sont pas touchés
    assert world.desk.wait_part()["command"] is None     # 1.71 L1-d : rien n'est posé tant que la carte attend
    (timer,) = retry_timers()
    timer.fire()                                         # la carte attend encore : nouvel essai, toujours rien
    assert world.desk.wait_part()["command"] is None and len(retry_timers()) == 2
    state["card"] = False                                # la carte est réglée
    retry_timers()[-1].fire()
    command = world.desk.wait_part()["command"]
    assert command["action"] == "play" and command["cause"] == "voix" and command["date"] == DAY
    assert harness.submitted == [] and answered == []    # jamais au modèle, ni avant ni après


def test_mon_topo_while_a_request_runs_is_not_queued_for_the_model(env, monkeypatch):
    harness, world = env
    received(world)
    state = wait_for_the_end(monkeypatch, harness, world, busy=True)
    assert say(harness, "mon topo")[1] == {"ok": True, "topo": True}
    assert harness.submitted == [] and events(harness) == []
    assert world.desk.wait_part()["command"] is None     # 1.71 L1-d : aucune commande avant la fin du tour
    state["busy"] = False                                # fin du tour
    retry_timers()[-1].fire()
    command = world.desk.wait_part()["command"]
    assert command["action"] == "play" and command["cause"] == "voix"
    assert command["date"] == DAY and command["position_s"] == 0
    assert harness.submitted == [] and events(harness) == []   # toujours rien au modèle, ni `user`, ni `idle`


def test_no_topo_yet_while_busy_says_nothing_and_still_skips_the_model(env, monkeypatch):
    harness, world = env
    hold(monkeypatch, harness, busy=True)
    assert say(harness, "mon topo")[1] == {"ok": True, "topo": True}
    assert harness.submitted == [] and events(harness) == []   # aucune phrase fixe : `idle` fausserait le tour en cours


def test_other_sentences_still_go_to_the_model_while_a_card_waits(env, monkeypatch):
    harness, world = env
    received(world)
    hold(monkeypatch, harness, card=True)
    assert say(harness, "quelle heure est-il") == (202, {"ok": True})
    assert harness.submitted == ["quelle heure est-il"]


# ---------------------------------------------------------------- 2. verrou : fermé par défaut
def test_an_unwired_lock_counts_as_locked(tmp_path):
    desk = World(tmp_path).desk
    desk.locked = None
    assert desk._is_locked() is True


def test_an_unreadable_lock_counts_as_locked_and_is_logged_without_content(tmp_path, caplog):
    desk = World(tmp_path).desk

    def broken() -> bool:
        raise AttributeError("secret-detail")

    desk.locked = broken
    caplog.set_level(logging.WARNING, logger="clovis.topo")
    assert desk._is_locked() is True
    text = " ".join(r.getMessage() for r in caplog.records)
    assert "verrou illisible (AttributeError)" in text and "secret-detail" not in text


def test_voice_play_is_refused_when_the_lock_cannot_be_read(env):
    harness, world = env
    received(world)
    world.desk.locked = None
    assert say(harness, "mon topo")[1] == {"ok": True, "topo": True}
    assert world.desk.wait_part()["command"] is None
    assert [e[1].get("text") for e in events(harness) if e[0] == "reply"] == ["Déverrouillez pour écouter votre topo."]


# ---------------------------------------------------------------- 3. livraison « parle » gardée
def propose(world: World) -> None:
    received(world)
    assert world.desk.decide("deverrouillage", VIBRATE, at(8))["decision"] == "propose"


def test_deliver_is_refused_while_a_request_runs_and_the_proposal_survives(env, monkeypatch):
    harness, world = env
    propose(world)
    ident = world.desk.pending_rows()[0]["id"]
    hold(monkeypatch, harness, busy=True)
    status, body = harness.call("/api/copilot/deliver", {"id": ident, "locked": False, "via": "wake"})
    assert status == 409 and body == {"error": "Je termine d'abord la demande en cours."}
    assert events(harness) == [] and world.desk.wait_part()["command"] is None
    hold(monkeypatch, harness)
    assert harness.call("/api/copilot/deliver", {"id": ident, "locked": False, "via": "wake"})[0] == 202


def test_deliver_is_refused_while_a_card_waits(env, monkeypatch):
    harness, world = env
    propose(world)
    ident = world.desk.pending_rows()[0]["id"]
    hold(monkeypatch, harness, card=True)
    assert harness.call("/api/copilot/deliver", {"id": ident, "locked": False, "via": "wake"})[0] == 409
    assert events(harness) == [] and len(world.desk.pending_rows()) == 1


# ---------------------------------------------------------------- 4. « parle » : un seul événement `user`
def test_a_failed_spoken_delivery_shows_the_request_once(env, monkeypatch):
    harness, world = env
    received(world)
    row = {"id": topo.topo_id("2000-01-01"), "kind": "message", "rev": 1, "age_s": 0}
    gone = {"yes": False}
    monkeypatch.setattr(world.desk, "pending_rows", lambda: [] if gone["yes"] else [row])
    real = world.desk.deliver

    def deliver(ident, before=None, check=None, locked_hint=False):   # la proposition disparaît entre `pending_rows` et `deliver`
        gone["yes"] = True
        return real(ident, before, check)

    monkeypatch.setattr(world.desk, "deliver", deliver)
    assert say(harness, "parle")[1] == {"ok": True, "delivered": False, "nothing": True}
    users = [data["text"] for kind, data in events(harness) if kind == "user"]
    assert users == ["parle"]


def test_a_successful_spoken_delivery_keeps_user_before_idle(env):
    harness, world = env
    propose(world)
    assert say(harness, "parle") == (202, {"ok": True, "delivered": True})
    kinds = [kind for kind, _ in events(harness)]
    assert kinds.count("user") == 1 and kinds.index("user") < kinds.index("idle")
