"""1.48 L5 : actions d'office après un appel (agenda, minuteur, note) : drapeau `auto`, `decide` d'office, annulation 60 s."""
import json
import logging

import pytest

from jarvis import listen, listen_notes, llm, server
from tests import notif_harness as nh

QUOTE = "il faut que j'appelle le plombier demain matin"
BODY = "Salut. " + QUOTE + " pour la fuite. " + " ".join("mot%d" % i for i in range(40)) + "."
FUTURE = "2026-12-02"


class Clock:
    def __init__(self):
        self.t = 1000.0

    def __call__(self):
        return self.t


class Agenda:
    def __init__(self, connected=True):
        self.on, self.created, self.deleted = connected, [], []

    def connected(self):
        return self.on

    def create(self, title, start, minutes):
        self.created.append((title, start, minutes))
        return {"id": "ev%d" % len(self.created)}

    def delete(self, event_id):
        self.deleted.append(event_id)
        return True


def prop(**over):
    return {**{"kind": "note", "title": "Plombier", "items": [], "time": None, "body": "", "why": "Vous l'avez dit.",
               "quote": QUOTE}, **over}


def agenda_prop(**over):
    return prop(kind="agenda", title="Dentiste", time={"date": FUTURE, "at": "14:30"}, minutes=45, **over)


@pytest.fixture
def env(monkeypatch, tmp_path):
    clock, jobs, agenda, events = Clock(), [], Agenda(), []
    config = {"mute_listen": "on", "keys": {"mistral": "cle"}, "llm_model": "deepseek-flash"}
    state = {"reply": json.dumps({"summary": "On a parlé.", "proposals": [prop()]})}
    monkeypatch.setattr(llm, "chat_json_config", lambda cfg, messages, max_tokens=600: state["reply"])
    desk = listen.ListenDesk(lambda: config, listen_notes.ListenNotes(tmp_path / "n.json", clock=lambda: 5e8),
                             clock=clock, run=lambda fn: fn(), wall=lambda: 1.7e9 + clock.t, agenda=agenda,
                             undo_job=jobs.append, emit=lambda kind, data: events.append((kind, data)))
    return desk, config, clock, state, agenda, jobs, events


def propose(env, *proposals, source="appel_mixte", hearing="both", extra=()):
    desk, _, clock, state, *_ = env
    state["reply"] = json.dumps({"summary": "On a parlé.", "proposals": list(proposals)})
    session = desk.start()[1]["session"]
    assert desk.text({"session": session, "seq": 1, "source": source, "t_ms": 0, "text": BODY, "hearing": hearing})[0] == 200
    for number, (other, other_hearing) in enumerate(extra, 2):
        desk.text({"session": session, "seq": number, "source": other, "t_ms": 1000, "text": "ok d'accord merci",
                   "hearing": other_hearing})
    clock.t += 120
    assert desk.stop({"session": session})[0] == 202
    return session, desk.result({"session": session}, 0)[1]


# ------------------------------------------------------------------ le drapeau `auto`

def test_every_proposal_carries_auto_and_only_safe_kinds_with_both_voices_are_auto(env):
    mail = prop(kind="mail", title="Sujet", body="Bonjour", why="ok")
    rappel = prop(kind="rappel", title="Livraison", time={"in_minutes": 10})
    session, result = propose(env, prop(), agenda_prop(), mail)
    assert [p["kind"] for p in result["proposals"]] == ["note", "agenda", "mail"]
    assert [p["auto"] for p in result["proposals"]] == [True, True, False]
    session, result = propose(env, rappel)
    assert [(p["kind"], p["auto"]) for p in result["proposals"]] == [("rappel", True)]


def test_an_agenda_is_auto_only_with_a_connected_google_account(env):
    env[4].on = False
    _, result = propose(env, agenda_prop())
    assert result["proposals"][0]["auto"] is False


