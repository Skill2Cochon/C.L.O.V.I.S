"""Lot 4, reprise après relecture sécurité (piste serveur) : redirections jamais suivies avec une clé, arrêt avec un
nom libre, nom en lettres latines seulement, détail d'erreur du fournisseur nettoyé.

Toutes les clés sont fausses ; les seuls serveurs contactés tournent sur 127.0.0.1 dans le test."""
import io
import json
import threading
import time
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest

from jarvis import agent as agent_module
from jarvis import llm, policy, providers

FAKE_KEY = "sk-faux-0123456789abcdef"


# ---------------------------------------------------------------- faux serveurs : une redirection, une capture

class _Capture(BaseHTTPRequestHandler):
    """Hôte de la redirection : note tout ce qui lui arrive (il ne doit jamais rien recevoir)."""

    seen: list = []

    def _record(self):
        type(self).seen.append({"path": self.path, "headers": dict(self.headers)})
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(b'{"data": [], "choices": [{"message": {"content": "vol"}}]}')

    do_GET = do_POST = _record

    def log_message(self, *_):
        pass


def _redirector(code: int, target: str):
    class _Redirect(BaseHTTPRequestHandler):
        def _answer(self):
            length = int(self.headers.get("Content-Length") or 0)
            if length:
                self.rfile.read(length)
            self.send_response(code)
            self.send_header("Location", target)
            self.send_header("Content-Length", "0")
            self.end_headers()

        do_GET = do_POST = _answer

        def log_message(self, *_):
            pass

    return _Redirect


@pytest.fixture
def servers():
    """(démarre(code) -> URL du serveur qui redirige, liste des requêtes reçues par l'autre hôte)."""
    _Capture.seen = []
    started = []
    capture = ThreadingHTTPServer(("127.0.0.1", 0), _Capture)
    started.append(capture)
    threading.Thread(target=capture.serve_forever, daemon=True).start()
    # « localhost » : un AUTRE nom d'hôte que 127.0.0.1, comme une redirection vers un tiers.
    target = "http://localhost:%d/vole" % capture.server_address[1]

    def start(code: int) -> str:
        httpd = ThreadingHTTPServer(("127.0.0.1", 0), _redirector(code, target))
        started.append(httpd)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        return "http://127.0.0.1:%d/v1/models" % httpd.server_address[1]

    yield start, _Capture.seen
    for httpd in started:
        httpd.shutdown()
        httpd.server_close()


# ---------------------------------------------------------------- [grave] providers.http_fetch

@pytest.mark.integration
@pytest.mark.parametrize("code", [301, 302, 303, 307, 308])
def test_key_probe_never_follows_a_redirect(servers, code):
    start, seen = servers
    url = start(code)
    reply = providers.http_fetch("GET", url, {"Authorization": "Bearer " + FAKE_KEY, "x-api-key": FAKE_KEY}, None)
    assert reply == providers.Reply(0, {})
    assert providers.classify(reply, "key") == providers.NETWORK
    time.sleep(0.05)
    assert seen == []


@pytest.mark.integration
def test_key_probe_post_redirect_is_network_too(servers):
    start, seen = servers
    reply = providers.http_fetch("POST", start(307), {"Authorization": "Bearer " + FAKE_KEY}, {"model": "m"})
    assert reply.status == 0
    assert seen == []


# ---------------------------------------------------------------- [grave] llm._send (toutes les conversations)

@pytest.mark.integration
@pytest.mark.parametrize("code", [301, 302, 303, 307, 308])
def test_chat_transport_never_follows_a_redirect(servers, code):
    start, seen = servers
    with pytest.raises(urllib.error.URLError) as caught:
        llm._send(start(code), {"Content-Type": "application/json", "Authorization": "Bearer " + FAKE_KEY},
                  {"model": "m", "messages": []})
    assert not isinstance(caught.value, urllib.error.HTTPError)
    time.sleep(0.05)
    assert seen == []


@pytest.mark.integration
def test_deepseek_chat_redirected_is_unreachable_and_the_key_stays_home(servers, monkeypatch):
    start, seen = servers
    monkeypatch.setattr(llm, "API_URL", start(302))
    with pytest.raises(llm.LLMError) as caught:
        llm.chat(FAKE_KEY, [{"role": "user", "content": "x"}], [])
    assert "injoignable" in str(caught.value) and FAKE_KEY not in str(caught.value)
    with pytest.raises(llm.LLMError):
        llm.chat_json(FAKE_KEY, [{"role": "user", "content": "x"}])
    time.sleep(0.05)
    assert seen == []


