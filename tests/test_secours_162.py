"""1.62, partie B : fournisseur de secours (cahier notes internes, B1 à B13).

Toutes les clés sont fausses ; aucun appel réseau réel (providers.OPENER.open est remplacé). Les valeurs attendues sont
écrites à la main."""
import io
import json
import logging
import re
import threading
import urllib.error
import urllib.request
from pathlib import Path

import pytest

from jarvis import agent as agent_module
from jarvis import attachments, key_health, llm, llm_failover, phone, policy, providers, server

K_DEEP = "sk-deep-0123456789abcdef"
K_ANTH = "sk-ant-api03-0123456789abcdef"
K_MIST = "mistralkey0123456789abcdef"
K_OPENAI = "sk-proj-0123456789abcdef"
ROOT = Path(__file__).parent.parent
MESSAGES = [{"role": "user", "content": "x"}]
OK_OPENAI = {"choices": [{"message": {"role": "assistant", "content": "ok"}}]}
OK_ANTHROPIC = {"content": [{"type": "text", "text": "salut"}]}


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


class Wire:
    """Remplace providers.OPENER.open : note URL, en-têtes et corps, rend une issue prévue par appel."""

    def __init__(self, outcomes):
        self.outcomes, self.sent = list(outcomes), []

    def __call__(self, request, timeout=None):
        self.sent.append({"url": request.full_url, "headers": dict(request.header_items()),
                          "body": json.loads(request.data.decode())})
        outcome = self.outcomes.pop(0)
        if isinstance(outcome, Exception):
            raise outcome
        return FakeResponse(outcome)


def http_error(code, payload=None):
    return urllib.error.HTTPError("u", code, "x", {}, io.BytesIO(json.dumps(payload or {}).encode()))


class Clock:
    def __init__(self):
        self.now = 1000.0

    def __call__(self):
        return self.now


@pytest.fixture(autouse=True)
def fresh(monkeypatch):
    clock = Clock()
    llm_failover.reset()
    key_health.reset_all()
    monkeypatch.setattr(llm_failover, "CLOCK", clock)
    monkeypatch.setattr(llm_failover, "NOTIFIER", None)
    return clock


def install(monkeypatch, outcomes):
    wire = Wire(outcomes)
    monkeypatch.setattr(providers.OPENER, "open", wire)
    return wire


def config(**extra):
    base = {"deepseek_key": K_DEEP, "keys": {"anthropic": K_ANTH, "mistral": K_MIST, "openai": K_OPENAI}}
    return {**base, **extra}


# ---------------------------------------------------------------- B1 / B-T1 : liste vide = comportement d'avant

@pytest.mark.parametrize("backup", [None, []])
def test_empty_backup_sends_exactly_the_old_requests(monkeypatch, caplog, backup):
    caplog.set_level(logging.DEBUG)
    extra = {} if backup is None else {"llm_backup": backup}
    wire = install(monkeypatch, [http_error(400), OK_OPENAI, OK_OPENAI])
    assert llm.chat_config(config(**extra), MESSAGES, [])["content"] == "ok"
    assert llm.chat_json_config(config(**extra), MESSAGES, 300) == "ok"
    first, second, third = wire.sent
    assert first["url"] == second["url"] == third["url"] == "https://api.deepseek.com/chat/completions"
    assert first["body"] == {"model": "deepseek-flash", "messages": MESSAGES, "thinking": {"type": "disabled"}}
    assert second["body"] == {"model": "deepseek-flash", "messages": MESSAGES}
    assert third["body"] == {"model": "deepseek-flash", "messages": MESSAGES, "response_format": {"type": "json_object"},
                             "max_tokens": 300, "thinking": {"type": "disabled"}}
    assert "bascule" not in caplog.text
    assert llm_failover.BREAKER.fails == 0 and llm_failover.BREAKER.opened_at is None