def test_a_call_with_only_your_voice_or_a_room_conversation_is_never_auto(env):
    _, result = propose(env, prop(), source="appel_vous", hearing="self_only")
    assert result["proposals"][0]["auto"] is False
    _, result = propose(env, prop(), source="piece", hearing=None)
    assert result["proposals"][0]["auto"] is False
    _, result = propose(env, prop(), source="appel_mixte", hearing="both", extra=[("appel_vous", "self_likely")])
    assert result["proposals"][0]["auto"] is False      # une seule tranche `appel_vous` : plus de `hearing = both`


def test_the_setting_off_turns_every_proposal_back_into_a_card(env):
    env[1]["listen_auto_actions"] = "off"
    _, result = propose(env, prop())
    assert result["proposals"][0]["auto"] is False


# ------------------------------------------------------------------ decide d'office

def test_deciding_auto_a_non_auto_proposal_is_refused_without_side_effect(env):
    session, result = propose(env, prop(kind="mail", title="Sujet", body="Bonjour", why="ok"))
    assert env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True}) == (409, {"error": "pas_d_office"})
    assert env[0].decide({"session": session, "index": 0, "accepted": True})[0] == 200    # la carte reste possible


def test_an_auto_note_is_written_and_answers_with_the_undo_deadline(env, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.listen")
    session, _ = propose(env, prop())
    status, body = env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})
    assert status == 200 and body["done"] is True and body["id"]
    assert body["undo_until_ms"] == int((1.7e9 + env[2].t + 60) * 1000)
    assert len(env[0].notes()[1]["notes"]) == 1
    assert "écoute : action d'office n° 1, type note" in caplog.text and "Plombier" not in caplog.text


def test_a_bad_auto_flag_is_a_bad_decision(env):
    session, _ = propose(env, prop())
    assert env[0].decide({"session": session, "index": 0, "accepted": True, "auto": "oui"})[0] == 400


def test_an_auto_delay_starts_the_timer_and_an_auto_agenda_creates_the_event(env):
    session, result = propose(env, prop(kind="rappel", title="Livraison", time={"in_minutes": 10}), agenda_prop())
    status, timer = env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})
    assert status == 200 and timer["action"]["type"] == "timer" and timer["action"]["seconds"] == 600 - 120   # 120 s déjà écoulées
    status, event = env[0].decide({"session": session, "index": 1, "accepted": True, "auto": True})
    assert (status, event["done"], event["id"]) == (200, True, "ev1")
    assert env[4].created == [("Dentiste", FUTURE + "T14:30", 45)]


def test_without_google_an_accepted_agenda_is_a_card_action_for_the_phone_calendar(env):
    env[4].on = False
    session, _ = propose(env, agenda_prop())
    status, body = env[0].decide({"session": session, "index": 0, "accepted": True})
    action = body["action"]
    assert status == 200 and action["type"] == "calendar" and action["title"] == "Dentiste"
    assert action["end_ms"] - action["begin_ms"] == 45 * 60 * 1000
    assert env[4].created == []


def test_an_agenda_in_the_past_creates_nothing(env):
    session, _ = propose(env, prop(kind="agenda", title="Passé", time={"date": "2023-01-02", "at": "10:00"}, minutes=30))
    status, body = env[0].decide({"session": session, "index": 0, "accepted": True})
    assert (status, body) == (200, {"done": True, "notice": listen.NOTICE_PAST}) and env[4].created == []


def test_an_agenda_failure_is_a_502_and_can_be_retried(env):
    def broken(title, start, minutes):
        raise RuntimeError("réseau")

    env[4].create = broken
    session, _ = propose(env, agenda_prop())
    assert env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True}) == (502, {"error": "google"})
    env[4].create = lambda title, start, minutes: {"id": "evX"}
    assert env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})[1]["id"] == "evX"


# ------------------------------------------------------------------ annulation

def decided(env, *proposals):
    session, _ = propose(env, *proposals)
    for index in range(len(proposals)):
        assert env[0].decide({"session": session, "index": index, "accepted": True, "auto": True})[0] == 200
    return session


