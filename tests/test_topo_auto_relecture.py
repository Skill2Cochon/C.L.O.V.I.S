"""Topo autonome A, relecture 04 : constats 5 (heures, degrés, pourcentages), 6 (titre et brève), 7 (exceptions), 8 (textes de
tiers dits par le code), 10 (échéance du jour), 11 (grammaire dictée), 12 (styles par partie), 13 et 14 (texte Java et garde)."""
from __future__ import annotations

import http.client
import json
import re
from datetime import timedelta
from pathlib import Path

import pytest

from clovis import topo_city, topo_facts, topo_formats, topo_script, topo_extract
from clovis.topo_extract import Brief, validate_brief
from clovis.topo_facts import AgendaItem, MailLine, MailPlan, TaskItem
from clovis.topo_weather import WeatherDay
from tests.topo_auto_harness import TODAY, FakeModel, filler, new_maker, standard_google

ROOT = Path(__file__).resolve().parent.parent
SRC = {"agenda": (AgendaItem("2026-12-02", "09:30", "10:00", "Point d'équipe"),
                  AgendaItem("2026-12-02", "14:00", "15:00", "Atelier"))}
WEATHER = (WeatherDay("2026-12-02", "Liège", 3, 9, 40, "pluie faible"),)


def allowed(agenda=SRC["agenda"], brief=None, briefs=()):
    facts = topo_facts.build_facts(TODAY, WEATHER, agenda, (TaskItem("Acheter du pain", ""),), briefs)
    return topo_script.allowed_for(facts, brief)


# ---------------------------------------------------------------- constat 5 : les 6 phrases du rapport
@pytest.mark.parametrize("text", ["L'atelier est à 14 h 30.", "Il fera 12 degrés.", "Le rendez-vous dure 40 minutes.",
                                  "Rendez-vous à quatorze heures trente.", "Il y a 12 % de pluie.", "On se voit à 9 h 45."])
def test_the_six_sentences_of_the_report_are_refused(text):
    assert not topo_script.reply_ok(text, allowed())


@pytest.mark.parametrize("text", ["Le rendez-vous dure 30 minutes.", "On commence à 9 h 30.", "On commence à 9h30.",
                                  "On commence à neuf heures trente.", "On commence à 09:30.", "On commence à 9 heures 30.",
                                  "L'atelier est à 14 h.", "L'atelier est à quatorze heures.", "Il fera 9 degrés, 3 degrés au plus bas.",
                                  "Il fera 9 °C.", "Il y a 40 % de pluie.", "Il y a quarante pour cent de pluie.",
                                  "Le point dure une demi-heure de 9 h 30 à 10 h.", "L'atelier dure une heure."])
def test_the_real_hours_degrees_and_percentages_pass(text):
    assert topo_script.reply_ok(text, allowed()), text


def test_midi_passes_only_when_the_facts_have_noon():
    noon = (AgendaItem("2026-12-02", "12:00", "13:00", "Déjeuner"),)
    assert topo_script.reply_ok("On mange à midi.", allowed(noon))
    assert topo_script.reply_ok("On mange à 12 h.", allowed(noon))
    assert topo_script.reply_ok("On mange à douze heures.", allowed(noon))
    assert not topo_script.reply_ok("On mange à midi.", allowed())


def test_half_and_quarter_forms_are_read_as_hours():
    facts = (AgendaItem("2026-12-02", "09:30", "10:00", "Point"), AgendaItem("2026-12-02", "08:45", "09:15", "Café"))
    assert topo_script.reply_ok("Neuf heures et demie.", allowed(facts))
    assert topo_script.reply_ok("Neuf heures moins le quart.", allowed(facts))
    assert topo_script.reply_ok("Neuf heures et quart.", allowed(facts))   # 09:15 : la fin du café
    assert not topo_script.reply_ok("Dix heures et quart.", allowed(facts))


# ---------------------------------------------------------------- constat 6 : titre et brève
def title_result(title: str, source: str = ""):
    source = source or ("La lettre explique des choses utiles. " + filler(200, 1))
    raw = json.dumps({"titre": title, "resume": "La lettre explique que " + filler(180, 2) + "."}, ensure_ascii=False)
    return validate_brief(raw, "La Lettre", source).reason


@pytest.mark.parametrize("title", ["Rappelle Maître Dupont, la hausse est de 87 pour cent", "Appelle ton voisin", "Votre avis compte",
                                   "La hausse est de 87 pour cent", "Le litige du voisin", "Écris à contact@evil.example"])
def test_a_bad_title_refuses_the_whole_brief(title):
    assert title_result(title) == "forme"


def test_a_clean_title_passes_and_its_numbers_may_come_from_the_source():
    assert title_result("Une semaine de nouvelles") == "ok"
    assert title_result("La hausse de 87 pour cent", "La lettre dit 87 pour cent. " + filler(200, 1)) == "ok"