def test_empty_backup_anthropic_request_is_unchanged(monkeypatch):
    wire = install(monkeypatch, [OK_ANTHROPIC])
    cfg = config(llm_provider="anthropic", llm_backup=[])
    assert llm.chat_config(cfg, MESSAGES, [])["content"] == "salut"
    sent = wire.sent[0]
    assert sent["url"] == "https://api.anthropic.com/v1/messages"
    assert sent["body"] == {"model": "claude-haiku-5-5", "max_tokens": 4096,
                            "messages": [{"role": "user", "content": [{"type": "text", "text": "x"}]}]}
    assert llm_failover.BREAKER.fails == 0


def test_empty_backup_error_is_the_old_error_and_writes_no_breaker(monkeypatch):
    install(monkeypatch, [http_error(503)] * 4)
    for _ in range(4):
        with pytest.raises(llm.LLMError) as caught:
            llm.chat_config(config(llm_backup=[]), MESSAGES, [])
        assert str(caught.value) == "DeepSeek a répondu 503 : {}"
    assert llm_failover.BREAKER.fails == 0 and llm_failover.BREAKER.opened_at is None


# ---------------------------------------------------------------- B2, B-T2, B-T3 : qui déclenche la bascule

def test_503_switches_to_the_backup_with_its_own_model(monkeypatch, caplog):
    caplog.set_level(logging.INFO)
    wire = install(monkeypatch, [http_error(503), OK_ANTHROPIC])
    cfg = config(llm_backup=["anthropic"], llm_model="deepseek-v4-pro")
    assert llm.chat_config(cfg, MESSAGES, [])["content"] == "salut"
    assert len(wire.sent) == 2
    assert wire.sent[1]["url"] == "https://api.anthropic.com/v1/messages"
    assert wire.sent[1]["body"]["model"] == "claude-haiku-5-5"   # jamais llm_model du principal
    assert wire.sent[1]["headers"]["X-api-key"] == K_ANTH
    assert "modèle : bascule deepseek → anthropic (network)" in caplog.text
    assert K_ANTH not in caplog.text and K_DEEP not in caplog.text


TRIGGERS = [
    ("timeout", TimeoutError("lent")),
    ("urlerror", urllib.error.URLError("coupé")),
    ("redirect", urllib.error.URLError(llm.REDIRECT_REFUSED)),
    ("429", http_error(429)),
    ("401", http_error(401)),
    ("403", http_error(403)),
    ("402", http_error(402)),
    ("credit", http_error(429, {"error": {"code": "insufficient_quota", "message": "x"}})),
    ("404", http_error(404, {"error": {"message": "model not found"}})),
    ("529", http_error(529)),
    ("500", http_error(500)),
]


@pytest.mark.parametrize("name,failure", TRIGGERS, ids=[t[0] for t in TRIGGERS])
def test_these_failures_switch(monkeypatch, name, failure):
    wire = install(monkeypatch, [failure, OK_OPENAI])
    assert llm.chat_config(config(llm_backup=["mistral"]), MESSAGES, [])["content"] == "ok"
    assert [s["url"] for s in wire.sent] == ["https://api.deepseek.com/chat/completions",
                                             "https://api.mistral.ai/v1/chat/completions"]


@pytest.mark.parametrize("code", [400, 422])
def test_a_shape_error_never_switches_and_keeps_its_own_fallbacks(monkeypatch, code):
    wire = install(monkeypatch, [http_error(code), http_error(code)])   # 2e appel = repli sans `thinking`, même fournisseur
    with pytest.raises(llm.LLMError) as caught:
        llm.chat_config(config(llm_backup=["mistral"]), MESSAGES, [])
    assert str(caught.value).startswith("DeepSeek a répondu %d" % code)
    # 400 : un repli sans `thinking` chez le MÊME fournisseur ; 422 : aucun repli. Jamais d'appel au secours.
    assert [s["url"] for s in wire.sent] == ["https://api.deepseek.com/chat/completions"] * (2 if code == 400 else 1)
    assert llm_failover.BREAKER.fails == 0


