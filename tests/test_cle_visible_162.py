"""1.62, partie A : clé visible (cahier notes internes, A1 à A9).

Toutes les clés sont fausses ; aucun appel réseau réel. Les valeurs attendues sont écrites à la main."""
import io
import json
import logging
import random
import re
import threading
import urllib.error
import urllib.request
from pathlib import Path

import pytest

from clovis import agent as agent_module
from clovis import attachments, key_health, llm, llm_failover, phone, providers, server

ROOT = Path(__file__).parent.parent
HTML = (ROOT / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
KEY_MISTRAL = "mistralsecret0123456789wxyz"
KEY_DEEP = "sk-deepsecret0123456789abcd"
PREVIEW_MISTRAL = "••••wxyz"
PREVIEW_DEEP = "sk-••••abcd"


# ---------------------------------------------------------------- A2 : aperçu pur (A-T1 à A-T3)

def test_short_keys_have_no_preview_and_twelve_characters_have_one():
    assert providers.key_preview("") == ""
    assert providers.key_preview("abcdefghijk") == ""             # 11 caractères
    assert providers.key_preview("abcdefghijkl") == "••••ijkl"    # 12 caractères, aucun préfixe connu
    assert providers.key_preview(None) == ""
    assert providers.key_preview(12345678901234) == ""


@pytest.mark.parametrize("key,expected", [
    ("sk-abcdefgh12345678wxyz", "sk-••••wxyz"),
    ("sk-ant-api03-abcdefghijklmnop5678", "sk-ant-••••5678"),
    ("sk-or-v1-abcdefghijklmnop9876", "sk-or-••••9876"),
    ("sk-proj-abcdefghijklmnop4321", "sk-proj-••••4321"),
    ("gsk_abcdefghijklmnop1234", "gsk_••••1234"),
    ("AIzaabcdefghijklmnopq5555", "AIza••••5555"),
    ("xyz-abcdefghijklmnop0000", "••••0000"),
    ("SK-abcdefghijklmnop0000", "••••0000"),   # la casse compte
])
def test_known_prefix_then_four_dots_then_last_four(key, expected):
    assert providers.key_preview(key) == expected


def test_preview_shows_the_same_length_for_20_and_200_characters():
    assert providers.key_preview("sk-" + "a" * 17) == providers.key_preview("sk-" + "b" * 197)[:-4] + "aaaa"
    assert len(providers.key_preview("sk-" + "a" * 17)) == len(providers.key_preview("sk-" + "a" * 197)) == 11
    assert providers.PREVIEW_PREFIXES == ("sk-ant-", "sk-or-", "sk-proj-", "sk-", "gsk_", "AIza")


def test_preview_never_shows_more_than_the_last_four_nor_anything_of_the_middle():
    rng = random.Random(162)
    alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-"
    for _ in range(500):
        prefix = rng.choice(["", "sk-", "sk-ant-", "sk-or-", "sk-proj-", "gsk_", "AIza"])
        key = prefix + "".join(rng.choice(alphabet) for _ in range(rng.randint(14, 120)))
        preview = providers.key_preview(key)
        shown_prefix = max([p for p in providers.PREVIEW_PREFIXES if key.startswith(p)], key=len, default="")
        assert preview == shown_prefix + "••••" + key[-4:]
        middle = key[len(shown_prefix):-4]
        assert middle[:6] not in preview and middle[-6:] not in preview
        assert len(preview) <= len(shown_prefix) + 8


# ---------------------------------------------------------------- serveur de test

@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    key_health.reset_all()
    llm_failover.reset()
    bus = server.EventBus()
    server.ClovisHandler.bus = bus
    server.ClovisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.ClovisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"], bus
    httpd.shutdown()
    httpd.server_close()


def call(path, key=None, body=None):
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                 data=None if body is None else json.dumps(body).encode(),
                                 method="GET" if body is None else "POST")
    if key:
        req.add_header("X-Clovis-Key", key)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


