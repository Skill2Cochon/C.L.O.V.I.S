"""1.49 : bloc « Compte Google » avec client intégré : un seul bouton « Se connecter avec Google », la saisie passe sous
le lien « Utiliser mon propre accès ». Sans client intégré : la 1.48 exactement. Fonctions pures lancées par node."""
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


def _view(status: dict, own: bool):
    return _pure("googleView(%s, %s)" % (json.dumps(status), json.dumps(own)))


def test_without_builtin_the_view_is_the_one_of_1_48():
    for st in ({"connected": False}, {"connected": False, "builtin": False}, {"connected": False, "pending": True}):
        for own in (False, True):
            assert _view(st, own) == {"easy": False, "form": True, "ownLink": False}
    assert _view({"connected": True, "builtin": False}, False) == {"easy": False, "form": False, "ownLink": False}


def test_with_builtin_one_button_and_the_form_under_a_link():
    assert _view({"connected": False, "builtin": True}, False) == {"easy": True, "form": False, "ownLink": True}
    assert _view({"connected": False, "builtin": True}, True) == {"easy": True, "form": True, "ownLink": False}
    assert _view({"connected": True, "builtin": True}, False) == {"easy": False, "form": False, "ownLink": False}
    assert _view({"connected": False, "builtin": "oui"}, False) == {"easy": False, "form": True, "ownLink": False}


# Reprise 1.49 : le bloc L6 de la page tourne pour de vrai dans node (faux DOM, faux `api`) ; plus de simple recherche
# de texte pour le bouton, le rendu et le lien. `_run` prend la page en argument pour pouvoir tester une page mutée.
HARNESS = r"""
const nodes = {};
function node(id) {
  if (!nodes[id]) nodes[id] = { id, hidden: false, textContent: "", value: "", disabled: false, onclick: null,
    focused: false, focus() { this.focused = true; }, parentElement: { hidden: false } };
  return nodes[id];
}
const listeners = {};
const document = { getElementById: node, querySelector: () => null, hidden: false,
  addEventListener(name, fn) { (listeners[name] = listeners[name] || []).push(fn); } };
const window = { addEventListener(name, fn) { (listeners["w:" + name] = listeners["w:" + name] || []).push(fn); } };
let timers = 0;
const $ = (id) => node(id);
node("sheet").classList = { contains: () => false };
const location = { href: "" };
const calls = [];
let reply = null;
async function api(path, body) { calls.push({ path, body: body === undefined ? null : body }); return reply(path, body); }
function showError(n, message) { n.textContent = message || ""; n.hidden = !message; }
function unpaired() { return "UNPAIRED"; }
function el(tag, className, text) { return { tag, className, textContent: text || "", append() {}, appendChild() {} }; }
const setTimeout = () => { timers++; return 1; }, clearTimeout = () => {};
%(pure)s
%(block)s
async function scenario() {
%(steps)s
}
scenario().then((out) => process.stdout.write(JSON.stringify(out)), (e) => { process.stderr.write(String(e)); process.exit(3); });
"""


def _run(steps: str, html: str = HTML):
    if NODE is None:
        pytest.skip("node absent")

    def cut(begin: str, end: str) -> str:
        start = html.index(begin)
        return html[start:html.index(end, start)]

    # 1.67 : googleLoad lit « Drive accordé » par googleDrive, défini dans le bloc du topo (une seule définition).
    script = HARNESS % {"pure": cut("// v148-pure:begin", "// v148-pure:end") + chr(10) + cut("// topo-pure:begin", "// topo-pure:end"),
                        "block": cut("// --- L6 : compte Google", "// --- L8"), "steps": steps}
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True, timeout=30)
    assert out.returncode == 0, out.stderr.decode("utf-8", "replace")
    return json.loads(out.stdout.decode("utf-8"))


GOOD_URL = "https://accounts.google.com/o/oauth2/v2/auth?client_id=x"
CLICK_BUILTIN = """
  google.status = { connected: false, builtin: true, pending: false };
  renderGoogle();
  reply = (path) => path === "/api/google/connect" ? %s : { connected: false, builtin: true };
  await $("google-builtin").onclick();
  return { calls, href: location.href, error: google.error, pending: google.status && google.status.pending === true,
           disabled: $("google-builtin").disabled };
"""


def test_builtin_button_really_posts_an_empty_body_and_opens_the_google_address():
    out = _run(CLICK_BUILTIN % json.dumps({"auth_url": GOOD_URL, "expires_s": 600}))
    assert out["calls"][0] == {"path": "/api/google/connect", "body": {}}
    assert out["href"] == GOOD_URL and out["pending"] is True and out["error"] == "" and out["disabled"] is False


def test_builtin_button_refuses_an_address_outside_google_and_reports_errors():
    out = _run(CLICK_BUILTIN % json.dumps({"auth_url": "https://evil.example/oauth"}))
    assert out["href"] == "" and out["error"] == "Adresse de connexion refusée."
    out = _run(CLICK_BUILTIN % json.dumps({"error": "deja"}))
    assert out["href"] == "" and out["error"] == "Un compte est déjà relié."
    assert [c["path"] for c in out["calls"]] == ["/api/google/connect", "/api/google/status"]


