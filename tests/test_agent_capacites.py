"""1.71 (L3, L2-e) : le bloc « ce que tu sais faire » de `clovis/agent_capacites.py`. Aucun réseau, aucun fichier d'écriture.

Ce qui est prouvé : principe exact, ligne d'écoute (3 variantes, aucune en moteur termux, jamais un mot sur l'appel), ligne
des absents calculée sur les outils réellement offerts, accord à trois (FAMILIES, intro.IDS, outils connus), plafonds de
taille, phrase vocale acceptée par la grammaire de l'app (source Java lu), endroits cités présents dans la page."""
import logging
import re
import types
from pathlib import Path

import pytest

from clovis import agent as agent_module
from clovis import agent_capacites as cap
from clovis import intro, phone, policy
from tests import prompt_size as ps
from tests.test_prompt_size import KNOWN_TOOLS

ROOT = Path(__file__).resolve().parent.parent
LISTEN_JAVA = ROOT / "android/src/app/clovis/pocket/ListenPhrase.java"
PAGE = ROOT / "clovis/ui/src/page.html"
FIELDS = ROOT / "clovis/ui/src/js/reglages-champs.js"

PRINCIPLE = ("Tes capacités : tes outils de ce tour et les fonctions listées ci-dessous. Si un outil couvre la demande, "
             "agis. Si une fonction est listée ici sans outil, donne à l'utilisateur l'endroit indiqué, tel quel. Si elle "
             "n'est ni dans tes outils ni ci-dessous, dis que tu ne sais pas le faire, sans inventer d'endroit. Les cartes "
             "d'accord et les refus des outils restent.")
LISTEN_VOICE = ("Écoute muette d'une pièce (réunion, conversation). Tu sais le faire : réponds oui, puis dis comment la "
                "lancer : dire « Hey Jarvis, écoute la réunion », ou toucher + puis « Écouter la conversation ».")   # 1.87
LISTEN_BUTTON = ("Écoute muette d'une pièce (réunion, conversation). Tu sais le faire : réponds oui, puis dis comment la "
                 "lancer : toucher + puis « Écouter la conversation ».")   # 1.87 : 155 car. (156 avant)
LISTEN_OFF = ("Écoute muette d'une pièce (réunion, conversation), avec résumé : tu sais le faire, réponds oui. Elle "
              "est éteinte : l'utilisateur l'allume (pas toi) dans Réglages → Écoute → « Écouter en silence ».")   # 1.87
LISTEN_KEPT = ("Ce qu'une écoute a gardé (résumé, notes, listes) se relit quand l'utilisateur le demande, par exemple "
               "« relis le résumé de la réunion ».")   # 1.72 (D2-d) : 136 car.
ABSENT_ALL = ("Pas offert ce tour : Google, le Drive, le topo du matin. À relier ou allumer dans Réglages → Connexions.")
SEP = "\n\n"


class Desk:
    """Bureau du topo simulé : seul `inactive_reason` compte."""

    def __init__(self, active):
        self.active = active

    def inactive_reason(self):
        return "" if self.active else "off"


def make(config=None, google=None, topo=None):
    config = {"copilot": "off", **(config or {})}
    agent = agent_module.Agent(lambda: config, lambda kind, data: None)
    if google is not None:
        agent._google = types.SimpleNamespace(available=True, connected=lambda: True,
                                              has_scope=lambda scope: scope in google)
    if topo is not None:
        agent._topo = Desk(topo)
    return agent


@pytest.fixture(autouse=True)
def app_backend(monkeypatch):
    monkeypatch.setattr(phone, "_backend", policy.PHONE_APP)


# ---------------------------------------------------------------- principe et plafonds
def test_the_principle_is_the_exact_text_and_stays_within_its_size():
    assert cap.PRINCIPLE == PRINCIPLE and len(PRINCIPLE) == 364
    assert "sans inventer d'endroit" in cap.PRINCIPLE
    assert "sans carte" not in cap.PRINCIPLE and "sans confirmation" not in cap.PRINCIPLE


def test_the_three_listen_lines_are_the_exact_texts_with_their_sizes():
    assert (cap.LISTEN_VOICE, cap.LISTEN_BUTTON, cap.LISTEN_OFF) == (LISTEN_VOICE, LISTEN_BUTTON, LISTEN_OFF)
    assert (len(LISTEN_VOICE), len(LISTEN_BUTTON), len(LISTEN_OFF)) == (198, 155, 196)


