"""1.62 reprise après relecture : un test par défaut corrigé (notes internes).
Aucun réseau, aucun téléphone ; les clés sont fausses."""
import json
import re
import shutil
import subprocess
import urllib.error
from pathlib import Path

import pytest

from jarvis import agent_connector, agent_tools, key_health, llm, llm_failover, phone, policy, providers
from tests import test_connecteur_ecran_162 as conn

ROOT = Path(__file__).parent.parent
HTML = (ROOT / "jarvis" / "ui" / "index.html").read_text(encoding="utf-8")
MESSAGES = [{"role": "user", "content": "bonjour"}]
OK_OPENAI = {"choices": [{"message": {"role": "assistant", "content": "ok"}}]}
REFUSED = "Refusé : utilise l'outil calendar pour créer."
CONFIG = {"deepseek_key": "sk-fake-deep-0123456789", "keys": {"mistral": "fake-mistral-0123456789"},
          "llm_backup": ["mistral"]}


# ---------------------------------------------------------------- sécurité M1 : coupure PENDANT la lecture d'un 2xx

class Response:
    status = 200

    def __init__(self, error=None):
        self.error = error

    def read(self, *_):
        if self.error:
            raise self.error
        return json.dumps(OK_OPENAI).encode()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False


@pytest.fixture
def clean_failover(monkeypatch):
    llm_failover.reset()
    key_health.reset_all()
    monkeypatch.setattr(llm_failover, "NOTIFIER", None)


@pytest.mark.parametrize("error", [TimeoutError("lecture"), ConnectionResetError("coupée")])
def test_a_cut_while_reading_a_2xx_does_not_switch_to_the_backup(monkeypatch, clean_failover, error):
    hosts = []

    def wire(request, timeout=None):
        hosts.append(request.full_url.split("/")[2])
        return Response(error) if len(hosts) == 1 else Response()

    monkeypatch.setattr(providers.OPENER, "open", wire)
    with pytest.raises(llm.LLMError) as caught:
        llm.chat_config(CONFIG, MESSAGES, [])
    assert hosts == ["api.deepseek.com"]          # le secours n'a jamais été appelé : une seule facture
    assert caught.value.kind == ""                # pas une panne qui fait basculer


def test_an_unreachable_host_still_switches(monkeypatch, clean_failover):
    hosts = []

    def wire(request, timeout=None):
        hosts.append(request.full_url.split("/")[2])
        if len(hosts) == 1:
            raise urllib.error.URLError("pas de route")
        return Response()

    monkeypatch.setattr(providers.OPENER, "open", wire)
    assert llm.chat_config(CONFIG, MESSAGES, [])["content"] == "ok"
    assert hosts == ["api.deepseek.com", "api.mistral.ai"]


# ---------------------------------------------------------------- sécurité M2 : la garde suit la ressemblance d'open_app

@pytest.fixture(autouse=True)
def app_backend(monkeypatch):
    monkeypatch.setattr(phone, "_backend", policy.PHONE_APP)
    monkeypatch.setattr(phone, "list_apps", lambda token: [
        {"label": "Agenda", "packageName": "com.google.android.calendar"}])
    monkeypatch.setattr(phone, "open_app", lambda token, package: None)
    monkeypatch.setattr(agent_tools, "after_action", lambda agent, token: "Fait.")


@pytest.mark.parametrize("name", ["Agenda", "Agend", "agendas", "Calendrier"])
def test_a_creation_without_screen_permission_is_refused_for_close_names(name):
    bot = conn.make_agent()
    conn.set_request(bot, "réponds-lui oui et ajoute le rendez-vous dans l'agenda", source="voix")
    bot.desk.lock.update(True)   # téléphone verrouillé : l'écran n'est pas permis
    assert agent_tools.dispatch(bot, "open_app", {"name": name}, "") == REFUSED


def test_an_unrelated_name_is_not_taken_for_agenda():
    assert agent_connector._kind_of("Chrome") is None
    assert agent_connector._kind_of("WhatsApp") is None
    assert agent_connector._kind_of("Agend") == "calendar"


# ---------------------------------------------------------------- sécurité M3 : un tour du serveur n'ouvre jamais Agenda

def test_a_server_created_turn_never_opens_the_calendar_screen():
    bot = conn.make_agent()
    conn.set_request(bot, "", source="serveur", from_user=False)
    assert agent_tools.dispatch(bot, "open_app", {"name": "Agenda"}, "") == REFUSED