def test_undo_removes_the_note_once_and_then_says_already(env, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.listen")
    session = decided(env, prop())
    assert env[0].undo({"session": session, "index": 0}) == (200, {"done": True})
    assert env[0].notes()[1]["notes"] == []
    assert env[0].undo({"session": session, "index": 0}) == (409, {"error": "deja"})
    assert "écoute : annulation n° 1, type note (bouton)" in caplog.text


def test_undo_after_60_seconds_is_too_late_and_unknown_things_are_404(env):
    session = decided(env, prop())
    env[2].t += 61
    assert env[0].undo({"session": session, "index": 0}) == (410, {"error": "trop_tard"})
    assert len(env[0].notes()[1]["notes"]) == 1
    assert env[0].undo({"session": "inconnue", "index": 0}) == (404, {"error": "inconnue"})
    assert env[0].undo({"session": session, "index": 5}) == (404, {"error": "inconnue"})
    assert env[0].undo({"session": session, "index": "0"})[0] == 400
    assert env[0].undo({"index": 0})[0] == 400


def test_undo_of_a_timer_asks_the_phone_through_the_outbox_and_of_an_alarm_too(env):
    session = decided(env, prop(kind="rappel", title="Livraison", time={"in_minutes": 10}),
                      prop(kind="rappel", title="Réveil", time={"at": "07:30"}))
    assert env[0].undo({"session": session, "index": 0})[0] == 200
    assert env[0].undo({"session": session, "index": 1})[0] == 200
    assert env[5] == ["timer", "alarm"]


def test_undo_of_an_agenda_deletes_the_event(env):
    session = decided(env, agenda_prop())
    assert env[0].undo({"session": session, "index": 0}) == (200, {"done": True}) and env[4].deleted == ["ev1"]


def test_a_manual_acceptance_has_nothing_to_undo(env):
    session, _ = propose(env, prop())
    env[0].decide({"session": session, "index": 0, "accepted": True})
    assert env[0].undo({"session": session, "index": 0}) == (404, {"error": "inconnue"})
    assert env[0].undo_latest() is None


def test_undo_latest_undoes_every_live_action_of_the_latest_session(env):
    session, _ = propose(env, prop(), prop(title="Autre"), agenda_prop())
    for index in range(3):
        env[0].decide({"session": session, "index": index, "accepted": True, "auto": True})
        env[2].t += 5
    assert env[0].undo_latest("voix") == (200, {"done": True, "count": 3, "failed": 0})
    assert env[0].notes()[1]["notes"] == [] and env[4].deleted == ["ev1"]
    assert env[0].undo({"session": session, "index": 1})[0] == 409
    assert env[0].undo_latest() is None


def test_undo_session_skips_an_entry_already_undone_by_button(env):
    session, _ = propose(env, prop(), prop(title="Autre"))
    for index in range(2):
        env[0].decide({"session": session, "index": index, "accepted": True, "auto": True})
    assert env[0].undo({"session": session, "index": 0})[0] == 200
    assert env[0].undo_session(session, "bouton") == (200, {"done": True, "count": 1, "failed": 0})
    assert env[0].notes()[1]["notes"] == []


def test_undo_session_keeps_an_entry_older_than_60_seconds(env):
    session, _ = propose(env, prop(), prop(title="Autre"))
    env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})
    env[2].t += 40
    env[0].decide({"session": session, "index": 1, "accepted": True, "auto": True})
    env[2].t += 30                                                    # la première a 70 s, la seconde 30 s
    assert env[0].undo_session(session, "voix") == (200, {"done": True, "count": 1, "failed": 0})
    assert len(env[0].notes()[1]["notes"]) == 1
    assert env[0].undo_session(session, "voix") == (404, {"error": "inconnue"})


def test_undo_latest_leaves_an_older_session_alone(env):
    old, _ = propose(env, prop(title="Ancienne"))
    env[0].decide({"session": old, "index": 0, "accepted": True, "auto": True})
    env[2].t += 10
    new, _ = propose(env, prop(title="Nouvelle"))
    env[0].decide({"session": new, "index": 0, "accepted": True, "auto": True})
    assert env[0].undo_latest("voix") == (200, {"done": True, "count": 1, "failed": 0})
    assert [n["title"] for n in env[0].notes()[1]["notes"]] == ["Ancienne"]


def _broken(event_id):
    raise RuntimeError("google")


