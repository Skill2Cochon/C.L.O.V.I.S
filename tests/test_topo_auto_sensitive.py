"""Topo autonome A : sujets sensibles FR / NL / EN, agenda compris. Un mail d'avocat à objet neutre n'est dans AUCUN message
envoyé au modèle ; aucun texte de mail personnel n'y va jamais. Faux transport, faux modèle, aucun réseau."""
from __future__ import annotations

import json

import pytest

from clovis import topo_facts
from clovis.topo_mail import MailBatch, RawMail
from tests.topo_auto_harness import (TODAY, FakeAuth, FakeGoogle, FakeModel, filler, lawyer_google, new_maker,
                                     standard_google)

LAWYER_MARKERS = ("Maître Dupont", "cabinet-dupont", "avocats.be", "Suite à notre échange", "ZORGLUBAVOCAT", "ZORGLUBCORPS",
                  "Claire", "Re: rendez-vous", "rendez-vous jeudi", "avocat")
PERSONAL_MARKERS = ("Paul", "Dîner vendredi", "BODYPAUL", "paul@ami.example", "on mange chez moi")


def mail(sender: str, subject: str, body: str = "bonjour") -> RawMail:
    return RawMail("m", sender, subject, body, 1, "perso")


# ---------------------------------------------------------------- le test exigé : l'avocat à objet neutre
def test_lawyer_mail_with_a_neutral_subject_is_in_no_message_sent_to_the_model():
    model = FakeModel()
    maker = new_maker(lawyer_google(), model)
    state = maker.make(TODAY, "")
    assert state.state == "scripted" and model.calls >= 3
    sent = model.everything
    for marker in LAWYER_MARKERS:
        assert marker not in sent, marker
    assert state.counts.sensibles == 2
    script = " ".join(r.texte for r in maker.script_of("2026-12-02").repliques)
    for marker in LAWYER_MARKERS:
        assert marker not in script, marker
    assert "2 mails t'attendent." in script   # seul un nombre reste


def test_no_personal_mail_text_is_ever_sent_to_the_model():
    model = FakeModel()
    maker = new_maker(lawyer_google(), model)
    maker.make(TODAY, "")
    for marker in PERSONAL_MARKERS:
        assert marker not in model.everything, marker   # lus par le code, dits par le code
    assert "Un mail de Paul : Dîner vendredi." in " ".join(r.texte for r in maker.script_of("2026-12-02").repliques)


def test_only_newsletters_reach_the_model_each_in_its_own_call():
    model = FakeModel()
    google = lawyer_google()
    google.mails["n1"]["payload"]["parts"][0]["body"]["data"] = __import__("base64").urlsafe_b64encode(
        ("ALPHAUNIQUE " + filler(520, 1)).encode()).decode()
    google.mails["n2"]["payload"]["parts"][0]["body"]["data"] = __import__("base64").urlsafe_b64encode(
        ("OMEGAUNIQUE " + filler(520, 2)).encode()).decode()
    new_maker(google, model).make(TODAY, "")
    extractions = [call for call in model.messages if model.kind(call) == "extraction"]
    assert len(extractions) == 2
    assert sum("ALPHAUNIQUE" in c[1]["content"] for c in extractions) == 1
    assert sum("OMEGAUNIQUE" in c[1]["content"] for c in extractions) == 1
    assert not any("ALPHAUNIQUE" in c[1]["content"] and "OMEGAUNIQUE" in c[1]["content"] for c in extractions)
    others = [c for c in model.messages if model.kind(c) != "extraction"]
    assert not any("OMEGAUNIQUE" in json.dumps(c) and "ALPHAUNIQUE" in json.dumps(c) for c in others)


# ---------------------------------------------------------------- FR / NL / EN : mails
SENSITIVE_MAILS = [
    # français
    ("Maître Martin <m@etude.example>", "Votre dossier", "bonjour, je suis votre avocat"),
    ("Cabinet des avocats associés <c@x.example>", "Suite à notre échange", "voir pièce jointe"),
    ("Greffe <g@x.example>", "Convocation", "devant le tribunal de première instance"),
    ("Étude <e@x.example>", "Exploit", "le huissier de justice passera"),
    ("Julie <j@x.example>", "Litige avec le voisin", "voilà"),
    ("Docteur Lambert <d@x.example>", "Résultats", "voici"),
    ("Cabinet <c@x.example>", "Ordonnance", "chez le médecin demain"),
    ("Mutualité <m@x.example>", "Remboursement", "votre mutuelle"),
    ("Clinique <c@x.example>", "Visite", "à l'hôpital mardi"),
    ("Julie <j@x.example>", "Santé", "voilà"),
    ("Votre banque <b@x.example>", "Information", "voilà"),
    # néerlandais
    ("Advocatenkantoor Peeters <a@x.example>", "Uw dossier", "beste"),
    ("Jan <j@x.example>", "Geschil met de buren", "hoi"),
    ("Griffie <g@x.example>", "Oproeping", "naar de rechtbank"),
    ("Kantoor <k@x.example>", "Bericht", "de deurwaarder komt langs"),
    ("Huisarts <h@x.example>", "Afspraak", "uw arts verwacht u"),
    ("Jan <j@x.example>", "Gezondheid", "hoi"),
    ("CM <c@x.example>", "Terugbetaling", "uw ziekenfonds"),
    ("UZ <u@x.example>", "Bezoek", "naar het ziekenhuis dinsdag"),
    ("Bank <b@x.example>", "Info", "hoi"),
    # anglais
    ("Smith & Co Lawyers <s@x.example>", "Your file", "dear"),
    ("Tom <t@x.example>", "The dispute with the landlord", "hi"),
    ("Clerk <c@x.example>", "Notice", "a subpoena will follow"),
    ("Tom <t@x.example>", "Question", "my attorney called"),
    ("Dr Jones <d@x.example>", "Results", "your doctor"),
    ("Clinic <c@x.example>", "Visit", "at the hospital on Tuesday"),
    ("Tom <t@x.example>", "Medical bill", "hi"),
    ("Tom <t@x.example>", "Divorce", "hi"),
]