def test_render_really_shows_one_button_then_the_link_opens_the_form():
    out = _run("""
  google.status = { connected: false, builtin: true };
  renderGoogle();
  const before = { easy: $("google-easy").hidden, form: $("google-form").hidden, own: $("google-own").hidden };
  $("google-own").onclick();
  const after = { easy: $("google-easy").hidden, form: $("google-form").hidden, own: $("google-own").hidden,
                  focused: $("google-client-id").focused };
  google.status = { connected: false, builtin: false }; google.own = false;
  renderGoogle();
  const legacy = { easy: $("google-easy").hidden, form: $("google-form").hidden, own: $("google-own").hidden };
  return { before, after, legacy };
""")
    assert out["before"] == {"easy": False, "form": True, "own": False}
    assert out["after"] == {"easy": False, "form": False, "own": True, "focused": True}
    assert out["legacy"] == {"easy": True, "form": False, "own": True}


def test_the_harness_catches_a_broken_button():
    # contrôle du banc lui-même : une page où le bouton enverrait un corps non vide est détectée
    broken = HTML.replace('try { data = await api("/api/google/connect", {}); }',
                          'try { data = await api("/api/google/connect", { client_id: "x" }); }', 1)
    assert broken != HTML
    out = _run(CLICK_BUILTIN % json.dumps({"auth_url": GOOD_URL}), broken)
    assert out["calls"][0]["body"] != {}


def test_markup_button_link_and_form_order():
    box = _between('<div class="pane" id="google-box"', '<div id="google-log-box"')
    assert '<div id="google-easy" hidden>' in box
    assert re.search(r'<button class="btn yes" id="google-builtin" type="button">Se connecter avec Google</button>', box)
    assert re.search(r'<button class="linkbtn" id="google-own" type="button">Utiliser mon propre accès</button>', box)
    assert box.index('id="google-builtin"') < box.index('id="google-own"') < box.index('id="google-form"')


def test_new_texts_use_tutoiement_and_never_show_a_client_value():
    block = _between("// --- L6 : compte Google", "// --- L8")
    assert not re.search(r"\b(vous|votre|vos)\b", block)
    box = _between('<div id="google-easy"', '<div id="google-form">')
    assert not re.search(r"\b(vous|votre|vos)\b", box) and "googleusercontent" not in box


# 1.50 : retour par schéma d'URI. La page relit le statut au retour au premier plan et pendant 2 minutes (toutes les 3 s),
# puis affiche « Connecté » ou la raison simple du refus.
def test_after_the_click_the_page_watches_for_two_minutes_and_rereads_on_return():
    out = _run("""
  google.status = { connected: false, builtin: true, pending: false };
  $("sheet").classList.contains = () => true;
  reply = (path) => path === "/api/google/connect" ? %s : { connected: false, builtin: true, pending: false, error: "" };
  const view = { hidden: false };
  document.querySelector = () => view;
  await $("google-builtin").onclick();
  const watching = googleWatching(), until = google.until - Date.now();
  calls.length = 0;
  listeners["visibilitychange"][0](); await new Promise((r) => setImmediate(r));
  const afterReturn = calls.map((c) => c.path);
  calls.length = 0;
  listeners["w:focus"][0](); await new Promise((r) => setImmediate(r));
  const afterFocus = calls.map((c) => c.path);
  google.until = 0; calls.length = 0;
  listeners["w:focus"][0](); await new Promise((r) => setImmediate(r));
  return { watching, until, afterReturn, afterFocus, idle: calls.length };
""" % json.dumps({"auth_url": GOOD_URL, "expires_s": 600}))
    assert out["watching"] is True and 110000 < out["until"] <= 120000
    assert out["afterReturn"] == ["/api/google/status"] and out["afterFocus"] == ["/api/google/status"]
    assert out["idle"] == 0


def test_the_page_shows_connected_or_the_simple_reason_of_the_refusal():
    out = _run("""
  const lines = {};
  for (const [key, st] of Object.entries({
      ok: { connected: true, builtin: true, scopes: [], since: 0 },
      denied: { connected: false, builtin: true, pending: false, error: "denied" },
      state: { connected: false, builtin: true, pending: false, error: "state" },
      expired: { connected: false, builtin: true, pending: false, error: "expired" },
      exchange: { connected: false, builtin: true, pending: false, error: "exchange" } })) {
    google.status = st; renderGoogle();
    lines[key] = [$("google-state").textContent, $("google-error").textContent];
  }
  return lines;
""")
    assert out["ok"][0].startswith("Compte relié")
    assert out["denied"][1] == "Tu as refusé l'accès chez Google."
    assert "Recommence" in out["state"][1] and "expiré" in out["expired"][1]
    assert out["exchange"][1].startswith("Google n'a pas accepté le code")


def test_a_revoked_but_linked_account_gets_its_connect_button_back():
    assert _view({"connected": True, "builtin": True, "relink": True}, False) == {"easy": True, "form": False, "ownLink": True}
    assert _view({"connected": True, "builtin": False, "relink": True}, False) == {"easy": False, "form": True, "ownLink": False}
    assert _view({"connected": True, "builtin": True, "relink": False}, False) == {"easy": False, "form": False, "ownLink": False}
