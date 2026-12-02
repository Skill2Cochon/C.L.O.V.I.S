"""Lot 1.73 (C), serveur : un « oui » dit à la voix ne vaut qu'avec la preuve de l'app (HMAC par la clé du pont, liée à
la carte et à son nonce). Le « non » vaut toujours ; le texte tapé et `/api/confirm` restent des accords au doigt.
Vrai serveur HTTP sur 127.0.0.1 ; la clé du pont est remplacée par une clé d'essai (jamais la vraie)."""
import hashlib
import hmac
import json
import threading
import time
import urllib.error
import urllib.request

import pytest

from clovis import agent as agent_module
from clovis import phone, phone_bridge, policy, server, voice_proof

KEY = b"cle-d-essai-du-pont"


def test_key_is_never_the_real_one():
    assert KEY == b"cle-d-essai-du-pont"


def proof_for(card_id, nonce, verdict="accepte"):
    message = "clovis-verdict\n%s\n%s\n%s" % (card_id, nonce, verdict)
    return hmac.new(KEY, message.encode("utf-8"), hashlib.sha256).hexdigest()


@pytest.fixture(autouse=True)
def bridge_key(monkeypatch):
    monkeypatch.setattr(phone_bridge, "app_mac",
                        lambda message: hmac.new(KEY, message.encode("utf-8"), hashlib.sha256).hexdigest())


@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    server.save_config({**server.load_config(), "confirm_mode": policy.CONFIRM_ALWAYS, "deepseek_key": "k",
                        "portal_token": "t"})
    bus = server.EventBus()
    server.ClovisHandler.bus = bus
    server.ClovisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.ClovisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"]
    server.ClovisHandler.agent.stop()
    httpd.shutdown()
    httpd.server_close()


def post(key, path, body):
    request = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                     data=json.dumps(body).encode("utf-8"), method="POST")
    request.add_header("X-Clovis-Key", key)
    request.add_header("Content-Type", "application/json; charset=utf-8")
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return response.status, json.loads(response.read().decode("utf-8") or "{}")
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode("utf-8") or "{}")


class Card:
    """Une carte d'accord en attente sur l'agent du serveur ; `answer` : (accepté, refusal) une fois répondue."""

    def __init__(self):
        self.agent = server.ClovisHandler.agent
        self.result = []
        self.thread = threading.Thread(target=lambda: self.result.append(self.agent._confirm("SMS", "SMS à Sam : « a »")),
                                       daemon=True)
        self.thread.start()
        deadline = time.monotonic() + 3
        while not self.agent.awaiting_confirmation and time.monotonic() < deadline:
            time.sleep(0.005)
        assert self.agent.awaiting_confirmation
        self.id = self.agent._confirm_id
        self.nonce = self.agent._confirm_nonce

    def finish(self):
        if self.agent.awaiting_confirmation:
            self.agent.answer_pending(False)
        self.thread.join(3)

    def accepted(self):
        self.thread.join(3)
        return self.result == [None]


def replies(key):
    status, body = None, None
    request = urllib.request.Request("http://127.0.0.1:%d/api/events?since=0&wait=0" % server.PORT)
    request.add_header("X-Clovis-Key", key)
    with urllib.request.urlopen(request, timeout=10) as response:
        body = json.loads(response.read().decode("utf-8"))
    return [event["data"] for event in body["events"] if event["type"] == "reply"]


# ---------------------------------------------------------------- voice_proof.accepts (pur)

def test_accepts_checks_class_proof_card_and_nonce():
    ok, phrase = voice_proof.accepts("accepte", proof_for(7, "ab12"), 7, "ab12")
    assert ok is True and phrase == ""
    assert voice_proof.accepts("accepte", proof_for(7, "ab12"), "7", "ab12")[0] is True
    for kind, phrase in (("indisponible", voice_proof.UNAVAILABLE), ("court", voice_proof.TOO_SHORT),
                         ("refuse", voice_proof.REFUSED), ("n'importe quoi", voice_proof.UNVERIFIED),
                         ("", voice_proof.UNVERIFIED), (None, voice_proof.UNVERIFIED)):
        assert voice_proof.accepts(kind, proof_for(7, "ab12"), 7, "ab12") == (False, phrase)
    assert voice_proof.accepts("accepte", "", 7, "ab12") == (False, voice_proof.UNVERIFIED)
    assert voice_proof.accepts("accepte", None, 7, "ab12") == (False, voice_proof.UNVERIFIED)
    assert voice_proof.accepts("accepte", proof_for(7, "ab12"), 7, "") == (False, voice_proof.UNVERIFIED)