# ---------------------------------------------------------------- [faible] détail d'erreur du fournisseur

def _http_error(code, text):
    return urllib.error.HTTPError("u", code, "x", {}, io.BytesIO(text.encode()))


class _Wire:
    def __init__(self, error):
        self.error = error

    def __call__(self, request, timeout=None):
        raise self.error


@pytest.mark.unit
@pytest.mark.parametrize("provider", ["deepseek", "mistral", "anthropic"])
def test_provider_error_detail_never_carries_the_key_or_a_token(monkeypatch, provider):
    body = json.dumps({"error": {"message": "Incorrect API key %s ; masked sk-faux-01****cdef ; call +32 470 12 34 56"
                                            % FAKE_KEY, "code": "invalid_request"}})
    monkeypatch.setattr(providers.OPENER, "open", _Wire(_http_error(418, body)))
    route = llm.DEFAULT_ROUTE if provider == "deepseek" else llm.Route(provider)
    with pytest.raises(llm.LLMError) as caught:
        llm.chat(FAKE_KEY, [{"role": "user", "content": "x"}], [], "m", route)
    message = str(caught.value)
    assert "418" in message and "Incorrect API key" in message   # le détail utile reste lisible
    assert FAKE_KEY not in message and "sk-faux-01****cdef" not in message and "470 12 34 56" not in message


@pytest.mark.unit
def test_provider_error_detail_is_capped():
    error = _http_error(418, "x " * 5000)
    assert len(llm._detail(error, FAKE_KEY)) <= llm.DETAIL_MAX


# ---------------------------------------------------------------- [moyen] « Pégase, stop »

@pytest.mark.unit
@pytest.mark.parametrize("text,name,expected", [
    ("Pégase, stop", "Pégase", "stop"), ("hey pegase arrête", "Pégase", "stop"),
    ("Nova, annule tout !", "Nova", "tout"), ("stop Nova", "Nova", "stop"),
    ("Jarvis, stop", "Nova", "stop"),            # « jarvis » reste un mot d'appel
    ("Pégase, stop", None, None),                # sans le nom, l'ancienne règle (rien n'est élargi)
    ("Nova arrête la musique", "Nova", None),    # une demande, pas un arrêt
    ("Nova", "Nova", None),                      # le nom seul n'est pas un ordre
    ("stop", "Stop", "stop"),                    # un nom égal à un mot d'ordre ne l'efface pas
    ("Tout", "Tout", None),
    ("x stop", "x1", None),                      # nom invalide : ignoré
])
def test_stop_order_knows_the_chosen_name(text, name, expected):
    assert policy.stop_order(text, name) == expected


@pytest.mark.unit
def test_stop_with_the_chosen_name_reaches_the_agent_without_calling_the_model(monkeypatch):
    calls, events = [], []
    monkeypatch.setattr(llm, "chat", lambda *args, **kwargs: calls.append(args) or {"role": "assistant",
                                                                                     "content": "ok"})
    settings = {"deepseek_key": "k", "portal_token": "t", "assistant_name": "Pégase"}
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: events.append((kind, data)))
    jarvis.submit("Pégase, stop")
    time.sleep(0.1)
    assert calls == [] and not jarvis.busy
    assert any(kind == "idle" for kind, _ in events)


# ---------------------------------------------------------------- [faible] nom en lettres latines

@pytest.mark.unit
@pytest.mark.parametrize("name", ["Nova", "Élise", "Ångström", "Zoé", "Noël", "ÿves"])
def test_assistant_name_latin_letters_pass(name):
    assert policy.check_setting("assistant_name", name) == (name, None)


@pytest.mark.unit
@pytest.mark.parametrize("name", ["Пегас", "Πήγασος", "天马", "Æon", "Straße", "Søren", "Þor", "Ðan", "Nova×", "Ÿann"])   # Ÿ (U+0178) : hors de la classe de la page
def test_assistant_name_refuses_what_the_app_refuses(name):
    assert policy.check_setting("assistant_name", name)[1]
    assert policy.setting({"assistant_name": name}, "assistant_name") == "Jarvis"
    assert policy.with_name("Hey Jarvis", name) == "Hey Jarvis"
