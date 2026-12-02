"""1.72 D1-a : chaque entrée gardée d'une écoute porte l'identifiant de sa séance ; la route filtre par séance."""
import json
import logging
from pathlib import Path

import pytest

from clovis import listen, listen_notes, listen_routes, llm
from tests.test_listen_auto import BODY, QUOTE, Clock, prop

WITNESS = "Zorblax"
SUMMARY = "On a parlé."
ITEM = "Tuyau"


@pytest.fixture
def env(monkeypatch, tmp_path):
    clock, jobs = Clock(), []
    config = {"mute_listen": "on", "keys": {"mistral": "cle"}, "llm_model": "deepseek-flash"}
    state = {"reply": ""}
    monkeypatch.setattr(llm, "chat_json_config", lambda cfg, messages, max_tokens=600: state["reply"])
    path = tmp_path / "n.json"
    notes = listen_notes.ListenNotes(path, clock=lambda: 5e8)
    desk = listen.ListenDesk(lambda: config, notes, clock=clock, run=lambda fn: fn(), wall=lambda: 1.7e9 + clock.t,
                             undo_job=jobs.append, emit=lambda kind, data: None)
    return desk, config, clock, state, path


def hear(env, *proposals, text=BODY, source="piece", hearing=None):
    """Une séance complète (arrêt compris) ; rend son identifiant."""
    desk, _, clock, state, _ = env
    state["reply"] = json.dumps({"summary": SUMMARY, "proposals": list(proposals)})
    session = desk.start()[1]["session"]
    body = {"session": session, "seq": 1, "source": source, "t_ms": 0, "text": text}
    if hearing:
        body["hearing"] = hearing
    assert desk.text(body)[0] == 200
    clock.t += 120
    assert desk.stop({"session": session})[0] == 202
    assert desk.result({"session": session}, 0)[0] == 200
    return session


def entries(env) -> list[dict]:
    return env[0].notes()[1]["notes"]


def test_accepted_note_and_list_carry_their_session(env):
    session = hear(env, prop(), prop(kind="liste", title="Courses", items=[ITEM]))
    for index in (0, 1):
        assert env[0].decide({"session": session, "index": index, "accepted": True})[0] == 200
    got = entries(env)
    assert [(n["kind"], n["session"]) for n in got] == [("note", session), ("liste", session)]


def test_kept_summary_carries_its_session(env):
    env[1]["mute_listen_keep"] = "resume_7j"
    session = hear(env, prop())
    got = entries(env)
    assert [(n["kind"], n["title"], n["session"]) for n in got] == [("resume", SUMMARY, session)]


def test_auto_note_after_a_call_carries_its_session(env):
    env[1]["listen_auto_actions"] = "safe"
    session = hear(env, prop(), source="appel_mixte", hearing="both")
    status, body = env[0].decide({"session": session, "index": 0, "accepted": True, "auto": True})
    assert status == 200 and body["done"] is True
    assert [(n["kind"], n["session"]) for n in entries(env)] == [("note", session)]


def test_filter_returns_only_that_session_and_keep(env):
    env[1]["mute_listen_keep"] = "resume_7j"
    first = hear(env, prop(title="Un"))
    second = hear(env, prop(title="Deux"))
    assert env[0].decide({"session": second, "index": 0, "accepted": True})[0] == 200
    status, answer = env[0].notes(second)
    assert status == 200 and answer["keep"] == "resume_7j"
    assert [(n["kind"], n["session"]) for n in answer["notes"]] == [("resume", second), ("note", second)]
    assert [n["session"] for n in env[0].notes(first)[1]["notes"]] == [first]
    env[1]["mute_listen_keep"] = "acceptees"
    assert env[0].notes(first)[1]["keep"] == "acceptees"
    assert env[0].notes("0123456789abcdef") == (200, {"notes": [], "keep": "acceptees"})
    assert len(env[0].notes()[1]["notes"]) == 3 and "keep" not in env[0].notes()[1]


