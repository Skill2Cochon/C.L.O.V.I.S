"""1.58 : règles PURES de la création de routine à la voix (`clovis/routine_voice.py`). Aucun agent, aucun disque."""
import copy

import pytest

from clovis import routine_rules, routine_voice as rv

FULL_WEEK = [1, 2, 3, 4, 5, 6, 7]


def routine(actions=None, **extra):
    base = {"id": "r4", "nom": "bonne soirée", "livree": False, "actif": True,
            "declencheur": {"type": "phrase", "phrases": ["bonne soirée"]},
            "conditions": {"heures": ["18:00", "23:00"], "jours": [1, 2, 3], "une_fois_par_jour": True},
            "actions": actions if actions is not None else [{"type": "lampe", "etat": "on"}]}
    return {**base, **extra}


@pytest.mark.parametrize("action,request_text,expected", [
    ("create", "crée une routine bonne soirée", True),
    ("create", "ajoute une routine qui allume la lampe", True),
    ("create", "ne crée pas de routine", False),
    ("create", "quelle heure est-il", False),
    ("update", "modifie la routine bonne soirée", True),
    ("update", "mets la musique à 30 dans ma routine", True),
    ("update", "ne modifie pas la routine", False),
    ("enable", "active la routine bonne soirée", True),
    ("enable", "rallume la routine", True),
    ("enable", "désactive la routine", False),
    ("disable", "désactive la routine bonne soirée", True),
    ("disable", "éteins la routine bonne soirée", True),
    ("disable", "ne coupe pas la routine", False),
    ("delete", "supprime la routine bonne soirée", True),
    ("delete", "efface la routine", True),
    ("delete", "ne supprime pas la routine", False),
    ("delete", "crée une routine", False),
])
def test_verbs_per_action_and_negation_refuses(action, request_text, expected):
    assert rv.asked_verb(action, request_text) is expected


def test_unknown_action_or_non_text_request_has_no_verb():
    assert rv.asked_verb("list", "crée une routine") is False
    assert rv.asked_verb("create", None) is False
    assert rv.asked_verb("create", 42) is False


def test_cancel_blocks_earlier_requests():
    assert rv.asked_verb("create", "laisse tomber, crée une routine") is False
    assert rv.asked_verb("delete", "annule, supprime la routine") is False


def test_said_in_requires_a_contiguous_run():
    request = "crée une routine bonne soirée qui allume la lampe"
    assert rv.said_in("bonne soirée", request) is True
    assert rv.said_in("allume lampe", request) is True   # mots de liaison ignorés des deux côtés
    assert rv.said_in("bonne lampe", request) is False   # mots présents mais non contigus
    assert rv.said_in("soirée bonne", request) is False
    assert rv.said_in("bonne nuit", request) is False


def test_said_in_refuses_empty_or_link_only_text():
    assert rv.said_in("", "crée une routine") is False
    assert rv.said_in("la le", "la le routine") is False
    assert rv.said_in(None, "crée une routine") is False
    assert rv.said_in("bonne soirée", None) is False


def test_said_in_refuses_a_dropped_negation():
    assert rv.said_in("appeler Marc", "ne surtout pas appeler Marc") is False
    assert rv.said_in("ne pas appeler Marc", "ne pas appeler Marc") is True


def test_build_new_defaults_phrase_to_name_and_full_week():
    built = rv.build_new({"action": "create", "name": "bonne soirée", "steps": [{"type": "saluer"}]})
    assert built["id"] == "" and built["livree"] is False and built["actif"] is True
    assert built["declencheur"] == {"type": "phrase", "phrases": ["bonne soirée"]}
    assert built["conditions"] == {"heures": None, "jours": FULL_WEEK, "une_fois_par_jour": False}
    assert built["actions"] == [{"type": "saluer"}]
    clean, error = routine_rules.validate(built, "clovis")
    assert error is None and clean["nom"] == "bonne soirée"


def test_build_new_keeps_given_phrases_and_does_not_share_the_arguments():
    args = {"name": "x y", "phrases": ["je rentre"], "steps": [{"type": "dire", "texte": "salut"}]}
    built = rv.build_new(args)
    built["actions"][0]["texte"] = "changé"
    assert args["steps"][0]["texte"] == "salut" and built["declencheur"]["phrases"] == ["je rentre"]


def test_build_update_keeps_absent_fields_conditions_and_active():
    current = routine(actif=False)
    built = rv.build_update(current, {"action": "update", "name": "bonne soirée", "steps": [{"type": "saluer"}]})
    assert built["actions"] == [{"type": "saluer"}]
    assert built["declencheur"] == current["declencheur"] and built["conditions"] == current["conditions"]
    assert built["actif"] is False and built["id"] == "r4" and built["nom"] == "bonne soirée"
    other = rv.build_update(current, {"action": "update", "name": "bonne soirée", "phrases": ["je rentre"]})
    assert other["declencheur"]["phrases"] == ["je rentre"] and other["actions"] == current["actions"]