class FakeResponse:
    status = 200

    def __init__(self, payload):
        self._raw = json.dumps(payload).encode()

    def read(self, *_):
        return self._raw

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False


def http_error(code):
    return urllib.error.HTTPError("u", code, "x", {}, io.BytesIO(b"{}"))


def wire(monkeypatch, outcomes):
    queue = list(outcomes)

    def opener(request, timeout=None):
        outcome = queue.pop(0)
        if isinstance(outcome, Exception):
            raise outcome
        return FakeResponse(outcome)

    monkeypatch.setattr(providers.OPENER, "open", opener)


# ---------------------------------------------------------------- A3 / A-T4 : seulement GET /api/settings

def test_settings_gives_previews_only_with_the_pairing_key_and_only_for_present_keys(srv):
    key, _ = srv
    status, body = call("/api/settings")
    assert status == 401 and "key_previews" not in body and "key_health" not in body
    call("/api/llm/key", key, {"provider": "mistral", "key": KEY_MISTRAL})
    call("/api/llm/key", key, {"provider": "deepseek", "key": KEY_DEEP})
    status, body = call("/api/settings", key)
    assert status == 200
    assert body["key_previews"] == {"mistral": PREVIEW_MISTRAL, "deepseek": PREVIEW_DEEP}
    assert body["has_keys"]["mistral"] is True and body["has_keys"]["anthropic"] is False
    assert set(body["key_health"]) == {"mistral", "deepseek"}
    assert body["key_health"]["mistral"]["state"] == "untested"
    assert KEY_MISTRAL not in json.dumps(body) and KEY_DEEP not in json.dumps(body)


# ---------------------------------------------------------------- A1 / A-T5 : nulle part ailleurs, rien au journal

def test_no_other_route_and_no_log_line_carries_the_key_or_its_preview(srv, monkeypatch, caplog):
    caplog.set_level(logging.DEBUG)
    key, bus = srv
    answers = [call("/api/llm/key", key, {"provider": "mistral", "key": KEY_MISTRAL})]
    monkeypatch.setattr(providers, "http_fetch",
                        lambda method, url, head, body: providers.Reply(200, {"data": [{"id": "mistral-small-latest"}]}))
    answers.append(call("/api/llm/test", key, {"provider": "mistral"}))
    answers.append(call("/api/events?since=0&wait=0", key))
    answers.append(call("/api/config", key, {"llm_provider": "mistral"}))
    wire(monkeypatch, [{"choices": [{"message": {"role": "assistant", "content": "ok"}}]}])
    config = server.load_config()
    assert llm.chat_config(config, [{"role": "user", "content": "x"}], [])["content"] == "ok"
    everything = json.dumps(answers) + json.dumps(bus.since(0, 0)) + caplog.text
    assert KEY_MISTRAL not in everything and PREVIEW_MISTRAL not in everything and "••••" not in everything
    assert "wxyz" not in everything


# ---------------------------------------------------------------- A5 / A-T6 : envoi vide, effacement explicite

def test_an_empty_key_is_refused_and_keeps_the_stored_one_and_forget_erases_it(srv):
    key, _ = srv
    call("/api/llm/key", key, {"provider": "mistral", "key": KEY_MISTRAL})
    assert call("/api/llm/key", key, {"provider": "mistral", "key": ""}) == (400, {"error": "clé vide"})
    assert call("/api/llm/key", key, {"provider": "mistral", "key": "   "}) == (400, {"error": "clé vide"})
    assert server.load_config()["keys"] == {"mistral": KEY_MISTRAL}
    assert call("/api/llm/key", key, {"provider": "mistral"})[0] == 400
    assert call("/api/llm/key", key, {"provider": "mistral", "forget": "oui"})[0] == 400   # booléen vrai seulement
    assert server.load_config()["keys"] == {"mistral": KEY_MISTRAL}
    assert call("/api/llm/key", key, {"provider": "azure", "forget": True})[0] == 400
    assert call("/api/llm/key", key, {"provider": "mistral", "forget": True}) == (200, {"has_key": False})
    assert server.load_config()["keys"] == {}
    status, body = call("/api/settings", key)
    assert body["has_keys"]["mistral"] is False and "mistral" not in body["key_previews"]
    assert "mistral" not in body["key_health"]


