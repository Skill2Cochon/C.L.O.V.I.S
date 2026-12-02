  // Accueil v2 (cahier notes internes, 1.61) : trois écrans (Bonjour, Mon cerveau, Vous entendre), l'essai « Hey Jarvis »,
  // « Tout est déjà prêt » quand tout est en place, l'accueil réduit après une app remise à zéro, l'écran d'état sur 401.
  // Les anciens écrans (langue, voix, apparence, dictée, autorisations détaillées, PC, récapitulatif) vivent dans les Réglages,
  // dans « Ce que je sais faire » et dans les cartes du second accueil. Tous les textes vouvoient.
  const WORDS = 8, ALONE = 3, READING_S = 20, TRIAL_MS = 20000, WAKE_CHECK_MS = 3000, LOCK_MS = 50000, DROP_MS = 5000, TEST_WAIT_MS = 16000;
  const NAME_RE = /^[A-Za-zÀ-ÖØ-öø-ÿ]{2,20}$/, HTTPS_RE = /^https:\/\/[^\s/]+/i, REPLAY_MARK = "jarvisObReplay";
  // Ordre d'affichage = providers.DISPLAY_ORDER ; phrases = etudes-v2/fournisseurs.md §5 ; pages et modèles = providers.py.
  const PROVIDERS = [
    { id: "mistral", name: "Mistral", line: "Données en Europe, quelques € par mois.", country: "France", page: "https://console.mistral.ai/api-keys", model: "mistral-small-latest" },
    { id: "anthropic", name: "Claude", line: "Le plus fiable pour agir sur le téléphone, environ 1 à 2 € par mois ; serveurs aux USA.", country: "États-Unis", page: "https://platform.claude.com/settings/keys", model: "claude-haiku-5-5" },
    { id: "gemini", name: "Gemini", line: "Gratuit pour commencer avec un compte Google ; en gratuit, Google peut utiliser vos échanges.", country: "États-Unis", page: "https://aistudio.google.com/apikey", model: "gemini-flash-lite-latest" },
    { id: "deepseek", name: "DeepSeek", line: "Très peu cher et rapide ; vos demandes sont traitées en Chine.", country: "Chine", page: "https://platform.deepseek.com/api_keys", model: "deepseek-flash" },
    { id: "openai", name: "OpenAI", line: "Solide et connu, quelques € à 10 € par mois.", country: "États-Unis", page: "https://platform.openai.com/api-keys", model: "gpt-5-mini" },
    { id: "groq", name: "Groq", line: "Ultra-rapide et peu cher, mais il ne voit pas les images.", country: "États-Unis", page: "https://console.groq.com/keys", model: "openai/gpt-oss-120b" },
    { id: "openrouter", name: "OpenRouter", line: "Une seule clé pour tous les modèles ; pour les curieux.", country: "États-Unis", page: "https://openrouter.ai/settings/keys", model: "deepseek/deepseek-chat" },
    { id: "custom", name: "Autre (compatible OpenAI)", line: "Adresse du service à saisir ; prix et pays selon le service.", country: "selon le service", page: "", model: "" },
  ];
  // UNE table des états d'une clé (1.67) : chaque colonne est un texte affiché quelque part, mot pour mot.
  // result = ligne sous « Essayer la clé » des Réglages ; sentence = écran « Mon cerveau » ({p} = le fournisseur) ;
  // label = état de la clé enregistrée (vue « Modèle et clé ») ; short = sous-titre de la liste des Réglages.
  const KEY_TEXTS = {
    ok: { result: "Clé valide", sentence: "Clé valide.", label: "Fonctionne", short: "clé qui fonctionne" },
    bad_key: { result: "Clé refusée", sentence: "Clé refusée. Vérifiez-la.", label: "Refusée", short: "clé refusée" },
    no_credit: { result: "Crédit épuisé", sentence: "Ce compte n'a pas de crédit. Ajoutez-en chez {p}, puis réessayez.", label: "Plus de crédit", short: "plus de crédit" },
    rate: { result: "Trop de demandes", sentence: "Le service est saturé. Réessayez dans une minute.", label: "Trop de demandes", short: "trop de demandes" },
    bad_model: { result: "Modèle inconnu", sentence: "Modèle inconnu.", label: "Modèle inconnu", short: "modèle inconnu" },
    network: { result: "Pas de réseau", sentence: "Pas de réseau : je n'ai pas pu vérifier la clé. Continuez, ou réessayez avec du réseau.", label: "Pas de réseau", short: "pas de réseau" },
    no_key: { result: "Aucune clé enregistrée pour ce fournisseur", sentence: "Collez d'abord la clé." },
    untested: { label: "Pas encore testée", short: "clé pas encore testée" },
  };
  const keyView = (field) => Object.fromEntries(Object.entries(KEY_TEXTS).filter(([, t]) => t[field] !== undefined).map(([code, t]) => [code, t[field]]));
  const KEY_RESULTS = keyView("result");
  const KEY_STATES = keyView("sentence");
  const KEY_PASS = ["ok", "rate", "network"];
  const LISTEN = [
    { id: "continuous", name: "En continu" },
    { id: "conditional", name: "Seulement déverrouillé" },
    { id: "on_demand", name: "Seulement quand je touche" },
  ];
  // Les 12 accès de la spec §2.1, dans l'ordre ; « role » = phrase dite et affichée, mot pour mot. Le panneau Connexions les reprend.
  const PERMS = [
    { id: "mic", title: "Micro", role: "Pour vous entendre.", open: "Ouvrir la demande d'Android", req: true },
    { id: "post_notifications", title: "Notifications de l'app", role: "Pour rester actif et vous prévenir.", open: "Ouvrir la demande d'Android", req: true },
    { id: "notifications", title: "Accès aux notifications", role: "Pour lire et répondre à vos messages.", open: "Ouvrir « Accès aux notifications »" },
    { id: "accessibility", title: "Accessibilité", role: "Pour lire l'écran et agir dans les applis.", open: "Ouvrir « Accessibilité »" },
    { id: "restricted", title: "Paramètres restreints", role: "Android bloque cet accès pour les applis installées à la main ; il faut l'autoriser une fois.", open: "Ouvrir la fiche de l'app" },
    { id: "contacts", title: "Contacts", role: "Pour trouver qui appeler ou écrire.", open: "Ouvrir la demande d'Android" },
    { id: "assistant_role", title: "Assistant par défaut", role: "Pour m'ouvrir par un appui long, et pour qu'Android me confie appels et SMS.", open: "Ouvrir « Applis par défaut »" },
    { id: "call_log", title: "Journal d'appels", role: "Pour savoir qui a appelé.", open: "Ouvrir la demande d'Android", byRole: true },
    { id: "sms_read", title: "Lecture des SMS", role: "Pour lire vos SMS.", open: "Ouvrir la demande d'Android", byRole: true },
    { id: "sms_send", title: "Envoi de SMS", role: "Pour envoyer un SMS après votre accord.", open: "Ouvrir la demande d'Android", byRole: true },
    { id: "call", title: "Appels", role: "Pour passer un appel.", open: "Ouvrir la demande d'Android" },
    { id: "battery", title: "Batterie", role: "Pour qu'Android ne coupe pas l'écoute.", open: "Ouvrir la boîte « Batterie » d'Android" },
  ];
  const PASSAGE = "Le marché ouvre à sept heures. Je prends du pain, des pommes et le journal, puis je rentre par le parc en écoutant la radio.";
  const ICON_CHECK = '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3.5 8.5l3 3 6-7"/></svg>';
  const COUNTS = { a1: "1 sur 3", a2: "2 sur 3", a3: "3 sur 3", trial: "Essai", ready: "Accueil" };
  const DOT_SCREENS = ["a1", "a2", "a3", "trial"];

  let ctx = null, root = null, S = null, timers = [], lastLive = "", swallowUntil = 0, lockTimer = 0, releaseText = "";
  const $ = (sel) => root.querySelector(sel);
  const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
  const set = (patch) => { S = Object.assign({}, S, patch); };
  const later = (fn, ms) => { timers = timers.concat(setTimeout(fn, ms)); };
  const clearTimers = () => { timers.forEach((id) => { clearTimeout(id); clearInterval(id); }); timers = []; };
  const has = (name) => ctx.hasMethod(name);
  const nativeCall = (name, ...args) => ctx.nativeCall(name, ...args);
  const nativeJson = (name, fallback) => ctx.nativeJson(name, fallback);
  // Lecture / écriture de localStorage, partagées avec la page (catalog) : sans stockage, valeur de repli.
  // allowed (facultatif) : liste des valeurs permises ; hors liste, fallback. Écrire une valeur vide efface la clé.
  function readLocal(name, allowed, fallback) {
    try {
      const value = localStorage.getItem(name) || "";
      return Array.isArray(allowed) ? (allowed.includes(value) ? value : fallback) : value;
    } catch (error) { return Array.isArray(allowed) ? fallback : ""; }
  }
  function writeLocal(name, value) { try { if (value) localStorage.setItem(name, value); else localStorage.removeItem(name); } catch (error) { /* sans stockage */ } }
  // Les accès du téléphone, sous la forme {id: {granted, blocked}} (null : réponse absente ou illisible).
  function accessMap(data) {
    if (!data || !Array.isArray(data.items)) return null;
    const out = {};
    for (const item of data.items) if (item && typeof item.id === "string") out[item.id] = { granted: item.granted === true, blocked: item.blocked === true };
    return out;
  }
  // L'empreinte du mot d'éveil distingue-t-elle mal « Hey » de « Jarvis » seul ? readApp() = getAppSettings, lu seulement si besoin.
  function separationWeak(info, readApp) {
    if (info && typeof info.separation === "string" && info.separation) return info.separation === "faible";
    const app = typeof readApp === "function" ? readApp() : null;
    return !!app && app.voiceprint_separation === "faible";
  }