def test_json_call_switches_too_and_the_error_kind_is_set():
    error = llm._http_error(llm.Route(), http_error(429), None)
    assert str(error) == "DeepSeek a répondu 429." and error.kind == "rate"
    assert llm._http_error(llm.Route(), http_error(401), None).kind == "bad_key"
    assert llm._http_error(llm.Route(), http_error(400), None).kind == ""
    assert llm._http_error(llm.Route(), http_error(502), None).kind == "network"
    assert llm.LLMError("x").kind == ""


# ---------------------------------------------------------------- B3 / B-T4 : 400 d'historique d'outils

def test_tool_history_400_is_not_a_provider_failure(monkeypatch):
    body = {"error": {"message": "Messages with role 'tool' must be a response to a preceding message with 'tool_calls'"}}
    wire = install(monkeypatch, [http_error(400, body), http_error(400, body)])
    with pytest.raises(llm.LLMError) as caught:
        llm.chat_config(config(llm_backup=["mistral"]), MESSAGES, [])
    assert caught.value.kind == ""
    assert len(wire.sent) == 2 and all("deepseek" in s["url"] for s in wire.sent)
    assert llm_failover.BREAKER.fails == 0


# ---------------------------------------------------------------- B4 / B-T5 / B-T6

def test_two_backups_all_failing_make_exactly_three_calls_and_the_principal_error_comes_up(monkeypatch):
    wire = install(monkeypatch, [http_error(503), http_error(500), http_error(502)])
    with pytest.raises(llm.LLMError) as caught:
        llm.chat_config(config(llm_backup=["anthropic", "mistral"]), MESSAGES, [])
    assert len(wire.sent) == 3
    assert str(caught.value) == "DeepSeek a répondu 503 : {}"


def test_a_backup_without_key_is_skipped_silently(monkeypatch, caplog):
    caplog.set_level(logging.INFO)
    cfg = config(llm_backup=["groq", "anthropic"])   # aucune clé groq
    wire = install(monkeypatch, [http_error(503), OK_ANTHROPIC])
    assert llm.chat_config(cfg, MESSAGES, [])["content"] == "salut"
    assert [s["url"] for s in wire.sent] == ["https://api.deepseek.com/chat/completions",
                                             "https://api.anthropic.com/v1/messages"]
    assert "modèle : secours groq sans clé, sauté" in caplog.text


# ---------------------------------------------------------------- B5 / B-T7 : disjoncteur

def test_breaker_puts_the_backup_first_for_ten_minutes(monkeypatch, fresh):
    cfg = config(llm_backup=["mistral"])
    wire = install(monkeypatch, [http_error(503), OK_OPENAI] * 3)
    for _ in range(3):
        llm.chat_config(cfg, MESSAGES, [])
    assert llm_failover.BREAKER.fails == 3 and llm_failover.BREAKER.opened_at == 1000.0
    wire.sent.clear()
    wire.outcomes = [OK_OPENAI]
    llm.chat_config(cfg, MESSAGES, [])   # disjoncteur ouvert : le secours passe en tête
    assert [s["url"] for s in wire.sent] == ["https://api.mistral.ai/v1/chat/completions"]
    fresh.now += 599
    wire.sent.clear()
    wire.outcomes = [OK_OPENAI]
    llm.chat_config(cfg, MESSAGES, [])
    assert [s["url"] for s in wire.sent] == ["https://api.mistral.ai/v1/chat/completions"]
    fresh.now += 2   # 601 s : l'échéance est passée
    wire.sent.clear()
    wire.outcomes = [OK_OPENAI]
    llm.chat_config(cfg, MESSAGES, [])
    assert [s["url"] for s in wire.sent] == ["https://api.deepseek.com/chat/completions"]
    assert llm_failover.BREAKER.fails == 0 and llm_failover.BREAKER.opened_at is None


