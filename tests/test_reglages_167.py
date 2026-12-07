"""1.67 : doublons des Réglages retirés (notes internes, D1 à D14), sur la page assemblée.

Statique : identifiants, vues, textes. Logique pure (lecteur d'accès, comptage du sous-titre, états de clé, définition de
« relié »/« Drive ») : exécutée dans node à partir des blocs de la page. Rien n'est ajouté aux Réglages."""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest
from _page_fr import NODE_I18N_STUB

from clovis import access

HTML = (Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
OB_START = HTML.index("window.clovisOnboarding = (() => {")
OB = HTML[OB_START:HTML.index("</script>", OB_START)]
MAIN = HTML[HTML.index("</script>", OB_START):]
NODE = shutil.which("node")


def _view(name: str) -> str:
    start = HTML.index('<section class="view" data-view="%s"' % name)
    return HTML[start:HTML.index("</section>", start)]


def _cut(text: str, begin: str, end: str) -> str:
    start = text.index(begin)
    return text[start:text.index(end, start)]


def _node(script: str):
    if NODE is None:
        pytest.skip("node absent")
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True, timeout=30)
    assert out.returncode == 0, out.stderr.decode("utf-8", "replace")
    return json.loads(out.stdout.decode("utf-8"))


CAP = _cut(MAIN, "// --- page « Ce que je sais faire »", "renderWelcome();\n  renderWakeTexts();")


# ---------------------------------------------------------------- R1 : les autorisations ne vivent que dans « Ce que je sais faire »
def test_r1_access_panels_are_gone_from_connexions_and_the_page():
    for ident in ("access-box", "access-state", "access-open", "access-restricted", "access-details", "phone-access-box", "phone-access-list"):
        assert 'id="%s"' % ident not in HTML, ident
    for dead in ("renderPhoneAccess", "renderAccess", "loadPhoneAccess", "phoneAccessAvailable"):
        assert dead not in MAIN, dead
    connexions = _view("connexions")
    assert 'id="screen-hint-box"' in connexions and 'id="google-box"' in connexions and "Autorisations du téléphone" not in connexions


def test_r1_connexions_subtitle_no_longer_mentions_notifications():
    assert "notifications à accorder" not in HTML


def test_r1_the_twelve_accesses_are_all_in_the_capabilities():
    table = CAP[CAP.index("const CAP_ACCESS"):CAP.index("const CAP_MISSING_SHOWN")]
    carried = set(re.findall(r'"(\w+)"', table))
    assert set(access.ACCESS_IDS) <= carried
    assert '["hear", "M\'entendre"]' in CAP and '["restricted", "Paramètres restreints d\'Android"]' in CAP
    assert 'blocked: "Bloquée"' in CAP and "Ouvrir la fiche de l'appli" in CAP and 'nativeCall("openAppDetails")' in CAP


def test_r1_contacts_row_names_the_missing_sub_accesses_and_one_android_link():
    assert 'CAP_MISSING_SHOWN = ["contacts", "hear"]' in CAP
    assert '"À accorder : "' in CAP
    assert "Toutes les autorisations dans Android" in CAP and CAP.count("Toutes les autorisations dans Android") == 1


def test_r1_phone_access_callback_redraws_the_capabilities_when_open():
    assert "onPhoneAccess: () => { redrawCapabilities(); }" in MAIN
    fn = _cut(MAIN, "function redrawCapabilities()", "async function capStates")
    assert 'data-view="savoir"' in fn and "renderCapabilities()" in fn and '$("sheet").classList.contains("open")' in fn


# ---------------------------------------------------------------- R2 + R11 : une seule définition de chaque chose
def test_r11_one_reader_of_phone_access_one_separation_one_local_storage():
    assert MAIN.count('nativeJson("getPhoneAccess"') == 1 and OB.count('nativeJson("getPhoneAccess"') == 1
    assert "const access = phoneAccess()" in CAP and "const a = phoneAccess();" in MAIN
    assert HTML.count("function separationWeak(") == 1 and HTML.count("function readLocal(") == 1 and HTML.count("function writeLocal(") == 1
    assert "const readLocal = catalog ? catalog.readLocal :" in MAIN and "const writeLocal = catalog ? catalog.writeLocal :" in MAIN
    assert "accessMap, separationWeak, readLocal, writeLocal, keyView });" in OB


