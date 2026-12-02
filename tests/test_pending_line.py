"""Partie A4 du lot S1 (16/11/2026) : les dossiers du copilote en attente deviennent visibles du modèle (une ligne bornée,
nombres seulement), et « parle » dit par l'utilisateur les livre par le code, sans appeler le modèle."""
import json
import re
import time

import pytest

from jarvis import agent_pending, llm, server
from tests.test_copilot import events_of, make_ready_real, request, srv  # noqa: F401  (fixture `srv`)

LINE = re.compile(r"\n\nDossiers du copilote prêts, pas encore présentés : \d+ \(le plus ancien il y a \d+ min\)\. "
                  r"Pour les entendre : « parle »\.")


class FakeCopilot:
    def __init__(self, ages):
        self.ages = ages

    def pending(self, since, wait_s):
        return {"ready": [{"id": "b%d" % (i + 1), "kind": "message", "rev": 1, "age_s": age}
                          for i, age in enumerate(self.ages)]}


class FakeAgent:
    def __init__(self, info):
        self._pending_info = info


# ---------------------------------------------------------------- la ligne

def test_no_pending_dossier_no_line():
    assert agent_pending.system_extra(FakeAgent(None)) == ""
    assert agent_pending.system_extra(FakeAgent(lambda: (0, 0))) == ""
    assert agent_pending.summary(FakeCopilot([])) == (0, 0)
    assert agent_pending.system_extra(FakeAgent(lambda: (_ for _ in ()).throw(RuntimeError("x")))) == ""


def test_three_dossiers_give_one_short_line_with_numbers_only():
    info = agent_pending.summary(FakeCopilot([30, 1500, 600]))
    assert info == (3, 1500)
    line = agent_pending.system_extra(FakeAgent(lambda: info))
    assert LINE.fullmatch(line) and len(line) - 2 <= agent_pending.LINE_MAX == 200
    assert "25 min" in line and " 3 (" in line


def test_the_line_is_cut_at_its_ceiling_even_for_absurd_numbers():
    huge = agent_pending.system_extra(FakeAgent(lambda: (10 ** 30, 10 ** 30)))
    assert len(huge) - 2 <= agent_pending.LINE_MAX


def test_the_real_copilot_feeds_the_line_and_never_its_content(srv):
    key, cop, clock = srv
    assert agent_pending.summary(cop) == (0, 0)
    make_ready_real(cop, clock, title="Zébulon Quixote", content="Dispo demain à 15 h ?")
    clock.now += 125
    count, oldest = agent_pending.summary(cop)
    assert count == 1 and oldest >= 125
    line = agent_pending.system_extra(FakeAgent(lambda: (count, oldest)))
    assert "Zébulon" not in line and "Dispo" not in line and LINE.fullmatch(line)


def test_a_coupled_copilot_gives_no_line(srv):
    key, cop, clock = srv
    make_ready_real(cop, clock)
    request("/api/config", key, {"copilot": "off"})
    assert agent_pending.summary(cop) == (0, 0)


# ---------------------------------------------------------------- « parle »

@pytest.mark.parametrize("text", ["parle", "Parle !", "parle-moi", "Vas-y, parle", "oui parle", "je t'écoute",
                                  "Hey Jarvis, parle"])
def test_the_closed_list_of_parle_phrases(text):
    assert agent_pending.is_parle(text)


@pytest.mark.parametrize("text", ["parle plus fort", "ne parle pas", "parle à Paul", "dis-moi ce que tu sais", "",
                                  "parle-moi de la météo"])
def test_other_phrases_are_not_parle(text):
    assert not agent_pending.is_parle(text)


def chat(key, text):
    return request("/api/chat", key, {"text": text})


def wait_for(predicate, seconds=6.0):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if predicate():
            return True
        time.sleep(0.05)
    return False


def ready_ids(key):
    return [r["id"] for r in json.loads(request("/api/copilot/pending?since=0&wait=0", key)[1])["ready"]]


def model_calls(monkeypatch, reply="Plus fort."):
    calls = []
    monkeypatch.setattr(llm, "chat", lambda *args, **kwargs: calls.append(1) or {"role": "assistant", "content": reply})
    return calls


def test_parle_with_a_ready_dossier_is_delivered_by_the_code_without_the_model(srv, monkeypatch):
    key, cop, clock = srv
    bid = make_ready_real(cop, clock)
    calls = model_calls(monkeypatch)
    status, raw = chat(key, "parle")
    assert status == 202 and json.loads(raw) == {"ok": True, "delivered": True}
    kinds = [e["type"] for e in events_of(key)["events"]]
    assert "reply" in kinds and calls == [] and ready_ids(key) == []
    assert kinds.count("user") == 1   # « parle » n'est émis qu'une fois
    assert request("/api/copilot/deliver", key, {"id": bid, "locked": False, "via": "wake"})[0] == 404


