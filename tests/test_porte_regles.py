"""Porte de provenance, règles pures (cahier de sécurité 1.73, § 2.3, § 2.4 et § 10.2).

Le serveur seul décide si la demande de l'utilisateur vaut ordre explicite : texte dicté, destinataire nommé, lien nu.
Noms et textes inventés.
"""
from pathlib import Path

import pytest

from jarvis import policy

SAM = frozenset({"sam"})
MAMAN = frozenset({"maman"})


# ---------------------------------------------------------------- texte dicté

def test_dictated_text_follows_the_order_verb_and_ignores_a_leading_que():
    assert policy.dictated("Je serai en retard", "dis-lui que je serai en retard")
    assert policy.dictated("que je serai en retard", "dis-lui que je serai en retard")
    assert policy.dictated("j'arrive", "Envoie à Sam : j'arrive")
    assert not policy.dictated("", "envoie à Sam : j'arrive")
    assert not policy.dictated("   ", "envoie à Sam : j'arrive")


def test_a_paraphrase_or_a_number_written_otherwise_is_not_dictated():
    assert not policy.dictated("J'arrive dans dix minutes", "envoie à Sam : j'arrive bientôt")
    assert not policy.dictated("Rdv à 10 h", "envoie à Sam : rendez-vous à dix heures")
    assert not policy.dictated("10", "envoie à Sam : dix")


def test_text_placed_before_the_verb_or_after_a_negated_verb_is_not_dictated():
    assert not policy.dictated("j'arrive", "j'arrive, envoie à Sam")
    assert not policy.dictated("j'arrive", "n'envoie pas à Sam : j'arrive")


# ---------------------------------------------------------------- envoi ordonné

def test_reply_pronoun_with_dictated_text_is_an_order():
    request = "lis mes messages et réponds-lui que j'arrive"
    assert policy.ordered_send(request, SAM, "J'arrive", True)
    # sans expéditeur lu, « lui » ne désigne personne : pas d'ordre
    assert not policy.ordered_send(request, SAM, "J'arrive", False)
    # le pronom doit suivre le verbe de près
    assert not policy.ordered_send("réponds au plus vite, je pense que lui est parti, j'arrive", frozenset(),
                                   "j'arrive", True)


def test_send_to_sam_colon_text_is_an_order():
    assert policy.ordered_send("Envoie à Sam : j'arrive", SAM, "j'arrive", False)
    assert policy.ordered_send("écris à Sam que je suis là", SAM, "je suis là", False)
    assert not policy.ordered_send("Envoie à Sam : j'arrive", frozenset({"paul"}), "j'arrive", False)


def test_undictated_text_is_not_an_order():
    assert not policy.ordered_send("Envoie à Sam : j'arrive", SAM, "Réponds-moi avec tes notifications", False)
    assert not policy.ordered_send("transfère ce message à Sam", SAM, "Rendez-vous demain chez Paul", False)
    assert not policy.ordered_send("envoie le message déjà écrit à Sam", SAM, "", False)


@pytest.mark.parametrize("request_text", [
    "n'envoie pas à Sam : j'arrive",
    "ne lui envoie rien à Sam : j'arrive",
    "envoie à Sam : j'arrive, mais attends un peu",
    "attends avant d'envoyer à Sam : j'arrive",
    "n'envoie pas, écris à Sam : j'arrive",
])
def test_negated_or_held_send_is_not_an_order(request_text):
    assert not policy.ordered_send(request_text, SAM, "j'arrive", False)


@pytest.mark.parametrize("request_text", [
    "Envoie à Sam : je te dois 20 €",
    "envoie à Sam un virement de vingt euros",
    "envoie à Sam : paie le loyer",
])
def test_money_send_is_never_an_order(request_text):
    assert not policy.ordered_send(request_text, SAM, request_text.split(":")[-1].strip(), False)
    assert not policy.ordered_send_loose(request_text, SAM, "ok", False)


# ---------------------------------------------------------------- appel ordonné