def test_accepts_rejects_other_card_other_nonce_other_text_and_case():
    good = proof_for(7, "ab12")
    assert voice_proof.accepts("accepte", good, 8, "ab12")[0] is False
    assert voice_proof.accepts("accepte", good, 7, "ab13")[0] is False
    assert voice_proof.accepts("accepte", proof_for(7, "ab12", "refuse"), 7, "ab12")[0] is False
    assert voice_proof.accepts("accepte", good.upper(), 7, "ab12")[0] is False
    assert voice_proof.accepts("accepte", good[:-1], 7, "ab12")[0] is False
    assert voice_proof.accepts("accepte", "é" * 64, 7, "ab12")[0] is False          # non ASCII : jamais une exception
    assert voice_proof.accepts("accepte", 12345, 7, "ab12")[0] is False


def test_accepts_without_a_bridge_never_accepts(monkeypatch):
    monkeypatch.setattr(phone_bridge, "app_mac", lambda message: None)
    assert voice_proof.accepts("accepte", proof_for(7, "ab12"), 7, "ab12") == (False, voice_proof.UNVERIFIED)


def test_the_four_phrases_are_the_agreed_ones():
    assert voice_proof.UNAVAILABLE == ("Je ne prends pas ce oui à la voix : votre voix n'est pas apprise. "
                                       "Acceptez au doigt sur la carte.")
    assert voice_proof.TOO_SHORT == ("Je n'ai pas pu vérifier votre voix. Dites « oui, je confirme », ou acceptez au "
                                     "doigt sur la carte.")
    assert voice_proof.REFUSED == "Je ne reconnais pas votre voix. Acceptez au doigt sur la carte."
    assert voice_proof.UNVERIFIED == "Accord à la voix non vérifié. Acceptez au doigt sur la carte."


# ---------------------------------------------------------------- /api/chat, corps `verdict`

def test_voice_yes_without_proof_keeps_card_and_says_finger(srv):
    card = Card()
    status, body = post(srv, "/api/chat", {"text": "oui", "verdict": True, "id": card.id})
    assert status == 202 and body == {"ok": False, "finger": True}
    assert server.ClovisHandler.agent.awaiting_confirmation
    said = replies(srv)
    assert said[-1] == {"text": voice_proof.UNVERIFIED, "expects_answer": False}
    card.finish()
    assert not card.accepted()


@pytest.mark.parametrize("kind,phrase", [("indisponible", "UNAVAILABLE"), ("court", "TOO_SHORT"),
                                         ("refuse", "REFUSED"), ("accepte", "UNVERIFIED")])
def test_voice_yes_with_a_failing_class_says_its_phrase(srv, kind, phrase):
    card = Card()
    status, body = post(srv, "/api/chat", {"text": "oui", "verdict": True, "id": card.id,
                                           "voice_verdict": kind, "voice_proof": ""})
    assert status == 202 and body == {"ok": False, "finger": True}
    assert server.ClovisHandler.agent.awaiting_confirmation
    assert replies(srv)[-1]["text"] == getattr(voice_proof, phrase)
    card.finish()


def test_voice_yes_with_valid_proof_answers(srv):
    card = Card()
    status, body = post(srv, "/api/chat", {"text": "oui", "verdict": True, "id": card.id, "voice_verdict": "accepte",
                                           "voice_proof": proof_for(card.id, card.nonce)})
    assert status == 202 and body == {"ok": True, "confirmation": True}
    assert card.accepted()


def test_proof_of_other_card_or_nonce_fails(srv):
    card = Card()
    wrong = [proof_for(card.id + 1, card.nonce), proof_for(card.id, "0" * 16), proof_for(card.id, card.nonce, "refuse")]
    for proof in wrong:
        status, body = post(srv, "/api/chat", {"text": "oui", "verdict": True, "id": card.id,
                                               "voice_verdict": "accepte", "voice_proof": proof})
        assert (status, body) == (202, {"ok": False, "finger": True})
    assert server.ClovisHandler.agent.awaiting_confirmation
    card.finish()
    # une preuve d'une carte passée ne vaut pas pour la suivante (même identifiant impossible : le nonce change)
    first = Card()
    old_id, old_nonce = first.id, first.nonce
    first.finish()
    second = Card()
    assert second.nonce != old_nonce
    status, body = post(srv, "/api/chat", {"text": "oui", "verdict": True, "id": second.id, "voice_verdict": "accepte",
                                           "voice_proof": proof_for(old_id, old_nonce)})
    assert body == {"ok": False, "finger": True}
    second.finish()