def test_the_stable_block_is_present_at_every_call_and_stays_under_its_ceiling():
    assert cap.STABLE_MAX == 710 and cap.ABSENT_MAX == 110   # 1.72 : 570 -> 710
    for config in ({}, {"mute_listen": "on"}, {"mute_listen": "on", "mute_listen_start": "bouton"}, {"mute_listen": "off"}):
        agent = make(config)
        for _ in range(3):   # à chaque appel, sans état gardé
            block = cap.capacites(agent)
            assert block.startswith(SEP + PRINCIPLE) and len(block) <= cap.STABLE_MAX
    assert len(SEP + PRINCIPLE + SEP + LISTEN_VOICE + " " + LISTEN_KEPT) == 703   # pire cas du cahier (1.72)


def test_the_absent_line_is_the_exact_text_and_stays_under_its_ceiling():
    assert cap.ABSENT_START == "Pas offert ce tour : "
    line = cap.absentes(make(), [])
    assert line == SEP + ABSENT_ALL and len(line) == 106 <= cap.ABSENT_MAX


# ---------------------------------------------------------------- accord à trois
def test_families_agree_with_the_intro_ids_and_the_known_tools():
    assert set(cap.FAMILIES.values()) <= set(intro.IDS) | {None}
    assert set(cap.FAMILIES) <= KNOWN_TOOLS
    assert cap.FAMILIES == {"calendar": "google", "tasks": "google", "drive": "drive", "topo": "topo"}


def test_the_spoken_names_are_the_intro_subjects():
    for identifier in ("google", "drive", "topo"):
        assert cap.spoken(identifier) == intro.SUBJECTS[identifier]
    assert [cap.spoken(i) for i in ("google", "drive", "topo")] == ["Google", "le Drive", "le topo du matin"]


# ---------------------------------------------------------------- les absents
def agent_names(agent):
    return [tool["function"]["name"] for tool in agent._tools()]


def test_google_not_linked_is_cited_and_linked_with_scopes_is_not():
    assert "Google" in cap.absentes(make(), make()._tools())
    linked = make(google=("calendar", "tasks"))
    assert "Google" not in cap.absentes(linked, linked._tools())
    partial = make(google=("calendar",))   # 1.71 C6 : la portée des tâches manque, mais l'agenda marche : Google n'est pas cité
    assert "calendar" in agent_names(partial) and "tasks" not in agent_names(partial)
    assert "Google" not in cap.absentes(partial, partial._tools())


def test_a_family_is_cited_only_when_none_of_its_tools_is_offered():
    def tool(name):
        return {"function": {"name": name}}
    assert cap.absent_families([tool("calendar")]) == ["drive", "topo"]
    assert cap.absent_families([tool("tasks"), tool("drive"), tool("topo")]) == []
    assert cap.absent_families([]) == ["google", "drive", "topo"]


def test_drive_off_is_cited_and_on_is_not():
    off = make({"drive_mode": "off"}, google=("calendar", "tasks", "drive"))
    assert "le Drive" in cap.absentes(off, off._tools())
    on = make({"drive_mode": "on"}, google=("calendar", "tasks", "drive"))
    assert "drive" in agent_names(on) and "le Drive" not in cap.absentes(on, on._tools())


def test_topo_inactive_is_cited_and_active_is_not():
    off = make(topo=False)
    assert "le topo du matin" in cap.absentes(off, off._tools())
    on = make(topo=True)
    assert "topo" in agent_names(on) and "le topo du matin" not in cap.absentes(on, on._tools())


def test_nothing_is_said_when_everything_is_offered():
    agent = make({"drive_mode": "on"}, google=("calendar", "tasks", "drive"), topo=True)
    assert cap.absentes(agent, agent._tools()) == ""
    assert cap.absent_count(agent, agent._tools()) == 0


def test_routines_and_music_are_never_cited_and_the_line_has_no_other_family():
    agent = make()   # sans le mot « routine » : l'outil n'est pas offert, et il ne doit pas être cité pour autant
    line = cap.absentes(agent, agent._tools())
    for word in ("routine", "musique", "media"):
        assert word not in line.lower()
    assert line.count(",") == 2   # Google, le Drive, le topo du matin : trois noms, deux virgules


def test_the_absent_line_follows_the_tools_it_is_given():
    agent = make()
    only_drive = [{"function": {"name": "calendar"}}, {"function": {"name": "tasks"}}, {"function": {"name": "topo"}}]
    assert cap.absentes(agent, only_drive) == SEP + "Pas offert ce tour : le Drive. À relier ou allumer dans Réglages → Connexions."