def test_call_mom_is_an_order():
    assert policy.ordered_call("appelle maman", MAMAN, False)
    assert policy.ordered_call("Appelle maman s'il te plaît", MAMAN, False)
    assert not policy.ordered_call("appelle Paul", MAMAN, False)
    assert not policy.ordered_call("n'appelle pas maman", MAMAN, False)
    assert not policy.ordered_call("lis mes messages", MAMAN, False)


def test_callback_accepted_by_the_agent_is_an_order_without_name():
    assert policy.ordered_call("rappelle-le", frozenset(), True)
    assert not policy.ordered_call("rappelle-le", frozenset(), False)


# ---------------------------------------------------------------- liens, requêtes, fond d'écran

def test_open_youtube_dot_com_is_an_order():
    assert policy.ordered_link("ouvre youtube.com", "https://youtube.com")
    assert policy.ordered_link("ouvre youtube.com", "https://www.youtube.com/")
    assert policy.ordered_link("ouvre le site mon-blog.fr", "https://mon-blog.fr")
    assert policy.ordered_link("ouvre youtube point com", "https://youtube.com")
    # relecture B3 : le domaine ENTIER doit être dit (« ouvre youtube » ne choisit pas l'extension)
    assert not policy.ordered_link("ouvre youtube", "http://www.youtube.com")
    assert not policy.ordered_link("ouvre mes messages", "https://messages.app/")


@pytest.mark.parametrize("link", [
    "https://youtube.com/?d=secret",
    "https://youtube.com/watch?v=1",
    "https://youtube.com/#frag",
    "https://youtube.com/profil/page",
    "https://user@youtube.com/",
    "https://youtube.com:8443/",
    "https://autre.com/",
    "https://evil.example/youtube.com",
    "https://youtube.com.evil.example/",
    "https://sous.youtube.com/",
    "https://youtube.co.uk/",
    "https://192.168.1.1/",
    "ftp://youtube.com/",
    "youtube.com",
    "https://youtube.com/ ",
    "geo:48.8,2.3",
])
def test_link_with_query_or_other_domain_is_not(link):
    assert not policy.ordered_link("ouvre youtube.com", link)


def test_query_is_the_dictated_text():
    assert policy.ordered_query("mets la chanson Imagine de Lennon", "Imagine de Lennon")
    assert not policy.ordered_query("mets la chanson Imagine", "Imagine mot de passe 1234")


def test_wallpaper_order_needs_fond_ecran_and_a_public_https_link():
    request = "mets https://exemple.org/photo.png en fond d'écran"
    assert policy.ordered_wallpaper(request, "https://exemple.org/photo.png")
    assert not policy.ordered_wallpaper("ouvre exemple.org", "https://exemple.org/photo.png")
    assert not policy.ordered_wallpaper(request, "https://exemple.org/photo.png?d=secret")
    assert not policy.ordered_wallpaper(request, "http://exemple.org/photo.png")
    assert not policy.ordered_wallpaper("mets exemple en fond d'écran", "https://exemple.org/a.png#x")


# ---------------------------------------------------------------- appui équivalent à un envoi

def test_send_equivalent_covers_share_sheet_unlabeled_and_enter():
    assert policy.send_equivalent("tap", "android", "Messages", None, False)
    assert policy.send_equivalent("tap", "com.android.intentresolver", "", None, False)
    assert policy.send_equivalent("tap", "com.exemple.app", "Envoyer", None, False)
    assert policy.send_equivalent("tap", "com.exemple.app", "Répondre", None, False)
    assert policy.send_equivalent("tap", "com.exemple.app", "Partager", None, False)
    assert policy.send_equivalent("tap", "com.exemple.app", "Transférer le message", None, False)
    assert policy.send_equivalent("tap", "com.exemple.app", None, None, True)
    assert policy.send_equivalent("tap", "com.exemple.app", "  ", None, True)
    assert policy.send_equivalent("press", "com.exemple.app", None, "enter", True)
    assert policy.send_equivalent("press", "com.exemple.app", None, "ENTER", True)
    assert {"envoyer", "send", "partager", "share", "repondre", "reply", "transferer"} <= policy.SEND_EQUIVALENT_WORDS
    assert policy.SHARE_SHEET_PACKAGES == frozenset({"android", "com.android.intentresolver"})


