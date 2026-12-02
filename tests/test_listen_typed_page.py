"""1.71 L2-c : la phrase de démarrage d'écoute, tapée ou dite au micro de la page, ouvre la feuille de consentement.

Lecture du source `parole-envoi.js` (aucun navigateur) : `send` interroge le pont (`isListenStart`) avant `/api/chat`,
n'envoie rien au serveur dans cette branche, et la saute sans pont, avec pièce jointe ou quand l'écoute ne peut pas démarrer."""
import re
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
JS = (ROOT / "clovis" / "ui" / "src" / "js" / "parole-envoi.js").read_text(encoding="utf-8")
BRIDGE = (ROOT / "android" / "src" / "app" / "clovis" / "pocket" / "ClovisBridge.java").read_text(encoding="utf-8")


def _body(name: str) -> str:
    start = JS.index(f"function {name}(")
    end = JS.find("\n  }\n", start)
    return JS[start:end if end != -1 else len(JS)]


def _send() -> str:
    return _body("send")


@pytest.mark.unit
def test_send_asks_the_bridge_before_calling_the_server():
    send = _send()
    assert 'nativeCall("isListenStart", text) === true' in JS
    assert send.index("listenTypedStart(") < send.index('api("/api/chat"')


@pytest.mark.unit
def test_branch_requires_usable_listen_and_a_free_state():
    guard = _body("listenTypedStart")
    for needle in ("listenUsable()", "listenCanStart(listen)", 'nativeCall("isListenStart", text) === true'):
        assert needle in guard, needle
    # Le pont est interrogé en dernier : réglage éteint, appel, séance en cours → aucun appel, envoi normal.
    assert guard.index("listenUsable()") < guard.index("listenCanStart(listen)") < guard.index("isListenStart")


@pytest.mark.unit
def test_branch_shows_the_line_opens_the_sheet_and_sends_nothing():
    send = _send()
    start = send.index("listenTypedStart(")
    branch = send[start:send.index('api("/api/chat"')]
    assert 'add("msg user", text)' in branch
    assert branch.index('add("msg user", text)') < branch.index('listenAct("startListen")')
    assert "return;" in branch
    assert "/api/chat" not in branch
    assert 'listenAct("startListen")' in branch


@pytest.mark.unit
def test_branch_is_skipped_with_an_attachment():
    send = _send()
    assert re.search(r"ids\.length === 0\s*&&\s*listenTypedStart\(text\)", send)


@pytest.mark.unit
def test_bridge_failure_means_a_normal_send():
    guard = _body("listenTypedStart")
    assert "catch" in guard and "return false" in guard


@pytest.mark.unit
def test_page_microphone_takes_the_same_branch():
    # Le micro de la page appelle send(..., { voice: true }) : aucun armement direct (startListen) hors de la feuille.
    assert 'send(result[0].transcript, { voice: true })' in JS
    assert JS.count('listenAct("startListen")') == 1
    assert 'nativeCall("startListen")' not in JS and "native.startListen" not in JS
    assert "ListenPhrase" not in JS and "écoute la réunion" not in JS


@pytest.mark.unit
def test_bridge_exposes_isListenStart_to_the_page():
    assert re.search(r"@JavascriptInterface\s+public boolean isListenStart\(", BRIDGE)
