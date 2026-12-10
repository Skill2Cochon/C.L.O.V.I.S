"""Lot 4 P2 (spec v2-lot4 §5) : textes de la page au nom choisi, panneau Connexions, version lue, clé par fournisseur.

Lecture de clovis/ui/index.html comme un texte, confrontée aux contrats du serveur (providers.py, access.py). Le rendu
réel (Chromium sans affichage, « Jarvis » puis « Alba ») est vérifié à part, avec Playwright."""
import re
from pathlib import Path

import pytest

from clovis import access, providers

HTML = (Path(__file__).parent.parent / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
OB_START = HTML.index("window.clovisOnboarding = (() => {")
MAIN = HTML[HTML.index("</script>", OB_START):]
BODY = HTML[HTML.index("<body"):OB_START]

# Comptes après P1 (avant P2) : aucun identifiant, aucune route, aucun appel au pont ne doit disparaître.
IDS_P1 = 118
APIS_P1 = {"/api/chat", "/api/config", "/api/confirm", "/api/events", "/api/llm/key", "/api/llm/test", "/api/reset",
           "/api/settings", "/api/stop", "/api/upload",
           "/api/style"}   # 1.35 ; 1.63 : /api/self et /api/style/examples ne sont plus appelés par la page
# 1.48 : routes et identifiants ajoutés par le cahier (L1, L2, L5, L6, L7, L8, L9)
APIS_148 = {"/api/packages", "/api/notifications/ledger", "/api/listen/undo", "/api/google/status", "/api/google/connect",
            "/api/google/disconnect", "/api/google/mail/log", "/api/google/mail/undo"}
IDS_148 = set("power-line pending-card pending-text pending-read grp-notifs notif-search notif-system notif-state notif-error notif-list ledger-box ledger-filter ledger-counts ledger-expired ledger-error ledger-list ledger-refresh sum-notifs google-box google-state google-form google-client-id google-client-secret google-connect google-disconnect google-error google-log-box google-log speaker-box speaker-state speaker-learn speaker-forget".split())
IDS_149 = {"google-easy", "google-builtin", "google-own"}   # 1.49 : connexion Google en un bouton
IDS_151 = {"topo-box", "topo-state", "topo-drive", "topo-drivefile", "topo-error", "grp-topo", "fields-topo"}   # 1.51 : topo du matin
APIS_151 = {"/api/google/drive/connect", "/api/google/drivefile/connect", "/api/topo/state"}
NEW_IDS = {"app-version", "llm-box", "llm-choice", "llm-warn", "llm-provider", "llm-line", "llm-custom", "llm-base",
           "llm-base-err", "llm-model", "llm-page-row", "llm-page", "key-label", "key-hint", "llm-test", "key-try",
           "llm-use", "key-result", "llm-sent"}


def _main_fn(name: str) -> str:
    start = MAIN.index(name)
    return MAIN[start:MAIN.index("\n  }\n", start)]


@pytest.mark.unit
def test_static_clovis_words_are_all_rewritten_at_display():
    # Hors de l'accueil, chaque « Jarvis » fixe du HTML est soit un nœud data-an, soit un attribut réécrit par applyNames,
    # soit un texte réécrit par renderWakeTexts.
    plain = re.sub(r"<span data-an>Clovis</span>|<h1 data-an>Clovis</h1>", "", BODY)
    left = re.findall(r"[^\n]*\bClovis\b[^\n]*", plain)
    allowed = ('aria-label="Parler à Clovis"', 'placeholder="Écris à Clovis…"', 'id="follow-up-hint"', 'id="copilot-hint"',
               '<div class="about">Clovis</div>')   # nom de l'app (fiche « À propos »), pas le nom réglable
    assert all(any(a in line for a in allowed) for line in left), left
    apply = _main_fn("function applyNames()")
    for needle in ('document.title = assistantName', 'querySelectorAll("[data-an]")', 'orb.setAttribute("aria-label"',
                   '$("mic").setAttribute("aria-label"', "input.placeholder", 'input.setAttribute("aria-label"',
                   "renderWakeTexts()"):
        assert needle in apply, needle


@pytest.mark.unit
def test_script_texts_take_the_chosen_name():
    for literal in ('"Clovis parle…"', '"Clovis réfléchit…"', '"Clovis est arrêté', '"Clovis ne répond pas',
                    '"Hey Jarvis" : "Clovis"', "Ouvre Clovis depuis Termux", 'en.word = en.target === "presence" ? "parle" : "Jarvis"'):
        assert literal not in MAIN, literal
    assert "const unpaired = () =>" in MAIN and "UNPAIRED" not in MAIN
    # Réglages : libellés, choix, aides et résumés passent tous par withName.
    for build in ("function buildEnum", "function buildInt", "function buildBool", "function buildList"):
        assert "withName(def.label, nameOf(def))" in _main_fn(build), build
    assert 'withName(def.hint, nameOf(def))' in MAIN
    assert "withName(def.choices[value], nameOf(def))" in _main_fn("function choiceLabel")


@pytest.mark.unit
def test_name_defaults_to_clovis_and_never_trusts_a_bad_value():
    assert 'let assistantName = "Clovis", wakeName = "Jarvis"' in MAIN
    assert "const NAME_RE = /^[A-Za-zÀ-ÖØ-öø-ÿ]{2,20}$/;" in MAIN
    names = _main_fn("function setNames")
    assert 'picked = server || app' in names and 'picked.toLowerCase() !== "jarvis" ? picked : "Clovis"' in names
    assert 'app || server || "Jarvis"' in names
    assert "textContent = assistantName" in MAIN and "innerHTML" not in _main_fn("function applyNames()")


@pytest.mark.unit
def test_connections_panel_lists_the_twelve_accesses_with_label_and_role():
    table = HTML[HTML.index("const PERMS = ["):HTML.index("];", HTML.index("const PERMS = ["))]
    assert re.findall(r'\{ id: "(\w+)", title: "[^"]+", role: "[^"]+"', table) == list(access.ACCESS_IDS)
    assert "catalog = Object.freeze({ providers: frozenRows(PROVIDERS), perms: frozenRows(PERMS)" in HTML
    assert "return Object.freeze({ attach, catalog });" in HTML
    assert "catalog.perms || []).map((p) => [p.id, [p.title, p.role]])" in MAIN
    # 1.67 : plus de panneau dans Connexions ; la ligne « À accorder : … » de « Ce que je sais faire » nomme l'accès (jamais l'id brut)
    assert "PHONE_ACCESS[a] ? PHONE_ACCESS[a][0] : a" in MAIN and "renderPhoneAccess" not in MAIN


@pytest.mark.unit
def test_app_version_comes_from_get_app_version_and_the_server_number():
    version = _main_fn("function renderVersion")
    assert "appVersion()" in version and "versionText(info, serverVersion)" in version
    assert 'nativeJson("getAppVersion", null)' in MAIN
    assert 'setSummary("apropos", aboutSummary(version, serverVersion));' in MAIN   # 1.66 : montre aussi l'écart


@pytest.mark.unit
def test_provider_field_uses_the_onboarding_routes_and_order():
    assert "const PROVIDERS = (catalog && catalog.providers) || [];" in MAIN
    table = HTML[HTML.index("const PROVIDERS = ["):HTML.index("];", HTML.index("const PROVIDERS = ["))]
    order = re.findall(r'\{ id: "(\w+)", name: "[^"]+", line:', table)
    assert order == list(providers.DISPLAY_ORDER)
    send = _main_fn("async function sendKey")
    assert 'api("/api/llm/key", body)' in send and 'body.key = "";' in send
    assert 'api("/api/llm/test", custom ? { provider: p.id, model:' in _main_fn("async function tryKey")
    assert '{ deepseek_key: typed }' in _main_fn("async function saveKey")   # ancien serveur : comme avant
    assert 'const activeProvider = () => String((serverSettings && serverSettings.llm_provider) || "deepseek");' in MAIN


@pytest.mark.unit
def test_the_key_never_stays_in_the_dom_or_the_page_state():
    take = _main_fn("function takeKey")
    assert 'field.value = "";' in take
    for fn in ("async function tryKey", "async function saveKey"):
        body = _main_fn(fn)
        assert "takeKey()" in body and body.index("takeKey()") < body.index("await"), fn
    assert not re.search(r"llm\s*=\s*Object\.assign\([^;]*\bkey\b", MAIN)
    assert not re.search(r"(localStorage\.setItem|writeLocal)\([^)]*(typed|key)\b", MAIN)
    assert not re.search(r"console\.(log|warn|error|info|debug)", MAIN)
    change = MAIN[MAIN.index('$("llm-provider").onchange'):MAIN.index("};", MAIN.index('$("llm-provider").onchange'))]
    assert '$("key").value = "";' in change   # une clé tapée pour un fournisseur ne part jamais chez un autre
    assert '<input id="key" type="password"' in HTML


@pytest.mark.unit
def test_provider_is_switched_only_after_a_valid_test_and_warning_uses_the_name():
    use = _main_fn("async function useProvider")
    assert 'if (llm.codes[p.id] !== "ok" || llm.busy) return;' in use
    assert '"/api/config", patch' in use and "patch.llm_model = p.model" in use
    assert "+ assistantName + \" consomme davantage quand il agit sur l'écran ou que le copilote est actif.\"" in MAIN


# Accueil v2 (1.61) : routes du second accueil et verrou de l'essai, ajoutées par la page.
APIS_161 = {"/api/intro", "/api/intro/shown", "/api/intro/decide", "/api/intro/ask", "/api/intro/reduced_later", "/api/onboarding/trial"}


@pytest.mark.unit
def test_nothing_was_removed_by_p2():
    ids = set(re.findall(r'\bid="([^"]+)"', HTML))
    assert len(ids) == IDS_P1 + len(NEW_IDS) + 3 + 18 + 1 + len(IDS_148) + len(IDS_149) + len(IDS_151) + 7 - 3 + 2 + 4 - 1 - 10 + 2 + 2 + 1 + 5 + 5 + 17 + 9 + 8 and NEW_IDS <= ids and IDS_148 <= ids and IDS_149 <= ids and IDS_151 <= ids   # 2.15 : + 8 (aura-*) ; 2.14 : + 9 (home-cast-*) ; 2.4 : + 5 (topo-play-now, topo-redo, stt-dl-row, stt-dl-btn, stt-dl-prog) ; 2.10 : + 17 (topo en cartes : open-brief, topo-brief-sheet, tb-*) ; 2.0 : + 5 (google-profile, google-extras, google-extras-list, open-updates, open-privacy) ; 1.88 : + 1 (open-licenses) ; 1.67 : - 10 (access-*, phone-access-*, reset, save, cap-wifi), + 2 (notif-read, fields-speaker) ; 1.60 : 7 identifiants du mini-lecteur (audio-bar, -label, -time, -toggle, -stop, -fill, -note) ; 1.49 : bouton Google intégré ; 1.35 : grp-style, fields-style, style-box ; 1.36 lot 4 : 18 identifiants de l'écoute (dont listen-notready) ; annuler l'accueil : ob-cancel
    assert APIS_P1 | APIS_148 | APIS_151 | {"/api/audio/control"} | APIS_161 | {"/api/style/forget", "/api/listen/notes", "/api/lang", "/api/google/profile", "/api/google/extra/connect", "/api/google/extra/disconnect", "/api/home/cast/devices", "/api/home/cast/scan", "/api/topo/play_now", "/api/topo/brief"} == set(re.findall(r'["\'](/api/[a-z/_]+)', HTML))
    assert "getAppVersion" in set(re.findall(r'native(?:Call|Json)\("([A-Za-z]+)"', HTML))
