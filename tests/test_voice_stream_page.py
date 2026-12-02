"""1.45 : réglage « Volume de la voix de Clovis » dans la page (réglage de l'app, même chemin que phrase_end_patience).

La page est lue comme un texte (comme test_listen_mode_page.py) ; la ligne des niveaux et du repli est une fonction
pure, exécutée par node entre deux marqueurs (comme test_listen_page.py). Contrat du pont : ClovisNative.getVoiceVolumes()
rend {"choice", "final", "reason", "levels": {flux: {"now", "max"}}} ; méthode absente ou JSON illisible : pas de ligne."""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

PAGE = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html"
HTML = PAGE.read_text(encoding="utf-8")
NODE = shutil.which("node")
KEY = 'key: "voice_stream"'
LABELS = {"ring": "Comme la sonnerie", "notification": "Comme les notifications", "alarm": "Comme les alarmes",
          "media": "Comme le multimédia (avant la 1.45)"}
REASONS = ["choix", "silencieux", "vibreur", "npd", "npd_alarme", "appel", "casque", "zero", "media"]
SAMPLE = {"choice": "ring", "final": "media", "reason": "vibreur",
          "levels": {"ring": {"now": 5, "max": 7}, "notification": {"now": 2, "max": 7},
                     "alarm": {"now": 1, "max": 7}, "media": {"now": 1, "max": 25}}}
FAINT = " Clovis sera à peine audible : monte ce volume."


def _between(begin: str, end: str) -> str:
    start = HTML.index(begin)
    return HTML[start:HTML.index(end, start)]


def _fields() -> str:
    return _between("const FIELDS = [", "\n  ];")


def _entry() -> str:
    fields = _fields()
    assert fields.count(KEY) == 1, "la ligne voice_stream doit exister une seule fois dans FIELDS"
    at = fields.index(KEY)
    begin = fields.rfind("\n    {", 0, at) + 1
    end = fields.index("\n    {", at) if "\n    {" in fields[at:] else len(fields)
    return fields[begin:end]


def _hint() -> str:
    match = re.search(r'hint: "([^"]*)"', _entry())
    assert match is not None
    return match.group(1)


def _info(**changes) -> dict:
    info = json.loads(json.dumps(SAMPLE))
    levels = changes.pop("levels", {})
    info.update(changes)
    info["levels"].update(levels)
    return info


# ---------------------------------------------------------------- la ligne FIELDS
def test_entry_is_an_app_enum_shown_in_the_voice_view() -> None:
    entry = _entry()
    assert entry.startswith('    { group: "voice", where: "app", key: "voice_stream", kind: "enum"')
    assert 'label: "Volume de la voix de Clovis"' in entry


def test_four_choices_in_order_with_the_exact_labels() -> None:
    choices = re.search(r"choices: \{([^}]*)\}", _entry()).group(1)
    assert re.findall(r'(\w+): "([^"]*)"', choices) == list(LABELS.items())


def test_setting_goes_through_the_generic_app_path_only() -> None:
    # Une seule mention : la ligne FIELDS. Lecture par getAppSettings, écriture par setAppSetting(def.key), comme address_form.
    assert HTML.count("voice_stream") == 1
    write = _between("async function writeSetting(def, value)", "async function writeWakeForm")
    assert 'nativeCall("setAppSetting", def.key, String(value))' in write
    available = _between("function fieldAvailable(def)", "function renderSettings()")
    assert 'if (def.where === "app") return appSettings !== null && appBridge() && appSettings[def.key] !== undefined;' in available


