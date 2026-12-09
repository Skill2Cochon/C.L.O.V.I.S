"""1.51 : page — bloc « Topo du matin » (état seulement, bouton « Ajouter l'accès au Drive », trois réglages).

Les fonctions pures et le bouton tournent pour de vrai dans node (faux DOM, faux `api`)."""
from __future__ import annotations

import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

PAGE = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html"
HTML = PAGE.read_text(encoding="utf-8")
NODE = shutil.which("node")
GOOD_URL = "https://accounts.google.com/o/oauth2/v2/auth?client_id=x&scope=drive"


def _between(begin: str, end: str) -> str:
    start = HTML.index(begin)
    return HTML[start:HTML.index(end, start)]


TOPO_JS = _between("// --- 1.51 : topo du matin", "// --- L6 : compte Google")
HARNESS = r"""
const nodes = {};
function node(id) {
  if (!nodes[id]) nodes[id] = { id, hidden: false, textContent: "", disabled: false, onclick: null, parentElement: { hidden: false } };
  return nodes[id];
}
const $ = (id) => node(id);
const calls = [];
let reply = null;
async function api(path, body) { calls.push({ path, body: body === undefined ? null : body }); return reply(path, body); }
function showError(n, message) { n.textContent = message || ""; n.hidden = !message; }
function unpaired() { return "UNPAIRED"; }
const location = { href: "" };
let timers = 0;
const setTimeout = () => { timers++; return 1; }, clearTimeout = () => {};
let serverSettings = { topo_mode: "on" };
%(pure)s
const google = { status: null, timer: 0, ticket: 0, error: "", notice: "", until: 0 };
let watched = 0, rendered = 0, loaded = 0;
function renderGoogle() { rendered++; }
function googleWatchStart() { watched++; }
function googleLoad() { loaded++; }
%(topo)s
async function scenario() {
%(steps)s
}
scenario().then((out) => process.stdout.write(JSON.stringify(out)), (e) => { process.stderr.write(String(e)); process.exit(3); });
"""


def _run(steps: str, html: str = HTML):
    if NODE is None:
        pytest.skip("node absent")
    start = html.index("// v148-pure:begin")
    pure = html[start:html.index("// v148-pure:end", start)]
    start = html.index("// --- 1.51 : topo du matin")
    topo = html[start:html.index("// --- L6 : compte Google", start)]
    script = HARNESS % {"pure": pure, "topo": topo, "steps": steps}
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True, timeout=30)
    assert out.returncode == 0, out.stderr.decode("utf-8", "replace")
    return json.loads(out.stdout.decode("utf-8"))


def _view(gs, ts=None, mode="on"):
    return _run("return topoView(%s, %s, %s);" % (json.dumps(gs), json.dumps(ts), json.dumps(mode)))


SERVICES = {"gmail": True, "calendar": True, "tasks": True}


def gs(drive=False, connected=True, pending="", error=""):
    return {"connected": connected, "services": {**SERVICES, "drive": drive}, "extra_pending": pending, "extra_error": error}


# ---------------------------------------------------------------- vue pure
def test_an_old_server_without_services_hides_the_block():
    assert _view({"connected": True})["visible"] is False
    assert _view(None)["visible"] is False and _view({"connected": True, "services": "x"})["visible"] is False


def test_without_an_account_it_says_to_link_google_first_and_offers_no_button():
    view = _view(gs(connected=False))
    assert view["visible"] is True and "relie d'abord ton compte Google" in view["text"] and view["button"] == ""


def test_without_the_drive_scope_it_says_inactive_and_offers_the_button():
    view = _view(gs())
    assert view["text"].startswith("Inactif : accès au Drive manquant") and view["button"] == "Ajouter l'accès au Drive"
    assert "sans rien y modifier" in view["text"]


def test_while_the_consent_is_pending_it_says_so():
    view = _view(gs(pending="drive"))
    assert "Autorisation du Drive en cours" in view["text"] and view["button"] == "Recommencer l'autorisation"


