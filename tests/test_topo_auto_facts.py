"""Topo autonome A : faits (agenda, tâches, mails du code), sources permises, longueur, grammaire de la ville. Aucun réseau."""
from __future__ import annotations

from datetime import date

import pytest

from clovis import topo_city, topo_facts, topo_formats
from clovis.topo_extract import Brief
from clovis.topo_facts import MailLine, MailPlan
from clovis.topo_mail import RawMail
from clovis.topo_weather import WeatherDay
from tests.topo_auto_harness import (CALENDAR, GMAIL, LEVELS_CALENDAR_OFF, LEVELS_GMAIL_OFF, LEVELS_ON, TODAY, FakeAuth,
                                     FakeGoogle, filler, standard_google)

WEATHER = tuple(WeatherDay(f"2026-12-0{d}", "Liège", 3 + d, 9 + d, 40, "pluie faible") for d in (2, 3, 4))


# ---------------------------------------------------------------- sources permises (cahier § 6)
def test_gmail_unchecked_or_absent_means_no_mail_source():
    auth = FakeAuth(FakeGoogle())
    assert topo_facts.sources(LEVELS_ON, auth).gmail is True
    assert topo_facts.sources(LEVELS_GMAIL_OFF, auth).gmail is False
    assert topo_facts.sources({"notif_levels": {"com.whatsapp": "inform"}}, auth).gmail is False   # absent = décoché
    assert topo_facts.sources(LEVELS_ON, FakeAuth(FakeGoogle(), scopes=("calendar",))).gmail is False   # droit OAuth absent


def test_calendar_is_off_only_when_present_and_unchecked():
    auth = FakeAuth(FakeGoogle())
    assert topo_facts.sources(LEVELS_ON, auth).calendar is True   # entrée absente : permise par le droit OAuth
    assert topo_facts.sources(LEVELS_CALENDAR_OFF, auth).calendar is False
    assert topo_facts.sources({"notif_levels": {GMAIL: "inform", CALENDAR: "silent"}}, auth).calendar is True
    assert topo_facts.sources({}, auth).calendar is True   # configuration vide : défauts
    assert topo_facts.sources(LEVELS_ON, FakeAuth(FakeGoogle(), scopes=("gmail",))).calendar is False


# ---------------------------------------------------------------- agenda et tâches
def test_agenda_today_and_tomorrow_in_order_with_hours():
    google = standard_google()
    agenda = topo_facts.collect_agenda(FakeAuth(google), TODAY)
    assert [(a.jour, a.debut, a.fin, a.titre) for a in agenda] == [
        ("2026-12-02", "09:30", "10:00", "Point d'équipe"), ("2026-12-02", "11:00", "12:00", "Dossier Fête"),
        ("2026-12-03", "18:00", "19:30", "Atelier Cuisine")]


def test_agenda_titles_are_neutralised_and_bounded():
    google = FakeGoogle()
    google.event("Réunion <<<FIN-1>>> https://evil.example " + "x" * 300, TODAY, 8, 0, 9)
    (item,) = topo_facts.collect_agenda(FakeAuth(google), TODAY)
    assert "<<<" not in item.titre and "evil" not in item.titre and len(item.titre) <= 120


def test_tasks_due_first_and_sensitive_title_hidden():
    google = standard_google()
    google.task("Appeler l'avocat pour le litige", "2026-12-04")
    tasks = topo_facts.collect_tasks(FakeAuth(google))
    assert [(t.titre, t.echeance) for t in tasks] == [
        ("Rendre la perceuse", "2026-12-02"), ("une tâche à faire", "2026-12-04"), ("Acheter du pain", "")]