def test_parle_delivers_the_oldest_dossier_first(srv, monkeypatch):
    key, cop, clock = srv
    first = make_ready_real(cop, clock, title="Alice", tag="t1", key="k1")
    clock.now += 60
    second = make_ready_real(cop, clock, title="Bruno", tag="t2", key="k2")
    model_calls(monkeypatch)
    assert chat(key, "vas-y, parle")[0] == 202
    assert ready_ids(key) == [second] and first not in ready_ids(key)


def test_parle_plus_fort_goes_to_the_model(srv, monkeypatch):
    key, cop, clock = srv
    bid = make_ready_real(cop, clock)
    calls = model_calls(monkeypatch)
    assert chat(key, "parle plus fort")[0] == 202
    assert wait_for(lambda: calls) and ready_ids(key) == [bid]


NOTHING = "Rien en attente, monsieur."


@pytest.mark.parametrize("text", ["parle", "Parle.", "PARLE !", "Hey Jarvis, parle", "parle-moi", "parles", "parlez",
                                  "parler", "parle s'il te plaît", "parle vite", "parle maintenant"])
def test_parle_without_a_dossier_gets_a_fixed_reply_without_the_model(srv, monkeypatch, text):
    key, cop, clock = srv
    calls = model_calls(monkeypatch)
    status, raw = chat(key, text)
    assert status == 202 and json.loads(raw) == {"ok": True, "delivered": False, "nothing": True}
    events = events_of(key)["events"]
    kinds = [e["type"] for e in events]
    assert kinds == ["user", "reply", "idle"] and calls == []
    reply = [e for e in events if e["type"] == "reply"][0]["data"]
    assert reply == {"text": NOTHING, "expects_answer": False}
    assert not server.JarvisHandler.agent.busy


@pytest.mark.parametrize("form,text", [("madame", "Rien en attente, madame."), ("aucune", "Rien en attente.")])
def test_the_fixed_reply_follows_the_address_form(srv, monkeypatch, form, text):
    key, cop, clock = srv
    calls = model_calls(monkeypatch)
    request("/api/config", key, {"address_form": form})
    assert chat(key, "parle")[0] == 202
    replies = [e["data"]["text"] for e in events_of(key)["events"] if e["type"] == "reply"]
    assert replies == [text] and calls == []


def test_nothing_pending_reply_is_pure():
    assert agent_pending.nothing_pending_reply("monsieur") == "Rien en attente, monsieur."
    assert agent_pending.nothing_pending_reply("madame") == "Rien en attente, madame."
    assert agent_pending.nothing_pending_reply("aucune") == "Rien en attente."
    assert agent_pending.nothing_pending_reply("n'importe quoi") == "Rien en attente, monsieur."


@pytest.mark.parametrize("text", ["parle", "Parle !", "parles", "parlez", "parler", "parle-moi", "parle moi",
                                  "Hey Jarvis, parle", "parle s'il te plaît", "parle vite", "parle maintenant"])
def test_parle_like_covers_the_close_variants(text):
    assert agent_pending.is_parle_like(text)


@pytest.mark.parametrize("text", ["parle plus fort", "ne parle pas", "parle à Paul", "", "parle-moi de la météo",
                                  "dis-moi ce que tu sais", "parlez de Paul", "vas-y"])
def test_parle_like_does_not_cover_real_requests(text):
    assert not agent_pending.is_parle_like(text)


def test_the_strict_delivery_list_stays_closed_to_the_variants():
    """`is_parle` reste fermée ; les variantes ne sont livrées que par `is_parle_like` (chemin serveur)."""
    for text in ("parles", "parlez", "parler", "parle vite", "parle maintenant"):
        assert not agent_pending.is_parle(text) and not agent_pending.answers_call(text)
        assert agent_pending.is_parle_like(text)


def test_the_fixed_reply_leaves_the_model_history_alone(srv, monkeypatch):
    key, cop, clock = srv
    model_calls(monkeypatch)
    agent = server.JarvisHandler.agent
    before = list(agent._history)
    assert chat(key, "parle")[0] == 202
    assert list(agent._history) == before


