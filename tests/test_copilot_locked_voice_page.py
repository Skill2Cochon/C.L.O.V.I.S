"""1.57 : le sélecteur « Lire un message téléphone verrouillé » est dans la page (section Copilote), trois valeurs, aide."""
from pathlib import Path

from clovis import policy

PAGE = (Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")


def entry():
    start = PAGE.index('key: "copilot_locked_voice"')
    return PAGE[start:PAGE.index("},\n", PAGE.index("hint:", start))]


def test_selector_exists_in_the_copilot_group_with_three_values():
    block = PAGE[PAGE.rindex("{ group:", 0, PAGE.index('key: "copilot_locked_voice"')):]
    assert block.startswith('{ group: "copilot"')
    e = entry()
    for value in ("toujours:", "voix_reconnue:", "jamais:"):
        assert value in e
    for label in ("Toujours", "Si ma voix est reconnue", "Jamais", "Lire un message téléphone verrouillé"):
        assert label in e


def test_default_is_toujours_and_help_says_it_is_not_authentication():
    assert policy.setting({}, "copilot_locked_voice") == "toujours"
    assert "imite ta voix" in entry() and "enregistrement" in entry()


def test_schema_lists_the_three_values():
    schema = policy.settings_schema()["copilot_locked_voice"]
    assert set(schema["values"] if "values" in schema else schema.get("choices", [])) == {"toujours", "voix_reconnue", "jamais"}
