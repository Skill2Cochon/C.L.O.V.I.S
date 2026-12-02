"""1.63 : « Mon style d'écriture » appris seul dans les réglages de la page : plus aucune zone à remplir."""
import re
from pathlib import Path

PAGE = Path(__file__).resolve().parent.parent / "jarvis" / "ui" / "index.html"
HTML = PAGE.read_text(encoding="utf-8")
MEMORY = HTML[HTML.index('data-view="memoire"'):HTML.index('data-view="actions"')]
JS = HTML[HTML.index("// Mon style d'écriture (1.63)"):HTML.index("// Champs d'avant 1.15")]


def test_t2_19_nothing_left_to_fill_in():
    assert "<textarea" not in MEMORY and 'createElement("textarea")' not in HTML
    assert "tes exemples, un par ligne" not in HTML and "/api/style/examples" not in HTML
    assert 'key: "style_mode"' not in HTML.replace('key: "style_mode" }', "") and 'key: "style_ask_register"' not in HTML
    assert 'group: "style"' not in HTML
    assert "fields-style" not in HTML and "#style-box textarea" not in HTML


def test_t2_20_the_block_is_in_the_memory_view_with_its_exact_texts():
    assert '<div class="pane group" id="grp-style" hidden><h3>Mon style d\'écriture</h3>' in MEMORY
    for needed in ('id="style-on" type="checkbox"', 'id="style-box"', 'id="style-forget"', 'id="style-error"',
                   "<span>Écrire à ma façon</span>", ">Tout oublier</button>",
                   "Ta façon d'écrire s'apprend seule, à partir de tes SMS envoyés et des messages que tu dictes. "
                   "Elle sert quand un message est écrit pour toi. Tu n'as rien à remplir.",
                   "Coupé : rien n'est appris et aucun message n'est réécrit.",
                   "Efface tout ce qui a été appris. L'apprentissage reprend avec tes prochains messages."):
        assert needed in MEMORY, needed
    assert "self-box" not in MEMORY


def test_t2_21_routes_two_taps_and_the_switch():
    assert 'api("/api/style")' in JS and 'api("/api/style/forget", {})' in JS
    assert "Confirmer : tout oublier" in JS and "6000" in JS
    assert '"exemples" : "off"' in JS and 'key: "style_mode"' in JS
    assert "L'effacement n'a pas pu se faire." in JS and "Le réglage n'a pas pu être enregistré." in JS


def test_t2_22_cards_are_read_only_and_lines_use_textcontent():
    assert "J'apprends ta façon d'écrire." in JS and "Appris sur" in JS and "Mis à jour" in JS
    assert "row.textContent = String(line)" in JS and "innerHTML" not in JS
    for register in ("pro", "prive", "ami", "amour", "inconnu"):
        assert '["%s",' % register in JS


def test_the_visibility_is_set_before_the_network_call():
    body = JS[JS.index("async function renderStyleExamples"):]
    assert body.index('$("grp-style").hidden =') < body.index('api("/api/style")')
    assert '$("grp-memory").hidden && $("grp-style").hidden' in HTML


def test_t2_23_new_texts_use_tutoiement():
    start = HTML.index('id="grp-style"')
    new = JS + HTML[start:start + 1500]
    assert not re.search(r"\b(vous|votre|vos)\b", new, re.IGNORECASE) and "Jarvis" not in new
