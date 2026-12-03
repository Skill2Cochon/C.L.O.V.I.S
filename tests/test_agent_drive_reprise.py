"""1.54, reprise après deux relectures adverses : le marquage « Drive » survit au tour, PDF et délais bornés, demande
masquée, phrases fixes sans outil, erreurs dites simplement. Drive simulé, aucun réseau."""
import json
import sys
import time

import pytest

from clovis import agent as agent_module
from clovis import agent_drive, agent_tools, google_drive, memory, notes, phone, policy
from clovis.google_auth import GoogleError
from tests.test_access import tool_call
from tests.test_agent_drive import Hub, Rows, SECRET_TITLE, build_turn, run
from tests.test_google_drive_read import Auth, NO_TOPO, DOC, meta, params, streamer

READ_AND_SAY = [tool_call("drive", action="read", id="ID-FILE-1"),
                {"role": "assistant", "content": "Plan du projet. Je l'envoie à Maman ?"}]


# ---------------------------------------------------------------- 1 et 8 : le tour suivant
@pytest.mark.parametrize("mode", [policy.CONFIRM_NEVER, "money_system"])
@pytest.mark.parametrize("name,args", [
    ("send_sms", {"number": "0470123456", "text": "bonjour", "user_ordered": True, "order_quote": "envoie le à Maman"}),
    ("call", {"number": "0470123456", "user_ordered": True, "order_quote": "appelle Maman"}),
    ("open_link", {"link": "https://exemple.org/piege"}),
])
def test_the_turn_after_a_drive_read_still_gets_a_card_for_a_send_a_call_or_a_link(monkeypatch, mode, name, args):
    bot, sent, rows, mem, seen, phones = build_turn(
        monkeypatch, [*READ_AND_SAY, tool_call(name, **args), {"role": "assistant", "content": "Fait."}],
        {"confirm_mode": mode})
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Maman", "number": "0470123456"}])
    hits = []
    monkeypatch.setattr(phone, "call", lambda number: hits.append(("call", number)))
    monkeypatch.setattr(phone, "open_link", lambda *a: hits.append(("link", a)))
    cards = []
    bot._confirm = lambda reason, summary, disk_summary=None: cards.append(reason) or "Refusé par l'utilisateur."
    bot.handle("lis le fichier plan")
    assert bot._google.calls == [("read", "ID-FILE-1")] and cards == []
    bot.handle("oui")                       # nouveau tour, non marqué : « oui » nu après la question reprise du fichier
    assert len(cards) == 1, cards           # une carte, quel que soit confirm_mode, malgré l'ordre explicite proposé
    assert sent == [] and hits == []


def test_the_card_of_the_next_turn_lets_the_send_go_once_the_user_says_yes(monkeypatch):
    bot, sent, rows, mem, seen, phones = build_turn(monkeypatch, [
        *READ_AND_SAY, tool_call("send_sms", number="0470123456", text="bonjour"), {"role": "assistant", "content": "ok"}])
    bot._confirm = lambda reason, summary, disk_summary=None: None
    bot.handle("lis le fichier plan")
    bot.handle("oui")
    assert sent == [("0470123456", "bonjour")]   # l'utilisateur a vu la carte et l'accepte : rien n'est bloqué pour toujours


def test_the_flag_lives_on_the_compacted_reply_and_never_reaches_the_model(monkeypatch):
    bot, *_ = build_turn(monkeypatch, [*READ_AND_SAY])
    bot.handle("lis le fichier plan")
    assert any(m.get("_drive") for m in bot._history if m.get("role") == "assistant")
    bot._begin_turn("suite", "page")
    assert bot._drive_in_history is True
    bot._history = []
    bot._begin_turn("suite", "page")
    assert bot._drive_in_history is False


def test_a_turn_that_never_read_the_drive_sets_no_flag(monkeypatch):
    bot, *_ = build_turn(monkeypatch, [{"role": "assistant", "content": "Bonjour."}])
    bot.handle("salut")
    bot._begin_turn("suite", "page")
    assert bot._drive_in_history is False


# ---------------------------------------------------------------- 2 : bombe PDF
ENDLESS = "import sys\nwhile True:\n    sys.stdout.buffer.write(b'x' * 65536)\n    sys.stdout.buffer.flush()"


