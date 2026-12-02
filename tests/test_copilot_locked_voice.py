"""1.57 : `copilot_locked_voice` contre le vrai serveur : livraison d'un dossier téléphone verrouillé, attestation de voix."""
import json
import logging

import pytest

from jarvis import policy, server
from tests.test_copilot import SECRET, deliver_body, make_ready_real, request, srv  # noqa: F401

PHRASE = "Monsieur, un message vous attend. Déverrouillez puis dites « Hey Jarvis, parle »."
PRIVATE = "Zébulon"


def setting(**changes):
    server.save_config({**server.load_config(), **changes})


def ready(srv_):
    key, cop, clock = srv_
    return key, cop, make_ready_real(cop, clock, title=PRIVATE, content=SECRET)


def events(key):
    return json.loads(request("/api/events?since=0", key)[1])["events"]


def reply_texts(key):
    out = []
    for e in events(key):
        data = e.get("data", e)
        if isinstance(data, dict) and "expects_answer" in data:
            out.append(data["text"])
    return out


def deliver(key, bid, check=None, locked=True, via="wake"):
    body = deliver_body(bid, locked, via)
    if check is not None:
        body["voice_check"] = check
    status, raw = request("/api/copilot/deliver", key, body)
    return status, json.loads(raw)


def pending_ids(key):
    return [r["id"] for r in json.loads(request("/api/copilot/pending?since=0&wait=0", key)[1])["ready"]]


def test_default_is_toujours_and_locked_delivery_is_unchanged(srv):
    key, _, bid = ready(srv)
    assert policy.setting(server.load_config(), "copilot_locked_voice") == "toujours"
    status, body = deliver(key, bid, check=None, locked=True)
    assert status == 202 and body == {"ok": True}
    assert PHRASE not in reply_texts(key) and len(reply_texts(key)) == 1


def test_voix_reconnue_with_accepte_delivers(srv):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="voix_reconnue")
    status, body = deliver(key, bid, check="accepte")
    assert (status, body) == (202, {"ok": True}) and PHRASE not in reply_texts(key)


@pytest.mark.parametrize("check", [None, "eteint", "refuse", "ACCEPTE", " accepte", 1, True, "x"])
def test_voix_reconnue_retains_without_exact_accepte(srv, check):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="voix_reconnue")
    body = {"id": bid, "locked": True, "via": "presence"}
    if check is not None:
        body["voice_check"] = check
    status, raw = request("/api/copilot/deliver", key, body)
    assert status == 202 and json.loads(raw) == {"ok": True, "delivered": False, "voice": "retenu"}
    assert reply_texts(key) == [PHRASE]
    assert PRIVATE not in json.dumps(events(key)) and SECRET not in json.dumps(events(key))
    assert bid in pending_ids(key)   # le dossier reste prêt


def test_jamais_retains_even_with_accepte(srv):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="jamais")
    status, body = deliver(key, bid, check="accepte")
    assert status == 202 and body["voice"] == "retenu" and reply_texts(key) == [PHRASE] and bid in pending_ids(key)


@pytest.mark.parametrize("mode", ["voix_reconnue", "jamais"])
def test_open_phone_always_delivers(srv, mode):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice=mode)
    server.JarvisHandler.agent.desk.lock.update(False)
    status, body = deliver(key, bid, check=None, locked=False)
    assert (status, body) == (202, {"ok": True}) and PHRASE not in reply_texts(key)


def test_server_side_lock_counts_even_if_the_body_says_open(srv):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="voix_reconnue")
    server.JarvisHandler.agent.desk.lock.update(True)
    status, body = deliver(key, bid, check=None, locked=False)
    assert status == 202 and body.get("voice") == "retenu"


def test_busy_agent_is_409_and_briefing_intact(srv):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="jamais")
    agent = server.JarvisHandler.agent
    agent._busy.acquire()
    try:
        status, _ = deliver(key, bid, check=None)
    finally:
        agent._busy.release()
    assert status == 409 and bid in pending_ids(key)


def test_retained_briefing_can_still_be_delivered_later(srv):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="voix_reconnue")
    assert deliver(key, bid, check=None)[1].get("voice") == "retenu"
    assert deliver(key, bid, check="accepte") == (202, {"ok": True})


def test_invalid_setting_value_is_400(srv):
    assert request("/api/config", srv[0], {"copilot_locked_voice": "peut_etre"})[0] == 400
    assert request("/api/config", srv[0], {"copilot_locked_voice": "voix_reconnue"})[0] == 200


def test_voice_parle_with_and_without_attestation(srv):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="voix_reconnue")
    server.JarvisHandler.agent.desk.lock.update(True)
    assert request("/api/chat", key, {"text": "parle", "source": "voix"})[0] == 202
    assert bid in pending_ids(key) and reply_texts(key) == [PHRASE]
    assert request("/api/chat", key, {"text": "parle", "source": "voix", "voice_check": "accepte"})[0] == 202
    assert bid not in pending_ids(key)


def test_page_source_is_never_attested(srv):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="voix_reconnue")
    server.JarvisHandler.agent.desk.lock.update(True)
    request("/api/chat", key, {"text": "parle", "source": "page", "voice_check": "accepte"})
    assert bid in pending_ids(key)


def test_journal_keeps_classes_only(srv, caplog):
    key, _, bid = ready(srv)
    setting(copilot_locked_voice="voix_reconnue")
    with caplog.at_level(logging.INFO):
        deliver(key, bid, check="refuse")
    lines = [r.getMessage() for r in caplog.records if "verrou voix" in r.getMessage()]
    assert len(lines) == 1 and "refuse" in lines[0] and "voix_reconnue" in lines[0] and "retenue" in lines[0]
    blob = "\n".join(r.getMessage() for r in caplog.records)
    assert PRIVATE not in blob and SECRET not in blob and PHRASE not in blob
