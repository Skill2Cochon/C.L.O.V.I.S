"""1.28 : trace légère des durées d'un tour (logger `jarvis.trace`) : nombres et noms d'outils, jamais de texte."""
import json
import logging
import re
import time

import pytest

from jarvis import agent as agent_module
from jarvis import llm, phone, policy, trace

# Lot L3 (I11) : la ligne 1.28 est gardée telle quelle jusqu'au total ; le détail par geste vient après, en nombres.
LINE_RE = re.compile(r"^tour [0-9A-Za-z_?-]+ : modèle \d+ \[[0-9, échec]*\] ms ; gestes \d+ \[[a-z_0-9 ,]*\] ms ; "
                     r"cartes \d+ \[[0-9, ]*\] ms ; total \d+ ms ; "
                     r"détail \d+ \[(?:[a-z_0-9]+ geste \d+ attente \d+ relecture \d+ lecture \d+(?:, )?)*\] ms$")
SECRET = "7311"


# ---------------------------------------------------------------- aides (copiées de test_jarvis.py, réduites)

def make_screen(package="com.whatsapp", labels=("Rechercher", "Envoyer")):
    elements = tuple(
        phone.Element(index=i + 1, label=label, kind="Button", center=(100, 100 * (i + 1)))
        for i, label in enumerate(labels)
    )
    return phone.Screen(package=package, activity="Main", elements=elements, width=1280, height=2856)


class FakePhone:
    def __init__(self, monkeypatch, screens):
        self.screens = list(screens)
        self.taps, self.typed = [], []
        monkeypatch.setattr(phone, "read_screen", self.read_screen)
        monkeypatch.setattr(phone, "tap", lambda token, x, y: self.taps.append((x, y)))
        monkeypatch.setattr(phone, "type_text", lambda token, text, clear=True: self.typed.append(text))
        monkeypatch.setattr(agent_module.time, "sleep", lambda seconds: None)

    def read_screen(self, token):
        return self.screens[0] if len(self.screens) == 1 else self.screens.pop(0)


def tool_call(name, **args):
    return {"role": "assistant", "content": None,
            "tool_calls": [{"id": "c1", "type": "function", "function": {"name": name, "arguments": json.dumps(args)}}]}


def scripted_llm(monkeypatch, replies):
    queue = list(replies)

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        reply = queue.pop(0) if queue else {"role": "assistant", "content": "Terminé."}
        if isinstance(reply, Exception):
            raise reply
        return reply

    monkeypatch.setattr(llm, "chat", fake_chat)


def make_agent(confirm_mode):
    config = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": confirm_mode}
    return agent_module.Agent(lambda: config, lambda kind, data: None)


def trace_records(caplog):
    return [record for record in caplog.records if record.name == "jarvis.trace"]


def assert_clean(record):
    message = record.getMessage()
    assert SECRET not in message
    assert SECRET not in repr(record.args)
    assert LINE_RE.match(message), message
    return message


# ---------------------------------------------------------------- unités

@pytest.mark.unit
def test_empty_line():
    assert trace.TurnTrace().line("b-1", 5) == (
        "tour b-1 : modèle 0 [] ms ; gestes 0 [] ms ; cartes 0 [] ms ; total 5 ms ; détail 0 [] ms")


@pytest.mark.unit
def test_full_line():
    line = (trace.TurnTrace().with_model(812).with_model(640, failed=True)
            .with_tool("tap", 450, frozenset({"tap"})).with_card(3100).line("x-2", 4802))
    assert line == ("tour x-2 : modèle 2 [812, 640 échec] ms ; gestes 1 [tap 450] ms ; cartes 1 [3100] ms ; total 4802 ms"
                    " ; détail 1 [tap geste 450 attente 0 relecture 0 lecture 0] ms")


@pytest.mark.unit
@pytest.mark.parametrize("name,known", [
    ("envoie le code 1234 à Paul", frozenset({"tap"})),
    (42, frozenset({"tap"})),
    (None, frozenset({"tap"})),
    ("TAP", frozenset({"TAP"})),
])
def test_unknown_tool_is_other(name, known):
    assert trace.TurnTrace().with_tool(name, 10, known).tools == ((trace.UNKNOWN_TOOL, 10),)


