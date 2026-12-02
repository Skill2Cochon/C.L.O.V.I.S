"""Banc de bout en bout (jury J1, lot 1) : le client « sans interface » de l'app contre le VRAI serveur.

`HeadlessClient` rejoue pas à pas `android/src/app/jarvis/pocket/HeadlessRun.java` (lecture de `last_id`, envoi de la
demande, sondage long de /api/events, suivi d'une carte, fin de lot) et l'envoi du verdict de `WakeService.sendVerdict`
/ `onVerdictSent`. Toute règle copiée ici porte le nom de la méthode Java d'origine : si l'app change, ce banc doit
changer avec elle. Le modèle et le téléphone sont simulés ; le serveur HTTP, l'agent et la file sont les vrais.
"""
import json
import threading
import time
import urllib.error
import urllib.request

import pytest

from jarvis import agent as agent_module
from jarvis import llm, phone, phone_bridge, policy, server, voice_proof

# Config.java : EVENTS_WAIT_S (envoyé tel quel ; le serveur le borne à LONG_POLL_S, réduit pour le banc).
EVENTS_WAIT_S = 20
SOURCE_VOICE = "voix"           # HeadlessRun.SOURCE_VOICE
HTTP_ACCEPTED, HTTP_CONFLICT = 202, 409   # WakeService.onVerdictSent
EXTENDS_RUN = frozenset({"step", "reply", "confirm", "error", "auto"})   # RunDeadline.extendsRun
# Délai glissant du banc (RunDeadline.expired avec HEADLESS_RUN_MS / _MAX_MS réduits) : un dépassement = échec du banc.
IDLE_S, MAX_S = 4.0, 20.0
# 1.76 (§ 4) : clé du pont FACTICE, partagée par le faux « app » (VerdictVoice.plan, BridgeAuth.verdictMac) et le serveur
# (phone_bridge.app_mac remplacé par le banc). Jamais une vraie clé.
FAKE_BRIDGE_KEY = "cle-de-pont-factice-du-banc"
POLL_S = 0.2                    # LONG_POLL_S du serveur pendant le banc


class ContractError(AssertionError):
    """Le dialogue app <-> serveur s'écarte du contrat que l'app attend."""


# ---------------------------------------------------------------- client « sans interface »

