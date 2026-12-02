"""1.44, lot A : bilan des écritures du tour (R1). Règles pures : aucun fichier, aucun modèle."""
import logging
from types import SimpleNamespace

import pytest

from clovis import note_claim, note_tally
from clovis.note_tally import Attempt, Tally, tally


def good(action: str, key: str, *words: str) -> Attempt:
    return Attempt(action, key, "ok", tuple(words))


def bad(action: str, key: str, reason: str, *words: str) -> Attempt:
    return Attempt(action, key, reason, tuple(words))


def test_tally_empty_is_no_call():
    assert tally(()) == Tally(0, "")


def test_tally_all_ok():
    result = tally((good("add_item", "courses", "lait"), good("add_item", "courses", "pain"),
                    good("remind", "", "appeler", "paul")))
    assert (result.ok, result.open_fail, result.ok_remind, result.open_remind) == (3, "", 1, False)


def test_text_refused_then_reworded_ok_is_repaired():
    result = tally((bad("add_item", "courses", "hors_demande", "acheter", "du", "lait"),
                    good("add_item", "courses", "lait")))
    assert result == Tally(1, "")


def test_text_refused_then_longer_ok_is_repaired():
    result = tally((bad("write_note", "idee", "hors_demande", "lait"),
                    good("write_note", "idee", "lait", "demain")))
    assert result.open_fail == ""


def test_text_refused_then_other_item_ok_stays_open():
    result = tally((bad("add_item", "courses", "hors_demande", "lait"), good("add_item", "courses", "pain")))
    assert result == Tally(1, "hors_demande")


def test_text_refused_other_action_ok_stays_open():
    result = tally((bad("add_item", "courses", "secret", "lait"), good("write_note", "courses", "lait")))
    assert result.open_fail == "secret"


def test_ok_then_fail_is_partial():
    result = tally((good("add_item", "courses", "pain"), bad("add_item", "courses", "hors_demande", "lait")))
    assert result == Tally(1, "hors_demande")


def test_ok_then_deja_same_item_is_ok():
    result = tally((good("add_item", "courses", "lait"), bad("add_item", "courses", "deja", "lait")))
    assert result == Tally(1, "")


def test_deja_then_ok_same_item_is_ok():
    result = tally((bad("add_item", "courses", "deja", "lait"), good("add_item", "courses", "lait")))
    assert result == Tally(1, "")


def test_deja_with_other_item_or_list_stays_open():
    other_item = tally((good("add_item", "courses", "pain"), bad("add_item", "courses", "deja", "lait")))
    other_list = tally((good("add_item", "fete", "lait"), bad("add_item", "courses", "deja", "lait")))
    assert other_item.open_fail == other_list.open_fail == "deja"


def test_name_refused_then_other_name_ok_is_repaired():
    result = tally((bad("add_item", "xx", "nom_hors_demande", "lait"), good("add_item", "courses", "lait")))
    assert result == Tally(1, "")


def test_name_refused_after_the_success_is_not_repaired():
    result = tally((good("add_item", "courses", "lait"), bad("add_item", "xx", "nom_hors_demande", "pain")))
    assert result.open_fail == "nom_hors_demande"


def test_type_refused_then_add_item_ok_is_repaired():
    result = tally((bad("write_note", "courses", "type", "lait"), good("add_item", "courses", "lait")))
    assert result == Tally(1, "")


def test_empty_text_refused_then_ok_is_repaired():
    assert tally((bad("write_note", "idee", "vide"), good("write_note", "idee", "lait"))).open_fail == ""


def test_remind_refused_then_other_ok_is_partial():
    result = tally((bad("remind", "", "hors_demande", "appeler", "paul"), good("remind", "", "acheter", "lait")))
    assert result == Tally(1, "hors_demande", ok_remind=1, open_remind=True)


def test_remind_failure_is_not_repaired_by_a_note_success():
    result = tally((bad("remind", "", "vide"), good("add_item", "courses", "lait")))
    assert result.open_fail == "vide" and result.open_remind is True and result.ok_remind == 0


def test_open_fail_is_the_last_unrepaired_one():
    result = tally((bad("add_item", "a", "secret", "x"), bad("add_item", "a", "trop_long", "y")))
    assert result == Tally(0, "trop_long")


def test_tally_accepts_a_list():
    assert tally([good("add_item", "courses", "lait")]).ok == 1


# ---------------------------------------------------------------- judge (branchement)

def test_judge_positional_calls_unchanged():
    assert note_claim.judge("C'est noté.", "ok", "") is None
    assert note_claim.judge("C'est noté.", "hors_demande", "") == note_claim.NOT_SAVED["hors_demande"]
    assert note_claim.judge("Je te le rappellerai.", "", "") == note_claim.RETRY
    assert note_claim.judge("Je te le rappellerai.", "ok", "") == note_claim.PARTIAL_NO_REMIND
    assert note_claim.judge("x", "ok", "heure", "pas d'heure") == (
        note_claim.PARTIAL_NOTE + " : Je n'ai rien programmé. pas d'heure")   # règle d'avant, octet pour octet
    assert note_claim.judge("C'est noté.", "ok", "", tally=None) is None


