"""1.51 (28/11) : « bonjour » lance la routine du matin ; lecture à la voix téléphone verrouillé (`topo_locked_voice`)
selon l'attestation `voice_check` portée par la requête elle-même."""
from __future__ import annotations

import logging
import time

import pytest

from clovis import fragment_guard, server, topo, topo_rules
from tests.test_topo_start_check import FakeTimer
from tests.test_topo_store import DAY, FACTS, SHA, World, at
from clovis import agent_notifs, routines
from tests import notif_harness as nh
from tests.test_topo_voice import events, played, received
from tests.test_topo_voice import say as _say


@pytest.fixture(params=["1.51 seul", "1.53 branche"])
def env(request, monkeypatch, tmp_path):
    """Chaque test de « bonjour » tourne sans, puis avec le moteur de routines branché comme dans `serve()` : même résultat."""
    harness = nh.start(monkeypatch, tmp_path)
    world = World(tmp_path / "world")
    world.desk._bus = harness.bus
    world.desk.say_fixed = lambda user, spoken: agent_notifs.say_fixed(harness.agent, user, spoken)
    server.ClovisHandler.topo_desk = world.desk
    submitted: list[str] = []
    monkeypatch.setattr(harness.agent, "submit", lambda text, ids=(), source="page": submitted.append(text))
    harness.submitted = submitted
    if request.param == "1.53 branche":
        desk = routines.RoutineDesk(tmp_path / "routines.json", lambda: world.config, topo=world.desk, hub=None,
                                    say_fixed=lambda user, spoken: agent_notifs.say_fixed(harness.agent, user, spoken))
        world.desk.routine_owns_bonjour = desk.topo_serves_bonjour
        server.ClovisHandler.routine_desk = desk
    yield harness, world
    server.ClovisHandler.routine_desk = None
    harness.close()


def say(harness, text: str, **extra):
    """Comme l'app : une commande vocale porte `source: voix` (l'attestation n'est prise que d'elle)."""
    return _say(harness, text, **{"source": "voix", **extra})

HELLO = "Bonjour Monsieur."
LOCKED_SAY = "Déverrouillez pour écouter votre topo."
NOT_READY = "Votre topo n'est pas encore prêt."
ALREADY = "Vous avez déjà écouté votre topo. Dites mon topo pour le réécouter."


def replies(harness) -> list[str]:
    return [data["text"] for kind, data in events(harness) if kind == "reply"]


def command(world: World):
    return world.desk.wait_part()["command"]


def wait_fetch(world: World) -> None:
    deadline = time.time() + 5
    while world.desk._running and time.time() < deadline:
        time.sleep(0.01)
    assert not world.desk._running


# ---------------------------------------------------------------- phrase entière
@pytest.mark.parametrize("text", ["bonjour", "Bonjour.", "Bonjour Jarvis", "Jarvis, bonjour", "Hey Jarvis, bonjour", "salut",
                                  "Salut Jarvis !", "BONJOUR"])
def test_whole_phrase_greetings(text):
    assert topo_rules.greeting(text) is True


@pytest.mark.parametrize("text", ["bonne journée", "bonjour, envoie un message à Marc", "bonjour comment vas-tu", "", None,
                                  "salut tout le monde", "bonsoir", "jarvis", "mon topo"])
def test_anything_else_is_not_a_greeting(text):
    assert topo_rules.greeting(text) is False


def test_a_longer_phrase_goes_to_the_model_as_before(env):
    harness, world = env
    received(world)
    assert say(harness, "bonjour, envoie un message à Marc")[1] == {"ok": True}
    assert harness.submitted == ["bonjour, envoie un message à Marc"] and command(world) is None
    assert say(harness, "bonne journée")[1] == {"ok": True} and harness.submitted[-1] == "bonne journée"


def test_routine_bonjour_off_sends_bonjour_to_the_model(env):
    harness, world = env
    received(world)
    world.config["routine_bonjour"] = "off"
    assert say(harness, "bonjour")[1] == {"ok": True}
    assert harness.submitted == ["bonjour"] and command(world) is None


