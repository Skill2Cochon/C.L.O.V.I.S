"""1.41 f et a, b, c, d : les routes `/api/pc/*` et la livraison, contre le vrai serveur HTTP (port libre), modèle absent.

Une route éteinte répond comme une route inconnue ; le verrou inconnu vaut verrouillé pour toute livraison vocale ;
l'annonce du PC n'ouvre jamais le micro ; un « oui » nu juste après est renvoyé vers le PC. Textes et noms inventés."""
import json
import threading

import pytest

from clovis import agent as agent_module
from clovis import attachments, journal, llm, notes, pc_call, phone, reminders, server
from clovis.copilot import Copilot
from tests.test_budget import T0, Clock, ListPhone
from tests.test_copilot import deliver_body, request

TEXT = "Le rendu est fini"
NAME = "Bureau"
FIXED_LOCKED = "Monsieur, votre PC veut vous parler. Déverrouillez puis dites « Hey Jarvis, parle »."
SAID = "Monsieur, message de Bureau : Le rendu est fini. Répondez sur le PC."


@pytest.fixture
def box(monkeypatch, tmp_path):
    """(clé, agent, copilote, file PC, rappels, horloge, événements) : serveur vrai, modèle interdit."""
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(phone, "contacts", lambda: [])
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    monkeypatch.setattr(llm, "chat", lambda *a, **k: pytest.fail("le modèle ne doit pas être appelé"))
    server.save_config({**server.load_config(), "deepseek_key": "k", "portal_token": "t",
                        "pc_link": "on", "pc_call": "on"})
    ListPhone(monkeypatch)
    bus, clock, events = server.EventBus(), Clock(), []

    def emit(kind, data):
        events.append((kind, data))
        bus.emit(kind, data)

    j = journal.Journal(tmp_path / "journal", server.load_config, clock)
    store = reminders.Reminders(tmp_path / reminders.FILE_NAME, server.load_config, clock)
    notes_store = notes.NotesStore(tmp_path / notes.FILE_NAME, server.load_config, clock)
    agent = agent_module.Agent(server.load_config, emit, clock, journal_obj=j, notes_store=notes_store)
    agent._reminders = store
    cop = Copilot(server.load_config, bus.emit, tmp_path / "copilot.json", clock)
    pcs = pc_call.PcCalls(server.load_config, clock)
    h = server.ClovisHandler
    h.bus, h.agent, h.copilot, h.reminder_store, h.pc_store = bus, agent, cop, store, pcs
    httpd = server.ThreadingHTTPServer((server.HOST, 0), h)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"], agent, cop, pcs, store, clock, events
    httpd.shutdown()
    httpd.server_close()
    h.copilot = h.reminder_store = h.pc_store = None


def post(key, body, path="/api/pc/call"):
    status, raw = request(path, key, body)
    return status, json.loads(raw)


def call(**changes):
    return {"id": "11111111-aaaa-4bbb-8ccc-000000000001", "text": TEXT, "priority": 3, "pc_name": NAME,
            "age_s": 0, **changes}


def pending(key):
    return json.loads(request("/api/copilot/pending?since=0&wait=0", key)[1])


def replies(events):
    return [data for kind, data in events if kind == "reply"]


def set_config(**changes):
    server.save_config({**server.load_config(), **changes})


def say(key, text):
    return request("/api/chat", key, {"text": text})


# ---------------------------------------------------------------- clé et route éteinte

def test_both_routes_need_the_key(box):
    assert request("/api/pc/call", None, call())[0] == 401
    assert request("/api/pc/hello", None, {"n": "nombre-12345678"})[0] == 401


@pytest.mark.parametrize("settings", [{"pc_link": "off", "pc_call": "off"}, {"pc_link": "on", "pc_call": "off"},
                                      {"pc_link": "off", "pc_call": "on"}])
def test_a_route_that_is_off_answers_like_an_unknown_route_and_keeps_nothing(box, settings):
    key, _, _, pcs, _, _, _ = box
    set_config(**settings)
    unknown = request("/api/pc/inexistante", key, call())
    assert request("/api/pc/call", key, call()) == unknown and unknown[0] == 404
    set_config(pc_link="on", pc_call="on")
    assert pcs.count() == 0