class HeadlessClient:
    """Rejoue HeadlessRun.run + WakeService.sendVerdict. `on_confirm(client, card)` simule la réponse à la carte."""

    def __init__(self, key, on_confirm=None):
        self.key = key
        self.on_confirm = on_confirm
        self.said: list[tuple[str | None, str]] = []      # Sink.say(eventId, text)
        self.cards: list[dict] = []                       # Sink.askConfirm
        self.pending: list[str] = []                      # Sink.confirmPending (chaîne vide = carte close)
        self.types: list[str] = []                        # types d'événements reçus, dans l'ordre
        self.verdicts: list[int] = []                     # statuts reçus pour les verdicts
        self.ended_by = ""                                # "fin", "délai", "refus"
        self.confirm_shown = False
        self.confirm_id = ""                              # WakeBus.confirmId()
        self.confirm_nonce = ""                           # WakeBus.confirmNonce() (1.76)
        self.voice_verdict = "accepte"                    # classe rendue par la vérification de la voix (VerdictVoice)

    # -------- HTTP (JarvisHttp)

    def _call(self, path, body=None):
        req = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                     data=None if body is None else json.dumps(body).encode("utf-8"),
                                     method="GET" if body is None else "POST")
        req.add_header("X-Jarvis-Key", self.key)
        if body is not None:
            req.add_header("Content-Type", "application/json; charset=utf-8")
        try:
            with urllib.request.urlopen(req, timeout=EVENTS_WAIT_S + 10) as response:
                return response.status, response.read().decode("utf-8")
        except urllib.error.HTTPError as error:
            return error.code, error.read().decode("utf-8")

    # -------- HeadlessRun

    def fetch_last_id(self):
        """HeadlessRun.fetchServerLastId : 200 exigé, `last_id` entier exigé."""
        status, text = self._call("/api/events?since=0&wait=0")
        if status != 200:
            raise ContractError("last_id : statut %d" % status)
        last_id = json.loads(text)["last_id"]
        if not isinstance(last_id, int):
            raise ContractError("last_id non entier")
        return last_id

    def send_chat(self, command):
        """HeadlessRun.sendChat : tout statut 2xx = accepté (défaut 1.7 : un 202 pris pour un refus)."""
        status, text = self._call("/api/chat", {"text": command, "source": SOURCE_VOICE})
        if status == 401:
            self.said.append((None, "pairing"))
            return False
        if status // 100 == 2:
            return True
        error = json.loads(text or "{}").get("error", "") if text else ""
        self.said.append((None, error or "refus"))
        return False

    def run(self, command):
        """HeadlessRun.runRequest : last_id, demande, suivi ; la carte est toujours close à la fin (clearConfirm)."""
        try:
            start = self.fetch_last_id()
            if not self.send_chat(command):
                self.ended_by = "refus"
                return self
            self.follow_events(start)
            return self
        finally:
            self._clear_confirm()

    def follow_events(self, start_id):
        """HeadlessRun.followEvents, avec le délai glissant de RunDeadline (horloge réduite pour le banc)."""
        started = last_event = time.monotonic()
        since = start_id
        while not self._expired(started, last_event):
            status, text = self._call("/api/events?since=%d&wait=%d" % (since, EVENTS_WAIT_S))
            if status != 200:
                raise ContractError("events : statut %d" % status)
            payload = json.loads(text)
            events = payload.get("events")
            if not isinstance(events, list):
                continue
            idle_seen = False
            for event in events:
                since = max(since, int(event.get("id", since)))
                kind = str(event.get("type", ""))
                self.types.append(kind)
                if kind in EXTENDS_RUN:
                    last_event = time.monotonic()
                # Un « idle » suivi d'autre chose dans le même lot (demande suivante de la file) ne termine rien.
                idle_seen = self._handle(event) or (idle_seen and kind != "user" and kind not in EXTENDS_RUN)
            if self.confirm_shown and not payload.get("awaiting", True):
                self._clear_confirm()
            if payload.get("awaiting", False) and self.confirm_shown:   # RunDeadline.holdsRun
                last_event = time.monotonic()
            # RunDeadline.finished
            if idle_seen and not payload.get("busy", False) and int(payload.get("queue", 0)) <= 0:
                self.ended_by = "fin"
                return
        self.ended_by = "délai"

    @staticmethod
    def _expired(started, last_event):
        now = time.monotonic()
        return now - started >= MAX_S or now - max(started, last_event) >= IDLE_S

    def _handle(self, event):
        """HeadlessRun.handle : vrai quand le tour est terminé."""
        data = event.get("data") if isinstance(event.get("data"), dict) else {}
        kind = event.get("type")
        if kind in ("reply", "error"):
            self.said.append((str(event["id"]) if "id" in event else None, str(data.get("text", ""))))
        elif kind == "confirm" and data.get("id") is not None:
            card = {"id": str(data["id"]), "numeric": isinstance(data["id"], (int, float)),
                    "summary": str(data.get("summary", "")), "event": event.get("id")}
            self.cards.append(card)
            self.confirm_shown = True
            self.confirm_id = card["id"]
            self.confirm_nonce = str(data.get("voice_nonce", ""))   # HeadlessRun : data.optString("voice_nonce", "")
            self.pending.append(card["id"])
            if self.on_confirm is not None:
                self.on_confirm(self, card)
        return kind == "idle"

    def _clear_confirm(self):
        if self.confirm_shown:
            self.pending.append("")
            self.confirm_id = ""
        self.confirm_shown = False

    # -------- WakeService

    def send_verdict(self, accepted, card_id):
        """VerdictVoice.send : identifiant numérique exigé ; corps de `VerdictVoice.plan` (« oui » : classe de la voix et
        preuve `BridgeAuth.verdictMac` si « accepte ») ; `VerdictVoice.after` : 409 ferme la carte, 202 aussi sauf
        « au doigt » (`finger`)."""
        try:
            number = int(card_id)
        except ValueError:
            return 0    # « verdict non transmis : carte sans identifiant numérique »
        body = {"text": "oui" if accepted else "non", "verdict": accepted, "id": number}
        if accepted:
            proven = self.voice_verdict == voice_proof.ACCEPTED and self.confirm_nonce
            body["voice_verdict"] = self.voice_verdict
            body["voice_proof"] = phone_bridge._mac(FAKE_BRIDGE_KEY, voice_proof.MESSAGE % (number, self.confirm_nonce)) \
                if proven else ""
        status, text = self._call("/api/chat", body)
        self.verdicts.append(status)
        finger = status == HTTP_ACCEPTED and '"finger": true' in text
        if status in (HTTP_ACCEPTED, HTTP_CONFLICT) and not finger and card_id == self.confirm_id:
            self.pending.append("")     # WakeBus.clearConfirmPending
        return status

    def raw_chat(self, body):
        """Requête brute (hors app) pour casser le contrat exprès."""
        return self._call("/api/chat", body)[0]


