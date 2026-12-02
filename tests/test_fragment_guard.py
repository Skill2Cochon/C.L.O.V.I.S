"""17/11 (correctif 1.31, suite) : un bout de phrase capté juste après une question ne relance plus le micro.

Cas purs de `fragment_guard`, puis l'agent réel (faux modèle, aides de tests/test_queue.py) : la réponse « pas compris » à
un fragment de 3 mots au plus, dit à la voix juste après une question, part avec expects_answer faux et une phrase fixe.
Textes inventés et neutres.
"""
import pytest

from jarvis import agent_text, fragment_guard, policy, reminders
from tests.test_queue import ScriptedLLM, make_agent, of_kind, replies, say

NOT_UNDERSTOOD = "Je n'ai pas compris, tu peux répéter ?"
QUESTION = "Tu préfères le matin ou le soir ?"
T = 1_000_000.0


# ---------------------------------------------------------------- fonctions pures

@pytest.mark.parametrize("request_text", ["onze", "vive", "Power."])
def test_a_fragment_after_a_question_answered_not_understood_breaks_the_loop(request_text):
    assert fragment_guard.breaks_loop(request_text, NOT_UNDERSTOOD, "voix", T + 10, T)


def test_a_typed_fragment_is_never_touched():
    assert not fragment_guard.breaks_loop("onze", NOT_UNDERSTOOD, "page", T + 10, T)


def test_four_words_are_not_a_fragment():
    assert not fragment_guard.breaks_loop("mets la musique douce", NOT_UNDERSTOOD, "voix", T + 10, T)


@pytest.mark.parametrize("asked_at", [T + 60, T - 1])
def test_outside_the_follow_up_window_nothing_changes(asked_at):
    assert not fragment_guard.breaks_loop("onze", NOT_UNDERSTOOD, "voix", asked_at, T)


def test_without_a_previous_question_nothing_changes():
    assert not fragment_guard.breaks_loop("onze", NOT_UNDERSTOOD, "voix", T + 10, 0.0)


@pytest.mark.parametrize("request_text, reply", [
    ("oui", "C'est envoyé."), ("la deuxième", "Je l'envoie."), ("trois", "Je mets trois minutes.")])
def test_a_real_short_answer_is_never_touched(request_text, reply):
    assert not fragment_guard.breaks_loop(request_text, reply, "voix", T + 10, T)


def test_a_long_reply_that_mentions_not_understood_is_not_a_not_understood_reply():
    long_reply = ("J'ai bien ouvert l'agenda et trouvé trois rendez-vous pour demain, mais je n'ai pas compris lequel tu "
                  "voulais déplacer ni à quelle heure exactement tu voulais le mettre.")
    assert len(policy.normalize_words(long_reply)) > fragment_guard.MAX_REPLY_WORDS
    assert not fragment_guard.breaks_loop("onze", long_reply, "voix", T + 10, T)


@pytest.mark.parametrize("reply", [
    "Je n'ai pas compris, tu peux répéter ?", "Pas bien compris, tu peux redire ?",
    "Je n'ai pas saisi ce que tu as dit.", "Pardon, je n'ai pas bien compris ta demande. Peux-tu répéter ?",
    "Je n'ai pas entendu, pardon.", "Je ne comprends pas.", "Tu pourrais reformuler ?", "Vous pouvez répéter ?"])
def test_not_understood_phrases(reply):
    assert fragment_guard.not_understood(reply)


@pytest.mark.parametrize("reply", ["C'est envoyé.", "Il est dix heures.", "", "Je l'ai compris comme ça."])
def test_ordinary_replies_are_not_not_understood(reply):
    assert not fragment_guard.not_understood(reply)


