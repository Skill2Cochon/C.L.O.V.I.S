"""1.48 L2 : état des notifications (registre) dans la page.

Les attentes viennent de notes internes (L2), pas du code. Fonctions pures de la page lancées par node.
"""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

PAGE = Path(__file__).resolve().parent.parent / "jarvis" / "ui" / "index.html"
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


def test_block_and_route_with_state_filter_and_limit():
    assert 'id="ledger-box"' in HTML and 'id="ledger-filter"' in HTML
    assert '"/api/notifications/ledger?limit=50"' in HTML and '"&state=" + encodeURIComponent(state)' in HTML


def test_counts_text_lists_non_empty_states_with_french_names():
    assert _pure('ledgerCountsText({"nouvelle": 1, "dite": 2, "accusee": 0, "rangee": 5, "expiree": 1})') == \
        "Nouvelle : 1 · Dites : 2 · Rangées : 5 · Sans accusé : 1"
    assert _pure("ledgerCountsText({})") == "Rien de reçu depuis 7 jours."


def test_expired_line_only_when_there_are_expired_ones():
    assert _pure('ledgerExpiredText({"expiree": 0})') == ""
    assert _pure('ledgerExpiredText({"expiree": 1})').startswith("1 notification importante n'a pas eu d'accusé")
    assert _pure('ledgerExpiredText({"expiree": 2})').startswith("2 notifications importantes n'ont pas eu d'accusé")


def test_age_wording():
    assert _pure("[ledgerAge(1000, 1010000), ledgerAge(1000, 1300000), ledgerAge(1000, 8200000), ledgerAge(1000, 270000000), ledgerAge(0, 5)]") == \
        ["à l'instant", "il y a 5 min", "il y a 2 h", "il y a 3 j", ""]


def test_entry_line_shows_label_state_level_age_reminders_reason_and_nothing_else():
    entry = {"id": "n0123456789ab", "package": "com.whatsapp", "label": "WhatsApp", "level": "important", "state": "expiree",
             "at": 1000, "reminders": 3, "reason": "", "title": "SECRET", "text": "SECRET", "sender": "SECRET"}
    parts = _pure("ledgerEntryParts(%s, 4600000)" % json.dumps(entry))
    assert parts == {"title": "WhatsApp", "state": "Sans accusé", "detail": "Important · il y a 1 h · 3 rappels"}
    assert "SECRET" not in json.dumps(parts)
    ranged = dict(entry, state="rangee", level="silent", reminders=0, reason="niveau_silent")
    assert _pure("ledgerEntryParts(%s, 4600000)" % json.dumps(ranged))["detail"] == "Sans parler · il y a 1 h · niveau Sans parler"


def test_entry_with_unknown_state_or_garbage_is_skipped_and_unknown_reason_not_shown():
    assert _pure('ledgerEntryParts({"state": "inconnue"}, 0)') is None
    assert _pure("ledgerEntryParts(null, 0)") is None
    assert _pure('ledgerEntryParts({"state": "dite", "package": "a.b", "reason": "<img>"}, 0)')["detail"] == ""


def test_every_contract_reason_has_a_label_and_no_private_field_is_read():
    reasons = ["niveau_ignore", "niveau_silent", "groupe", "code_2fa", "doublon", "bloquee", "sensible", "hors_carnet",
               "titre_generique", "retiree", "economie"]
    assert sorted(_pure("LEDGER_REASONS")) == sorted(reasons)
    body = _fn("function ledgerEntryParts")
    for forbidden in (".title", ".text", ".sender", ".body", ".name"):
        assert forbidden not in body


def test_old_server_keeps_the_block_hidden_and_errors_are_shown():
    body = _fn("async function loadLedger")
    assert 'if (!notifsAvailable()) { $("ledger-box").hidden = true; return; }' in body
    assert "Le registre n'a pas répondu" in body