def test_with_the_drive_it_shows_the_state_without_any_content():
    today = {"date": "2026-11-28", "sha256": "a" * 64, "octets": 2000000, "durée_s": 600, "taken": False,
             "auto_played": False, "finished": False, "position_s": 0}
    state = {"enabled": True, "reason": "", "today": today, "last_fetch": {"at": 1, "cause": "minuteur", "result": "nouveau"}, "rev": 3}
    view = _view(gs(drive=True), state)
    assert view["text"] == "Actif. Dernier topo reçu : 28/11, pas encore lancé. Dernière relève : nouveau topo reçu."
    assert view["button"] == ""
    assert "a" * 64 not in view["text"] and "2000000" not in view["text"] and "600" not in view["text"]
    played = _view(gs(drive=True), {**state, "today": {**today, "auto_played": True}})
    assert "déjà lancé ce matin" in played["text"]
    done = _view(gs(drive=True), {**state, "today": {**today, "finished": True}})
    assert "écouté en entier" in done["text"]


def test_no_topo_today_and_unknown_results():
    state = {"enabled": True, "reason": "", "today": None, "last_fetch": {"result": "absent"}, "rev": 0}
    assert _view(gs(drive=True), state)["text"] == "Actif. Aucun topo reçu aujourd'hui. Dernière relève : rien dans le dossier pour l'instant."
    weird = {**state, "last_fetch": {"result": "<script>alert(1)</script>"}}
    assert _view(gs(drive=True), weird)["text"] == "Actif. Aucun topo reçu aujourd'hui."
    err = {**state, "last_fetch": {"result": "erreur http_503"}}
    assert "Google n'a pas répondu (http_503)" in _view(gs(drive=True), err)["text"]


def test_the_setting_off_is_said_even_before_the_server_state_reloads():
    state = {"enabled": True, "reason": "", "today": None, "last_fetch": None, "rev": 0}
    assert "coupé par le réglage" in _view(gs(drive=True), state, mode="off")["text"]
    assert "coupé par le réglage" in _view(gs(drive=True), {**state, "enabled": False, "reason": "off"}, mode=None)["text"]
    assert _view(gs(drive=True), None)["text"] == "Accès au Drive accordé."


# ---------------------------------------------------------------- bouton
CLICK = """
  google.status = { connected: true, services: { gmail: true, calendar: true, tasks: true, drive: false }, extra_pending: "" };
  reply = (path) => path === "/api/google/drive/connect" ? %s : {};
  await $("topo-drive").onclick();
  return { calls, href: location.href, error: topo.error, extra: google.status.extra_pending, watched, timers, loaded,
           disabled: $("topo-drive").disabled };
"""


def test_the_button_posts_an_empty_body_and_opens_the_google_address():
    out = _run(CLICK % json.dumps({"auth_url": GOOD_URL, "expires_s": 600}))
    assert out["calls"] == [{"path": "/api/google/drive/connect", "body": {}}]
    assert out["href"] == GOOD_URL and out["extra"] == "drive" and out["watched"] == 1 and out["timers"] == 1
    assert out["error"] == "" and out["disabled"] is False


def test_the_button_refuses_an_address_outside_google():
    out = _run(CLICK % json.dumps({"auth_url": "https://evil.example/oauth"}))
    assert out["href"] == "" and out["error"] == "Adresse de connexion refusée." and out["extra"] == ""


@pytest.mark.parametrize("reply,text", [({"error": "non_relie"}, "Relie d'abord ton compte Google."),
                                        ({"error": "deja"}, "L'accès au Drive est déjà accordé."),
                                        ({"error": "google indisponible"}, "L'autorisation n'a pas pu commencer. Réessaie."),
                                        ({"error": "unpaired"}, "UNPAIRED")])
def test_the_button_explains_its_refusals_and_rereads_the_status(reply, text):
    out = _run(CLICK % json.dumps(reply))
    assert out["href"] == "" and out["error"] == text and out["loaded"] == 1 and out["disabled"] is False


def test_render_shows_the_button_only_when_needed_and_never_injects_html():
    out = _run("""
  serverSettings = { topo_mode: "on" };
  google.status = { connected: true, services: { drive: false }, extra_pending: "", extra_error: "denied" };
  topo.state = null; renderTopo();
  const first = { hidden: $("topo-drive").hidden, label: $("topo-drive").textContent, error: $("topo-error").textContent,
                  box: $("topo-box").hidden };
  google.status = { connected: true, services: { drive: true }, extra_pending: "", extra_error: "" };
  renderTopo();
  const second = { hidden: $("topo-drive").hidden, error: $("topo-error").hidden };
  google.status = { connected: true };
  renderTopo();
  return { first, second, old: $("topo-box").hidden };
""")
    assert out["first"] == {"hidden": False, "label": "Ajouter l'accès au Drive", "error": "Tu as refusé l'accès chez Google.",
                            "box": False}
    assert out["second"] == {"hidden": True, "error": True} and out["old"] is True
    assert "innerHTML" not in TOPO_JS and "insertAdjacentHTML" not in TOPO_JS


