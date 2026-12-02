"""Écoute muette 1.36 : exclusion de journal, memory et people (imports en sous-processus, gardes en dur)."""
import logging
import subprocess
import sys
import time
from pathlib import Path

from clovis import journal, memory, people

ROOT = Path(__file__).resolve().parent.parent
FORBIDDEN = ("clovis.journal", "clovis.memory", "clovis.people", "clovis.agent", "clovis.copilot_analysis",
             "clovis.copilot", "clovis.style", "clovis.guichet_client")
LISTEN_MODULES = ("clovis.listen", "clovis.listen_analysis", "clovis.listen_notes", "clovis.listen_routes")


def _loaded_after_import(*modules):
    code = ("import sys; sys.path.insert(0, %r)\n" % str(ROOT)
            + "".join("import %s\n" % m for m in modules)
            + "print('\\n'.join(sorted(m for m in sys.modules if m.startswith('clovis'))))")
    done = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, timeout=60)
    assert done.returncode == 0, done.stderr
    return set(done.stdout.split())


def test_listen_modules_never_load_journal_memory_people_or_agent_even_indirectly():
    loaded = _loaded_after_import(*LISTEN_MODULES)
    assert {"clovis.listen", "clovis.listen_analysis"} <= loaded
    assert not loaded & set(FORBIDDEN), loaded & set(FORBIDDEN)
    assert not any(name.startswith("clovis.agent") for name in loaded)


def test_each_module_alone_is_clean():
    for module in LISTEN_MODULES:
        assert not _loaded_after_import(module) & set(FORBIDDEN), module


def test_journal_refuses_any_listen_source_without_writing(tmp_path, caplog):
    settings = {}
    j = journal.Journal(tmp_path / "journal", lambda: settings, time.time)
    with caplog.at_level(logging.WARNING):
        assert j.write("demande", {"text": "Zorblax"}, src="listen") is False
        assert j.write("demande", {"text": "Zorblax"}, src="listen-piece") is False
    assert not list((tmp_path / "journal").glob("*")) and "Zorblax" not in caplog.text
    assert "refusé (écoute)" in caplog.text
    assert j.write("demande", {"text": "ok"}, src="page") is True      # les autres sources passent toujours


def test_memory_refuses_a_listen_exchange(tmp_path, caplog):
    submitted = []
    settings = {}
    mem = memory.Memory(tmp_path / "memory.json", lambda: settings, time.time, launcher=submitted.append)
    exchange = memory.Exchange("t-1", "listen", time.time(), "Zorblax", "réponse", False)
    with caplog.at_level(logging.WARNING):
        mem.end_turn([{"role": "user", "content": "Zorblax"}], exchange)
    assert submitted == [] and not (tmp_path / "memory.json").exists()
    assert "Zorblax" not in caplog.text and "refusé (écoute)" in caplog.text
    mem.end_turn([], memory.Exchange("t-2", "page", time.time(), "bonjour", "salut", False))
    assert (tmp_path / "memory.json").exists()


def test_people_refuses_the_listen_channel(tmp_path, caplog):
    settings = {}
    store = people.People(tmp_path / "people.json", lambda: settings, time.time)
    who = people.Identity("p1", "Paul", ("0470000000",), True)
    with caplog.at_level(logging.WARNING):
        assert store.add_note(who, "listen", "Zorblax", "livre") is None
        assert store.add_note(who, "listen-appel", "Zorblax", "livre") is None
    assert not (tmp_path / "people.json").exists() and "Zorblax" not in caplog.text
    assert store.add_note(who, "WhatsApp", "résumé", "livre") is not None