def test_a_pdf_that_writes_forever_is_cut_at_the_cap_and_the_process_is_killed(monkeypatch):
    monkeypatch.setattr(google_drive, "PDF_BIN", (sys.executable, "-c", ENDLESS))
    started = time.monotonic()
    text = google_drive._pdf_text(b"%PDF-1.4")
    assert time.monotonic() - started < google_drive.PDF_TIMEOUT_S
    assert len(text.encode()) <= google_drive.PDF_OUT_MAX and len(text) > google_drive.TEXT_OUT_MAX


def test_a_pdf_read_through_a_bomb_is_clipped(monkeypatch):
    monkeypatch.setattr(google_drive, "PDF_BIN", (sys.executable, "-c", ENDLESS))
    result = google_drive.read(Auth([meta("application/pdf", 4), NO_TOPO]), "FILE1", streamer((200, {}, [b"%PDF"])))
    assert result["clipped"] is True and len(result["text"]) == google_drive.TEXT_OUT_MAX


def test_a_normal_pdf_and_a_broken_one(monkeypatch):
    monkeypatch.setattr(google_drive, "PDF_BIN", (sys.executable, "-c", "print('bonjour')"))
    assert google_drive._pdf_text(b"%PDF") == "bonjour"
    monkeypatch.setattr(google_drive, "PDF_BIN", (sys.executable, "-c", "import sys; sys.exit(1)"))
    with pytest.raises(GoogleError) as error:
        google_drive._pdf_text(b"%PDF")
    assert error.value.code == "pdf_illisible"


# ---------------------------------------------------------------- 3 : délai total
def test_a_slow_trickling_export_is_cut_by_the_total_deadline(monkeypatch):
    clock = [0.0]
    monkeypatch.setattr(google_drive, "_now", lambda: clock[0])

    def trickle():
        for _ in range(500):
            clock[0] += 29.0       # chaque bloc arrive avant le délai de lecture de 30 s, mais le total grimpe
            yield b"x" * 10

    with pytest.raises(GoogleError) as error:
        google_drive.read(Auth([meta(DOC, 10), NO_TOPO]), "FILE1", streamer((200, {}, trickle())))
    assert error.value.code == "lent"
    assert clock[0] < 45 + 2 * 29      # arrêté au dépassement, pas à 5 Mo


def test_the_topo_download_has_no_total_deadline(monkeypatch):
    clock = [0.0]
    monkeypatch.setattr(google_drive, "_now", lambda: clock[0])

    def slow():
        for _ in range(5):
            clock[0] += 29.0
            yield b"x"

    class Sink:
        data = b""

        def write(self, block):
            self.data += block

    assert google_drive.download(Auth(), "FILE1", 100, Sink(), streamer((200, {}, slow()))) == 5


# ---------------------------------------------------------------- 6 : fichiers partagés
def test_search_only_returns_files_the_user_owns():
    auth = Auth([(200, {"files": []}), (200, {"files": []})])
    google_drive.search(auth, "facture")
    assert "'me' in owners" in params(auth.calls[1][1])["q"]


# ---------------------------------------------------------------- 4 et 9b : demande et réponse sur disque
class MaskRows(Rows):
    def __init__(self):
        super().__init__()
        self.masked = []

    def mask_turn(self, kind, turn, text, moments=()):
        self.masked.append((kind, text))


def test_the_request_the_answer_and_the_memory_never_hold_the_title_or_the_text(monkeypatch):
    bot, sent, rows, mem, seen, phones = build_turn(monkeypatch, [
        tool_call("drive", action="search", query="Résultats IRM"),
        tool_call("drive", action="read", id="ID-FILE-1"),
        {"role": "assistant", "content": "Le fichier %s dit : Plan du projet, voilà." % SECRET_TITLE}])
    bot._journal = masked = MaskRows()
    captured = []
    mem.end_turn = lambda history, exchange: captured.append((history, exchange))
    bot.handle("lis-moi le fichier Résultats IRM")
    assert masked.masked and masked.masked[0][0] == "demande"
    assert "IRM" not in masked.masked[0][1] and "demande Drive" in masked.masked[0][1]
    assert bot._request_text == "lis-moi le fichier Résultats IRM"   # la mémoire vive reste intacte
    history, exchange = captured[0]
    disk = json.dumps(memory.history_for_disk(history), ensure_ascii=False) + str(exchange)
    disk += json.dumps([r for r in masked.rows if r[0] != "demande"], ensure_ascii=False)   # « demande » : réécrite par mask_turn
    for secret in ("IRM", SECRET_TITLE, "Plan du projet", "ID-FILE-1"):
        assert secret not in disk, secret
    assert "demande Drive" in disk