# ---------------------------------------------------------------- la ligne d'écoute
@pytest.mark.parametrize("config, line, state", [
    ({"mute_listen": "on"}, LISTEN_VOICE, "allumee"),
    ({"mute_listen": "on", "mute_listen_start": "bouton_voix"}, LISTEN_VOICE, "allumee"),
    ({"mute_listen": "on", "mute_listen_start": "bouton"}, LISTEN_BUTTON, "bouton"),
    ({"mute_listen": "off"}, LISTEN_OFF, "eteinte"),
    ({}, LISTEN_OFF, "eteinte"),   # éteint par défaut
])
def test_the_listen_line_has_three_variants_chosen_by_the_settings(config, line, state):
    agent = make(config)
    kept = " " + LISTEN_KEPT if state in KEPT_STATES else ""   # 1.72 (D2-d)
    assert cap.capacites(agent) == SEP + PRINCIPLE + SEP + line + kept
    assert cap.listen_state(agent) == state


KEPT_STATES = ("allumee", "bouton")


def test_the_kept_line_is_the_exact_text_and_says_how_to_ask():
    assert cap.LISTEN_KEPT == LISTEN_KEPT and len(LISTEN_KEPT) == 136
    assert "appel" not in LISTEN_KEPT.lower() and "outil" not in LISTEN_KEPT.lower() and "listen_kept" not in LISTEN_KEPT


@pytest.mark.parametrize("config, state", [
    ({"mute_listen": "on"}, "allumee"), ({"mute_listen": "on", "mute_listen_start": "bouton"}, "bouton"),
    ({"mute_listen": "off"}, "eteinte"), ({}, "eteinte")])
def test_the_kept_line_follows_the_listen_state_and_comes_after_the_listen_line(config, state):
    agent = make(config)
    block = cap.capacites(agent)
    assert (LISTEN_KEPT in block) is (state in KEPT_STATES)
    if state in KEPT_STATES:
        assert block.endswith(cap.listen_line(agent) + " " + LISTEN_KEPT) and len(block) <= cap.STABLE_MAX
    else:
        assert block.endswith(cap.listen_line(agent))


def test_the_kept_line_is_absent_without_the_app(monkeypatch):
    monkeypatch.setattr(phone, "_backend", policy.PHONE_TERMUX)
    for config in ({}, {"mute_listen": "on"}, {"mute_listen": "on", "mute_listen_start": "bouton"}):
        assert LISTEN_KEPT not in cap.capacites(make(config))


def test_the_voice_variant_is_the_default_when_the_listen_is_on():
    assert policy.setting({}, "mute_listen_start") == "bouton_voix"


def test_no_listen_line_with_the_termux_engine(monkeypatch):
    monkeypatch.setattr(phone, "_backend", policy.PHONE_TERMUX)
    for config in ({}, {"mute_listen": "on"}, {"mute_listen": "on", "mute_listen_start": "bouton"}):
        agent = make(config)
        assert cap.capacites(agent) == SEP + PRINCIPLE and cap.listen_state(agent) == "sans_app"


def test_no_word_about_the_call_listening():
    for text in (PRINCIPLE, LISTEN_VOICE, LISTEN_BUTTON, LISTEN_OFF, LISTEN_KEPT, ABSENT_ALL):
        assert "appel" not in text.lower()
    assert "appel" not in cap.capacites(make({"mute_listen": "on"})).lower()


@pytest.mark.parametrize("config, mode", [
    ({"mute_listen": "on"}, "allumee"),
    ({"mute_listen": "on", "mute_listen_start": "bouton_voix"}, "allumee"),
    ({"mute_listen": "on", "mute_listen_start": "bouton"}, "bouton"),
    ({"mute_listen": "on", "mute_listen_start": "n'importe quoi"}, "allumee"),
    ({"mute_listen": "off"}, "eteinte"),
    ({}, "eteinte"),
    ({"mute_listen": "peut-etre", "mute_listen_start": "bouton"}, "eteinte"),
    ({"mute_listen": True}, "eteinte"),
    ({"mute_listen": None}, "eteinte"),
    (None, "eteinte"),
    ("texte", "eteinte"),
])
def test_listen_mode_is_a_pure_rule_in_intro(config, mode):
    # 1.71 : la lecture des réglages d'écoute vit dans `intro` (le garde-fou de test_listen exclut `agent*.py`)
    assert intro.listen_mode(config) == mode


def test_no_agent_module_names_the_listen_setting():
    for path in (ROOT / "clovis").glob("agent*.py"):
        assert "mute_" + "listen" not in path.read_text(encoding="utf-8", errors="replace"), path.name


def test_the_module_does_not_import_the_listen_module():
    source = (ROOT / "clovis/agent_capacites.py").read_text(encoding="utf-8")
    assert not re.search(r"^\s*(from\s+\.+\s*import[^\n]*\blisten\b|from\s+\.listen\b|import\s+clovis\.listen)", source, re.M)


