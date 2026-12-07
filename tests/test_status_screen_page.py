"""Écran « status » de l'accueil et lien de a1 (cahier notes internes, R5 et D10).

La page est un seul bloc de clovis/ui/index.html (window.clovisOnboarding). On l'exécute par node avec un faux document :
getServerHost dit si le serveur est intégré (« app ») ou Termux ; une ancienne application n'a pas cette méthode."""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest
from _page_fr import NODE_I18N_STUB

HTML = (Path(__file__).parent.parent / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
START = HTML.index("window.clovisOnboarding = (() => {")
BLOCK = HTML[START:HTML.index("</script>", START)]

TEXTE_APP = "Le serveur intégré ne m'a pas encore reconnu. Réessayez, ou revenez à Termux."
TEXTE_APP_SEUL = "Le serveur intégré ne m'a pas encore reconnu. Réessayez."
TEXTE_ANCIEN = "Relancez l'appairage depuis le PC, puis rouvrez-moi."

HARNAIS = r"""
const cfg = JSON.parse(process.argv[2]);
const handlers = {}, els = {}, calls = [];
const el = () => ({ innerHTML: "", textContent: "", hidden: false, disabled: false, dataset: {}, value: "", classList: { add() {}, remove() {} }, focus() {} });
const root = { hidden: true, addEventListener: (t, f) => { handlers[t] = f; }, querySelector: (s) => (els[s] = els[s] || el()) };
globalThis.window = {};
globalThis.requestAnimationFrame = () => 1;
globalThis.cancelAnimationFrame = () => {};
__STUB__
globalThis.CSS = { escape: (s) => s };
globalThis.document = { getElementById: () => root, addEventListener() {}, activeElement: null, hidden: false, visibilityState: "visible", body: { classList: { add() {}, remove() {} } } };
%s
const ctx = {
  api: async (path) => {
    if (cfg.screen === "status") throw new Error("unpaired");
    if (path === "/api/settings") return { settings: { onboarding_done: "off", welcome_read: "off", llm_provider: "deepseek", assistant_name: "Jarvis" }, schema: { onboarding_done: {} }, has_keys: {} };
    return {};
  },
  hasMethod: (name) => cfg.methods.includes(name),
  nativeCall: (name, ...args) => { calls.push([name, ...args]); },
  nativeJson: (name, fallback) => { const raw = cfg.json[name]; return raw ? JSON.parse(raw) : fallback; },
  display: () => ({ sound: "on" }), paintOrb() {}, setDisplay() {}, onClosed() {},
};
(async () => {
  const api = window.clovisOnboarding.attach(ctx);
  await api.check();
  const dock = () => els["#ob-dock"].innerHTML, feed = () => els["#ob-feed"].innerHTML;
  const first = { feed: feed(), dock: dock() };
  const acts = [...dock().matchAll(/data-act="([\w-]+)"[^>]*>([^<]*)</g)].map((m) => [m[1], m[2]]);
  const clicked = [];
  for (const [act] of acts) {
    const before = calls.length;
    await handlers.click({ target: { closest: () => ({ dataset: { act }, disabled: false }) } });
    clicked.push([act, calls.slice(before)]);
  }
  process.stdout.write(JSON.stringify({ first, acts, clicked, open: api.isOpen() }));
})();
"""


def _lancer(screen, methods, host=None):
    node = shutil.which("node")
    if node is None:
        pytest.skip("node absent")
    cfg = {"screen": screen, "methods": methods, "json": {"getServerHost": json.dumps(host)} if host is not None else {}}
    code = (HARNAIS % BLOCK).replace("__STUB__", NODE_I18N_STUB)
    out = subprocess.run([node, "-", json.dumps(cfg)], input=code.encode("utf-8"), capture_output=True, timeout=30)
    assert out.returncode == 0, out.stderr.decode("utf-8", "replace")
    return json.loads(out.stdout.decode("utf-8"))


PONT = ["getServerHost", "backToTermux", "retryServer"]
APP_TERMUX = {"host": "app", "termux_installed": True}
APP_SEUL = {"host": "app", "termux_installed": False}


@pytest.mark.unit
def test_status_app_avec_termux_deux_boutons_et_texte_du_cahier():
    r = _lancer("status", PONT, APP_TERMUX)
    assert TEXTE_APP in r["first"]["feed"] and TEXTE_ANCIEN not in r["first"]["feed"]
    assert "Je ne suis pas encore relié à mon serveur." in r["first"]["feed"]
    assert r["acts"] == [["retry-server", "Réessayer"], ["back-termux", "Revenir à Termux"]]


@pytest.mark.unit
def test_status_app_sans_termux_reessayer_seul():
    r = _lancer("status", PONT, APP_SEUL)
    assert TEXTE_APP_SEUL in r["first"]["feed"]
    assert "Termux" not in r["first"]["feed"]            # constat 9 : aucun bouton de retour, donc aucun renvoi vers Termux
    assert r["acts"] == [["retry-server", "Réessayer"]]


@pytest.mark.unit
def test_status_mode_termux_texte_actuel_sans_bouton():
    r = _lancer("status", PONT, {"host": "termux", "termux_installed": True})
    assert TEXTE_ANCIEN in r["first"]["feed"] and "intégré" not in r["first"]["feed"]
    assert r["acts"] == []


@pytest.mark.unit
def test_status_ancienne_application_sans_getserverhost():
    r = _lancer("status", [])
    assert TEXTE_ANCIEN in r["first"]["feed"] and r["acts"] == []
    r = _lancer("status", ["getAppVersion"])           # pont présent mais sans getServerHost
    assert TEXTE_ANCIEN in r["first"]["feed"] and r["acts"] == []


@pytest.mark.unit
@pytest.mark.parametrize("host", [None, {}, {"host": "inconnu"}, "pas un objet"])
def test_status_reponse_illisible_vaut_ancienne_application(host):
    r = _lancer("status", PONT, host)
    assert TEXTE_ANCIEN in r["first"]["feed"] and r["acts"] == []


@pytest.mark.unit
def test_status_les_clics_appellent_la_fonction_native_et_rien_d_autre():
    r = _lancer("status", PONT, APP_TERMUX)
    assert r["clicked"] == [["retry-server", [["retryServer"]]], ["back-termux", [["backToTermux"]]]]
    assert r["open"] is True                              # l'écran reste : c'est l'application qui recharge


@pytest.mark.unit
def test_status_bouton_absent_si_la_methode_native_manque():
    r = _lancer("status", ["getServerHost", "retryServer"], APP_TERMUX)
    assert [a[0] for a in r["acts"]] == ["retry-server"]
    r = _lancer("status", ["getServerHost", "backToTermux"], APP_TERMUX)
    assert [a[0] for a in r["acts"]] == ["back-termux"]


@pytest.mark.unit
def test_a1_lien_revenir_a_termux_sous_le_bouton_en_mode_app_avec_termux():
    r = _lancer("a1", PONT, APP_TERMUX)
    assert [a[0] for a in r["acts"]] == ["next", "back-termux"]
    assert r["first"]["dock"].index('data-act="next"') < r["first"]["dock"].index('data-act="back-termux"')
    assert r["clicked"][1] == ["back-termux", [["backToTermux"]]]


@pytest.mark.unit
@pytest.mark.parametrize("host, methods", [
    (APP_SEUL, PONT), ({"host": "termux", "termux_installed": True}, PONT), (None, []), (APP_TERMUX, ["getServerHost"])])
def test_a1_sans_lien_hors_mode_app_ou_sans_termux(host, methods):
    r = _lancer("a1", methods, host)
    assert [a[0] for a in r["acts"]] == ["next"]


@pytest.mark.unit
def test_a1_texte_inchange():
    r = _lancer("a1", PONT, APP_TERMUX)
    assert "Bonjour, je suis Clovis." in r["first"]["feed"] and "Reste sur ce téléphone" in r["first"]["feed"]


@pytest.mark.unit
def test_aucune_valeur_de_cle_ni_journal_dans_le_nouveau_code():
    assert not re.search(r"console\.(log|warn|error|info|debug)", BLOCK)
    assert 'nativeCall("backToTermux")' in BLOCK and 'nativeCall("retryServer")' in BLOCK
    assert 'has("getServerHost")' in BLOCK