# ---------------------------------------------------------------- serveur et doubles

def make_screen():
    elements = tuple(phone.Element(index=i + 1, label=label, kind="Button", center=(100, 100 * (i + 1)))
                     for i, label in enumerate(("Rechercher", "Envoyer")))
    return phone.Screen(package="com.whatsapp", activity="Main", elements=elements, width=1280, height=2856)


class FakePhone:
    def __init__(self, monkeypatch):
        self.taps = []
        monkeypatch.setattr(phone, "read_screen", lambda token: make_screen())
        monkeypatch.setattr(phone, "tap", lambda token, x, y: self.taps.append((x, y)))
        monkeypatch.setattr(phone, "contacts", lambda: [])
        monkeypatch.setattr(agent_module.time, "sleep", lambda seconds: None)


def tool_call(name, **args):
    return {"role": "assistant", "content": None,
            "tool_calls": [{"id": "c1", "type": "function", "function": {"name": name, "arguments": json.dumps(args)}}]}


class ScriptedLLM:
    """Réponses scriptées par demande (dernier message utilisateur) ; `hold(text)` bloque cette demande."""

    def __init__(self, monkeypatch, scripts):
        self.scripts = {text: list(replies) for text, replies in scripts.items()}
        self.gates: dict[str, threading.Event] = {}
        self.entered: list[str] = []
        monkeypatch.setattr(llm, "chat", self.chat)

    def hold(self, text):
        self.gates[text] = threading.Event()

    def chat(self, api_key, messages, tools, model=llm.DEFAULT_MODEL):
        text = next((m["content"] for m in reversed(messages)
                     if m.get("role") == "user" and isinstance(m.get("content"), str)), "")
        self.entered.append(text)
        if text in self.gates:
            self.gates[text].wait(5)
        queue = self.scripts.get(text) or []
        return queue.pop(0) if queue else {"role": "assistant", "content": "Fait pour %s." % text}


@pytest.fixture
def srv(monkeypatch, tmp_path):
    """Vrai serveur HTTP sur 127.0.0.1 et un port libre ; configuration dans un dossier temporaire."""
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", POLL_S)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(phone_bridge, "app_mac", lambda message: phone_bridge._mac(FAKE_BRIDGE_KEY, message))
    server.save_config({**server.load_config(), "confirm_mode": policy.CONFIRM_ALWAYS, "deepseek_key": "k",
                        "portal_token": "t"})
    bus = server.EventBus()
    server.JarvisHandler.bus = bus
    server.JarvisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.JarvisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.JarvisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"]
    server.JarvisHandler.agent.stop()
    httpd.shutdown()
    httpd.server_close()


SEND = "envoie le message"
CARD_SCRIPT = {SEND: [tool_call("read_screen"), tool_call("tap", index=2)]}


def answer_with(accepted):
    def on_confirm(client, card):
        client.send_verdict(accepted, card["id"])
    return on_confirm