# Après relecture : comptes rendus et vraies questions qui contiennent la formule sans être « pas compris ».
REPORTS = ["Le champ est bloqué, je n'ai pas saisi le message.",
           "C'est fait, mais je ne comprends pas pourquoi l'appli a tardé.",
           "Je n'ai pas entendu de sonnerie, l'appel a échoué.",
           "Je n'ai pas compris lequel : Paul Martin ou Paul Durand ?",
           "Message envoyé. Si je n'ai pas bien compris, dis-le.",
           "Je n'ai pas saisi.", "Pas compris : le matin ou le soir ?"]


@pytest.mark.parametrize("reply", REPORTS)
def test_a_report_or_a_choice_is_never_a_not_understood_reply(reply):
    assert not fragment_guard.not_understood(reply)
    assert not fragment_guard.breaks_loop("la deuxième", reply, "voix", T + 10, T)


def test_the_fixed_reply_never_reopens_the_microphone():
    assert not agent_text.expects_answer(fragment_guard.FRAGMENT_REPLY)
    assert fragment_guard.fragment_reply({}) == fragment_guard.FRAGMENT_REPLY


class _Clocked:
    def __init__(self, now):
        self._clock = lambda: now


def test_note_said_keeps_the_question_instant_only_when_an_answer_is_expected():
    agent = _Clocked(T)
    fragment_guard.note_said(agent, True)
    assert agent._question_at == T and agent._replied_at == T
    fragment_guard.note_said(agent, False)
    assert agent._question_at == 0.0 and agent._replied_at == T


# ---------------------------------------------------------------- agent réel

class RoutedLLM(ScriptedLLM):
    """ScriptedLLM qui accepte aussi la route (fournisseur, nom choisi) : `llm.chat_config` la passe hors défaut."""

    def chat(self, api_key, messages, tools, model=None, *route):
        return super().chat(api_key, messages, tools)


def two_turns(monkeypatch, second_reply=NOT_UNDERSTOOD, source="voix", **config):
    RoutedLLM(monkeypatch, {"aide-moi à choisir": [say(QUESTION)], "onze": [say(second_reply)]})
    jarvis, events = make_agent(**config)
    jarvis.handle("aide-moi à choisir", (), "voix")
    jarvis.handle("onze", (), source)
    return jarvis, of_kind(events, "reply")


def test_a_fragment_after_a_question_leaves_the_microphone_closed(monkeypatch):
    jarvis, said = two_turns(monkeypatch)
    assert said[0] == {"text": QUESTION, "expects_answer": True}
    assert said[1] == {"text": fragment_guard.FRAGMENT_REPLY, "expects_answer": False}
    assert jarvis._question_at == 0.0 and jarvis._replied_at > 0


def test_same_rule_in_always_mode(monkeypatch):
    _, said = two_turns(monkeypatch, follow_up_mode=policy.FOLLOW_UP_ALWAYS)
    assert said[1] == {"text": fragment_guard.FRAGMENT_REPLY, "expects_answer": False}


def test_a_typed_fragment_keeps_the_model_reply(monkeypatch):
    _, said = two_turns(monkeypatch, source="page")
    assert said[1] == {"text": NOT_UNDERSTOOD, "expects_answer": True}


def test_a_real_short_answer_keeps_its_reply(monkeypatch):
    _, said = two_turns(monkeypatch, second_reply="Onze heures, le matin ou le soir ?")
    assert said[1]["text"] == "Onze heures, le matin ou le soir ?" and said[1]["expects_answer"] is True


def test_the_fixed_reply_carries_the_chosen_name(monkeypatch):
    _, said = two_turns(monkeypatch, assistant_name="Alfred")
    assert "Alfred" in said[1]["text"] and "Jarvis" not in said[1]["text"]
    assert said[1]["expects_answer"] is False