def test_undo_session_goes_on_when_the_agenda_fails(env):
    session, _ = propose(env, prop(), agenda_prop(), prop(title="Autre"))
    for index in range(3):
        env[0].decide({"session": session, "index": index, "accepted": True, "auto": True})
    env[4].delete = _broken
    assert env[0].undo_session(session, "voix") == (200, {"done": True, "count": 2, "failed": 1})
    assert env[0].notes()[1]["notes"] == []


def test_undo_session_with_only_failures_answers_the_first_error(env):
    session, _ = propose(env, agenda_prop())
    env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})
    env[4].delete = _broken
    assert env[0].undo_session(session, "voix") == (502, {"error": "google"})
    env[4].delete = lambda event_id: True                             # l'utilisateur peut réessayer
    assert env[0].undo_session(session, "voix")[0] == 200


def test_undo_session_rejects_a_bad_key(env):
    assert env[0].undo_session(None, "bouton")[0] == 400
    assert env[0].undo_session("inconnue", "bouton") == (404, {"error": "inconnue"})


def test_undo_logs_numbers_and_types_never_a_title(env, caplog):
    caplog.set_level(logging.INFO, logger="jarvis.listen")
    session, _ = propose(env, prop(title="Plombier secret"), prop(title="Autre secret"))
    for index in range(2):
        env[0].decide({"session": session, "index": index, "accepted": True, "auto": True})
    env[0].undo_session(session, "bouton")
    assert "écoute : annulation de 2 actions (0 en échec) (bouton)" in caplog.text
    assert "secret" not in caplog.text and "Plombier" not in caplog.text


# ------------------------------------------------------------------ lignes dans le fil (A1, A2)

def own_texts(env):
    return [data["text"] for kind, data in env[6] if kind == "reply" and data.get("own") is True]


def test_the_server_writes_a_line_only_for_the_actions_it_ran_itself_note_list_and_created_event(env):
    session, _ = propose(env, prop(title="Plombier"), agenda_prop(), prop(kind="liste", title="Courses", items=["pain"]))
    for index in range(3):
        env[0].decide({"session": session, "index": index, "accepted": True, "auto": True})
    assert own_texts(env) == ["Note rangée : Plombier", "Rendez-vous ajouté à l'agenda : Dentiste",
                              "Note rangée : Courses"]
    sent = [(kind, data) for kind, data in env[6] if kind == "reply"][0]
    assert sent == ("reply", {"text": "Note rangée : Plombier", "expects_answer": False, "quiet": True, "own": True})


def test_no_server_line_for_a_timer_or_an_alarm_the_app_launches_them_and_says_so_itself(env):
    session, _ = propose(env, prop(kind="rappel", title="Livraison", time={"in_minutes": 10}))
    reply = env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})[1]
    assert reply["action"]["type"] == "timer"
    session, _ = propose(env, prop(kind="rappel", title="Réveil", time={"at": "07:30"}))
    reply = env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})[1]
    assert reply["action"]["type"] == "alarm"
    assert own_texts(env) == []


def test_no_line_for_an_agenda_decision_that_created_nothing(env):
    session, _ = propose(env, agenda_prop())
    env[4].on = False                  # Google coupé entre le résultat et la décision : fiche `calendar`, rien n'est créé
    reply = env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})[1]
    assert reply["action"]["type"] == "calendar" and "id" not in reply
    assert own_texts(env) == []


def test_an_own_line_is_one_line_cut_at_120_characters(env):
    env[0]._own_auto_line({"kind": "note", "title": "Un titre\navec saut " + "x" * 300}, {"done": True})
    [line] = own_texts(env)
    title = line[len("Note rangée : "):]
    assert "\n" not in line and len(title) == 120 and title.startswith("Un titre avec saut ")
    assert len(line) <= 200


def test_no_own_line_for_a_manual_refused_or_failed_decision(env):
    session, _ = propose(env, prop(), prop(title="B"), agenda_prop())
    env[0].decide({"session": session, "index": 0, "accepted": True})
    env[0].decide({"session": session, "index": 1, "accepted": False, "auto": True})
    env[4].create = _broken_create
    assert env[0].decide({"session": session, "index": 2, "accepted": True, "auto": True})[0] == 502
    assert own_texts(env) == []


