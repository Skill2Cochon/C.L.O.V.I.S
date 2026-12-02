"""Découpe de jarvis/agent.py (16/11/2026) : tailles, fins de ligne, ré-exports, imports, et la garde de la file.

La découpe est un pur déplacement de code : les autres tests, inchangés, en sont la preuve d'équivalence. Ce fichier
vérifie la forme (chaque module sous 800 lignes, une phrase de rôle, aucun import d'`agent` à l'exécution), que chaque
nom lu sur `jarvis.agent` par les tests et les modules voisins y est encore, que les remplacements faits par les tests
sur `jarvis.agent` gardent leur effet (`CONFIRM_TIMEOUT_S`, `_with_markers`, `compact_turn`), et la seule correction de comportement : un `_next_queued` qui lève ne laisse
plus l'agent « occupé » pour toujours.
"""
import ast
import logging
import re
import subprocess
import sys
from pathlib import Path

import pytest

from jarvis import agent as agent_module
from jarvis import agent_reply, policy
from tests.test_queue import FakePhone, ScriptedLLM, make_agent, replies, say, wait_until

ROOT = Path(__file__).resolve().parent.parent
JARVIS = ROOT / "jarvis"
NEW_MODULES = ("agent_prompt", "agent_text", "agent_briefing", "agent_queue", "agent_cards", "agent_tools", "agent_loop")
LINE_LIMIT = 800
SECRET = "DEMANDE_PRIVEE_4471"

# Noms lus sur `agent` ailleurs que par les tests (copilot_analysis, imports tardifs d'agent_access et d'agent_reply,
# annotations d'agent_budget) et noms nommés par le plan de découpe.
NAMES_READ_BY_CODE = ("Agent", "ActiveBriefing", "MONTHS_FR", "current_context", "NO_ANSWER", "UNLOGGED_TEXT",
                      "TurnBudget")
NAMES_OF_THE_PLAN = (
    "SYSTEM_PROMPT", "system_prompt", "TOOLS", "RECALL_TOOL", "BRIEFING_SECTION", "BRIEFING_MARK", "BRIEFING_CONTEXT_S",
    "conversation_header", "CONTINUATION_S", "HISTORY_LIMIT", "IMAGE_REMOVED_NOTE", "NOT_RUN", "REFUSED",
    "NO_ANSWER_SPOKEN", "QUEUE_MAX", "QUEUE_FULL_SPOKEN", "CANCEL_ALL_SPOKEN", "THIRD_PARTY_PACKAGES", "_find_contacts",
    "expects_answer", "repair_history", "compact_turn", "_with_markers", "CONFIRM_TIMEOUT_S", "QueuedRequest",
    "policy", "llm", "attachments", "time")


def _lines(path: Path) -> int:
    return path.read_bytes().count(b"\n")


def _names_read_by_tests() -> set[str]:
    """Chaque `agent_module.<nom>` écrit dans tests/ (lu ou remplacé)."""
    names = set()
    for path in (ROOT / "tests").glob("*.py"):
        names |= set(re.findall(r"\bagent_module\.([A-Za-z_]\w*)", path.read_text(encoding="utf-8")))
    return names


# ---------------------------------------------------------------- forme des fichiers

@pytest.mark.unit
def test_agent_py_is_under_the_limit_and_keeps_crlf():
    data = (JARVIS / "agent.py").read_bytes()
    assert _lines(JARVIS / "agent.py") <= LINE_LIMIT
    assert data.count(b"\n") == data.count(b"\r\n")   # chaque fin de ligne est CRLF
    assert data.count(b"\r") == data.count(b"\r\n")


@pytest.mark.unit
@pytest.mark.parametrize("name", NEW_MODULES)
def test_each_new_module_is_small_lf_without_bom_and_says_its_role(name):
    path = JARVIS / (name + ".py")
    data = path.read_bytes()
    assert _lines(path) <= LINE_LIMIT
    assert b"\r" not in data
    assert not data.startswith(b"\xef\xbb\xbf")
    doc = ast.get_docstring(ast.parse(data.decode("utf-8")))
    assert doc and doc.splitlines()[0].strip().endswith(".")