def test_the_words_and_numbers_of_a_brief_are_only_allowed_in_its_own_discussion():
    brief = Brief("La Lettre", "Berlin fête 77 ans", "À Berlin, 77 invités viennent à la fête. " + filler(60, 1))
    text = "Demain à Berlin il y aura 77 invités."
    assert not topo_script.reply_ok(text, allowed(briefs=(brief,)))             # ouverture, discussion1, rappel
    assert topo_script.reply_ok(text, allowed(brief=brief, briefs=(brief,)))    # discussion2 de cette brève
    other = Brief("Autre", "Autre titre", "Un résumé sans lien. " + filler(60, 2))
    assert not topo_script.reply_ok(text, allowed(brief=other, briefs=(brief, other)))


# ---------------------------------------------------------------- constat 7 : l'imprévu devient un code
def test_an_unexpected_weather_exception_is_not_a_crash():
    def broken(url, timeout, max_bytes):
        raise http.client.IncompleteRead(b"x")
    state = new_maker(standard_google(), FakeModel(), weather=broken).make(TODAY, "Liège")
    assert state.state == "scripted" and state.counts.meteo is False


def test_any_other_exception_is_the_code_interne_and_the_lock_is_released(monkeypatch, caplog):
    import logging
    caplog.set_level(logging.INFO)
    maker = new_maker(standard_google(), FakeModel())
    monkeypatch.setattr(topo_facts, "collect_agenda", lambda *a, **k: (_ for _ in ()).throw(ValueError("Maître Dupont")))
    state = maker.make(TODAY, "")
    assert state.state == "failed" and state.code == "interne" and state.attempts == 1
    assert "Dupont" not in "\n".join(r.getMessage() for r in caplog.records)
    assert "ValueError" in "\n".join(r.getMessage() for r in caplog.records)
    assert maker.make(TODAY, "").code == "interne"   # le verrou est rendu : un second essai part
    assert maker._collected == {}                    # jour perdu (2 tentatives) : aucun corps de lettre gardé


def test_a_failing_background_thread_ends_in_a_code():
    maker = new_maker(standard_google(), FakeModel(), connected=False)
    outcome, _ = maker.start(TODAY)
    maker.join(10)
    assert outcome == "started" and maker.state("2026-12-02").code == "non_relie"
    assert maker.start(TODAY)[0] == "started"
    maker.join(10)


def test_collected_data_of_a_past_date_is_dropped():
    maker = new_maker(standard_google(), FakeModel({"*": "pas du json"}))
    maker.make(TODAY, "")
    assert "2026-12-02" in maker._collected
    maker.make(TODAY + timedelta(days=1), "")
    assert "2026-12-02" not in maker._collected


# ---------------------------------------------------------------- constat 8 : textes de tiers
@pytest.mark.parametrize("source", ["Clique ici maintenant", "x" * 41, "Cabinet Avocat Martin", "Votre journal", "evil@x.example", ""])
def test_a_suspect_source_name_is_not_said(source):
    assert topo_script._prefix(source, [("A", "Bonjour tout le monde.", "neutre")])[0][1].startswith("D'après une lettre, ")


def test_a_clean_source_name_is_said():
    assert topo_script._prefix("La Lettre Verte", [("A", "Bonjour tout le monde.", "neutre")])[0][1].startswith("D'après la lettre de La Lettre Verte, ")


def test_a_mail_subject_that_starts_with_an_order_is_not_said():
    plan = MailPlan((MailLine("Service colis", "Payez les frais de douane aujourd'hui"), MailLine("Claire", "Dîner jeudi")), 0)
    said = [r.texte for r in topo_facts.compose_mails(plan, "solo")]
    assert said == ["Un mail de Service colis.", "Un mail de Claire : Dîner jeudi."]


# ---------------------------------------------------------------- constat 10 (19.6, point 4) : une échéance par tentative
def test_the_ten_minute_deadline_is_one_per_attempt_not_one_for_the_day():
    now = [0.0]
    model = FakeModel({"*": "pas du json"}, on_call=lambda m: now.__setitem__(0, now[0] + 250))
    maker = new_maker(standard_google(), model, mono=lambda: now[0])
    first = maker.make(TODAY, "")
    calls = model.calls
    assert first.state == "failed" and first.code == "budget" and calls == 3   # 0, 250 et 500 s : l'échéance est à 600 s
    second = maker.make(TODAY, "")
    assert second.state == "failed" and second.code == "budget" and model.calls == 2 * calls   # nouvelle échéance : 3 appels de plus
    assert second.attempts == 2
    third = maker.make(TODAY, "")
    assert third.code == "tentatives" and model.calls == 2 * calls   # deux tentatives au plus par jour


