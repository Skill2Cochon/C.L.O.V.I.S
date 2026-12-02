"""Accueil v2 (cahier 3.2, F-D5) : verrou de l'essai « Hey Jarvis ». Mémoire vive seulement, 60 s au plus."""
import time

from clovis import onboarding_trial, server
from tests.test_accueil_v2_routes import call, srv  # noqa: F401  (fixture du serveur de test)


class Clock:
    now = 100.0

    def __call__(self):
        return self.now


def test_the_lock_is_set_cleared_and_expires_alone_after_60_seconds():
    clock = Clock()
    lock = onboarding_trial.TrialLock(clock)
    assert not lock.active()
    lock.set(True)
    clock.now += 59.9
    assert lock.active()
    clock.now += 0.2
    assert not lock.active() and onboarding_trial.TRIAL_TTL_S == 60.0
    lock.set(True)
    lock.set(False)
    assert not lock.active()


def test_every_new_post_pushes_the_expiry_back():
    clock = Clock()
    lock = onboarding_trial.TrialLock(clock)
    lock.set(True)
    clock.now += 50
    lock.set(True)   # la page repose le verrou toutes les 50 s
    clock.now += 50
    assert lock.active()


def test_the_lock_never_touches_the_disk(tmp_path):
    lock = onboarding_trial.TrialLock()
    lock.set(True)
    assert list(tmp_path.iterdir()) == [] and not hasattr(lock, "_path")


def test_invalid_bodies_are_refused(srv):
    key, *_ = srv
    for bad in ({}, {"on": "oui"}, {"on": 1}, {"on": None}, {"actif": True}):
        assert call("/api/onboarding/trial", key, bad)[0] == 400
    assert call("/api/onboarding/trial", key, raw=b"pas du json")[0] == 400
    assert call("/api/onboarding/trial", key, {"on": True}) == (200, {"ok": True})
    assert call("/api/onboarding/trial", key)[0] == 404   # GET : route inconnue


def test_while_the_lock_is_set_a_voice_request_gets_409_and_never_reaches_the_agent(srv):
    key, _, bus, _ = srv
    agent = server.ClovisHandler.agent
    call("/api/onboarding/trial", key, {"on": True})
    before, last = agent.requests, bus.last_id
    assert call("/api/chat", key, {"text": "quelle heure est-il", "source": "voix"}) == (409, {"error": "essai en cours"})
    time.sleep(0.1)
    assert [e for e in bus.since(last, 0) if e["type"] in ("user", "reply", "idle")] == []   # rien n'a été soumis
    assert not agent.busy and agent.requests == before + 1   # la demande refusée compte quand même comme une demande


def test_while_the_lock_is_set_a_written_request_goes_through(srv):
    key, *_ = srv
    call("/api/onboarding/trial", key, {"on": True})
    assert call("/api/chat", key, {"text": "bonjour Clovis", "source": "page"})[0] == 202
    assert call("/api/chat", key, {"text": "bonjour Clovis"})[0] == 202   # source absente : page


def test_while_the_lock_is_set_the_copilot_delivery_gets_409(srv):
    key, *_ = srv
    call("/api/onboarding/trial", key, {"on": True})
    for via in ("wake", "presence"):
        assert call("/api/copilot/deliver", key, {"id": "b12", "locked": False, "via": via}) == (409, {"error": "essai en cours"})


def test_lifting_the_lock_restores_both_paths(srv):
    key, *_ = srv
    call("/api/onboarding/trial", key, {"on": True})
    assert call("/api/onboarding/trial", key, {"on": False}) == (200, {"ok": True})
    # copilote absent du serveur de test : 503, preuve que la livraison n'est plus bloquée par le verrou
    assert call("/api/copilot/deliver", key, {"id": "b12", "locked": False, "via": "wake"})[0] == 503
    assert call("/api/chat", key, {"text": "salut", "source": "voix"})[0] == 202


def test_the_lock_expires_alone_on_the_server(srv, monkeypatch):
    key, *_ = srv
    clock = Clock()
    monkeypatch.setattr(server.ClovisHandler, "trial", onboarding_trial.TrialLock(clock))
    call("/api/onboarding/trial", key, {"on": True})
    assert call("/api/chat", key, {"text": "salut", "source": "voix"})[0] == 409
    clock.now += 61
    assert call("/api/chat", key, {"text": "salut", "source": "voix"})[0] == 202