def test_forget_works_for_the_deepseek_key_too(srv):
    key, _ = srv
    call("/api/llm/key", key, {"provider": "deepseek", "key": KEY_DEEP})
    assert call("/api/llm/key", key, {"provider": "deepseek", "forget": True}) == (200, {"has_key": False})
    assert not server.load_config().get("deepseek_key")


# ---------------------------------------------------------------- A6 / A7 / A-T7 : état de chaque clé

@pytest.fixture
def clock(monkeypatch):
    class Now:
        value = 5000.0

        def __call__(self):
            return self.value

    now = Now()
    monkeypatch.setattr(key_health, "CLOCK", now)
    key_health.reset_all()
    return now


def test_key_health_states_and_fields(clock):
    assert key_health.STATES == ("ok", "bad_key", "no_credit", "network", "untested", "rate", "bad_model")
    assert key_health.get("mistral") is None
    first = key_health.note("mistral", "bad_key")
    assert (first.state, first.at, first.last_ok_at, first.last_error, first.last_error_at) == (
        "bad_key", 5000.0, 0.0, "bad_key", 5000.0)
    clock.value = 5100.0
    second = key_health.note("mistral", "ok")
    assert (second.state, second.at, second.last_ok_at, second.last_error, second.last_error_at) == (
        "ok", 5100.0, 5100.0, "bad_key", 5000.0)
    with pytest.raises(Exception):
        second.state = "x"   # figée
    assert key_health.note("mistral", "no_key") == second       # pas un essai
    assert key_health.note("inconnu", "ok") is None
    assert key_health.note("mistral", "bizarre") == second
    assert key_health.view(["mistral", "groq"]) == {
        "mistral": {"state": "ok", "at": 5100.0}, "groq": {"state": "untested", "at": 0}}
    key_health.reset("mistral")
    assert key_health.get("mistral").state == "untested"
    key_health.forget("mistral")
    assert key_health.get("mistral") is None


def test_the_test_route_writes_the_code_and_a_new_key_resets_to_untested(srv, monkeypatch, clock):
    key, _ = srv
    call("/api/llm/key", key, {"provider": "mistral", "key": KEY_MISTRAL})
    assert key_health.get("mistral").state == "untested"
    monkeypatch.setattr(providers, "http_fetch", lambda method, url, head, body: providers.Reply(401, {}))
    assert call("/api/llm/test", key, {"provider": "mistral"}) == (200, {"ok": False, "code": "bad_key"})
    assert key_health.get("mistral").state == "bad_key"
    status, body = call("/api/settings", key)
    assert body["key_health"]["mistral"] == {"state": "bad_key", "at": 5000.0}
    call("/api/llm/key", key, {"provider": "mistral", "key": KEY_MISTRAL + "2"})
    assert key_health.get("mistral").state == "untested"
    monkeypatch.setattr(providers, "http_fetch", lambda method, url, head, body: providers.Reply(200, {}))
    assert call("/api/llm/test", key, {"provider": "mistral"})[1]["code"] == "ok"
    assert key_health.get("mistral").state == "ok"


def test_real_calls_write_the_class_of_the_error_then_ok(monkeypatch, clock):
    config = {"deepseek_key": KEY_DEEP}
    messages = [{"role": "user", "content": "x"}]
    wire(monkeypatch, [http_error(402)])
    with pytest.raises(llm.LLMError):
        llm.chat_config(config, messages, [])
    assert key_health.get("deepseek").state == "no_credit"
    wire(monkeypatch, [urllib.error.URLError("coupé")])
    with pytest.raises(llm.LLMError):
        llm.chat_config(config, messages, [])
    assert key_health.get("deepseek").state == "network"
    wire(monkeypatch, [http_error(401)])
    with pytest.raises(llm.LLMError):
        llm.chat_config(config, messages, [])
    assert key_health.get("deepseek").state == "bad_key"
    clock.value = 6000.0
    wire(monkeypatch, [{"choices": [{"message": {"role": "assistant", "content": "ok"}}]}])
    llm.chat_config(config, messages, [])
    health = key_health.get("deepseek")
    assert (health.state, health.last_ok_at, health.last_error) == ("ok", 6000.0, "bad_key")