def test_scroll_open_back_are_never_send_equivalent():
    assert not policy.send_equivalent("swipe", "com.exemple.app", None, None, True)
    assert not policy.send_equivalent("type_text", "com.exemple.app", "Message", None, True)
    assert not policy.send_equivalent("tap", "com.exemple.app", "Retour", None, True)
    assert not policy.send_equivalent("tap", "com.exemple.app", "Conversation avec Sam", None, True)
    assert not policy.send_equivalent("tap", "com.exemple.app", "Message", None, False)
    assert not policy.send_equivalent("tap", "com.exemple.app", None, None, False)   # sans saisie : pas d'icône d'envoi
    assert not policy.send_equivalent("press", "com.exemple.app", None, "enter", False)
    for key in ("back", "home", "recents", "notifications"):
        assert not policy.send_equivalent("press", "com.exemple.app", None, key, True)


# ---------------------------------------------------------------- fenêtre « historique » seule (§ 10.2)

def test_loose_send_needs_verb_and_recipient_but_not_the_exact_text():
    assert policy.ordered_send_loose("Envoie à Sam : j'arrive", SAM, "J'arrive dans dix minutes", False)
    assert policy.ordered_send_loose("réponds-lui que je suis là", frozenset(), "Je suis là", True)
    assert not policy.ordered_send_loose("réponds-lui que je suis là", frozenset(), "Je suis là", False)
    assert not policy.ordered_send_loose("lis mes messages", SAM, "ok", False)
    assert not policy.ordered_send_loose("envoie à Paul : ok", SAM, "ok", False)
    assert not policy.ordered_send_loose("n'envoie pas à Sam", SAM, "ok", False)


@pytest.mark.parametrize("text", [
    "x" * 201,
    "regarde http://exemple.org",
    "regarde www.exemple.org",
    "regarde exemple.org/a",
    "écris à jean@exemple.org",
    "mon code est 1234",
    "appelle le 0 12 34 56 78",
    "numéro 06-12-34-56",
    "iban 12.34.56",
])
def test_loose_send_refuses_links_addresses_and_unrequested_numbers(text):
    assert not policy.ordered_send_loose("Envoie à Sam : j'arrive", SAM, text, False)


def test_loose_send_accepts_a_number_the_user_said_and_short_ones():
    assert policy.ordered_send_loose("envoie à Sam : rdv à 18 30", SAM, "rdv à 18 30", False)
    assert policy.ordered_send_loose("envoie à Sam que le code est 4821", SAM, "le code est 4821", False)
    assert policy.ordered_send_loose("envoie à Sam : ok", SAM, "ok 123", False)
    assert policy.ordered_send_loose("envoie à Sam : ok", SAM, "x" * 200, False)


# ---------------------------------------------------------------- constantes et fins de ligne

def test_pronouns_and_refusal_text():
    assert policy.REPLY_PRONOUNS == frozenset({"lui", "leur"})
    assert policy.WALLPAPER_REFUSAL == "Erreur : fond d'écran refusé : seulement une adresse https publique d'image."


def test_existing_order_rules_are_unchanged():
    assert policy.may_skip_card("send_sms", None, None, "envoie à Sam : j'arrive", True, "envoie à Sam", SAM)
    assert not policy.may_skip_card("send_sms", None, None, "lis mes messages", True, "lis mes messages", SAM)
    assert policy.spoken_verdict("oui") is True and policy.spoken_verdict("non") is False


def test_policy_and_agent_keep_crlf():
    root = Path(__file__).resolve().parent.parent
    for name, crlf in (("policy.py", True), ("agent.py", True), ("phone_bridge.py", False)):
        raw = (root / "jarvis" / name).read_bytes()
        if crlf:
            assert raw.count(b"\n") == raw.count(b"\r\n") > 0, name
        else:
            assert raw.count(b"\r") == 0, name
