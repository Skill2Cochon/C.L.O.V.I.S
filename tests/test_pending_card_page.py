"""1.48 L9 : carte « En attente : N » et bouton « Lire ».

Les attentes viennent de notes internes (L9), pas du code. Fonctions pures de la page lancées par node.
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


def test_card_markup_and_exact_texts():
    assert re.search(r'<div id="pending-card" class="card"[^>]* hidden>', HTML)
    assert '<button class="btn yes" id="pending-read" type="button">Lire</button>' in HTML
    assert '"En attente : " + n' in HTML


def test_poll_feeds_the_card_from_copilot_ready():
    assert "renderPending(data.copilot_ready);" in _fn("async function poll")


def test_card_hidden_for_zero_missing_or_garbage_counts():
    body = _fn("function renderPending")
    assert "Number.isInteger(count) && count > 0" in body and '$("pending-card").hidden = n === 0' in body


def test_read_button_posts_parle_on_the_existing_chat_path():
    start = HTML.index('$("pending-read").onclick')
    body = HTML[start:HTML.index("};", start)]
    assert 'api("/api/chat", { text: "parle", source: "page" })' in body
    assert "button.disabled = true" in body and "setTimeout(() => { button.disabled = false; }, 2000)" in body   # pas de double appui


def test_card_does_not_read_any_dossier_content():
    body = _fn("function renderPending").replace('"En attente : "', "")
    for forbidden in ("summary", "title", "sender", "body"):
        assert forbidden not in body
