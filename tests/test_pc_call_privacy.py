"""1.41 f : vie privée de `/api/pc/call`. Le texte du message et le nom du PC ne vont dans AUCUN journal (`clovis.*`),
aucun fichier du dossier de configuration (journal du copilote, `memory.json`, notes), ni l'historique de l'agent :
structure seule (nombres, raisons fermées, marqueurs). Textes et noms inventés."""
import json
import logging
import re
import threading

import pytest

from clovis import agent as agent_module
from clovis import attachments, journal, llm, memory, notes, pc_call, phone, reminders, server
from clovis.copilot import Copilot
from tests.test_budget import Clock, ListPhone
from tests.test_copilot import deliver_body, request

SECRET_TEXT = "Zanzibar quarante-deux terminé"
SECRET_NAME = "Orchidee-Salon"
LEAKY_REFUSED = "Zanzibar http://exemple.be"      # refusé (lien) : ne doit pas non plus se retrouver dans un journal


@pytest.fixture
def box(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(phone, "contacts", lambda: [])
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    monkeypatch.setattr(llm, "chat", lambda *a, **k: pytest.fail("le modèle ne doit pas être appelé"))
    server.save_config({**server.load_config(), "deepseek_key": "k", "pc_link": "on", "pc_call": "on"})
    ListPhone(monkeypatch)
    bus, clock = server.EventBus(), Clock()

    def no_model(config, messages):
        raise OSError("hors ligne")

    j = journal.Journal(tmp_path / "journal", server.load_config, clock)
    mem = memory.Memory(tmp_path / "memory.json", server.load_config, clock, journal_obj=j, ask_model=no_model,
                        launcher=lambda job: job())
    notes_store = notes.NotesStore(tmp_path / notes.FILE_NAME, server.load_config, clock)
    agent = agent_module.Agent(server.load_config, bus.emit, clock, memory=mem, journal_obj=j, notes_store=notes_store)
    agent._reminders = reminders.Reminders(tmp_path / reminders.FILE_NAME, server.load_config, clock)
    cop = Copilot(server.load_config, bus.emit, tmp_path / "copilot.json", clock)
    h = server.ClovisHandler
    h.bus, h.agent, h.copilot, h.reminder_store = bus, agent, cop, agent._reminders
    h.pc_store = pc_call.PcCalls(server.load_config, clock)
    httpd = server.ThreadingHTTPServer((server.HOST, 0), h)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"], agent, tmp_path
    httpd.shutdown()
    httpd.server_close()
    h.copilot = h.reminder_store = h.pc_store = None


def call(**changes):
    return {"id": "22222222-aaaa-4bbb-8ccc-000000000002", "text": SECRET_TEXT, "priority": 3, "pc_name": SECRET_NAME,
            "age_s": 0, **changes}


def test_neither_the_text_nor_the_name_is_kept_anywhere(box, caplog):
    key, agent, tmp_path = box
    caplog.set_level(logging.DEBUG)
    agent.desk.lock.update(False)
    assert request("/api/pc/call", key, call(text=LEAKY_REFUSED, id="r1"))[0] == 400            # refus
    assert request("/api/pc/call", key, call())[0] == 202                                         # accepté
    assert request("/api/pc/call", key, call())[0] == 409                                         # doublon
    ready = json.loads(request("/api/copilot/pending?since=0&wait=0", key)[1])["ready"]
    assert request("/api/copilot/deliver", key, deliver_body(ready[-1]["id"], locked=True))[0] == 202   # annonce verrouillé
    assert request("/api/copilot/deliver", key, deliver_body(ready[-1]["id"]))[0] == 202                 # dit
    status, raw = request("/api/chat", key, {"text": "oui"})                                              # garde des 60 s
    assert status == 202 and json.loads(raw).get("pc_guard") is True
    agent._journal.write("demande", {"text": "x"})   # le journal tourne bien : le contrôle ci-dessous n'est pas vide
    for needle in ("Zanzibar", SECRET_NAME, "quarante", "exemple.be"):
        assert needle not in caplog.text, needle
        assert needle not in json.dumps(agent._history, ensure_ascii=False), needle
        for path in tmp_path.rglob("*"):
            if path.is_file() and path.name != "config.json":
                assert needle not in path.read_text(encoding="utf-8", errors="replace"), (needle, path.name)
    written = {p.name for p in tmp_path.rglob("*") if p.is_file()}
    assert "memory.json" in written and any(n.endswith(".jsonl") for n in written)   # on a bien regardé là où ça écrit


def test_the_log_lines_are_numbers_and_closed_reasons_only(box, caplog):
    key, agent, _ = box
    caplog.set_level(logging.INFO, logger="clovis.pc")
    agent.desk.lock.update(False)
    request("/api/pc/call", key, call(text=LEAKY_REFUSED, id="r1"))
    request("/api/pc/call", key, call())
    ready = json.loads(request("/api/copilot/pending?since=0&wait=0", key)[1])["ready"]
    request("/api/copilot/deliver", key, deliver_body(ready[-1]["id"], locked=True))
    request("/api/copilot/deliver", key, deliver_body(ready[-1]["id"]))
    lines = [r.getMessage() for r in caplog.records if r.name == "clovis.pc"]
    assert lines == ["pc : refus (lien)", "pc : appel accepté (%d car., priorité 3)" % len(SECRET_TEXT),
                     "pc : annoncé verrouillé", "pc : émis"]


def test_the_history_keeps_a_marker_with_a_length_not_the_text(box):
    key, agent, _ = box
    agent.desk.lock.update(False)
    request("/api/pc/call", key, call())
    ready = json.loads(request("/api/copilot/pending?since=0&wait=0", key)[1])["ready"]
    request("/api/copilot/deliver", key, deliver_body(ready[-1]["id"]))
    contents = [m["content"] for m in agent._history]
    assert contents[0] == pc_call.USER_MARK and re.fullmatch(r"\[message du PC dit, [0-9]+ car\.\]", contents[1])
    assert len(contents) == 2 and SECRET_TEXT not in str(agent._history) and SECRET_NAME not in str(agent._history)
