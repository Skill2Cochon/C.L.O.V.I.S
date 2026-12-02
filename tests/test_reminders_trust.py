"""1.44, lot C : rappels de confiance. R3 (écrire seulement sur demande), R5 (rappel relu après écriture), R6 (pas de
doublon), `record` dans `run`, messages d'échec propres aux rappels. Noms et textes inventés."""
from jarvis import agent_reminders, note_tally, reminders
from tests.test_budget import T0, Clock, ListPhone
from tests.test_notes import make, say
from tests.test_reminders import REQUEST, TEXT, attach, remind_call


def _store(tmp_path, clock=None):
    return reminders.Reminders(tmp_path / "r.json", lambda: {}, clock or Clock())


def _failing_readback(store):
    """Faux `_load` à compteur : les lectures qui suivent l'écriture rendent l'ancien contenu (rien d'écrit)."""
    real = store._load
    before = real()
    calls = {"n": 0}

    def load():
        calls["n"] += 1
        return real() if calls["n"] == 1 else before

    store._load = load
    return calls


# ---------------------------------------------------------------- R3


def test_remind_without_saving_word_is_pas_demande(tmp_path, monkeypatch):
    """« demain à 9 h dentiste » : l'heure se lit, le texte est dans la demande, mais rien ne parle de rappel."""
    ListPhone(monkeypatch)
    clock = Clock()
    jarvis, _, _, _, _ = make(tmp_path, clock)
    store = attach(tmp_path, jarvis, clock)
    results = say(monkeypatch, jarvis, "demain à 9 h dentiste",
                  [remind_call(text="dentiste"), {"role": "assistant", "content": "x"}])
    assert store.all() == []
    assert "n'a pas demandé de noter" in results[-1]
    assert agent_reminders.outcome(jarvis)[0] == "pas_demande"


def test_refusal_pas_demande_comes_after_tiers_and_correction_still_passes(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clock = Clock()
    jarvis, _, _, _, _ = make(tmp_path, clock)
    attach(tmp_path, jarvis, clock)
    jarvis._from_user = True
    jarvis._request_text = "plutôt à seize heures appeler le garage"
    assert agent_reminders.refusal(jarvis, TEXT) == ""
    jarvis._request_text = "demain à 9 h appeler le garage"
    assert agent_reminders.refusal(jarvis, TEXT) == "pas_demande"
    jarvis._third_party = True
    assert agent_reminders.refusal(jarvis, TEXT) == "tiers"


# ---------------------------------------------------------------- R5


def test_reminder_readback_mismatch_is_relecture(tmp_path):
    store = _store(tmp_path)
    _failing_readback(store)
    assert store.add(T0 + 600, "appeler le garage") == (None, "relecture")


def test_reminder_readback_ok_returns_the_row(tmp_path):
    store = _store(tmp_path)
    entry, failure = store.add(T0 + 600, "appeler le garage")
    assert failure == "" and store.get(entry["id"])["text"] == "appeler le garage"


def test_readback_unreadable_is_relecture_and_never_rewritten(tmp_path):
    store = _store(tmp_path)
    store._load = lambda: None
    store._synced = lambda now: []   # la lecture d'avant a réussi, celle d'après échoue
    assert store.add(T0 + 600, "x")[1] == "relecture"


# ---------------------------------------------------------------- R6


def test_redit_after_readback_failure_no_duplicate(tmp_path):
    store = _store(tmp_path)
    calls = _failing_readback(store)
    assert store.add(T0 + 600, "appeler le garage")[1] == "relecture"
    del store._load   # retour à la vraie lecture : le rappel est bien sur disque
    again, failure = store.add(T0 + 700, "Appeler le garage")
    assert failure == "" and len(store.all()) == 1 and again["id"] == store.all()[0]["id"]
    assert calls["n"] >= 2


def test_same_reminder_twice_is_written_once(tmp_path, monkeypatch):
    store = _store(tmp_path)
    first, _ = store.add(T0 + 600, "appeler le garage")
    saves = []
    real = store._save
    monkeypatch.setattr(store, "_save", lambda rows: saves.append(1) or real(rows))
    second, failure = store.add(T0 + 660, "appeler le garage")
    assert failure == "" and second["id"] == first["id"] and saves == [] and len(store.all()) == 1


def test_same_text_two_hours_apart_or_created_ten_minutes_ago_is_a_new_reminder(tmp_path):
    clock = Clock()
    store = _store(tmp_path, clock)
    store.add(T0 + 600, "appeler le garage")
    assert store.add(T0 + 600 + 7200, "appeler le garage")[0]["due"] == T0 + 600 + 7200
    clock.now = T0 + 601
    assert store.add(T0 + 700, "appeler le garage")[0]["due"] == T0 + 700
    assert len(store.all()) == 3


def test_duplicate_is_found_even_when_the_store_is_full(tmp_path):
    store = _store(tmp_path)
    first, _ = store.add(T0 + 600, "rappel 0")
    for n in range(1, reminders.ACTIVE_MAX):
        store.add(T0 + 600 + n * 3600, "rappel %d" % n)
    assert store.add(T0 + 610, "rappel 0")[0]["id"] == first["id"]


# ---------------------------------------------------------------- run


def test_failure_message_is_reminder_not_note(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clock = Clock()
    jarvis, _, _, _, _ = make(tmp_path, clock)
    store = attach(tmp_path, jarvis, clock)
    _failing_readback(store)
    results = say(monkeypatch, jarvis, REQUEST, [remind_call(), {"role": "assistant", "content": "x"}])
    assert results[-1] == agent_reminders.ERRORS["relecture"] and "écriture non relue" in results[-1]
    for key in ("vide", "trop_long", "plein", "fichier", "ecriture"):
        assert "rappel" in agent_reminders.ERRORS[key].lower() and "note" not in agent_reminders.ERRORS[key].lower()


def test_run_records_attempts(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clock = Clock()
    jarvis, _, _, _, _ = make(tmp_path, clock)
    attach(tmp_path, jarvis, clock)
    say(monkeypatch, jarvis, REQUEST, [remind_call(text="faire un virement"), remind_call("r2"),
                                       {"role": "assistant", "content": "x"}])
    tried = note_tally.attempts(jarvis)
    assert [(a.action, a.key, a.reason) for a in tried] == [("remind", "", "hors_demande"), ("remind", "", "ok")]
    assert tried[1].words == tuple(agent_reminders.notes.words(TEXT))
