"""1.36 lot 4 : page de l'écoute muette (bandeau, feuille, carte du fil, menu « + », section Écoute des réglages).

Les attentes viennent de notes internes (sections A, B et D), pas du code.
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

BRIDGE_METHODS = ("getListenState", "startListen", "confirmListen", "stopListen", "cancelListen",
                  "getListenResult", "decideListen", "runListenAction", "listenSettingsChanged")
LISTEN_KEYS = ("mute_listen", "mute_listen_start", "mute_listen_beep", "mute_listen_apps", "mute_listen_auto",
               "mute_listen_max_min", "mute_listen_silence_min", "mute_listen_keep", "mute_listen_llm_provider",
               "mute_listen_llm_model")


def _between(begin: str, end: str) -> str:
    start = HTML.index(begin)
    return HTML[start:HTML.index(end, start)]


def _entry(key: str) -> str:
    starts = [m.start() for m in re.finditer(r'key: "%s"' % key, HTML)]
    assert len(starts) == 1, key
    begin = HTML.rfind("{", 0, starts[0])
    ends = [i for i in (HTML.find(chr(10) + "    { group", starts[0]), HTML.find(chr(10) + "  ];", starts[0])) if i != -1]
    return HTML[begin:min(ends)]


LISTEN_JS = _between("// listen:begin", "// listen:end")


def _listen_markup() -> str:
    bar = _between('<div id="listen-bar"', '<main id="feed"')
    sheet = _between('<div id="listen-sheet"', '<div id="sheet"')
    menu = _between('<div id="attach-menu"', "</div>", ) if 'id="attach-menu"' in HTML else ""
    return bar + sheet + menu


# ---------------------------------------------------------------- (1) garde de présence
def test_presence_guard_is_exact_and_every_bridge_call_goes_through_it():
    assert 'const listenOk = () => !!native && typeof native.getListenState === "function"' in HTML
    for method in BRIDGE_METHODS:
        assert not re.search(r"native\.%s\(" % method, HTML), method        # jamais d'appel direct
        assert '"%s"' % method in LISTEN_JS, method
    call = LISTEN_JS[LISTEN_JS.index("function listenCall"):]
    assert call.index("listenOk()") < call.index("nativeCall(")


def test_without_listen_methods_nothing_is_shown_and_the_section_explains():
    assert "Ton app n'a pas encore l'écoute muette : elle arrive avec la prochaine version." in HTML
    for fn in ("function renderListen", "function listenMenuAvailable"):
        assert fn in LISTEN_JS
    assert "listenOk()" in LISTEN_JS[LISTEN_JS.index("function renderListen"):][:900]
    # `service` faux = même traitement que l'absence de méthode
    assert "info.service !== false" in LISTEN_JS and "listen.service !== false" in LISTEN_JS


# ---------------------------------------------------------------- (2) jamais de route d'écoute
def test_page_never_calls_the_listen_routes():
    # 1.48 (contrat L5) : annuler une action d'office (/api/listen/undo) ; 1.72 : relire ce qui est gardé (/api/listen/notes, GET)
    assert set(re.findall(r"/api/listen/[a-z_]+", HTML)) == {"/api/listen/undo", "/api/listen/notes"}


def test_notes_route_is_only_read_with_a_session_and_never_posted():   # 1.72 D1-b
    assert len(re.findall(r'api\("/api/listen/notes', HTML)) == 1
    assert 'api("/api/listen/notes?session=" + encodeURIComponent(card.dataset.session))' in LISTEN_JS   # GET : un seul argument


# ---------------------------------------------------------------- (3) rappels poussés
def test_both_callbacks_are_defined_on_clovis_native():
    table = _between("window.clovisNative = {", "function parseJson")
    assert re.search(r"^\s*onListenState:", table, re.M)
    assert re.search(r"^\s*onListenDecided:", table, re.M)


# ---------------------------------------------------------------- (4) rôles
def test_bar_roles_status_region_carries_only_the_state_word():
    bar = _between('<div id="listen-bar"', '<main id="feed"')
    assert re.search(r'id="listen-bar"[^>]*\bhidden\b', bar)
    assert re.search(r'id="listen-word"[^>]*role="status"[^>]*aria-live="polite"|id="listen-word"[^>]*aria-live="polite"[^>]*role="status"', bar)
    assert re.search(r'id="listen-meta"[^>]*aria-live="off"', bar)
    assert HTML.index('id="listen-bar"') > HTML.index("</header>")
    assert HTML.index('id="listen-bar"') < HTML.index('id="feed"')


def test_sheet_is_a_modal_dialog_with_a_focusable_title():
    sheet = _between('<div id="listen-sheet"', '<div id="sheet"')
    assert 'role="dialog"' in sheet and 'aria-modal="true"' in sheet and 'aria-labelledby="listen-sheet-title"' in sheet
    assert re.search(r'id="listen-sheet-title"[^>]*tabindex="-1"', sheet)
    assert re.search(r'id="listen-sheet"[^>]*\bhidden\b', sheet)
    assert "Fermer" in sheet


def test_plus_menu_is_a_real_menu_with_two_items():
    menu = HTML[HTML.index('id="attach-menu"'):][:900]
    assert 'role="menu"' in menu
    assert menu.count('role="menuitem"') == 2
    assert "Joindre un fichier" in menu and "Écouter la conversation" in menu
    assert "Escape" in LISTEN_JS and "aria-expanded" in LISTEN_JS
    assert '$("attach").focus()' in LISTEN_JS            # focus rendu à #attach


def test_sheet_focus_goes_to_the_title_and_comes_back():
    assert 'listen-sheet-title' in LISTEN_JS and "returnFocus" in LISTEN_JS and ".focus()" in LISTEN_JS


# ---------------------------------------------------------------- (5) textes exacts
@pytest.mark.parametrize("text", [
    "As-tu prévenu les personnes présentes ?", "Clovis transcrit sans parler et ne garde aucun son.",
    "J'ai prévenu, écouter", "Annuler",
    "Préparation de l'écoute…", "Écoute en cours", "Appel transcrit", "J'analyse ce que j'ai entendu…",
    "Transcription seulement, aucun son gardé.", "Tout effacer", "Touche encore pour tout effacer", "Arrêter",
    "Écoute effacée. Rien n'a été gardé.",
    "Écoute · appel", "Écoute · pièce", "Lancer le minuteur", "Régler l'alarme", "Ouvrir le brouillon", "Gardé.",
    "Revoir", "Refuser", "Accepter", "Fermer",
    "Joindre un fichier", "Écouter la conversation",
    "Les rappels, rendez-vous et mails acceptés ne sont pas ici : ils sont dans leur application.",
    "Rien n'est gardé de cette écoute.",
    "Pour garder aussi le résumé 7 jours : Réglages → Écoute → « Ce qui est gardé ».",
    "Je n'arrive pas à relire ce qui est gardé. Réessaie.",
    "Dans la pièce", "Appels", "Analyse", "Écouter en silence", "Démarrage", "Bip au début et à la fin",
    "Applis où transcrire (à l'essai)", "Aucune appli cochée : Clovis ne propose jamais de transcrire un appel.",
    "Activer par défaut", "Coche au moins une appli.",
    "Sans l'accessibilité de Clovis, les appels ne sont pas transcrits.",
    "Durée maximale", "Arrêt après un silence de", "Ce qui est gardé", "Fournisseur de l'analyse", "Modèle",
    "Langues : 25 langues d'Europe, choisies toutes seules. L'arabe et les langues hors d'Europe ne sont pas transcrites.",
    "Plus de question : à chaque appel d'une appli cochée, Clovis transcrit dès que tu décroches. "
    "Un rond orange en haut pendant la sonnerie, puis un contour orange autour du point vert du micro. "
    "Pour arrêter : la notification d'écoute. Préviens toujours ton interlocuteur.",
])
def test_exact_texts_of_section_a(text):
    assert text in HTML, text


def test_section_is_in_the_essentials_after_copilot():
    main = _between('data-view="main"', '<details class="adv"')
    assert 'data-cat="ecoute"' in main and "<b>Écoute</b>" in main
    assert main.index('data-cat="copilote"') < main.index('data-cat="ecoute"') < main.index('data-cat="connexions"')
    assert 'id="sum-ecoute"' in main
    assert '"Allumée"' in HTML and '"Coupée"' in HTML
    assert re.search(r'<section class="view" data-view="ecoute" hidden>', HTML)
    assert re.search(r'<div class="pane group" id="grp-listen"', HTML)
    assert 'listen: $("fields-listen")' in HTML


# ---------------------------------------------------------------- (6) mute_listen_auto
def test_mute_listen_auto_is_one_server_bool_shown_only_with_listen_on():
    entry = _entry("mute_listen_auto")
    assert 'kind: "bool"' in entry and 'where: "server"' in entry and 'group: "listen"' in entry
    assert 'showIf: (v) => v.mute_listen === "on"' in entry
    assert "Activer par défaut" in entry


def test_server_bool_writes_on_and_off():
    build = _between("function buildBool", "function buildList")
    assert '"on"' in build and '"off"' in build and 'def.where === "server"' in build


# ---------------------------------------------------------------- (7) les 10 clés
@pytest.mark.parametrize("key", LISTEN_KEYS)
def test_each_listen_key_has_one_field_in_group_listen(key):
    entry = _entry(key)
    assert 'group: "listen"' in entry and 'where: "server"' in entry
    if key == "mute_listen":
        assert "showIf" not in entry
    else:
        assert 'showIf: (v) => v.mute_listen === "on"' in entry


def test_apps_list_may_be_empty_and_text_field_exists_for_the_model():
    assert "allowEmpty" in _entry("mute_listen_apps")
    assert 'kind: "text"' in _entry("mute_listen_llm_model")


# ---------------------------------------------------------------- (8) tutoiement
def test_no_vous_votre_in_new_texts():
    text = LISTEN_JS + _listen_markup() + "".join(_entry(k) for k in LISTEN_KEYS)
    assert not re.search(r"(?<!-)\b(vous|votre|vos|Vous|Votre)\b", text)    # « rendez-vous » n'est pas un vouvoiement


# ---------------------------------------------------------------- (9) mouvement réduit
def test_reduced_motion_covers_bar_sheet_and_menu():
    blocks = re.findall(r"@media \(prefers-reduced-motion: reduce\) \{[^@]*?\}\s*\}|@media \(prefers-reduced-motion: reduce\) \{[^\n]*\}", HTML)
    joined = "\n".join(blocks)
    for selector in ("#listen-bar", "#listen-sheet", "#attach-menu"):
        assert selector in joined, selector
    assert "animation: none" in joined


# ---------------------------------------------------------------- (10) rien d'écoute en local
def test_nothing_about_listening_is_stored_in_the_browser():
    assert not re.search(r"localStorage|writeLocal|sessionStorage", LISTEN_JS)


# ---------------------------------------------------------------- (11) rien d'existant retiré
@pytest.mark.parametrize("ident", ["feed", "orb", "text", "send", "stop", "mic", "attach", "file", "sheet", "open-settings",
                                   "new-chat", "state-word", "queue-count", "welcome", "suggestions",
                                   "grp-memory", "grp-actions", "grp-copilot", "fields-copilot", "advanced"])
def test_existing_ids_are_still_there(ident):
    assert 'id="%s"' % ident in HTML


@pytest.mark.parametrize("call", ["stopSpeaking", "listen", "stopListening", "getAppSettings", "setAppSetting",
                                  "getWakeState", "getPhoneAccess", "requestPhoneAccess", "expectFollowUp"])
def test_existing_native_calls_are_still_there(call):
    assert re.search(r'native(?:Call|Json)\("%s"|native\.%s\(' % (call, call), HTML), call


def test_attach_still_opens_the_file_picker_without_listen():
    assert '$("file").click()' in HTML


# ---------------------------------------------------------------- comportement des fonctions pures (node)
def _run_pure(expression: str):
    if NODE is None:
        pytest.skip("node absent")
    code = _between("// listen-pure:begin", "// listen-pure:end")
    script = "%s\nprocess.stdout.write(JSON.stringify(%s));" % (code, expression)
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True, timeout=30, check=True)
    return json.loads(out.stdout.decode("utf-8"))


def test_state_words():
    words = _run_pure('["ARMING","ROOM","CALL","CLOSING","IDLE","OFF","OFFERED","CONFIRM","CANCELLED"].map(listenStateWord)')
    assert words == ["Préparation de l'écoute…", "Écoute en cours", "Appel transcrit", "J'analyse ce que j'ai entendu…",
                     "", "", "", "", ""]


def test_meta_gives_duration_and_blocks_outside_the_live_region():
    assert _run_pure('listenMeta("ROOM", 720, 4)') == " · 12 min · 4 blocs envoyés"
    assert _run_pure('listenMeta("CALL", 180, 2)') == " · 3 min · 2 blocs envoyés"
    assert _run_pure('listenMeta("CALL", 200, 1)') == " · 3 min · 1 bloc envoyé"
    assert _run_pure('listenMeta("ROOM", 20, 0)') == " · moins d'1 min · 0 bloc envoyé"
    assert _run_pure('listenMeta("ARMING", 0, 0)') == ""
    assert _run_pure('listenMeta("CLOSING", 90, 3)') == ""


def test_card_line_with_and_without_duration():
    assert _run_pure('listenCardLine("appel", 1020, 3, 1)') == "Écoute · appel · 17 min · 3 propositions · 1 acceptée"
    assert _run_pure('listenCardLine("appel", null, 3, 0)') == "Écoute · appel · 3 propositions"
    assert _run_pure('listenCardLine("pièce", 600, 1, 1)') == "Écoute · pièce · 10 min · 1 proposition · 1 acceptée"
    assert _run_pure('listenCardLine("pièce", 600, 2, 2)') == "Écoute · pièce · 10 min · 2 propositions · 2 acceptées"
    assert _run_pure('listenCardLine("pièce", 600, 0, 0)') == "Écoute · pièce · 10 min · aucune proposition"


def test_action_labels():
    assert _run_pure('[{type:"timer"},{type:"alarm"},{type:"mail"},{type:"x"},null,"timer"].map(listenActionLabel)') == [
        "Lancer le minuteur", "Régler l'alarme", "Ouvrir le brouillon", "", "", ""]


def test_pure_block_touches_no_dom_and_no_bridge():
    code = _between("// listen-pure:begin", "// listen-pure:end")
    assert not re.search(r"document|window|native|\$\(", code)


# ---------------------------------------------------------------- 1.72 D1-b : relire ce qui est gardé de la séance
KEPT_NOTHING = "Rien n'est gardé de cette écoute."
KEPT_HOW = "Pour garder aussi le résumé 7 jours : Réglages → Écoute → « Ce qui est gardé »."
KEPT_FAIL = "Je n'arrive pas à relire ce qui est gardé. Réessaie."
KEPT_FOOT = "Les rappels, rendez-vous et mails acceptés ne sont pas ici : ils sont dans leur application."


def _function_body(name: str) -> str:
    start = LISTEN_JS.index(name)
    return LISTEN_JS[start:LISTEN_JS.index("\n  }\n", start) + 4]


def test_kept_view_empty_with_default_keep_gives_two_lines():
    assert _run_pure('listenKeptView({notes: [], keep: "acceptees"})') == {
        "summary": "", "entries": [], "lines": [KEPT_NOTHING, KEPT_HOW]}


def test_kept_view_empty_with_summary_kept_gives_one_line():
    assert _run_pure('listenKeptView({notes: [], keep: "resume_7j"})') == {
        "summary": "", "entries": [], "lines": [KEPT_NOTHING]}


def test_kept_view_gives_the_summary_then_notes_and_lists_in_order():
    answer = {"keep": "acceptees", "notes": [
        {"id": "n1", "kind": "resume", "title": "Budget voté", "items": [], "at": 1.0, "session": "0123456789abcdef"},
        {"id": "n2", "kind": "note", "title": "Appeler Paul", "items": [], "at": 2.0},
        {"id": "n3", "kind": "liste", "title": "Courses", "items": ["lait", "pain"], "at": 3.0}]}
    view = _run_pure("listenKeptView(%s)" % json.dumps(answer))
    assert view["summary"] == "Budget voté" and view["lines"] == []
    assert [(e["kind"], e["title"], e["items"]) for e in view["entries"]] == [
        ("note", "Appeler Paul", []), ("liste", "Courses", ["lait", "pain"])]


def test_kept_view_with_only_a_summary_has_no_empty_line():
    view = _run_pure('listenKeptView({keep: "resume_7j", notes: [{kind: "resume", title: "Court", items: []}]})')
    assert view == {"summary": "Court", "entries": [], "lines": []}


@pytest.mark.parametrize("answer", ["null", '"x"', "[]", "{}", '{keep: "acceptees"}', "{notes: []}", '{notes: {}, keep: "acceptees"}',
                                    '{error: "illisible"}', '{error: "session invalide"}', "{notes: [], keep: 3}"])
def test_kept_view_unreadable_answer_gives_the_failure_text(answer):   # R10 : serveur ancien, 4xx, 5xx
    assert _run_pure("listenKeptView(%s)" % answer) == {"summary": "", "entries": [], "lines": [KEPT_FAIL]}


def test_kept_view_ignores_malformed_entries():
    view = _run_pure('listenKeptView({keep: "acceptees", notes: [null, 3, {kind: "liste", title: 5, items: ["a", 1]}, {kind: "x", title: "y"}]})')
    assert [(e["kind"], e["title"], e["items"]) for e in view["entries"]] == [("liste", "5", ["a", "1"])]
    assert view["lines"] == []


def test_revoir_never_paints_result_gone():
    paint = _function_body("function listenPaintCard")
    assert "Résultat effacé" not in HTML and "lgone" not in LISTEN_JS
    assert 'el("button", "linkbtn lrev", "Revoir")' in paint
    assert "listenOpenKept(card)" in paint and "listenOpenResult(result)" in paint


def test_a_gone_card_keeps_its_revoir_button_and_goes_through_the_kept_route():
    paint = _function_body("function listenPaintCard")
    assert not re.search(r'dataset\.gone === "1"\) \{[^}]*return;', paint)       # plus de retour anticipé
    assert paint.index("dataset.gone") < paint.index("listenOpenKept(card)")


def test_kept_sheet_has_no_action_button_and_no_innerhtml():
    opener = _function_body("async function listenOpenKept")
    node = _function_body("function listenKeptNode")
    for body in (opener, node):
        assert "innerHTML" not in body and 'el("button"' not in body and "createElement" not in body and "onclick" not in body
    assert 'listen.mode = "kept"' in opener and "LISTEN_KINDS[" in opener and "listenKeptView(" in opener
    assert "textContent" not in node and "el(" in node


def test_kept_sheet_always_ends_with_the_apps_note_and_pure_block_holds_the_texts():
    code = _between("// listen-pure:begin", "// listen-pure:end")
    for text in (KEPT_NOTHING, KEPT_HOW, KEPT_FAIL):
        assert text in code
    assert KEPT_FOOT in _function_body("async function listenOpenKept") or KEPT_FOOT in code


def test_c4_a_late_kept_answer_never_covers_another_sheet():
    opener = _function_body("async function listenOpenKept")
    after = opener[opener.index("await api("):]
    guard = after[:after.index("return;") + 7]
    for condition in ("ticket !== listen.keptTicket", 'listen.mode === "confirm"', 'listen.mode === "result"',
                      '$("sheet").classList.contains("open")'):
        assert condition in guard, condition
    assert guard.index("ticket !== listen.keptTicket") < guard.index("return;") and guard.rstrip().endswith("return;")
    assert after.index("return;") < after.index("listenKeptView(") < after.index('listen.mode = "kept"')   # rien n'est posé avant le garde


def test_c4_a_new_result_or_confirmation_cancels_a_pending_kept_opening():
    for name in ("function listenOpenResult", "function listenShowConfirm"):
        body = _function_body(name)
        bump = "listen.keptTicket = (listen.keptTicket || 0) + 1;"
        assert bump in body, name
        head = body[:body.index(bump)]
        assert "return" not in head and "listen.mode =" not in head, name   # au tout début, avant tout retour anticipé


def test_kept_failure_never_leaves_the_sheet_blank():
    opener = _function_body("async function listenOpenKept")
    assert "try" in opener and "catch" in opener and "answer = null" in opener and "listenKeptView(answer || null)" in opener


# ---------------------------------------------------------------- relecture 1.36 lot 4 (P1 à P12) : décisions pures
def test_poll_is_wanted_whenever_the_app_is_not_idle():   # P1 : CONFIRM n'avait aucun sondage
    states = ["OFF", "IDLE", "OFFERED", "CONFIRM", "ARMING", "ROOM", "CALL", "CLOSING", "CANCELLED", ""]
    assert _run_pure("%s.map(listenPollWanted)" % json.dumps(states)) == [
        False, False, True, True, True, True, True, True, False, False]


def test_sub_line_is_armed_once_per_message():            # P2 : le minuteur repartait à chaque repeinture
    assert _run_pure('listenSubAction("", "", "")') == "none"
    assert _run_pure('listenSubAction("Mets le haut-parleur", "", "")') == "show"
    assert _run_pure('listenSubAction("Mets le haut-parleur", "Mets le haut-parleur", "")') == "keep"
    assert _run_pure('listenSubAction("Mets le haut-parleur", "Mets le haut-parleur", "Mets le haut-parleur")') == "none"
    assert _run_pure('listenSubAction("Autre", "Mets le haut-parleur", "Mets le haut-parleur")') == "show"


def test_idle_message_needs_a_page_action_or_a_transition():   # P3
    assert _run_pure('listenIdleMessage("", "vieux message", "", false)') is False                 # page recréée
    assert _run_pure('listenIdleMessage("IDLE", "vieux message", "", false)') is False             # message resté
    assert _run_pure('listenIdleMessage("IDLE", "Micro occupé", "", true)') is True                 # juste après un geste de la page
    assert _run_pure('listenIdleMessage("ARMING", "Micro occupé", "", false)') is True              # refus d'un démarrage
    assert _run_pure('listenIdleMessage("CALL", "Micro occupé", "Micro occupé", false)') is False   # déjà montré
    assert _run_pure('listenIdleMessage("ROOM", "", "", true)') is False


def test_a_new_session_forgets_the_previous_duration():    # P6
    assert _run_pure('["ARMING","CONFIRM","OFFERED"].map((s) => listenFreshSession("IDLE", s))') == [True, True, True]
    assert _run_pure('listenFreshSession("IDLE", "ROOM")') is True
    assert _run_pure('listenFreshSession("", "CALL")') is True
    assert _run_pure('listenFreshSession("ARMING", "ROOM")') is False
    assert _run_pure('listenFreshSession("ROOM", "ROOM")') is False
    assert _run_pure('listenFreshSession("CLOSING", "IDLE")') is False


def test_cleared_line_waits_for_idle_or_cancelled():       # P5
    assert _run_pure('listenClearedLine(true, "ROOM", "ROOM")') is False
    assert _run_pure('listenClearedLine(true, "ROOM", "IDLE")') is True
    assert _run_pure('listenClearedLine(true, "CLOSING", "CANCELLED")') is True
    assert _run_pure('listenClearedLine(false, "CLOSING", "CANCELLED")') is True                    # effacé ailleurs
    assert _run_pure('listenClearedLine(false, "ROOM", "IDLE")') is False
    assert _run_pure('listenClearedLine(false, "CANCELLED", "CANCELLED")') is False


def test_menu_entry_hidden_during_a_call_or_a_session():   # S9
    assert _run_pure('listenCanStart({state: "IDLE", call: false})') is True
    assert _run_pure('listenCanStart({state: "IDLE", call: true})') is False
    assert _run_pure('listenCanStart({state: "CALL", call: true})') is False
    assert _run_pure('listenCanStart({state: "ROOM", call: false})') is False
    assert _run_pure('listenCanStart({state: "CONFIRM", call: false})') is False


# ---------------------------------------------------------------- structure : ce que les tests d'origine ne vérifiaient pas
def test_every_page_action_pulls_the_state_again():        # P1 : startListen rend toujours true
    for name in ("startListen", "confirmListen", "stopListen", "cancelListen"):
        assert re.search(r'listenCall\("%s"[^)]*\);?[^\n]*\n?[^\n]*listenPullSoon\(\)|listenAct\("%s"' % (name, name), LISTEN_JS), name
    assert "function listenPullSoon" in LISTEN_JS
    assert all(delay in LISTEN_JS[LISTEN_JS.index("function listenPullSoon"):][:400] for delay in ("300", "1000", "2000"))


def test_poll_runs_in_every_active_state_not_only_with_the_bar():
    apply = LISTEN_JS[LISTEN_JS.index("function listenApply"):][:2600]
    assert "listenPollWanted(state)" in apply and "listenStartPoll()" in apply


def test_card_keeps_its_own_session_and_old_cards_are_marked_gone():   # P4
    assert "dataset.session" in LISTEN_JS
    take = LISTEN_JS[LISTEN_JS.index("function listenTakeResult"):][:1100]
    assert "previous" in take and "gone" in take
    paint = LISTEN_JS[LISTEN_JS.index("function listenPaintCard"):][:1500]
    assert "card.dataset.session" in paint


def test_clear_needs_two_presses_and_the_second_cancels():  # faiblesse 3 des tests d'origine
    press = LISTEN_JS[LISTEN_JS.index("function listenClearPress"):][:600]
    assert press.index("clearArmed") < press.index('"cancelListen"')
    assert "3000" in press


def test_buttons_are_released_without_an_answer():          # P9
    choose = LISTEN_JS[LISTEN_JS.index("const choose"):][:900]
    assert "10000" in choose and "refuse.disabled = false" in choose and "accept.disabled = false" in choose


def test_closing_the_settings_pulls_the_state():            # P7
    close = HTML[HTML.index("function closeSheet"):][:200]
    assert "listenPull" in close


def test_help_texts_do_not_lie_about_the_default_mode():    # P11
    assert "Il n'écoute que si tu le lui demandes." not in HTML
    start = _entry("mute_listen_start")
    assert "notification" in start and "case" in start


def test_service_false_has_its_own_text():                  # P12
    assert "L'écoute n'est pas prête, rouvre la page dans un instant." in HTML
    assert re.search(r'id="listen-notready"', HTML)


def test_card_has_a_name_and_focus_is_not_sent_to_the_input():   # P10 (c) et (d)
    card = LISTEN_JS[LISTEN_JS.index("function listenAddCard"):][:500]
    assert "aria-label" in card
    back = LISTEN_JS[LISTEN_JS.index("function returnFocus"):][:400]
    assert "input.focus()" not in back


def test_the_state_word_is_written_after_the_bar_appears():  # P10 (a)
    paint = LISTEN_JS[LISTEN_JS.index("function listenPaintBar"):][:900]
    assert "setTimeout" in paint and "listen-word" in paint


def test_call_guard_and_availability_guard_are_really_there():   # faiblesses 1 et 5 des tests d'origine
    call = LISTEN_JS[LISTEN_JS.index("function listenCall"):][:200]
    assert "if (!listenOk()) return undefined;" in call
    available = HTML[HTML.index("function fieldAvailable"):][:900]
    assert "listenUsable()" in available