def test_judge_empty_tally_falls_back_to_the_old_rule():
    assert note_claim.judge("C'est noté.", "", "", tally=Tally(0, "")) == note_claim.RETRY
    assert note_claim.judge("C'est noté.", "ok", "", tally=Tally(0, "")) is None


def test_judge_tally_all_ok_keeps_the_reply_even_when_the_last_outcome_was_a_failure():
    assert note_claim.judge("C'est noté.", "deja", "", tally=Tally(1, "")) is None


def test_judge_tally_refused_then_other_ok_is_partial():
    reply = note_claim.judge("C'est noté.", "ok", "", tally=Tally(1, "hors_demande"))
    assert reply == "J'ai noté une partie, pas tout : " + note_claim._tail(
        note_claim.NOT_SAVED["hors_demande"])


def test_judge_tally_ok_then_refused_is_partial_not_nothing_noted():
    reply = note_claim.judge("C'est noté.", "hors_demande", "", tally=Tally(1, "hors_demande"))
    assert reply.startswith("J'ai noté une partie, pas tout : ") and "Je n'ai rien noté" not in reply


def test_judge_tally_nothing_written_says_the_reason():
    assert note_claim.judge("x", "ok", "", tally=Tally(0, "secret")) == note_claim.NOT_SAVED["secret"]
    reply = note_claim.judge("x", "", "", tally=Tally(0, "heure", open_remind=True), remind_detail="Pas d'heure.")
    assert reply == note_claim.remind_not_saved("heure", "Pas d'heure.")


def test_judge_tally_remind_side_partial():
    reply = note_claim.judge("x", "", "", tally=Tally(1, "hors_demande", ok_remind=1, open_remind=True))
    assert reply == "J'ai programmé une partie, pas tout : " + note_claim._tail(
        note_claim.remind_not_saved("hors_demande"))


def test_judge_tally_clean_still_checks_the_reminder_promise():
    assert note_claim.judge("Je te le rappellerai.", "", "", tally=Tally(1, "")) == note_claim.PARTIAL_NO_REMIND
    assert note_claim.judge("Je te le rappellerai.", "", "", tally=Tally(1, "", ok_remind=1)) is None


# ---------------------------------------------------------------- stockage

def test_record_keeps_the_order_and_resets_per_exchange():
    agent = SimpleNamespace(_exchange=3)
    first, second = good("add_item", "courses", "lait"), bad("add_item", "courses", "secret", "pain")
    note_tally.record(agent, first)
    note_tally.record(agent, second)
    assert note_tally.attempts(agent) == (first, second)
    agent._exchange = 4
    assert note_tally.attempts(agent) == ()
    note_tally.record(agent, second)
    assert note_tally.attempts(agent) == (second,)


def test_attempts_without_any_record_is_empty():
    assert note_tally.attempts(SimpleNamespace(_exchange=1)) == ()


def test_record_never_in_trace_or_log(caplog):
    agent = SimpleNamespace(_exchange=1)
    with caplog.at_level(logging.DEBUG, logger="clovis.agent"), caplog.at_level(logging.DEBUG, logger="clovis.trace"):
        note_tally.record(agent, good("add_item", "listesecrete", "motsecret"))
        text = note_tally.log_line(1, tally(note_tally.attempts(agent)), False)
    assert "motsecret" not in caplog.text and "listesecrete" not in caplog.text
    assert "motsecret" not in text and "listesecrete" not in text


@pytest.mark.parametrize("result, replaced, expected", [
    (Tally(2, ""), False, "notes : bilan tour 7 : réussites 2, échec ouvert aucun, réponse remplacée non"),
    (Tally(1, "hors_demande"), True,
     "notes : bilan tour 7 : réussites 1, échec ouvert hors_demande, réponse remplacée oui"),
])
def test_log_line_has_numbers_and_classes_only(result, replaced, expected):
    assert note_tally.log_line(7, result, replaced) == expected


# ---------------------------------------------------------------- 1.44, reprise après relectures (M3, M2)

def test_name_refused_then_success_on_other_words_stays_open():
    result = tally((bad("write_note", "rdv", "nom_hors_demande", "dentiste", "jeudi"), good("add_item", "courses", "lait")))
    assert result.open_fail == "nom_hors_demande"


def test_type_refused_then_unrelated_success_stays_open():
    assert tally((bad("write_note", "courses", "type", "dentiste"), good("add_item", "courses", "lait"))).open_fail == "type"


def test_secret_text_never_repaired_by_a_shorter_text():
    result = tally((bad("write_note", "portail", "secret", "le", "code", "4821"), good("write_note", "portail", "le", "code")))
    assert result.open_fail == "secret"
    longer = tally((bad("write_note", "portail", "trop_long", "le", "code"), good("write_note", "portail", "le", "code", "x")))
    assert longer.open_fail == ""


def test_judge_partial_names_the_family_that_really_succeeded():
    reply = note_claim.judge("Fait.", "", "", tally=Tally(1, "secret", ok_remind=1, open_remind=False))
    assert reply.startswith(note_claim.PARTIAL_REMIND) and "une partie" not in reply
    reply = note_claim.judge("Fait.", "", "", tally=Tally(1, "heure", ok_remind=0, open_remind=True))
    assert reply.startswith(note_claim.PARTIAL_NOTE) and "une partie" not in reply