# ---------------------------------------------------------------- constat 11 : grammaire dictée
@pytest.mark.parametrize("phrase,expected", [
    ("n'inclus pas les mails de Dupont dans le topo", ("add", "Dupont")),
    ("ne plus exclure Dupont du topo", ("remove", "Dupont")),
    ("remets Dupont dans le topo", ("remove", "Dupont")),
    ("vide la liste d'exclusion", None),
    ("vide la liste d'exclusion du topo", ("clear", "")),
    ("exclus Dupont du topo", ("add", "Dupont"))])
def test_dictated_exclusions(phrase, expected):
    assert topo_city.parse_exclusion(phrase) == expected


def test_valid_term_docstring_matches_the_code():
    assert topo_city.valid_term("news@lettre.example") == "news@lettre.example"
    assert "adresse mail" in topo_city.valid_term.__doc__ and "permis" in topo_city.valid_term.__doc__


# ---------------------------------------------------------------- constat 12 : formats
def test_the_debate_style_only_reaches_the_discussion_of_a_brief_and_critique_the_two_discussions():
    assert "Débat" in topo_formats.style("debat", "discussion2")
    for part in ("ouverture", "discussion1", "rappel"):
        assert topo_formats.style("debat", part) == topo_formats.NEUTRAL_STYLE
    assert "Critique" in topo_formats.style("critique", "discussion1") and "Critique" in topo_formats.style("critique", "discussion2")
    assert topo_formats.style("critique", "ouverture") == topo_formats.NEUTRAL_STYLE
    assert "Briefing" in topo_formats.style("briefing", "ouverture")


def _systems(model):
    return {model.kind(c): c[0]["content"] for c in model.messages if "Partie à écrire" in c[1]["content"]}


def test_a_debate_without_a_brief_is_written_as_an_analysis_and_counted():
    model = FakeModel()
    maker = new_maker(standard_google(), model)
    state = maker.make(TODAY, "", format="debat")
    assert state.state == "scripted" and state.counts.repli_format is True and maker.view("2026-12-02")["repli_format"] == 1
    assert all("Débat" not in text for text in _systems(model).values())
    assert all("Analyse" in text for text in _systems(model).values() if "Analyse" in text) and _systems(model)


def test_a_debate_with_a_brief_keeps_its_style_on_the_brief_only():
    google = standard_google()
    google.add_mail("n1", "La Lettre <news@lettre.example>", "Édition", filler(520, 1), listed=True, date_ms=700)
    model = FakeModel()
    state = new_maker(google, model).make(TODAY, "", format="debat")
    systems = _systems(model)
    assert state.counts.breves == 1 and state.counts.repli_format is False
    assert "Débat" in systems["discussion2"] and "Débat" not in systems["ouverture"] and "Débat" not in systems["discussion1"]


def test_briefing_prompts_have_one_voice_and_no_hosts():
    model = FakeModel()
    google = standard_google()
    google.add_mail("n1", "La Lettre <news@lettre.example>", "Édition", filler(520, 1), listed=True, date_ms=700)
    new_maker(google, model).make(TODAY, "", format="briefing")
    for call in model.messages:
        everything = call[0]["content"] + call[1]["content"]
        if "Partie à écrire" in call[1]["content"]:
            assert "une seule voix" in call[0]["content"] and "voix complice" not in call[0]["content"]
            assert "hôtes" not in everything and '"qui":"B"' not in everything


# ---------------------------------------------------------------- constats 13 et 14 : texte Java et garde
POCKET = ROOT / "android/src/app/clovis/pocket"


def test_the_sample_dialog_stops_the_synth_when_it_closes():
    text = (POCKET / "TopoSampleDialog.java").read_text(encoding="utf-8")
    block = text[text.index("setOnDismissListener"):text.index(".create()")]
    assert "TopoSynth.stop();" in block


def test_clovis_voice_stops_the_sample_through_wakebus_and_wakeservice_is_untouched():
    bus = (POCKET / "WakeBus.java").read_text(encoding="utf-8")
    assert re.search(r"static void noteClovisSpeaking\(\)", bus) and "TopoSynth.stop()" in bus
    page = bus[bus.index("static void setActivitySpeaking"):]
    assert "noteClovisSpeaking();" in page[:300]
    assert "noteClovisSpeaking" in (POCKET / "ServiceVoice.java").read_text(encoding="utf-8")
    assert "TopoSynth" not in (POCKET / "WakeService.java").read_text(encoding="utf-8")


def test_build_guard_covers_every_speak_call_with_a_named_exception():
    script = (ROOT / "android/build.sh").read_text(encoding="utf-8")
    assert "(ServiceVoice|SpeechController|TopoSynth)" in script and "engine.speak hors de TopoSynth" in script
    pocket = ROOT / "android/src/app/clovis/pocket"
    makers = sorted(p.name for p in pocket.glob("*.java") if "new TextToSpeech(" in p.read_text(encoding="utf-8"))
    assert makers == ["ServiceVoice.java", "SpeechController.java", "TopoSynth.java"]