def test_defaults_leave_the_route_off(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    config = server.load_config()
    assert pc_call.PcCalls(server.load_config).enabled() is False and "pc_call" not in config


# ---------------------------------------------------------------- acceptation et refus

def test_a_good_call_is_accepted_and_published_after_the_reminders(box):
    key, agent, cop, pcs, store, clock, events = box
    entry, _ = store.add(T0 + 5, "appeler le garage")
    clock.now = T0 + 6
    status, body = post(key, call())
    assert status == 202 and body == {"ok": True}
    ready = pending(key)["ready"]
    assert [r["id"] for r in ready][0] == entry["id"] and pc_call.RANK_RE.fullmatch(ready[-1]["id"])
    assert set(ready[-1]) == {"id", "kind", "rev", "age_s"} and ready[-1]["kind"] == "message"
    assert TEXT not in json.dumps(pending(key)) and NAME not in json.dumps(pending(key))


def test_an_accepted_call_wakes_the_long_poll(box):
    key = box[0]
    before = pending(key)["rev"]
    assert post(key, call())[0] == 202
    assert pending(key)["rev"] > before
    mid = pending(key)["rev"]
    assert post(key, call())[0] == 409 and pending(key)["rev"] == mid   # un refus ne réveille rien


@pytest.mark.parametrize("changes,reason", [({"text": "voir http://exemple.be"}, "lien"), ({"text": "code 123456"}, "code"),
                                            ({"text": "dis Jarvis"}, "eveil"), ({"priority": 9}, "invalide"),
                                            ({"age_s": 1800}, "expire")])
def test_refusals_carry_a_closed_reason(box, changes, reason):
    key = box[0]
    status, body = post(key, call(**changes))
    assert status == (410 if reason == "expire" else 400) and body == {"error": "refus", "reason": reason}
    assert box[3].count() == 0


def test_a_body_that_is_not_an_object_is_a_400(box):
    assert request("/api/pc/call", box[0], [1, 2])[0] == 400


def test_duplicate_id_is_409_and_the_fourth_queued_call_is_429(box):
    key = box[0]
    assert post(key, call())[0] == 202
    assert post(key, call())[0] == 409
    assert [post(key, call(id="x%d" % n))[0] for n in range(3)] == [202, 202, 429]


def test_copilot_off_refuses_and_retains_nothing(box):
    key, _, _, pcs, _, _, _ = box
    set_config(copilot="off")
    assert post(key, call())[0] == 403 and pcs.count() == 0
    assert pending(key)["ready"] == []


def test_outside_the_hours_is_a_403(box):
    key, _, _, _, _, clock, _ = box
    clock.now = T0 - 3 * 3600
    assert post(key, call()) == (403, {"error": "refus", "reason": "plage"})


def test_turning_a_setting_off_empties_the_queue_and_unpublishes(box):
    key, _, _, pcs, _, _, _ = box
    post(key, call())
    assert request("/api/config", key, {"pc_call": "off"})[0] == 200
    assert pcs.count() == 0
    set_config(pc_call="on")
    assert pending(key)["ready"] == []


# ---------------------------------------------------------------- hello

def test_hello_proves_the_key_without_revealing_it(box):
    key = box[0]
    import hashlib
    import hmac
    status, body = post(key, {"n": "nombre-12345678"}, "/api/pc/hello")
    assert status == 200 and body == {"proof": hmac.new(key.encode(), b"nombre-12345678", hashlib.sha256).hexdigest()}
    assert key not in json.dumps(body)
    assert post(key, {"n": "court"}, "/api/pc/hello")[0] == 400
    assert post(key, {}, "/api/pc/hello")[0] == 400


# ---------------------------------------------------------------- livraison (d, b)

def rank_of(key):
    return pending(key)["ready"][-1]["id"]


def test_delivery_says_the_message_once_and_never_opens_the_mic(box):
    key, agent, _, pcs, _, _, events = box
    set_config(follow_up_mode="always")   # écoute de suite après chaque réponse : le PC n'en ouvre jamais
    agent.desk.lock.update(False)
    post(key, call())
    status, body = post(key, deliver_body(rank_of(key)), "/api/copilot/deliver")
    assert (status, body) == (202, {"ok": True})
    assert replies(events) == [{"text": SAID, "expects_answer": False, "pc_call": True}]
    assert events[-1][0] == "idle" and pending(key)["ready"] == []
    assert post(key, deliver_body("b900000001"), "/api/copilot/deliver")[0] == 404


def test_the_pc_rank_never_reaches_the_briefings(box, monkeypatch):
    key, _, cop, pcs, _, _, _ = box
    monkeypatch.setattr(cop, "take_for_delivery", lambda i: pytest.fail("un rang du PC ne passe pas par les dossiers"))
    assert post(key, deliver_body("b900000001"), "/api/copilot/deliver")[0] == 404   # rien en file
    set_config(pc_call="off")
    post(key, call())
    assert post(key, deliver_body("b900000001"), "/api/copilot/deliver")[0] == 404   # route éteinte


def test_a_real_briefing_id_still_goes_to_the_briefings(box, monkeypatch):
    key = box[0]
    seen = []
    monkeypatch.setattr(server.ClovisHandler, "_deliver_briefing", lambda self, i, locked, via, check=None: seen.append((i, locked, via)) or (404, {}))
    post(key, deliver_body("b12", locked=True), "/api/copilot/deliver")
    assert seen == [("b12", True, "wake")]


def test_busy_agent_gives_409_and_the_call_stays_ready(box):
    key, agent, _, pcs, _, _, events = box
    post(key, call())
    agent._busy.acquire()
    try:
        assert post(key, deliver_body(rank_of(key)), "/api/copilot/deliver")[0] == 409
    finally:
        agent._busy.release()
    assert replies(events) == [] and pcs.count() == 1


def test_an_expired_call_cannot_be_delivered(box):
    key, _, _, pcs, _, clock, events = box
    post(key, call())
    rank = rank_of(key)
    clock.now = T0 + 1801
    assert post(key, deliver_body(rank), "/api/copilot/deliver")[0] == 404 and replies(events) == []


# ---------------------------------------------------------------- verrou inconnu = verrouillé (a)

def test_locked_by_the_app_gives_the_fixed_phrase_without_name_or_text_and_keeps_the_call(box):
    key, agent, _, pcs, _, _, events = box
    agent.desk.lock.update(False)
    post(key, call())
    status, _ = post(key, deliver_body(rank_of(key), locked=True), "/api/copilot/deliver")
    assert status == 202
    assert replies(events) == [{"text": FIXED_LOCKED, "expects_answer": False, "pc_call": True}]
    assert NAME not in FIXED_LOCKED and pcs.count() == 1
    assert post(key, deliver_body(rank_of(key), locked=False), "/api/copilot/deliver")[0] == 202
    assert replies(events)[-1]["text"] == SAID and pcs.count() == 0


@pytest.mark.parametrize("state", [None, True])
def test_spoken_parle_with_an_unknown_or_true_lock_gives_the_fixed_phrase_everywhere(box, state):
    key, agent, _, pcs, store, clock, events = box
    if state is not None:
        agent.desk.lock.update(state)
    entry, _ = store.add(T0 + 5, "appeler le garage")
    clock.now = T0 + 6
    assert say(key, "parle")[0] == 202   # rappel d'abord ; il se lit quel que soit le verrou (comme en 1.39)
    assert "appeler le garage" in replies(events)[-1]["text"] and "Déverrouillez" not in replies(events)[-1]["text"]
    assert store.get(entry["id"])["state"] == "dit"
    post(key, call())
    assert say(key, "parle")[0] == 202
    assert replies(events)[-1]["text"] == FIXED_LOCKED and pcs.count() == 1
    assert TEXT not in json.dumps(events)


def test_spoken_parle_with_a_known_unlocked_phone_says_the_texts(box):
    key, agent, _, pcs, store, clock, events = box
    agent.desk.lock.update(False)
    entry, _ = store.add(T0 + 300, "appeler le garage")
    clock.now = T0 + 301
    say(key, "parle")
    assert replies(events)[-1]["text"] == "Monsieur, votre rappel de 10 h 05 : appeler le garage"
    post(key, call())
    say(key, "parle")
    assert replies(events)[-1] == {"text": SAID, "expects_answer": False, "pc_call": True} and pcs.count() == 0


@pytest.mark.parametrize("state,expected", [(None, True), (True, True), (False, False)])
def test_spoken_briefing_delivery_treats_an_unknown_lock_as_locked(box, monkeypatch, state, expected):
    key, agent, cop, *_ = box
    seen = []
    monkeypatch.setattr(cop, "pending", lambda since, wait: {"enabled": True, "ready": [{"id": "b3", "kind": "message"}]})
    monkeypatch.setattr(server.ClovisHandler, "_deliver_briefing",
                        lambda self, i, locked, via, check=None: seen.append((i, locked, via)) or (202, {}))
    if state is not None:
        agent.desk.lock.update(state)
    say(key, "parle")
    assert seen == [("b3", expected, "voix")]


def test_only_a_known_false_is_unlocked():
    from clovis.outbox import DeviceLock
    lock = DeviceLock()
    assert lock.assumed_locked is True
    lock.update(True)
    assert lock.assumed_locked is True
    lock.update(False)
    assert lock.assumed_locked is False


# ---------------------------------------------------------------- « oui » nu après un message du PC (b)

def said_once(box):
    key, agent, _, pcs, _, clock, events = box
    agent.desk.lock.update(False)
    post(key, call())
    post(key, deliver_body(rank_of(key)), "/api/copilot/deliver")
    return key, agent, clock, events


@pytest.mark.parametrize("word", ["oui", "non", "ok", "Oui !", "d'accord"])
def test_a_bare_yes_or_no_within_60_seconds_is_sent_back_to_the_pc(box, word):
    key, agent, clock, events = said_once(box)
    clock.now += 30
    status, raw = say(key, word)
    assert status == 202 and json.loads(raw) == {"ok": True, "delivered": False, "pc_guard": True}
    assert replies(events)[-1] == {"text": "Répondez sur le PC.", "expects_answer": False, "pc_call": True}
    assert agent.awaiting_confirmation is False and [k for k, _ in events].count("confirm") == 0


def test_the_guard_ends_at_60_seconds_and_does_not_touch_real_requests(box, monkeypatch):
    key, agent, clock, events = said_once(box)
    submitted = []
    monkeypatch.setattr(agent, "submit", lambda text, ids=(), source="page": submitted.append(text))
    say(key, "oui mais lundi plutôt")
    clock.now += 60
    say(key, "oui")
    assert submitted == ["oui mais lundi plutôt", "oui"]
    assert "Répondez sur le PC." not in json.dumps(events)


def test_a_card_in_waiting_keeps_its_yes(box, monkeypatch):
    key, agent, clock, events = said_once(box)
    monkeypatch.setattr(agent, "answer_pending", lambda verdict: True)
    clock.now += 5
    status, raw = say(key, "oui")
    assert json.loads(raw) == {"ok": True, "confirmation": True}
    assert "Répondez sur le PC." not in json.dumps(events)


def test_once_clovis_spoke_again_a_yes_answers_clovis(box, monkeypatch):
    key, agent, clock, events = said_once(box)
    from clovis import fragment_guard
    clock.now += 10
    fragment_guard.note_said(agent, True)   # Clovis a posé une autre question depuis
    submitted = []
    monkeypatch.setattr(agent, "submit", lambda text, ids=(), source="page": submitted.append(text))
    clock.now += 5
    say(key, "oui")
    assert submitted == ["oui"]


# ---------------------------------------------------------------- relecture 1.41 : défauts corrigés

@pytest.mark.parametrize("state", [None, True])
def test_a_locked_phone_still_reads_the_reminder_then_the_briefing_follows(box, monkeypatch, state):
    key, agent, cop, _, store, clock, events = box
    if state is not None:
        agent.desk.lock.update(state)
    store.add(T0 + 5, "appeler le garage")
    clock.now = T0 + 6
    seen = []
    monkeypatch.setattr(cop, "pending", lambda since, wait: {"enabled": True, "ready": [{"id": "b3", "kind": "message"}]})
    monkeypatch.setattr(server.ClovisHandler, "_deliver_briefing",
                        lambda self, i, locked, via, check=None: seen.append((i, locked)) or (202, {}))
    say(key, "parle")
    assert "appeler le garage" in replies(events)[-1]["text"] and seen == []
    say(key, "parle")
    assert seen == [("b3", True)]   # le rappel est dit : le dossier n'est plus bloqué derrière lui


def test_the_copilot_false_never_overwrites_the_servers_locked_state(box):
    key, agent, _, pcs, _, _, events = box
    agent.desk.lock.update(True)
    post(key, call())
    assert post(key, deliver_body(rank_of(key), locked=False), "/api/copilot/deliver")[0] == 202
    assert agent.desk.lock.assumed_locked is True
    assert replies(events)[-1]["text"] == FIXED_LOCKED and pcs.count() == 1   # OU : le serveur croit aussi son état


def test_a_copilot_delivery_of_a_reminder_does_not_change_the_lock_state(box):
    key, agent, _, _, store, clock, _ = box
    agent.desk.lock.update(True)
    entry, _ = store.add(T0 + 5, "appeler le garage")
    clock.now = T0 + 6
    assert request("/api/copilot/deliver", key, deliver_body(entry["id"], locked=False))[0] == 202
    assert agent.desk.lock.assumed_locked is True


def test_a_new_briefing_after_the_pc_message_gets_its_yes(box, monkeypatch):
    key, agent, clock, events = said_once(box)
    cop = box[2]
    delivered = []
    monkeypatch.setattr(cop, "pending", lambda since, wait: {"enabled": True, "ready": [{"id": "b3", "kind": "message",
                                                                                            "age_s": 5}]})
    monkeypatch.setattr(server.ClovisHandler, "_deliver_briefing",
                        lambda self, i, locked, via, check=None: delivered.append(i) or (202, {}))
    submitted = []
    monkeypatch.setattr(agent, "submit", lambda text, ids=(), source="page": submitted.append(text))
    clock.now += 50   # la question du copilote tombe dans les 60 s qui suivent le message du PC
    for words in ("oui vas-y", "vas-y"):
        status, raw = say(key, words)
        assert status == 202 and "pc_guard" not in json.loads(raw)
    assert delivered == ["b3", "b3"] and "Répondez sur le PC." not in json.dumps(events)


def test_a_bare_answer_with_a_dossier_ready_is_not_swallowed_either(box, monkeypatch):
    key, agent, clock, events = said_once(box)
    monkeypatch.setattr(box[2], "pending", lambda since, wait: {"enabled": True, "ready": [{"id": "b3", "kind": "message",
                                                                                              "age_s": 5}]})
    monkeypatch.setattr(agent, "submit", lambda text, ids=(), source="page": None)
    clock.now += 20
    assert "pc_guard" not in json.loads(say(key, "oui")[1])


@pytest.mark.parametrize("request_text", ["arrête la musique", "non appelle Paul", "non rappelle-moi demain",
                                          "stop la lecture", "annule mon rendez-vous"])
def test_a_real_request_starting_with_a_refusal_word_is_never_swallowed(box, monkeypatch, request_text):
    key, agent, clock, events = said_once(box)
    submitted = []
    monkeypatch.setattr(agent, "submit", lambda text, ids=(), source="page": submitted.append(text))
    clock.now += 10
    status, raw = say(key, request_text)
    assert status == 202 and "pc_guard" not in json.loads(raw)
    assert submitted == [request_text] and "Répondez sur le PC." not in json.dumps(events)


def test_a_bare_no_thanks_is_still_sent_back_to_the_pc(box):
    key, _, clock, events = said_once(box)
    clock.now += 10
    assert json.loads(say(key, "non merci")[1])["pc_guard"] is True
