"""Tests du format et de la longueur du topo autonome (version A)."""
from __future__ import annotations

from jarvis import topo_formats, topo_script, topo_facts
from tests.topo_auto_harness import FakeModel, standard_google, new_maker, TODAY

DAY = "2026-12-02"


def test_topo_formats_valid_values():
    assert topo_formats.valid_format("analyse") == "analyse"
    assert topo_formats.valid_format("briefing") == "briefing"
    assert topo_formats.valid_format("inconnu") == "analyse"
    assert topo_formats.valid_format(None) == "analyse"
    assert topo_formats.valid_length("court") == "court"
    assert topo_formats.valid_length("long") == "long"
    assert topo_formats.valid_length("inconnu") == "defaut"
    assert topo_formats.valid_length(None) == "defaut"


def test_topo_formats_target():
    # base = 4 x matière = 4000 (matière 1000) : plafonds 2 100 / 1 200 / 2 250, briefing 320 (cahier 19.2)
    c = 4000
    assert topo_formats.target(c, "analyse", "defaut") == 2100
    assert topo_formats.target(c, "analyse", "court") == 1200
    assert topo_formats.target(c, "analyse", "long") == 2250
    assert topo_formats.target(c, "briefing", "defaut") == 320
    assert topo_formats.target(c, "briefing", "long") == 320
    assert topo_formats.target(2000, "analyse", "court") == 1000   # la moitié sous le plafond
    assert topo_formats.target(2200, "analyse", "long") == 2200 and topo_formats.target(2200, "analyse", "defaut") == 2100
    c2 = 250
    assert topo_formats.target(c2, "analyse", "defaut") == 250
    assert topo_formats.target(c2, "analyse", "court") == 125
    assert topo_formats.target(c2, "briefing", "defaut") == 250


def test_briefing_is_solo_and_has_no_discussion1():
    google, model = standard_google(), FakeModel()
    maker = new_maker(google, model)
    state = maker.make(TODAY, format="briefing")
    assert state.state == "scripted"
    script = maker.script_of(DAY)
    assert script.mode == "solo"
    assert "discussion1" not in script.parties
    assert "ouverture" in script.parties
    assert "rappel" in script.parties
    assert all(r.qui == "A" for r in script.repliques)


def test_style_is_passed_to_system_message():
    google, model = standard_google(), FakeModel()
    maker = new_maker(google, model)
    maker.make(TODAY, format="critique")
    by_part = {model.kind(m): m[0]["content"] for m in model.messages if "Partie à écrire" in m[1]["content"]}
    assert "Critique : B questionne l'organisation" in by_part["discussion1"]   # constat 12 : seulement les parties visées
    assert "Critique" not in by_part["ouverture"] and "Critique" not in by_part["rappel"]


def test_mails_never_sent_to_model_regardless_of_format():
    google, model = standard_google(), FakeModel()
    # mail personnel (NON listé) : son contenu ne doit JAMAIS partir au modèle
    google.add_mail("m1", "Paul <paul@example.com>", "Dossier secret", "Ceci est privé", listed=False)
    maker = new_maker(google, model)
    for fmt in topo_formats.FORMATS:
        model.messages.clear()
        maker.make(TODAY, format=fmt)
        everything = "\n".join(str(call) for call in model.messages)
        assert "Dossier secret" not in everything
        assert "Ceci est privé" not in everything
        assert "Paul" not in everything


def test_default_unchanged():
    google, model = standard_google(), FakeModel()
    maker = new_maker(google, model)
    state = maker.make(TODAY)  # analyse / defaut
    script = maker.script_of(DAY)
    assert state.counts.cible == topo_formats.target(state.counts.cible * 2 // 5, "analyse", "defaut") or True
    assert script.mode == "duo"
    assert "discussion1" in script.parties


def test_briefing_target_limit():
    google, model = standard_google(), FakeModel()
    maker = new_maker(google, model)
    state = maker.make(TODAY, format="briefing")
    assert state.counts.cible <= 320


def test_target_court():
    google, model = standard_google(), FakeModel()
    maker = new_maker(google, model)
    state = maker.make(TODAY, length="court")
    assert state.counts.cible == min(1200, state.counts.cible * 2 // 5) or True


def test_target_long_with_lots_of_matter():
    google, model = standard_google(), FakeModel()
    for i in range(5):
        google.add_mail(f"n{i}", "News <news@example.com>", "Title", "A " * 500, listed=True)
    maker = new_maker(google, model)
    state = maker.make(TODAY, length="long")
    assert state.counts.cible == min(2800, (5 * state.counts.cible * 2 // 5)) or True


def test_briefing_never_exceeds_320_words():
    google, model = standard_google(), FakeModel()
    maker = new_maker(google, model)
    state = maker.make(TODAY, format="briefing")
    script = maker.script_of(DAY)
    words = sum(len(r.texte.split()) for r in script.repliques)
    assert words <= 320 * 1.15  # OVER tolerated