def test_r11_one_table_of_key_states_feeds_the_four_displays():
    assert HTML.count("const KEY_TEXTS = {") == 1
    assert 'catalog ? catalog.keyView("label") : {}' in MAIN and 'catalog ? catalog.keyView("short") : {}' in MAIN
    assert 'const KEY_RESULTS = keyView("result");' in OB and 'const KEY_STATES = keyView("sentence");' in OB


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_r11_key_tables_keep_every_displayed_text():
    code = _cut(OB, "  const KEY_TEXTS", "  const KEY_PASS")
    got = _node(code + "\nprocess.stdout.write(JSON.stringify({r: keyView('result'), s: keyView('sentence'), l: keyView('label'), c: keyView('short')}));")
    assert got["r"] == {"ok": "Clé valide", "bad_key": "Clé refusée", "no_credit": "Crédit épuisé", "rate": "Trop de demandes",
                        "bad_model": "Modèle inconnu", "network": "Pas de réseau", "no_key": "Aucune clé enregistrée pour ce fournisseur"}
    assert got["s"] == {"ok": "Clé valide.", "bad_key": "Clé refusée. Vérifiez-la.",
                        "no_credit": "Ce compte n'a pas de crédit. Ajoutez-en chez {p}, puis réessayez.", "bad_model": "Modèle inconnu.",
                        "network": "Pas de réseau : je n'ai pas pu vérifier la clé. Continuez, ou réessayez avec du réseau.",
                        "rate": "Le service est saturé. Réessayez dans une minute.", "no_key": "Collez d'abord la clé."}
    assert got["l"] == {"ok": "Fonctionne", "bad_key": "Refusée", "no_credit": "Plus de crédit", "network": "Pas de réseau",
                        "rate": "Trop de demandes", "bad_model": "Modèle inconnu", "untested": "Pas encore testée"}
    assert got["c"] == {"ok": "clé qui fonctionne", "bad_key": "clé refusée", "no_credit": "plus de crédit", "network": "pas de réseau",
                        "rate": "trop de demandes", "bad_model": "modèle inconnu", "untested": "clé pas encore testée"}


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_r11_shared_access_reader_and_separation_with_node():
    code = _cut(OB, "  function readLocal(name, allowed, fallback)", "  // ---------- état lu")
    script = ("const localStorage = { getItem: (k) => ({ a: 'x', b: '' }[k] ?? null), setItem() {}, removeItem() {} };\n" + code + """
const items = { items: [{ id: 'mic', granted: true }, { id: 'sms_read', granted: false, blocked: true }, { id: 7 }, null] };
process.stdout.write(JSON.stringify({
  map: accessMap(items), none: accessMap(null), bad: accessMap({ items: 'x' }),
  weakInfo: separationWeak({ separation: 'faible' }, () => { throw new Error('ne doit pas lire'); }),
  okInfo: separationWeak({ separation: 'bonne' }, null),
  weakApp: separationWeak({}, () => ({ voiceprint_separation: 'faible' })), noApp: separationWeak({}, () => null), noReader: separationWeak(null),
  read1: readLocal('a'), read2: readLocal('a', ['x', 'y'], 'z'), read3: readLocal('a', ['y'], 'z'), read4: readLocal('zz', ['y'], 'z'), read5: readLocal('zz'),
}));""")
    out = _node(script)
    assert out["map"] == {"mic": {"granted": True, "blocked": False}, "sms_read": {"granted": False, "blocked": True}}
    assert out["none"] is None and out["bad"] is None
    assert out["weakInfo"] is True and out["okInfo"] is False and out["weakApp"] is True and out["noApp"] is False and out["noReader"] is False
    assert (out["read1"], out["read2"], out["read3"], out["read4"], out["read5"]) == ("x", "x", "z", "z", "")


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_r2_one_definition_of_linked_and_drive_with_node():
    code = _cut(MAIN, "// topo-pure:begin", "// topo-pure:end")
    out = _node(code + """
process.stdout.write(JSON.stringify([
  googleLinked({ connected: true }), googleLinked({ connected: false }), googleLinked(null), googleLinked({ email: 'x', linked: true }),
  googleDrive({ connected: true, services: { drive: true } }), googleDrive({ connected: true, services: {} }),
  googleDrive({ connected: false, services: { drive: true } }), googleDrive(null),
  topoView({ connected: true, services: { drive: true } }, null, 'on').text,
]));""")
    assert out[:8] == [True, False, False, False, True, False, False, False]
    assert out[8] == "Accès au Drive accordé."