@pytest.mark.unit
@pytest.mark.parametrize("value", ["a b", None, "x" * 41, "", 12])
def test_unsafe_turn_id(value):
    assert trace.safe_turn_id(value) == "?"


@pytest.mark.unit
def test_durations():
    assert trace.gesture_ms(5000, 100, 3200) == 1900
    assert trace.gesture_ms(100, 0, 500) == 0
    assert trace.ms_since(time.perf_counter()) >= 0
    assert trace.TurnTrace().with_model(-5).with_card(-1).models == ((0, False),)


@pytest.mark.unit
def test_tool_names_tolerates_odd_shapes():
    tools = [{"function": {"name": "tap"}}, {"function": "x"}, "y", {"function": {"name": 3}}]
    assert trace.tool_names(tools) == frozenset({"tap"})
    assert trace.tool_names(None) == frozenset()


# ---------------------------------------------------------------- bout en bout

@pytest.mark.unit
def test_turn_trace_has_no_text(monkeypatch, caplog):
    FakePhone(monkeypatch, [make_screen()])
    scripted_llm(monkeypatch, [tool_call("type_text", text="ARGUMENT_SECRET_7311"),
                               {"role": "assistant", "content": "REPONSE_SECRETE_7311"}])
    jarvis = make_agent(policy.CONFIRM_NEVER)
    with caplog.at_level(logging.INFO, logger="jarvis.trace"):
        jarvis.handle("DEMANDE_SECRETE_7311")
    records = trace_records(caplog)
    assert len(records) == 1
    message = assert_clean(records[0])
    assert "modèle 2 " in message
    assert "gestes 1 [type_text " in message


@pytest.mark.unit
def test_failed_model_still_traced(monkeypatch, caplog):
    FakePhone(monkeypatch, [make_screen()])
    scripted_llm(monkeypatch, [llm.LLMError("panne " + SECRET)])
    jarvis = make_agent(policy.CONFIRM_NEVER)
    with caplog.at_level(logging.INFO, logger="jarvis.trace"):
        jarvis.handle("DEMANDE_SECRETE_7311")
    records = trace_records(caplog)
    assert len(records) == 1
    message = assert_clean(records[0])
    assert "échec" in message


@pytest.mark.unit
def test_card_wait_is_not_gesture_time(monkeypatch, caplog):
    FakePhone(monkeypatch, [make_screen()])
    scripted_llm(monkeypatch, [tool_call("read_screen"), tool_call("tap", index=2)])
    jarvis = make_agent(policy.CONFIRM_ALWAYS)
    real = time.perf_counter
    # S3 (1.30) : l'horloge factice part à +1000 s ; un code qui lirait la vraie horloge (`from time import
    # perf_counter`) donnerait environ 1 000 000 ms et sortirait des bornes. Les différences mesurées ne changent pas.
    offset = [1000.0]

    def fake_clock():
        return real() + offset[0]

    def fake_wait(timeout=None):
        offset[0] += 2.0
        return False

    monkeypatch.setattr(trace.time, "perf_counter", fake_clock)
    monkeypatch.setattr(agent_module.time, "perf_counter", fake_clock)
    monkeypatch.setattr(jarvis._confirm_event, "wait", fake_wait)
    with caplog.at_level(logging.INFO, logger="jarvis.trace"):
        jarvis.handle("envoie le message")
    records = trace_records(caplog)
    assert len(records) == 1
    message = assert_clean(records[0])
    card = re.search(r"cartes 1 \[(\d+)\]", message)
    assert card is not None, message
    assert 2000 <= int(card.group(1)) < 2100
    tap = re.search(r"tap (\d+)", message)
    assert tap is not None, message
    assert int(tap.group(1)) < 2000


