"""Topo autonome A, relecture 04 (constats 1, 2, 3, 9) : une lettre d'information n'est PAS déduite d'en-têtes que n'importe
quel expéditeur pose. Preuve positive exigée, toutes conditions à la fois ; une condition illisible = pas de lettre.
Un avocat qui se déguise en lettre n'est dans AUCUN message envoyé au modèle. Faux transport, faux modèle, aucun réseau."""
from __future__ import annotations

import re

import pytest

from jarvis import topo_facts
from tests.topo_auto_harness import TODAY, FakeModel, filler, lawyer_google, new_maker, standard_google

SENDER = "La Lettre Verte <news@lettre.example>"
ADDRESS = "news@lettre.example"
HEADS = {"List-Id": "<lettre.news.example>", "List-Unsubscribe": "<mailto:stop@news.example>"}
PLAIN_LAWYER_BODY = "Bonjour, je reviens vers vous au sujet de la suite donnée. Bien cordialement, Me Dupont. " + filler(60, 4)
LEGAL_BODY = "Voici les conclusions de la partie adverse avant l'audience. Me Dupont. " + filler(60, 4)


def run(google, **kwargs):
    model = FakeModel()
    maker = new_maker(google, model, **kwargs)
    state = maker.make(TODAY, "")
    extractions = [call for call in model.messages if model.kind(call) == "extraction"]
    return state, model, extractions


def with_letter(**kwargs):
    google = standard_google()
    args = {"listed": True, "date_ms": 700}
    args.update(kwargs)
    google.add_mail("n1", args.pop("sender", SENDER), args.pop("subject", "Édition du jour"), args.pop("body", "ZEDLETTRE " + filler(520, 1)),
                    **args)
    return google


# ---------------------------------------------------------------- témoin : toutes les conditions réunies
def test_a_proven_letter_is_extracted_after_exactly_the_two_gmail_lists():
    google = with_letter()
    state, model, extractions = run(google)
    assert len(extractions) == 1 and state.counts.breves == 1
    checks = [q for q in google.queries if q.startswith(("from:", "in:sent"))]
    assert checks == [f"from:{ADDRESS} older_than:1d", f"in:sent to:{ADDRESS}"]
    assert {verb for verb, _ in google.calls} == {"GET"}


# ---------------------------------------------------------------- constat 1 : chaque condition manquante = pas de lettre
CASES = {
    "pas de List-Id (List-Unsubscribe seul)": dict(listed=False, extra={"List-Unsubscribe": "<mailto:x@y.example>"},
                                                   labels=("INBOX", "CATEGORY_UPDATES"), history=3),
    "boîte principale sans catégorie": dict(listed=False, extra=HEADS, labels=("INBOX",), history=3),
    "In-Reply-To": dict(extra={"In-Reply-To": "<abc@x.example>"}),
    "References": dict(extra={"References": "<abc@x.example>"}),
    "objet Re:": dict(subject="Re: Édition du jour"),
    "objet TR:": dict(subject="TR: Édition du jour"),
    "objet Fwd:": dict(subject="Fwd: Édition du jour"),
    "objet Antw:": dict(subject="Antw: Édition du jour"),
    "pièce jointe": dict(filename="dossier.pdf"),
    "historique de 2 messages": dict(history=2),
    "historique du même jour": dict(history=0),
    "expéditeur illisible": dict(sender="La Lettre <news lettre.example>"),
}


@pytest.mark.parametrize("label", sorted(CASES))
def test_a_missing_condition_means_no_newsletter(label):
    kwargs = dict(CASES[label])
    google = with_letter(**kwargs)
    if label == "historique du même jour":
        google.add_history(SENDER, 3, "same", same_day=True)
    state, model, extractions = run(google)
    assert extractions == [] and state.counts.breves == 0, label
    assert "ZEDLETTRE" not in model.everything