# ---------------------------------------------------------------- R4 : lire les messages quand le copilote est coupé
def test_r4_notif_toggle_lives_in_notifications_with_a_fallback_in_voice():
    assert HTML.count('id="opt-notif"') == 1 and 'id="notif-read"' in _view("voix")   # emplacement de repli (Notifications masquée)
    assert "function placeNotifRead()" in MAIN and "notifsAvailable() ? $(\"grp-notifs\") : $(\"grp-voice\")" in MAIN
    assert "placeNotifRead();" in _cut(MAIN, "function renderNotifsPane()", "async function loadNotifApps")
    assert "cochées dans Copilote" not in HTML and "Seules les notifications des applis réglées sur « Annoncer » sont lues" in HTML
    assert "Ces deux interrupteurs" not in HTML


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_r4_copilot_subtitle_counts_announced_apps_with_node():
    v148 = _cut(MAIN, "// v148-pure:begin", "// v148-pure:end")
    block = _cut(MAIN, "// copilote167-pure:begin", "// copilote167-pure:end")
    out = _node(v148 + block + """
process.stdout.write(JSON.stringify([
  copilotAppCount({ notif_levels: { 'com.a.b': 'inform', 'com.c.d': 'important', 'com.e.f': 'silent', 'com.g.h': 'ignore', 'com.i.j': 'zzz' }, copilot_apps: ['x', 'y', 'z'] }),
  copilotAppCount({ notif_levels: {}, copilot_apps: ['x'] }),
  copilotAppCount({ copilot_apps: ['x', 'y'] }), copilotAppCount({}), copilotAppCount(null),
]));""")
    assert out == [2, 0, 2, None, None]
    assert "copilotAppCount(srv)" in MAIN and "srv.copilot_apps.length" not in _cut(MAIN, "function renderSummaries()", 'setSummary("modele"')


# ---------------------------------------------------------------- R7 : plus de bouton Enregistrer ni de barre du bas
def test_r7_no_save_or_reset_button_and_no_false_text():
    for ident in ("save", "reset", "sheet-actions"):
        assert 'id="%s"' % ident not in HTML and 'class="%s"' % ident not in HTML, ident
    assert 'id="new-chat"' in HTML and '$("new-chat").onclick = newConversation;' in MAIN
    assert '$("save")' not in MAIN and '$("reset")' not in MAIN
    for text in ("S'applique avec", "s'appliquent avec", "avec « Enregistrer »"):
        assert text not in HTML, text


def test_r7_try_key_and_enter_still_save_the_key():
    assert 'if (typed) { const sending = sendKey(p, typed);' in MAIN   # « Essayer la clé » enregistre la clé tapée
    assert "if (llmSupported()) tryKey(); else saveKey();" in MAIN        # Entrée : essai, ou enregistrement seul sur un ancien serveur
    assert "async function saveKey()" in MAIN


# ---------------------------------------------------------------- R9 : routines dans Actions
def test_r9_routines_are_in_the_actions_view():
    def group_of(key):
        start = MAIN.index('key: "%s"' % key)
        return MAIN[MAIN.rfind("{ group:", 0, start):start]
    for key in ("routines_mode", "routine_bonjour"):
        assert '{ group: "actions"' in group_of(key), key
    assert '{ group: "topo"' in group_of("topo_mode") and '{ group: "topo"' in group_of("topo_locked_voice")
    assert 'id="fields-actions"' in _view("actions") and 'id="fields-topo"' in _view("connexions")


# ---------------------------------------------------------------- R10 + R13 : réglage mort et libellé périmé
def test_r13_wifi_toggle_gone_and_backend_label_fixed():
    assert "cap-wifi" not in HTML and "stt_download_wifi_only" not in HTML and "téléchargement en Wi-Fi seulement" not in HTML
    assert 'app: "Application Clovis" }' in HTML and "Application Clovis (en développement)" not in HTML
    assert "encore en développement" not in HTML
    assert "startSttDownload" in HTML and "dictation-state" in HTML   # la ligne de téléchargement reste