def _broken_create(title, start, minutes):
    raise RuntimeError("x")


def test_no_own_line_when_nothing_was_done_because_it_is_late(env):
    session, _ = propose(env, prop(kind="agenda", title="Passé", time={"date": "2020-01-01", "at": "10:00"}, minutes=30))
    assert "notice" in env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})[1]
    assert own_texts(env) == []


def test_the_auto_line_never_reaches_the_journal(env, caplog):
    caplog.set_level(logging.DEBUG)
    session, _ = propose(env, prop(title="Plombier secret"))
    env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})
    assert "secret" not in caplog.text


def test_undo_by_button_writes_exactly_one_own_line_and_by_voice_none(env):
    session, _ = propose(env, prop(), prop(title="B"), prop(title="C"))
    for index in range(3):
        env[0].decide({"session": session, "index": index, "accepted": True, "auto": True})
    before = len(own_texts(env))
    assert env[0].undo({"session": session, "index": 0})[0] == 200
    assert own_texts(env)[before:] == ["Annulé."]
    assert env[0].undo_session(session, "bouton")[0] == 200
    assert own_texts(env)[before:] == ["Annulé.", "Tout est annulé."]
    session2, _ = propose(env, prop(title="D"))
    env[0].decide({"session": session2, "index": 0, "accepted": True, "auto": True})
    before = len(own_texts(env))
    assert env[0].undo_latest("voix")[0] == 200
    assert len(own_texts(env)) == before


def test_undo_latest_ignores_an_action_older_than_60_seconds(env):
    session, _ = propose(env, prop())
    env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})
    env[2].t += 61
    assert env[0].undo_latest() is None and len(env[0].notes()[1]["notes"]) == 1


# ------------------------------------------------------------------ routes et voix

@pytest.fixture
def h(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path, {"mute_listen": "on", "keys": {"mistral": "cle"}})
    clock = Clock()
    monkeypatch.setattr(server.JarvisHandler, "listen_desk", listen.ListenDesk(
        server.load_config, listen_notes.ListenNotes(tmp_path / "ln.json", clock=lambda: 5e8), emit=harness.bus.emit,
        clock=clock, run=lambda fn: fn(), wall=lambda: 1.7e9 + clock.t, sweep_s=0,
        undo_job=harness.agent.desk.outbox.add_listen_undo))
    harness.clock = clock
    yield harness
    harness.close()


def route_session(h, monkeypatch, *proposals):
    monkeypatch.setattr(llm, "chat_json_config",
                        lambda cfg, messages, max_tokens=600: json.dumps({"summary": "R.", "proposals": list(proposals)}))
    session = h.call("/api/listen/start", {})[1]["session"]
    assert h.call("/api/listen/text", {"session": session, "seq": 1, "source": "appel_mixte", "t_ms": 0, "text": BODY,
                                       "hearing": "both"})[0] == 200
    h.clock.t += 120
    assert h.call("/api/listen/stop", {"session": session})[0] == 202
    status, body = h.call("/api/listen/result?session=%s&wait=0" % session)
    assert status == 200
    return session, body


def test_the_undo_route_and_the_chat_word_annule_undo_the_latest_auto_action(h, monkeypatch):
    desk, result = route_session(h, monkeypatch, prop(), prop(title="Seconde"))
    assert [p["auto"] for p in result["proposals"]] == [True, True]
    for index in (0, 1):
        status, body = h.call("/api/listen/decide", {"session": desk, "index": index, "accepted": True, "auto": True})
        assert status == 200 and "undo_until_ms" in body
    assert h.call("/api/listen/undo", {"session": desk, "index": 0}) == (200, {"done": True})
    assert h.call("/api/listen/undo", {"session": desk, "index": 0}) == (409, {"error": "deja"})
    submitted = []
    monkeypatch.setattr(h.agent, "submit", lambda *a, **k: submitted.append(a))
    assert h.call("/api/chat", {"text": "annule ça"}) == (202, {"ok": True, "undone": True})
    assert submitted == [] and len(h.call("/api/listen/notes")[1]["notes"]) == 0
    assert h.call("/api/chat", {"text": "annule"}) == (202, {"ok": True})        # rien à annuler : la demande suit son chemin
    assert len(submitted) == 1
    texts = [(e["type"], e["data"].get("text")) for e in h.bus.since(0, 0)]
    assert ("reply", "Annulé.") in texts