def test_two_failures_do_not_open_the_breaker():
    breaker = llm_failover.Breaker()
    breaker.failure(10.0)
    breaker.failure(11.0)
    assert not breaker.is_open(12.0)
    breaker.failure(12.0)
    assert breaker.is_open(12.0) and breaker.is_open(12.0 + 599) and not breaker.is_open(12.0 + 600)
    assert (llm_failover.BREAKER_FAILS, llm_failover.BREAKER_OPEN_S) == (3, 600)
    breaker.success()
    assert breaker.fails == 0


# ---------------------------------------------------------------- B7 / B-T8 : champs propres au fournisseur

def test_reasoning_content_never_reaches_anthropic_and_thinking_stays_with_deepseek(monkeypatch):
    history = [{"role": "user", "content": "q"},
               {"role": "assistant", "content": "r", "reasoning_content": "secret de raisonnement"}]
    wire = install(monkeypatch, [http_error(503), OK_ANTHROPIC])
    llm.chat_config(config(llm_backup=["anthropic"]), history, [])
    assert "thinking" in wire.sent[0]["body"] and "reasoning_content" in json.dumps(wire.sent[0]["body"])
    backup = json.dumps(wire.sent[1]["body"])
    assert "reasoning_content" not in backup and "secret de raisonnement" not in backup and "thinking" not in backup


def test_anthropic_principal_then_deepseek_backup(monkeypatch):
    history = [{"role": "user", "content": "q"}, {"role": "assistant", "content": "r"}]
    wire = install(monkeypatch, [http_error(503), OK_OPENAI])
    cfg = config(llm_provider="anthropic", llm_backup=["deepseek"], llm_model="claude-haiku-5-5")
    llm.chat_config(cfg, history, [])
    assert wire.sent[0]["url"] == "https://api.anthropic.com/v1/messages"
    backup = wire.sent[1]
    assert backup["url"] == "https://api.deepseek.com/chat/completions"
    assert backup["body"]["thinking"] == {"type": "disabled"} and backup["body"]["model"] == "deepseek-flash"
    assert backup["body"]["messages"] == history   # un tour fait ailleurs : messages repassés tels quels
    assert "system" not in backup["body"] and "max_tokens" not in backup["body"]


def test_length_field_follows_the_backup_route(monkeypatch):
    wire = install(monkeypatch, [http_error(503), OK_OPENAI, http_error(503), OK_OPENAI])
    llm.chat_json_config(config(llm_backup=["openai"]), MESSAGES, 300)
    llm.chat_json_config(config(llm_backup=["mistral"]), MESSAGES, 300)
    openai, mistral = wire.sent[1]["body"], wire.sent[3]["body"]
    assert openai["max_completion_tokens"] == 300 and "max_tokens" not in openai and "thinking" not in openai
    assert openai["model"] == "gpt-5-mini"
    assert mistral["max_tokens"] == 300 and "max_completion_tokens" not in mistral and "thinking" not in mistral
    assert mistral["model"] == "mistral-small-latest"


# ---------------------------------------------------------------- B8 / B-T9

def test_a_readable_but_unexpected_2xx_never_switches(monkeypatch):
    wire = install(monkeypatch, [{"pas": "de choix"}])
    with pytest.raises(llm.LLMError) as caught:
        llm.chat_config(config(llm_backup=["mistral"]), MESSAGES, [])
    assert str(caught.value).startswith("Réponse DeepSeek inattendue") and caught.value.kind == ""
    assert len(wire.sent) == 1
    wire = install(monkeypatch, [{"pas": "de choix"}])
    with pytest.raises(llm.LLMError):
        llm.chat_json_config(config(llm_backup=["mistral"]), MESSAGES)
    assert len(wire.sent) == 1


# ---------------------------------------------------------------- B11 / B-T10 : événement et phrase