# ---------------------------------------------------------------- R3 : voix, version minimale
def test_r3_two_distinct_voice_buttons_and_the_check_setting_above_its_button():
    eveil = _view("eveil")
    assert ">Apprendre ma voix pour le mot d'éveil<" in eveil and ">Apprendre ma voix pour la vérification<" in eveil
    assert ">Apprendre ma voix<" not in eveil
    assert eveil.index('id="fields-speaker"') < eveil.index('id="speaker-learn"') and eveil.index('id="speaker-box"') < eveil.index('id="fields-speaker"')
    assert 'into: "speaker"' in MAIN and "speaker: speakerFieldHome()" in MAIN
    assert 'key: "speaker_check"' in MAIN and "bouton juste en dessous" in MAIN


# ---------------------------------------------------------------- R12 : textes
def test_r12_google_sentence_once_and_capabilities_in_the_second_person():
    assert HTML.count("range les publicités de ta boîte Gmail et lit ton agenda") == 1
    rows = CAP[CAP.index("const CAP_ROWS"):CAP.index("const CAP_ACCESS")]
    assert not re.search(r"\b(vous|votre|vos)\b", rows, re.I)
    assert "pour toi. Rien ici n'est obligatoire." in _view("savoir") and "vous" not in _view("savoir")


# ---------------------------------------------------------------- ce qui doit rester
def test_the_pc_line_stays_visible_as_in_development():
    assert '["pc", "Mon PC"]' in CAP and 'id === "pc" ? "dev"' in CAP
    assert 'dev: "En développement"' in CAP and 'row.state === "dev" ? " dim"' in CAP


def test_no_new_entry_in_the_settings_list_and_no_edit_of_the_assembled_page_by_hand():
    cats = re.findall(r'data-cat="(\w+)"', _cut(HTML, 'data-view="main"', "</details>"))
    assert cats == ["savoir", "apparence", "assistant", "voix", "eveil", "copilote", "notifs", "ecoute", "modele", "connexions",
                    "memoire", "actions", "accords", "apropos"]


# ================================================================ relecture adverse : essais qui EXÉCUTENT la page dans node
FAKE_DOM = r"""
class N {
  constructor(tag) { this.tag = tag; this.children = []; this.dataset = {}; this.className = ""; this.textContent = ""; this.hidden = false;
    this.attrs = {}; this.onclick = null; this.value = ""; this.listeners = {}; this.classList = { contains: () => true }; }
  get childElementCount() { return this.children.length; }
  append(...c) { this.children.push(...c); } appendChild(c) { this.children.push(c); return c; }
  replaceChildren(...c) { this.children = c; } setAttribute(k, v) { this.attrs[k] = v; } removeAttribute(k) { delete this.attrs[k]; }
  addEventListener(name, fn) { this.listeners[name] = fn; }
  allText() { return this.textContent + this.children.map((c) => c.allText()).join("|"); }
}
const localStorage = { getItem: () => null, setItem() {}, removeItem() {} };
const nodes = {};
const node = (id) => nodes[id] || (nodes[id] = new N(id));
const $ = (id) => (id === "grp-speaker" ? null : node(id));
const document = { createElement: (tag) => new N(tag), querySelector: (q) => node("q:" + q),
  getElementById: $ };
const el = (tag, cls, text) => { const n = new N(tag); if (cls) n.className = cls; if (text !== undefined) n.textContent = text; return n; };
const withName = (t) => t;
const tick = () => new Promise((r) => setImmediate(r));
"""

OB_ACCESS = _cut(OB, "  // Les accès du téléphone, sous la forme", "  // L'empreinte du mot d'éveil")
OB_PERMS = _cut(OB, "  const PERMS = [", "  const PASSAGE")
ACCES_JS = _cut(MAIN, "// Autorisations (1.67)", "// --- version de l'app")
TOPO_PURE = _cut(MAIN, "// topo-pure:begin", "// topo-pure:end")
INTRO_JS = _cut(MAIN, "// --- second accueil (1.61", "renderWelcome();\n  renderWakeTexts();")

