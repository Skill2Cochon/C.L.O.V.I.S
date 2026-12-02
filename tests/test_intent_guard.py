"""1.52 : un texte venu d'un tiers ne lance rien (`policy.intent_guard`), requête bornée, et aucune carte d'accord pour
ces gestes réversibles (même traitement que `device` dans les trois `confirm_mode`)."""
import pytest

from clovis import policy

SEARCH = {"action": "search", "query": "du jazz"}


@pytest.mark.parametrize("tool,args", [
    ("media", SEARCH), ("place", {"query": "la gare", "mode": "d"}),
    ("device", {"action": "timer", "seconds": 60}), ("device", {"action": "alarm", "hour": 7, "minute": 0})])
def test_refused_in_a_copilot_turn(tool, args):
    assert policy.intent_guard(tool, args, True) == "copilote"
    assert policy.intent_guard(tool, args, False) is None


@pytest.mark.parametrize("tool,args", [
    ("media", {"action": "now"}), ("media", {"action": "pause"}), ("media", {"action": "next"}),
    ("device", {"action": "volume_up"}), ("device", {"action": "torch_on"}), ("device", {"action": "battery"}),
    ("device", {"action": "volume", "level": 3}), ("open_link", {"link": "https://exemple.invalide"})])
def test_reversible_gestures_stay_allowed_in_a_copilot_turn(tool, args):
    assert policy.intent_guard(tool, args, True) is None


@pytest.mark.parametrize("query", ["", "   ", "x" * 201, "a\nb", "a\x00b", "a\x1fb", "a\x7fb"])
@pytest.mark.parametrize("tool,args", [("media", {"action": "search"}), ("place", {"mode": "d"})])
def test_bad_queries_are_refused(tool, args, query):
    assert policy.intent_guard(tool, {**args, "query": query}, False) == "bad_query"


def test_a_query_of_200_characters_passes_and_accents_are_fine():
    assert policy.intent_guard("media", {"action": "search", "query": "é" * 200}, False) is None
    assert policy.intent_guard("place", {"query": "Rue de l'Église, 1000 Bruxelles"}, False) is None


def test_a_non_text_query_is_bad():
    assert policy.intent_guard("media", {"action": "search", "query": 42}, False) == "bad_query"
    assert policy.intent_guard("place", {}, False) == "bad_query"


def test_only_search_looks_at_the_query_of_the_media_tool():
    assert policy.intent_guard("media", {"action": "pause"}, False) is None
    assert policy.intent_guard("media", {"action": "now", "query": "x" * 500}, False) is None


def test_the_copilot_refusal_comes_before_the_query_check():
    assert policy.intent_guard("media", {"action": "search", "query": ""}, True) == "copilote"


def test_unknown_tools_and_non_dict_args_are_left_alone():
    assert policy.intent_guard("read_screen", {}, True) is None
    assert policy.intent_guard("media", "pas un dict", False) is None


@pytest.mark.parametrize("mode", [policy.CONFIRM_NEVER, policy.CONFIRM_MONEY_SYSTEM, policy.CONFIRM_ALWAYS])
@pytest.mark.parametrize("tool", ["media", "place", "device"])
def test_no_confirmation_card_for_these_tools(tool, mode):
    assert policy.needs_confirmation(tool, mode=mode) is None


def test_the_new_tools_are_not_acting_tools_and_not_confirm_tools():
    assert not {"media", "place"} & policy.ACTING_TOOLS and not {"media", "place"} & policy.CONFIRM_TOOLS


# ---------------------------------------------------------------- 1.52 reprise : un tour qui a lu un texte de tiers

@pytest.mark.parametrize("tool,args", [
    ("media", SEARCH), ("place", {"query": "la gare", "mode": "d"}),
    ("device", {"action": "timer", "seconds": 60}), ("device", {"action": "alarm", "hour": 4, "minute": 0})])
def test_a_turn_that_read_third_party_text_launches_nothing(tool, args):
    assert policy.intent_guard(tool, args, False, True) == "lu"
    assert policy.intent_guard(tool, args, True, True) == "copilote"   # le copilote passe avant
    assert policy.intent_guard(tool, args, False, False) is None


@pytest.mark.parametrize("tool,args", [
    ("media", {"action": "pause"}), ("media", {"action": "next"}), ("media", {"action": "now"}),
    ("device", {"action": "volume_up"}), ("device", {"action": "torch_on"})])
def test_pause_next_volume_and_lamp_stay_free_after_a_read(tool, args):
    assert policy.intent_guard(tool, args, False, True) is None