# ---------------------------------------------------------------- la phrase vocale est acceptée par la grammaire de l'app
def _java_set(source, name):
    body = re.search(r"Set<String> %s\s*=\s*set\((.*?)\);" % name, source, re.S).group(1)
    return set(re.findall(r'"([^"]*)"', body))


def grammar_accepts(text):
    """Port de `ListenPhrase.isStart` : le vocabulaire est LU dans le source Java (une seule source)."""
    source = LISTEN_JAVA.read_text(encoding="utf-8")
    verbs, links, listen, objects, polite, refused, starters = (
        _java_set(source, n) for n in ("VERBS", "LINKS", "LISTEN", "OBJECTS", "POLITE", "REFUSED", "STARTERS"))
    limit = int(re.search(r"MAX_START_WORDS\s*=\s*(\d+)", source).group(1))
    phrase = " ".join(policy.normalize_words(text))
    for call in ("hey jarvis ", "clovis "):
        if phrase.startswith(call):
            phrase = phrase[len(call):]
            break
    words = phrase.split()
    if not words or len(words) > limit:
        return False
    heard = found = ordered = starter = False
    previous = ""
    for word in words:
        quiet = word == "silence" and previous == "en"   # 1.71 : « silence » n'est une qualité que juste après « en »
        if not quiet and (word in refused or not (word in verbs or word in links or word in objects or word in polite)):
            return False
        previous = word
        found |= quiet
        heard |= word in listen
        found |= word in objects
        ordered |= starter and word == "ecoute"
        starter |= word in starters
    return (heard and found) or ordered


def test_the_quoted_voice_phrase_is_accepted_by_the_start_grammar():
    quoted = re.search(r"« (Hey Jarvis, [^»]+?) »", LISTEN_VOICE).group(1)
    assert quoted == "Hey Jarvis, écoute la réunion" and grammar_accepts(quoted)
    assert not grammar_accepts("écoute l'appel") and not grammar_accepts("écoute-moi")   # le port refuse bien
    assert not grammar_accepts("Hey Jarvis, écoute, silence") and not grammar_accepts("écoute silence s'il te plaît")   # C4
    assert grammar_accepts("écoute en silence") and grammar_accepts("écoute la réunion en silence")   # 1.36, rendue en 1.71
    assert not grammar_accepts("écoute, silence") and not grammar_accepts("écoute silence en silence")


# ---------------------------------------------------------------- les endroits cités existent dans la page
def test_the_places_named_exist_in_the_page():
    page, fields = PAGE.read_text(encoding="utf-8"), FIELDS.read_text(encoding="utf-8")
    assert "Écouter la conversation" in page and "Connexions" in page and "Écouter en silence" in fields
    assert "Réglages → Écoute → « Écouter en silence »" in LISTEN_OFF and "Réglages → Connexions" in ABSENT_ALL


def test_the_attach_button_icon_is_a_plus():
    page = PAGE.read_text(encoding="utf-8")
    button = re.search(r'<button class="tool" id="attach".*?</button>', page, re.S).group(0)
    assert '<path d="M12 5v14"/>' in button and '<path d="M5 12h14"/>' in button and button.count("<path") == 2


# ---------------------------------------------------------------- dans le prompt envoyé, et le journal
def test_the_sections_reach_the_model_in_the_right_order_and_the_journal_has_numbers_only(caplog):
    with caplog.at_level(logging.INFO, logger="clovis.agent"):
        run = ps.run_case(ps.Case("essai", requests=("lis l'écran",), replies=(
            ps.tool_call("read_screen"), {"role": "assistant", "content": "Je vois des notes."})))
    assert len(run.calls) == 2
    for call in run.calls:
        assert call.sizes()["capacites"] > 0 and call.sizes()["capacites_absentes"] > 0 and call.sizes()["inconnu"] == 0
        assert call.offset_of("topo") < 0 or call.offset_of("topo") < call.offset_of("capacites")
        assert call.offset_of("capacites") < call.offset_of("capacites_absentes") < call.offset_of("memoire")
    lines = [r.getMessage() for r in caplog.records if r.getMessage().startswith("capacités")]
    assert len(lines) == 1   # une fois par tour, pas par appel
    assert re.fullmatch(r"capacités : \d+ \+ \d+ car\., 3 famille\(s\) absente\(s\), écoute (allumee|bouton|eteinte|sans_app)",
                        lines[0]), lines[0]
    assert "notes" not in lines[0] and "écran" not in lines[0]