# ---------------------------------------------------------------- dialogue complet

@pytest.mark.integration
def test_headless_run_card_yes_end_to_end(srv, monkeypatch):
    fake = FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, CARD_SCRIPT)
    client = HeadlessClient(srv, on_confirm=answer_with(True)).run(SEND)
    assert client.ended_by == "fin"
    assert len(client.cards) == 1 and client.cards[0]["numeric"] and client.cards[0]["summary"]
    # « reply » (question de la carte) arrive avant « confirm », puis la réponse finale, puis « idle ».
    first_reply, confirm = client.types.index("reply"), client.types.index("confirm")
    assert first_reply < confirm < len(client.types) - 1 - client.types[::-1].index("reply")
    assert client.types[-1] == "idle"
    assert client.verdicts == [HTTP_ACCEPTED]      # WakeService exige 202, pas seulement 2xx
    assert fake.taps == [(100, 200)]
    assert client.pending[0] == client.cards[0]["id"] and client.pending[-1] == ""
    assert not server.JarvisHandler.agent.busy and server.JarvisHandler.agent.queue_size == 0


@pytest.mark.integration
def test_headless_run_card_no_end_to_end(srv, monkeypatch):
    fake = FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, CARD_SCRIPT)
    client = HeadlessClient(srv, on_confirm=answer_with(False)).run(SEND)
    assert client.ended_by == "fin" and client.verdicts == [HTTP_ACCEPTED]
    assert fake.taps == [] and len(client.cards) == 1


@pytest.mark.integration
def test_verdict_needs_the_card_id_and_the_first_answer_wins(srv, monkeypatch):
    fake = FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, CARD_SCRIPT)
    seen = {}

    def on_confirm(client, card):
        wanted = int(card["id"])
        seen["sans_id"] = client.raw_chat({"text": "oui", "verdict": True})
        seen["mauvais_id"] = client.raw_chat({"text": "oui", "verdict": True, "id": wanted + 1})
        seen["id_texte"] = client.raw_chat({"text": "oui", "verdict": True, "id": "abc"})
        seen["encore_en_attente"] = server.JarvisHandler.agent.awaiting_confirmation
        seen["premier"] = client.send_verdict(True, card["id"])
        seen["second"] = client.send_verdict(False, card["id"])

    client = HeadlessClient(srv, on_confirm=on_confirm).run(SEND)
    assert seen == {"sans_id": HTTP_CONFLICT, "mauvais_id": HTTP_CONFLICT, "id_texte": HTTP_CONFLICT,
                    "encore_en_attente": True, "premier": HTTP_ACCEPTED, "second": HTTP_CONFLICT}
    assert fake.taps == [(100, 200)]               # le « oui » arrivé le premier gagne
    assert client.ended_by == "fin"