# ---------------------------------------------------------------- l'aide
def test_hint_is_plain_text_and_says_the_five_things() -> None:
    hint = _hint()
    assert "<" not in hint
    for phrase in ("Le curseur Appels ne sert que pendant un appel.",
                   "Garde le curseur Sonnerie haut : Clovis parle dessus.",
                   "Une réponse privée sort plus fort ; avec un casque, Clovis reste sur le casque.",
                   "En silencieux, en vibreur ou en Ne pas déranger, Clovis repasse sur le multimédia, "
                   "sauf avec « Comme les alarmes », tant que les alarmes restent permises."):
        assert phrase in hint, phrase
    # Relecture du 23/11 (son m4) : « sauf avec les alarmes » sans condition était faux en Ne pas déranger sans alarmes.
    assert "sauf avec « Comme les alarmes »." not in hint


def test_notification_read_aloud_starts_with_the_prefix_the_app_treats_as_unprompted() -> None:
    # Relecture du 23/11 (son m2) : la page lit une notification sans qu'on le lui demande ; l'app reconnaît cette
    # lecture à son début (VoiceStream.pageSpontaneous) et ne la sort jamais sur le volume des alarmes.
    java = (PAGE.parent.parent.parent / "android" / "src" / "app" / "clovis" / "pocket" / "VoiceStream.java")
    prefix = re.search(r'PAGE_NOTIFICATION_PREFIX = "([^"]+)";', java.read_text(encoding="utf-8"))
    assert prefix is not None and prefix.group(1) == "Notification. "
    reads = re.findall(r'readsNotificationAloud\(d, prefs\.notif, copilotMode\)\) speak\("([^"]*)" \+', HTML)
    assert reads == [prefix.group(1)]


def test_hint_uses_tu_and_names_only_the_two_sliders() -> None:
    entry = _entry()
    assert not re.search(r"\b(vous|votre|vos|gardez|montez)\b", entry, re.I)
    assert re.findall(r"curseurs? (\w+)", entry) == ["Appels", "Sonnerie"]
    # Aucun nom de curseur d'une autre version d'Android ou d'une autre marque.
    assert not re.search(r"Média|Medias|Sonnerie et notifications|Volume d'appel|Accessibilité|Système", entry)


# ---------------------------------------------------------------- où la ligne s'affiche
def test_voice_view_holds_the_mount_without_a_new_id() -> None:
    view = _between('data-view="voix"', 'data-view="eveil"')
    assert view.count('data-fields="voice"') == 1 and HTML.count('data-fields="voice"') == 2   # la vue, puis renderSettings
    assert "fields-voice" not in HTML
    for kept in ('id="opt-voice"', 'id="opt-notif"', 'id="follow-up-mode"', 'id="voice-engine"', 'id="voice-name"',
                 'id="voice-rate"', 'id="voice-preview"', 'id="opt-precision"', 'id="dictation-state"'):
        assert kept in view, kept


def test_render_settings_fills_the_mount_and_never_hides_the_voice_group() -> None:
    render = _between("function renderSettings()", "\n  }\n")
    assert "voice: document.querySelector('[data-fields=\"voice\"]')" in render
    # Sans le réglage (navigateur, app plus ancienne), les interrupteurs de la vue Voix restent visibles.
    assert 'if (name !== "copilot" && name !== "voice") group.hidden' in render
    assert "if (extra) box.appendChild(el(\"div\", \"hint\", extra));" in render


# ---------------------------------------------------------------- lecture du pont
def test_levels_are_read_through_the_guarded_bridge_call() -> None:
    assert 'extra: () => withName(voiceLevelsText(nativeJson("getVoiceVolumes", null)))' in _entry()
    assert len(re.findall(r"getVoiceVolumes\(", HTML.replace("ClovisNative.getVoiceVolumes()", ""))) == 0
    assert HTML.count('"getVoiceVolumes"') == 1
    # À l'ouverture des Réglages : loadSettings() redessine les champs, donc relit les niveaux.
    opening = _between('$("open-settings").onclick', "};")
    assert "loadSettings();" in opening
    load = _between("  async function loadSettings() {\n    try {\n      const data = await api(\"/api/settings\");", "\n  }\n")
    assert "renderSettings();" in load


