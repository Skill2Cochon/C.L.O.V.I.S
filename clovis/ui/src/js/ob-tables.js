  const t = window.clovisI18n.t;   // textes : clovis/ui/src/i18n/<langue>.json (voir js/i18n-page.js)
  // Accueil v2 (cahier notes internes, 1.61) : trois écrans (Bonjour, Mon cerveau, Vous entendre), l'essai « Hey Jarvis »,
  // « Tout est déjà prêt » quand tout est en place, l'accueil réduit après une app remise à zéro, l'écran d'état sur 401.
  // Les anciens écrans (langue, voix, apparence, dictée, autorisations détaillées, PC, récapitulatif) vivent dans les Réglages,
  // dans « Ce que je sais faire » et dans les cartes du second accueil. Tous les textes vouvoient.
  const WORDS = 8, ALONE = 3, READING_S = 20, TRIAL_MS = 20000, WAKE_CHECK_MS = 3000, LOCK_MS = 50000, DROP_MS = 5000, TEST_WAIT_MS = 16000;
  const NAME_RE = /^[A-Za-zÀ-ÖØ-öø-ÿ]{2,20}$/, HTTPS_RE = /^https:\/\/[^\s/]+/i, REPLAY_MARK = "clovisObReplay";
  const LOCAL_BASE_RE = /^http:\/\/(?:127\.0\.0\.1|localhost):([1-9]\d{0,4})(?:\/[^\s?#]*)?$/i;
  const isLocalBase = (v) => { const m = LOCAL_BASE_RE.exec(v); if (!m) return false; const p = Number(m[1]); return p >= 1 && p <= 65535 && p !== 8765 && p !== 8766; };
  const validCustomBase = (v) => HTTPS_RE.test(v) || isLocalBase(v);
  const partialCustomBase = (v) => "https://".startsWith(v) || "http://127.0.0.1:".startsWith(v) || "http://localhost:".startsWith(v);
  // Ordre d'affichage = providers.DISPLAY_ORDER ; phrases = etudes-v2/fournisseurs.md §5 ; pages et modèles = providers.py.
  const PROVIDERS = [
    { id: "mistral", name: "Mistral", line: t("ob_prov_mistral_line"), country: t("ob_country_fr"), page: "https://console.mistral.ai/api-keys", model: "mistral-small-latest" },
    { id: "anthropic", name: "Claude", line: t("ob_prov_anthropic_line"), country: t("ob_country_us"), page: "https://platform.claude.com/settings/keys", model: "claude-haiku-5-5" },
    { id: "gemini", name: "Gemini", line: t("ob_prov_gemini_line"), country: t("ob_country_us"), page: "https://aistudio.google.com/apikey", model: "gemini-flash-lite-latest" },
    { id: "deepseek", name: "DeepSeek", line: t("ob_prov_deepseek_line"), country: t("ob_country_cn"), page: "https://platform.deepseek.com/api_keys", model: "deepseek-flash" },
    { id: "openai", name: "OpenAI", line: t("ob_prov_openai_line"), country: t("ob_country_us"), page: "https://platform.openai.com/api-keys", model: "gpt-5-mini" },
    { id: "groq", name: "Groq", line: t("ob_prov_groq_line"), country: t("ob_country_us"), page: "https://console.groq.com/keys", model: "openai/gpt-oss-120b" },
    { id: "openrouter", name: "OpenRouter", line: t("ob_prov_openrouter_line"), country: t("ob_country_us"), page: "https://openrouter.ai/settings/keys", model: "deepseek/deepseek-chat" },
    { id: "custom", name: t("ob_prov_custom_name"), line: t("ob_prov_custom_line"), country: t("ob_country_any"), page: "", model: "" },
  ];
  // UNE table des états d'une clé (1.67) : chaque colonne est un texte affiché quelque part, mot pour mot.
  // result = ligne sous « Essayer la clé » des Réglages ; sentence = écran « Mon cerveau » ({p} = le fournisseur) ;
  // label = état de la clé enregistrée (vue « Modèle et clé ») ; short = sous-titre de la liste des Réglages.
  const KEY_TEXTS = {
    ok: { result: t("ob_key_ok_result"), sentence: t("ob_key_ok_sentence"), label: t("ob_key_ok_label"), short: t("ob_key_ok_short") },
    bad_key: { result: t("ob_key_bad_key_result"), sentence: t("ob_key_bad_key_sentence"), label: t("ob_key_bad_key_label"), short: t("ob_key_bad_key_short") },
    no_credit: { result: t("ob_key_no_credit_result"), sentence: t("ob_key_no_credit_sentence"), label: t("ob_key_no_credit_label"), short: t("ob_key_no_credit_short") },
    rate: { result: t("ob_key_rate_result"), sentence: t("ob_key_rate_sentence"), label: t("ob_key_rate_label"), short: t("ob_key_rate_short") },
    bad_model: { result: t("ob_key_bad_model_result"), sentence: t("ob_key_bad_model_sentence"), label: t("ob_key_bad_model_label"), short: t("ob_key_bad_model_short") },
    network: { result: t("ob_key_network_result"), sentence: t("ob_key_network_sentence"), label: t("ob_key_network_label"), short: t("ob_key_network_short") },
    no_key: { result: t("ob_key_no_key_result"), sentence: t("ob_key_no_key_sentence") },
    untested: { label: t("ob_key_untested_label"), short: t("ob_key_untested_short") },
  };
  const keyView = (field) => Object.fromEntries(Object.entries(KEY_TEXTS).filter(([, t]) => t[field] !== undefined).map(([code, t]) => [code, t[field]]));
  const KEY_RESULTS = keyView("result");
  const KEY_STATES = keyView("sentence");
  const KEY_PASS = ["ok", "rate", "network"];
  const LISTEN = [
    { id: "continuous", name: t("ob_listen_continuous") },
    { id: "conditional", name: t("ob_listen_conditional") },
    { id: "on_demand", name: t("ob_listen_on_demand") },
  ];
  // Les 12 accès de la spec §2.1, dans l'ordre ; « role » = phrase dite et affichée, mot pour mot. Le panneau Connexions les reprend.
  const PERMS = [
    { id: "mic", title: t("ob_perm_mic_title"), role: t("ob_perm_mic_role"), open: t("ob_perm_open_request"), req: true },
    { id: "post_notifications", title: t("ob_perm_post_notifications_title"), role: t("ob_perm_post_notifications_role"), open: t("ob_perm_open_request"), req: true },
    { id: "notifications", title: t("ob_perm_notifications_title"), role: t("ob_perm_notifications_role"), open: t("ob_perm_open_notifications") },
    { id: "accessibility", title: t("ob_perm_accessibility_title"), role: t("ob_perm_accessibility_role"), open: t("ob_perm_open_accessibility") },
    { id: "restricted", title: t("ob_perm_restricted_title"), role: t("ob_perm_restricted_role"), open: t("ob_perm_open_restricted") },
    { id: "contacts", title: t("ob_perm_contacts_title"), role: t("ob_perm_contacts_role"), open: t("ob_perm_open_request") },
    { id: "assistant_role", title: t("ob_perm_assistant_role_title"), role: t("ob_perm_assistant_role_role"), open: t("ob_perm_open_assistant_role") },
    { id: "call_log", title: t("ob_perm_call_log_title"), role: t("ob_perm_call_log_role"), open: t("ob_perm_open_request"), byRole: true },
    { id: "sms_read", title: t("ob_perm_sms_read_title"), role: t("ob_perm_sms_read_role"), open: t("ob_perm_open_request"), byRole: true },
    { id: "sms_send", title: t("ob_perm_sms_send_title"), role: t("ob_perm_sms_send_role"), open: t("ob_perm_open_request"), byRole: true },
    { id: "call", title: t("ob_perm_call_title"), role: t("ob_perm_call_role"), open: t("ob_perm_open_request") },
    { id: "battery", title: t("ob_perm_battery_title"), role: t("ob_perm_battery_role"), open: t("ob_perm_open_battery") },
  ];
  const PASSAGE = t("ob_passage");
  const ICON_CHECK = '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3.5 8.5l3 3 6-7"/></svg>';
  const COUNTS = { a1: t("ob_count_a1"), a2: t("ob_count_a2"), a3: t("ob_count_a3"), trial: t("ob_count_trial"), ready: t("ob_count_ready") };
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