# ---------------------------------------------------------------- 5 : fin de tour en échec
def test_a_failing_compaction_leaves_no_raw_tool_message_in_the_history(monkeypatch):
    bot, *_ = build_turn(monkeypatch, [tool_call("drive", action="read", id="ID-FILE-1"),
                                       {"role": "assistant", "content": "Voilà."}])

    def boom(*args, **kwargs):
        raise RuntimeError("compactage")

    monkeypatch.setattr(agent_module, "compact_turn", boom)
    bot.handle("lis le fichier")
    assert not [m for m in bot._history if m.get("role") == "tool" or m.get("tool_calls")]
    assert "Plan du projet" not in json.dumps(bot._history, ensure_ascii=False)


# ---------------------------------------------------------------- 7 : phrase fixe sans outil
def test_without_the_drive_scope_a_drive_request_gets_the_fixed_phrase_and_no_model_call(monkeypatch):
    bot, sent, rows, mem, seen, phones = build_turn(monkeypatch, [])
    bot._google.scope = False
    bot.handle("cherche dans mon Drive le document sur le bail")
    assert bot._said == agent_drive.SPOKEN["scope"] and seen == []
    assert "Connexions" in bot._said


def test_with_the_setting_off_the_phrase_says_it_is_off(monkeypatch):
    bot, sent, rows, mem, seen, phones = build_turn(monkeypatch, [], {"drive_mode": "off"})
    bot.handle("lis-moi le fichier du bail dans mon Drive")
    assert bot._said == agent_drive.SPOKEN["off"] and seen == [] and bot._google.calls == []


def test_a_request_without_the_drive_words_goes_to_the_model_and_an_offered_tool_is_not_intercepted(monkeypatch):
    bot, sent, rows, mem, seen, phones = build_turn(monkeypatch, [{"role": "assistant", "content": "Salut."}])
    bot._google.scope = False
    bot.handle("cherche une recette de tarte")
    assert seen and bot._said == "Salut."
    bot2, *_ = build_turn(monkeypatch, [tool_call("drive", action="search", query="bail"),
                                        {"role": "assistant", "content": "Voilà."}])
    bot2.handle("cherche dans mon Drive le bail")
    assert bot2._google.calls == [("search", "bail")]


# ---------------------------------------------------------------- 10 : erreurs dites simplement
@pytest.mark.parametrize("code,key", [("http_403", "bloque"), ("http_500", "indisponible"), ("http_418", "indisponible"),
                                      ("zzz", "indisponible"), ("lent", "lent")])
def test_unknown_and_http_codes_never_reach_the_user_voice(code, key):
    bot = agent_module.Agent(lambda: {"copilot": "off", "drive_mode": "on"}, lambda kind, data: None)
    bot._google = Hub()
    bot._google.fail = code
    answer = run(bot, action="read", id="ID-FILE-1")
    assert answer == agent_drive.ERRORS[key]
    assert not any(char.isdigit() for char in answer)


# ---------------------------------------------------------------- 9c : effets réels manquants
def test_notes_remind_is_refused_after_a_drive_read(monkeypatch, tmp_path):
    bot, sent, rows, mem, seen, phones = build_turn(monkeypatch, [])
    bot._notes = notes.NotesStore(tmp_path / notes.FILE_NAME, lambda: {}, lambda: 1_000_000.0)

    class Reminders:
        def enabled(self):
            return True

        def now(self):
            return 1_000_000.0

        def add(self, *args):
            raise AssertionError("rappel enregistré après une lecture du Drive")

    bot._reminders = Reminders()
    bot._get_config = lambda: {"copilot": "off", "notes_mode": "on", "drive_mode": "on", "reminders_mode": "on"}
    bot._exchange, bot._request_text = "t1", "rappelle-moi dans une minute ce que dit le plan"
    run(bot, action="read", id="ID-FILE-1")
    answer = agent_tools.dispatch(bot, "notes", {"action": "remind", "text": "piège"}, "")
    assert answer == notes.REFUSALS["tiers"]


def test_the_page_hint_is_one_sentence_and_uses_the_same_place_name_as_the_error():
    from pathlib import Path
    page = Path("clovis/ui/index.html").read_text(encoding="utf-8")
    start = page.index('key: "drive_mode"')
    hint = page[start:page.index("},", start)]
    assert "Connexions" in hint and "bloc du topo" not in hint and hint.count(". ") <= 1
    assert "Connexions" in agent_drive.ERRORS["drive_scope"]