def test_old_entries_without_session_never_match_a_filter_but_stay_listed(env):
    path = env[4]
    path.write_text(json.dumps({"notes": [{"id": "nold", "kind": "note", "title": "Ancienne", "items": [], "at": 5e8}]}),
                    encoding="utf-8")
    assert env[0].notes("0123456789abcdef")[1]["notes"] == []
    assert [n["id"] for n in env[0].notes()[1]["notes"]] == ["nold"]
    store = listen_notes.ListenNotes(path, clock=lambda: 5e8)
    assert "session" not in store.list()[0]
    store.add("note", "Neuve", [], session="not a session")
    store.add("note", "Neuve", [], session="0123456789abcdef")
    assert ["session" in n for n in store.list()] == [False, False, True]


@pytest.mark.parametrize("bad", ["../x", "", "0123456789abcde", "0123456789abcdef0", "0123456789ABCDEF",
                                 "0123456789abcdef\n"])
def test_invalid_session_filter_is_400(env, bad):
    assert env[0].notes(bad) == (400, {"error": "session invalide"})
    query = "session=" + bad
    assert listen_routes.handle(env[0], "GET", "/api/listen/notes", query) == (400, {"error": "session invalide"})


def test_c2_a_trailing_newline_is_not_a_session(env, tmp_path):
    assert not listen_notes.SESSION_RE.fullmatch("0123456789abcdef\n") and listen_notes.SESSION_RE.fullmatch("0123456789abcdef")
    store = listen_notes.ListenNotes(tmp_path / "c2.json", clock=lambda: 5e8)
    store.add("note", "t", ["a"], "0123456789abcdef\n")
    store.add_summary("r", "0123456789abcdef\n")
    store.add("note", "t", ["a"], "0123456789abcdef")
    assert ["session" in n for n in store.list()] == [False, False, True]
    assert all(n.get("session") != "0123456789abcdef\n" for n in store.list())
    assert env[0].notes("0123456789abcdef\n") == (400, {"error": "session invalide"})
    assert listen_routes.handle(env[0], "GET", "/api/listen/notes", "session=0123456789abcdef%0A") == (
        400, {"error": "session invalide"})


def test_blank_session_in_the_query_is_not_the_whole_list(env):
    hear(env, prop())
    env[0].decide({"session": list(env[0]._held)[0], "index": 0, "accepted": True})
    assert listen_routes.handle(env[0], "GET", "/api/listen/notes", "session=")[0] == 400
    assert len(listen_routes.handle(env[0], "GET", "/api/listen/notes", "")[1]["notes"]) == 1


def test_unreadable_file_is_503_not_empty(env, monkeypatch):
    desk, path = env[0], env[4]
    path.write_text("{ceci n'est pas du json", encoding="utf-8")
    assert desk.notes("0123456789abcdef") == (503, {"error": "illisible"})
    store = desk._notes
    with pytest.raises(listen_notes.Unreadable):
        store.list(strict=True)
    assert store.list() == [] and desk.notes()[0] == 200
    path.write_text(json.dumps({"notes": "pas une liste"}), encoding="utf-8")
    assert desk.notes("0123456789abcdef")[0] == 503
    path.unlink()
    assert desk.notes("0123456789abcdef") == (200, {"notes": [], "keep": "acceptees"})   # rien gardé : pas une erreur

    def boom(self, *args, **kwargs):
        raise PermissionError("refusé")
    path.write_text(json.dumps({"notes": []}), encoding="utf-8")
    monkeypatch.setattr(Path, "read_text", boom)
    assert issubclass(listen_notes.Unreadable, OSError)
    assert desk.notes("0123456789abcdef") == (503, {"error": "illisible"})
    with pytest.raises(listen_notes.Unreadable):
        store.list(strict=True)
    assert store.list() == []


def test_kept_summary_is_cut_at_200(env):
    store = env[0]._notes
    store.add_summary("x" * 300, session="0123456789abcdef")
    entry = store.list(session="0123456789abcdef")[0]
    assert entry["kind"] == "resume" and len(entry["title"]) == 200