@pytest.mark.unit
def test_card_outside_a_request_has_its_own_line(monkeypatch, caplog):
    """Relecture 1.28 : une carte ouverte par le serveur hors demande (réponse retenue) sort sa propre ligne, sans texte,
    et ne s'ajoute pas à la trace du tour précédent."""
    from jarvis import agent_reply

    FakePhone(monkeypatch, [make_screen()])
    scripted_llm(monkeypatch, [{"role": "assistant", "content": "REPONSE_SECRETE_7311"}])
    jarvis = make_agent(policy.CONFIRM_ALWAYS)
    real = time.perf_counter
    offset = [1000.0]   # S3 (1.30) : départ à +1000 s, voir `test_card_wait_is_not_gesture_time`

    def fake_clock():
        return real() + offset[0]

    def fake_wait(timeout=None):
        offset[0] += 1.5
        return False

    def fake_offer(agent):
        agent._confirm("réponse retenue", "Répondre « %s »" % SECRET)
        return None

    monkeypatch.setattr(trace.time, "perf_counter", fake_clock)
    monkeypatch.setattr(agent_module.time, "perf_counter", fake_clock)
    monkeypatch.setattr(jarvis._confirm_event, "wait", fake_wait)
    monkeypatch.setattr(agent_reply, "announce_expired", lambda agent: None)
    monkeypatch.setattr(agent_reply, "offer_held", fake_offer)
    with caplog.at_level(logging.INFO, logger="jarvis.trace"):
        jarvis.handle("DEMANDE_SECRETE_7311")
        jarvis._system_drain()
    records = trace_records(caplog)
    assert len(records) == 2
    first, second = (assert_clean(record) for record in records)
    assert "cartes 0 [] ms" in first
    card = re.search(r"modèle 0 \[\] ms ; gestes 0 \[\] ms ; cartes 1 \[(\d+)\]", second)
    assert card is not None, second
    assert 1500 <= int(card.group(1)) < 1600


# ---------------------------------------------------------------- lot L3 (I11) : détail par geste, attente réglable

@pytest.mark.unit
def test_detail_splits_the_gesture_time():
    parts = trace.GestureParts().with_read(120).with_wait(800).with_read(300, after=True).with_read(30)
    assert (parts.read_before, parts.wait, parts.reread) == (150, 800, 300)
    line = trace.TurnTrace().with_tool("tap", 1400, frozenset({"tap"}), parts).line("t", 1500)
    assert line.endswith(" ; total 1500 ms ; détail 1 [tap geste 150 attente 800 relecture 300 lecture 150] ms")
    assert LINE_RE.match(line), line


@pytest.mark.unit
def test_detail_never_negative_and_unknown_name_is_other():
    parts = trace.GestureParts().with_wait(900).with_read(-5)
    step = trace.TurnTrace().with_tool("envoie 7311", 100, frozenset({"tap"}), parts).steps[0]
    assert step == (trace.UNKNOWN_TOOL, 0, 900, 0, 0)


def advancing_phone(monkeypatch, offset, labels=("Rechercher", "Ouvrir")):
    """Téléphone factice dont chaque appel fait avancer l'horloge : lecture 100 ms, appui 50 ms, attente réelle."""
    screen = make_screen(package="com.example.app", labels=labels)
    taps = []

    def read_screen(token):
        offset[0] += 0.1
        return screen

    def tap(token, x, y):
        offset[0] += 0.05
        taps.append((x, y))

    def sleep(seconds):
        offset[0] += seconds

    monkeypatch.setattr(phone, "read_screen", read_screen)
    monkeypatch.setattr(phone, "tap", tap)
    monkeypatch.setattr(agent_module.time, "sleep", sleep)
    return taps


def fake_clock(monkeypatch, offset):
    """S3 (1.30) : `offset` part de 1000 s chez les appelants ; une lecture de la vraie horloge par le code mesuré
    donnerait environ 1 000 000 ms et ferait échouer les bornes. Les différences mesurées ne changent pas."""
    real = time.perf_counter
    monkeypatch.setattr(trace.time, "perf_counter", lambda: real() + offset[0])
    monkeypatch.setattr(agent_module.time, "perf_counter", lambda: real() + offset[0])