def test_a_due_reminder_is_still_said_first(monkeypatch, tmp_path):
    ScriptedLLM(monkeypatch, {"aide-moi à choisir": [say(QUESTION)], "onze": [say(NOT_UNDERSTOOD)]})
    jarvis, events = make_agent()
    store = reminders.Reminders(tmp_path / reminders.FILE_NAME, jarvis._get_config)
    jarvis._reminders = store
    jarvis.handle("aide-moi à choisir", (), "voix")
    entry, _ = store.add(jarvis._clock() - 1, "arroser les plantes")
    assert entry is not None
    jarvis.handle("onze", (), "voix")
    last = of_kind(events, "reply")[-1]
    assert last["text"].startswith("Rappel de ") and "arroser les plantes" in last["text"]
    assert last["text"].endswith(fragment_guard.FRAGMENT_REPLY) and last["expects_answer"] is False


def test_mutation_without_the_guard_the_microphone_would_reopen(monkeypatch):
    monkeypatch.setattr(fragment_guard, "breaks_loop", lambda *args: False)
    _, said = two_turns(monkeypatch)
    assert said[1] == {"text": NOT_UNDERSTOOD, "expects_answer": True}


def test_every_reply_of_the_turn_goes_through_say(monkeypatch):
    """Les fins d'un tour (réponse, arrêt) passent par agent_loop.say : l'instant de la réponse est toujours posé."""
    ScriptedLLM(monkeypatch, {"bonjour": [say("Bonjour.")]})
    jarvis, events = make_agent()
    jarvis.handle("bonjour", (), "voix")
    assert replies(events) == ["Bonjour."] and jarvis._replied_at > 0 and jarvis._question_at == 0.0


def test_a_turn_with_a_gesture_keeps_its_reply(monkeypatch):
    """Une vraie réponse courte suivie d'un geste : le compte rendu du modèle n'est jamais remplacé, même s'il ressemble
    à « pas compris » (sans la garde du geste, la phrase fixe partirait et l'utilisateur relancerait)."""
    from tests.test_budget import ListPhone, tool_call
    ListPhone(monkeypatch)
    RoutedLLM(monkeypatch, {"aide-moi à choisir": [say(QUESTION)],
                            "la deuxième": [tool_call("swipe", direction="down"), say(NOT_UNDERSTOOD)]})
    jarvis, events = make_agent()
    jarvis.handle("aide-moi à choisir", (), "voix")
    jarvis.handle("la deuxième", (), "voix")
    said = of_kind(events, "reply")
    assert jarvis._gestures and said[1] == {"text": NOT_UNDERSTOOD, "expects_answer": True}


def test_a_turn_with_a_gesture_and_a_report_keeps_its_reply(monkeypatch):
    from tests.test_budget import ListPhone, tool_call
    ListPhone(monkeypatch)
    report = "Le champ est bloqué, je n'ai pas saisi le message."
    RoutedLLM(monkeypatch, {"aide-moi à choisir": [say(QUESTION)],
                            "la deuxième": [tool_call("swipe", direction="down"), say(report)]})
    jarvis, events = make_agent()
    jarvis.handle("aide-moi à choisir", (), "voix")
    jarvis.handle("la deuxième", (), "voix")
    assert of_kind(events, "reply")[1]["text"] == report


# ---------------------------------------------------------------- 22/11 (C2) : deux questions de reprise de suite

CLARIFY_1 = "Ta phrase s'arrête là, tu peux la finir ?"
CLARIFY_2 = "Je n'ai pas bien saisi, tu peux reformuler ?"


def clarify_turns(monkeypatch, first="onze", second="je voudrais que tu regardes la chose de tout à l'heure",
                  reply_1=CLARIFY_1, reply_2=CLARIFY_2):
    RoutedLLM(monkeypatch, {first: [say(reply_1)], second: [say(reply_2)]})
    jarvis, events = make_agent()
    jarvis.handle(first, (), "voix")
    jarvis.handle(second, (), "voix")
    return jarvis, of_kind(events, "reply")


def test_a_second_clarifying_question_in_a_row_does_not_reopen_the_microphone(monkeypatch):
    jarvis, said = clarify_turns(monkeypatch)
    assert said[0] == {"text": CLARIFY_1, "expects_answer": True}
    assert said[1] == {"text": fragment_guard.FRAGMENT_REPLY, "expects_answer": False}