def test_pure_block_touches_no_dom_and_no_bridge() -> None:
    code = _between("// voice-pure:begin", "// voice-pure:end")
    assert not re.search(r"document|window|native|\$\(|innerHTML", code)
    assert not re.search(r"setStreamVolume|adjustVolume", HTML)   # la page ne monte jamais un volume


# ---------------------------------------------------------------- comportement de la fonction pure (node)
def _node(script: str):
    if NODE is None:
        pytest.skip("node absent")
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True, timeout=30, check=True)
    return json.loads(out.stdout.decode("utf-8"))


def _text(info) -> str:
    code = _between("// voice-pure:begin", "// voice-pure:end")
    return _node("%s\nprocess.stdout.write(JSON.stringify(voiceLevelsText(%s)));" % (code, json.dumps(info)))


def test_contract_sample_gives_levels_fallback_and_warning() -> None:
    assert _text(SAMPLE) == ("Sonnerie : 5 sur 7. Multimédia : 1 sur 25. "
                             "En vibreur maintenant : Clovis parle sur le multimédia (1 sur 25)." + FAINT)


def test_no_fallback_shows_the_levels_only() -> None:
    info = _info(final="ring", reason="choix", levels={"ring": {"now": 7, "max": 7}, "media": {"now": 10, "max": 25}})
    assert _text(info) == "Sonnerie : 7 sur 7. Multimédia : 10 sur 25."


@pytest.mark.parametrize("choice, name", [("ring", "Sonnerie"), ("notification", "Notifications"), ("alarm", "Alarmes")])
def test_levels_name_the_chosen_volume_then_media(choice: str, name: str) -> None:
    info = _info(choice=choice, final=choice, reason="choix",
                 levels={choice: {"now": 3, "max": 7}, "media": {"now": 12, "max": 25}})
    assert _text(info) == "%s : 3 sur 7. Multimédia : 12 sur 25." % name


def test_media_choice_shows_one_level_and_no_fallback() -> None:
    info = _info(choice="media", final="media", reason="media", levels={"media": {"now": 12, "max": 25}})
    assert _text(info) == "Multimédia : 12 sur 25."


@pytest.mark.parametrize("reason, start", [
    ("silencieux", "En silencieux maintenant"),
    ("vibreur", "En vibreur maintenant"),
    ("npd", "Ne pas déranger activé maintenant"),
    ("npd_alarme", "Ne pas déranger activé maintenant"),
    ("appel", "Appel en cours ou entrant maintenant"),
    ("casque", "Casque ou appareil Bluetooth relié maintenant"),
    ("zero", "Ce volume est à zéro ou coupé maintenant"),
])
def test_each_fallback_reason_has_its_sentence(reason: str, start: str) -> None:
    info = _info(reason=reason, levels={"media": {"now": 9, "max": 25}})
    assert _text(info) == "Sonnerie : 5 sur 7. Multimédia : 9 sur 25. %s : Clovis parle sur le multimédia (9 sur 25)." % start


@pytest.mark.parametrize("now, faint", [(0, True), (1, True), (2, False), (7, False)])
def test_warning_only_when_the_final_volume_is_zero_or_one(now: int, faint: bool) -> None:
    info = _info(choice="alarm", final="alarm", reason="choix",
                 levels={"alarm": {"now": now, "max": 7}, "media": {"now": 0, "max": 25}})
    assert _text(info) == "Alarmes : %d sur 7. Multimédia : 0 sur 25." % now + (FAINT if faint else "")


def test_warning_follows_the_final_volume_not_the_chosen_one() -> None:
    low_choice = _info(reason="casque", levels={"ring": {"now": 1, "max": 7}, "media": {"now": 14, "max": 25}})
    assert not _text(low_choice).endswith(FAINT)
    low_final = _info(reason="casque", levels={"ring": {"now": 7, "max": 7}, "media": {"now": 1, "max": 25}})
    assert _text(low_final).endswith(FAINT)