@pytest.mark.integration
def test_queued_request_does_not_end_on_the_first_idle(srv, monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    model.hold("lis mes messages")
    first = HeadlessClient(srv)
    assert first.send_chat("lis mes messages")
    deadline = time.monotonic() + 5
    while not model.entered and time.monotonic() < deadline:
        time.sleep(0.01)
    second = HeadlessClient(srv)
    start = second.fetch_last_id()
    assert second.send_chat("regarde la météo")    # en file derrière la première : 2xx aussi
    threading.Timer(0.3, model.gates["lis mes messages"].set).start()
    second.follow_events(start)
    assert second.ended_by == "fin"
    assert second.types.count("idle") >= 2         # l'« idle » de la première demande ne termine pas le suivi
    texts = [text for _, text in second.said]
    assert "Fait pour lis mes messages." in texts and "Fait pour regarde la météo." in texts
    assert not server.JarvisHandler.agent.busy and server.JarvisHandler.agent.queue_size == 0


@pytest.mark.integration
def test_an_abandon_to_a_free_agent_is_seen_by_the_headless_client(srv, monkeypatch):
    """1.32 : l'abandon est pris de façon synchrone dans `submit` ; 1.66 : dit à la voix, il est muet (seul `idle` arrive)."""
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    client = HeadlessClient(srv).run("Non, rien, oublie")
    assert client.ended_by == "fin" and model.entered == []
    assert client.said == []   # 1.66 (choix 2 du cahier silence) : un arrêt dit à la voix ne fait plus rien dire
    assert client.types[-1] == "idle" and "error" not in client.types
    assert not server.JarvisHandler.agent.busy


@pytest.mark.integration
def test_refused_request_is_not_followed(srv, monkeypatch):
    FakePhone(monkeypatch)
    model = ScriptedLLM(monkeypatch, {})
    client = HeadlessClient(srv).run("")
    assert client.ended_by == "refus" and client.said and model.entered == []
    assert HeadlessClient("mauvaise-cle").send_chat("bonjour") is False


# ---------------------------------------------------------------- le banc voit un contrat cassé

def _broken_verdict(status_ok):
    """Serveur cassé exprès : verdict accepté avec `status_ok`, ou sans exiger l'identifiant (status_ok None)."""
    def verdict(self, accepted, card_id):
        agent = self.agent
        try:
            given = int(str(card_id))
        except ValueError:
            given = -1
        wanted = agent.confirm_id if status_ok is None else given
        if not agent.answer_confirmation(wanted, accepted):
            self._json(HTTP_CONFLICT, {"ok": False})
            return
        self._json(HTTP_ACCEPTED if status_ok is None else status_ok, {"ok": True})
    return verdict


def check_card_contract(client, card):
    """Contrôle du contrat de la carte, comme le banc ci-dessus : 409 sans identifiant, 202 avec le bon."""
    if client.raw_chat({"text": "oui", "verdict": True}) != HTTP_CONFLICT:
        raise ContractError("verdict sans identifiant accepté")
    status = client.send_verdict(True, card["id"])
    if status != HTTP_ACCEPTED:
        raise ContractError("verdict : statut %d au lieu de 202" % status)


@pytest.mark.integration
@pytest.mark.parametrize("status_ok", [200, None], ids=["200-au-lieu-de-202", "id-absent-accepte"])
def test_bench_fails_when_the_card_contract_breaks(srv, monkeypatch, status_ok):
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, CARD_SCRIPT)
    monkeypatch.setattr(server.JarvisHandler, "_verdict", _broken_verdict(status_ok))
    # Relecture B2 : le vrai serveur rend 409 AVANT `_verdict` pour un « oui » sans identifiant ; le serveur cassé simulé
    # ici n'a pas ce garde-fou, sinon le contrat ne pourrait pas casser et le banc n'aurait rien à voir.
    monkeypatch.setattr(server.JarvisHandler, "_unproven_voice_yes", lambda self, body: False)
    failures = []

    def on_confirm(client, card):
        try:
            check_card_contract(client, card)
        except ContractError as error:
            failures.append(str(error))
            server.JarvisHandler.agent.answer_pending(False)   # libère la carte pour finir le tour

    client = HeadlessClient(srv, on_confirm=on_confirm).run(SEND)
    assert len(failures) == 1 and client.ended_by == "fin"
    if status_ok == 200:
        assert client.pending[-1] == ""            # fermée par clearConfirm, pas par onVerdictSent
        assert client.pending.count("") == 1


@pytest.mark.integration
def test_bench_accepts_any_2xx_for_the_request(srv, monkeypatch):
    """Défaut de la 1.7 : la demande ne doit pas être prise pour un refus parce que le statut n'est pas 200."""
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {})
    original = server.JarvisHandler._chat

    def chat_200(self, body):
        real_json = self._json
        self._json = lambda status, payload: real_json(200 if status == HTTP_ACCEPTED else status, payload)
        try:
            original(self, body)
        finally:
            del self._json
    monkeypatch.setattr(server.JarvisHandler, "_chat", chat_200)
    client = HeadlessClient(srv).run("quelle heure est-il")
    assert client.ended_by == "fin" and ("Fait pour quelle heure est-il." in [t for _, t in client.said])