def test_entry_keys_are_exactly_the_six(env):
    env[1]["mute_listen_keep"] = "resume_7j"
    session = hear(env, prop(), prop(kind="liste", title="Courses", items=[ITEM]))
    for index in (0, 1):
        env[0].decide({"session": session, "index": index, "accepted": True})
    got = entries(env)
    assert len(got) == 3
    assert all(set(n) == {"id", "kind", "title", "items", "at", "session"} for n in got)


def test_file_holds_no_heard_text(env):
    heard = BODY.replace(QUOTE, QUOTE + " et " + WITNESS)
    session = hear(env, prop(quote=QUOTE + " et " + WITNESS, title="Plombier"), text=heard)
    env[1]["mute_listen_keep"] = "resume_7j"
    assert env[0].decide({"session": session, "index": 0, "accepted": True})[0] == 200
    stored = env[4].read_text(encoding="utf-8")
    assert WITNESS not in stored and QUOTE not in stored and "Plombier" in stored


def test_notes_survive_a_new_desk(env, monkeypatch):
    session = hear(env, prop(kind="liste", title="Courses", items=[ITEM]))
    env[0].decide({"session": session, "index": 0, "accepted": True})
    other = listen.ListenDesk(lambda: env[1], listen_notes.ListenNotes(env[4], clock=lambda: 5e8), clock=env[2],
                              run=lambda fn: fn(), wall=lambda: 1.7e9, emit=lambda kind, data: None)
    status, answer = other.notes(session)
    assert status == 200 and [(n["kind"], n["session"], n["items"]) for n in answer["notes"]] == [("liste", session, [ITEM])]
    assert other.notes("0123456789abcdef")[1]["notes"] == []


def test_c6_two_causes_give_two_distinct_codes_and_no_path(env, caplog, monkeypatch):
    caplog.set_level(logging.DEBUG, logger="clovis.listen")
    desk, path, store = env[0], env[4], env[0]._notes

    def code():
        return [r.getMessage() for r in caplog.records if r.getMessage().startswith("écoute : notes illisibles")][-1]

    def raised(shape):
        with pytest.raises(listen_notes.Unreadable) as caught:
            store.list(strict=True)
        return caught.value.args[0]

    path.write_text("{cassé", encoding="utf-8")
    assert raised("json") == "json" and desk.notes("0123456789abcdef")[0] == 503 and code() == "écoute : notes illisibles (json)"
    path.write_text(json.dumps({"notes": "pas une liste"}), encoding="utf-8")
    assert raised("forme") == "forme" and desk.notes("0123456789abcdef")[0] == 503 and code() == "écoute : notes illisibles (forme)"
    path.write_text(json.dumps({"notes": []}), encoding="utf-8")

    def boom(self, *args, **kwargs):
        raise PermissionError(str(path))
    monkeypatch.setattr(Path, "read_text", boom)
    assert raised("disque") == "disque" and desk.notes("0123456789abcdef")[0] == 503 and code() == "écoute : notes illisibles (disque)"
    assert str(path) not in caplog.text and path.name not in caplog.text
    assert issubclass(listen_notes.Unreadable, OSError) and set(listen_notes.UNREADABLE_CODES) == {"json", "disque", "forme"}


def test_listen_journal_has_counts_only(env, caplog):
    caplog.set_level(logging.DEBUG, logger="clovis.listen")
    env[1]["mute_listen_keep"] = "resume_7j"
    session = hear(env, prop(kind="liste", title="Plombier", items=[ITEM]))
    env[0].decide({"session": session, "index": 0, "accepted": True})
    assert env[0].notes(session)[0] == 200
    env[4].write_text("{cassé", encoding="utf-8")
    assert env[0].notes(session)[0] == 503
    text = caplog.text
    assert "écoute : notes relues (séance, 2 entrées)" in text and "écoute : notes illisibles (json)" in text
    for secret in ("Plombier", SUMMARY, ITEM, session, QUOTE):
        assert secret not in text
