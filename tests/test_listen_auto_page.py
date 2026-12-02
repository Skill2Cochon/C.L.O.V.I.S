"""1.48 L5 : réglage des actions d'office et annulation pendant 60 s.

Les attentes viennent de notes internes (L5), pas du code. Fonctions pures de la page lancées par node.
"""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

PAGE = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html"
HTML = PAGE.read_text(encoding="utf-8")
NODE = shutil.which("node")


def _between(begin: str, end: str) -> str:
    start = HTML.index(begin)
    return HTML[start:HTML.index(end, start)]


def _pure(expression: str):
    if NODE is None:
        pytest.skip("node absent")
    code = _between("// v148-pure:begin", "// v148-pure:end")
    script = "%s\nprocess.stdout.write(JSON.stringify(%s));" % (code, expression)
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True, timeout=30, check=True)
    return json.loads(out.stdout.decode("utf-8"))


def _fn(name: str) -> str:
    start = HTML.index(name)
    return HTML[start:HTML.index("\n  }\n", start)]


def _entry(key: str) -> str:
    start = HTML.index('key: "%s"' % key)
    return HTML[HTML.rfind("{", 0, start):HTML.index("showIf", start)]


def test_setting_row_is_in_the_listen_group_under_analysis_with_the_contract_label():
    entry = _entry("listen_auto_actions")
    assert 'group: "listen", where: "server"' in entry and 'kind: "enum"' in entry
    assert 'label: "Actions d\'office après un appel"' in entry
    assert "safe:" in entry and "off:" in entry                         # les deux valeurs du contrat
    assert HTML.index('key: "mute_listen_max_min"') < HTML.index('key: "listen_auto_actions"') < HTML.index('key: "mute_listen_keep"')
    assert not re.search(r"\b(vous|votre|vos)\b", entry)


def test_hint_says_what_is_never_done_alone():
    entry = _entry("listen_auto_actions")
    assert "60 secondes" in entry and "payer ou supprimer : toujours une carte" in entry


def test_undo_window_uses_the_server_end_when_plausible_else_60_s_from_first_sight():
    assert _pure("UNDO_WINDOW_MS") == 60000
    assert _pure("undoRemainingMs(1000, 1000, NaN)") == 60000
    assert _pure("undoRemainingMs(31000, 1000, NaN)") == 30000
    assert _pure("undoRemainingMs(70000, 1000, NaN)") == 0
    assert _pure("undoRemainingMs(1000, 1000, 21000)") == 20000
    assert _pure("undoRemainingMs(1000, 1000, 9999999)") == 60000        # horloge incohérente : jamais plus de 60 s
    assert _pure("undoRemainingMs(5000, 1000, 2000)") == 0


def test_answer_texts_for_every_contract_reply():
    assert _pure('undoAnswerText({"done": true})') == "Annulé."
    assert _pure('undoAnswerText({"error": "deja"})') == "Déjà annulée."
    assert _pure('undoAnswerText({"error": "trop_tard"})') == "Trop tard pour annuler."
    assert _pure('undoAnswerText({"error": "inconnue"})') == "Action introuvable."
    assert _pure("undoAnswerText(null)") == "Annulation impossible pour l'instant."


def test_page_posts_session_and_index_to_the_undo_route_only():
    assert 'api("/api/listen/undo", { session, index })' in HTML
    assert set(re.findall(r"/api/listen/[a-z_]+", HTML)) == {"/api/listen/undo", "/api/listen/notes"}   # 1.72 : notes, en lecture seule


def test_auto_proposal_shows_done_by_itself_with_a_cancel_button_and_card_button():
    node = _between("function listenProposalNode", "function listenOpenResult")
    assert 'proposal.auto === true ? "Fait d\'office." : "Déjà traitée."' in node
    assert "listenAutoUndoButton(node, session, index, proposal)" in node
    assert "listenCardAuto(listen.card, result.session, result.proposals)" in HTML
    card = _fn("function listenCardAuto")
    assert '"Tout annuler" : "Annuler"' in card and "setTimeout(() => { if (button.isConnected) button.remove(); }, left)" in card


def test_proposal_without_auto_is_untouched_and_agenda_has_a_label():
    node = _between("function listenProposalNode", "function listenOpenResult")
    assert "Refuser" in node and "Accepter" in node
    assert 'agenda: "Agenda"' in node