def test_build_update_returns_a_new_object():
    current = routine()
    before = copy.deepcopy(current)
    built = rv.build_update(current, {"name": "bonne soirée", "steps": [{"type": "saluer"}], "phrases": ["autre"]})
    built["conditions"]["jours"].append(9)
    built["declencheur"]["phrases"].append("z")
    assert current == before and built is not current


def test_only_existing_action_types_pass():
    for kind in ("sms", "appel", "ouvrir_app", "routine", "tap", "inconnu"):
        built = rv.build_new({"name": "x y", "steps": [{"type": kind}]})
        clean, error = routine_rules.validate(built, "clovis")
        assert clean is None and error["champ"] == "actions[0]", kind
    assert set(rv.ACTIONS) == {"list", "create", "update", "enable", "disable", "delete"}
    assert set(rv.EFFECT_ACTIONS) <= set(routine_rules.ALLOWED_ACTIONS)


def test_effects_are_music_volume_torch_timer_only():
    assert rv.EFFECT_ACTIONS == ("musique", "volume", "lampe", "minuteur")
    speech = routine([{"type": "saluer"}, {"type": "dire", "texte": "ok"}, {"type": "topo"}, {"type": "agenda_jour"}])
    assert rv.effects(speech) == ()
    mixed = routine([{"type": "lampe", "etat": "on"}, {"type": "dire", "texte": "ok"},
                     {"type": "volume", "flux": "music", "niveau": 30}])
    assert rv.effects(mixed) == ("lampe", "volume")
    assert rv.effects(routine([{"type": "musique", "geste": "pause"}, {"type": "minuteur", "secondes": 60, "libelle": ""}])
                      ) == ("musique", "minuteur")
    assert rv.effects({}) == ()


def test_spoken_and_card_summaries_in_plain_words():
    soiree = routine([{"type": "lampe", "etat": "on"}, {"type": "volume", "flux": "music", "niveau": 30}])
    assert rv.card_summary(soiree, "create") == (
        "Créer la routine « bonne soirée », lancée par « bonne soirée » : lampe allumée, volume musique à 30 %")
    assert rv.card_summary(soiree, "update").startswith("Modifier la routine « bonne soirée »")
    assert rv.spoken_summary(soiree, "create") == (
        "Routine « bonne soirée » créée : « bonne soirée » allume la lampe et met la musique à 30 %.")
    assert rv.spoken_summary(soiree, "update").startswith("Routine « bonne soirée » modifiée")
    assert rv.spoken_summary(soiree, "disable") == "Routine « bonne soirée » éteinte."
    assert rv.spoken_summary(soiree, "enable") == "Routine « bonne soirée » allumée."
    assert rv.spoken_summary(soiree, "delete") == "Routine « bonne soirée » supprimée."
    assert rv.describe_action({"type": "minuteur", "secondes": 300, "libelle": "pâtes"}) == "minuteur de 5 min « pâtes »"
    assert rv.describe_action({"type": "dire", "texte": "bonne nuit"}) == "dit « bonne nuit »"
    assert rv.describe_action({"type": "lampe", "etat": "off"}) == "lampe éteinte"


def test_disk_summary_has_counts_and_types_only():
    secret = routine([{"type": "dire", "texte": "MOT-SECRET"}, {"type": "lampe", "etat": "on"},
                      {"type": "volume", "flux": "music", "niveau": 30}], nom="NOM-SECRET")
    text = rv.disk_summary(secret)
    assert text == "Routine à effet (3 actions : lampe, volume)"
    assert "SECRET" not in text


def test_raw_argument_bounds():
    assert rv.raw_too_long({"action": "create", "name": "ok", "steps": [{"type": "saluer"}] * 8}) is False
    assert rv.raw_too_long({"steps": [{"type": "saluer"}] * 9}) is True
    assert rv.raw_too_long({"phrases": ["a"] * 6}) is False
    assert rv.raw_too_long({"phrases": ["a"] * 7}) is True
    assert rv.raw_too_long({"name": "x" * 201}) is True
    assert rv.raw_too_long({"name": "x" * 200}) is False
    assert rv.raw_too_long({"phrases": ["x" * 201]}) is True
    assert rv.raw_too_long({"steps": [{"type": "dire", "texte": "x" * 201}]}) is True
    assert rv.RAW_MAX["chaine"] == 200 and rv.RAW_MAX["steps"] == 8 and rv.RAW_MAX["phrases"] == 6


def test_mentions_routine():
    assert rv.mentions_routine("crée une routine") is True
    assert rv.mentions_routine("Mes ROUTINES du soir") is True
    assert rv.mentions_routine("routinez") is True            # un mot qui COMMENCE par « routine »
    assert rv.mentions_routine("une sous-routine") is True    # « sous » puis « routine » : mots normalisés séparés
    assert rv.mentions_routine("quelle heure est-il") is False
    assert rv.mentions_routine(None) is False and rv.mentions_routine(5) is False