def test_a_clarifying_question_after_a_normal_question_is_kept(monkeypatch):
    jarvis, said = clarify_turns(monkeypatch, reply_1=QUESTION)
    assert said[1] == {"text": CLARIFY_2, "expects_answer": True}


def test_a_normal_question_after_a_clarifying_one_is_kept(monkeypatch):
    jarvis, said = clarify_turns(monkeypatch, reply_2="Tu veux que j'ouvre quelle appli ?")
    assert said[1] == {"text": "Tu veux que j'ouvre quelle appli ?", "expects_answer": True}


def test_a_typed_second_clarifying_question_is_kept(monkeypatch):
    RoutedLLM(monkeypatch, {"onze": [say(CLARIFY_1)], "douze": [say(CLARIFY_2)]})
    jarvis, events = make_agent()
    jarvis.handle("onze", (), "voix")
    jarvis.handle("douze", (), "page")
    assert of_kind(events, "reply")[1] == {"text": CLARIFY_2, "expects_answer": True}


@pytest.mark.parametrize("reply", ["Entendu, tu veux que je le mette à neuf heures ?",
                                   "Tu veux préciser l'heure ?", "Quelle phrase veux-tu garder ?"])
def test_a_real_question_with_a_shared_word_is_not_a_clarify_question(reply):
    assert not fragment_guard.is_clarify(reply)


@pytest.mark.parametrize("reply", [CLARIFY_1, CLARIFY_2, NOT_UNDERSTOOD, "Je n'ai pas compris, tu peux répéter ?"])
def test_a_clarify_question_is_recognised(reply):
    assert fragment_guard.is_clarify(reply)


def test_a_real_question_after_a_clarifying_one_keeps_its_text_even_with_entendu(monkeypatch):
    real = "Entendu, tu veux que je le mette à neuf heures ?"
    jarvis, said = clarify_turns(monkeypatch, reply_2=real)
    assert said[1] == {"text": real, "expects_answer": True}


def test_repeated_clarify_needs_the_follow_window_and_a_previous_clarify_and_the_voice():
    from types import SimpleNamespace
    agent = SimpleNamespace(_last_was_clarify=True, _question_at=T, _asked_at=T + 10)
    assert fragment_guard.repeated_clarify(agent, "la chose de tout à l'heure", CLARIFY_2, "voix")
    assert not fragment_guard.repeated_clarify(SimpleNamespace(_last_was_clarify=True, _question_at=T, _asked_at=T + 60),
                                               "la chose", CLARIFY_2, "voix")          # hors des 45 s
    assert not fragment_guard.repeated_clarify(SimpleNamespace(_last_was_clarify=False, _question_at=T,
                                                               _asked_at=T + 10), "la chose", CLARIFY_2, "voix")
    assert not fragment_guard.repeated_clarify(agent, "la chose", CLARIFY_2, "page")
    assert not fragment_guard.repeated_clarify(agent, "la chose", "Tu veux quelle appli ?", "voix")


def test_a_clarify_after_a_turn_with_a_gesture_is_not_remembered_as_a_clarify():
    from types import SimpleNamespace
    agent = SimpleNamespace(_clock=lambda: T, _gestures=("tap",), _read_data=False)
    fragment_guard.note_said(agent, True, CLARIFY_1)
    assert agent._last_was_clarify is False
    agent = SimpleNamespace(_clock=lambda: T, _gestures=(), _read_data=True)
    fragment_guard.note_said(agent, True, CLARIFY_1)
    assert agent._last_was_clarify is False


# ---------------------------------------------------------------- 1.66 : réveil accidentel (cahier § 5, T7 et T8)

def test_t7_wake_misfire_is_true_for_a_short_unclear_voice_request_with_no_question_open():
    for request_text in ("onze", "vingt-deux", "un deux trois quatre"):
        assert fragment_guard.wake_misfire(request_text, NOT_UNDERSTOOD, "voix", T, 0.0)
    assert fragment_guard.wake_misfire("onze", NOT_UNDERSTOOD, "voix", T + 100, T)   # question trop ancienne


