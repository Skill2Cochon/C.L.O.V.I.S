"""1.48 L7 : ligne d'état de l'économie d'énergie d'Android.

Les attentes viennent de notes internes (L7), pas du code. Fonctions pures de la page lancées par node.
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


def test_line_text_is_the_contract_text_and_starts_hidden():
    assert re.search(r'<div id="power-line"[^>]* hidden>Économie d\'énergie d\'Android active : <span data-an>Jarvis</span> au ralenti</div>', HTML)


def test_poll_feeds_the_line_from_events_and_only_true_shows_it():
    assert "renderPower(data.power_saver);" in _fn("async function poll")
    assert '$("power-line").hidden = flag !== true' in _fn("function renderPower")      # champ absent ou faux : masquée


def test_line_is_accessible_status():
    assert re.search(r'id="power-line"[^>]*role="status"', HTML)


def test_line_sits_above_the_orb_and_calls_no_route_of_its_own():
    assert HTML.index('id="power-line"') < HTML.index('<div id="orb-wrap">')
    assert "/api/device/power" not in HTML                           # c'est l'app qui l'envoie, pas la page
