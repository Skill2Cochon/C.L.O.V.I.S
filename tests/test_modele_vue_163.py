"""1.63 partie 3 : « Modèle et clé » dans la liste principale des Réglages, avec sa propre vue."""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

HTML = (Path(__file__).resolve().parent.parent / "jarvis" / "ui" / "index.html").read_text(encoding="utf-8")
MAIN = HTML[HTML.index('data-view="main"'):HTML.index('<details class="adv"')]
VIEW_MODELE = HTML[HTML.index('<section class="view" data-view="modele"'):HTML.index('<section class="view" data-view="connexions"')]
VIEW_CONNEXIONS = HTML[HTML.index('<section class="view" data-view="connexions"'):HTML.index('<section class="view" data-view="memoire"')]
LLM_BOX = ["llm-choice", "llm-warn", "llm-provider", "llm-line", "llm-custom", "llm-base", "llm-base-err", "llm-model",
           "llm-page-row", "llm-page", "key-label", "key", "key-hint", "key-health", "llm-test", "key-try", "llm-use",
           "key-forget", "key-result", "llm-sent", "llm-role-box", "llm-role", "backup-help"]
STATES = ["clé absente", "clé qui fonctionne", "clé refusée", "plus de crédit", "pas de réseau", "trop de demandes",
          "modèle inconnu", "clé pas encore testée"]


def test_t3_1_the_row_is_in_the_main_list_before_connexions():
    assert 'data-cat="modele"' in MAIN and "Modèle et clé" in MAIN and 'id="sum-modele"' in MAIN
    assert MAIN.index('data-cat="modele"') < MAIN.index('data-cat="connexions"')
    assert HTML.count('data-cat="modele"') == 1   # une seule ligne, dans la liste principale (pas dans « Avancés »)


def test_t3_2_the_box_moved_to_the_model_view():
    assert 'id="llm-box"' in VIEW_MODELE and 'id="llm-box"' not in VIEW_CONNEXIONS and HTML.count('id="llm-box"') == 1
    for kept in ("screen-hint-box", "google-box", "topo-box", "grp-topo"):
        assert 'id="%s"' % kept in VIEW_CONNEXIONS, kept
    # 1.67 : les autorisations ne vivent plus que dans « Ce que je sais faire »
    for gone in ("access-box", "phone-access-box"):
        assert 'id="%s"' % gone not in HTML, gone
    assert "<h2>Modèle et clé</h2>" in VIEW_MODELE and "data-back" in VIEW_MODELE


def test_t3_3_the_content_of_the_box_is_unchanged():
    box = VIEW_MODELE[VIEW_MODELE.index('id="llm-box"'):]
    found = [i for i in re.findall(r'\bid="([^"]+)"', box) if i != "llm-box"] + re.findall(r'data-slot="([^"]+)"', box)
    assert sorted(found) == sorted(LLM_BOX)


def test_t3_4_showview_and_summaries():
    assert 'if (name === "modele") renderLlm();' in HTML
    assert 'setSummary("modele"' in HTML
    for text in STATES:
        assert '"%s"' % text in HTML, text
    after = HTML[HTML.index("function renderSummaries"):HTML.index('setSummary("connexions"')]
    assert "const conn = [];" in after and "Clé enregistrée" not in after


@pytest.mark.skipif(shutil.which("node") is None, reason="node absent")
def test_t3_5_summary_text_with_node(tmp_path):
    body = HTML[HTML.index("  const KEY_STATE_SHORT"):HTML.index("  function setSummary(name, text)")]
    # 1.67 : les sous-titres d'état de clé viennent de la table unique de l'accueil (catalog.keyView)
    table = HTML[HTML.index("  const KEY_TEXTS"):HTML.index("  const KEY_RESULTS")]
    script = (table + "const catalog = { keyView };\n"
              "const link = {key: true}; const hasKeys = {deepseek: true}; const keyState = () => 'ok';\n"
              "const activeProvider = () => 'deepseek'; const llmSupported = () => true;\n"
              "const providerOf = (id) => ({name: 'DeepSeek'});\n" + body + "\nconsole.log(JSON.stringify(modelSummary()));")
    path = tmp_path / "t.js"
    path.write_text(script, encoding="utf-8")
    out = subprocess.run(["node", str(path)], capture_output=True, text=True, encoding="utf-8", timeout=30)
    assert out.returncode == 0, out.stderr
    assert json.loads(out.stdout) == "DeepSeek · clé qui fonctionne"