def detail_of(message, name):
    found = re.search(r"%s geste (\d+) attente (\d+) relecture (\d+) lecture (\d+)" % name, message)
    assert found is not None, message
    return tuple(int(value) for value in found.groups())


@pytest.mark.unit
@pytest.mark.parametrize("stored,expected_wait", [(None, 800), (300, 300), (5, 800), ("300", 800)])
def test_tap_detail_end_to_end(monkeypatch, caplog, stored, expected_wait):
    offset = [1000.0]
    taps = advancing_phone(monkeypatch, offset)
    fake_clock(monkeypatch, offset)
    scripted_llm(monkeypatch, [tool_call("tap", index=2, argument="ARGUMENT_SECRET_7311"),
                               {"role": "assistant", "content": "REPONSE_SECRETE_7311"}])
    config = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_NEVER}
    if stored is not None:
        config["gesture_wait_ms"] = stored
    jarvis = agent_module.Agent(lambda: config, lambda kind, data: None)
    with caplog.at_level(logging.INFO, logger="jarvis.trace"):
        jarvis.handle("DEMANDE_SECRETE_7311")
    assert len(taps) == 1
    records = trace_records(caplog)
    assert len(records) == 1
    message = assert_clean(records[0])
    gesture, wait, reread, read = detail_of(message, "tap")
    assert expected_wait <= wait < expected_wait + 20
    assert 100 <= reread < 120 and 100 <= read < 120
    assert 50 <= gesture < 80
    total = int(re.search(r"gestes 1 \[tap (\d+)\]", message).group(1))
    assert abs(total - (gesture + wait + reread + read)) <= 2


@pytest.mark.unit
def test_read_screen_counts_as_a_read_and_has_no_wait(monkeypatch, caplog):
    offset = [1000.0]
    advancing_phone(monkeypatch, offset)
    fake_clock(monkeypatch, offset)
    scripted_llm(monkeypatch, [tool_call("read_screen")])
    jarvis = make_agent(policy.CONFIRM_NEVER)
    with caplog.at_level(logging.INFO, logger="jarvis.trace"):
        jarvis.handle("DEMANDE_SECRETE_7311")
    message = assert_clean(trace_records(caplog)[0])
    gesture, wait, reread, read = detail_of(message, "read_screen")
    assert wait == 0 and reread == 0 and 100 <= read < 120 and gesture < 20
    assert "détail 1 [" in message


@pytest.mark.unit
def test_failed_reread_is_still_measured(monkeypatch, caplog):
    """Relecture refusée (app protégée apparue après le geste) : l'attente et la relecture comptent quand même."""
    offset = [1000.0]
    advancing_phone(monkeypatch, offset)
    fake_clock(monkeypatch, offset)
    screens = [make_screen(package="com.example.app", labels=("Rechercher", "Ouvrir")),
               make_screen(package="com.ing.banking", labels=("Solde",))]

    def read_screen(token):
        offset[0] += 0.1
        return screens.pop(0) if len(screens) > 1 else screens[0]

    monkeypatch.setattr(phone, "read_screen", read_screen)
    scripted_llm(monkeypatch, [tool_call("tap", index=2)])
    jarvis = make_agent(policy.CONFIRM_NEVER)
    with caplog.at_level(logging.INFO, logger="jarvis.trace"):
        jarvis.handle("DEMANDE_SECRETE_7311")
    message = assert_clean(trace_records(caplog)[0])
    gesture, wait, reread, read = detail_of(message, "tap")
    assert 800 <= wait < 820 and 100 <= reread < 120 and 100 <= read < 120