def test_a_shape_error_or_an_unexpected_reply_does_not_blame_the_key(monkeypatch, clock):
    config = {"deepseek_key": KEY_DEEP}
    wire(monkeypatch, [{"rien": 1}])
    with pytest.raises(llm.LLMError):
        llm.chat_config(config, [{"role": "user", "content": "x"}], [])
    assert key_health.get("deepseek") is None


def test_the_file_is_written_without_any_key_or_preview(monkeypatch, tmp_path, clock):
    path = tmp_path / "key_health.json"
    key_health.configure(path)
    try:
        key_health.note("mistral", "ok")
        key_health.note("deepseek", "no_credit")
        text = path.read_text(encoding="utf-8")
        data = json.loads(text)
        assert data["mistral"]["state"] == "ok" and data["deepseek"]["state"] == "no_credit"
        assert KEY_MISTRAL not in text and "••••" not in text and "wxyz" not in text
        key_health.reset_all()
        key_health.configure(path)   # relu au démarrage
        assert key_health.get("deepseek").state == "no_credit"
        key_health.forget("deepseek")
        assert "deepseek" not in json.loads(path.read_text(encoding="utf-8"))
    finally:
        key_health.configure(None)


def test_a_damaged_file_is_ignored(tmp_path, clock):
    path = tmp_path / "key_health.json"
    path.write_text("pas du json", encoding="utf-8")
    try:
        key_health.configure(path)
        assert key_health.get("mistral") is None
    finally:
        key_health.configure(None)


# ---------------------------------------------------------------- A4 / A9 / A-T8 : la page

def _function(name: str) -> str:
    start = HTML.rindex(name)   # tryKey existe aussi dans l'accueil : la page principale vient après
    return HTML[start:HTML.index("\n  }\n", start)]


def test_the_preview_is_only_written_to_the_placeholder():
    assert "Clé enregistrée : " in HTML and '"Clé enregistrée"' in HTML
    render = _function("function renderLlm()")
    assert "$(\"key\").placeholder =" in render and "keyPreviews" in render
    values = re.findall(r'\$\("key"\)\.value\s*=\s*([^;]+);', HTML) + re.findall(r"field\.value\s*=\s*([^;]+);", HTML)
    assert values and all(v.strip() == '""' for v in values), values
    for line in HTML.splitlines():
        if "keyPreviews" in line or "key_previews" in line:
            assert ".value" not in line and "innerHTML" not in line, line
    assert '<input id="key" type="password"' in HTML


def test_the_five_states_have_their_labels():
    for label in ("Fonctionne", "Refusée", "Plus de crédit", "Pas de réseau", "Pas encore testée",
                  "Trop de demandes", "Modèle inconnu", " · essayée "):
        assert label in HTML, label
    assert 'data-slot="key-health"' in HTML and "key_health" in HTML


def test_the_page_never_sends_an_empty_key_and_forget_goes_through_the_explicit_field():
    assert "if (!typed) return;" in _function("async function saveKey()")
    assert "if (typed) { const sending = sendKey(p, typed);" in _function("async function tryKey()")
    assert 'api("/api/llm/key", { provider: p.id, forget: true })' in HTML
    assert 'data-slot="key-forget"' in HTML and "Oublier cette clé" in HTML
    assert "confirm(" not in _function("async function forgetKey()")   # confirmation dans la page, pas par le navigateur
    assert "console." not in _function("async function forgetKey()")