CAP_PRELUDE = FAKE_DOM + OB_PERMS + OB_ACCESS + r"""
const catalog = { perms: PERMS, accessMap };
let native = null, serverSettings = null, appSettings = null, confirmId = "", orb = { className: "" }, feed = null, prefs = {};
const google = { status: null };
const calls = { requested: [], details: 0, config: [] };
let SRV = {};
function nativeJson(name, fb) { return native && typeof native[name] === "function" ? JSON.parse(JSON.stringify(native[name]())) : fb; }
function nativeCall(name, ...a) {
  if (name === "requestPhoneAccess") calls.requested.push(a[0]);
  if (name === "openAppDetails") calls.details += 1;
  return native && typeof native[name] === "function" ? native[name](...a) : undefined;
}
async function api(path, body) {
  if (path === "/api/settings") return { settings: SRV };
  if (path.startsWith("/api/intro?")) return { items: [] };
  if (path === "/api/google/status") return { connected: false, services: {} };
  if (path === "/api/config") { calls.config.push(body); SRV = Object.assign({}, SRV, body); return { settings: SRV }; }
  return { ok: true };
}
function makeNative(spec) {
  const n = { requestPhoneAccess() {}, openAppDetails() {}, getVoiceprint: () => ({ enrolled: true }), getPresencePrint: () => ({ enrolled: true }),
    getSpeakerPrint: () => ({ learned: true, model: "present" }), getVoiceSettings: () => ({ voice: "x" }), getWakeState: () => ({ dictation: "Parakeet" }) };
  if (spec.items) n.getPhoneAccess = () => ({ items: spec.items });
  return n;
}
""" + TOPO_PURE + ACCES_JS + INTRO_JS + r"""
function snapshot() {
  const out = [];
  for (const row of node("cap-list").children) {
    if (row.className === "linkbtn") { out.push({ link: row.textContent }); continue; }
    out.push({ id: row.dataset.cap, label: row.children[0].textContent, state: row.children[1].textContent,
      buttons: row.children.filter((c) => c.className === "cap-btn").map((c) => c.textContent),
      hints: row.children.filter((c) => c.className === "hint").map((c) => c.textContent) });
  }
  return out;
}
const rowOf = (snap, id) => snap.find((r) => r.id === id);
const press = (id, label) => { const li = node("cap-list").children.find((c) => c.dataset && c.dataset.cap === id);
  const b = li.children.find((c) => c.className === "cap-btn" && (!label || c.textContent === label)); b.onclick(); };
"""

ALL_ACCESS = list(access.ACCESS_IDS)


def _caps(steps: str):
    script = CAP_PRELUDE + "\n(async () => {\n" + steps + "\n})().then((o) => process.stdout.write(JSON.stringify(o)), (e) => { process.stderr.write(String(e && e.stack || e)); process.exit(3); });"
    return _node(script)


def _items(granted, blocked=frozenset()):
    return [{"id": i, "granted": i in granted, "blocked": i in blocked} for i in ALL_ACCESS]