# ---------------------------------------------------------------- structure
def test_markup_and_settings_fields():
    for ident in ("topo-box", "topo-state", "topo-drive", "topo-error", "grp-topo", "fields-topo"):
        assert len(re.findall(r'\bid="%s"' % ident, HTML)) == 1, ident
    assert ">Ajouter l'accès au Drive<" in HTML
    for key in ("topo_mode", "topo_quiet_ask", "topo_vibrate", "routine_bonjour", "topo_locked_voice"):
        assert len(re.findall(r'key: "%s"' % key, HTML)) == 1, key
    assert re.search(r'group: "topo", where: "server", key: "topo_mode", kind: "bool"', HTML)
    assert 'topo: $("fields-topo")' in HTML


def test_the_page_only_reads_the_topo_state_and_never_the_audio():
    assert set(re.findall(r'["\'](/api/topo/[a-z/_]+)', HTML)) == {"/api/topo/state", "/api/topo/play_now", "/api/topo/brief"}
    assert "/api/topo/file" not in HTML and "/api/topo/fetch" not in HTML
    assert 'topoConnectExtra("topo-drive", "drive", "/api/google/drive/connect")' in TOPO_JS
    assert 'topoConnectExtra("topo-drivefile", "drivefile", "/api/google/drivefile/connect")' in TOPO_JS
    assert 'api(path, {})' in TOPO_JS


def test_the_drive_is_named_in_the_connected_services_line():
    out = _run('return googleScopesText(["https://www.googleapis.com/auth/gmail.modify", '
               '"https://www.googleapis.com/auth/drive.readonly"]);')
    assert out == "Gmail, Drive (lecture seule)"


# ---------------------------------------------------------------- 19.5 : topo fabriqué par Clovis
def gs_auto(drive=False, drivefile=False, pending=""):
    return {"connected": True, "services": {**SERVICES, "drive": drive, "drivefile": drivefile}, "extra_pending": pending,
            "extra_error": ""}


def auto_state(**auto):
    return {"enabled": True, "reason": "", "today": None, "last_fetch": None, "rev": 1, "auto": {"on": True, **auto}}


def test_auto_on_does_not_require_the_pc_drive_to_be_active():
    view = _view(gs_auto(drivefile=True), auto_state(etat="pret", drive="fait"))
    assert view["text"].startswith("Actif. Topo de Clovis : prêt. Rangé dans ton Drive, dossier Clovis puis Topos.")
    assert view["button"] == "" and view["fileButton"] is False
    off = _view(gs_auto(), {"enabled": True, "reason": "", "today": None, "last_fetch": None, "rev": 1})
    assert off["button"] == "Ajouter l'accès au Drive" and off["text"].startswith("Inactif : accès au Drive manquant")
    stale = _view(gs_auto(), {**auto_state(etat="pret"), "auto": {"on": False}})
    assert stale["button"] == "Ajouter l'accès au Drive"


@pytest.mark.parametrize("etat,text", [("attente", "Topo de Clovis : pas encore fait ce matin."),
                                       ("ecriture", "Topo de Clovis : en préparation."),
                                       ("audio", "Topo de Clovis : en préparation."),
                                       ("pret", "Topo de Clovis : prêt.")])
def test_auto_states_are_readable(etat, text):
    assert text in _view(gs_auto(drivefile=True), auto_state(etat=etat))["text"]


@pytest.mark.parametrize("code,start", [("pas_de_cle", "Mode solo actif (voix masculine locale). Ajoute une clé Gemini dans Réglages → Modèle et clé pour les deux voix studio."),
                                        ("cle_refusee", "Google a refusé la clé Gemini"), ("quota", "Le quota de ta clé Gemini"),
                                        ("plafond", "Le plafond de coût"), ("pas_de_modele", "Le topo de Clovis a besoin d'un modèle"),
                                        ("autre", "Le topo de Clovis n'a pas pu être fabriqué aujourd'hui."),
                                        ("<b>x</b>", "Le topo de Clovis n'a pas pu être fabriqué aujourd'hui.")])
def test_auto_failure_codes(code, start):
    text = _view(gs_auto(drivefile=True), auto_state(etat="echec", code=code))["text"]
    assert start in text and "<b>" not in text and "Topo de Clovis : prêt" not in text


