"""Langue des réponses du modèle et phrases fixes dites par le serveur (contrat de traduction, 02/12/2026)."""
import pytest

from clovis import agent_prompt, agent_queue, agent_reply, fragment_guard, i18n, listen_analysis


def test_system_prompt_english_has_language_rule():
    prompt = agent_prompt.system_prompt({"ui_lang": "en"})
    assert prompt.startswith("Tu es Clovis") and "réponds toujours en English" in prompt


def test_system_prompt_french_is_unchanged_and_says_french():
    prompt = agent_prompt.system_prompt({"ui_lang": "fr"})
    assert prompt == agent_prompt.SYSTEM_PROMPT and "français par défaut" in prompt


@pytest.mark.parametrize("lang", [code for code in i18n.LANGS if code != "fr"])
def test_every_language_is_named_in_the_prompt(lang):
    assert agent_prompt.LANG_NAMES[lang] in agent_prompt.system_prompt({"ui_lang": lang})


def test_auto_uses_system_language_then_english(monkeypatch):
    assert agent_prompt.lang_of({}) == "fr"   # repli de test : système en français
    assert agent_prompt.lang_of({"system_lang": "de-AT"}) == "de"
    monkeypatch.setattr(i18n, "FALLBACK_SYSTEM_TAG", "")
    assert agent_prompt.lang_of({}) == "en"


def test_listen_prompt_follows_language():
    en = listen_analysis.build_messages([], "now", "n1", language="en")[0]["content"]
    fr = listen_analysis.build_messages([], "now", "n1", language="fr")[0]["content"]
    assert "English" in en and "français" in fr


def test_tr_sentences_en_fr():
    assert i18n.tr("reply_sent", "en", name="Sam") == "Message sent to Sam."
    assert i18n.tr("reply_sent", "fr", name="Sam") == "Message envoyé à Sam."
    assert i18n.tr("queue_stopped", "es") == "Stopped."   # repli sur l'anglais
    assert i18n.tr("card_beep", "fr", summary="Envoyer") == "Envoyer ? Après le bip, réponds oui ou non."


def test_fixed_french_constants_match_the_catalogue():
    assert agent_reply.SENT_SPOKEN % "Sam" == i18n.tr("reply_sent", "fr", name="Sam")
    assert agent_reply.UNCERTAIN_SPOKEN % ("Sam", "SMS") == i18n.tr("reply_uncertain", "fr", name="Sam", app="SMS")
    assert agent_reply.EXPIRED_SPOKEN % "Sam" == i18n.tr("reply_expired", "fr", name="Sam")
    assert agent_reply.ERASED_SPOKEN % "Sam" == i18n.tr("reply_erased", "fr", name="Sam")
    assert agent_queue.NO_ANSWER_SPOKEN == i18n.tr("queue_no_answer", "fr")
    assert agent_queue.QUEUE_FULL_SPOKEN == i18n.tr("queue_full", "fr")
    assert agent_queue.CANCEL_ALL_SPOKEN == i18n.tr("queue_cancel_all", "fr")
    assert agent_queue.CARD_PROMPT_SPOKEN == i18n.tr("queue_card_prompt", "fr")
    assert agent_queue.STOPPED_SPOKEN == i18n.tr("queue_stopped", "fr")
    assert fragment_guard.FRAGMENT_REPLY == i18n.tr("fragment_reply", "fr")


def test_fragment_reply_english_keeps_wake_word():
    assert fragment_guard.fragment_reply({"ui_lang": "en"}).startswith("I didn't understand")
    assert fragment_guard.fragment_reply({"ui_lang": "fr"}) == fragment_guard.FRAGMENT_REPLY
