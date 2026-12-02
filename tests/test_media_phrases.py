"""1.52 : phrases reconnues sans modèle (jarvis/media_phrases.py). Phrase ENTIÈRE seulement, jamais `startswith`."""
import pytest

from jarvis import media_phrases

CASES = {
    "pause": ["pause", "Pause.", "mets en pause", "Mets en pause !", "coupe la musique", "Hey Jarvis, pause"],
    "play": ["reprends", "Reprends.", "remets la musique"],
    "next": ["suivant", "Suivant !", "chanson suivante", "passe", "Jarvis, passe"],
    "previous": ["précédent", "Précédent", "chanson précédente"],
    "volume_up": ["monte le son", "Monte le son.", "plus fort"],
    "volume_down": ["baisse le son", "moins fort", "Moins fort !"],
    "torch_on": ["allume la lampe", "Allume la lampe."],
    "torch_off": ["éteins la lampe", "Éteins la lampe !", "eteins la lampe"],
}


@pytest.mark.parametrize("action,text", [(a, t) for a, texts in CASES.items() for t in texts])
def test_each_phrase_gives_its_action(action, text):
    assert media_phrases.phrase(text) == action


@pytest.mark.parametrize("text", ["lampe", "Lampe.", "lecture", "Lecture !", "la lampe", "musique", "son", "le son"])
def test_ambiguous_single_words_are_not_taken(text):
    assert media_phrases.phrase(text) is None


@pytest.mark.parametrize("text", ["stop", "arrête", "arrête-toi", "annule", "annule tout", "stoppe"])
def test_stop_words_belong_to_the_running_request(text):
    assert media_phrases.phrase(text) is None


@pytest.mark.parametrize("text", [
    "mets du Stromae", "emmène-moi à la gare", "réveille-moi à 7 h", "quel est ce titre ?", "suivant le menu du jour",
    "pause café", "passe-moi le sel", "monte le son de la télé du salon", "allume la lampe du salon",
    "éteins la lampe de chevet", "plus fort que moi", "reprends mon message", "remets la musique de tout à l'heure",
    "peux-tu mettre en pause", "mets en pause la vidéo et envoie un message", "", "   ", None])
def test_longer_phrases_go_to_the_model(text):
    assert media_phrases.phrase(text) is None


def test_the_assistant_name_in_front_is_ignored_with_a_custom_name():
    assert media_phrases.phrase("Hey Max, suivant", "Max") == "next"
    assert media_phrases.phrase("Max, pause", "Max") == "pause"
    assert media_phrases.phrase("Jarvis, pause", "Max") == "pause"


def test_actions_split_between_music_and_lamp():
    assert media_phrases.LAMP_ACTIONS == frozenset({"torch_on", "torch_off"})
    assert media_phrases.MUSIC_ACTIONS == frozenset({"pause", "play", "next", "previous", "volume_up", "volume_down"})
    assert media_phrases.PAUSED_OK == frozenset({"play", "previous"})
    assert set(CASES) == media_phrases.LAMP_ACTIONS | media_phrases.MUSIC_ACTIONS


def test_the_phrase_tables_never_hold_a_stop_word_or_an_ambiguous_single_word():
    words = {w for phrases in media_phrases.PHRASES.values() for phrase in phrases for w in phrase}
    assert not words & {"stop", "arrete", "annule"}
    singles = {phrase[0] for phrases in media_phrases.PHRASES.values() for phrase in phrases if len(phrase) == 1}
    assert "lampe" not in singles and "lecture" not in singles