def test_voice_yes_for_a_wrong_or_missing_card_is_still_a_conflict(srv):
    card = Card()
    for body in ({"text": "oui", "verdict": True}, {"text": "oui", "verdict": True, "id": card.id + 1},
                 {"text": "oui", "verdict": True, "id": "abc"}):
        assert post(srv, "/api/chat", body)[0] == 409
    assert server.ClovisHandler.agent.awaiting_confirmation
    card.finish()
    assert post(srv, "/api/chat", {"text": "oui", "verdict": True, "id": card.id,
                                   "voice_verdict": "accepte", "voice_proof": proof_for(card.id, card.nonce)})[0] == 409


def test_voice_yes_for_a_card_not_yet_shown_never_reaches_the_verdict(srv, monkeypatch):
    """Relecture B2 : un « oui » qui vise l'identifiant de la PROCHAINE carte (pas encore émise) est refusé 409 tout de
    suite : il ne passe jamais par `_verdict`, qui pourrait accepter cette carte si elle apparaissait entre-temps."""
    reached = []
    monkeypatch.setattr(server.ClovisHandler, "_verdict", lambda self, accepted, card_id: reached.append(card_id))
    agent = server.ClovisHandler.agent
    next_id = agent.confirm_id + 1
    status, _ = post(srv, "/api/chat", {"text": "oui", "verdict": True, "id": next_id, "voice_verdict": "accepte",
                                        "voice_proof": proof_for(next_id, "")})
    card = Card()   # la carte « suivante » apparaît : elle n'a reçu aucune réponse
    assert status == 409 and reached == [] and card.id == next_id and agent.awaiting_confirmation
    card.finish()


def test_voice_no_always_answers(srv):
    for extra in ({}, {"voice_verdict": "refuse", "voice_proof": ""}, {"voice_verdict": "court"},
                  {"voice_verdict": "indisponible"}):
        card = Card()
        status, body = post(srv, "/api/chat", {"text": "non", "verdict": False, "id": card.id, **extra})
        assert (status, body) == (202, {"ok": True, "confirmation": False})
        card.thread.join(3)
        assert card.result == [agent_module.agent_cards.REFUSED]


def test_spoken_yes_text_from_the_voice_needs_the_proof_too(srv):
    card = Card()
    status, body = post(srv, "/api/chat", {"text": "oui", "source": "voix"})
    assert (status, body) == (202, {"ok": False, "finger": True})
    assert server.ClovisHandler.agent.awaiting_confirmation
    assert replies(srv)[-1]["text"] == voice_proof.UNVERIFIED
    card.finish()


def test_spoken_no_text_from_the_voice_answers(srv):
    card = Card()
    status, body = post(srv, "/api/chat", {"text": "non", "source": "voix"})
    assert status == 202 and body.get("confirmation") is False
    card.thread.join(3)
    assert card.result == [agent_module.agent_cards.REFUSED]


def test_typed_yes_and_api_confirm_unchanged(srv):
    card = Card()
    status, body = post(srv, "/api/chat", {"text": "oui", "source": "page"})
    assert (status, body) == (202, {"ok": True, "confirmation": True}) and card.accepted()
    card = Card()
    status, body = post(srv, "/api/confirm", {"id": card.id, "accepted": True})
    assert status == 200 and card.accepted()
    card = Card()
    assert post(srv, "/api/confirm", {"id": card.id, "accepted": False})[0] == 200
    card.thread.join(3)
    assert card.result == [agent_module.agent_cards.REFUSED]
    card = Card()                                   # texte tapé sans « source » : page
    assert post(srv, "/api/chat", {"text": "oui"})[1] == {"ok": True, "confirmation": True} and card.accepted()


def test_voice_yes_with_no_card_waiting_is_not_intercepted(srv, monkeypatch):
    seen = []
    monkeypatch.setattr(server.ClovisHandler.agent, "submit", lambda text, ids, source: seen.append((text, source)))
    status, body = post(srv, "/api/chat", {"text": "oui", "source": "voix"})
    assert status == 202 and seen == [("oui", "voix")]


@pytest.mark.parametrize("text,expected", [("oui", True), ("oui je confirme", True), ("non", False),
                                           ("non merci", False), ("vas-y", True), ("peut-être", None), ("ok", None)])
def test_spoken_verdict_rules_unchanged(text, expected):
    assert policy.spoken_verdict(text) is expected
