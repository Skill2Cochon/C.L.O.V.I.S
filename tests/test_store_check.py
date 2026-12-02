"""1.44, lot A : contrôles purs de relecture et de doublon (R4 à R7)."""
from clovis import store_check

NOW = 10_000.0


def entry(**changes):
    return {"id": 4, "kind": "note", "name": "Idées", "text": "un\ndeux", "items": [], **changes}


def reminder(**changes):
    return {"id": "b800000001", "due": NOW + 600, "text": "Appeler Paul", "created": NOW - 90, "state": "attente",
            "said_at": 0, **changes}


# ---------------------------------------------------------------- R4

def test_note_readback_ok_when_the_entry_is_there():
    assert store_check.note_readback_ok({"entries": [entry()]}, entry(), 4) is True


def test_note_readback_missing_entry_is_not_ok():
    assert store_check.note_readback_ok({"entries": []}, entry(), 4) is False


def test_note_readback_unreadable_is_not_ok():
    assert store_check.note_readback_ok(None, entry(), 4) is False
    assert store_check.note_readback_ok(None, None, 4) is False


def test_note_readback_old_content_is_not_ok():
    assert store_check.note_readback_ok({"entries": [entry(text="un")]}, entry(), 4) is False
    assert store_check.note_readback_ok({"entries": [entry(name="Autre")]}, entry(), 4) is False
    old_items = [{"text": "lait", "done": False}]
    assert store_check.note_readback_ok({"entries": [entry(items=old_items)]}, entry(), 4) is False


def test_note_readback_ignores_other_entries():
    data = {"entries": [entry(id=1, text="x"), entry()]}
    assert store_check.note_readback_ok(data, entry(), 4) is True


def test_note_readback_erasure_needs_the_id_gone():
    assert store_check.note_readback_ok({"entries": [entry(id=1)]}, None, 4) is True
    assert store_check.note_readback_ok({"entries": [entry()]}, None, 4) is False


def test_note_readback_bad_shape_is_not_ok():
    assert store_check.note_readback_ok({"entries": "x"}, entry(), 4) is False


# ---------------------------------------------------------------- R5

def test_reminder_readback_ok():
    assert store_check.reminder_readback_ok([reminder()], reminder()) is True


def test_reminder_readback_missing_or_unreadable():
    assert store_check.reminder_readback_ok([], reminder()) is False
    assert store_check.reminder_readback_ok(None, reminder()) is False


def test_reminder_readback_changed_row_is_not_ok():
    assert store_check.reminder_readback_ok([reminder(due=NOW + 1)], reminder()) is False
    assert store_check.reminder_readback_ok([reminder(text="Autre")], reminder()) is False
    assert store_check.reminder_readback_ok([reminder(state="dit")], reminder()) is False


# ---------------------------------------------------------------- R6

def test_same_pending_duplicate_at_90_seconds():
    row = reminder()
    assert store_check.same_pending([row], NOW + 610, "appeler paul.", NOW) is row


def test_same_pending_two_hours_apart_is_another_reminder():
    assert store_check.same_pending([reminder()], NOW + 600 + 7200, "Appeler Paul", NOW) is None


def test_same_pending_created_ten_minutes_ago_is_another_reminder():
    assert store_check.same_pending([reminder(created=NOW - 600)], NOW + 600, "Appeler Paul", NOW) is None


def test_same_pending_window_edges_are_inclusive():
    row = reminder(created=NOW - 300)
    assert store_check.same_pending([row], NOW + 600 + 300, "Appeler Paul", NOW) is row
    assert store_check.same_pending([row], NOW + 600 + 301, "Appeler Paul", NOW) is None


def test_same_pending_only_waiting_counts():
    """Reprise 1.44 (m2) : un jumeau « prêt » a une échéance passée ; le rendre ferait dire une heure déjà passée."""
    assert store_check.same_pending([reminder(state="dit")], NOW + 600, "Appeler Paul", NOW) is None
    assert store_check.same_pending([reminder(state="perime")], NOW + 600, "Appeler Paul", NOW) is None
    assert store_check.same_pending([reminder(state="pret")], NOW + 600, "Appeler Paul", NOW) is None
    waiting = reminder()
    assert store_check.same_pending([waiting], NOW + 600, "Appeler Paul", NOW) is waiting


def test_same_pending_other_text_is_another_reminder():
    assert store_check.same_pending([reminder()], NOW + 600, "Appeler Marie", NOW) is None


def test_same_pending_tolerates_bad_rows():
    rows = [{"state": "attente"}, reminder(due="x")]
    assert store_check.same_pending(rows, NOW + 600, "Appeler Paul", NOW) is None


# ---------------------------------------------------------------- R7

def test_already_written_last_line_only():
    assert store_check.already_written("un\ndeux", "Deux.") is True
    assert store_check.already_written("un\ndeux", "un") is False
    assert store_check.already_written("un\ndeux\n", "deux") is True


def test_already_written_empty_cases():
    assert store_check.already_written("", "un") is False
    assert store_check.already_written("un", "") is False
    assert store_check.already_written("un", "   ") is False


def test_already_written_multi_line_addition_compares_the_tail():
    assert store_check.already_written("a\nb\nc", "b\nc") is True
    assert store_check.already_written("a\nb\nc", "a\nc") is False