def test_phrase_is_said_once_per_outage_and_again_after_the_breaker_closed(monkeypatch, fresh, caplog):
    caplog.set_level(logging.INFO)
    seen = []
    monkeypatch.setattr(llm_failover, "NOTIFIER", lambda kind, data: seen.append((kind, data)))
    cfg = config(llm_backup=["mistral"])
    install(monkeypatch, [http_error(503), OK_OPENAI] * 3 + [OK_OPENAI] * 2)
    with llm_failover.speaking(True):
        for _ in range(5):
            llm.chat_config(cfg, MESSAGES, [])
    replies = [d for k, d in seen if k == "reply"]
    assert replies == [{"text": "Mon cerveau principal ne répond pas, je passe sur le secours.", "expects_answer": False}]
    events = [d for k, d in seen if k == "llm_failover"]
    assert events == [{"from": "deepseek", "to": "mistral", "reason": "network"}] * 3
    fresh.now += 700   # principal retenté, il répond : disjoncteur refermé
    install(monkeypatch, [OK_OPENAI])
    with llm_failover.speaking(True):
        llm.chat_config(cfg, MESSAGES, [])
    assert "modèle : retour sur deepseek" in caplog.text
    seen.clear()
    install(monkeypatch, [http_error(503), OK_OPENAI])
    with llm_failover.speaking(True):
        llm.chat_config(cfg, MESSAGES, [])
    assert len([1 for k, _ in seen if k == "reply"]) == 1


def test_phrase_is_never_said_outside_a_spoken_turn(monkeypatch):
    seen = []
    monkeypatch.setattr(llm_failover, "NOTIFIER", lambda kind, data: seen.append(kind))
    install(monkeypatch, [http_error(503), OK_OPENAI, http_error(503), OK_OPENAI])
    cfg = config(llm_backup=["mistral"])
    llm.chat_json_config(cfg, MESSAGES)   # écoute, copilote, mémoire, style : aucun contexte parlé
    with llm_failover.speaking(False):    # tour de l'agent pendant un dossier copilote vivant
        llm.chat_config(cfg, MESSAGES, [])
    assert "reply" not in seen and seen.count("llm_failover") == 2


def test_agent_turn_marks_the_call_as_spoken_unless_a_briefing_is_alive():
    source = (ROOT / "jarvis" / "agent_loop.py").read_text(encoding="utf-8")
    assert "llm_failover.speaking(not agent._briefing_alive())" in source


# ---------------------------------------------------------------- B9 / B-T12 : chemin unique, écoute

def test_no_direct_llm_chat_call_outside_llm_py():
    pattern = re.compile(r"\bllm\.chat(_json)?\(")
    for path in (ROOT / "jarvis").glob("*.py"):
        if path.name != "llm.py":
            assert not pattern.search(path.read_text(encoding="utf-8")), path.name


def test_listen_on_another_provider_gets_no_backup(monkeypatch):
    cfg = config(llm_backup=["anthropic"], llm_provider="deepseek")
    same = llm_failover.chosen_config(cfg, "deepseek", "deepseek-flash")
    other = llm_failover.chosen_config(cfg, "mistral", "mistral-small-latest")
    assert same["llm_backup"] == ["anthropic"] and other["llm_backup"] == []
    assert other["llm_provider"] == "mistral" and other["llm_model"] == "mistral-small-latest"
    wire = install(monkeypatch, [http_error(503)])
    with pytest.raises(llm.LLMError):
        llm.chat_json_config(other, MESSAGES)
    assert len(wire.sent) == 1 and "mistral" in wire.sent[0]["url"]
    assert "llm_failover.chosen_config(" in (ROOT / "jarvis" / "listen.py").read_text(encoding="utf-8")


def test_a_backup_equal_to_the_principal_is_ignored(monkeypatch):
    wire = install(monkeypatch, [http_error(503)])
    with pytest.raises(llm.LLMError):
        llm.chat_config(config(llm_backup=["deepseek"]), MESSAGES, [])
    assert len(wire.sent) == 1


# ---------------------------------------------------------------- B1 : réglage, B-T11

def test_setting_default_and_schema():
    assert policy.setting({}, "llm_backup") == []
    assert policy.settings_view({})["llm_backup"] == []
    schema = policy.settings_schema()["llm_backup"]
    assert schema["type"] == "ordered" and schema["max"] == 3 and schema["default"] == []
    assert "custom" not in schema["choices"] and "deepseek" in schema["choices"]