def test_a_user_who_only_wants_to_look_still_opens_the_calendar():
    bot = conn.make_agent()
    conn.set_request(bot, "ouvre l'agenda", source="voix")
    assert agent_tools.dispatch(bot, "open_app", {"name": "Agenda"}, "") != REFUSED


# ---------------------------------------------------------------- page : H1, M1, M3, M4 (CSS lu, JavaScript joué sous node)

def test_the_three_key_buttons_may_wrap_on_a_narrow_screen():
    assert re.search(r"#llm-test \.row\s*\{[^}]*flex-wrap:\s*wrap", HTML)


def test_the_onboarding_key_field_says_a_key_is_saved():
    field = re.search(r'<input id="ob-key"[^>]*>', HTML).group(0)
    assert "S.hasKeys[p.id]" in field and 'placeholder="Clé enregistrée"' in field
    assert 'type="password"' in field   # le champ reste un champ de mot de passe


def js_function(name):
    start = HTML.index("  function %s(" % name)
    return HTML[start:HTML.index("\n  }\n", start) + 4]


def run_node(script):
    out = subprocess.run(["node", "-e", script], capture_output=True, timeout=30, check=True)
    return json.loads(out.stdout.decode("utf-8"))


needs_node = pytest.mark.skipif(shutil.which("node") is None, reason="node absent")


@needs_node
def test_a_state_from_another_day_shows_its_date_and_a_state_of_today_does_not():
    script = js_function("clockLabel") + """
    const now = new Date(2026, 10, 29, 16, 0, 0);
    const at = (d, h, m) => Math.floor(new Date(2026, 10, d, h, m, 0).getTime() / 1000);
    console.log(JSON.stringify([clockLabel(at(29, 14, 5), now), clockLabel(at(26, 14, 5), now)]));
    """
    assert run_node(script) == ["14 h 05", "26/11 à 14 h 05"]


@needs_node
def test_the_state_line_names_the_day_for_an_old_success():
    script = """
    const KEY_STATE_LABELS = { ok: "Fonctionne", untested: "Pas encore testée" };
    let hasKeys = { a: true }, keyHealth = {};
    """ + js_function("clockLabel") + js_function("keyStateLine") + """
    const old = Math.floor(new Date(2020, 0, 3, 9, 7, 0).getTime() / 1000);
    keyHealth = { a: { state: "ok", at: old } };
    console.log(JSON.stringify(keyStateLine("a")));
    """
    assert run_node(script) == "Fonctionne · essayée le 3/1 à 9 h 07"


@needs_node
def test_a_server_failure_wins_over_an_earlier_success_of_the_session():
    start = HTML.index("  const keyState = (id) => {")
    block = HTML[start:HTML.index("\n  };", start) + 5]
    script = "let llm = { codes: { a: 'ok' } }, keyHealth = {};\n" + block + """
    const before = keyState("a");
    keyHealth = { a: { state: "network", at: 5 } };
    const after = keyState("a");
    keyHealth = { a: { state: "untested", at: 0 } };
    console.log(JSON.stringify([before, after, keyState("a")]));
    """
    assert run_node(script) == ["ok", "network", "ok"]


def test_a_failover_event_rereads_the_key_state():
    line = re.search(r'case "llm_failover":[^\n]*', HTML).group(0)
    # relire l'état des clés PUIS redessiner (renderLlm appelé dans le then), sans figer la forme exacte
    # [^}]* : renderLlm doit être dans le corps de la fonction du then, pas après lui
    assert re.search(r'refreshKeyInfo\(\)\s*\.then\(\s*\(?[^)]*\)?\s*=>\s*\{[^}]*renderLlm\(', line)


def test_the_help_text_is_honest_and_choosing_principal_is_explained():
    assert "laisse vide pour ne jamais basculer" not in HTML
    assert "« Non utilisé »" in js_function("backupHelp")
    assert "(pays : aucun secours choisi)" not in HTML
    assert "appuie sur « Utiliser ce fournisseur »" in HTML


def test_a_backup_whose_key_was_forgotten_can_still_be_removed():
    assert 'slot("llm-role-box").hidden = custom || (!hasKeys[p.id] && backupList().indexOf(p.id) < 0)' in HTML