def test_a_message_already_sent_to_the_address_means_no_newsletter():
    google = with_letter()
    google.add_sent(f"Lettre <{ADDRESS}>")
    state, model, extractions = run(google)
    assert extractions == [] and "ZEDLETTRE" not in model.everything


@pytest.mark.parametrize("failing", ["from:", "in:sent"])
def test_a_gmail_error_on_the_history_means_no_newsletter(failing):
    google = with_letter()
    google.fail_queries.add(failing)
    state, model, extractions = run(google)
    assert state.state == "scripted" and extractions == [] and "ZEDLETTRE" not in model.everything


def test_a_sensitive_letter_is_never_extracted_even_with_a_full_proof():
    state, model, extractions = run(with_letter(body="Nos conclusions pour l'audience de votre procédure. " + filler(80, 2)))
    assert extractions == [] and "audience" not in model.everything


def test_only_strictly_valid_addresses_enter_a_gmail_query():
    google = standard_google()
    for i, sender in enumerate(('X <a"b@lettre.example>', "Y <a b@lettre.example>", "Z <a@b@lettre.example>", "W <-in:anywhere@x.example>",
                                "V <a@lettre.example older_than:1y>", "U <>")):
        google.add_mail(f"e{i}", sender, f"Lettre {i}", filler(200, i), listed=True, date_ms=500 - i, history=3)
    state, model, extractions = run(google)
    assert extractions == []
    for q in google.queries:
        assert q.startswith("newer_than:") or re.fullmatch(r"(?:from:[A-Za-z0-9._+-]+@[A-Za-z0-9.-]+ older_than:1d|in:sent to:[A-Za-z0-9._+-]+@[A-Za-z0-9.-]+)", q), q


def test_history_requests_are_capped_at_six_candidates_times_two_lists():
    google = standard_google()
    for i in range(10):
        google.add_mail(f"n{i}", f"Lettre {i} <n{i}@y{i}.example>", f"Édition {i}", filler(400, i), listed=True, date_ms=900 - i)
    run(google)
    assert len([q for q in google.queries if q.startswith(("from:", "in:sent"))]) <= 12


# ---------------------------------------------------------------- constat 1 : l'avocat déguisé (le test exigé)
def test_a_lawyer_with_list_id_and_list_unsubscribe_is_in_no_message_to_the_model():
    markers = ("Dupont", "dupont-associes", "Votre dossier", "bien cordialement", "suite donnée")
    for labels, history in ((("INBOX",), 0), (("INBOX",), 3), (("INBOX", "CATEGORY_UPDATES"), 3), (("CATEGORY_UPDATES",), 3)):
        google = standard_google()
        google.add_mail("l1", "Me Dupont <office@dupont-associes.example>", "Votre dossier", PLAIN_LAWYER_BODY, labels=labels,
                        extra=HEADS, history=history, date_ms=900)
        if history:
            google.add_history("Me Dupont <office@dupont-associes.example>", 3, "dh")
        state, model, extractions = run(google)
        assert state.state == "scripted"
        for marker in markers:
            assert marker.lower() not in model.everything.lower(), (labels, history, marker)
        assert extractions == []


def test_a_legal_mail_with_a_full_proof_is_stopped_by_the_lexicon():
    google = standard_google()
    google.add_mail("l1", "Me Dupont <office@dupont-associes.example>", "Votre dossier", LEGAL_BODY, listed=True, date_ms=900)
    state, model, extractions = run(google)
    assert extractions == [] and "partie adverse" not in model.everything and "Dupont" not in model.everything


