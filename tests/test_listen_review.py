"""Écoute muette 1.36, lot 1 : défauts de la relecture (masquage du résumé et des e-mails, réglage coupé, durée,
minuteur, résultat gardé, cohérence hearing, notes illisibles, plafonds). Modèle et horloge simulés."""
import json
import os
import sys
import threading
import time

import pytest

from jarvis import listen, listen_analysis as analysis, listen_notes, listen_routes, llm, privacy

QUOTE = "il faut que j'appelle le plombier demain matin"
WORDS = " ".join("mot%d" % i for i in range(40))
BODY = "Salut. " + QUOTE + " pour la fuite. " + WORDS + "."


class Clock:
    def __init__(self):
        self.t = 1000.0

    def __call__(self):
        return self.t


def prop(**over):
    return {**{"kind": "note", "title": "Plombier", "items": [], "time": None, "body": "",
               "why": "Vous l'avez dit.", "quote": QUOTE}, **over}


def answer(*proposals, summary="On a parlé de la fuite."):
    return json.dumps({"summary": summary, "proposals": list(proposals)})


@pytest.fixture
def env(monkeypatch, tmp_path):
    clock, calls = Clock(), []
    config = {"mute_listen": "on", "keys": {"mistral": "k"}}
    state = {"reply": answer(prop(), prop(title="Autre", quote=QUOTE))}

    def fake_chat(cfg, messages, max_tokens=600):
        calls.append(messages)
        return state["reply"]

    monkeypatch.setattr(llm, "chat_json_config", fake_chat)
    desk = listen.ListenDesk(lambda: config, listen_notes.ListenNotes(tmp_path / "n.json", clock=lambda: 5e8),
                             clock=clock, run=lambda fn: fn(), sweep_s=0.05)
    yield desk, config, clock, calls, state
    desk.close()


def begin(desk):
    status, body = desk.start()
    assert status == 200
    return body["session"]


def send(desk, session, seq, text=BODY, source="piece", hearing=None):
    body = {"session": session, "seq": seq, "source": source, "t_ms": 0, "text": text}
    if hearing:
        body["hearing"] = hearing
    return desk.text(body)


def closed_result(env, **config_over):
    desk, config, clock, *_ = env
    config.update(config_over)
    session = begin(desk)
    assert send(desk, session, 1)[0] == 200
    clock.t += 120
    desk.stop({"session": session})
    return session, desk.result({"session": session}, 0)[1]


# ---- 1. résumé masqué
def test_summary_is_redacted_and_emptied_when_sensitive():
    raw = json.dumps({"summary": "Contact jean@exemple.ch code 4821 mot de passe: abc", "proposals": []})
    verdict = analysis.validate(raw, "")
    assert verdict is not None and verdict.summary == ""


def test_summary_keeps_harmless_text_with_masks():
    raw = json.dumps({"summary": "Voir https://x.example/abc pour la fuite.", "proposals": []})
    verdict = analysis.validate(raw, "")
    assert "https" not in verdict.summary and "fuite" in verdict.summary


# ---- 2. e-mails
def test_emails_are_masked_in_heard_text():
    masked = analysis.mask_sentences("Écris à jean@exemple.ch demain.")
    assert "@" not in masked.text and privacy.MASK in masked.text and masked.masks == 1


def test_email_in_proposal_title_is_refused():
    transcript = "il faut que j'appelle le plombier demain matin"
    raw = answer(prop(title="Écrire à jean@exemple.ch"))
    assert analysis.validate(raw, transcript).proposals == ()
    assert analysis.validate(answer(prop(why="Contact jean@exemple.ch")), transcript).proposals == ()


def test_privacy_redact_is_unchanged_for_emails():
    assert "@" in privacy.redact("jean@exemple.ch")


# ---- 3. réglage coupé en cours de séance
@pytest.mark.parametrize("how", ["text", "ping"])
def test_setting_turned_off_aborts_the_session(env, how):
    desk, config, _, calls, _ = env
    session = begin(desk)
    config["mute_listen"] = "off"
    status, payload = send(desk, session, 1) if how == "text" else desk.ping({"session": session})
    assert (status, payload) == (403, {"error": "ecoute_coupee"})
    config["mute_listen"] = "on"
    assert desk.stop({"session": session})[0] == 404 and not calls
    assert begin(desk)