@pytest.mark.parametrize("info", [
    None, "", "ring", 7, [], {},
    {"choice": "ring"},
    _info(choice="call"), _info(final="call"), _info(reason="inconnue"), _info(reason=None),
    _info(choice="constructor", final="constructor"),
    _info(levels={"ring": {"now": 5.5, "max": 7}}),
    _info(levels={"ring": {"now": "5", "max": 7}}),
    _info(levels={"ring": {"now": 8, "max": 7}}),
    _info(levels={"ring": {"now": -1, "max": 7}}),
    _info(levels={"media": {"now": 1, "max": 0}}),
    _info(levels={"media": None}),
    {"choice": "ring", "final": "ring", "reason": "choix"},
    {"choice": "ring", "final": "ring", "reason": "choix", "levels": "x"},
    _info(reason="choix"),                               # repli annoncé sans raison de repli
    _info(reason="media"),
    _info(choice="alarm", final="ring", reason="npd"),   # repli ailleurs que sur le multimédia : hors contrat
])
def test_unreadable_or_off_contract_json_gives_no_line(info) -> None:
    assert _text(info) == ""


@pytest.mark.parametrize("reason", REASONS)
def test_media_choice_never_shows_a_fallback_whatever_the_reason(reason: str) -> None:
    # Choix multimédia pendant un appel ou avec un casque : l'app peut donner la raison, il n'y a pas de repli à dire.
    info = _info(choice="media", final="media", reason=reason, levels={"media": {"now": 12, "max": 25}})
    assert _text(info) == "Multimédia : 12 sur 25."


def test_levels_of_volumes_not_shown_may_be_missing() -> None:
    info = {"choice": "ring", "final": "ring", "reason": "choix",
            "levels": {"ring": {"now": 5, "max": 7}, "media": {"now": 6, "max": 25}}}
    assert _text(info) == "Sonnerie : 5 sur 7. Multimédia : 6 sur 25."


# ---------------------------------------------------------------- méthode du pont absente : pas de ligne, pas d'erreur
def _through_bridge(native: str) -> str:
    """Rejoue l'appel de la ligne FIELDS avec les vraies nativeCall / nativeJson de la page et un pont donné."""
    call = _between("  function nativeCall(name, ...args) {", "\n  }\n") + "\n  }\n"
    read = _between("  function nativeJson(name, fallback) {", "\n  }\n") + "\n  }\n"
    code = _between("// voice-pure:begin", "// voice-pure:end")
    script = ("const native = %s;\nconst withName = (text, name) => String(text).replace(/\\bClovis\\b/g, name || 'Alba');\n"
              "%s%s%s\nprocess.stdout.write(JSON.stringify(withName(voiceLevelsText(nativeJson(\"getVoiceVolumes\", null)))));"
              % (native, call, read, code))
    return _node(script)


@pytest.mark.parametrize("native", [
    "null",                                                         # navigateur : pas de pont
    "{ getAppSettings: () => '{}' }",                               # app plus ancienne : méthode absente
    "{ getVoiceVolumes: () => '' }",
    "{ getVoiceVolumes: () => 'pas du JSON' }",
    "{ getVoiceVolumes: () => { throw new Error('pont'); } }",
    "{ getVoiceVolumes: () => 'null' }",
    "{ getVoiceVolumes: () => '[1, 2]' }",
])
def test_missing_method_or_bad_json_shows_nothing(native: str) -> None:
    assert _through_bridge(native) == ""


def test_bridge_answer_is_shown_with_the_chosen_assistant_name() -> None:
    native = "{ getVoiceVolumes: () => %s }" % json.dumps(json.dumps(SAMPLE))
    assert _through_bridge(native) == ("Sonnerie : 5 sur 7. Multimédia : 1 sur 25. "
                                       "En vibreur maintenant : Alba parle sur le multimédia (1 sur 25)."
                                       " Alba sera à peine audible : monte ce volume.")
