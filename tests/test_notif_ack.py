"""1.48 L2 : l'accusé de réception (`important`) et l'ordre « annule » : fonctions pures, phrase ENTIÈRE."""
import pytest

from jarvis import notif_ack


@pytest.mark.parametrize("text", [
    "merci", "Merci.", "MERCI !", "j'ai compris", "J’ai compris", "ok Jarvis", "OK, Jarvis.", "Jarvis ok",
    "bien reçu", "Bien reçu !", "c'est noté", "C’est noté.", "Jarvis, merci", "merci Jarvis", "jarvis c'est noté",
    "bien recu jarvis",
])
def test_these_sentences_are_acknowledgements(text):
    assert notif_ack.is_ack(text)


@pytest.mark.parametrize("text", [
    "", "ok", "OK", "okay", "Jarvis", "oui", "merci beaucoup pour tout", "merci mais non", "non merci", "pas compris",
    "je n'ai pas compris", "j'ai compris que non", "ok Jarvis lis-moi le message", "ce n'est pas noté", "pas reçu",
    "bien reçu le colis hier", "merci de lire mes messages", "c'est noté ou pas", "jamais bien reçu",
])
def test_these_are_not(text):
    assert not notif_ack.is_ack(text)


def test_the_chosen_name_is_tolerated_in_head_or_tail_and_the_default_one_is_not_special():
    assert notif_ack.is_ack("Friday, merci", "Friday") and notif_ack.is_ack("bien reçu Friday", "Friday")
    assert notif_ack.is_ack("ok Friday", "Friday") and not notif_ack.is_ack("ok Jarvis", "Friday")
    assert not notif_ack.is_ack("Friday", "Friday") and not notif_ack.is_ack("ok", "Friday")


@pytest.mark.parametrize("text", ["annule", "Annule.", "annule ça", "Annule ça !", "Jarvis annule", "Jarvis, annule ça",
                                  "annule Jarvis"])
def test_cancel_orders(text):
    assert notif_ack.is_cancel_order(text)


@pytest.mark.parametrize("text", ["", "annule tout", "annule le rendez-vous de demain", "ne l'annule pas",
                                  "annule la commande", "stop"])
def test_these_are_not_cancel_orders(text):
    assert not notif_ack.is_cancel_order(text)