def test_parle_during_a_card_does_not_deliver(srv, monkeypatch):
    key, cop, clock = srv
    bid = make_ready_real(cop, clock)
    calls = model_calls(monkeypatch)
    agent = server.JarvisHandler.agent
    agent._awaiting_confirmation = True
    try:
        status, raw = chat(key, "parle")
        assert status == 202 and "delivered" not in json.loads(raw)
        assert ready_ids(key) == [bid]
    finally:
        agent._awaiting_confirmation = False
    wait_for(lambda: not agent.busy)


def test_parle_with_the_copilot_off_goes_to_the_model(srv, monkeypatch):
    key, cop, clock = srv
    make_ready_real(cop, clock)
    request("/api/config", key, {"copilot": "off"})
    calls = model_calls(monkeypatch)
    status, raw = chat(key, "parle")
    assert status == 202 and "delivered" not in json.loads(raw) and wait_for(lambda: calls)


def test_mutation_without_the_voice_route_the_model_would_be_called(srv, monkeypatch):
    """Retirer l'interception ferait passer « parle » par le modèle : le test 'sans modèle' le verrait."""
    key, cop, clock = srv
    make_ready_real(cop, clock)
    calls = model_calls(monkeypatch)
    monkeypatch.setattr(server.JarvisHandler, "_deliver_by_voice", lambda self, *args, **kwargs: False)
    assert chat(key, "parle")[0] == 202
    assert wait_for(lambda: calls)


def test_mutation_without_the_nothing_branch_the_model_would_be_called(srv, monkeypatch):
    key, cop, clock = srv
    calls = model_calls(monkeypatch)
    monkeypatch.setattr(server.JarvisHandler, "_say_nothing_pending", lambda self, *args: False)
    assert chat(key, "parle")[0] == 202
    assert wait_for(lambda: calls)


def test_the_reason_of_a_missed_delivery_is_logged_without_any_text(srv, monkeypatch, caplog):
    key, cop, clock = srv
    model_calls(monkeypatch)
    with caplog.at_level("INFO", logger="jarvis.server"):
        chat(key, "parle")
        request("/api/config", key, {"copilot": "off"})
        chat(key, "parle")
    lines = [r.getMessage() for r in caplog.records]
    assert "copilote : « parle » sans livraison (aucun_dossier)" in lines
    assert "copilote : « parle » sans dossier prêt, réponse fixe" in lines
    assert "copilote : « parle » sans livraison (copilote_coupé)" in lines


def test_after_a_delivery_a_new_parle_goes_to_the_model_not_the_fixed_reply(srv, monkeypatch):
    """1.32 : le dossier livré est vivant dans l'historique ; « oui parle » répond à Jarvis, pas de « Rien en attente »."""
    key, cop, clock = srv
    make_ready_real(cop, clock)
    calls = model_calls(monkeypatch)
    assert json.loads(chat(key, "parle")[1]) == {"ok": True, "delivered": True}
    wait_for(lambda: not server.JarvisHandler.agent.busy)
    status, raw = chat(key, "oui parle")
    assert status == 202 and json.loads(raw) == {"ok": True}
    assert wait_for(lambda: calls)


@pytest.mark.parametrize("text", ["parles", "parlez", "parler", "parle vite", "parle maintenant"])
def test_a_variant_delivers_a_ready_dossier(srv, monkeypatch, text):
    key, cop, clock = srv
    make_ready_real(cop, clock)
    calls = model_calls(monkeypatch)
    status, raw = chat(key, text)
    assert status == 202 and json.loads(raw) == {"ok": True, "delivered": True}
    assert calls == [] and ready_ids(key) == []


# ---------------------------------------------------------------- 1.32 bis : « stop » dit à voix haute

VOICE_FORMULAS = {"Compris, monsieur.", "Très bien, monsieur.", "À vos ordres, monsieur."}


def replies_of(key):
    return [e["data"]["text"] for e in events_of(key)["events"] if e["type"] == "reply"]


def test_a_spoken_stop_to_a_free_agent_says_nothing_since_1_66(srv, monkeypatch):
    """1.66 (choix 2 du cahier silence) : un arrêt dit à la voix ne fait plus rien dire, plus de « Compris, monsieur. »."""
    key, cop, clock = srv
    calls = model_calls(monkeypatch)
    assert request("/api/stop", key, {"voice": True})[0] == 200
    assert wait_for(lambda: "idle" in [e["type"] for e in events_of(key)["events"]]) and calls == []
    assert replies_of(key) == [] and not server.JarvisHandler.agent.busy


def test_the_stop_button_stays_silent_when_nothing_runs(srv, monkeypatch):
    key, cop, clock = srv
    model_calls(monkeypatch)
    assert request("/api/stop", key, {})[0] == 200
    time.sleep(0.2)
    assert replies_of(key) == []