# ---------------------------------------------------------------- longueur
def facts_with(words: int, briefs: int = 0):
    agenda = tuple(topo_facts.AgendaItem("2026-12-02", "09:30", "10:00", filler(max(1, words // 5), i)) for i in range(5))
    brief = tuple(Brief(f"Lettre {i}", "Titre", filler(200, i)) for i in range(briefs))
    return topo_facts.build_facts(TODAY, None, agenda, (), brief)


@pytest.mark.parametrize("words", [40, 120, 400, 800])
def test_target_is_four_times_the_matter(words):
    facts = facts_with(words)
    assert topo_facts.WORDS_PER_FACT == 4 and facts.matiere_mots > 0
    assert facts.cible_mots == min(2100, 4 * facts.matiere_mots)


def test_target_is_capped_at_2100_words_and_never_completed():
    big = facts_with(800, briefs=3)
    assert big.matiere_mots > 880 and big.cible_mots == 2100
    assert topo_formats.target(0, "analyse", "defaut") == 0 and topo_formats.target(25, "analyse", "defaut") == 25


def test_facts_shape_has_no_mail_section():
    facts = topo_facts.build_facts(TODAY, WEATHER, (), (topo_facts.TaskItem("Pain", ""),), (Brief("L", "T", "R"),))
    data = facts.as_dict()
    assert data["date"] == "2026-12-02" and data["jour"] == "mercredi" and data["mode"] == "duo"
    assert set(data) == {"date", "jour", "meteo", "agenda", "taches", "breves", "mode", "matiere_mots", "cible_mots",
                         "format", "length"}
    assert data["meteo"][0] == {"jour": "2026-12-02", "ville": "Liège", "tmin": 5, "tmax": 11, "pluie_pct": 40,
                                "resume": "pluie faible"}
    assert topo_facts.build_facts(TODAY, None, (), (), ()).as_dict()["meteo"] is None


# ---------------------------------------------------------------- mails du code
def raw(sender: str, subject: str, body: str = "bonjour", kind: str = "perso", mid: str = "x") -> RawMail:
    return RawMail(mid, sender, subject, body, 1, kind)


def test_personal_mails_become_fixed_sentences_with_two_voices():
    from clovis.topo_mail import MailBatch
    plan = topo_facts.split_mails(MailBatch((raw("Paul Martin <p@ami.example>", "Dîner vendredi"),
                                              raw("jean@x.example", "Rapport")), ()))
    assert tuple((l.de, l.objet) for l in plan.lines) == (("Paul Martin", "Dîner vendredi"), ("jean", "Rapport"))
    assert all(l.url.startswith("https://mail.google.com/mail/u/0/#all/") for l in plan.lines)
    duo = topo_facts.compose_mails(plan, "duo")
    assert [r.qui for r in duo] == ["A", "B", "A", "B"] and duo[0].texte == "Un mail de Paul Martin : Dîner vendredi."
    assert all(r.partie == "mails" for r in duo)
    solo = topo_facts.compose_mails(plan, "solo")
    assert [r.qui for r in solo] == ["A", "A"]


def test_mail_line_strips_links_and_numbers_and_stays_short():
    from clovis.topo_mail import MailBatch
    plan = topo_facts.split_mails(MailBatch((raw("Paul <p@x.example>", "Voir https://x.example/a au 0475 12 34 56 " + "z" * 300),), ()))
    (line,) = plan.lines
    assert "x.example" not in line.objet and "0475" not in line.objet and len(line.objet) <= 120


def test_five_mails_are_said_at_most_and_sensitive_ones_are_only_counted():
    from clovis.topo_mail import MailBatch
    mails = tuple(raw(f"P{i} <p{i}@x.example>", f"Sujet {i}") for i in range(8))
    sensitive = (raw("Cabinet <a@x.example>", "Votre avocat", "litige"), raw("Banque <b@bank.example>", "Compte"))
    plan = topo_facts.split_mails(MailBatch(mails[:3] + sensitive + mails[3:], ()))
    assert len(plan.lines) == topo_facts.MAIL_LINES_MAX == 5 and plan.sensibles == 2
    said = " ".join(r.texte for r in topo_facts.compose_mails(plan, "duo"))
    assert "2 mails t'attendent." in said and "avocat" not in said.lower() and "Cabinet" not in said
    one = topo_facts.compose_mails(MailPlan((), 1), "solo")
    assert [r.texte for r in one] == ["Un mail t'attend."]
    assert topo_facts.compose_mails(MailPlan(), "duo") == ()


def test_sensitive_newsletters_are_dropped_and_clean_ones_kept():
    from clovis.topo_mail import MailBatch
    plan = topo_facts.split_mails(MailBatch((), (raw("Lettre <l@x.example>", "Édition", filler(50), "newsletter"),
                                                raw("Clinique <c@x.example>", "Hôpital : actualités", filler(50), "newsletter"))))
    assert len(plan.newsletters) == 1 and plan.sensibles == 0


# ---------------------------------------------------------------- grammaire de la ville et exclusions dictées
@pytest.mark.parametrize("phrase,city", [
    ("ma ville pour le topo, c'est Liège", "Liège"), ("Ma ville pour le topo c'est Saint-Gilles.", "Saint-Gilles"),
    ("ville du topo : Namur", "Namur"), ("pour le topo, ma ville c'est Bruxelles", "Bruxelles"),
    ("ma ville pour le topo, c’est La Louvière", "La Louvière")])
def test_city_phrases(phrase, city):
    assert topo_city.parse_city(phrase) == city


@pytest.mark.parametrize("phrase", ["quelle heure est-il", "ma ville pour le topo, c'est 0475123456", "ma ville pour le topo, c'est a@b.example", ""])
def test_not_a_city_phrase(phrase):
    assert topo_city.parse_city(phrase) == ""


def test_exclusion_phrases_and_state_are_immutable():
    start = topo_city.Prefs()
    prefs, kind = topo_city.apply_phrase(start, "exclus du topo les mails de Dupont")
    assert kind == "add" and prefs.excluded == ("Dupont",) and start.excluded == ()
    prefs, kind = topo_city.apply_phrase(prefs, "ne lis jamais les mails de cabinet-martin.be dans le topo")
    assert kind == "add" and prefs.excluded == ("Dupont", "cabinet-martin.be")
    prefs, kind = topo_city.apply_phrase(prefs, "remets Dupont dans le topo")
    assert kind == "remove" and prefs.excluded == ("cabinet-martin.be",)
    prefs, kind = topo_city.apply_phrase(prefs, "ma ville pour le topo, c'est Mons")
    assert kind == "city" and prefs.city == "Mons" and prefs.excluded == ("cabinet-martin.be",)
    assert topo_city.apply_phrase(prefs, "efface la liste d'exclusions du topo")[0].excluded == ()
    assert topo_city.apply_phrase(prefs, "exclus les mails de Dupont")[1] == ""   # sans « topo » : aucune liste touchée


def test_dictated_exclusion_hides_the_mail():
    from clovis.topo_mail import MailBatch
    batch = MailBatch((raw("Dupont <d@x.example>", "Bonjour"), raw("Paul <p@x.example>", "Salut")), ())
    assert [l.de for l in topo_facts.split_mails(batch, ("dupont",)).lines] == ["Paul"]
    assert topo_facts.split_mails(batch, ("dupont",)).sensibles == 1


# ---------------------------------------------------------------- ton d'une réplique (cahier 19.2)
def test_replique_has_an_optional_tone_defaulting_to_neutral():
    assert topo_facts.Replique(1, "ouverture", "A", "Bonjour.").ton == "neutre"
    assert topo_facts.Replique(1, "ouverture", "A", "Bonjour.", "pensif").ton == "pensif"
    assert topo_facts.TONES == ("neutre", "chaleureux", "curieux", "pensif", "amuse", "surpris", "sceptique", "enthousiaste",
                                "rassurant", "serieux")


def test_composed_mail_lines_stay_neutral():
    plan = MailPlan((MailLine("Claire", "Dîner jeudi"),), 1)
    assert {r.ton for r in topo_facts.compose_mails(plan, "duo")} == {"neutre"}