def _perms():
    rows = re.findall(r'\{ id: "(\w+)", title: "([^"]+)"', OB[OB.index("const PERMS = ["):])
    return [{"id": i, "title": t} for i, t in rows[:12]]


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_node_capabilities_with_unreadable_access_hide_the_dead_rows_and_keep_the_restricted_hint():   # constats 5 et 6
    out = _caps("""
native = makeNative({}); serverSettings = {}; appSettings = { notification_access: false };
await renderCapabilities(); const closed = snapshot();
appSettings = { notification_access: true };
await renderCapabilities(); const granted = snapshot();
return { closed, granted };""")
    ids = [r.get("id") for r in out["closed"]]
    assert "hear" not in ids and "restricted" not in ids and "notifications" in ids
    notif = [r for r in out["closed"] if r.get("id") == "notifications"][0]
    assert notif["state"] == "À faire" and "Interrupteur grisé : Infos de l'appli → ⋮ → Autoriser les paramètres restreints." in notif["hints"]
    ok = [r for r in out["granted"] if r.get("id") == "notifications"][0]
    assert ok["state"] == "Prêt" and ok["hints"] == []


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_node_capabilities_with_partial_access_name_what_is_missing():
    out = _caps("""
native = makeNative({ items: %s }); serverSettings = {};
await renderCapabilities(); const snap = snapshot();
for (const id of ["hear", "contacts", "restricted"]) press(id);
return { snap, calls };""" % json.dumps(_items({"mic", "contacts"}, {"restricted"})))
    snap = {r.get("id"): r for r in out["snap"]}
    assert snap["hear"]["state"] == "À faire" and snap["hear"]["hints"] == ["À accorder : Notifications de l'app."]
    assert snap["contacts"]["hints"] == ["À accorder : Journal d'appels, Lecture des SMS, Envoi de SMS, Appels."]
    assert snap["restricted"]["state"] == "Bloquée" and snap["restricted"]["buttons"] == ["Ouvrir la fiche de l'appli"]
    assert snap["notifications"]["hints"] == []   # accès lisibles : pas de consigne de l'ancienne app
    assert out["calls"]["requested"] == ["post_notifications", "call_log"] and out["calls"]["details"] == 1
    assert out["snap"][-1] == {"link": "Toutes les autorisations dans Android"}


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_node_capabilities_with_every_access_granted_are_ready():
    out = _caps("""
native = makeNative({ items: %s }); serverSettings = {};
await renderCapabilities(); return snapshot();""" % json.dumps(_items(set(ALL_ACCESS))))
    states = {r["id"]: r["state"] for r in out if "id" in r}
    for rid in ("notifications", "accessibility", "restricted", "contacts", "hear", "assistant_role", "battery"):
        assert states[rid] == "Prêt", rid
    assert all(r["hints"] == [] for r in out if r.get("id") in ("hear", "contacts", "restricted"))


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_node_every_one_of_the_twelve_accesses_has_a_button_or_a_state():
    out = _caps("""
native = makeNative({ items: %s }); serverSettings = {};
await renderCapabilities(); return snapshot();""" % json.dumps(_items(set(), {"restricted"})))
    by_id = {r["id"]: r for r in out if "id" in r}
    shown = " ".join(" ".join(r["hints"]) for r in by_id.values())
    row_of = {"mic": "hear", "post_notifications": "hear", "contacts": "contacts", "call_log": "contacts", "sms_read": "contacts",
              "sms_send": "contacts", "call": "contacts", "notifications": "notifications", "accessibility": "accessibility",
              "restricted": "restricted", "assistant_role": "assistant_role", "battery": "battery"}
    assert set(row_of) == set(ALL_ACCESS)
    titles = {p["id"]: p["title"] for p in _perms()}
    for ident, rid in row_of.items():
        row = by_id[rid]
        assert row["buttons"], (ident, "aucun bouton sur la ligne " + rid)
        if rid in ("hear", "contacts"):
            assert titles[ident] in shown, ident          # le sous-accès est nommé
        else:
            assert row["state"] in ("À faire", "Bloquée"), ident


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_node_rallumer_then_redraw_leaves_the_off_state():   # constat 1
    out = _caps("""
native = makeNative({ items: %s }); serverSettings = { topo_mode: "off", notes_mode: "off", routines_mode: "off", style_mode: "off" }; SRV = serverSettings;
await renderCapabilities(); const before = snapshot();
const rallumer = async (id) => { press(id, "Rallumer"); for (let i = 0; i < 12; i++) await tick(); };
const frozen = serverSettings;
for (const id of ["topo", "routines", "style", "notes"]) await rallumer(id);
const after = snapshot();
return { before, after, saved: serverSettings, frozenKept: frozen.topo_mode, config: calls.config };""" % json.dumps(_items(set(ALL_ACCESS))))
    state = lambda snap, i: [r for r in snap if r.get("id") == i][0]["state"]
    for i in ("topo", "routines", "style", "notes"):
        assert state(out["before"], i) == "Éteint", i
        assert state(out["after"], i) != "Éteint", i
    assert out["saved"]["topo_mode"] == "on" and out["saved"]["style_mode"] == "exemples"
    assert out["frozenKept"] == "off"          # copie neuve : l'ancien objet n'est pas modifié
    assert {"topo_mode": "on"} in out["config"]


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_node_a_refused_write_keeps_the_settings_and_the_row_off():
    out = _caps("""
serverSettings = { notes_mode: "off" }; SRV = serverSettings;
const api0 = api; api = async (p, b) => (p === "/api/config" ? { error: "refus" } : api0(p, b));
await reglage("notes_mode", "on"); return serverSettings;""")
    assert out == {"notes_mode": "off"}


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_node_reglage_without_settings_in_memory_does_not_invent_them():
    out = _caps("""serverSettings = null; await reglage("topo_mode", "on"); return serverSettings;""")
    assert out is None