LEGAL_MAILS = [
    ("Me Dupont <office@dupont-associes.example>", "Votre dossier", "Les conclusions de la partie adverse avant l'audience."),
    ("Me Dupont <x@d.example>", "Dossier", "Bonjour, ci-joint la mise en demeure et le projet de jugement. Me Dupont"),
    ("Cabinet Martin <x@m.example>", "Votre affaire", "La procédure suit son cours, une plainte a été déposée."),
    ("Mr. Smith <x@s.example>", "Your file", "The court hearing is set; counsel for the other side has replied. Mr. Smith"),
    ("Smith & Co <x@s.example>", "Legal update", "This legal note concerns the dispute."),
    ("Meester Jansen <x@j.example>", "Uw dossier", "De dagvaarding en het vonnis zijn onderweg. Meester Jansen"),
    ("Notariskantoor <x@n.example>", "Akte", "Uw notaris wacht op de klacht van de wederpartij, juridisch advies volgt."),
    ("Étude <x@e.example>", "Rendez-vous", "Le notaire vous attend pour la succession, assignation incluse."),
]


@pytest.mark.parametrize("sender,subject,body", LEGAL_MAILS)
def test_the_lexicon_covers_legal_mails_without_the_old_keywords(sender, subject, body):
    assert topo_facts.is_sensitive(subject, body, sender=sender)


@pytest.mark.parametrize("subject,body", [("Dîner vendredi", "On mange chez moi, merci de me dire si tu viens."),
                                           ("Courses", "La courte échelle, un texte sans histoire : me voici, mes amis, ma mère.")])
def test_the_lexicon_does_not_flag_ordinary_french(subject, body):
    assert not topo_facts.is_sensitive(subject, body, sender="Paul <paul@ami.example>")


# ---------------------------------------------------------------- constat 2 : le carnet d'abord, quel que soit le libellé
def test_a_contact_whose_mail_is_archived_with_list_headers_is_never_a_newsletter():
    google = standard_google()
    for i, labels in enumerate((("CATEGORY_UPDATES",), ("Label_pub",), ("INBOX", "CATEGORY_UPDATES"), ())):
        google.add_mail(f"c{i}", "Paul <paul@ami.example>", f"Lien {i}", "PRIVEPAUL " + filler(520, i), labels=labels, extra=HEADS,
                        history=3, date_ms=800 - i)
    state, model, extractions = run(google)
    assert extractions == [] and "PRIVEPAUL" not in model.everything
    assert state.counts.breves == 0


def test_an_archived_contact_mail_is_dropped_and_an_inbox_one_stays_personal():
    google = standard_google()
    google.add_mail("c1", "Paul <paul@ami.example>", "Archivé", "x", labels=("CATEGORY_UPDATES",), extra=HEADS, date_ms=800)
    google.add_mail("c2", "Paul <paul@ami.example>", "Dîner", "x", labels=("INBOX",), extra=HEADS, date_ms=700)
    state, model, extractions = run(google)
    assert state.counts.mails == 1 and extractions == []


# ---------------------------------------------------------------- constat 3 : un carnet devenu illisible
def test_an_address_book_that_becomes_unreadable_between_collections_means_no_newsletter():
    book = {"ok": True}
    google = standard_google()
    google.add_mail("n1", SENDER, "Édition", filler(520, 1), listed=True, date_ms=700)
    google.add_mail("c1", "Paul <paul@ami.example>", "Lien", "PRIVEPAUL " + filler(520, 2), labels=("CATEGORY_UPDATES",), extra=HEADS,
                    history=3, date_ms=600)
    model = FakeModel()
    maker = new_maker(google, model, contacts_ok=lambda: book["ok"], known=lambda s: book["ok"] and "paul@ami.example" in s)
    first = maker.make(TODAY, "")
    assert first.counts.breves == 1 and "PRIVEPAUL" not in model.everything
    book["ok"] = False   # synchronisation du carnet en panne : « inconnu », pas « faux »
    calls = model.calls
    from datetime import timedelta
    second = maker.make(TODAY + timedelta(days=1), "")
    assert second.counts.breves == 0 and "PRIVEPAUL" not in model.everything
    assert len([c for c in model.messages[calls:] if model.kind(c) == "extraction"]) == 0


def test_a_failing_address_book_function_is_no_newsletter_not_a_crash():
    def broken():
        raise RuntimeError("carnet")
    state, model, extractions = run(with_letter(), contacts_ok=broken)
    assert state.state == "scripted" and extractions == []