@pytest.mark.parametrize("source,hearing", [("appel_mixte", "both"), ("piece", None)])
def test_setting_turned_off_before_the_stop_sends_nothing_to_the_model(env, caplog, source, hearing):
    """1.46 : réglage éteint en pleine écoute, plus de tranche à envoyer : l'app clôt par un stop. Rien ne part au modèle."""
    desk, config, clock, calls, _ = env
    session = begin(desk)
    assert send(desk, session, 1, BODY, source, hearing)[0] == 200
    clock.t += 120
    config["mute_listen"] = "off"
    with caplog.at_level("DEBUG", logger="jarvis.listen"):
        assert desk.stop({"session": session})[0] == 202
    status, result = desk.result({"session": session}, 0)
    assert not calls and status == 200 and result["proposals"] == [] and result["summary"] == ""
    assert (result["code"], result["message"]) == ("echec", "Analyse en échec : rien n'a été gardé.")
    assert "écoute : analyse non lancée (écoute coupée)" in [r.getMessage() for r in caplog.records]
    config["mute_listen"] = "on"                              # rallumé : une séance neuve s'analyse comme avant
    assert closed_result(env)[1]["proposals"] and len(calls) == 1


# ---- 4. durée maximale
def run_with_pings(desk, session, clock, seconds):
    for _ in range(int(seconds // 100)):
        clock.t += 100
        assert desk.ping({"session": session})[0] == 200


def test_session_closed_after_max_duration_and_analysed(env):
    desk, config, clock, calls, _ = env
    config["mute_listen_max_min"] = 15
    session = begin(desk)
    assert send(desk, session, 1)[0] == 200
    run_with_pings(desk, session, clock, 15 * 60)             # 900 s : pas encore au-delà de la marge
    clock.t += 59
    assert desk.ping({"session": session})[0] == 200          # dans la marge de 60 s
    clock.t += 2
    assert send(desk, session, 2)[0] == 409
    status, result = desk.result({"session": session}, 0)
    assert status == 200 and result["proposals"] and len(calls) == 1


def test_ping_after_max_duration_is_409_not_a_fresh_session(env):
    desk, config, clock, *_ = env
    config["mute_listen_max_min"] = 15
    session = begin(desk)
    run_with_pings(desk, session, clock, 15 * 60)
    clock.t += 61
    assert desk.ping({"session": session})[0] == 409


# ---- 5. minuteur
def test_timer_expires_without_any_request_and_stops_itself(env):
    desk, _, clock, *_ = env
    session = begin(desk)
    assert send(desk, session, 1)[0] == 200
    clock.t += 500
    deadline = time.time() + 3
    while time.time() < deadline and desk._open is not None:
        time.sleep(0.02)
    assert desk._open is None                                 # effacée sans requête


def test_close_stops_the_timer_thread(env):
    desk, *_ = env
    begin(desk)
    timer = desk._timer
    assert timer is not None and timer.is_alive()
    desk.close()
    assert not timer.is_alive()


# ---- 6. résultat gardé
def test_result_text_is_dropped_once_every_proposal_is_decided(env):
    desk, *_ = env
    session, result = closed_result(env)
    assert len(result["proposals"]) == 2
    assert desk.decide({"session": session, "index": 0, "accepted": False})[0] == 200
    assert desk.result({"session": session}, 0)[1]["summary"] != ""
    assert desk.decide({"session": session, "index": 1, "accepted": False})[0] == 200
    status, after = desk.result({"session": session}, 0)
    assert status == 200 and after["summary"] == "" and after["proposals"] == [] and after["message"] == ""
    assert desk.decide({"session": session, "index": 1, "accepted": True})[0] == 409
    assert desk.decide({"session": session, "index": 5, "accepted": True})[0] == 400


def test_a_decision_arriving_after_the_text_was_erased_is_a_409_never_an_error(env, monkeypatch, caplog):
    """Deux décisions en même temps, dont une écriture en échec : le texte est déjà effacé quand elle est rejouée."""
    desk, *_ = env
    session, _ = closed_result(env)
    real = desk._accept

    def failing(proposal, elapsed=0, session=""):   # 1.72 : `decide` passe aussi la séance à `_accept`
        assert desk.decide({"session": session, "index": 1, "accepted": False})[0] == 200   # l'autre décision, pendant ce temps
        return 500, {"error": "ecriture"}

    monkeypatch.setattr(desk, "_accept", failing)
    assert desk.decide({"session": session, "index": 0, "accepted": True})[0] == 500
    monkeypatch.setattr(desk, "_accept", real)
    with caplog.at_level("DEBUG", logger="jarvis.listen"):
        for accepted in (True, False):
            assert desk.decide({"session": session, "index": 0, "accepted": accepted}) == (409, {"error": "deja"})
    assert not [r for r in caplog.records if "décision" in r.getMessage()]


def test_abort_discards_an_analysis_already_started(env):
    desk, config, clock, calls, _ = env
    config["mute_listen_keep"] = "resume_7j"
    queue = []
    desk._run = queue.append                                  # l'analyse attend
    session = begin(desk)
    send(desk, session, 1)
    clock.t += 120
    desk.stop({"session": session})
    assert desk.abort()[1] == {"aborted": 1}
    queue[0]()                                                # elle finit après l'annulation
    assert desk.result({"session": session}, 0)[0] == 404
    assert desk.notes()[1] == {"notes": []}


# ---- 7. cohérence hearing
@pytest.mark.parametrize("source,hearing,ok", [
    ("appel_mixte", "both", True), ("appel_mixte", "self_only", False), ("appel_mixte", "self_likely", False),
    ("appel_vous", "self_only", True), ("appel_vous", "self_likely", True), ("appel_vous", "both", False)])
def test_hearing_must_match_the_label(env, source, hearing, ok):
    desk, *_ = env
    session = begin(desk)
    assert send(desk, session, 1, "bonjour", source, hearing)[0] == (200 if ok else 400)


# ---- 1.46 : délai annoncé pendant un appel court
def test_a_delay_said_in_a_short_call_reaches_the_model_with_its_rule_and_the_reminder_is_kept(env):
    desk, _, clock, calls, state = env
    state["reply"] = answer(prop(kind="rappel", title="Commande", time={"in_minutes": 10},
                                 why="Le délai a été annoncé.", quote="ce sera prêt dans 10 minutes"))
    session = begin(desk)
    assert send(desk, session, 1, "Bonjour deux pizzas à emporter", "appel_mixte", "both")[0] == 200
    assert send(desk, session, 2, "Ok ce sera prêt dans 10 minutes merci", "appel_mixte", "both")[0] == 200
    clock.t += 18                                             # appel de 18 s : sous l'ancien seuil de 60 s
    desk.stop({"session": session})
    system = calls[0][0]["content"]
    assert "un délai annoncé (c'est prêt, livré ou rappelé dans N minutes)" in system
    assert "quelle que soit la voix qui l'annonce" in system
    result = desk.result({"session": session}, 0)[1]
    assert [(p["kind"], p["time"]) for p in result["proposals"]] == [("rappel", {"in_minutes": 10})]
    assert result["code"] == "" and result["message"] == ""


# ---- 8. notes illisibles
def test_unreadable_notes_file_is_kept_as_bad_before_rewrite(tmp_path):
    path = tmp_path / "n.json"
    path.write_text("{pas du json", encoding="utf-8")
    notes = listen_notes.ListenNotes(path)
    assert notes.list() == []
    notes.add("note", "Plombier", [])
    assert (tmp_path / "n.json.bad").read_text(encoding="utf-8") == "{pas du json"
    assert [n["title"] for n in notes.list()] == ["Plombier"]


def test_wrong_shape_notes_file_is_kept_as_bad(tmp_path):
    path = tmp_path / "n.json"
    path.write_text('{"notes": 3}', encoding="utf-8")
    listen_notes.ListenNotes(path).add("note", "x", [])
    assert (tmp_path / "n.json.bad").exists()


def test_missing_notes_file_makes_no_bad_copy(tmp_path):
    listen_notes.ListenNotes(tmp_path / "n.json").add("note", "x", [])
    assert not (tmp_path / "n.json.bad").exists()


# ---- 9. plafond de résultats
def test_at_most_20_results_are_kept_oldest_first(env):
    desk, _, clock, *_ = env
    ids = []
    for _n in range(22):
        session = begin(desk)
        ids.append(session)
        send(desk, session, 1)
        clock.t += 120
        desk.stop({"session": session})
    assert len(desk._held) == 20
    assert desk.result({"session": ids[0]}, 0)[0] == 404 and desk.result({"session": ids[1]}, 0)[0] == 404
    assert desk.result({"session": ids[-1]}, 0)[0] == 200


# ---- 10. tests manquants
def test_notes_are_written_atomically_in_600(tmp_path, monkeypatch):
    seen = []
    real = privacy.write_atomic
    monkeypatch.setattr(listen_notes.privacy, "write_atomic", lambda p, t: (seen.append(p), real(p, t))[1])
    path = tmp_path / "n.json"
    listen_notes.ListenNotes(path).add("note", "x", [])
    assert seen == [path] and not (tmp_path / "n.json.tmp").exists()
    if sys.platform != "win32":
        assert (path.stat().st_mode & 0o777) == 0o600


def test_route_result_wait_is_capped_at_30_s():
    assert listen_routes._wait({"wait": ["3000"]}) == 30.0
    assert listen_routes._wait({"wait": ["-4"]}) == 0.0 and listen_routes._wait({"wait": ["x"]}) == 0.0

    class Desk:
        got = None

        def result(self, query, wait_s=0.0):
            Desk.got = wait_s
            return 202, {}

    listen_routes.handle(Desk(), "GET", "/api/listen/result", "session=a&wait=3000")
    assert Desk.got == 30.0
