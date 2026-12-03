  // --- réglages : serveur (/api/settings, config.json) et app (getAppSettings), un seul menu.
  // Chaque champ lit sa valeur à l'ouverture et s'écrit à la modification ; une erreur du serveur s'affiche sous le champ.
  const APP_LABELS = {
    "com.whatsapp": "WhatsApp", "com.whatsapp.w4b": "WhatsApp Business", "com.google.android.apps.messaging": "Messages (SMS)",
    "org.telegram.messenger": "Telegram", "org.thoughtcrime.securesms": "Signal", "com.facebook.orca": "Messenger",
    "com.instagram.android": "Instagram", "com.google.android.gm": "Gmail (expéditeurs du carnet seulement)",
  };
  const LISTEN_APP_LABELS = {
    "com.google.android.dialer": "Téléphone (Google)", "com.whatsapp": "WhatsApp", "com.whatsapp.w4b": "WhatsApp Business",
    "com.discord": "Discord", "org.telegram.messenger": "Telegram", "org.thoughtcrime.securesms": "Signal", "com.facebook.orca": "Messenger",
  };
  const TOPO_NEWS_LABELS = {
    monde: t("topo_news_monde"), tech: t("topo_news_tech"), sante: t("topo_news_sante"),
    auto: t("topo_news_auto"), moto: t("topo_news_moto"), economie: t("topo_news_economie"),
    sport: t("topo_news_sport"), culture: t("topo_news_culture"),
  };
  const ON_OFF = { on: "Activée", off: "Coupée" };
  const FIELDS = [
    { group: "wake", where: "app", key: "wake_phrase", kind: "enum", label: "Mot d'éveil",
      choices: { hey: "« Hey Jarvis »", nom: "« Jarvis » seul" },
      hint: "« Hey Jarvis » : seul le mot complet réveille Clovis (pas quand tu parles de lui). « Jarvis » seul : plus simple, plus de faux réveils." },
    { group: "wake", where: "server", key: "listen_mode", kind: "enum", label: "Mode d'écoute",
      choices: { continuous: "En continu", conditional: "Sous conditions", on_demand: "À la demande" },
      hint: "En continu : le micro de veille reste ouvert pour le mot d'éveil. Sous conditions : il ne s'ouvre que téléphone allumé et déverrouillé ; sinon, seulement sur un geste. À la demande : pas de mot d'éveil, le micro ne s'ouvre que sur le bouton, le widget ou l'appui long ; Clovis reste actif pour tes messages. L'écoute d'un appel se règle à part, dans Écoute." },
    { group: "memory", where: "server", key: "memory_mode", kind: "enum", label: "Mémoire des sujets", choices: ON_OFF,
      hint: "Clovis retient de quoi on parle et reprend le fil, même après un redémarrage." },
    { group: "memory", where: "server", key: "memory_days", kind: "int", label: "Durée de la mémoire", unit: "jours" },
    { group: "memory", where: "server", key: "journal_mode", kind: "enum", label: "Journal des conversations", choices: ON_OFF },
    { group: "memory", where: "server", key: "journal_raw_days", kind: "int", label: "Détail lisible d'un sujet traité", unit: "jours",
      hint: "Ensuite, seul le résumé du sujet reste dans le journal." },
    { group: "memory", where: "server", key: "journal_days", kind: "int", label: "Durée de conservation du journal", unit: "jours" },
    { group: "memory", where: "server", key: "notes_mode", kind: "enum", label: "Notes et listes", choices: ON_OFF,
      hint: "Clovis garde tes notes et tes listes sur le téléphone, seulement quand tu le lui demandes." },
    { group: "memory", where: "server", key: "reminders_mode", kind: "enum", label: "Rappels à l'heure", choices: ON_OFF,
      hint: "Quand tu demandes un rappel avec une heure, Clovis te le dit vers cette heure (pas à la seconde près : il se tait si ton téléphone est en silencieux), sinon à ta prochaine demande." },
    { group: "memory", where: "server", key: "memory_open_hours", kind: "int", label: "Oubli des sujets en cours", unit: "heures",
      hint: "Un sujet resté en suspens plus longtemps n'est plus rappelé à Clovis (il peut le retrouver en cherchant)." },
    { group: "topo", where: "server", key: "topo_mode", kind: "bool", label: "Topo du matin",
      hint: "Clovis te lit un topo audio à ton premier déverrouillage, avant midi, et jamais celui de la veille. Il vient de Clovis si « Topo fabriqué par Clovis » est allumé ; sinon il vient de ton PC, qui le dépose chaque matin dans le dossier « Clovis-topo » de ton Drive. Le topo du PC reste sur ton téléphone : il n'est jamais envoyé ailleurs ni au modèle." },
    { group: "topo", where: "server", key: "topo_auto", kind: "bool", label: "Topo fabriqué par Clovis",
      hint: "Chaque matin, sans PC ni écran, Clovis écrit un topo à deux voix avec ton modèle, le fait dire par les voix de Google (Gemini) et le garde sur ton téléphone. Il faut une clé Gemini (Réglages, Modèle et clé). Sans facturation, Google ne peut rien te demander, dans une limite par jour qu'il ne publie pas ; avec facturation, environ 0,18 $ par topo de 13 minutes (0,36 $ dès janvier 2027), 0,60 $ par jour et 12 $ par mois au plus. Partent à ton modèle et à Google : agenda, tâches, météo et lettres d'information, sujets sensibles retirés ; jamais tes mails personnels.",
      showIf: (v) => v.topo_mode === "on" },
    { group: "topo", where: "server", key: "topo_format", kind: "enum", label: "Forme du topo",
      choices: { analyse: "Analyse à deux voix", briefing: "Briefing à une voix", critique: "Critique", debat: "Débat" },
      showIf: (v) => v.topo_mode === "on" && v.topo_auto === "on" },
    { group: "topo", where: "server", key: "topo_length", kind: "enum", label: "Durée du topo",
      choices: { court: "Court", defaut: "Normal", long: "Long" },
      showIf: (v) => v.topo_mode === "on" && v.topo_auto === "on" },
    { group: "topo", where: "server", key: "topo_news_topics", kind: "list", allowEmpty: true,
      label: t("set_topo_news_h"), names: TOPO_NEWS_LABELS,
      hint: t("set_topo_news_hint"),
      showIf: (v) => v.topo_mode === "on" },
    { group: "topo", where: "server", key: "drive_mode", kind: "bool", label: "Lire mon Google Drive",
      hint: "Clovis cherche et lit un document de ton Drive quand tu le demandes. Accès à ajouter dans Connexions." },
    { group: "topo", where: "server", key: "topo_quiet_ask", kind: "enum", label: "Téléphone en silencieux ou Ne pas déranger",
      choices: { oui: "Poser la question « Monsieur ? »", non: "Seulement une notification discrète" },
      hint: "Jamais de lecture automatique en silencieux, pendant un appel, quand une autre appli joue du son ou quand le volume média est à zéro.",
      showIf: (v) => v.topo_mode === "on" },
    { group: "topo", where: "server", key: "topo_vibrate", kind: "enum", label: "Téléphone en vibreur",
      choices: { demande: "Comme le silencieux : demander d'abord", joue: "Lire quand même" },
      showIf: (v) => v.topo_mode === "on" },
    { group: "topo", where: "server", key: "topo_locked_voice", kind: "enum", label: "Topo à la voix, téléphone verrouillé",
      choices: { voix_reconnue: "Seulement si ma voix est reconnue", jamais: "Jamais : déverrouiller d'abord", toujours: "Toujours, sans contrôle de voix" },
      hint: "Quand tu demandes ton topo à la voix (« bonjour », « mon topo », « parle ») téléphone verrouillé. « Seulement si ma voix est reconnue » exige que le contrôle de voix de l'app soit allumé et t'ait reconnu pour cette demande. « Toujours » lit ton topo à toute personne qui parle près du téléphone : à choisir en connaissance de cause. Le bouton « Écouter » de la notification demande toujours de déverrouiller.",
      showIf: (v) => v.topo_mode === "on" },
    { group: "copilot", where: "server", key: "copilot_locked_voice", kind: "enum", label: "Lire un message téléphone verrouillé",
      choices: { toujours: "Toujours", voix_reconnue: "Si ma voix est reconnue", jamais: "Jamais" },
      hint: "« Si ma voix est reconnue » demande le contrôle de la voix allumé et appris. Il évite qu'une autre voix ou un bruit lance la lecture ; il n'arrête pas quelqu'un qui imite ta voix ou passe un enregistrement. Sinon, rien n'est lu tant que le téléphone est verrouillé : le message reste en attente." },
    { group: "actions", where: "server", key: "action_mode", kind: "enum", label: "Limite d'actions par demande",
      choices: { auto: "Adaptée à la demande", fixe: "Limite fixe" },
      hint: "Adaptée : Clovis estime lui-même le nombre d'actions dont la tâche a besoin et peut le réviser ; elles sont accordées tant qu'il progresse. Dans les deux modes, Clovis s'arrête s'il tourne en rond." },
    { group: "actions", where: "server", key: "action_fixed", kind: "int", label: "Limite fixe", unit: "actions",
      showIf: (v) => v.action_mode === "fixe" },
    { group: "actions", where: "server", key: "action_ceiling", kind: "int", label: "Plafond absolu", unit: "actions",
      hint: "Au plafond, Clovis demande s'il doit continuer.", showIf: (v) => v.action_mode !== "fixe" },
    { group: "copilot", where: "server", key: "copilot_apps", kind: "list", label: "Applis surveillées",
      names: APP_LABELS, hideIfServerHas: "notif_levels",
      hint: "Seules ces applis déclenchent le copilote ; jeux et mises à jour sont toujours ignorés." },
    { group: "copilot", where: "server", key: "copilot_cross", kind: "enum", label: "Croiser les canaux d'une même personne",
      choices: ON_OFF, hint: "Relie SMS, appels et messageries : « as-tu reçu mon SMS ? » reçu sur WhatsApp est compris." },
    { group: "copilot", where: "server", key: "copilot_ask_window_s", kind: "int", label: "Délai pour poser la question", unit: "secondes",
      hint: "Passé ce délai après l'arrivée du message, Clovis ne te questionne plus ; le dossier reste lisible sur demande." },
    { group: "assistant", where: "server", key: "ui_lang", kind: "enum", label: t("settings_language"), choices: { auto: t("lang_auto"), en: "English", fr: "Français", es: "Español", "pt-BR": "Português (Brasil)", hi: "हिन्दी", id: "Bahasa Indonesia", "zh-CN": "简体中文", ru: "Русский", de: "Deutsch", ja: "日本語" },
      hint: t("settings_language_hint") },
    { group: "assistant", where: "server", key: "address_form", kind: "enum", label: "Forme d'adresse", choices: { monsieur: "Monsieur", madame: "Madame", aucune: "Aucune" },
      hint: "Monsieur : « Monsieur ? Êtes-vous présent ? ». Madame : « Madame ? Êtes-vous présente ? ». Aucune : « Vous êtes là ? »." },
    { group: "copilot", where: "server", key: "copilot_proposals", kind: "enum", label: "Propositions de réponse",
      choices: { sur_demande: "Sur demande", d_office: "D'office" },
      hint: "Sur demande : Clovis explique puis te demande ce que tu veux faire. D'office : il propose aussi une réponse toute prête." },
    { group: "copilot", where: "server", key: "reply_when_locked", kind: "enum", label: "Répondre téléphone verrouillé (par la notification)",
      choices: ON_OFF, hint: "Activé : ta réponse dictée part par l'action « Répondre » de la notification, sans déverrouiller. Coupé : Clovis te demande de déverrouiller." },
    { group: "copilot", where: "server", key: "reply_auto_channel", kind: "enum", label: "Répondre par l'appli du dernier message reçu",
      choices: ON_OFF, hint: "Activé : « réponds à Paul que… » utilise l'appli par laquelle Paul t'a écrit, sans te redemander." },
    { group: "copilot", where: "server", key: "reply_channel_hours", kind: "int", label: "Message reçu récent : moins de", unit: "heures",
      hint: "Au-delà, Clovis prend le dernier canal utilisé avec la personne, ou te pose une question.",
      showIf: (v) => v.reply_auto_channel !== "off" },
    { group: "assistant", where: "app", key: "address_form", kind: "enum", label: "Forme d'adresse", choices: { monsieur: "Monsieur", madame: "Madame", aucune: "Aucune" },
      onlyIfNoServerField: true,
      hint: "Monsieur : « Monsieur ? Êtes-vous présent ? ». Madame : « Madame ? Êtes-vous présente ? ». Aucune : « Vous êtes là ? »." },
    { group: "assistant", where: "server", key: "home_country", kind: "enum", label: "Pays de l'utilisateur",
      choices: { 32: "Belgique (+32)", 33: "France (+33)", 41: "Suisse (+41)", 352: "Luxembourg (+352)", 31: "Pays-Bas (+31)",
        49: "Allemagne (+49)", 44: "Royaume-Uni (+44)", 34: "Espagne (+34)", 39: "Italie (+39)", 1: "États-Unis / Canada (+1)",
        212: "Maroc (+212)", 213: "Algérie (+213)", 216: "Tunisie (+216)", 961: "Liban (+961)" },
      hint: "Sert à reconnaître un numéro local : un 0475… est lu comme +32 475… en Belgique." },
    { group: "actions", where: "server", key: "phone_backend", kind: "enum", label: "Moteur du téléphone",
      choices: { termux: "Termux et Portal (actuel)", app: "Application Clovis" },
      hint: "Choisit ce qui pilote le téléphone : Termux et Portal (actuel) ou l'application Clovis elle-même." },
    { group: "copilot", where: "app", key: "copilot_per_hour", kind: "int", label: "Questions spontanées par heure, au plus", unit: "par heure" },
    { group: "actions", where: "server", key: "wait_timeout_s", kind: "int", label: "Abandonner une demande sans réponse après", unit: "secondes", },
    { group: "actions", where: "server", key: "gesture_wait_ms", kind: "int", label: "Attente après un geste", unit: "millisecondes", hint: "Temps laissé à l'écran pour changer avant que Clovis le relise. 800 par défaut ; plus court va plus vite mais peut relire un écran pas encore à jour." },
    { group: "actions", where: "server", key: "server_wakelock", kind: "enum", label: "Garder le serveur éveillé (secours)",
      choices: ON_OFF, hint: "Secours si le téléphone laisse dormir le serveur : le garde éveillé, au prix de la batterie. Coupé par défaut." },
    { group: "actions", where: "server", key: "media_phrases", kind: "bool", label: "Phrases courtes de musique et de lampe",
      hint: "Dire seulement « suivant », « pause », « monte le son » ou « allume la lampe » : c'est fait tout de suite, sans passer par le modèle, quand une musique joue (la lampe, toujours). Coupé : ces phrases vont au modèle comme les autres." },
    { group: "actions", where: "server", key: "media_app", kind: "text", label: "App de musique par défaut",
      hint: "Nom du paquet Android de l'app où lancer une recherche musicale. Par défaut, YouTube Music." },
    { group: "actions", where: "server", key: "volume_step", kind: "int", label: "Pas du volume", unit: "crans",
      hint: "« Monte le son » et « baisse le son » changent le volume de ce nombre de crans (1 à 5)." },
    { group: "actions", where: "server", key: "volume_ring_zero", kind: "enum", label: "Sonnerie et alarme à zéro",
      choices: { refuse: "Jamais à zéro : je le dis", allow: "Zéro permis" },
      hint: "Par défaut, la sonnerie et l'alarme ne passent jamais à zéro sans que tu le saches : elles restent au plus bas. Le média peut toujours aller à zéro." },
    { group: "actions", where: "server", key: "clock_skip_ui", kind: "bool", label: "Minuteur et alarme sans ouvrir l'Horloge",
      hint: "Activé : le minuteur ou l'alarme démarre sans rien afficher. Coupé : l'app Horloge s'ouvre pour que tu valides." },
    { group: "actions", where: "server", key: "maps_mode", kind: "enum", label: "Guidage : moyen par défaut",
      choices: { d: "En voiture", w: "À pied", b: "À vélo", l: "En deux-roues" },
      hint: "Utilisé quand ta demande ne dit pas comment tu te déplaces." },
    { group: "actions", where: "server", key: "routine_bonjour", kind: "bool", label: "Routine « bonjour »",
      hint: "Dire seulement « bonjour » (ou « salut ») : Clovis te salue selon l'heure puis lance ton topo du jour. Coupé : « bonjour » est traité comme n'importe quelle demande.",
      showIf: (v) => v.topo_mode === "on" },
    { group: "actions", where: "server", key: "routines_mode", kind: "bool", label: "Routines",
      hint: "Phrases entières qui lancent une suite de gestes simples, sans passer par le modèle. Seule « bonjour » est allumée d'office : les autres s'allument à la voix (« allume la routine bonne nuit », « allume la routine je pars »). Coupé : ces phrases sont traitées comme n'importe quelle demande." },
    { group: "wake", where: "app", key: "assist_stops_speech", kind: "bool",
      label: "Appui long sur le bouton d'alimentation : faire taire Clovis quand il parle", },
    { group: "actions", where: "app", key: "hide_confirm_when_locked", kind: "bool", label: "Masquer la carte d'accord quand le téléphone est verrouillé", hint: "Verrouillé, la carte n'affiche qu'un texte neutre, sans le détail ni les boutons Oui et Non. Déverrouille ton téléphone pour la voir en entier et répondre." },
    { group: "wake", where: "app", key: "phrase_end_patience", kind: "enum", label: "Patience de fin de phrase",
      choices: { courte: "Courte", normale: "Normale", longue: "Longue" },
      hint: "Silence que Clovis attend après ta dernière parole avant de considérer ta phrase finie. Normale : environ une seconde. Longue : si tu fais des pauses en parlant." },
    { group: "wake", where: "app", key: "dictation_lang_guard", kind: "bool", label: "Garde de langue de la dictée", hint: "Si la dictée haute précision rend de l'anglais pour une demande dite en français, Clovis prend le texte de la dictée française de secours. Limite connue : un message dicté en anglais dans une demande française (« réponds à Mike : yes I can do it ») peut aussi basculer ; coupe la garde si cela t'arrive." },
    { group: "wake", where: "app", into: "speaker", key: "speaker_check", kind: "bool", label: "Vérifier que c'est ma voix",
      refusal: "Apprends d'abord ta voix (bouton juste en dessous) : sans empreinte, la vérification ne peut pas s'allumer.",
      hint: "Une commande dite par une autre voix n'est pas exécutée : Clovis répond qu'il ne reconnaît pas ta voix (sauf bouton micro, téléphone déverrouillé). Le « parle » du copilote est aussi contrôlé. Ne protège ni d'un enregistrement rejoué ni d'une voix clonée." },
    { group: "copilot", where: "app", key: "quiet_vibrate", kind: "bool", label: "Silence en vibreur et en silencieux",
      hint: "Coupé : le copilote parle aussi en vibreur. Ne pas déranger et appel en cours : toujours silence." },
    { group: "voice", where: "app", key: "voice_stream", kind: "enum", label: "Volume de la voix de Clovis",
      choices: { ring: "Comme la sonnerie", notification: "Comme les notifications", alarm: "Comme les alarmes", media: "Comme le multimédia (avant la 1.45)" },
      hint: "Le curseur Appels ne sert que pendant un appel. Garde le curseur Sonnerie haut : Clovis parle dessus. Une réponse privée sort plus fort ; avec un casque, Clovis reste sur le casque. En silencieux, en vibreur ou en Ne pas déranger, Clovis repasse sur le multimédia, sauf avec « Comme les alarmes », tant que les alarmes restent permises.",
      extra: () => withName(voiceLevelsText(nativeJson("getVoiceVolumes", null))) },
    { group: "listen", where: "server", key: "mute_listen", kind: "bool", label: "Écouter en silence",
      hint: "Clovis transcrit sans parler et ne garde aucun son. Il n'écoute que si tu le lui demandes, ou seul à chaque appel d'une appli cochée si tu actives la case « Activer par défaut »." },
    { group: "listen", where: "server", key: "mute_listen_start", kind: "enum", label: "Démarrage", heading: "Dans la pièce",
      choices: { bouton_voix: "Bouton ou voix", bouton: "Bouton seulement" },
      hint: "Pendant un appel, l'écoute ne démarre que par « Transcrire » au début de l'appel, par la notification « J'ai prévenu, écouter », ou seule si la case « Activer par défaut » est cochée.",
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_beep", kind: "bool", label: "Bip au début et à la fin",
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_apps", kind: "list", label: "Applis où transcrire (à l'essai)", heading: "Appels",
      names: LISTEN_APP_LABELS, allowEmpty: true,
      hint: "Aucune appli cochée : Clovis ne propose jamais de transcrire un appel.",
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_auto", kind: "bool", label: "Activer par défaut",
      hint: "Plus de question : à chaque appel d'une appli cochée, Clovis transcrit dès que tu décroches. Un rond orange en haut pendant la sonnerie, puis un contour orange autour du point vert du micro. Pour arrêter : la notification d'écoute. Préviens toujours ton interlocuteur.",
      extra: (v) => (Array.isArray(v.mute_listen_apps) && v.mute_listen_apps.length === 0 ? "Coche au moins une appli." : ""),
      after: "Sans l'accessibilité de Clovis, les appels ne sont pas transcrits.",
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_max_min", kind: "int", label: "Durée maximale", unit: "minutes", heading: "Analyse",
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_silence_min", kind: "int", label: "Arrêt après un silence de", unit: "minutes",
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "listen_auto_actions", kind: "enum", label: "Actions d'office après un appel",
      choices: { safe: "Notes, listes, rappels, minuteurs, agenda", off: "Jamais, toujours me demander" },
      hint: "Après un appel entendu des deux côtés (haut-parleur), Clovis range la note, lance le minuteur ou ajoute l'événement à l'agenda sans te demander, le dit en une phrase et te laisse 60 secondes pour annuler (« annule » ou le bouton). Envoyer un mail, payer ou supprimer : toujours une carte.",
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_keep", kind: "enum", label: "Ce qui est gardé",
      choices: { acceptees: "Les propositions acceptées", resume_7j: "Aussi le résumé, 7 jours" },
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_llm_provider", kind: "enum", label: "Fournisseur de l'analyse",
      choices: { deepseek: "DeepSeek", anthropic: "Claude (Anthropic)", mistral: "Mistral", gemini: "Gemini", openai: "OpenAI",
        groq: "Groq", openrouter: "OpenRouter", custom: "Autre fournisseur" },
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_llm_model", kind: "text", label: "Modèle",
      hint: "Vide : le modèle par défaut du fournisseur.",
      after: "Langues : 25 langues d'Europe, choisies toutes seules. L'arabe et les langues hors d'Europe ne sont pas transcrites.",
      showIf: (v) => v.mute_listen === "on" },
  ];
  // voice-pure:begin
  // 1.45 : sur quel volume Clovis parle maintenant. Entrée : la réponse de ClovisNative.getVoiceVolumes(), déjà décodée
  // (nombres et codes fermés). Rend la ligne affichée sous le réglage, ou "" : méthode absente (app plus ancienne),
  // JSON illisible ou hors contrat. La page n'écrit aucun volume.
  const VOICE_STREAMS = { ring: "Sonnerie", notification: "Notifications", alarm: "Alarmes", media: "Multimédia" };
  const VOICE_REASONS = ["choix", "silencieux", "vibreur", "npd", "npd_alarme", "appel", "casque", "zero", "media"];
  const VOICE_FALLBACKS = { silencieux: "En silencieux maintenant", vibreur: "En vibreur maintenant",
    npd: "Ne pas déranger activé maintenant", npd_alarme: "Ne pas déranger activé maintenant",
    appel: "Appel en cours ou entrant maintenant", casque: "Casque ou appareil Bluetooth relié maintenant",
    zero: "Ce volume est à zéro ou coupé maintenant" };
  function voiceLevelsText(info) {
    const own = (table, key) => typeof key === "string" && Object.prototype.hasOwnProperty.call(table, key);
    if (!info || typeof info !== "object" || !own(VOICE_STREAMS, info.choice) || !own(VOICE_STREAMS, info.final)) return "";
    if (!VOICE_REASONS.includes(info.reason) || !info.levels || typeof info.levels !== "object") return "";
    const fallback = info.final !== info.choice;
    if (fallback && (info.final !== "media" || !own(VOICE_FALLBACKS, info.reason))) return "";
    const shown = info.choice === "media" ? ["media"] : [info.choice, "media"];
    const said = {};
    for (const stream of shown) {
      const level = own(info.levels, stream) ? info.levels[stream] : null;
      if (!level || !Number.isInteger(level.now) || !Number.isInteger(level.max)) return "";
      if (level.now < 0 || level.max < 1 || level.now > level.max) return "";
      said[stream] = level.now + " sur " + level.max;
    }
    const parts = shown.map((stream) => VOICE_STREAMS[stream] + " : " + said[stream] + ".");
    if (fallback) parts.push(VOICE_FALLBACKS[info.reason] + " : Clovis parle sur le multimédia (" + said.media + ").");
    if (info.levels[info.final].now <= 1) parts.push("Clovis sera à peine audible : monte ce volume.");
    return parts.join(" ");
  }
  // voice-pure:end
  let serverSettings = null, serverSchema = null, appSettings = null, serverVersion = null;
  const appBridge = () => !!native && typeof native.getAppSettings === "function" && typeof native.setAppSetting === "function";

  function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  }
  const currentOf = (def) => (def.where === "app" ? appSettings : serverSettings)[def.key];
  function specOf(def) {
    if (def.where === "server") return serverSchema ? serverSchema[def.key] : undefined;
    const schema = (appSettings && appSettings.schema) || {};
    return schema[def.key] || (def.key === "copilot_per_hour" ? { min: 1, max: 20 } : {});
  }
  // Mot d'éveil : le nom que l'app écoute ; ailleurs, le nom de l'assistant.
  const nameOf = (def) => (def.group === "wake" ? wakeName : assistantName);
  function showError(node, message) { node.textContent = message || ""; node.hidden = !message; }

  async function writeSetting(def, value) {
    if (def.where === "app") {
      const before = appSettings ? appSettings[def.key] : undefined;
      if (nativeCall("setAppSetting", def.key, String(value)) !== true) throw new Error(def.refusal || "Réglage refusé par l'application.");
      appSettings = Object.assign({}, appSettings, { [def.key]: value });
      if (def.key === "wake_phrase") {
        applyWakePhrase(value);
        // Le serveur cite le mot d'éveil (prompt, question du copilote) : wake_form suit, sinon l'app revient en arrière.
        try { await writeWakeForm(String(value)); }
        catch (error) {
          if (before !== undefined && nativeCall("setAppSetting", "wake_phrase", String(before)) === true) {
            appSettings = Object.assign({}, appSettings, { wake_phrase: before }); applyWakePhrase(before);
          }
          throw new Error(error.message === "unpaired" ? unpaired() : assistantName + " ne répond pas : mot d'éveil non enregistré.");
        }
      }
      return;
    }
    let data;
    try { data = await api("/api/config", { [def.key]: value }); }
    catch (error) { throw new Error(error.message === "unpaired" ? unpaired() : assistantName + " ne répond pas : réglage non enregistré."); }
    if (data.error) throw new Error(String(data.error));
    const saved = data.settings || { [def.key]: data[def.key] !== undefined ? data[def.key] : value };
    serverSettings = Object.assign({}, serverSettings, saved);
    // La forme d'adresse vit aux deux endroits : le serveur (textes) et l'app (question dite à voix haute).
    if (def.key === "address_form" && appBridge() && appSettings && appSettings.address_form !== undefined) {
      const form = saved.address_form !== undefined ? saved.address_form : value;
      if (nativeCall("setAppSetting", "address_form", String(form)) !== true) throw new Error("Réglage refusé par l'application.");
      appSettings = Object.assign({}, appSettings, { address_form: form });
    }
    if (def.key === "ui_lang") { const asked = String(saved.ui_lang || value); window.clovisI18n.reload(asked === "auto" ? "" : asked); return; }   // la langue résolue est relue au rechargement
    if (def.key.indexOf("mute_listen") === 0 || def.key === "listen_mode") listenSettingsSaved();
    if (def.key === "topo_auto" || def.key === "topo_mode") topoLoad();   // 1.84 : le bouton de rangement et l'état suivent tout de suite
    if (saved.confirm_mode) confirmMode = saved.confirm_mode;
    if (saved.follow_up_mode) followUpMode = saved.follow_up_mode;
    if (saved.copilot) copilotMode = saved.copilot;
  }

  // wake_phrase de l'app (« hey » / « nom ») vers wake_form du serveur (« hey_name » / « name ») ; ancien serveur : rien.
  async function writeWakeForm(phrase) {
    const form = WAKE_FORM_OF[phrase];
    if (!form || !serverSchema || !serverSchema.wake_form || (serverSettings && serverSettings.wake_form === form)) return;
    const data = await api("/api/config", { wake_form: form });
    if (!data || data.error) throw new Error(data && data.error ? String(data.error) : "réglage refusé");
    serverSettings = Object.assign({}, serverSettings, data.settings || { wake_form: form });
  }

  // Écrit puis, si le serveur refuse, affiche l'erreur et remet l'ancienne valeur ; sinon redessine (champs conditionnels).
  async function commit(def, value, errorNode, revert) {
    showError(errorNode, "");
    try { await writeSetting(def, value); }
    catch (error) { showError(errorNode, error.message); revert(); return; }
    renderSettings();
  }

  function buildEnum(def, box, errorNode) {
    const spec = specOf(def) || {};
    const id = "set-" + def.key;
    const label = el("label", "", withName(def.label, nameOf(def))); label.htmlFor = id;
    const select = el("select"); select.id = id;
    const values = (spec.values && spec.values.length ? spec.values : Object.keys(def.choices || {}));
    for (const value of values) {
      const option = el("option", "", withName((def.choices && def.choices[value]) || value, nameOf(def)));
      option.value = value; select.appendChild(option);
    }
    const before = String(currentOf(def));
    select.value = before;
    const numeric = typeof currentOf(def) === "number";
    select.onchange = () => commit(def, numeric ? Number(select.value) : select.value, errorNode, () => { select.value = String(currentOf(def)); });
    box.append(label, select);
  }

  function buildInt(def, box, errorNode) {
    const spec = specOf(def) || {};
    const bounds = spec.min !== undefined && spec.max !== undefined ? " (" + spec.min + " à " + spec.max + " " + (def.unit || "") + ")" : "";
    const id = "set-" + def.key;
    const label = el("label", "", withName(def.label, nameOf(def)) + bounds); label.htmlFor = id;
    const input = el("input"); input.id = id; input.type = "number"; input.step = "1"; input.inputMode = "numeric";
    if (spec.min !== undefined) input.min = String(spec.min);
    if (spec.max !== undefined) input.max = String(spec.max);
    input.value = String(currentOf(def));
    input.onchange = () => {
      const raw = input.value.trim();
      const value = /^-?[0-9]+$/.test(raw) ? Number(raw) : NaN;
      const outside = !Number.isInteger(value) || (spec.min !== undefined && value < spec.min) || (spec.max !== undefined && value > spec.max);
      if (outside) {
        showError(errorNode, def.key + " doit être un entier de " + spec.min + " à " + spec.max);
        input.value = String(currentOf(def));
        return;
      }
      commit(def, value, errorNode, () => { input.value = String(currentOf(def)); });
    };
    box.append(label, input);
  }

  // Réglage de l'app : vrai / faux. Réglage du serveur : "on" / "off" (valeurs de config.json).
  function buildBool(def, box, errorNode) {
    const server = def.where === "server";
    const isOn = () => (server ? currentOf(def) === "on" : currentOf(def) === true);
    const row = el("div", "check");
    const text = el("span", "", withName(def.label, nameOf(def)));
    const input = el("input"); input.type = "checkbox"; input.id = "set-" + def.key; input.checked = isOn();
    input.setAttribute("aria-label", text.textContent);
    input.onchange = () => commit(def, server ? (input.checked ? "on" : "off") : input.checked, errorNode, () => { input.checked = isOn(); });
    row.append(text, input); box.appendChild(row);
  }

  function buildText(def, box, errorNode) {
    const spec = specOf(def) || {};
    const id = "set-" + def.key;
    const label = el("label", "", withName(def.label, nameOf(def))); label.htmlFor = id;
    const input = el("input"); input.id = id; input.type = "text"; input.autocomplete = "off"; input.spellcheck = false;
    input.setAttribute("autocapitalize", "off");
    if (spec.max !== undefined) input.maxLength = spec.max;
    const shown = () => String(currentOf(def) === undefined || currentOf(def) === null ? "" : currentOf(def));
    input.value = shown();
    input.onchange = () => commit(def, input.value.trim(), errorNode, () => { input.value = shown(); });
    box.append(label, input);
  }

  function buildList(def, box, errorNode) {
    const spec = specOf(def) || {};
    box.appendChild(el("label", "", withName(def.label, nameOf(def))));
    const chosen = new Set(currentOf(def) || []);
    const inputs = [];
    for (const pkg of (spec.choices || [])) {
      const row = el("div", "check");
      const input = el("input"); input.type = "checkbox"; input.value = pkg; input.checked = chosen.has(pkg);
      row.append(el("span", "", def.names[pkg] || pkg), input);
      inputs.push(input); box.appendChild(row);
    }
    const restore = () => { const now = new Set(currentOf(def) || []); for (const input of inputs) input.checked = now.has(input.value); };
    for (const input of inputs) {
      input.onchange = () => {
        const picked = inputs.filter((other) => other.checked).map((other) => other.value);
        if (!picked.length && !def.allowEmpty) { showError(errorNode, "Garde au moins une appli (pour tout couper : interrupteur Copilote proactif)."); restore(); return; }
        commit(def, picked, errorNode, restore);
      };
    }
  }

  function fieldAvailable(def) {
    if (def.group === "listen" && !listenUsable()) return false;
    if (def.hideIfServerHas && serverSchema !== null && serverSchema[def.hideIfServerHas] !== undefined) return false;
    if (def.onlyIfNoServerField && serverSettings !== null && serverSchema !== null && serverSchema[def.key] !== undefined
      && serverSettings[def.key] !== undefined) return false;
    if (def.where === "app") return appSettings !== null && appBridge() && appSettings[def.key] !== undefined;
    return serverSettings !== null && serverSchema !== null && serverSchema[def.key] !== undefined && serverSettings[def.key] !== undefined;
  }

  // « Vérifier que c'est ma voix » : au-dessus de son bouton d'apprentissage ; boîte masquée (app sans l'apprentissage), dans Mot d'éveil.
  const speakerFieldHome = () => (typeof speakerBoxShown === "function" && speakerBoxShown() ? $("fields-speaker") : $("fields-wake"));
  function renderSettings() {
    const containers = { assistant: $("fields-assistant"), wake: $("fields-wake"), memory: $("fields-memory"),
      actions: $("fields-actions"), copilot: $("fields-copilot"), listen: $("fields-listen"),
      topo: $("fields-topo"), speaker: speakerFieldHome(),
      voice: document.querySelector('[data-fields="voice"]') };
    $("fields-speaker").replaceChildren();
    for (const container of Object.values(containers)) container.replaceChildren();
    renderListenSection();
    for (const def of FIELDS) {
      if (!fieldAvailable(def)) continue;
      if (def.showIf && !def.showIf(serverSettings || {})) continue;
      const box = el("div", "field");
      const errorNode = el("div", "hint field-error"); errorNode.hidden = true;
      ({ enum: buildEnum, int: buildInt, bool: buildBool, list: buildList, text: buildText })[def.kind](def, box, errorNode);
      if (def.hint) box.appendChild(el("div", "hint", withName(def.hint, nameOf(def))));
      const extra = def.extra ? def.extra(serverSettings || {}) : "";
      if (extra) box.appendChild(el("div", "hint", extra));
      if (def.after) box.appendChild(el("div", "hint", withName(def.after, nameOf(def))));
      box.appendChild(errorNode);
      const mount = containers[def.into || def.group];
      if (def.heading) mount.appendChild(el("h3", "", def.heading));
      mount.appendChild(box);
    }
    try { renderTopo(); } catch (error) { /* page pas encore prête : le bloc se dessine à l'ouverture */ }
    for (const [name, container] of Object.entries(containers)) {
      const group = $("grp-" + name);
      if (!group) continue;   // « speaker » : le réglage est monté dans la vue Mot d'éveil, sans groupe à lui
      if (name !== "copilot" && name !== "voice") group.hidden = container.childElementCount === 0 && (name !== "listen" || $("listen-missing").hidden);
    }
    renderLegacy();
    renderNotifsPane();
    renderLlm();
    renderStyleExamples();
    renderCategories();
    renderSummaries();
  }

