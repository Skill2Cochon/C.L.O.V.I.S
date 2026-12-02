"""Accueil v2 (1.61) : page « Ce que je sais faire » (cahier 5) et table « ancien écran -> nouvel endroit » (aucune fonction ne disparaît)."""
import re
from pathlib import Path

import pytest

from jarvis import access, intro, policy

HTML = (Path(__file__).parent.parent / "jarvis" / "ui" / "index.html").read_text(encoding="utf-8")
START = HTML.index("// --- page « Ce que je sais faire »")
CAP = HTML[START:HTML.index("renderWelcome();\n  renderWakeTexts();", START)]
OB = HTML[HTML.index("window.jarvisOnboarding = (() => {"):]
IDS = set(re.findall(r'\bid="([^"]+)"', HTML))

ROWS = ["notifications", "accessibility", "restricted", "contacts", "hear", "assistant_role", "battery", "voiceprint", "parle", "speaker_check", "voice",
        "appearance", "dictation", "google", "drive", "topo", "routines", "mute_listen", "style", "confirm", "notes", "media",
        "notif_levels", "pc"]


@pytest.mark.unit
def test_twenty_four_rows_in_the_order_of_the_table_with_their_labels():
    rows = re.findall(r'\["([a-z_]+)", "([^"]+)"\]', CAP[CAP.index("const CAP_ROWS"):CAP.index("const CAP_ACCESS")])
    assert [r[0] for r in rows] == ROWS
    # 21 ids du serveur, contacts et appels sur une ligne, plus « Mon PC », plus les deux lignes d'accès de la 1.67 (hear, restricted)
    assert set(ROWS) == (set(intro.IDS) - {"calls_sms"}) | {"pc", "hear", "restricted"}
    for label in ("Lire et répondre à tes messages", "Agir à l'écran", "Paramètres restreints d'Android", "Contacts, appels et SMS", "M'entendre",
                  "M'ouvrir par un appui long",
                  "Rester allumé la nuit", "Apprendre ta voix", "Dire « parle » tout seul", "Vérifier que c'est ta voix",
                  "Ma voix", "Mon apparence", "Dictée haute précision", "Google : courrier, agenda, tâches", "Ton Drive",
                  "Topo du matin", "Routines", "Écoute muette", "Écrire comme toi", "Cartes d'accord", "Notes, listes, rappels",
                  "Musique", "Notifications des applis", "Mon PC"):
        assert f'"{label}"' in CAP, label


@pytest.mark.unit
def test_entry_is_first_of_the_settings_list_with_no_badge_or_counter():
    assert HTML.index('data-cat="savoir"') < HTML.index('data-cat="apparence"')
    assert 'Tout ce que je peux faire pour toi. Rien ici n\'est obligatoire.' in HTML
    for badge in ("cap-badge", "À faire (", "N à faire"):
        assert badge not in HTML
    assert 'setSummary("savoir"' not in HTML                      # aucun compteur dans la liste des Réglages
    assert 'if (name === "savoir") renderCapabilities();' in HTML


@pytest.mark.unit
def test_states_are_recomputed_on_every_opening_and_have_three_labels():
    assert 'const CAP_STATES = { todo: "À faire", ready: "Prêt", off: "Éteint", dev: "En développement", blocked: "Bloquée" }' in CAP
    assert "async function capStates" in CAP and "getVoiceprint" in CAP and "getPresencePrint" in CAP and "getSpeakerPrint" in CAP
    assert "/api/settings" in CAP and "/api/google/status" in CAP and "/api/intro?moment=poll" in CAP
    assert 'sp.model !== "present"' in CAP and 'return null;   // ligne cachée sans modèle' in CAP
    assert 'id === "pc" ? "dev"' in CAP and 'ledger[id] === "never"' in CAP


@pytest.mark.unit
def test_rallumer_and_never_ask_for_access_lines():
    assert '"Rallumer"' in CAP and 'introDecide(row.id, "reopen")' in CAP
    assert '"Ne plus proposer"' in CAP and 'introDecide(row.id === "contacts" ? "contacts" : row.id, "never")' in CAP
    assert set(intro.ACCESS_IDS) >= {"notifications", "accessibility", "contacts"}


@pytest.mark.unit
def test_dictation_download_and_its_wifi_rule_are_reachable_from_the_page():
    # 1.67 : l'interrupteur Wi-Fi (réglage sans lecteur) quitte la page ; le réglage du serveur reste déclaré
    assert "cap-wifi" not in HTML and "stt_download_wifi_only" in policy.SETTINGS
    assert 'nativeCall("startSttDownload")' in HTML and 'nativeJson("sttDownloadState", null)' in CAP