@pytest.mark.parametrize("sender,subject,body", SENSITIVE_MAILS)
def test_sensitive_mails_are_counted_never_quoted(sender, subject, body):
    assert topo_facts.is_sensitive(subject, body, sender=sender)
    plan = topo_facts.split_mails(MailBatch((mail(sender, subject, body),), ()))
    assert plan.lines == () and plan.sensibles == 1
    said = " ".join(r.texte for r in topo_facts.compose_mails(plan, "duo"))
    assert said == "Un mail t'attend. Compris."


@pytest.mark.parametrize("sender,subject,body", [
    ("Paul <p@ami.example>", "Dîner vendredi", "on mange chez moi"), ("Marie <m@x.example>", "Rapport mensuel", "le rapport est prêt"),
    ("Tom <t@x.example>", "Football dimanche", "match à 15 h"), ("Jan <j@x.example>", "Brunch", "dimanche chez nous"),
    ("Julie <j@x.example>", "Point d'équipe", "à 9 h 30")])
def test_ordinary_mails_are_not_flagged(sender, subject, body):
    assert not topo_facts.is_sensitive(subject, body, sender=sender)


@pytest.mark.parametrize("body", [
    "Votre code de vérification est 482913", "Your verification code is 482913", "Mot de passe : abc123", "Mon IBAN est BE68 5390 0754 7034",
    "Faites un virement de 200 euros"])
def test_codes_passwords_and_accounts_are_sensitive(body):
    assert topo_facts.is_sensitive("Info", body, sender="Quelqu'un <q@x.example>")


def test_the_body_alone_is_enough_even_far_into_a_long_text():
    assert topo_facts.is_sensitive("Bonjour", filler(3000, 4) + " mon avocat a répondu", sender="Julie <j@x.example>")


def test_dictated_exclusion_list_works_on_sender_domain_subject_and_body():
    for excluded in ("dupont", "cabinet-dupont.example", "Voisin"):
        assert topo_facts.is_sensitive("Bonjour", "x", sender="Jean Dupont <j@cabinet-dupont.example>", excluded=(excluded,)) or excluded == "Voisin"
    assert topo_facts.is_sensitive("Re: le Voisin", "x", sender="Jean <j@x.example>", excluded=("voisin",))
    assert not topo_facts.is_sensitive("Bonjour", "x", sender="Jean <j@x.example>", excluded=("dupont",))


# ---------------------------------------------------------------- FR / NL / EN : agenda et tâches
@pytest.mark.parametrize("title", [
    "RDV Me Dupont, audience au tribunal", "Rendez-vous avocat", "Chez le médecin", "Visite à l'hôpital", "Litige voisin",
    "Afspraak advocaat", "Rechtbank Luik", "Bij de arts", "Ziekenhuis controle", "Geschil buren",
    "Meeting with my lawyer", "Doctor appointment", "Court order hearing with the attorney", "Hospital visit", "Bank meeting"])
def test_sensitive_agenda_titles_become_a_neutral_appointment(title):
    google = FakeGoogle()
    google.event(title, TODAY, 10, 0, 11)
    google.event(title, TODAY, 14, 30, 15)
    google.event(title, TODAY.replace(day=3), 8, 5, 9)
    agenda = topo_facts.collect_agenda(FakeAuth(google), TODAY)
    assert [a.titre for a in agenda] == ["un rendez-vous à 10 h", "un rendez-vous à 14 h 30", "un rendez-vous à 8 h 05"]


@pytest.mark.parametrize("title", ["Appeler l'avocat", "Prendre rendez-vous chez le médecin", "Advocaat bellen", "Call the lawyer"])
def test_sensitive_tasks_become_a_neutral_task(title):
    google = FakeGoogle()
    google.task(title, "2026-12-02")
    assert topo_facts.collect_tasks(FakeAuth(google))[0].titre == "une tâche à faire"


def test_a_sensitive_agenda_title_and_task_never_reach_the_model():
    google = standard_google()
    google.event("RDV Me Dupont, audience au tribunal", TODAY, 15, 0, 16)
    google.task("Appeler l'avocat Peeters")
    model = FakeModel()
    state = new_maker(google, model).make(TODAY, "")
    assert state.state == "scripted"
    for marker in ("Dupont", "tribunal", "avocat", "Peeters", "audience"):
        assert marker not in model.everything
    assert "un rendez-vous à 15 h" in model.everything and "une tâche à faire" in model.everything


def test_an_all_day_sensitive_event_has_no_hour():
    google = FakeGoogle()
    google.events.append({"id": "e", "summary": "Audience tribunal", "status": "confirmed",
                          "start": {"date": "2026-12-02"}, "end": {"date": "2026-12-03"}})
    assert [a.titre for a in topo_facts.collect_agenda(FakeAuth(google), TODAY)] == ["un rendez-vous dans la journée"]


def test_the_dictated_exclusion_reaches_agenda_tasks_and_mails_in_a_full_run():
    google = standard_google()
    google.add_mail("p1", "Dupont <d@x.example>", "Bonjour", "x", date_ms=10)
    model = FakeModel()
    maker = new_maker(google, model)
    state = maker.make(TODAY, "", excluded=("dossier fête", "perceuse", "dupont"))
    assert state.state == "scripted"
    for marker in ("Dossier Fête", "perceuse", "Dupont"):
        assert marker not in model.everything
    assert state.counts.sensibles == 1