# ---------------------------------------------------------------- constat 3 : clé enregistrée aussi au « change » sur un ancien serveur
KEY_JS = _cut(MAIN, "  const PROVIDERS = (catalog", '  $("key").addEventListener("keydown"')
KEY_END = MAIN[MAIN.index('  $("key").addEventListener("keydown"'):]
KEY_END = KEY_END[:KEY_END.index("\n") + 1]


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_node_old_server_key_is_saved_on_change_and_never_on_a_modern_server():
    prelude = FAKE_DOM + r"""
let serverSettings = null, serverSchema = null;
const calls = []; const added = [];
async function api(path, body) { calls.push({ path, body: Object.assign({}, body) }); return { ok: true }; }
const add = (cls, text) => added.push(text); const unpaired = () => "x"; const renderSummaries = () => {}; const nativeCall = () => {};
const writeSetting = async () => {}; const catalog = CATALOG;
"""

    def run(catalog, settings, schema, typed):
        script = prelude.replace("CATALOG", catalog) + KEY_JS + KEY_END + """
serverSettings = %s; serverSchema = %s;
(async () => {
  node("key").value = %s; node("key").listeners.change(); await tick(); await tick();
  process.stdout.write(JSON.stringify({ calls, left: node("key").value }));
})();""" % (settings, schema, json.dumps(typed))
        return _node(script)
    old = run("null", "null", "null", "sk-old")
    assert old["calls"] == [{"path": "/api/config", "body": {"deepseek_key": "sk-old"}}] and old["left"] == ""
    assert run("null", "null", "null", "  ")["calls"] == []     # champ vide : rien n'est envoyé
    providers = '{ providers: [{ id: "deepseek", name: "DeepSeek", model: "m", country: "Chine", line: "l", page: "" }], results: {}, keyView: () => ({}) }'
    modern = run(providers, '{ llm_provider: "deepseek", llm_backup: [] }', "{ llm_provider: {} }", "sk-new")
    assert modern["calls"] == []    # serveur moderne : « Essayer la clé » enregistre, le change ne fait rien


def test_the_key_field_asks_for_a_done_key_on_android():
    assert re.search(r'<input id="key" type="password" enterkeyhint="done"', HTML)


# ---------------------------------------------------------------- constat 4 : speaker_check atteignable boîte masquée
CHAMPS_JS = _cut(MAIN, "  const APP_LABELS", "    renderSummaries();\n  }\n\n") + "    renderSummaries();\n  }\n"


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_node_speaker_check_moves_to_wake_when_the_speaker_box_is_hidden():
    prelude = FAKE_DOM.replace(FAKE_DOM[FAKE_DOM.index("const el ="):FAKE_DOM.index("const withName")], "") + r"""
let wakeName = "Jarvis", assistantName = "Clovis"; let box = true;
let native = { getAppSettings: () => ({}), setAppSetting: () => true };
const nativeJson = () => null, nativeCall = () => true, api = async () => ({}), listenUsable = () => false;
const speakerBoxShown = () => box;
const [renderListenSection, renderTopo, renderLegacy, renderNotifsPane, renderLlm, renderStyleExamples, renderCategories, renderSummaries] = Array(8).fill(() => {});
const [applyWakePhrase, listenSettingsSaved, unpaired] = Array(3).fill(() => {});
let confirmMode = null, followUpMode = null, copilotMode = null; const WAKE_FORM_OF = {};
"""
    script = prelude + CHAMPS_JS + """
appSettings = { speaker_check: false, schema: {} }; serverSettings = {}; serverSchema = {};
const where = () => ({ speaker: node("fields-speaker").allText().includes("Vérifier que c'est ma voix"), wake: node("fields-wake").allText().includes("Vérifier que c'est ma voix"),
  wakeGroupHidden: node("grp-wake").hidden });
box = true; renderSettings(); const shown = where();
box = false; renderSettings(); const hidden = where();
box = true; renderSettings(); const back = where();
process.stdout.write(JSON.stringify({ shown, hidden, back }));"""
    out = _node(script)
    assert out["shown"] == {"speaker": True, "wake": False, "wakeGroupHidden": True}
    assert out["hidden"] == {"speaker": False, "wake": True, "wakeGroupHidden": False}
    assert out["back"] == out["shown"]     # pas de reste après un retour


# ---------------------------------------------------------------- constat 2 : la page vit sans le bloc de l'accueil
MAIN_JS = HTML[HTML.index("<script>", OB_START + len(OB)) + len("<script>"):]
MAIN_JS = MAIN_JS[:MAIN_JS.index("</script>")]