# ---------------------------------------------------------------- branches du point 1
def test_ready_topo_greets_then_plays(env, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    harness, world = env
    received(world)
    assert say(harness, "bonjour") == (202, {"ok": True, "topo": True})
    assert harness.submitted == []
    assert [k for k, _ in events(harness)] == ["user", "reply", "idle"] and replies(harness) == [HELLO]
    cmd = command(world)
    assert cmd["action"] == "play" and cmd["cause"] == "bonjour" and cmd["date"] == DAY and cmd["position_s"] == 0
    assert "topo : bonjour (lecture)" in " ".join(r.getMessage() for r in caplog.records)


def test_a_paused_topo_resumes_at_its_position(env):
    harness, world = env
    received(world)
    played(world, "start", 0)
    played(world, "pause", 41)
    say(harness, "bonjour")
    assert command(world)["position_s"] == 41


@pytest.mark.parametrize("form,expected", [("madame", "Bonjour Madame."), ("aucune", "Bonjour."), ("monsieur", HELLO)])
def test_greeting_follows_the_address_form(env, form, expected):
    harness, world = env
    received(world)
    world.config["address_form"] = form
    say(harness, "bonjour")
    assert replies(harness) == [expected]


@pytest.mark.parametrize("hour,word", [(7, "Bonjour"), (17, "Bonjour"), (18, "Bonsoir"), (22, "Bonsoir")])
def test_bonsoir_from_18h(env, hour, word):
    harness, world = env
    received(world)
    world.clock.set(hour, 30)
    say(harness, "salut")
    assert replies(harness) == [word + " Monsieur."]


def test_not_received_says_not_ready_and_starts_a_fetch(env, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    harness, world = env
    assert say(harness, "bonjour")[1] == {"ok": True, "topo": True}
    assert replies(harness) == [HELLO + " " + NOT_READY]
    wait_fetch(world)
    assert world.desk._last_fetch["cause"] == "demande" and ("find",) in world.drive.calls
    assert harness.submitted == [] and command(world) is None
    assert "topo : bonjour (pas_pret)" in " ".join(r.getMessage() for r in caplog.records)


def test_a_topo_arriving_within_90_seconds_is_played(env):
    harness, world = env
    say(harness, "bonjour")
    wait_fetch(world)
    world.mono.t += 60
    world.drive.publish()
    world.fetch()
    cmd = command(world)
    assert cmd["action"] == "play" and cmd["cause"] == "bonjour"
    assert SHA in world.desk._state["days"][DAY]["auto_played_sha"]


def test_a_topo_arriving_after_90_seconds_is_not_played(env):
    harness, world = env
    say(harness, "bonjour")
    wait_fetch(world)
    world.mono.t += 91
    world.drive.publish()
    world.fetch()
    assert command(world) is None


def test_the_90_second_wait_is_used_once(env):
    harness, world = env
    say(harness, "bonjour")
    wait_fetch(world)
    world.drive.publish()
    world.fetch()
    first = command(world)["seq"]
    world.desk._state["days"][DAY]["finished"] = True
    world.drive.publish(mp3=b"ID3" + b"x" * 90_000)   # un second dépôt plus tard : rien ne repart seul
    world.mono.t += 10
    world.fetch()
    assert command(world)["seq"] == first


def test_after_noon_without_a_topo_the_greeting_alone_is_enough(env):
    harness, world = env
    world.clock.set(13, 0)
    say(harness, "bonjour")
    assert replies(harness) == [HELLO]
    assert world.drive.calls == [] and not world.desk._running and command(world) is None


def test_drive_access_missing_greets_then_says_it(tmp_path, monkeypatch, env):
    harness, world = env
    world.hub.drive = False
    say(harness, "bonjour")
    assert replies(harness) == [HELLO + " L'accès au Drive n'est pas accordé."] and command(world) is None


def test_topo_off_greets_then_says_it(env):
    harness, world = env
    world.config["topo_mode"] = "off"
    say(harness, "bonjour")
    assert replies(harness) == [HELLO + " Le topo n'est pas activé : ajoutez l'accès au Drive dans les réglages."]
    assert command(world) is None and world.drive.calls == []


def test_already_listened_to_the_end_says_so(env):
    harness, world = env
    received(world)
    played(world, "start", 0)
    played(world, "end", 600)
    say(harness, "bonjour")
    assert replies(harness) == [HELLO + " " + ALREADY] and command(world) is None


# ---------------------------------------------------------------- pendant un tour ou une carte
def test_bonjour_during_a_turn_behaves_like_mon_topo(env, monkeypatch):
    """1.71 L1-d : comme « mon topo », « bonjour » dit pendant un tour ne pose AUCUNE commande avant la fin du tour ;
    la lecture est posée après (cause `bonjour`, date du jour, position 0), derrière la réponse du tour (`after_event`)."""
    harness, world = env
    received(world)
    FakeTimer.made = []
    monkeypatch.setattr(topo.threading, "Timer", FakeTimer)   # le minuteur de 1 s se déclenche à la main, sans dormir
    state = {"busy": True}
    monkeypatch.setattr(type(harness.agent), "busy", property(lambda self: state["busy"]))
    world.desk.busy = lambda: state["busy"]   # comme `serve()` : le bureau lit l'état de l'agent
    assert say(harness, "bonjour") == (202, {"ok": True, "topo": True})
    assert events(harness) == [] and harness.submitted == []   # ni `user`, ni `idle`, ni salut
    assert command(world) is None                               # rien n'est posé pendant le tour
    (timer,) = [t for t in FakeTimer.made if t.interval == topo.ARRIVAL_RETRY_S]
    timer.fire()                                                # le tour dure encore : nouvel essai, toujours rien
    assert command(world) is None
    harness.bus.emit("reply", {"text": "Voilà."})               # la réponse du tour
    number = harness.bus.last_id
    state["busy"] = False
    [t for t in FakeTimer.made if t.interval == topo.ARRIVAL_RETRY_S][-1].fire()
    cmd = command(world)
    assert cmd["action"] == "play" and cmd["cause"] == "bonjour" and cmd["date"] == DAY and cmd["position_s"] == 0
    assert cmd["after_event"] == number


def test_bonjour_during_a_turn_without_topo_says_nothing_and_stays_off_the_model(env, monkeypatch):
    harness, world = env
    monkeypatch.setattr(type(harness.agent), "awaiting_confirmation", property(lambda self: True))
    assert say(harness, "bonjour")[1] == {"ok": True, "topo": True}
    assert events(harness) == [] and harness.submitted == [] and command(world) is None
    wait_fetch(world)
    assert world.desk._last_fetch["cause"] == "demande"


def test_nothing_enters_the_history_or_the_model(env):
    harness, world = env
    received(world)
    before = list(harness.agent._history)
    say(harness, "bonjour")
    assert harness.agent._history == before and harness.submitted == []


# ---------------------------------------------------------------- point 2 : voix + verrouillé
def locked_say(harness, world, text="mon topo", **extra):
    world.desk.locked = lambda: True
    return say(harness, text, **extra)


def fresh_events(harness, since: int) -> list[str]:
    return replies(harness)[since:]


@pytest.mark.parametrize("check", ["accepte"])
def test_voix_reconnue_plays_only_on_an_accepted_attestation(env, check, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    harness, world = env
    received(world)
    assert locked_say(harness, world, voice_check=check)[1] == {"ok": True, "topo": True}
    assert command(world)["action"] == "play" and replies(harness) == []
    assert "topo : voix verrouillé (voix_reconnue)" in " ".join(r.getMessage() for r in caplog.records)


@pytest.mark.parametrize("extra,reason", [({}, "controle_eteint"), ({"voice_check": "refuse"}, "refus"),
                                          ({"voice_check": "eteint"}, "controle_eteint"),
                                          ({"voice_check": "inconnu"}, "controle_eteint"),
                                          ({"voice_check": True}, "controle_eteint"), ({"voice_check": "ACCEPTE"}, "controle_eteint"),
                                          ({"voice_check": ["accepte"]}, "controle_eteint"), ({"voice_check": 1}, "controle_eteint")])
def test_voix_reconnue_refuses_everything_but_an_accepted_verdict(env, extra, reason, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    harness, world = env
    received(world)
    assert locked_say(harness, world, **extra)[1] == {"ok": True, "topo": True}
    assert command(world) is None and replies(harness) == [LOCKED_SAY]
    assert "topo : voix verrouillé (%s)" % reason in " ".join(r.getMessage() for r in caplog.records)


def test_jamais_refuses_even_an_accepted_verdict(env, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    harness, world = env
    received(world)
    world.config["topo_locked_voice"] = "jamais"
    locked_say(harness, world, voice_check="accepte")
    assert command(world) is None and replies(harness) == [LOCKED_SAY]
    assert "topo : voix verrouillé (jamais)" in " ".join(r.getMessage() for r in caplog.records)


@pytest.mark.parametrize("extra", [{}, {"voice_check": "refuse"}, {"voice_check": "eteint"}])
def test_toujours_plays_without_any_check(env, extra, caplog):
    caplog.set_level(logging.INFO, logger="clovis.topo")
    harness, world = env
    received(world)
    world.config["topo_locked_voice"] = "toujours"
    locked_say(harness, world, **extra)
    assert command(world)["action"] == "play" and replies(harness) == []
    assert "topo : voix verrouillé (toujours)" in " ".join(r.getMessage() for r in caplog.records)


def test_an_unlocked_phone_needs_no_attestation(env):
    harness, world = env
    received(world)
    world.desk.locked = lambda: False
    say(harness, "mon topo")
    assert command(world)["action"] == "play"


def test_bonjour_locked_greets_then_says_unlock(env):
    harness, world = env
    received(world)
    locked_say(harness, world, "bonjour")
    assert replies(harness) == [HELLO + " " + LOCKED_SAY] and command(world) is None
    locked_say(harness, world, "bonjour", voice_check="accepte")
    assert command(world)["cause"] == "bonjour"


def test_the_attestation_travels_with_its_own_command_only(env):
    harness, world = env
    received(world)
    locked_say(harness, world, voice_check="accepte")
    seq = command(world)["seq"]
    say(harness, "mon topo")   # la commande suivante n'a pas d'attestation : refusée, rien ne survit à la précédente
    assert command(world)["seq"] == seq and replies(harness) == [LOCKED_SAY]


def test_an_unauthenticated_request_is_refused_before_the_attestation_counts(env):
    harness, world = env
    received(world)
    world.desk.locked = lambda: True
    status, _ = harness.call("/api/chat", {"text": "mon topo", "voice_check": "accepte"}, key=None)
    assert status == 401 and command(world) is None and events(harness) == []
    status, _ = harness.call("/api/chat", {"text": "mon topo", "voice_check": "accepte"}, key="mauvaise")
    assert status == 401 and command(world) is None


def test_the_attestation_is_never_a_state_of_the_desk(env):
    """« bonjour » verrouillé sans topo, avec « accepte » : le topo arrive ensuite ; « mon topo » sans attestation dit la phrase
    fixe, et l'attestation du « bonjour » n'a servi qu'à l'arrivée de CE topo (aucun cache sous aucun nom)."""
    harness, world = env
    locked_say(harness, world, "bonjour", voice_check="accepte")
    wait_fetch(world)
    world.desk.locked = lambda: True
    world.drive.publish()
    world.fetch()
    assert command(world)["cause"] == "bonjour"
    seq = command(world)["seq"]
    before = len(replies(harness))
    assert say(harness, "mon topo")[1] == {"ok": True, "topo": True}   # sans attestation
    assert command(world)["seq"] == seq and replies(harness)[before:] == [LOCKED_SAY]
    assert say(harness, "mon topo", voice_check="accepte")[1] == {"ok": True, "topo": True}
    assert command(world)["seq"] == seq + 1


def test_stop_while_locked_still_works_without_attestation(env):
    harness, world = env
    received(world)
    played(world, "start", 0)
    locked_say(harness, world, "stop")
    assert command(world)["action"] == "stop"


# ---------------------------------------------------------------- « parle » (proposition) verrouillé
VIBRATE = {"ringer": "vibreur", "dnd": False, "call": False, "music": False, "volume_zero": False, "copilot_quiet": ""}


def propose(world: World) -> None:
    received(world)
    assert world.desk.decide("deverrouillage", VIBRATE, at(8))["decision"] == "propose"


def test_spoken_parle_locked_follows_the_same_rule(env):
    harness, world = env
    propose(world)
    world.desk.locked = lambda: True
    assert say(harness, "parle", voice_check="refuse")[1] == {"ok": True, "delivered": True}
    assert replies(harness) == [LOCKED_SAY] and command(world) is None
    assert say(harness, "parle", voice_check="accepte")[1] == {"ok": True, "delivered": True}
    assert command(world)["action"] == "play" and command(world)["cause"] == "proposition"


def test_deliver_route_takes_the_attestation_in_its_own_body(env):
    harness, world = env
    propose(world)
    ident = world.desk.pending_rows()[0]["id"]
    world.desk.locked = lambda: True
    body = {"id": ident, "locked": True, "via": "wake"}
    assert harness.call("/api/copilot/deliver", body)[0] == 409
    assert harness.call("/api/copilot/deliver", {**body, "voice_check": "refuse"})[0] == 409
    assert command(world) is None
    assert harness.call("/api/copilot/deliver", {**body, "voice_check": "accepte"})[0] == 202
    assert command(world)["action"] == "play"


def test_deliver_while_locked_with_jamais_and_toujours(env):
    harness, world = env
    propose(world)
    ident = world.desk.pending_rows()[0]["id"]
    world.desk.locked = lambda: True
    world.config["topo_locked_voice"] = "jamais"
    assert world.desk.deliver(ident, None, "accepte")[0] == 409
    world.config["topo_locked_voice"] = "toujours"
    assert world.desk.deliver(ident, None, None)[0] == 202


def test_the_notification_button_keeps_its_unlock_requirement(env):
    harness, world = env
    propose(world)
    world.desk.locked = lambda: True
    world.config["topo_locked_voice"] = "jamais"
    assert world.desk.accept(DAY, SHA, "notification")[0] == 200   # `accept` n'est pas gardé ici : l'app exige le déverrouillage


# ---------------------------------------------------------------- reprise 28/11 : relecture adverse
def test_bonjour_play_claims_the_topo_and_withdraws_the_proposal(env):
    """R4 : après « bonjour » (lecture), un déverrouillage normal ne repropose ni ne rejoue le topo."""
    harness, world = env
    propose(world)
    assert world.desk.pending_rows() != []
    assert say(harness, "bonjour") == (202, {"ok": True, "topo": True})
    assert SHA in world.desk._state["days"][DAY]["auto_played_sha"] and world.desk.pending_rows() == []
    played(world, "start", 0)
    played(world, "stop", 30)
    assert world.desk.decide("deverrouillage", FACTS, at(8))["decision"] == "none"


def test_bonjour_during_a_turn_claims_the_topo_too(env, monkeypatch):
    harness, world = env
    propose(world)
    monkeypatch.setattr(type(harness.agent), "busy", property(lambda self: True))
    say(harness, "bonjour")
    assert SHA in world.desk._state["days"][DAY]["auto_played_sha"] and world.desk.pending_rows() == []
    assert world.desk.decide("deverrouillage", FACTS, at(8))["decision"] == "none"


def test_bonjour_after_a_question_of_clovis_is_an_answer(env):
    harness, world = env
    received(world)
    fragment_guard.note_said(harness.agent, True, "Quel message pour Marc ?")
    assert say(harness, "bonjour")[1] == {"ok": True} and harness.submitted == ["bonjour"] and command(world) is None
    assert say(harness, "mon topo")[1] == {"ok": True, "topo": True}   # « mon topo » n'est pas concerné
    assert command(world)["action"] == "play"


def test_bonjour_long_after_the_question_is_the_routine(env):
    harness, world = env
    received(world)
    fragment_guard.note_said(harness.agent, True, "Quel message pour Marc ?")
    harness.agent._question_at -= fragment_guard.FOLLOW_WINDOW_S + 5
    assert say(harness, "bonjour")[1] == {"ok": True, "topo": True} and harness.submitted == []


def test_bonjour_after_a_copilot_call_is_an_answer(env, monkeypatch):
    harness, world = env
    received(world)
    monkeypatch.setattr(server.ClovisHandler, "_call_recent", lambda self, with_pc=True, with_topo=True: True)
    assert say(harness, "bonjour")[1] == {"ok": True} and harness.submitted == ["bonjour"] and command(world) is None


def test_a_typed_text_is_never_attested(env):
    harness, world = env
    received(world)
    assert locked_say(harness, world, voice_check="accepte", source="page")[1] == {"ok": True, "topo": True}
    assert command(world) is None and replies(harness) == [LOCKED_SAY]
    assert locked_say(harness, world, voice_check="accepte", source="voix")[1] == {"ok": True, "topo": True}
    assert command(world)["action"] == "play"


def test_deliver_takes_the_lock_said_by_the_app(env):
    harness, world = env
    propose(world)
    ident = world.desk.pending_rows()[0]["id"]
    world.desk.locked = lambda: False   # l'état du serveur est en retard
    body = {"id": ident, "locked": True, "via": "wake"}
    assert harness.call("/api/copilot/deliver", body)[0] == 409 and command(world) is None
    assert harness.call("/api/copilot/deliver", {**body, "voice_check": "accepte"})[0] == 202


def test_an_arriving_topo_is_dropped_when_the_agent_became_busy(env):
    harness, world = env
    busy = {"on": False}
    world.desk.busy = lambda: busy["on"]
    say(harness, "bonjour")
    wait_fetch(world)
    busy["on"] = True   # un tour ou une carte commencent avant l'arrivée
    world.drive.publish()
    world.fetch()
    assert command(world) is None


def test_an_arriving_topo_is_dropped_when_the_routine_is_cut_meanwhile(env):
    harness, world = env
    say(harness, "bonjour")
    wait_fetch(world)
    world.config["routine_bonjour"] = "off"
    world.drive.publish()
    world.fetch()
    assert command(world) is None


def test_an_arriving_topo_is_dropped_when_the_topo_is_cut_meanwhile(env):
    harness, world = env
    say(harness, "bonjour")
    wait_fetch(world)
    world.config["topo_mode"] = "off"
    world.drive.publish()
    world.fetch()
    assert command(world) is None


def test_stop_cancels_the_wait_of_bonjour(env):
    harness, world = env
    say(harness, "bonjour")
    wait_fetch(world)
    say(harness, "stop")
    world.drive.publish()
    world.fetch()
    assert command(world) is None


@pytest.mark.parametrize("text,expected", [("Hey Max, bonjour", True), ("Max, salut", True), ("bonjour Max", True),
                                           ("bonjour Jarvis", False), ("hey jarvis, bonjour", False), ("bonjour", True)])
def test_greeting_follows_the_configured_name(text, expected):
    assert topo_rules.greeting(text, "Max") is expected


def test_greeting_with_another_name_runs_the_routine(env):
    harness, world = env
    received(world)
    world.config["assistant_name"] = "Max"
    assert say(harness, "Hey Max, bonjour")[1] == {"ok": True, "topo": True} and harness.submitted == []
