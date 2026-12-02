"""1.69 : « Tout annuler » de la carte d'écoute envoie UN appel `all: true` ; le bouton de la feuille garde l'index."""
from pathlib import Path

SOURCE = (Path(__file__).resolve().parent.parent / "jarvis" / "ui" / "src" / "js" / "notifs.js").read_text(encoding="utf-8")


def function_body(name: str) -> str:
    start = SOURCE.index("function %s(" % name)
    end = SOURCE.index("\n  }\n", start)
    return SOURCE[start:end]


def test_the_card_sends_one_call_with_all_true_and_no_longer_loops():
    body = function_body("listenCardAuto")
    assert 'api("/api/listen/undo", { session, all: true })' in body
    assert "for (const i of indexes)" not in body and "listenUndo(session, i)" not in body


def test_the_card_still_shows_the_answer_in_place_of_the_button():
    body = function_body("listenCardAuto")
    assert "undoAnswerText(" in body and "button.replaceWith" in body


def test_the_sheet_button_keeps_the_per_index_call():
    assert '{ session, index }' in function_body("listenUndo")
    assert "listenUndo(session, index)" in function_body("listenAutoUndoButton")


# ------------------------------------------------------------------ 1.69 (correction) : annulation incomplète

def test_the_card_says_the_cancellation_is_incomplete_and_keeps_the_button_when_something_failed():
    body = function_body("listenCardAuto")
    assert "failed > 0" in body and "Annulation incomplète." in body
    branch = body[body.index("failed > 0"):body.index("button.replaceWith")]   # la branche vient AVANT le remplacement du bouton
    assert "button.disabled = false" in branch and "return;" in branch and "Annulé." not in branch
    assert body.count("Annulation incomplète.") == 1


def test_the_card_text_for_an_incomplete_cancellation_is_the_one_of_the_feed():
    server = (Path(__file__).resolve().parent.parent / "jarvis" / "server.py").read_text(encoding="utf-8")
    assert '"Annulation incomplète."' in server


def test_a_complete_cancellation_still_ends_with_the_plain_answer():
    body = function_body("listenCardAuto")
    assert body.index("button.replaceWith") > body.index("failed > 0")
    assert "undoAnswerText(answer)" in body


# ------------------------------------------------------------------ 1.69 (contre-relecture, constat 4) : échec entier

def test_the_card_keeps_the_button_and_says_incomplete_when_the_whole_retry_fails_on_google_or_writing():
    body = function_body("listenCardAuto")
    assert '"google"' in body and '"ecriture"' in body
    branch = body[body.index("answer.error"):body.index("button.replaceWith")]   # même branche que l'échec partiel
    assert '"google"' in branch and '"ecriture"' in branch
    assert "Annulation incomplète." in branch and "button.disabled = false" in branch and "return;" in branch
    assert body.count("Annulation incomplète.") == 1          # un seul texte, une seule branche


def test_the_other_errors_still_replace_the_button_by_their_own_text():
    body = function_body("listenCardAuto")
    tail = body[body.index("button.replaceWith"):]
    assert "undoAnswerText(answer)" in tail
    assert '"deja"' not in body and '"trop_tard"' not in body       # ces codes restent dans undoAnswerText
