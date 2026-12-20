# Changelog

## 2.19 (20/12/2026)

- **Déclenchement casques & écouteurs Bluetooth (`ACTION_VOICE_COMMAND` / `ACTION_VOICE_ASSIST`)** : `AssistActivity` et `MainActivity` répondent désormais aux signaux standards Bluetooth HFP (`AT+BVRA`), et `AssistTrigger` lance directement l'écoute mains libres lorsque le service est prêt (ou sur écran verrouillé).
- **`VoiceInteractionService` Android complet** : ajout de `ClovisVoiceInteractionService`, `ClovisVoiceSessionService` (sans lecture de contenu d'écran) et `ClovisRecognitionService` minimal, déclarés dans le manifeste avec les seuls attributs `BIND_*` (toujours 17 `<uses-permission>`).
- **Routage micro Bluetooth SCO / BLE temporaire (`BluetoothMicRoute`)** : en capture manuelle / mains libres (`WakeService`), bascule automatiquement vers le micro du casque Bluetooth (`TYPE_BLE_HEADSET` prioritaire sinon `TYPE_BLUETOOTH_SCO`) pendant l'enregistrement, puis rend immédiatement la route et `MODE_NORMAL` pour préserver l'audio stéréo A2DP (logique pure testée par `BluetoothAssistPlanCheck`, zéro donnée de nom/adresse journalisée).

## 2.18 (20/12/2026)

- **Libération de Parakeet (~1 Go RAM) au repos (`SttLeasePlan.java`, `WakeService.java`, `SttLeasePlanCheck.java`)** :
  - `WakeService` ne détient désormais le bail `WAKE` (qui maintient Parakeet v3 ~1 Go chargé en mémoire) que lorsque le mot d'éveil est réellement actif (hors économiseur de batterie) ou qu'une séance micro est ouverte (`on_demand`, `conditional` verrouillé ou économiseur : modèle libéré après le délai de grâce de 30 s).
  - Préchauffage immédiat dès un appui manuel sur le micro (`Hook.onManualRequested()`).
- **Libération automatique du `MediaPlayer` du Topo après pause prolongée (`TopoGate.java`, `TopoPlayer.java`, `TopoGateCheck.java`)** :
  - Au-delà de **5 minutes** en pause (`TopoGate.PAUSE_RELEASE_MS`), le `MediaPlayer` et le focus audio sont libérés proprement (`releaseIdlePlayer()`) tout en conservant `pausedFile` et `pausedPosS`, afin qu'une reprise ultérieure rouvre le fichier de façon transparente à la bonne position sans laisser de session audio figée.

## 2.17 (10/12/2026)

- **8 compagnons animés « Tamagotchi inversé » & 4 teintes gemmes (`mascotte.js`, `base-apparence.js`, `navigation.js`, `topo_weather.py`, `topo.py`, `topo-brief.js`, `page.html`, 10 langues)** :
  - Remplacement des 4 anciennes formes géométriques par **7 nouveaux compagnons en verre translucide à treillis doré interne** aux côtés d'**Original** (`D`) : **Neko** (`A` — chaton à oreilles, fines moustaches dorées, pelote de laine et poursuite de queue), **Kumo** (`B` — nuage kawaii synchronisé en temps réel sur la météo locale via Open-Meteo : soleil radieux, lune nocturne, éclaircie, brume, pluie, flocons, éclair et arc-en-ciel au câlin), **Veilleur** (`C` — hibou à lunettes dorées, étirement d'ailes et rotation de tête à 180°), **Majordome** (`E` — chapeau melon saluant, moustache d'apparat, nœud papillon, monocle à chaînette et tasse de thé fumante), **Usagi** (`F` — lapin sautant à doubles bonds et oreille rabattue), **Luma** (`G` — méduse bioluminescente entourée de lucioles) et **Kuma** (`H` — ourson câlin aux siestes `zZz`).
  - Sélecteur de **4 teintes gemmes** dans *Réglages → Apparence* (*Rubis*, *Ambre*, *Émeraude*, *Améthyste*) harmonisé sur toute la palette, avec réactivité sonore vérifiée sur les 8 compagnons (`tools/orb-level-check.cjs`).
  - Finition **Pop-Art / Manga pointilliste (années 70-80)** sur toute la plateforme (`mascotte.js`, `page.html`, `site/css/site.css`, visuels) : croissant d'ombre en trame Ben-Day à l'intérieur des compagnons cristal et sous leur ombre au sol, papier tramé et ombres BD obliques sur les cartes, bulles et boutons de l'application comme du site web.
  - Mise à jour complète des visuels statiques Android et site web (`ic_launcher_foreground.png`, `ic_widget_mascot.png`, `icon-512.png`, `clovis-oauth-logo.png`, `clovis-banner.png`, `screen-home.png`) alignés sur la nouvelle direction artistique 3D translucide + fil d'or + trames Ben-Day.

## 2.16 (10/12/2026)

- **Correctif OAuth Gmail isolé, portées fantômes & lecture directe des brouillons (`google_auth.py`, `gmail.py`, `topo_mail.py`, `google_wiring.py`, `agent_gmail.py`, `agent_drive.py`)** :
  - Isolation de Gmail (`"gmail"` ajouté à `ISOLATED_EXTRA_SERVICES`) avec son propre `refresh_token` dans `extra_tokens["gmail"]` utilisé systématiquement par `gmail.py` et `topo_mail.py` (avec repli transparent pour les comptes hérités), évitant qu'un renouvellement du jeton principal fasse retomber sur un ancien jeton dépourvu de `gmail.modify`.
  - Réconciliation stricte des portées lors du consentement supplémentaire (`_finish_extra`) et des rafraîchissements (`_refresh_unlocked` / `_refresh_extra_unlocked`), et retrait automatique de la portée `gmail` dès qu'un appel ou synchronisation reçoit `403 insufficientPermissions` (`portee`) afin de resynchroniser immédiatement l'état affiché dans Réglages → Connexions.
  - Ajout de l'action `drafts` à l'outil `gmail` (`GET /drafts` en lecture seule soumise à la barrière Drive) et exposition du destinataire `To` (`À :`) lors de la lecture d'un mail ou d'un brouillon.

## 2.15 (10/12/2026)

- **Halo de contrôle à l'écran (« aura ») et réglages Apparence (`AuraSpec.java`, `AuraPrefs.java`, `ControlAuraView.java`, `ControlAuraOverlay.java`, `page.html`, `navigation.js`, 10 langues)** :
  - Contours lumineux en dégradé autour des 4 bords de l'écran dès que Clovis agit sur le téléphone (centre 100 % transparent), affichés via `TYPE_ACCESSIBILITY_OVERLAY` sans bloquer aucun toucher utilisateur (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`) et sans nouvelle permission Android.
  - Nouveau panneau dans **Réglages → Apparence** pour activer/couper le halo, choisir sa couleur (6 pastilles + sélecteur libre), ajuster son intensité (`15 %` à `100 %`) et lancer un aperçu en direct de 3 s.
- **Icône de statut active, notification Stop 1-tap & priorité utilisateur (`ControlNotifier.java`, `ControlActionReceiver.java`, `ControlSession.java`, `ControlState.java`, `WaitWatcher.java`, `agent.py`, `server.py`)** :
  - Nouveau pictogramme distinctif dans la barre d'état (`ic_stat_clovis_busy`), notification silencieuse isolée dans son propre groupe (`clovis_control_solo`, jamais fusionnée sous des chevrons imbriqués avec les notifications de service) avec un bouton direct **Stop** accessible dès le premier glissement vers le bas.
  - Priorité absolue à l'utilisateur : toute interruption tactile d'un geste ou appui sur **Stop** coupe immédiatement l'aura, la voix et l'action côté serveur avec une barrière anti-rebond de 3 s.

## 2.14 (10/12/2026)

- **Connexions Google OAuth modulaires à la carte (`google_auth.py`, `google_wiring.py`, `topo-google.js`, `notifs.js`, 10 langues)** :
  - La connexion initiale du client intégré ne demande que le profil de base (`INITIAL_SERVICES = ("profile",)`).
  - Réglages → Connexions propose désormais **6 connecteurs indépendants** (avec état + boutons *Connecter* / *Retirer* individuels, en mode intégré ou client perso) : **Google Agenda** (`agenda` regroupant événements et liste des agendas), **Google Tasks**, **Google Contacts**, **Google Drive, Docs & Sheets**, **YouTube / YouTube Music** et **Gmail** (enfin visible et connectable d'un clic).
- **Google Home et TV Cast 100 % gratuit (`CastRecords.java`, `CastDiscovery.java`, `cast_local.py`, `agent_home.py`, `home-cast.js`)** :
  - Découverte Wi-Fi locale (`NsdManager` `_googlecast._tcp.` + sonde mDNS UDP de secours + IP manuelle) des projecteurs Android, TV Chromecast, Google Hub et enceintes Nest, avec garde SSRF RFC 1918 stricte.
  - Protocole CastV2 pur Python stdlib (`smart_home`) pour lancer Netflix / YouTube / Spotify / Disney+ / Prime Video et piloter lecture, pause, arrêt et volume sur le Wi-Fi local, complété par le pilotage gratuit de l'application Google Home sur le téléphone pour les lampes connectées.

## 2.13 (10/12/2026)

- **Sonogramme du topo réactif (`TopoEnvelope.java`, `TopoPlayer.java`)** :
  - Remplacement de la lecture `Visualizer` (souvent muette sur la sortie audio offloaded d'Android) par une enveloppe RMS 16 bits par tranches de 70 ms calculée directement depuis le flux WAV ou décodée par `MediaExtractor`/`MediaCodec`, avec `Visualizer` conservé en repli journalisé.
- **Respect strict du réglage « Aucune carte » (`policy.py`, `agent_provenance.py`, `acces.js`)** :
  - Le mode `CONFIRM_NEVER` honore désormais les appuis de navigation, liens, recherches locales et actions Tasks demandées (faux positifs de lignes longues Gmail/Tasks éliminés) tout en préservant les gardes stricts (Drive, pièces jointes, navigateur et SMS/appels/suppressions sans ordre explicite). Ajout d'un retour visuel et haptique lors de l'enregistrement.
- **Lecture des pièces jointes Gmail (`attachments.py`, `gmail.py`, `agent_gmail.py`, `google_wiring.py`, `agent_drive.py`, `agent_prompt.py`)** :
  - Listing des pièces jointes dans `gmail(action='read')`, nouvelle action bornée `gmail(action='attachment')` (5 Mo / 8 000 car. max) avec extracteurs PDF (brut + FlateDecode) et DOCX en bibliothèque standard pure (sans `pdftotext` sur Android) et maintien du blocage d'envoi/brouillon le même tour.
- **Priorité connecteur Google Tasks (`agent_tasks.py`, `agent_connector.py`, `agent_loop.py`)** :
  - `tasks(list/lists)` n'empoisonne plus `tasks(add)` dans le même tour (`tasks_self_read_only`), reconnaissance des formulations de création (`faire`, `fais`, `préparer`… hors `à faire`), et priorité au connecteur Google Tasks tant que l'écran n'est pas explicitement demandé.

## 2.12 (09/12/2026)

- **Synchronisation exacte cartes / voix du topo (`topo_brief.py`, `topo_script.py`, `topo_facts.py`, `topo_gemini.py`, `topo_engine.py`, `topo_morning.py`)** :
  - `NEWS_MAX` relevé à `5` (`CARDS_MAX = 10`) pour afficher les 5 actualités (`news-0` à `news-4`) sans carte manquante.
  - Chaque réplique écrite porte désormais son `sujet` cible (`news-0..4`, `mails`, `calendar` / `tasks`) ; `build_segments()` verrouille les parties ciblées sur leur carte exacte, isole le vocabulaire perso vs actus par section, filtre les mots banals (`STOPWORDS`), lisse les sauts isolés et ancre le minutage sur la durée réelle de chaque bloc audio Gemini (`AudioResult.chunks`).
- **Brainstorming naturel sans ton pompeux (`topo_prompts.py`, `topo_formats.py`, `topo_gemini.py`)** :
  - Refonte FR / EN des consignes et tons vocaux autour d'un vrai brainstorming spontané à deux : échanges courts et directs en ping-pong, bannissement des formules ampoulées et de la broderie.

## 2.11 (09/12/2026)

- **Relance manuelle du topo matinal (`topo_quota.py`, `topo_morning.py`, `topo.py`)** :
  - Correction du blocage silencieux lorsque les tentatives automatiques ou le plafond d'appels du jour sont atteints : `play_now` réinitialise l'état d'échec/attente et accorde une marge manuelle bornée (`grant_manual`) avant d'effacer la carte précédente.
  - `reset_for_upgrade` purge aussi le fichier privé `topo-*-brief.json` et ne touche à rien si une fabrication tourne déjà.
  - `GET /api/topo/brief` expose désormais l'état réel `error` et son `error_code` au lieu de masquer un échec sous `empty`.
- **Écran Topo matinal (`page.html`, `topo-brief.js`, `topo-google.js`, 10 langues)** :
  - La pastille d'état reste neutre sur « Pas de topo » (vert uniquement sur « Prêt », doré sur « En préparation », rouge sur « Échec ») et affiche un message d'erreur explicite avec le bouton **Réessayer**.
  - Ouverture directe en état « En préparation » depuis **Écouter mon topo maintenant** / **Refaire le topo** sans retour prématuré sur l'état vide.

## 2.10 (09/12/2026)

- **Topo matinal en cartes (`topo_brief.py`, `GET /api/topo/brief`, `topo-brief.js`, 10 langues)** :
  - Nouvel écran visuel : lecteur en haut (égaliseur 5 barres, plage de dates, décompte du temps restant `-MM:SS`, pause / reprise / arrêt) et un bloc par sujet (météo, agenda, tâches, mails importants avec le nombre de pubs ignorées, actualités, veille ciblée, lettres d'information).
  - Pendant la lecture, le bloc dont la voix parle s'allume en doré et reste visible ; les cartes viennent d'un fichier privé (0600) du jour, purgé au changement de jour, jamais d'une route d'état ni d'événements.
  - Les mails sensibles ne sont jamais nommés : seulement un nombre.
- **Cartes et éléments cliquables vers leur source (`gcal.py`, `gtasks.py`, `topo_facts.py`, `topo_news.py`, `topo_maker.py`)** :
  - Ouverture directe de la météo, de l'événement Google Agenda, de la tâche Google Tasks, du message Gmail ou de l'article / de la lettre d'origine ; bouton **En parler** pour débattre avec l'assistant.
  - Liens `https://` strictement validés (hôte public, sans identifiant), jamais envoyés au modèle, jamais pour un élément sensible.
- **Égaliseur vocal réellement réactif (`AudioLevels.java`, `TopoPlayer.java`, `TopoScriptPlayer.java`, `TopoCoordinator.java`)** :
  - Niveau RMS du `Visualizer` sur le MP3 / WAV du topo, ou frontières de mots de la voix locale ; retombée à plat en pause et dans le silence ; position envoyée toutes les 5 s quand la page est au premier plan.
- Correctif : formulation du prompt du topo (`topo_prompts.py`) qui faisait échouer deux bancs de confidentialité.

## 2.9 (09/12/2026)

- **Correctif démarrage & récupération serveur intégré (`agent_settings.py`, `MainActivity.java`, `ServerGate.java`)** :
  - Suppression de l'import circulaire au démarrage à froid dans `agent_settings.py` qui empêchait le processus `:serveur` Python 3.14 de démarrer sur v2.8.
  - Ajout d'un bouton natif **Utiliser le serveur intégré** (traduit en 10 langues) sur l'écran d'attente Android en cas d'échec ou d'absence de Termux, permettant de basculer en 1 appui vers le serveur Python embarqué.
- **Mails importants intégrés au topo matinal (`topo_mail.py`, `topo_facts.py`, `topo_script.py`, `topo_maker.py`, `topo_morning.py`)** :
  - Filtrage strict des en-têtes (`Auto-Submitted`, `Precedence`) et expéditeurs automatisés (`no-reply`, notifications, alertes, promos, newsletters, factures) pour ne retenir que les mails humains importants (carnet d'adresses / `IMPORTANT` / `STARRED` prioritaires).
  - Rédaction orale bilingue FR / EN des mails importants (avec extrait sûr local nettoyé des citations, liens, ordres et mots sensibles — zéro texte de mail envoyé au LLM), réglage `topo_mails` dans *Réglages → Topo du matin* (10 langues).

## 2.8 (09/12/2026)

- **Débat post-topo sur le contenu du matin (`topo` action `read`)** :
  - Sauvegarde privée locale (`0600`, purgée au changement de jour) du script du topo du jour (`topo_morning.py`, `topo.py`).
  - Nouvelle action `read` sur l'outil `topo` (`agent_topo.py`) avec barrière anti-injection `<<<TOPO-...>>>` et porte de provenance (`_third_party`, `_read_data`) permettant à Clovis de débattre sur le topo juste écouté et d'approfondir via `web_search`.
- **Sujets de veille ciblés & accès à ses propres réglages (`topo_news_queries`, `clovis_settings`)** :
  - Ajout du réglage texte `topo_news_queries` (jusqu'à 6 sujets libres séparés par des virgules, ex. `Google, Claude Anthropic`) collectés gratuitement chaque matin sans clé via Google News RSS (`topo_news.py`, `topo_maker.py`) en plus des catégories RSS existantes, configurable dans *Réglages → Connexions* ou à la voix.
  - Nouvel outil `clovis_settings` (`agent_settings.py`) permettant à Clovis de lister et modifier à la demande la quasi-totalité de ses réglages (hors réglages de sécurité verrouillés, jamais après lecture de contenu tiers).
- **Personnalité « Majordome anglais » + parité stricte FR / EN** :
  - Ton cultivé, précis et flegmatique (vocabulaire soutenu + anticipation discrète des frictions pratiques) en français et en anglais britannique (`agent_prompt.py`).
  - Parité bilingue FR / EN étendue à tout le topo matinal (`topo_facts.py`, `topo_prompts.py`, `topo_formats.py`, `topo_script.py`, `topo_gemini.py`, `topo_maker.py`).
- **Voix studio gratuite Google Cloud TTS Chirp 3: HD `Charon` (`fr-FR` & `en-GB`)** :
  - Nouveau module `cloud_tts.py`, routes `/api/voice/synthesize` & `/api/voice/cloud_status`, champ *Voix studio Charon* dans *Réglages → Voix* (10 langues) et lecteur Android `CloudSpeechClient.java` avec plafond mensuel dur à 900 000 caractères (0 \$ sous le free tier officiel d'1 M car./mois), cache LRU et repli instantané sur la voix locale.

## 2.7 (09/12/2026)

- **Topo matinal — duo podcast asymétrique anti-perroquet façon NotebookLM** :
  - Rôles contrastés et complémentaires dans `topo_prompts.py`, `topo_formats.py` et `topo_script.py` : A (le stratège analytique : faits secs puis déduction logique ou enjeu caché) et B (la complice vive, pragmatique et taquine : contre-pied de terrain, objection maligne, avocat du diable et chute courte).
  - Règle anti-perroquet absolue : interdiction de répéter, paraphraser ou approuver mollement la réplique précédente ; chaque tour apporte une idée neuve ou un contrepoint.
  - Faits brefs d'abord, débat intelligent ensuite (zéro remplissage / broderie), et repère de dynamique duo injecté dans les discussions (`discussion1`, `liens`, `discussion2`).
  - Tons vocaux Gemini (`topo_gemini.py`, `Charon` / `Aoede`) plus expressifs et nuancés (`amuse`, `sceptique`, `surpris`, `enthousiaste`, `pensif`, `serieux`, etc.).

## 2.6 (09/12/2026)

- **Topo matinal — narration podcast structurée et contextualisée** :
  - Ajout d'un bloc `Repères de contexte` dans chaque appel d'écriture (`topo_script.py`) précisant la date du jour/demain et l'origine exacte de chaque source présente (`Google Agenda` daté avec heure, `Google Tasks` en distinguant tâches échues, du jour et sans date, `Open-Meteo`, actualité ou newsletter externe) pour supprimer toute confusion entre tâches non datées, rendez-vous et brèves.
  - Renforcement de la structure podcast/débat dans `topo_prompts.py` et `topo_formats.py` (rôles animateur/co-animateur clairs, transitions fluides, usage modéré des tics d'hésitation, interdiction d'inventer une urgence sur une tâche sans `echeance`).
  - Correction des amputations silencieuses de répliques : ajout des termes de sources (`Google Tasks`, `Google Agenda`, etc.) dans `ALWAYS_WORDS` et correspondance dynamique des noms de villes traduits (`Brussels` ↔ `Bruxelles`, etc.).
  - Distinction entre newsletters (`D'après la lettre de …`) et flux RSS (`Côté actualité, d'après …`) via `Brief.kind` (`topo_extract.py`, `topo_news.py`).
  - Ajout du bouton **Refaire le topo** dans *Connexions → Topo du matin* (`play_now(force=True)`) pour régénérer immédiatement le topo du jour.

## 2.5 (08/12/2026)

- **Topo matinal — secours local solo masculin & bascule studio Gemini**:
  - Sans clé Gemini (ou en cas d'échec/quota Gemini via `FallbackEngine`), le topo bascule automatiquement en **mode solo** (`topo_morning.py`, `topo_formats.py`, `topo_script.py`, `topo_local.py`) : monologue vivant à une seule voix (`qui="A"`) au lieu d'un faux dialogue A/B.
  - Suppression de la seconde voix féminine de secours dans `TopoScriptPlayer` et ajout de `TopoVoices.chooseSoloMale` : privilégie la voix masculine française haute qualité réseau (`fr-fr-x-frb-network`) avec repli hors ligne automatique (`fr-fr-x-frb-local`) en cas de perte réseau.
  - Correction du message d'état *Connexions → Topo du matin* (`topo_auto_nokey`) qui indique désormais le mode solo actif et propose la clé Gemini en option pour le duo studio, plus upgrade automatique du secours local vers le vrai duo Gemini (`Charon` / `Aoede`) sur appui sur *Écouter mon topo maintenant* (`topo.py`).
- **Cartes d'accord, validation vocale & navigation d'écran**:
  - Respect strict du réglage *Aucune carte d'accord* (`confirm_mode="never"`), suppression des confirmations redondantes sur envoi simple, et validation vocale native fiabilisée (`VerdictVoice`).
  - Rebond automatique des outils téléphone via le contrôle d'écran lorsque les connecteurs SMS/appels directs sont restreints.
- **Style conversationnel & mascotte vivante**:
  - Adaptation dynamique au ton, au tutoiement/surnoms et aux expressions habituelles de l'utilisateur à partir des conversations.
  - Réactivité aux gestes/capteurs (`MotionFeel`) et widgets animés (`WidgetMascot`).

## 2.4 (06/12/2026)

- **Assistant rename & wake-word training in *Settings → Assistant***: switch instantly in 1 tap between default **Clovis** (`Hey Jarvis`) and your trained custom name without erasing the learned voiceprint, retrain the current wake word, or type a new custom name (2–20 letters) to launch guided wake-word voice training (`startEnroll` + self-test verification) directly from Settings without replaying onboarding.
- **Capabilities progress & « All / To do » filter (*Ce que je sais faire*)**: added a live readiness progress bar (`X / Y ready`) and quick **All / To do** filter pills at the top of the capabilities list.
- **Share & Report actions on assistant replies**: added one-tap **Share** (Web Share API with clipboard fallback) and **Report** (local-only reason selector with optional link to *Report a problem*, nothing sent automatically) under every assistant bubble (`ux-malin.js`), localized across all 10 languages (982 web keys).

## 2.3 (06/12/2026)

- **Drive toggle in Capabilities (*Ce que je sais faire*)**: when Drive (`drive.file`) is already authorized via Google Sign-In while `drive_mode` is still off (default), *Ton Drive* now shows **Off → Enable** (`drive_mode = "on"` in 1 tap) instead of prompting for OAuth again.
- **Meeting widget cold-start sync**: tapping the yellow **Meeting** widget button shortly after app restart now triggers `listenSettingsChanged` and retries starting silent room listening before falling back to *Settings → Listening*.

## 2.2 (06/12/2026)

- **Zero-duplicate 4×2 Companion Widget + yellow Meeting button**: tapping the mascot or comic bubble now opens C.L.O.V.I.S. (no longer duplicated with Talk/Open), and the three bottom buttons are strictly distinct — **Talk** (ruby), **Meeting** (yellow gold, wired to silent meeting listening via `MainActivity` `ACTION_WIDGET_MEETING` / `onMeeting`), and **Silence**, localized across all 10 Android string catalogs.
- **Default Digital Assistant shortcut fixed**: `PhoneAccess.OPEN_ROLE_SETTINGS` now opens `Settings.ACTION_VOICE_INPUT_SETTINGS` first (landing directly on *Default digital assistant app* where C.L.O.V.I.S. appears at the top) before falling back to `ACTION_MANAGE_DEFAULT_APPS_SETTINGS`.
- **Google Drive & Morning Briefing (`Topo`) fixes**:
  - In zero-CASA builds (`VERIFIED_ONLY = True`), `connect_drive("drive")` routes to `drivefile` (`drive.file`) rather than the unregistered CASA-restricted `drive.readonly` scope.
  - `GoogleAuth.begin_extra` omits `include_granted_scopes=true` whenever an isolated service (such as YouTube) is already granted, preventing Google's `400 invalid_request` scope-collision error.
  - Capabilities screen (*Ce que je sais faire*) and `topoView` now treat `drive.file` as valid Drive access, and the **Morning briefing (`Topo matinal`)** row button now opens *Settings → Connections* instead of doing nothing.

## 2.1 (04/12/2026)

- **Pocket Companion redesign & morphable translucent ruby mascot**: Fresnel glass shell revealing 54 internal 3D golden nodes that smoothly morph by state (`SPHERE` rest, `CUBE` + electric sparks thinking, `WAVE` listening, `!` speaking, `?` questioning, `?!` approval/alert, `♥` petted/happy + hops), synchronized across the app (`clovis/ui/src/js/mascotte.js`) and website (`site/js/mascot.js`), with celadon porcelain (`#E8F0EA`) / Night Lamp (`#161E1B`) themes, time-of-day Nest sky, and comic-bubble onboarding.
- **Unified voice enrollment & ambient noise check**: added `AmbientNoiseCheck.java` (1.2 s dB ambient meter before training), ~100 Hz high-pass filter, `WordVad` early stop on short utterances, and unified wake + `"parle"` voice training session (`KIND_PRESENCE`).
- **3 native Android widgets (0 extra permissions)**: `TalkWidget` (1×1 direct voice launch), upgraded `ClovisWidget` (2×1), and `CompanionWidget` (4×2).
- **Predictive & ergonomic mobile UX (`ux-malin.js`)**: adaptive 2×2 time-of-day + habit-memory home grid, predictive next-step setup chip, animated thinking bubble, Copy / Replay / Retry message actions, thumb-zone follow-up quick bar, live voice transcript strip, draft auto-save, clickable header status pills, instant Settings search, swipe gestures, and haptic/toast feedback across all 10 languages (958 web keys + 413 Android keys).
- **Google OAuth 2.0 Android production fixes**: enabled `VERIFIED_ONLY` zero-CASA mode on builds with `CLOVIS_GOOGLE_CLIENT_ID`, isolated `youtube.readonly` into its own OAuth token (without `include_granted_scopes`) to satisfy Google's hard restriction against bundling `drive.file` + `youtube.readonly`, and injected `OAUTH_SCHEME` into `OAuthReturn.java` at build time (with `javap` bytecode guard) so Chrome redirects return cleanly to `OAuthRedirectActivity`.

## 2.0 (03/12/2026)

- Expanded Google OAuth 2.0 connectors across 6 Google Workspace & media services (pure Python stdlib, zero PII logs, full prompt-injection fencing and provenance guards):
  - **Google Profile (`gprofile.py`)**: OpenID Connect `userinfo` (`openid`, `userinfo.email`, `userinfo.profile`) + `GET /api/google/profile`.
  - **Google Contacts / People API (`gcontacts.py`, `agent_contacts.py`)**: read-only `google_contacts` tool (`search`, `birthdays`) and contact email collection for Gmail/briefing sender recognition.
  - **Google Calendar v2 (`gcal.py`, `agent_calendar.py`)**: `update` (`PATCH` with listed-in-turn & grounding guards), `calendars` (multi-calendar list), `freebusy` availability lookup, plus optional `location`, `description`, and Meet links.
  - **Google Tasks v2 (`gtasks.py`, `agent_tasks.py`)**: multi-list support (`lists`, `create_list`, `list_id`), task `notes`, and guarded `update` (`PATCH`).
  - **Gmail Tool (`gmail.py`, `agent_gmail.py`)**: `search`, `read` (protected by Drive-grade prompt-injection barrier), and safe `draft` creation (never sends emails directly).
  - **Google Docs & Sheets via `drive.file` (`gdocs_sheets.py`, `agent_workspace.py`)**: non-sensitive zero-CASA `google_docs` tool (`list`, `create_doc` in `Clovis/Notes`, `create_sheet` & `append_row` in `Clovis/Feuilles`).
  - **YouTube / YouTube Music (`gyoutube.py`, `agent_youtube.py`)**: read-only `youtube` tool (`playlists`, `items`, `subscriptions`, `liked`).
- Added Google OAuth Verification & Play Store readiness:
  - Classified OAuth scopes into Non-sensitive / Sensitive / Restricted (`SCOPE_TIERS`, `VERIFIED_SERVICES` excluding CASA-restricted scopes) with `POST /api/google/extra/connect` generic incremental consent and `CLOVIS_GOOGLE_CLIENT_ID` build-time injection in `android/build.sh` (keeping the public repo free of client IDs).
  - Upgraded `targetSdkVersion` to **35** (Android 15) across `AndroidManifest.xml` and `android/build.sh`, added no-Gradle Android App Bundle builder (`android/build_aab.sh`), bilingual Privacy Policy & Terms pages with mandatory Google Limited Use disclosure (`site/privacy.html`, `site/terms.html`), and Play Store / OAuth verification guide (`docs/PLAY_STORE_AND_OAUTH.md`).

## 1.99 (03/12/2026)

- Completed 100% 10-language translation of all remaining dynamic UI screens across 8 JS modules (`intro-capacites.js` discovery & update cards, `topo-google.js` Google account & Drive connections, `ecoute.js` silent meeting listening & proposal cards, `notifs.js` per-app notification levels & undo controls, `acces.js` version status, `fil.js` queue & speech status, `parole-envoi.js` approval card buttons & auto-action steps, and `poll.js` screen access indicator — +147 new keys, 904 synchronized keys per catalog across `en`, `fr`, `es`, `de`, `pt-BR`, `hi`, `id`, `ja`, `ru`, `zh-CN`).

## 1.98 (03/12/2026)

- Added automatic dead-microphone self-healing (`DeadMicGuard.java` + `WakeService.java`): when Android detaches the audio input device after a phone call and delivers continuous all-zero PCM (`peak == 0`) for 8 seconds without throwing an error, Clovis automatically closes and reopens the `AudioRecord` stream with exponential backoff (`15s -> 30s -> 60s -> 120s`, instant reset on the first non-zero audio block).
- Added incremental multi-session speaker voiceprint training (`SpeakerPrintMerge.java` + `SpeakerEnroller.java`): re-running voice training now merges the new session with the existing speaker voiceprint (weighted unit-vector mean up to 40 samples, keeping at least 20% weight for each new session) whenever it matches the same voice (`cosine >= 0.55`), continuously improving recognition over time while cleanly replacing if a different speaker enrolls.
- Updated the Android app display name (`app_name` across all 10 `strings.xml` locales) to `C.L.O.V.I.S.` (launcher icon, accessibility service, and widget).

## 1.97 (03/12/2026)

- Translated 125 dynamic UI strings across 7 Settings & core UI screens (`navigation.js` Settings home summaries, `style.js` Writing style, `locuteur.js` Speaker verification, `acces.js` Accessibility & version info, `audio.js` Audio playback controls, `base-apparence.js` Live activity labels, and `eveil-voix.js` Wake word & voice training) into all 10 supported languages (757 synchronized keys per catalog).

## 1.96 (03/12/2026)

- Added English voice parity to Android on-device silent listening / meeting transcription (`ListenPhrase.java` & `ListenPhraseCheck.java`: `listen to the meeting`, `transcribe our conversation`, `start listening`, `listen quietly`, `stop listening`, `end transcription`, while strictly refusing calls, music, briefings, negations, and standalone `silence`).
- Translated the remaining 7 dynamic Settings validation and error strings (`reglages-champs.js`) across all 10 supported languages (632 synchronized keys per catalog).

## 1.95 (03/12/2026)

- Added full English zero-LLM fast voice shortcuts across music, volume, and flashlight (`clovis/media_phrases.py`: `pause music`, `resume`, `next`, `skip song`, `previous track`, `volume up/down`, `louder`, `quieter`, `flashlight on/off`, `torch on/off`), morning briefing & greetings (`clovis/topo_rules.py`: `play my briefing`, `stop/pause/resume the briefing`, `good morning`, `hello`, `hi`), copilot speak/call responses (`clovis/agent_pending.py`: `speak`, `talk to me`, `I'm listening`, `go ahead`, `what's up`), and voice routine launching (`clovis/routine_rules.py`: `run/start/launch the <name> routine`).

## 1.94 (03/12/2026)

- Added full English voice command parity for Notes/Lists (`clovis/notes.py`: `delete`, `remove`, `clear`, `check off`, `mark as bought`, `uncheck`, `cancel`, `never mind`, `don't forget`, English negations & write/correction triggers) and Voice Routines (`clovis/routine_voice.py`: `create`, `edit`, `update`, `enable`, `turn on/off`, `switch on/off`, `disable`, `pause`, `delete`, preserving strict preposition safety so `"remove the flashlight from the routine"` never deletes the routine).
- Translated all 34 dynamic Model & Key Settings messages (`clovis/ui/src/js/modele-cle.js`, +25 new keys, 9 reused keys) into all 10 supported languages (625 synchronized keys per catalog).

## 1.93 (03/12/2026)

- Translated all 192 dynamic Settings field labels, options, units, section headings, and help hints (`clovis/ui/src/js/reglages-champs.js`) into all 10 supported languages (`en`, `fr`, `es`, `de`, `pt-BR`, `hi`, `id`, `ja`, `ru`, `zh-CN`), making the entire Settings screen natively multilingual with zero French fallback drift.

## 1.92 (03/12/2026)

- Enabled end-to-end keyless local loopback LLM endpoints (`http://127.0.0.1:<port>/...` and `localhost`, excluding Clovis ports `8765`/`8766`) across backend (`clovis/providers.py`, `clovis/llm.py`), Settings (`modele-cle.js`), and first-run Onboarding (`ob-ecrans.js`, `ob-tables.js`, all 10 UI i18n catalogs), without relaxing API-key binding for remote `https://` providers.
- Hardened prompt-injection defenses: a second `web_search` call within the same turn must remain grounded in the user's request words (`clovis/agent_web.py`), and reading a browser webpage (`_browser_read`) blocks voice routine mutations (`clovis/agent_routines.py`).

## 1.91 (03/12/2026)

- Added full English natural time parsing for reminders (`clovis/reminders.py`: `in 10 minutes`, `in half an hour`, `at 6:30 pm`, `noon`, `midnight`, `tomorrow`, `every day`, weekday/month limits) and English saving/reminder triggers (`clovis/note_claim.py`).
- Enabled local loopback LLM servers (`http://127.0.0.1:<port>/...` and `http://localhost:<port>/...`, explicitly blocking Clovis ports `8765`/`8766` and external plain HTTP) in `clovis/providers.py` to support on-device models (such as Pixel Tensor TPU LiteRT-LM or `llama-server`).
- Hardened Turn-2 security on `calendar(create)` and `tasks(add)`: when third-party content is in conversation history or memory, event/task titles must share meaningful words with the user's current request.

## 1.90 (03/12/2026)

- Added zero-key read-only `web_search` tool (`clovis/agent_web.py`, DuckDuckGo Lite + Wikipedia fallback) with anti-exfiltration guards (blocked after private/third-party reads, rejects emails/URLs/codes/long numbers, requires request grounding across tainted turns) and prompt-injection fencing.
- Hardened prompt-injection defenses across webpages, emails, and messages (`_browser_read` blocks notes/reminders after reading browser screens; destructive UI taps like Delete/Supprimer/Effacer/Trash require a confirmation card whenever third-party content is in context; added adversarial suite `tests/test_prompt_injection_hardening.py`).
- Added free open-source OSINT morning news (`clovis/topo_news.py`, 8 curated RSS/Atom topics in French and English) with checkboxes in Settings > Connections and interactive chips in first-run Onboarding across all 10 languages.
- Improved French/English bilingual parity across spoken Yes/No verdicts, stop/cancel orders, explicit send/call/reply/link/wallpaper provenance rules (`clovis/policy.py`), and Android TTS voice locale matching (`VoiceCatalog.java`).
- Redesigned the website changelog with compact era tabs and instant search, backfilled all 79 releases (1.11–1.89), and added SEO/GEO metadata (`robots.txt`, `sitemap.xml`, `llms.txt`, JSON-LD `SoftwareApplication` + `FAQPage`, and 10-language FAQ).

## 1.89 (03/12/2026)

- Translated all remaining static Settings sub-screens (Appearance, Voice, Wake word, Copilot, Notifications, Listening, Model and key, Connections, Memory and writing style, Approval cards) into all 10 languages (67 new keys).
- Updated `README.md` with the translated English labels for Settings and "Report a problem".

## 1.88 (03/12/2026)

- Added a native "Licenses" screen under Settings > Advanced > About (`LicenseCatalog`, `LicensesDialog`, `ClovisBridge.openLicenses`), reading all bundled third-party license texts from `assets/licences/` offline.
- Translated the "About", "Advanced", and "What I can do" screens into all 10 supported languages.

## 1.87 (03/12/2026)

- English task requests and negations are now accepted (`agent_tasks.py`).
- Fixed refusal replies from `tasks`, `calendar`, and `drive` no longer mark the turn as having read third-party data (`agent_loop.FIXED_REFUSALS`).
- System prompt now answers in the language of the user's message (French by default) and forbids quoting unread files or emails.
- Drive search results explicitly state that no file content has been read yet.
- Silent listening capability lines clarify that Clovis supports it and explain how the user turns it on or starts it (without changing any safety guard).
- Reminder limit messages point to Calendar for other days/beyond 7 days and to Routines for recurring items.

## 1.86 (03/12/2026)

- Added read-only `weather` tool (`clovis/agent_weather.py`, Open-Meteo, 1 to 3 days), offered on every turn without approval cards, using either a city named in the user's request or the phone's time zone, and blocked after a Drive read.

## 1.85 (01/12/2026)

- The briefing audio is MP3 again, and new Gemini and Groq keys work (closed default models replaced).
- The APK now carries every third-party license text (`assets/licences/`), and the build refuses an undeclared native library.
- Dedicated signing key for Clovis; the build reads it from `CLOVIS_KEYSTORE_DIR` when set, and the SDK path from `ANDROID_SDK`.
- README: "Use at your own risk" section.

## 1.84 (01/12/2026)

First version prepared for publication. Earlier history is private and is not published.

- The server runs inside the app by default.
- "Report a problem": a report you read before you post it; offered after a crash.
- Seven native libraries removed from the embedded Python.
