"""1.66, ordre de silence, côté serveur (cahier § 7.2 et 7.4 : T5, T6, T9, T10) et petits défauts de l'étude du 30/11."""
import json
import time
from pathlib import Path
from types import SimpleNamespace

import pytest

from clovis import agent_access, llm, policy, server, whatsnew
from clovis import version as version_file
from tests.test_copilot import events_of, request, srv  # noqa: F401  (fixture `srv`)
from tests.test_queue import make_agent

ROOT = Path(__file__).parent.parent
HTML = (ROOT / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")


def model_calls(monkeypatch, reply="Fait."):
    calls = []
    monkeypatch.setattr(llm, "chat", lambda *args, **kwargs: calls.append(1) or {"role": "assistant", "content": reply})
    return calls


def wait_for(predicate, seconds=6.0):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if predicate():
            return True
        time.sleep(0.05)
    return False


class FakeDesk:
    def __init__(self):
        self.cancelled, self.voiced = 0, []

    def cancel_wait(self):
        self.cancelled += 1

    def voice(self, text, deferred=False, check=None, greet=True):
        self.voiced.append((text, deferred))
        return False


def reply_texts(key):
    return [e["data"]["text"] for e in events_of(key)["events"] if e["type"] == "reply"]


def types(key):
    return [e["type"] for e in events_of(key)["events"]]


# ---------------------------------------------------------------- T5 : /api/stop

def test_t5_api_stop_silence_is_mute_and_never_calls_the_model(srv, monkeypatch):
    key, cop, clock = srv
    calls = model_calls(monkeypatch)
    assert request("/api/stop", key, {"silence": True})[0] == 200
    assert wait_for(lambda: "idle" in types(key)) and reply_texts(key) == [] and calls == []
    assert not server.ClovisHandler.agent.busy


def test_t5_api_stop_voice_is_now_mute_too(srv, monkeypatch):
    key, cop, clock = srv
    calls = model_calls(monkeypatch)
    assert request("/api/stop", key, {"voice": True})[0] == 200
    assert wait_for(lambda: "idle" in types(key)) and reply_texts(key) == [] and calls == []


def test_t5_api_stop_empty_body_is_unchanged(srv, monkeypatch):
    key, cop, clock = srv
    model_calls(monkeypatch)
    assert request("/api/stop", key, {})[0] == 200
    time.sleep(0.2)
    assert reply_texts(key) == []   # rien ne tournait : le bouton STOP se tait comme avant


# ---------------------------------------------------------------- T5 : _chat

@pytest.mark.parametrize("text", ["silence", "Hey Jarvis, tais-toi", "ta gueule", "chuuut"])
def test_t5_chat_silence_is_caught_first_and_the_model_is_never_called(srv, monkeypatch, text):
    key, cop, clock = srv
    calls = model_calls(monkeypatch)
    desk = FakeDesk()
    monkeypatch.setattr(server.ClovisHandler, "topo_desk", desk)
    status, raw = request("/api/chat", key, {"text": text, "source": "voix"})
    assert status == 202 and json.loads(raw) == {"ok": True, "silenced": True}
    assert wait_for(lambda: "idle" in types(key))
    assert calls == [] and reply_texts(key) == [] and desk.cancelled >= 1
    assert ("stop", True) in desk.voiced   # un topo en lecture reçoit la commande « stop », sans parole
    assert "user" not in types(key)        # `user` seulement pour la source page


def test_t5_chat_silence_typed_on_the_page_shows_the_user_line_and_says_nothing(srv, monkeypatch):
    key, cop, clock = srv
    calls = model_calls(monkeypatch)
    status, raw = request("/api/chat", key, {"text": "silence", "source": "page"})
    assert status == 202 and json.loads(raw)["silenced"] is True
    assert wait_for(lambda: "idle" in types(key))
    assert "user" in types(key) and reply_texts(key) == [] and calls == []


# ---------------------------------------------------------------- T6 : les négatifs vont au chemin normal

@pytest.mark.parametrize("text", ["mets le téléphone en silence", "mets une alarme et tais-toi", "écris : tais-toi",
                                  "mets la télé en veille"])
def test_t6_a_request_that_only_contains_the_word_goes_to_the_model(srv, monkeypatch, text):
    key, cop, clock = srv
    calls = model_calls(monkeypatch)
    status, raw = request("/api/chat", key, {"text": text, "source": "voix"})
    assert status == 202 and "silenced" not in json.loads(raw)
    assert wait_for(lambda: calls)


def test_t6_stop_the_music_is_not_a_silence_order(srv, monkeypatch):
    key, cop, clock = srv
    model_calls(monkeypatch)
    status, raw = request("/api/chat", key, {"text": "stop la musique", "source": "voix"})
    assert "silenced" not in json.loads(raw) and policy.stop_order("stop la musique") is None


# ---------------------------------------------------------------- T10 : agent_access._replay

def test_t10_a_silence_is_never_replayed_after_an_access_grant(monkeypatch):
    model_calls(monkeypatch)
    clovis, events = make_agent()
    page = SimpleNamespace(access_id="mic", source="voix", origin=agent_access.ORIGIN_FAILURE, replay="silence",
                           at=clovis._clock(), counter=getattr(clovis, "requests", 0), read_turn=False, quoted=False,
                           briefing=False, ordinary=True)
    monkeypatch.setattr(clovis.access, "settings_guarded", lambda: False)
    for order in ("silence", "stop", "annule tout"):
        assert agent_access.resume_text(clovis, SimpleNamespace(**{**page.__dict__, "replay": order})) == ""
    sent, emitted = [], []
    monkeypatch.setattr(clovis, "submit", lambda *a, **k: sent.append(a))
    agent_access._replay(clovis, lambda kind, data: emitted.append((kind, data)), page, "silence")
    assert sent == [] and emitted == []   # un silence est traité comme un stop : ni phrase, ni demande rejouée


# ---------------------------------------------------------------- C2 : la version du lot vient de clovis/VERSION

def test_c2_whatsnew_release_is_the_single_version_number():
    assert whatsnew.RELEASE == version_file.VERSION
    assert whatsnew.valid(whatsnew.RELEASE)
    assert whatsnew.parse(whatsnew.PREVIOUS) < whatsnew.parse(whatsnew.RELEASE)
    assert whatsnew.parse(whatsnew.ENTRIES[-1][0]) <= whatsnew.parse(whatsnew.RELEASE)


def test_c2_the_release_is_not_a_literal_any_more():
    source = (ROOT / "clovis" / "whatsnew.py").read_text(encoding="utf-8")
    assert "RELEASE = version_file.VERSION" in source and 'RELEASE = "1.' not in source


# ---------------------------------------------------------------- C3 : « À propos » montre l'écart de version

def test_c3_the_collapsed_about_summary_shows_a_version_gap():
    assert "function aboutSummary(info, server)" in HTML
    assert 'setSummary("apropos", aboutSummary(version, serverVersion));' in HTML
    start = HTML.index("function aboutSummary(info, server)")
    body = HTML[start:HTML.index("\n  }\n", start)]
    assert "sameVersion(" in body and "Application " in body and "serveur " in body
    assert 'setSummary("apropos", version || serverVersion ?' not in HTML


# ---------------------------------------------------------------- T9 : la page ne lit pas une réponse « quiet »

def test_t9_a_quiet_reply_is_written_but_neither_spoken_nor_followed_up():
    start = HTML.index('case "reply":')
    block = HTML[start:HTML.index('case "auto"', start)]
    # 1.69 : la classe `own` choisit le style de la ligne ; la réponse reste écrite AVANT le test `quiet`
    written = 'add(d.own === true ? "msg clovis own" : "msg clovis", d.text)'
    assert "d.quiet === true" in block and written in block
    assert block.index(written) < block.index("d.quiet === true")
    quiet_branch = block[block.index("d.quiet === true"):]
    assert quiet_branch.index("break") < quiet_branch.index("speak(")   # le cas quiet sort avant `speak`
    assert "silence: " in HTML[HTML.index("const DROP_LABELS"):HTML.index("const QUEUE_TEXT_MAX")]
    assert "Demande arrêtée" in HTML
