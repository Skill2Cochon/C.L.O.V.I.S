  // --- réglages : serveur (/api/settings, config.json) et app (getAppSettings), un seul menu.
  // Chaque champ lit sa valeur à l'ouverture et s'écrit à la modification ; une erreur du serveur s'affiche sous le champ.
  const APP_LABELS = {
    "com.whatsapp": "WhatsApp", "com.whatsapp.w4b": "WhatsApp Business", "com.google.android.apps.messaging": t("sf_001"),
    "org.telegram.messenger": "Telegram", "org.thoughtcrime.securesms": "Signal", "com.facebook.orca": "Messenger",
    "com.instagram.android": "Instagram", "com.google.android.gm": t("sf_002"),
  };
  const LISTEN_APP_LABELS = {
    "com.google.android.dialer": t("sf_003"), "com.whatsapp": "WhatsApp", "com.whatsapp.w4b": "WhatsApp Business",
    "com.discord": "Discord", "org.telegram.messenger": "Telegram", "org.thoughtcrime.securesms": "Signal", "com.facebook.orca": "Messenger",
  };
  const TOPO_NEWS_LABELS = {
    monde: t("topo_news_monde"), tech: t("topo_news_tech"), sante: t("topo_news_sante"),
    auto: t("topo_news_auto"), moto: t("topo_news_moto"), economie: t("topo_news_economie"),
    sport: t("topo_news_sport"), culture: t("topo_news_culture"),
  };
  const ON_OFF = { on: t("sf_004"), off: t("sf_005") };
  const FIELDS = [
    { group: "wake", where: "app", key: "wake_phrase", kind: "enum", label: t("sf_006"),
      choices: { hey: t("sf_007"), nom: t("sf_008") },
      hint: t("sf_009") },
    { group: "wake", where: "server", key: "listen_mode", kind: "enum", label: t("sf_010"),
      choices: { continuous: t("sf_011"), conditional: t("sf_012"), on_demand: t("sf_013") },
      hint: t("sf_014") },
    { group: "memory", where: "server", key: "memory_mode", kind: "enum", label: t("sf_015"), choices: ON_OFF,
      hint: t("sf_016") },
    { group: "memory", where: "server", key: "memory_days", kind: "int", label: t("sf_017"), unit: t("sf_018") },
    { group: "memory", where: "server", key: "journal_mode", kind: "enum", label: t("sf_019"), choices: ON_OFF },
    { group: "memory", where: "server", key: "journal_raw_days", kind: "int", label: t("sf_020"), unit: t("sf_018"),
      hint: t("sf_021") },
    { group: "memory", where: "server", key: "journal_days", kind: "int", label: t("sf_022"), unit: t("sf_018") },
    { group: "memory", where: "server", key: "notes_mode", kind: "enum", label: t("sf_023"), choices: ON_OFF,
      hint: t("sf_024") },
    { group: "memory", where: "server", key: "reminders_mode", kind: "enum", label: t("sf_025"), choices: ON_OFF,
      hint: t("sf_026") },
    { group: "memory", where: "server", key: "memory_open_hours", kind: "int", label: t("sf_027"), unit: t("sf_028"),
      hint: t("sf_029") },
    { group: "topo", where: "server", key: "topo_mode", kind: "bool", label: t("sf_030"),
      hint: t("sf_031") },
    { group: "topo", where: "server", key: "topo_auto", kind: "bool", label: t("sf_032"),
      hint: t("sf_033"),
      showIf: (v) => v.topo_mode === "on" },
    { group: "topo", where: "server", key: "topo_format", kind: "enum", label: t("sf_034"),
      choices: { analyse: t("sf_035"), briefing: t("sf_036"), critique: t("sf_037"), debat: t("sf_038") },
      showIf: (v) => v.topo_mode === "on" && v.topo_auto === "on" },
    { group: "topo", where: "server", key: "topo_length", kind: "enum", label: t("sf_039"),
      choices: { court: t("sf_040"), defaut: t("sf_041"), long: t("sf_042") },
      showIf: (v) => v.topo_mode === "on" && v.topo_auto === "on" },
    { group: "topo", where: "server", key: "topo_news_topics", kind: "list", allowEmpty: true,
      label: t("set_topo_news_h"), names: TOPO_NEWS_LABELS,
      hint: t("set_topo_news_hint"),
      showIf: (v) => v.topo_mode === "on" },
    { group: "topo", where: "server", key: "topo_news_queries", kind: "text", label: t("set_topo_queries_h"),
      hint: t("set_topo_queries_hint"),
      showIf: (v) => v.topo_mode === "on" },
    { group: "topo", where: "server", key: "topo_mails", kind: "bool", label: t("set_topo_mails_h"),
      hint: t("set_topo_mails_hint"),
      showIf: (v) => v.topo_mode === "on" },
    { group: "topo", where: "server", key: "drive_mode", kind: "bool", label: t("sf_043"),
      hint: t("sf_044") },
    { group: "topo", where: "server", key: "topo_quiet_ask", kind: "enum", label: t("sf_045"),
      choices: { oui: t("sf_046"), non: t("sf_047") },
      hint: t("sf_048"),
      showIf: (v) => v.topo_mode === "on" },
    { group: "topo", where: "server", key: "topo_vibrate", kind: "enum", label: t("sf_049"),
      choices: { demande: t("sf_050"), joue: t("sf_051") },
      showIf: (v) => v.topo_mode === "on" },
    { group: "topo", where: "server", key: "topo_locked_voice", kind: "enum", label: t("sf_052"),
      choices: { voix_reconnue: t("sf_053"), jamais: t("sf_054"), toujours: t("sf_055") },
      hint: t("sf_056"),
      showIf: (v) => v.topo_mode === "on" },
    { group: "copilot", where: "server", key: "copilot_locked_voice", kind: "enum", label: t("sf_057"),
      choices: { toujours: t("sf_058"), voix_reconnue: t("sf_059"), jamais: t("sf_060") },
      hint: t("sf_061") },
    { group: "actions", where: "server", key: "action_mode", kind: "enum", label: t("sf_062"),
      choices: { auto: t("sf_063"), fixe: t("sf_064") },
      hint: t("sf_065") },
    { group: "actions", where: "server", key: "action_fixed", kind: "int", label: t("sf_064"), unit: "actions",
      showIf: (v) => v.action_mode === "fixe" },
    { group: "actions", where: "server", key: "action_ceiling", kind: "int", label: t("sf_066"), unit: "actions",
      hint: t("sf_067"), showIf: (v) => v.action_mode !== "fixe" },
    { group: "copilot", where: "server", key: "copilot_apps", kind: "list", label: t("sf_068"),
      names: APP_LABELS, hideIfServerHas: "notif_levels",
      hint: t("sf_069") },
    { group: "copilot", where: "server", key: "copilot_cross", kind: "enum", label: t("sf_070"),
      choices: ON_OFF, hint: t("sf_071") },
    { group: "copilot", where: "server", key: "copilot_ask_window_s", kind: "int", label: t("sf_072"), unit: t("sf_073"),
      hint: t("sf_074") },
    { group: "assistant", where: "server", key: "ui_lang", kind: "enum", label: t("settings_language"), choices: { auto: t("lang_auto"), en: "English", fr: "Français", es: "Español", "pt-BR": "Português (Brasil)", hi: "हिन्दी", id: "Bahasa Indonesia", "zh-CN": "简体中文", ru: "Русский", de: "Deutsch", ja: "日本語" },
      hint: t("settings_language_hint") },
    { group: "assistant", where: "server", key: "address_form", kind: "enum", label: t("sf_075"), choices: { monsieur: t("sf_076"), madame: t("sf_077"), aucune: t("sf_078") },
      hint: t("sf_079") },
    { group: "copilot", where: "server", key: "copilot_proposals", kind: "enum", label: t("sf_080"),
      choices: { sur_demande: t("sf_081"), d_office: t("sf_082") },
      hint: t("sf_083") },
    { group: "copilot", where: "server", key: "reply_when_locked", kind: "enum", label: t("sf_084"),
      choices: ON_OFF, hint: t("sf_085") },
    { group: "copilot", where: "server", key: "reply_auto_channel", kind: "enum", label: t("sf_086"),
      choices: ON_OFF, hint: t("sf_087") },
    { group: "copilot", where: "server", key: "reply_channel_hours", kind: "int", label: t("sf_088"), unit: t("sf_028"),
      hint: t("sf_089"),
      showIf: (v) => v.reply_auto_channel !== "off" },
    { group: "assistant", where: "app", key: "address_form", kind: "enum", label: t("sf_075"), choices: { monsieur: t("sf_076"), madame: t("sf_077"), aucune: t("sf_078") },
      onlyIfNoServerField: true,
      hint: t("sf_079") },
    { group: "assistant", where: "server", key: "home_country", kind: "enum", label: t("sf_090"),
      choices: { 32: t("sf_091"), 33: t("sf_092"), 41: t("sf_093"), 352: t("sf_094"), 31: t("sf_095"),
        49: t("sf_096"), 44: t("sf_097"), 34: t("sf_098"), 39: t("sf_099"), 1: t("sf_100"),
        212: t("sf_101"), 213: t("sf_102"), 216: t("sf_103"), 961: t("sf_104") },
      hint: t("sf_105") },
    { group: "actions", where: "server", key: "phone_backend", kind: "enum", label: t("sf_106"),
      choices: { termux: t("sf_107"), app: t("sf_108") },
      hint: t("sf_109") },
    { group: "copilot", where: "app", key: "copilot_per_hour", kind: "int", label: t("sf_110"), unit: t("sf_111") },
    { group: "actions", where: "server", key: "wait_timeout_s", kind: "int", label: t("sf_112"), unit: t("sf_073"), },
    { group: "actions", where: "server", key: "gesture_wait_ms", kind: "int", label: t("sf_113"), unit: t("sf_114"), hint: t("sf_115") },
    { group: "actions", where: "server", key: "server_wakelock", kind: "enum", label: t("sf_116"),
      choices: ON_OFF, hint: t("sf_117") },
    { group: "actions", where: "server", key: "media_phrases", kind: "bool", label: t("sf_118"),
      hint: t("sf_119") },
    { group: "actions", where: "server", key: "media_app", kind: "text", label: t("sf_120"),
      hint: t("sf_121") },
    { group: "actions", where: "server", key: "volume_step", kind: "int", label: t("sf_122"), unit: t("sf_123"),
      hint: t("sf_124") },
    { group: "actions", where: "server", key: "volume_ring_zero", kind: "enum", label: t("sf_125"),
      choices: { refuse: t("sf_126"), allow: t("sf_127") },
      hint: t("sf_128") },
    { group: "actions", where: "server", key: "clock_skip_ui", kind: "bool", label: t("sf_129"),
      hint: t("sf_130") },
    { group: "actions", where: "server", key: "maps_mode", kind: "enum", label: t("sf_131"),
      choices: { d: t("sf_132"), w: t("sf_133"), b: t("sf_134"), l: t("sf_135") },
      hint: t("sf_136") },
    { group: "actions", where: "server", key: "routine_bonjour", kind: "bool", label: t("sf_137"),
      hint: t("sf_138"),
      showIf: (v) => v.topo_mode === "on" },
    { group: "actions", where: "server", key: "routines_mode", kind: "bool", label: t("sf_139"),
      hint: t("sf_140") },
    { group: "wake", where: "app", key: "assist_stops_speech", kind: "bool",
      label: t("sf_141"), },
    { group: "actions", where: "app", key: "hide_confirm_when_locked", kind: "bool", label: t("sf_142"), hint: t("sf_143") },
    { group: "wake", where: "app", key: "phrase_end_patience", kind: "enum", label: t("sf_144"),
      choices: { courte: t("sf_145"), normale: t("sf_146"), longue: t("sf_147") },
      hint: t("sf_148") },
    { group: "wake", where: "app", key: "dictation_lang_guard", kind: "bool", label: t("sf_149"), hint: t("sf_150") },
    { group: "wake", where: "app", into: "speaker", key: "speaker_check", kind: "bool", label: t("sf_151"),
      refusal: t("sf_152"),
      hint: t("sf_153") },
    { group: "copilot", where: "app", key: "quiet_vibrate", kind: "bool", label: t("sf_154"),
      hint: t("sf_155") },
    { group: "voice", where: "server", key: "voice_cloud_tts", kind: "enum", label: t("sf_voice_cloud"),
      choices: { off: t("sf_voice_cloud_off"), chirp3: t("sf_voice_cloud_chirp3") },
      hint: t("sf_voice_cloud_hint") },
    { group: "voice", where: "app", key: "voice_stream", kind: "enum", label: t("sf_156"),
      choices: { ring: t("sf_157"), notification: t("sf_158"), alarm: t("sf_159"), media: t("sf_160") },
      hint: t("sf_161"),
      extra: () => withName(voiceLevelsText(nativeJson("getVoiceVolumes", null))) },
    { group: "listen", where: "server", key: "mute_listen", kind: "bool", label: t("sf_162"),
      hint: t("sf_163") },
    { group: "listen", where: "server", key: "mute_listen_start", kind: "enum", label: t("sf_164"), heading: t("sf_165"),
      choices: { bouton_voix: t("sf_166"), bouton: t("sf_167") },
      hint: t("sf_168"),
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_beep", kind: "bool", label: t("sf_169"),
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_apps", kind: "list", label: t("sf_170"), heading: t("sf_171"),
      names: LISTEN_APP_LABELS, allowEmpty: true,
      hint: t("sf_172"),
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_auto", kind: "bool", label: t("sf_173"),
      hint: t("sf_174"),
      extra: (v) => (Array.isArray(v.mute_listen_apps) && v.mute_listen_apps.length === 0 ? t("sf_175") : ""),
      after: t("sf_176"),
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_max_min", kind: "int", label: t("sf_177"), unit: t("sf_178"), heading: t("sf_179"),
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_silence_min", kind: "int", label: t("sf_180"), unit: t("sf_178"),
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "listen_auto_actions", kind: "enum", label: t("sf_181"),
      choices: { safe: t("sf_182"), off: t("sf_183") },
      hint: t("sf_184"),
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_keep", kind: "enum", label: t("sf_185"),
      choices: { acceptees: t("sf_186"), resume_7j: t("sf_187") },
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_llm_provider", kind: "enum", label: t("sf_188"),
      choices: { deepseek: "DeepSeek", anthropic: "Claude (Anthropic)", mistral: "Mistral", gemini: "Gemini", openai: "OpenAI",
        groq: "Groq", openrouter: "OpenRouter", custom: t("sf_189") },
      showIf: (v) => v.mute_listen === "on" },
    { group: "listen", where: "server", key: "mute_listen_llm_model", kind: "text", label: t("sf_190"),
      hint: t("sf_191"),
      after: t("sf_192"),
      showIf: (v) => v.mute_listen === "on" },
  ];
  // voice-pure:begin
  // 1.45 : sur quel volume Clovis parle maintenant (ClovisNative.getVoiceVolumes()).
  const _vT = typeof t === "function";
  const VOICE_STREAMS = {
    ring: (_vT ? t("vs_ring") : "Sonnerie"),
    notification: (_vT ? t("vs_notif") : "Notifications"),
    alarm: (_vT ? t("vs_alarm") : "Alarmes"),
    media: (_vT ? t("vs_media") : "Multimédia"),
  };
  const VOICE_REASONS = ["choix", "silencieux", "vibreur", "npd", "npd_alarme", "appel", "casque", "zero", "media"];
  const VOICE_FALLBACKS = {
    silencieux: (_vT ? t("vf_silent") : "En silencieux maintenant"),
    vibreur: (_vT ? t("vf_vibrate") : "En vibreur maintenant"),
    npd: (_vT ? t("vf_dnd") : "Ne pas déranger activé maintenant"),
    npd_alarme: (_vT ? t("vf_dnd") : "Ne pas déranger activé maintenant"),
    appel: (_vT ? t("vf_call") : "Appel en cours ou entrant maintenant"),
    casque: (_vT ? t("vf_bt") : "Casque ou appareil Bluetooth relié maintenant"),
    zero: (_vT ? t("vf_zero") : "Ce volume est à zéro ou coupé maintenant"),
  };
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
      said[stream] = level.now + (_vT ? t("count_of") : " sur ") + level.max;
    }
    const parts = shown.map((stream) => VOICE_STREAMS[stream] + " : " + said[stream] + ".");
    if (fallback) parts.push(VOICE_FALLBACKS[info.reason] + (_vT ? t("vf_media_suffix") : " : Clovis parle sur le multimédia (") + said.media + ").");
    if (info.levels[info.final].now <= 1) parts.push((_vT ? t("vf_low_vol") : "Clovis sera à peine audible : monte ce volume."));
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
      if (nativeCall("setAppSetting", def.key, String(value)) !== true) throw new Error(def.refusal || t("rc_01"));
      appSettings = Object.assign({}, appSettings, { [def.key]: value });
      if (def.key === "wake_phrase") {
        applyWakePhrase(value);
        // Le serveur cite le mot d'éveil (prompt, question du copilote) : wake_form suit, sinon l'app revient en arrière.
        try { await writeWakeForm(String(value)); }
        catch (error) {
          if (before !== undefined && nativeCall("setAppSetting", "wake_phrase", String(before)) === true) {
            appSettings = Object.assign({}, appSettings, { wake_phrase: before }); applyWakePhrase(before);
          }
          throw new Error(error.message === "unpaired" ? unpaired() : assistantName + t("rc_02"));
        }
      }
      return;
    }
    let data;
    try { data = await api("/api/config", { [def.key]: value }); }
    catch (error) { throw new Error(error.message === "unpaired" ? unpaired() : assistantName + t("rc_03")); }
    if (data.error) throw new Error(String(data.error));
    const saved = data.settings || { [def.key]: data[def.key] !== undefined ? data[def.key] : value };
    serverSettings = Object.assign({}, serverSettings, saved);
    // La forme d'adresse vit aux deux endroits : le serveur (textes) et l'app (question dite à voix haute).
    if (def.key === "address_form" && appBridge() && appSettings && appSettings.address_form !== undefined) {
      const form = saved.address_form !== undefined ? saved.address_form : value;
      if (nativeCall("setAppSetting", "address_form", String(form)) !== true) throw new Error(t("rc_01"));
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
    if (!data || data.error) throw new Error(data && data.error ? String(data.error) : t("rc_04"));
    serverSettings = Object.assign({}, serverSettings, data.settings || { wake_form: form });
  }

  // Écrit puis, si le serveur refuse, affiche l'erreur et remet l'ancienne valeur ; sinon redessine (champs conditionnels).
  async function commit(def, value, errorNode, revert) {
    showError(errorNode, "");
    try { await writeSetting(def, value); }
    catch (error) { showError(errorNode, error.message); revert(); return; }
    renderSettings();
    if (typeof uxToast === "function") { uxToast(t("ux_saved")); uxBuzz(8); }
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
    const bounds = spec.min !== undefined && spec.max !== undefined ? " (" + spec.min + t("rc_06") + spec.max + " " + (def.unit || "") + ")" : "";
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
        showError(errorNode, def.key + t("rc_05") + spec.min + t("rc_06") + spec.max);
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
        if (!picked.length && !def.allowEmpty) { showError(errorNode, t("rc_07")); restore(); return; }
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

