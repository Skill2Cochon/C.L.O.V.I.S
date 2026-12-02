"""1.44, lot B : notes dignes de confiance (R3 écrire seulement sur demande, R4 relecture, R7 note redite, bilan)."""
from clovis import note_claim, note_tally, notes
from tests.test_budget import Clock, ListPhone
from tests.test_notes import make, notes_call, say


def test_write_without_saving_word_is_pas_demande(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, _, _, store, _ = make(tmp_path)
    results = say(monkeypatch, clovis, "demain je suis chez le dentiste",
                  [notes_call(action="write_note", name="dentiste", text="chez le dentiste demain"),
                   {"role": "assistant", "content": "Compris."}])
    assert results == [notes.REFUSALS["pas_demande"]]
    assert store.entries() == []
    assert note_tally.attempts(clovis)[0].reason == "pas_demande"


def test_pas_demande_also_covers_add_item(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, _, _, store, _ = make(tmp_path)
    results = say(monkeypatch, clovis, "lait et pain",
                  [notes_call(action="add_item", name="lait", text="pain"),
                   {"role": "assistant", "content": "ok"}])
    assert results == [notes.REFUSALS["pas_demande"]]
    assert store.entries() == []


def test_correction_plutot_still_writes(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, _, _, store, _ = make(tmp_path)
    results = say(monkeypatch, clovis, "plutôt dentiste mardi",
                  [notes_call(action="write_note", name="dentiste", text="dentiste mardi"),
                   {"role": "assistant", "content": "ok"}])
    assert results == ["Note enregistrée."]
    assert store.find("dentiste")["text"] == "dentiste mardi"


def test_correction_words_are_the_same_as_notes():
    assert note_claim.CORRECTION_WORDS == notes._CORRECTIONS


def test_destructive_actions_keep_their_strict_rule(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, _, _, store, _ = make(tmp_path)
    store.add_item("courses", "lait")
    results = say(monkeypatch, clovis, "supprime le lait des courses",
                  [notes_call(action="remove_item", name="courses", text="lait"),
                   {"role": "assistant", "content": "ok"}])
    assert results == ["Fait. Liste « courses » : 0 élément(s)."]


class _FlakyLoad:
    """Faux `_load` à compteur : 1er appel = vrai contenu, suivants = `after` (ancien contenu ou None)."""

    def __init__(self, store, after):
        self.real, self.after, self.calls = store._load, after, 0
        store._load = self

    def __call__(self):
        self.calls += 1
        return self.real() if self.calls == 1 else self.after


def test_readback_mismatch_is_relecture(tmp_path):
    store = notes.NotesStore(tmp_path / notes.FILE_NAME, dict, Clock())
    store.write_note("plombier", "appeler")
    old = store._load()
    _FlakyLoad(store, old)
    outcome = store.write_note("plombier", "apporter la facture")
    assert outcome.reason == "relecture"


def test_readback_unreadable_never_rewritten(tmp_path):
    store = notes.NotesStore(tmp_path / notes.FILE_NAME, dict, Clock())
    saves = []
    real_save = store._save
    store._save = lambda data: saves.append(1) or real_save(data)
    _FlakyLoad(store, None)
    assert store.add_item("courses", "lait").reason == "relecture"
    assert saves == [1]


def test_readback_ok_in_normal_use(tmp_path):
    store = notes.NotesStore(tmp_path / notes.FILE_NAME, dict, Clock())
    assert store.add_item("courses", "lait").ok
    assert store.delete("courses").ok


def test_relecture_message_does_not_claim_saved():
    assert "Ne dis pas que c'est noté" in notes.ERRORS["relecture"]


def test_same_note_redit_not_doubled(tmp_path):
    store = notes.NotesStore(tmp_path / notes.FILE_NAME, dict, Clock())
    assert store.write_note("plombier", "appeler jeudi").ok
    saves = []
    real_save = store._save
    store._save = lambda data: saves.append(1) or real_save(data)
    assert store.write_note("plombier", "Appeler jeudi").ok
    assert store.find("plombier")["text"] == "appeler jeudi"
    assert saves == []
    assert store.write_note("plombier", "apporter la facture").ok
    assert store.write_note("plombier", "appeler jeudi").ok   # seule la dernière ligne compte
    assert store.find("plombier")["text"].count("appeler jeudi") == 2


def test_run_records_attempts(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, _, _, store, _ = make(tmp_path)
    say(monkeypatch, clovis, "note dentiste mardi",
        [notes_call(action="write_note", name="dentiste", text="dentiste mardi"),
         {"role": "assistant", "content": "ok"}])
    found = note_tally.attempts(clovis)
    assert [(a.action, a.key, a.reason, a.words) for a in found] == [
        ("write_note", "dentiste", "ok", ("dentiste", "mardi"))]
    assert note_tally.tally(found).ok == 1


def test_run_records_refusal_and_success_in_order(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, _, _, store, _ = make(tmp_path)
    say(monkeypatch, clovis, "note dentiste mardi",
        [notes_call("a", action="write_note", name="dentiste", text="vendredi"),
         notes_call("b", action="write_note", name="dentiste", text="dentiste mardi"),
         {"role": "assistant", "content": "ok"}])
    assert [a.reason for a in note_tally.attempts(clovis)] == ["hors_demande", "ok"]


def test_attempts_never_in_the_journal(tmp_path, monkeypatch, caplog):
    ListPhone(monkeypatch)
    clovis, _, j, store, _ = make(tmp_path)
    with caplog.at_level("DEBUG"):
        say(monkeypatch, clovis, "note dentiste mardi",
            [notes_call(action="write_note", name="dentiste", text="dentiste mardi"),
             {"role": "assistant", "content": "ok"}])
    assert "mardi" not in caplog.text