@pytest.mark.unit
@pytest.mark.parametrize("name", NEW_MODULES)
def test_new_modules_import_agent_only_for_type_checking(name):
    tree = ast.parse((JARVIS / (name + ".py")).read_text(encoding="utf-8"))
    guarded = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.If) and isinstance(node.test, ast.Name) and node.test.id == "TYPE_CHECKING":
            guarded |= {id(child) for child in ast.walk(node)}
    for node in ast.walk(tree):
        if isinstance(node, ast.ImportFrom) and node.level == 1 and node.module == "agent":
            assert id(node) in guarded, name
        if isinstance(node, ast.ImportFrom) and node.level == 1 and node.module is None:
            assert "agent" not in {alias.name for alias in node.names}, name


@pytest.mark.unit
@pytest.mark.parametrize("name", ("agent", *NEW_MODULES))
def test_each_module_imports_alone_in_a_fresh_interpreter(name):
    """Aucun import circulaire : chaque module s'importe seul, en premier, dans un interpréteur neuf."""
    done = subprocess.run([sys.executable, "-c", "import jarvis.%s" % name], cwd=ROOT, capture_output=True,
                          text=True, timeout=60)
    assert done.returncode == 0, done.stderr[-2000:]


@pytest.mark.unit
@pytest.mark.parametrize("name", ("agent_briefing", "agent_queue", "agent_loop"))
def test_moved_code_logs_under_the_old_logger_name(name):
    module = __import__("jarvis." + name, fromlist=["log"])
    assert module.log.name == "jarvis.agent"
    assert agent_module.log.name == "jarvis.agent"


# ---------------------------------------------------------------- noms toujours lus sur jarvis.agent

@pytest.mark.unit
def test_every_name_read_on_jarvis_agent_is_still_there():
    wanted = (_names_read_by_tests() - {"Path"}) | set(NAMES_READ_BY_CODE) | set(NAMES_OF_THE_PLAN)
    missing = sorted(name for name in wanted if not hasattr(agent_module, name))
    assert not missing
    assert not hasattr(agent_module, "Path")   # test_jarvis le vérifie : agent.py ne lit aucun fichier lui-même


@pytest.mark.unit
def test_replacing_the_confirm_cap_on_jarvis_agent_still_bounds_the_card_wait(monkeypatch):
    jarvis, _ = make_agent(wait_timeout_s=200)
    monkeypatch.setattr(agent_module, "CONFIRM_TIMEOUT_S", 7)
    assert jarvis._wait_timeout() == 7


@pytest.mark.unit
def test_replacing_with_markers_on_jarvis_agent_still_sets_the_asked_text(monkeypatch):
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"bonjour": [say("Salut.")]})
    jarvis, _ = make_agent()
    sentinel = "SENTINELLE_MARQUEURS"
    monkeypatch.setattr(agent_module, "_with_markers", lambda text, found: sentinel)
    jarvis.handle("bonjour")
    assert jarvis._asked == sentinel


@pytest.mark.unit
def test_replacing_compact_turn_on_jarvis_agent_is_called_at_the_end_of_the_turn(monkeypatch):
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"bonjour": [say("Salut.")]})
    jarvis, _ = make_agent()
    real, seen = agent_module.compact_turn, []

    def spy(history, *args, **kwargs):
        seen.append(args[0])
        return real(history, *args, **kwargs)

    monkeypatch.setattr(agent_module, "compact_turn", spy)
    jarvis.handle("bonjour")
    assert seen == [jarvis._exchange]


@pytest.mark.unit
def test_methods_that_tests_replace_stay_on_the_agent():
    for name in ("handle", "submit", "_run", "_next_queued", "_briefing_alive", "_follow_up_mode", "_drain",
                 "_system_drain", "_confirm", "_gate", "_tools", "_new_budget", "_budget_line", "_wait_timeout"):
        assert callable(getattr(agent_module.Agent, name)), name


# ---------------------------------------------------------------- correction : `_next_queued` qui lève

def _broken_next():
    raise RuntimeError(SECRET)


def _no_private_text(caplog) -> None:
    for record in caplog.records:
        assert SECRET not in record.getMessage()
        assert not record.exc_info or SECRET not in str(record.exc_info[1])