@pytest.mark.unit
def test_gesture_wait_goes_through_time_sleep(monkeypatch, caplog):
    """S3 (1.30) : l'attente après un geste passe par `time.sleep` lu par l'attribut du module. Un enregistreur qui ne
    fait pas avancer l'horloge la reçoit (0,8 s) ; sans vraie pause, l'attente du détail reste sous 100 ms."""
    slept = []
    screen = make_screen(package="com.example.app", labels=("Rechercher", "Ouvrir"))
    monkeypatch.setattr(phone, "read_screen", lambda token: screen)
    monkeypatch.setattr(phone, "tap", lambda token, x, y: None)
    monkeypatch.setattr(agent_module.time, "sleep", slept.append)
    scripted_llm(monkeypatch, [tool_call("tap", index=2), {"role": "assistant", "content": "Fait."}])
    jarvis = make_agent(policy.CONFIRM_NEVER)
    started = time.monotonic()
    with caplog.at_level(logging.INFO, logger="jarvis.trace"):
        jarvis.handle("DEMANDE_SECRETE_7311")
    elapsed = time.monotonic() - started
    assert slept == [0.8]
    message = assert_clean(trace_records(caplog)[0])
    _, wait, _, _ = detail_of(message, "tap")
    assert wait < 100
    assert elapsed < 0.5


@pytest.mark.unit
def test_gesture_wait_setting_is_bounded_with_800_by_default():
    spec = policy.SETTINGS["gesture_wait_ms"]
    assert (spec.kind, spec.default, spec.low, spec.high) == ("int", 800, 200, 3000)
    assert policy.setting({}, "gesture_wait_ms") == 800
    assert policy.setting({"gesture_wait_ms": 3001}, "gesture_wait_ms") == 800
    assert policy.setting({"gesture_wait_ms": True}, "gesture_wait_ms") == 800
    assert policy.check_setting("gesture_wait_ms", 199)[1] is not None
    assert policy.check_setting("gesture_wait_ms", 500) == (500, None)
    assert policy.settings_schema()["gesture_wait_ms"] == {"type": "int", "min": 200, "max": 3000, "default": 800}


@pytest.mark.unit
def test_gesture_wait_setting_has_one_line_in_the_actions_group():
    from pathlib import Path

    page = (Path(__file__).resolve().parent.parent / "jarvis" / "ui" / "index.html").read_text(encoding="utf-8")
    lines = [line for line in page.splitlines() if 'key: "gesture_wait_ms"' in line]
    assert len(lines) == 1
    assert 'group: "actions"' in lines[0] and 'where: "server"' in lines[0] and 'kind: "int"' in lines[0]


# ---------------------------------------------------------------- 1.52 : media et place connus de la trace

def _trace_of_media_turn(monkeypatch, caplog, routes):
    from jarvis import agent_media

    FakePhone(monkeypatch, [make_screen()])
    monkeypatch.setattr(phone, "_backend", policy.PHONE_APP)
    monkeypatch.setattr(agent_media, "announced", lambda: frozenset(routes))
    monkeypatch.setattr(phone, "media_control", lambda action: {"state": "paused", "package": "p"})
    monkeypatch.setattr(phone, "maps", lambda query, mode: {"via": "maps"})
    scripted_llm(monkeypatch, [tool_call("media", action="pause"), tool_call("place", query="LIEU_SECRET_7311", mode="d"),
                               {"role": "assistant", "content": "Terminé."}])
    jarvis = make_agent(policy.CONFIRM_NEVER)
    with caplog.at_level(logging.INFO, logger="jarvis.trace"):
        jarvis.handle("DEMANDE_SECRETE_7311")
    return assert_clean(trace_records(caplog)[0])


@pytest.mark.unit
def test_media_and_place_are_named_in_the_trace_when_offered(monkeypatch, caplog):
    message = _trace_of_media_turn(monkeypatch, caplog, {"/v1/media", "/v1/maps"})
    assert "gestes 2 [media " in message and ", place " in message and "autre" not in message
    assert "LIEU_SECRET" not in message


@pytest.mark.unit
def test_media_and_place_are_other_when_the_app_does_not_offer_them(monkeypatch, caplog):
    message = _trace_of_media_turn(monkeypatch, caplog, set())
    assert "gestes 2 [autre " in message and "media" not in message and "place" not in message
