"""Accueil v2 (1.61) : cartes du second accueil dans le fil, carte de mise à jour, lien « Changer ma voix » (cahier 4 et 7)."""
import re
from pathlib import Path

import pytest

from clovis import intro

HTML = (Path(__file__).parent.parent / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
START = HTML.index("// --- second accueil (1.61")
INTRO = HTML[START:HTML.index("// --- page « Ce que je sais faire »", START)]

# Texte exact de la table 4.2 : (id, titre, texte, bouton principal). Les cartes d'accès 2, 3, 4 restent celles du serveur.
CARDS = [
    ("notifications", "Je peux vous annoncer vos messages.", "Ouvrir la page"),
    ("battery", "Android risque de me couper la nuit.", "Ouvrir la page"),
    ("assistant_role", "Je peux m'ouvrir par un appui long.", "Ouvrir la page"),
    ("voiceprint", "Je vous entendrai mieux si j'apprends votre voix.", "Commencer"),
    ("parle", "Vous pouvez dire « parle » tout seul.", "Apprendre « parle »"),
    ("speaker_check", "Téléphone verrouillé, je ne lis rien de privé sans reconnaître votre voix.", "Commencer"),
    ("appearance", "Vous pouvez changer mon allure.", "Choisir"),
    ("dictation", "Je peux mieux comprendre tout ce que vous me dites.", "Télécharger"),
    ("google", "Je ne vois pas encore votre courrier ni votre agenda.", "Relier Google"),
    ("drive", "Pour lire votre Drive, il faut un accord de plus.", "Autoriser le Drive"),
    ("topo", "Chaque matin, je peux vous lire votre topo.", "Compris"),
    ("routines", "Vous voulez que je le fasse à chaque fois ?", "Créer la routine"),
    ("mute_listen", "Je peux prendre des notes pendant une conversation ou un appel.", "Voir comment"),
    ("style", "J'ai écrit ce message comme vous.", "Garder"),
    ("confirm", "Je vous demande votre accord pour l'argent et les réglages du téléphone.", "Compris"),
    ("notes", "Je garde vos notes et vos listes sur ce téléphone.", "Compris"),
    ("media", "Pour la musique, j'utilise YouTube Music.", "Garder"),
    ("notif_levels", "Une appli que je ne connais pas m'envoie des notifications.", "Choisir"),
]
TEXTS = ["Quand un message privé arrive, je dis qui écrit.", "Laissez-moi tourner sans limite de batterie, pour que je vous entende toujours.",
         "Choisissez-moi comme assistant par défaut. Android me confie aussi les appels et les SMS.",
         "Rien n'est enregistré, seule l'empreinte reste ici.", "Apprenez-le-moi : 8 fois, une minute.",
         "Clair ou sombre, et cinq formes pour mon rond.", "Il faut télécharger 670 Mo, en Wi-Fi.",
         "Reliez votre compte Google. Je lis, je n'envoie rien sans vous.", "En lecture seule.",
         "Quand vous dites bonjour, je le lis. Je vous demande d'abord si vous êtes là.", "Je peux en faire une routine. Vous pourrez l'éteindre.",
         "Prévenez la personne. Rien n'est gardé sauf ce que vous acceptez.", "J'apprends de vos SMS envoyés, sur ce téléphone.",
         "Vous pouvez en vouloir plus ou moins.", "Je peux aussi vous rappeler une chose à l'heure dite.", "Vous pouvez choisir une autre appli.",
         "Par défaut, je ne vous les lis pas. Vous choisissez appli par appli."]


@pytest.mark.unit
def test_every_card_of_the_table_is_rendered_with_its_exact_text_and_button():
    keys = re.findall(r"^    ([a-z_]+): \{ title:", INTRO, re.M)
    assert set(keys) == set(intro.SUBJECTS) == {row[0] for row in CARDS}
    for item, title, button in CARDS:
        assert item in intro.IDS
        assert f'title: "{title}"' in INTRO and f'"{button}"' in INTRO, item
    for text in TEXTS:
        assert text in INTRO, text


@pytest.mark.unit
def test_second_buttons_and_the_routine_card_rules():
    for label in ("Ne pas le lire", "Ne plus imiter", "Changer", "Changer d'appli"):
        assert f'"{label}"' in INTRO
    assert 'reglage("topo_mode", "off")' in INTRO and 'reglage("style_mode", "off")' in INTRO
    # « Créer la routine » seulement si la bulle de la demande existe (mémoire de la page) ; sinon « Voir les routines ».
    assert 'introState.lastUser ? ["Créer la routine"' in INTRO and '"Voir les routines"' in INTRO
    assert 'send("Crée une routine : " + introState.lastUser)' in INTRO
    assert "localStorage" not in INTRO and "sessionStorage" not in INTRO
    assert 'introState.lastUser = String(d.text || "");' in HTML


@pytest.mark.unit
def test_later_and_never_on_every_card_except_notes_and_the_effects_are_single():
    assert "plain: true" in INTRO and INTRO.count("plain: true") == 1
    assert 'INTRO_LABEL = { later: "Plus tard", never: "Non merci" }' in INTRO
    assert '"/api/intro/decide", { id, choice }' in INTRO
    assert 'close(mainAct ? "" : "done")' in INTRO


@pytest.mark.unit
def test_the_page_filters_what_is_already_done_by_precise_fields_and_tells_the_server():
    done = INTRO[INTRO.index("function introDone"):INTRO.index("function introQuiet")]
    assert "v.enrolled === true" in done and "v.learned === true" in done and 'v.model !== "present"' in done
    assert 'getPresencePrint' in done and 'getSpeakerPrint' in done and "Parakeet" in done
    assert 'if (introDone(pending.id)) { introDecide(pending.id, "done"); return; }' in INTRO


@pytest.mark.unit
def test_card_waits_while_speaking_listening_confirming_calling_or_welcome_open_then_goes_to_held():
    quiet = INTRO[INTRO.index("function introQuiet"):INTRO.index("function showIntro")]
    assert 'ob-on' in quiet and "confirmId" in quiet and '"listening"' in quiet and '"speaking"' in quiet and "ls.call" in quiet
    assert "INTRO_WAIT_MS = 600000" in INTRO and "> INTRO_WAIT_MS) return;" in INTRO
    assert '"/api/intro/shown", { id: pending.id }' in INTRO and "answer.ok === true" in INTRO   # 409 / 429 : rien n'est montré


@pytest.mark.unit
def test_spoken_line_comes_from_the_server_only_when_the_turn_was_vocal():
    assert "if (pending.voice && pending.spoken && native && prefs.voice) nativeCall(\"speak\", pending.spoken);" in INTRO
    assert "Je vous ai mis une carte" not in HTML                      # la phrase vient du serveur (intro.spoken_line)
    assert intro.spoken_line("battery", "Monsieur") == "Je vous ai mis une carte à l'écran, Monsieur : la batterie."


@pytest.mark.unit
def test_event_intro_is_handled_and_the_open_moment_runs_after_the_welcome():
    assert 'case "intro": if (live) introEvent(); break;' in HTML
    assert 'refreshIntro("open")' in HTML and 'refreshIntro("poll")' in INTRO


@pytest.mark.unit
def test_update_card_text_and_button():
    update = INTRO[INTRO.index("function showUpdateCard"):INTRO.index("async function refreshIntro")]
    assert "Nouveau dans cette version" in update and '"Compris"' in update
    assert "lines.slice(0, 3)" in update and "autres changements" in update
    assert 'reglage("whatsnew_seen", String(whatsnew.release))' in update
    assert 'document.body.classList.contains("ob-on")' in update       # jamais pendant l'accueil
    assert "shown_today" not in update                                   # ne compte pas dans les deux cartes par jour


@pytest.mark.unit
def test_voice_link_is_a_link_not_a_card_and_asks_the_server_once():
    link = INTRO[INTRO.index("async function maybeVoiceLink"):]
    assert '"/api/intro/ask", { id: "voice" }' in link and '"Changer ma voix"' in link and 'document.visibilityState !== "visible"' in link
    assert "introState.voiceLink = true" in link and 'openSheetOn("voix")' in link