def test_setting_keeps_the_order_and_rejects_bad_values():
    assert policy.check_setting("llm_backup", ["mistral", "anthropic"]) == (["mistral", "anthropic"], None)
    assert policy.check_setting("llm_backup", []) == ([], None)
    for bad in (["mistral", "mistral"], ["custom"], ["inconnu"], ["mistral", "anthropic", "gemini", "openai"],
                "mistral", [1], None):
        value, error = policy.check_setting("llm_backup", bad)
        assert value is None and error and "llm_backup" in error
    assert policy.setting({"llm_backup": ["openai", "mistral"]}, "llm_backup") == ["openai", "mistral"]
    for stored in (["mistral", "mistral"], ["custom"], "x", ["a", "b", "c", "d"]):
        assert policy.setting({"llm_backup": stored}, "llm_backup") == []


@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    bus = server.EventBus()
    server.JarvisHandler.bus = bus
    server.JarvisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.JarvisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.JarvisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"]
    httpd.shutdown()
    httpd.server_close()


def call(path, key=None, body=None):
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                 data=None if body is None else json.dumps(body).encode(),
                                 method="GET" if body is None else "POST")
    if key:
        req.add_header("X-Jarvis-Key", key)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


def test_config_route_validates_the_backup_list(srv):
    key = srv
    assert call("/api/config", key, {"llm_backup": ["mistral", "anthropic"]})[0] == 200
    assert server.load_config()["llm_backup"] == ["mistral", "anthropic"]
    for bad in (["mistral", "mistral"], ["deepseek"], ["custom"], ["inconnu"], ["mistral", "anthropic", "gemini", "openai"]):
        status, body = call("/api/config", key, {"llm_backup": bad})
        assert status == 400 and "llm_backup" in body["error"], bad
    assert server.load_config()["llm_backup"] == ["mistral", "anthropic"]   # rien d'écrit sur une valeur invalide
    assert call("/api/config", key, {"llm_backup": ["openai"], "llm_provider": "openai"})[0] == 400
    assert call("/api/config", key, {"llm_backup": []})[0] == 200
    assert server.load_config()["llm_backup"] == []


def test_choosing_a_backup_as_principal_removes_it_from_the_list(srv):
    key = srv
    call("/api/config", key, {"llm_backup": ["mistral", "anthropic"]})
    status, body = call("/api/config", key, {"llm_provider": "mistral"})
    assert status == 200 and body["settings"]["llm_backup"] == ["anthropic"]


# ---------------------------------------------------------------- B12 / B13 : la page

HTML = (ROOT / "jarvis" / "ui" / "index.html").read_text(encoding="utf-8")


def test_page_has_the_role_selector_and_the_privacy_text():
    assert 'data-slot="llm-role"' in HTML and 'data-slot="backup-help"' in HTML
    for label in ("Principal", "Secours n° 1", "Secours n° 2", "Secours n° 3", "Non utilisé"):
        assert label in HTML, label
    assert ("Si le principal ne répond pas, tes demandes partent chez le secours (pays : " in HTML)
    assert "Choisis-le toi-même ; mets chaque fournisseur sur « Non utilisé » pour ne jamais basculer." in HTML
    assert 'case "llm_failover"' in HTML


def test_page_only_makes_a_backup_after_a_working_key_and_keeps_the_old_controls():
    start = HTML.index("async function setRole")
    body = HTML[start:HTML.index("\n  }\n", start)]
    assert 'api("/api/config", { llm_backup:' in body
    assert 'keyState(p.id) !== "ok"' in body
    for ident in ("llm-provider", "key", "key-try", "llm-use", "llm-base", "llm-model", "llm-box", "llm-test"):
        assert 'id="%s"' % ident in HTML, ident
    assert len(set(re.findall(r'\bid="([^"]+)"', HTML))) >= 93