def test_annule_while_the_agent_is_busy_is_left_to_the_stop_order(h, monkeypatch):
    desk, _ = route_session(h, monkeypatch, prop())
    h.call("/api/listen/decide", {"session": desk, "index": 0, "accepted": True, "auto": True})
    monkeypatch.setattr(type(h.agent), "busy", property(lambda self: True))
    stopped = []
    monkeypatch.setattr(h.agent, "submit", lambda *a, **k: stopped.append(a))
    assert h.call("/api/chat", {"text": "annule"}) == (202, {"ok": True, "stopped": True})
    assert len(h.call("/api/listen/notes")[1]["notes"]) == 1       # rien n'a été défait par la voix


def decide_all(h, session, count):
    for index in range(count):
        assert h.call("/api/listen/decide", {"session": session, "index": index, "accepted": True, "auto": True})[0] == 200


def replies(h, text):
    return [e for e in h.bus.since(0, 0) if e["type"] == "reply" and e["data"].get("text") == text]


def test_the_undo_route_with_all_undoes_the_whole_session_and_writes_one_line(h, monkeypatch):
    session, _ = route_session(h, monkeypatch, prop(), prop(title="B"), prop(title="C"))
    decide_all(h, session, 3)
    assert h.call("/api/listen/undo", {"session": session, "index": 0}) == (200, {"done": True})   # sans all : par index
    assert len(h.call("/api/listen/notes")[1]["notes"]) == 2
    assert h.call("/api/listen/undo", {"session": session, "all": True}) == (200, {"done": True, "count": 2, "failed": 0})
    assert h.call("/api/listen/notes")[1]["notes"] == []
    assert len(replies(h, "Tout est annulé.")) == 1 and len(replies(h, "Annulé.")) == 1
    assert h.call("/api/listen/undo", {"session": session, "all": True})[0] == 404
    assert h.call("/api/listen/undo", {"all": True})[0] == 400


def test_annule_in_the_chat_after_three_actions_undoes_all_and_says_once(h, monkeypatch):
    session, _ = route_session(h, monkeypatch, prop(), prop(title="B"), prop(title="C"))
    decide_all(h, session, 3)
    submitted = []
    monkeypatch.setattr(h.agent, "submit", lambda *a, **k: submitted.append(a))
    assert h.call("/api/chat", {"text": "annule"}) == (202, {"ok": True, "undone": True})
    assert h.call("/api/listen/notes")[1]["notes"] == [] and submitted == []
    assert len(replies(h, "Annulé.")) == 1 and replies(h, "Annulation incomplète.") == []
    assert replies(h, "Tout est annulé.") == []                       # par la voix, aucune ligne du bureau


def test_annule_says_incomplete_when_one_undo_fails(h, monkeypatch, tmp_path):
    agenda = Agenda()
    monkeypatch.setattr(server.JarvisHandler, "listen_desk", listen.ListenDesk(
        server.load_config, listen_notes.ListenNotes(tmp_path / "ln2.json", clock=lambda: 5e8), emit=h.bus.emit,
        clock=h.clock, run=lambda fn: fn(), wall=lambda: 1.7e9 + h.clock.t, sweep_s=0, agenda=agenda,
        undo_job=h.agent.desk.outbox.add_listen_undo))
    session, _ = route_session(h, monkeypatch, prop(), agenda_prop(), prop(title="C"))
    decide_all(h, session, 3)
    agenda.delete = _broken
    monkeypatch.setattr(h.agent, "submit", lambda *a, **k: None)
    assert h.call("/api/chat", {"text": "annule"}) == (202, {"ok": True, "undone": True})
    assert h.call("/api/listen/notes")[1]["notes"] == []
    assert len(replies(h, "Annulation incomplète.")) == 1 and replies(h, "Annulé.") == []