def test_t7_wake_misfire_is_false_for_the_other_cases():
    assert not fragment_guard.wake_misfire("onze", NOT_UNDERSTOOD, "page", T, 0.0)          # tapé
    assert not fragment_guard.wake_misfire("onze", NOT_UNDERSTOOD, "voix", T + 5, T)        # question en cours (C2 / breaks_loop)
    assert not fragment_guard.wake_misfire("un deux trois quatre cinq", NOT_UNDERSTOOD, "voix", T, 0.0)   # 5 mots
    assert not fragment_guard.wake_misfire("", NOT_UNDERSTOOD, "voix", T, 0.0)
    assert not fragment_guard.wake_misfire("onze", "Il est onze heures.", "voix", T, 0.0)    # pas la formule
    assert not fragment_guard.wake_misfire("onze", "Je n'ai pas compris lequel : A ou B ?", "voix", T, 0.0)
    assert fragment_guard.MAX_MISFIRE_WORDS == 4


def test_t7_wake_unclear_covers_the_long_request_only():
    assert fragment_guard.wake_unclear("un deux trois quatre cinq", NOT_UNDERSTOOD, "voix", T, 0.0)
    assert not fragment_guard.wake_unclear("onze", NOT_UNDERSTOOD, "voix", T, 0.0)
    assert not fragment_guard.wake_unclear("un deux trois quatre cinq", NOT_UNDERSTOOD, "page", T, 0.0)
    assert not fragment_guard.wake_unclear("un deux trois quatre cinq", NOT_UNDERSTOOD, "voix", T + 5, T)


def one_turn(monkeypatch, request_text, source="voix", reply=NOT_UNDERSTOOD):
    RoutedLLM(monkeypatch, {request_text: [say(reply)]})
    jarvis, events = make_agent()
    jarvis.handle(request_text, (), source)
    return jarvis, of_kind(events, "reply")


def test_t8_a_short_unclear_request_after_a_wake_is_written_but_never_said(monkeypatch):
    jarvis, said = one_turn(monkeypatch, "vingt-deux")
    assert said == [{"text": NOT_UNDERSTOOD, "expects_answer": False, "quiet": True}]
    assert jarvis._question_at == 0.0


def test_t8_a_six_word_unclear_request_is_said_once_and_does_not_reopen_the_microphone(monkeypatch):
    _, said = one_turn(monkeypatch, "un deux trois quatre cinq six")
    assert said == [{"text": NOT_UNDERSTOOD, "expects_answer": False}]


def test_t8_a_typed_unclear_request_keeps_its_old_behaviour(monkeypatch):
    _, said = one_turn(monkeypatch, "vingt-deux", source="page")
    assert said == [{"text": NOT_UNDERSTOOD, "expects_answer": True}]


def test_t8_bis_a_quiet_reply_never_consumes_a_due_reminder(monkeypatch, tmp_path):
    """Revue 1.66 : un rappel échu ne doit pas être marqué « dit » par une réponse muette (jamais prononcée)."""
    RoutedLLM(monkeypatch, {"vingt-deux": [say(NOT_UNDERSTOOD)]})
    jarvis, events = make_agent()
    clock = [1_000_000.0]
    store = reminders.Reminders(tmp_path / reminders.FILE_NAME, lambda: {"reminders_mode": "on"}, lambda: clock[0])
    jarvis._reminders = store
    row, why = store.add(clock[0] + 10, "prendre le médicament")
    assert row is not None, why
    clock[0] += 100   # le rappel est échu
    assert len(store.ready()) == 1
    jarvis.handle("vingt-deux", (), "voix")
    said = of_kind(events, "reply")
    assert said == [{"text": NOT_UNDERSTOOD, "expects_answer": False, "quiet": True}]
    assert len(store.ready()) == 1   # toujours prêt pour le chemin du copilote ou le tour suivant