@pytest.mark.unit
def test_a_failing_next_queued_in_drain_frees_the_agent(monkeypatch, caplog):
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {SECRET: [say("Fait.")], "et ensuite": [say("Ensuite fait.")]})
    jarvis, events = make_agent()
    waiting = agent_module.QueuedRequest("en attente", (), "page", policy.PRIORITY_NORMAL, 0.0)
    jarvis._queue = (waiting,)
    monkeypatch.setattr(jarvis, "_next_queued", _broken_next)
    jarvis._starting = True   # comme `submit` avant de lancer le fil
    with caplog.at_level(logging.DEBUG, logger="jarvis.agent"):
        jarvis._drain(agent_module.QueuedRequest(SECRET, (), "page", policy.PRIORITY_NORMAL, 0.0))
    assert not jarvis.busy
    assert getattr(jarvis._thread_state, "in_queue", False) is False
    assert any(r.getMessage() == "file : demande suivante en échec (RuntimeError)" for r in caplog.records)
    _no_private_text(caplog)
    assert events[-1] == ("idle", {})
    assert jarvis.queue_size == 1   # rien n'est perdu : la demande en attente reste en file
    monkeypatch.undo()
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"et ensuite": [say("Ensuite fait.")], "en attente": [say("Attente faite.")]})
    jarvis.submit("et ensuite")
    assert wait_until(lambda: not jarvis.busy and "Attente faite." in replies(events))
    assert "Ensuite fait." in replies(events) and jarvis.queue_size == 0


@pytest.mark.unit
def test_a_failing_next_queued_in_system_drain_frees_the_agent(monkeypatch, caplog):
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"et ensuite": [say("Ensuite fait.")]})
    monkeypatch.setattr(agent_reply, "announce_expired", lambda agent: None)
    monkeypatch.setattr(agent_reply, "offer_held", lambda agent: None)
    jarvis, events = make_agent()
    monkeypatch.setattr(jarvis, "_next_queued", _broken_next)
    jarvis._starting = True   # comme `offer_held_replies` avant de lancer le fil
    with caplog.at_level(logging.DEBUG, logger="jarvis.agent"):
        jarvis._system_drain()
    assert not jarvis.busy
    assert getattr(jarvis._thread_state, "in_queue", False) is False
    _no_private_text(caplog)
    monkeypatch.undo()
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"et ensuite": [say("Ensuite fait.")]})
    jarvis.submit("et ensuite")
    assert wait_until(lambda: not jarvis.busy and "Ensuite fait." in replies(events))


@pytest.mark.unit
def test_an_error_before_the_held_replies_frees_the_agent(monkeypatch, caplog):
    """Une erreur sous `_busy`, avant les cartes (ici l'identifiant d'échange), ne laisse pas `_starting` à vrai."""
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"et ensuite": [say("Ensuite fait.")]})
    monkeypatch.setattr(agent_reply, "announce_expired", lambda agent: None)
    monkeypatch.setattr(agent_reply, "offer_held", lambda agent: None)
    jarvis, events = make_agent()
    def broken_id():
        raise RuntimeError("identifiant")   # ce fil n'a aucune demande : pas de texte privé à protéger ici

    monkeypatch.setattr(jarvis, "_new_exchange_id", broken_id)
    jarvis._starting = True   # comme `offer_held_replies` avant de lancer le fil
    with caplog.at_level(logging.DEBUG, logger="jarvis.agent"):
        jarvis._system_drain()
    assert not jarvis.busy
    assert any(r.getMessage() == "réponses retenues : échec" for r in caplog.records)
    assert events[-1] == ("idle", {})
    assert getattr(jarvis._thread_state, "in_queue", False) is False
    _no_private_text(caplog)
    monkeypatch.undo()
    FakePhone(monkeypatch)
    ScriptedLLM(monkeypatch, {"et ensuite": [say("Ensuite fait.")]})
    jarvis.submit("et ensuite")
    assert wait_until(lambda: not jarvis.busy and "Ensuite fait." in replies(events))


@pytest.mark.unit
def test_in_queue_is_reset_even_when_handle_escapes(monkeypatch):
    """`in_queue` repasse à faux même si une erreur traverse le fil (finally)."""
    jarvis, _ = make_agent()

    def escaping(*args, **kwargs):
        raise KeyboardInterrupt   # n'est pas une Exception : traverse le `except Exception` de la file

    monkeypatch.setattr(jarvis, "handle", escaping)
    with pytest.raises(KeyboardInterrupt):
        jarvis._drain(agent_module.QueuedRequest("x", (), "page", policy.PRIORITY_NORMAL, 0.0))
    assert getattr(jarvis._thread_state, "in_queue", False) is False