LOAD_HARNESS = r"""
const vm = require("vm");
const fs = require("fs");
const handler = (name) => ({
  get(t, p) { if (p === Symbol.toPrimitive) return () => ""; if (p === Symbol.iterator) return function* () {}; if (p === "then") return undefined;
    if (p === "length") return 0; if (p === "classList") return { contains: () => false, add() {}, remove() {}, toggle() {} };
    if (p === "style" || p === "dataset") return new Proxy({}, { get: () => "", set: () => true });
    return stub(name + "." + String(p)); },
  set() { return true; }, apply() { return stub(name + "()"); }, construct() { return stub(name + "new"); },
});
function stub(name) { return new Proxy(function () {}, handler(name)); }
const store = {};
const localStorage = { getItem: (k) => (k in store ? store[k] : null), setItem: (k, v) => { store[k] = String(v); }, removeItem: (k) => { delete store[k]; } };
const win = { clovisOnboarding: undefined, ClovisNative: undefined, addEventListener() {}, matchMedia: () => ({ matches: false, addEventListener() {} }),
  location: { hash: "", pathname: "/", href: "" }, requestAnimationFrame: () => 1, cancelAnimationFrame() {}, devicePixelRatio: 1, innerWidth: 400, innerHeight: 800 };
const document = new Proxy({ body: stub("body"), documentElement: stub("html"), hidden: false, visibilityState: "visible", title: "" }, {
  get(t, p) { return p in t ? t[p] : (p === "addEventListener" ? () => {} : stub("document." + String(p))); }, set() { return true; } });
const globals = { window: win, document, localStorage, location: win.location, history: { replaceState() {} }, navigator: { userAgent: "" },
  fetch: async () => ({ ok: false, status: 503, json: async () => ({}), text: async () => "" }), setTimeout: () => 1, clearTimeout() {}, setInterval: () => 1,
  clearInterval() {}, requestAnimationFrame: () => 1, cancelAnimationFrame() {}, matchMedia: win.matchMedia, EventSource: function () {}, URLSearchParams, console,
  performance: { now: () => 0 }, getComputedStyle: () => ({ getPropertyValue: () => "" }), Audio: function () { return stub("Audio"); },
  FormData: function () {}, Image: function () { return stub("Image"); }, ResizeObserver: function () { return { observe() {} }; },
  MutationObserver: function () { return { observe() {} }; }, IntersectionObserver: function () { return { observe() {} }; } };
win.window = win; win.document = document; win.localStorage = localStorage;
__STUB__
const sandbox = new Proxy(globals, { has: () => true, get: (t, p) => (p in t ? t[p] : (p in globalThis ? globalThis[p] : undefined)), set: (t, p, v) => { t[p] = v; return true; } });
vm.createContext(sandbox);
let failure = null;
try { vm.runInContext(fs.readFileSync(process.env.MAIN_JS_FILE, "utf8"), sandbox, { timeout: 8000 }); } catch (error) { failure = String(error && error.stack || error); }
process.stdout.write(JSON.stringify({ failure, theme: store.clovisTheme === undefined }));
setImmediate(() => process.exit(0));
"""


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_node_the_main_script_loads_without_the_onboarding_block(tmp_path):
    import os
    script_file = tmp_path / "main.js"
    script_file.write_text(MAIN_JS, encoding="utf-8")
    env = dict(os.environ, MAIN_JS_FILE=str(script_file))
    out = subprocess.run([NODE, "-"], input=LOAD_HARNESS.replace("__STUB__", NODE_I18N_STUB.replace("window.", "win.", 1)).encode("utf-8"), capture_output=True, timeout=60, env=env)
    assert out.returncode == 0, out.stderr.decode("utf-8", "replace")
    assert json.loads(out.stdout.decode("utf-8"))["failure"] is None


def test_without_catalog_the_page_keeps_local_fallbacks():
    assert "const readLocal = catalog ? catalog.readLocal :" in MAIN and "const writeLocal = catalog ? catalog.writeLocal :" in MAIN
    assert 'catalog ? catalog.keyView("label") : {}' in MAIN and 'catalog ? catalog.keyView("short") : {}' in MAIN


def test_184_the_topo_box_follows_its_switch_at_once():
    """1.84 : allumer « Topo fabriqué par Clovis » relit l'état du topo, donc montre le bouton de rangement sans rouvrir."""
    source = (Path(__file__).resolve().parent.parent / "clovis" / "ui" / "src" / "js" / "reglages-champs.js").read_text(encoding="utf-8")
    assert 'if (def.key === "topo_auto" || def.key === "topo_mode") topoLoad();' in source
    assert source.index("serverSettings = Object.assign({}, serverSettings, saved);") < source.index('def.key === "topo_auto" ||')
    assert "facturation active" not in source