# ---------- table « ancien écran -> nouvel endroit » : chaque ancien écran a un nouvel endroit qui existe ----------
# (écran de l'ancien accueil de 13 écrans) -> [(nouvel endroit, preuve dans la page)]
OLD_TO_NEW = {
    "Bienvenue": [("A1 Bonjour", 't("ob_a1_hello"', OB)],
    "Langue": [("écran de langue de l'accueil et Réglages ; ui_lang vaut auto par défaut (langue du système)", "ui_lang", None)],
    "Nom de l'assistant": [("A1 « Changer de nom » ; Réglages Mot d'éveil", "Changer de nom", OB), ("Réglages Mot d'éveil", 'data-view="eveil"', HTML)],
    "Micro": [("A3 Vous entendre", '"Micro"', OB)],
    "Apprentissage de la voix": [("Essai « Apprendre ma voix »", "Apprendre ma voix", OB), ("Réglages Mot d'éveil", 'id="vp-learn"', HTML),
                                 ("carte voiceprint", "voiceprint: { title:", HTML), ("ligne « Apprendre ta voix »", '"Apprendre ta voix"', CAP)],
    "Fournisseur": [("A2 Mon cerveau", "Pour réfléchir, j'ai besoin d'un service.", OB), ("Réglages Connexions", 'id="llm-provider"', HTML)],
    "Voix": [("Réglages Voix", 'id="voice-engine"', HTML), ("Réglages Voix (voix)", 'id="voice-name"', HTML), ("Réglages Voix (vitesse)", 'id="voice-rate"', HTML),
             ("ligne « Ma voix »", '"Ma voix"', CAP), ("lien « Changer ma voix »", "Changer ma voix", HTML)],
    "Apparence": [("Réglages Apparence", 'data-view="apparence"', HTML), ("carte appearance", 'appearance: { title:', HTML), ("ligne « Mon apparence »", '"Mon apparence"', CAP)],
    "Mode d'écoute": [("A3 Vous entendre", "Mode d'écoute", OB), ("Réglages Mot d'éveil", 'key: "listen_mode"', HTML)],
    "Autorisations": [("A3 (micro, notifications)", "post_notifications", OB), ("Ce que je sais faire : ligne « M'entendre »", "[\"hear\", \"M'entendre\"]", CAP),
                      ("cartes d'accès et lignes", 'accessibility: ["Ouvrir la page"', CAP), ("Connexions : 12 accès", "catalog", OB)],
    "Dictée haute précision": [("Réglages Mot d'éveil", 'id="opt-precision"', HTML), ("carte dictation", 'dictation: { title:', HTML),
                               ("ligne « Dictée haute précision »", '"Dictée haute précision"', CAP)],
    "Jarvis PC": [("ligne « Mon PC », En développement", '"Mon PC"', CAP)],
    "Récapitulatif": [("« Tout est déjà prêt » et le fil", "Tout est déjà prêt.", OB)],
}


@pytest.mark.unit
def test_every_old_screen_has_a_new_place_and_the_place_exists():
    assert len(OLD_TO_NEW) == 13
    for old, places in OLD_TO_NEW.items():
        assert places, old
        for place, needle, where in places:
            if where is None:
                assert policy.SETTINGS[needle].default == "auto", old
            else:
                assert needle in where, (old, place, needle)


@pytest.mark.unit
def test_every_permission_of_the_old_screen_stays_reachable():
    page = OB[OB.index("const PERMS = ["):OB.index("];", OB.index("const PERMS = ["))]
    assert re.findall(r'\{ id: "(\w+)"', page) == list(access.ACCESS_IDS)
    # Réglages > Connexions : panneau des autorisations (chaque accès a son bouton) ; cartes d'accès du serveur au premier besoin.
    # 1.67 : « Ce que je sais faire » est le seul endroit des autorisations : les 12 accès de PERMS y sont tous représentés
    assert 'id="phone-access-list"' not in HTML and 'id="access-box"' not in HTML and "catalog.perms" in HTML
    carried = re.findall(r'"(\w+)"', CAP[CAP.index("const CAP_ACCESS"):CAP.index("const CAP_MISSING_SHOWN")])
    assert set(access.ACCESS_IDS) <= set(carried)
    for need in ("contacts", "calls_sms", "accessibility", "notifications"):
        assert need in intro.IDS
