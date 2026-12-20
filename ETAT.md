# État du projet Clovis

Synthèse technique de référence pour reprendre et faire évoluer **Clovis** (`app.clovis.pocket`, licence Apache-2.0). Ce document résume les choix d'architecture, les jalons livrés, les règles non négociables et les chantiers ouverts.

---

## 1. Principes directeurs

- **Ne pas recréer l'existant** : piloter les fonctions natives d'Android et les connecteurs OAuth plutôt que de réimplémenter des applications ou des moteurs déjà présents sur le téléphone.
- **Application 100 % autonome** : une seule APK installe l'application Android et son serveur Python embarqué (`:serveur`), sans dépendance obligatoire à Termux ni à un PC.
- **Toutes marques Android (Android 11+, arm64)** : ne rien supposer d'un constructeur précis ; détecter chaque capacité sur l'appareil avec un repli propre.
- **Version unique** : un seul numéro dans `clovis/VERSION` pour l'application, le serveur et la page web, documenté dans `CHANGELOG.md`.
- **Sécurité par le code** : les garde-fous ne reposent pas sur le prompt du modèle (liste de blocage banque/crypto/authentification, champs mot de passe jamais lus ni saisis, porte de provenance après lecture de contenus tiers, cartes d'accord affichant le texte intégral, aucune clé ni donnée privée journalisée).

---

## 2. Architecture et conventions

- **Serveur (`clovis/`)** : Python bibliothèque standard uniquement, écoute locale sur `127.0.0.1:8765`, dossier de données configurable via `CLOVIS_DATA_DIR`.
- **Page web (`clovis/ui/`)** : générée par `python tools/page/assembler.py` depuis `clovis/ui/src/` (ne jamais éditer `clovis/ui/index.html` à la main).
- **Application Android (`android/`)** : Java pur sans Gradle, compilée par `bash android/build.sh` (`aapt2` → `javac` → `d8` → `zipalign` → `apksigner`). La logique métier sans import Android est testée par des bancs dédiés dans `android/check/`.
- **Pont et accessibilité** : pont HTTP local signé sur `127.0.0.1:8766` et service d'accessibilité intégré.
- **Python embarqué** : distribution Python 3.14 Android packagée dans l'APK (`tools/python-embarque/`, chargée via JNA dans `ServerService`).
- **Voix locale** :
  - Spectre audio calculé en Java pur (`MelSpectrum`, sans dépendance `melspectrogram.onnx`).
  - Vérification du locuteur par `campplus-cmn.onnx` (normalisation de moyenne active).
  - Dictée locale Parakeet v3 / Vosk avec garde de langue par score de confiance et annuleur d'écho limité au temps de parole.
  - Mot d'éveil actuel encore « Hey Jarvis » (`hey_jarvis_v0.1.onnx`, hors dépôt, licence non commerciale).
- **Fins de ligne** : LF partout, sauf `clovis/agent.py`, `clovis/policy.py`, `tests/test_clovis.py` et `CHANGELOG.md` (CRLF).
- **Graphe de code (GitNexus)** : analyser l'impact (`impact`) avant toute modification de symbole, contrôler `detect-changes` avant commit et rafraîchir l'index après validation.

---

## 3. Jalons livrés (1.65 → 2.19)

- **1.65 – 1.67** : numéro de version unique ; ordre de silence immédiat et muet ; découpage de la page web en fragments (`clovis/ui/src/`).
- **1.68 – 1.74 & 1.78** : serveur indépendant de Termux, Python 3.14 embarqué dans l'APK, appairage autonome sans Termux, passation vérifiée des données.
- **1.71 – 1.72** : bloc de capacités généré dynamiquement ; démarrage vocal/clavier de l'écoute silencieuse de réunion ; relecture en lecture seule des notes/résumés gardés (`listen_kept`) ; non-chevauchement entre la voix de l'assistant et l'audio du topo matinal.
- **1.75 & 1.77** : calcul du spectre audio recodé en Java et retrait définitif de `melspectrogram.onnx`.
- **1.76** : porte de provenance anti-injection de prompt (`agent_provenance.py`), cartes d'accord montrant le texte complet, banc d'essai d'injection (`tools/banc-injection/`).
- **1.79 – 1.84** : topo matinal autonome (collecte locale/Google/Open-Meteo, synthèse audio Gemini MP3, archivage Drive) ; correction de la vérification vocale CAM++ (`campplus-cmn.onnx`) et de la séance d'apprentissage ; dictée multilingue corrigée (fin de mot d'éveil masquée, garde de langue Vosk par confiance, annuleur d'écho ciblé).
- **1.85** : première version publique Clovis (Apache-2.0, serveur intégré par défaut, rapport de problème intégré et relisible avant envoi, 7 bibliothèques inutiles retirées du Python embarqué, licences tierces embarquées dans l'APK, interface traduite en 10 langues, site public dans `site/`).
- **1.86** : outil météo en lecture seule `weather` (`clovis/agent_weather.py`, Open-Meteo, 1 à 3 jours, ville demandée ou fuseau horaire, sans carte d'accord, bloqué après lecture Drive).
- **1.87** : correctifs issus du banc `tools/banc-prompts/` — tâches et négations en anglais (`agent_tasks.py`), refus fixes ne marquant plus le tour « lu » (`agent_loop.FIXED_REFUSALS`), réponse dans la langue du message (`agent_prompt.py`), capacités d'écoute clarifiées (`agent_capacites.py`), limites des rappels orientant vers l'agenda ou une routine (`reminders.py`), consigne et rappel anti-invention sur les résultats Drive (`agent_prompt.py`, `agent_drive.py`).
- **1.88** : écran natif « Licences » dans Réglages → Avancés → À propos (`LicenseCatalog`, `LicensesDialog`, `ClovisBridge.openLicenses`, lecture hors ligne de `assets/licences/`) ; traduction en 10 langues des écrans « À propos », « Avancés » et « Ce que je sais faire ».
- **1.89** : traduction en 10 langues de tous les sous-écrans statiques des Réglages (Apparence, Voix, Mot d'éveil, Copilote, Notifications, Écoute, Modèle et clé, Connexions, Style d'écriture, Cartes d'accord ; +67 clés) et mise à jour de `README.md`.
- **1.90** : outil `web_search` en lecture seule sans clé (`agent_web.py`, DuckDuckGo Lite + Wikipédia, anti-exfiltration et bornes anti-injection) ; durcissement anti-injection (pages navigateur bloquant notes/rappels, boutons destructeurs bloqués derrière carte en contexte tiers, suite adversariale) ; actualités OSINT gratuites du topo matinal (`topo_news.py`, 8 thèmes RSS/Atom + cases à cocher dans Réglages et accueil en 10 langues) ; parité bilingue FR/EN (`policy.py`, `VoiceCatalog.java`) ; refonte du changelog (80 versions complètes 1.11–1.90) et optimisation SEO/GEO du site public.
- **1.91** : rappels et déclencheurs de notes bilingues anglais (`reminders.py`, `note_claim.py`) ; support des serveurs LLM locaux loopback (`http://127.0.0.1:<port>` hors ports `8765`/`8766`, `providers.py`) pour préparer les modèles locaux sur TPU/NPU ; durcissement tour 2 sur `agent_calendar` et `agent_tasks` (titres ancrés dans la demande en contexte tiers).
- **1.92** : support complet de bout en bout des serveurs LLM locaux loopback sans clé API (serveur `providers.py`/`llm.py`, Réglages `modele-cle.js`, accueil `ob-ecrans.js`/`ob-tables.js` et 10 catalogues i18n) ; durcissement anti-injection sur le 2e appel `web_search` (requête ancrée sur la demande utilisateur) et blocage des mutations de routines après lecture d'une page navigateur (`_browser_read`).
- **1.93** : traduction en 10 langues des 192 libellés, choix, unités, titres et textes d'aide dynamiques des Réglages (`clovis/ui/src/js/reglages-champs.js`, `clovis/ui/src/i18n/*.json`).
- **1.94** : parité vocale anglaise complète pour les notes/listes (`notes.py`) et les routines vocales (`routine_voice.py`, avec garde de préposition pour ne jamais supprimer une routine lors d'une modification) ; traduction en 10 langues des 34 messages dynamiques de l'écran « Modèle et clé » (`modele-cle.js`, 625 clés par catalogue).
- **1.95** : parité vocale anglaise des raccourcis rapides sans modèle (`media_phrases.py` musique/volume/lampe, `topo_rules.py` briefing matinal et salutations, `agent_pending.py` réponses copilote, `routine_rules.py` lancement de routines par la voix).
- **1.96** : parité vocale anglaise pour l'écoute muette de réunions côté Android (`ListenPhrase.java` + banc `ListenPhraseCheck.java`) et traduction en 10 langues des 7 derniers messages d'erreur dynamiques des Réglages (`reglages-champs.js`, 632 clés par catalogue).
- **1.97** : traduction en 10 langues de 125 chaînes dynamiques sur 7 écrans clés de l'interface (`navigation.js`, `style.js`, `locuteur.js`, `acces.js`, `audio.js`, `base-apparence.js`, `eveil-voix.js` — 757 clés synchronisées par catalogue).
- **1.98** : auto-réparation du micro muet après appel (`DeadMicGuard.java` + `WakeService.java` : détection de 8 s de PCM nul continu et réouverture automatique d'`AudioRecord` avec backoff `15s → 30s → 60s → 120s`) ; apprentissage vocal incrémental multi-séances (`SpeakerPrintMerge.java` + `SpeakerEnroller.java` : fusion pondérée de l'empreinte locuteur jusqu'à 40 extraits quand `cosinus >= 0.55`, remplacement propre si autre voix) ; nom d'affichage Android `app_name` passé à **C.L.O.V.I.S.** dans les 10 langues.
- **1.99** : traduction complète en 10 langues des 147 dernières chaînes dynamiques de l'interface sur les 8 derniers modules JS (`intro-capacites.js`, `topo-google.js`, `ecoute.js`, `notifs.js`, `acces.js`, `fil.js`, `parole-envoi.js`, `poll.js` — 904 clés synchronisées par catalogue).
- **2.0** : (`versionCode=1000`, `targetSdkVersion=35`) suite complète de connecteurs OAuth Google (`gprofile`, `gcontacts`/`agent_contacts`, `gcal` v2 `update`/`calendars`/`freebusy`, `gtasks` v2 multi-listes/`update`, `gmail`/`agent_gmail` recherche/lecture/brouillon, `gdocs_sheets`/`agent_workspace` Docs & Sheets sous `drive.file` non sensible, `gyoutube`/`agent_youtube`) ; séparation `VERIFIED_SERVICES` sans audit CASA, injection `CLOVIS_GOOGLE_CLIENT_ID` au build, générateur `.aab` (`android/build_aab.sh`), pages légales Google Limited Use (`site/privacy.html`, `site/terms.html`) et guide Play Store / OAuth (`docs/PLAY_STORE_AND_OAUTH.md`).
- **2.1** : (`versionCode=1001`) refonte visuelle « Compagnon de poche » (mascotte rubis translucide Fresnel à formes 3D morphables, onboarding en bulles BD, 3 widgets natifs `TalkWidget`/`ClovisWidget`/`CompanionWidget`), entraînement vocal unifié + sonomètre ambiant (`AmbientNoiseCheck`) + passe-haut ~100 Hz + `WordVad`, refonte UX prédictive (`ux-malin.js`, 958 clés web × 10 langues), mode OAuth `VERIFIED_ONLY` zéro CASA, jeton YouTube isolé (compatible `drive.file`) et injection build-time de `OAUTH_SCHEME` dans `OAuthReturn.java` (garde `javap`).
- **2.2** : (`versionCode=1002`) widget Compagnon 4×2 sans doublon (mascotte + bulle = Ouvrir, 3 boutons distincts Parler / Réunion jaune écoute silencieuse / Silence, 10 langues Android), ouverture directe de `ACTION_VOICE_INPUT_SETTINGS` pour l'assistant numérique par défaut, correctifs Drive OAuth zéro CASA / sans collision YouTube et bouton « Topo matinal » interactif dans *Ce que je sais faire*.
- **2.3** : (`versionCode=1003`) ligne *Ton Drive* en mode *Éteint → Activer* quand `drive.file` est déjà accordé (`drive_mode` à `off` par défaut) et resynchronisation à froid du bouton widget **Réunion** avant démarrage de l'écoute silencieuse.
- **2.4 – 2.6** : (`versionCode=1004–1006`) renommage/apprentissage mot d'éveil depuis Réglages, secours local solo masculin (`TopoVoices.chooseSoloMale`), narration podcast contextualisée (`Repères de contexte` Google Agenda / Google Tasks / Open-Meteo), distinction RSS vs newsletter et bouton **Refaire le topo**.
- **2.7** : (`versionCode=1007`) duo podcast asymétrique anti-perroquet façon NotebookLM (A stratège analytique vs B complice vive/taquine, faits brefs avant débat, zéro répétition) et tons vocaux Gemini plus expressifs (`Charon` / `Aoede`).
- **2.8** : (`versionCode=1008`) débat post-topo (`topo read`), sujets de veille ciblés personnalisés (`topo_news_queries`), outil d'auto-configuration `clovis_settings`, personnalité majordome anglais FR/EN (assistant + topo bilingue) et voix studio gratuite Google Cloud TTS Chirp 3 HD `Charon` (`fr-FR` / `en-GB`, plafond dur 900 000 car./mois).
- **2.9** : (`versionCode=1009`) correctif import circulaire au démarrage de `:serveur` (`agent_settings.py`), bouton natif **Utiliser le serveur intégré** sur l'écran d'attente Termux (`MainActivity`, `ServerGate`, 10 langues) et intégration filtrée des mails humains importants dans le topo matinal FR/EN (`topo_mail.py`, `topo_facts.py`, `topo_script.py`, réglage `topo_mails`, zéro fuite vers le LLM).
- **2.10** : (`versionCode=1010`) **Topo matinal en cartes** (`topo_brief.py`, `GET /api/topo/brief`, `topo-brief.js`) : lecteur avec égaliseur vocal réel (`Visualizer` / frontières de mots, source `topo`), plage de dates, décompte, blocs météo / agenda / tâches / mails / actualités synchronisés avec la voix, liens vers la source de chaque sujet (Google Agenda, Tasks, Gmail, articles ; jamais envoyés au modèle) et bouton « En parler ».
- **2.11** : (`versionCode=1011`) **Correctif relance manuelle du topo & pastille d'état** (`topo_quota.py`, `topo_morning.py`, `topo.py`, `topo-brief.js`, 10 langues) : marge manuelle bornée (`grant_manual`), relance propre après échec/plafond, exposition réelle de `error`/`error_code` dans `/api/topo/brief` et pastille neutre/erreur claire avec bouton **Réessayer**.
- **2.12** : (`versionCode=1012`) **Synchro exacte cartes/voix & brainstorming naturel du topo** (`topo_brief.py`, `topo_script.py`, `topo_gemini.py`, `topo_prompts.py`, `topo_formats.py`) : 5 actus (`NEWS_MAX=5`), étiquetage `Replique.sujet`, ancrage temporel par bloc audio (`AudioResult.chunks`), filtrage stopwords + hystérésis anti-saut, et consignes FR/EN de vrai brainstorming court sans ton pompeux.
- **2.13** : (`versionCode=1013`) **Sonogramme PCM RMS, cartes « Aucune » respectées, pièces jointes Gmail & connecteur Tasks** (`TopoEnvelope.java`, `TopoPlayer.java`, `policy.py`, `agent_provenance.py`, `acces.js`, `attachments.py`, `gmail.py`, `agent_gmail.py`, `agent_tasks.py`, `agent_connector.py`, `agent_loop.py`) : enveloppe audio 70 ms indépendante du offload matériel, `CONFIRM_NEVER` effectif sans relâcher Drive/pièces jointes/SMS non ordonnés, lecture PDF/DOCX Gmail en stdlib pure, et utilisation directe de Google Tasks après `list`/`lists` ou contenu lu.
- **2.14** : (`versionCode=1014`) **OAuth Google modulaire à la carte (+ Gmail) & Google Home / TV Cast gratuit** (`google_auth.py`, `google_wiring.py`, `topo-google.js`, `CastRecords.java`, `CastDiscovery.java`, `cast_local.py`, `agent_home.py`, `home-cast.js`, 10 langues) : connexion légère (`profile`), 6 connecteurs indépendants avec ajout/retrait par service (dont Agenda regroupé et Gmail visible), découverte Cast locale RFC 1918 + contrôle CastV2 gratuit (Netflix/YouTube/Spotify/volume/pause) et pilotage des lampes via l'application Google Home.
- **2.15** : (`versionCode=1015`) **Halo de contrôle à l'écran (« aura »), réglages Apparence, priorité utilisateur & notification Stop 1-tap** (`AuraSpec`, `ControlState`, `AuraPrefs`, `ControlAuraView`, `ControlAuraOverlay`, `ControlNotifier`, `ControlActionReceiver`, `ControlSession`, `WaitWatcher`, `agent.py`/`server.py`, `page.html`/`navigation.js`, 10 langues) : dégradé coloré sur les 4 bords à centre transparent (`TYPE_ACCESSIBILITY_OVERLAY`, `FLAG_NOT_TOUCHABLE`), choix couleur/intensité + aperçu 3 s, icône active barre d'état + notification non regroupée à bouton **Stop** direct dès le 1er glissement, et arrêt immédiat sur reprise tactile de l'utilisateur.
- **2.16** : (`versionCode=1016`) **Correctif OAuth Gmail isolé, portées fantômes & lecture directe des brouillons** (`google_auth.py`, `gmail.py`, `topo_mail.py`, `google_wiring.py`, `agent_gmail.py`, `agent_drive.py`) : jeton dédié Gmail dans `ISOLATED_EXTRA_SERVICES`, réconciliation des portées fantômes au refresh, retrait automatique sur `403 portee` / `revoked`, et ajout de `gmail(action="drafts")` + en-tête `To` dans `read_message`.
- **2.17** : (`versionCode=1017`) **8 compagnons animés « Tamagotchi inversé », 4 teintes gemmes, Kumo météo-synchronisé & finition Pop-Art / Manga pointilliste** (`mascotte.js`, `base-apparence.js`, `navigation.js`, `topo_weather.py`, `topo.py`, `topo-brief.js`, `page.html`, `site/css/site.css`, 10 langues) : galerie 4×2 de compagnons en verre Fresnel à treillis doré interne (*Original*, *Neko*, *Kumo*, *Veilleur*, *Majordome*, *Usagi*, *Luma*, *Kuma*) avec animations propres à chaque espèce (rotation 180° du hibou, pelote & queue du chaton, salut du chapeau/monocle/thé du majordome, météo Open-Meteo temps réel sur *Kumo*), sélecteur de 4 teintes gemmes, trames pointillistes Ben-Day + ombres BD obliques sur les compagnons, l'app et le site web, et rafraîchissement complet des icônes Android & captures.
- **2.18** : (`versionCode=1018`) **Libération mémoire Parakeet & pause audio TopoPlayer** (`SttLeasePlan.java`, `WakeService.java`, `TopoGate.java`, `TopoPlayer.java`, `SttLeasePlanCheck.java`, `TopoGateCheck.java`) : bail `WAKE` relâché quand le mot d'éveil est coupé (`on_demand`, `conditional` verrouillé ou économiseur) avec préchauffage immédiat au geste micro (`Native Heap` 1 029 Mo → 142,7 Mo sur Pixel), et libération automatique du `MediaPlayer` du Topo après 5 min de pause avec réouverture transparente à la position sauvegardée.
- **2.19** : (`versionCode=1019`) **Casques Bluetooth, `VoiceInteractionService` & micro SCO/BLE** (`BluetoothAssistPlan.java`, `BluetoothMicRoute.java`, `AssistTrigger.java`, `AssistActivity.java`, `ClovisVoiceInteractionService.java`, `ClovisVoiceSessionService.java`, `ClovisRecognitionService.java`, `WakeService.java`, `MainActivity.java`) : prise en charge de `ACTION_VOICE_COMMAND` / `ACTION_VOICE_ASSIST`, déclaration complète `VoiceInteractionService` (toujours 17 permissions), routage temporaire du micro Bluetooth SCO/BLE pendant la capture vocale avec restitution A2DP immédiate, et banc pur `BluetoothAssistPlanCheck`.

---

## 4. Chantiers ouverts et limites connues

1. **Mot d'éveil « Hey Clovis »** : concevoir un détecteur libre/maison pour remplacer définitivement `hey_jarvis_v0.1.onnx` (licence CC BY-NC-SA 4.0) et supprimer toute référence à l'ancien mot d'éveil.
2. **Séance de voix unifiée** : regrouper les apprentissages vocaux (mot d'éveil, vérification du locuteur) en une seule courte séance guidée avec texte équilibré à lire à différents volumes.
3. **Validation multi-marques et installation neuve** : prouver une installation vierge sur plusieurs appareils Android (économiseurs de batterie constructeurs, écoute pendant un appel, moteurs TTS non-Google, écrans de Réglages restant à traduire intégralement).
4. **Connecteurs Google OAuth** : étendre les accès directs sans pilotage d'écran (Contacts, outil Gmail pour le modèle, Docs/Sheets, maison connectée).
5. **Topo matinal autonome** : améliorer la collecte des lettres d'information sans dépendre des adresses mail du carnet local ; suivre l'évolution d'une API officielle de génération audio côté NotebookLM.
6. **Refonte globale des Réglages** : simplifier l'arborescence et regrouper les options liées (notamment les réglages « téléphone verrouillé ») une fois les fonctions majeures stabilisées.
7. **Durcissement et dette technique** :
   - Découper les fichiers proches des seuils de taille avant tout nouvel ajout (`WakeService.java`, `topo.py`, `TopoCoordinator.java`).
   - Poursuivre les lots restants de durcissement anti-injection.
   - Traduire les derniers sous-écrans de Réglages encore partiellement en français.
   - Investiguer le récepteur d'état de verrouillage (`DeviceLockReporter`), qui ne s'appuie actuellement que sur le rattrapage.

---

## 5. Commandes utiles

- **Tests complets** (15 à 20 min) : `PYTHONIOENCODING=utf-8 .venv/Scripts/python.exe -m pytest -q`
- **Reconstruction de la page** : `.venv/Scripts/python.exe tools/page/assembler.py`
- **Build APK signé** (~10 min, Git Bash) : `CLOVIS_KEYSTORE_DIR=<dossier-keystore> bash android/build.sh`
- **Banc de prompts hors téléphone** : `.venv/Scripts/python.exe tools/banc-prompts/banc.py`
- **Indexation GitNexus** : `node .gitnexus/run.cjs analyze --index-only`
