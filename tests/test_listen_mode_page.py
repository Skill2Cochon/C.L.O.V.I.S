"""1.42 : ligne « Mode d'écoute » (listen_mode) dans les réglages de la page, groupe du mot d'éveil.

La page est lue comme un texte (comme test_lang_guard_page.py) et confrontée au contrat du serveur (policy.py)."""
import re
from pathlib import Path

from clovis import policy

PAGE = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html"
HTML = PAGE.read_text(encoding="utf-8")
FIELDS_START = HTML.index("const FIELDS = [")
FIELDS_END = HTML.index("\n  ];", FIELDS_START)
FIELDS = HTML[FIELDS_START:FIELDS_END]
KEY = 'key: "listen_mode"'


def _entry() -> str:
    assert FIELDS.count(KEY) == 1, "la ligne listen_mode doit exister une seule fois dans FIELDS"
    at = FIELDS.index(KEY)
    begin = FIELDS.rfind("\n    {", 0, at) + 1
    end = FIELDS.index("\n    {", at) if "\n    {" in FIELDS[at:] else len(FIELDS)
    return FIELDS[begin:end]


def _hint() -> str:
    match = re.search(r'hint: "([^"]*)"', _entry())
    assert match is not None
    return match.group(1)


def _keys() -> list:
    return re.findall(r'^    \{ group: "(\w+)", where: "(\w+)", key: "(\w+)"', FIELDS, re.M)


def _keys_of_141():
    """Clés de FIELDS dans la sauvegarde 1.41 (None si elle manque : le test se limite alors au reste)."""
    import zipfile
    zip_path = PAGE.parent.parent.parent / "sauvegardes" / "code-1.41.zip"
    if not zip_path.exists():
        return None
    with zipfile.ZipFile(zip_path) as z:
        old = z.read("clovis/ui/index.html").decode("utf-8")
    start = old.index("const FIELDS = [")
    block = old[start:old.index("\n  ];", start)]
    return [k for _, _, k in re.findall(r'^    \{ group: "(\w+)", where: "(\w+)", key: "(\w+)"', block, re.M)]


def test_entry_is_a_server_enum_of_the_wake_group() -> None:
    entry = _entry()
    assert 'group: "wake"' in entry
    assert 'where: "server"' in entry
    assert 'kind: "enum"' in entry
    assert 'label: "Mode d\'écoute"' in entry


def test_choices_are_the_three_server_values() -> None:
    choices = re.search(r"choices: \{([^}]*)\}", _entry()).group(1)
    ids = re.findall(r"(\w+):\s*\"", choices)
    assert ids == list(policy.LISTEN_MODES)
    assert policy.SETTINGS["listen_mode"].values == tuple(ids)
    assert policy.SETTINGS["listen_mode"].default == "continuous"


def test_row_sits_right_after_the_wake_word_row() -> None:
    keys = [k for _, _, k in _keys()]
    at = keys.index("listen_mode")
    assert keys[at - 1] == "wake_phrase"
    assert [g for g, _, k in _keys() if k == "listen_mode"] == ["wake"]


def test_only_one_row_added_for_the_listen_loop() -> None:
    keys = [k for _, _, k in _keys()]
    old_keys = _keys_of_141()
    if old_keys is not None:
        assert [k for k in keys if k not in ("listen_mode", "voice_stream", "speaker_check", "listen_auto_actions")]   # 1.48 : deux réglages ajoutés par le cahier (L8, L5) == old_keys
    assert keys.count("listen_mode") == 1
    assert [k for k in keys if k.startswith("listen")] == ["listen_mode", "listen_auto_actions"]   # 1.48, L5
    assert keys.count("wake_phrase") == 1


def test_hint_names_the_three_choices_and_is_plain_text() -> None:
    hint = _hint()
    assert "<" not in hint
    for name in ("En continu", "Sous conditions", "À la demande"):
        assert name in hint


def test_help_no_longer_promises_battery_savings() -> None:
    texts = _hint() + HTML[HTML.index("const LISTEN = ["):HTML.index("];", HTML.index("const LISTEN = ["))]
    assert "presque rien" not in texts
    assert "moins de batterie" not in texts
    assert "reste actif pour tes messages" in texts


def test_hint_says_call_listening_is_set_apart() -> None:
    assert "appel" in _hint() and "à part" in _hint()


def test_write_setting_tells_the_app_when_listen_mode_changes() -> None:
    start = HTML.index("async function writeSetting(def, value)")
    body = HTML[start:HTML.index("async function writeWakeForm", start)]
    line = next(l for l in body.splitlines() if "listenSettingsSaved()" in l)
    assert 'def.key === "listen_mode"' in line
    assert 'def.key.indexOf("mute_listen") === 0' in line
    saved = HTML[HTML.index("function listenSettingsSaved()"):]
    assert 'listenCall("listenSettingsChanged")' in saved[:200]


def test_onboarding_choices_still_match_the_server() -> None:
    ids = re.findall(r'\{ id: "(\w+)", name: "[^"]+" \},', HTML[HTML.index("const LISTEN = ["):HTML.index("];", HTML.index("const LISTEN = ["))])
    assert ids == list(policy.LISTEN_MODES)
