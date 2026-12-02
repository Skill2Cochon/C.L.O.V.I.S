"""Ordre de silence (1.66, notes internes § 3 et 7.4 T1, T2) : les constantes de policy sont égales au
contrat partagé avec l'app, les 40 cas passent `stop_order`, et aucune formule n'est jamais un accord."""
import json
from pathlib import Path

import pytest

from jarvis import policy

CONTRACT = json.loads((Path(__file__).parent / "fixtures" / "silence_contract.json").read_text(encoding="utf-8"))


def test_the_contract_has_forty_cases():
    assert len(CONTRACT["cases"]) == 40


def test_t1_policy_constants_equal_the_contract():
    assert set(policy.SILENCE_PHRASES) == set(CONTRACT["phrases"])
    assert set(policy.SILENCE_HEADS) == set(CONTRACT["heads"])
    assert set(policy.SILENCE_TAILS) == set(CONTRACT["tails"])
    assert policy.SILENCE_MAX_WORDS == CONTRACT["max_words"]
    assert policy.SILENCE_MAX_USEFUL == CONTRACT["max_useful"]


def test_tais_toi_left_the_abandon_phrases():
    assert "tais toi" not in policy.ABANDON_PHRASES
    assert "tais toi" in policy.SILENCE_PHRASES


@pytest.mark.parametrize("case", CONTRACT["cases"], ids=[c["text"] for c in CONTRACT["cases"]])
def test_t1_the_forty_cases(case):
    assert policy.stop_order(case["text"], case["name"]) == case["expected"]


def test_silence_words_are_stop_words():
    for phrase in CONTRACT["phrases"]:
        assert set(phrase.split()) <= policy.STOP_WORDS


def test_a_chosen_name_cannot_remove_a_silence_word():
    assert policy.stop_order("silence", "Silence") == "silence"


@pytest.mark.parametrize("phrase", CONTRACT["phrases"])
def test_t2_a_silence_phrase_is_never_an_agreement(phrase):
    assert policy.spoken_verdict(phrase) is not True
    assert policy.bare_agreement(phrase) is False
    if len(phrase.split()) <= CONTRACT["max_words"]:   # la garde de 8 mots écarte la seule formule de 9 mots
        assert policy.silence_order(phrase, None) is True