def test_a_missing_key_is_said_even_before_the_first_try():
    text = _view(gs_auto(), auto_state(etat="attente", code="pas_de_cle"))["text"]
    assert "Mode solo actif (voix masculine locale)" in text and "a besoin d'une clé Gemini" not in text and "pas encore fait" not in text


@pytest.mark.parametrize("drive,text", [("fait", "Rangé dans ton Drive, dossier Clovis puis Topos."),
                                        ("echec", "Le rangement dans ton Drive n'a pas abouti"),
                                        ("sans_droit", "Pas rangé dans ton Drive")])
def test_auto_drive_sentences(drive, text):
    assert text in _view(gs_auto(), auto_state(etat="pret", drive=drive))["text"]


def test_the_file_button_shows_only_when_auto_is_on_and_the_right_is_missing():
    assert _view(gs_auto(), auto_state(etat="pret"))["fileButton"] is True
    assert _view(gs_auto(drivefile=True), auto_state(etat="pret"))["fileButton"] is False
    assert _view(gs_auto(), {"enabled": True, "auto": {"on": False}})["fileButton"] is False
    assert _view(gs_auto(drive=True), None)["fileButton"] is False
    assert _view({"connected": False, "services": {}}, auto_state())["fileButton"] is False
    waiting = _view(gs_auto(pending="drivefile"), auto_state(etat="pret"))
    assert "Autorisation du Drive en cours" in waiting["text"] and waiting["fileButton"] is True


def test_the_file_button_follows_the_drive_connect_path():
    out = _run("""
  google.status = { connected: true, services: { gmail: true, drive: false, drivefile: false }, extra_pending: "" };
  reply = (path) => path === "/api/google/drivefile/connect" ? %s : {};
  await $("topo-drivefile").onclick();
  return { calls, href: location.href, extra: google.status.extra_pending, watched, timers, drive: $("topo-drive").disabled };
""" % json.dumps({"auth_url": GOOD_URL, "expires_s": 600}))
    assert out["calls"] == [{"path": "/api/google/drivefile/connect", "body": {}}]
    assert out["href"] == GOOD_URL and out["extra"] == "drivefile" and out["watched"] == 1 and out["timers"] == 1


def test_render_shows_the_file_button_and_hides_it_once_granted():
    out = _run("""
  google.status = { connected: true, services: { drive: false, drivefile: false }, extra_pending: "", extra_error: "denied" };
  topo.state = { enabled: true, reason: "", today: null, last_fetch: null, auto: { on: true, etat: "pret", drive: "sans_droit" } };
  renderTopo();
  const first = { file: $("topo-drivefile").hidden, drive: $("topo-drive").hidden, error: $("topo-error").textContent };
  google.status = { connected: true, services: { drive: false, drivefile: true }, extra_pending: "", extra_error: "" };
  renderTopo();
  return { first, second: { file: $("topo-drivefile").hidden, error: $("topo-error").hidden } };
""")
    assert out["first"] == {"file": False, "drive": True, "error": "Tu as refusé l'accès chez Google."}
    assert out["second"] == {"file": True, "error": True}


def test_markup_and_fields_for_auto():
    assert len(re.findall(r'\bid="topo-drivefile"', HTML)) == 1 and ">Ranger mes topos dans mon Drive<" in HTML
    for key in ("topo_auto", "topo_format", "topo_length"):
        assert len(re.findall(r'key: "%s"' % key, HTML)) == 1, key
    assert re.search(r'key: "topo_auto", kind: "bool", label: "Topo fabriqué par Clovis"', HTML)
    assert re.search(r'key: "topo_format".{0,200}Analyse à deux voix.{0,80}Briefing à une voix.{0,40}Critique.{0,40}Débat', HTML, re.S)
    assert re.search(r'key: "topo_length".{0,80}Court.{0,40}Normal.{0,40}Long', HTML, re.S)
    for key in ("topo_format", "topo_length"):
        assert re.search(r'key: "%s".{0,260}showIf: \(v\) => v\.topo_mode === "on" && v\.topo_auto === "on"' % key, HTML, re.S)
    assert "0,60 $ par jour et 12 $ par mois" in HTML and "jamais tes mails personnels" in HTML
    assert "sinon il vient de ton PC" in HTML
    # juste après topo_mode
    order = [m.group(1) for m in re.finditer(r'group: "topo", where: "server", key: "([a-z_]+)"', HTML)]
    assert order[:4] == ["topo_mode", "topo_auto", "topo_format", "topo_length"]
