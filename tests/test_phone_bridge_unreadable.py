"""1.29, volet A : lecture d'écran impossible (écran protégé ou fenêtre en transition). Ce n'est PAS un manque d'accès.

Nouveau code `unreadable` (503) de l'app 1.29, et compatibilité avec le texte `internal` « Aucune fenêtre lisible » de
l'app 1.28. Aucun réseau : `_decode` reçoit un corps JSON en octets."""
import json

import pytest

from jarvis import access, phone_bridge
from jarvis.phone_bridge import UNREADABLE_SCREEN_MESSAGE, BridgeError


def _body(code, error):
    return json.dumps({"status": "error", "code": code, "error": error}, ensure_ascii=False).encode("utf-8")


def _message(status, code, error):
    with pytest.raises(BridgeError) as caught:
        phone_bridge._decode(status, _body(code, error), "read_screen")
    return caught.value


def test_unreadable_code_gives_the_new_message_without_need():
    error = _message(503, "unreadable", "x")
    assert str(error) == UNREADABLE_SCREEN_MESSAGE and error.need == "" and error.code == "unreadable"
    assert error.status == 503


def test_app_128_no_window_text_gives_the_same_message():
    error = _message(500, "internal", "Aucune fenêtre lisible pour l'instant, réessayez.")
    assert str(error) == UNREADABLE_SCREEN_MESSAGE and error.need == ""


def test_other_internal_texts_are_unchanged():
    assert str(_message(500, "internal", "Erreur interne du pont.")) == "Erreur interne du pont."
    gesture = "Écran illisible pour l'instant : rien n'a été fait, réessayez."
    assert str(_message(500, "internal", gesture)) == gesture


def test_unreadable_is_not_a_missing_access():
    assert access.need_of("unreadable") is None
    assert "unreadable" not in access.CODE_NEED and "unreadable" not in access.ACCESS_CODES


def test_message_says_it_is_not_a_missing_access_and_names_no_package():
    assert "ce n'est pas un manque d'accès" in UNREADABLE_SCREEN_MESSAGE
    assert "com." not in UNREADABLE_SCREEN_MESSAGE and "android" not in UNREADABLE_SCREEN_MESSAGE.lower()
    assert phone_bridge.CODE_MESSAGES["unreadable"] == UNREADABLE_SCREEN_MESSAGE
    assert phone_bridge.UNREADABLE_MESSAGE == "Le pont de Jarvis a renvoyé une réponse illisible."
