  // --- navigation des réglages : liste « Essentiels d'abord », Avancés repliés, une vue par catégorie
  function showView(name) {
    for (const view of document.querySelectorAll("#sheet .view")) view.hidden = view.dataset.view !== name;
    $("sheet-scroll").scrollTop = 0;
    if (name === "apparence") { syncDisplayControls(); drawThumbs(); }
    if (name === "assistant" && typeof uxRenderAssistantCard === "function") uxRenderAssistantCard();
    if (name === "main") renderSummaries();
    if (name === "savoir") renderCapabilities();
    if (name === "notifs") notifsOpened();
    if (name === "modele") renderLlm();
    if (name === "connexions") googleOpened(); else googleStopPolling();
  }
  function closeSheet() {
    $("sheet").classList.remove("open");
    if (typeof uxResetSettingsSearch === "function") uxResetSettingsSearch();
    orbView.wake(); listenPull();
  }
  // Catégorie masquée quand elle n'a rien à montrer (ancien serveur, page hors de l'app).
  function renderCategories() {
    const row = (name) => document.querySelector('#sheet .cat[data-cat="' + name + '"]');
    row("assistant").hidden = $("grp-assistant").hidden && !native;
    $("assistant-empty").hidden = !$("grp-assistant").hidden || !!native;
    row("eveil").hidden = !native && $("grp-wake").hidden;
    row("memoire").hidden = $("grp-memory").hidden && $("grp-style").hidden;
    row("actions").hidden = $("grp-actions").hidden;
    row("ecoute").hidden = $("grp-listen").hidden;
    row("notifs").hidden = !notifsAvailable();
  }
  function choiceLabel(key, value) {
    const def = FIELDS.find((item) => item.key === key && item.choices);
    return def && def.choices[value] !== undefined ? withName(def.choices[value], nameOf(def)) : String(value);
  }
  const SHORT_CONFIRM = { never: t("u7_001"), money_system: t("u7_002"), always: t("short_always") };
  const SHORT_FOLLOW = { question: t("u7_003"), always: t("u7_004"), never: t("u7_005") };
  const KEY_STATE_SHORT = catalog ? catalog.keyView("short") : {};   // 1.67 : une seule table d'états de clé (accueil, catalog.keyView)
  function modelSummary() {
    if (!llmSupported()) return link.key === null ? t("u7_006") : link.key ? t("ob_key_placeholder") : t("u7_007");
    const id = activeProvider(), state = hasKeys[id] ? KEY_STATE_SHORT[keyState(id)] || KEY_STATE_SHORT.untested : t("u7_008");
    return (providerOf(id) || { name: t("sf_190") }).name + " · " + state;
  }
  function setSummary(name, text) { $("sum-" + name).textContent = text; }
  function renderSummaries() {
    const srv = serverSettings || {}, app = appSettings || {};
    setSummary("apparence", THEME_LABELS[display.theme] + " · " + ORB_NAMES[display.orb]);
    const form = srv.address_form !== undefined ? srv.address_form : app.address_form;
    const parts = [assistantName];
    if (form !== undefined) parts.push(choiceLabel("address_form", form));
    if (srv.home_country !== undefined) parts.push(choiceLabel("home_country", srv.home_country).replace(/\s*\(\+\d+\)$/, ""));
    setSummary("assistant", parts.join(" · "));
    setSummary("voix", (prefs.voice ? t("set_voice_out") : t("u7_009")) + (followUpMode ? " · " + SHORT_FOLLOW[followUpMode] : ""));
    const wakeText = "« " + wakeCall() + " »";
    setSummary("eveil", native ? ($("opt-wake").checked ? t("u7_010") : t("u7_011")) + wakeText : wakeText);
    const count = copilotAppCount(srv);   // 1.67 : les applis réglées sur « Annoncer » ou « Important » (notif_levels), sinon l'ancienne liste
    const apps = count === null ? "" : count === 0 ? t("u7_012") : " · " + count + (count > 1 ? t("u7_013") : t("u7_014"));
    setSummary("copilote", copilotMode === null ? t("u7_015") : copilotMode === "on" ? t("u7_016") + apps : t("u7_017"));
    setSummary("modele", modelSummary());
    const conn = [];
    if (link.portal !== null) conn.push(link.screen ? (link.portal ? t("u7_018") : t("u7_019")) : (link.portal ? t("u7_020") : t("u7_021")));
    setSummary("connexions", conn.join(" · "));
    setSummary("memoire", srv.memory_mode === undefined ? "" : (srv.memory_mode === "on" ? t("u7_022") : t("u7_023"))
      + (srv.journal_mode === "off" ? t("u7_024") : srv.journal_days !== undefined ? t("u7_025") + srv.journal_days + t("u7_026") : ""));
    setSummary("actions", srv.action_mode === undefined ? "" : srv.action_mode === "fixe"
      ? t("u7_027") + srv.action_fixed + t("u7_028") : t("u7_029") + srv.action_ceiling + t("u7_028"));
    setSummary("ecoute", srv.mute_listen === undefined || !listenUsable() ? "" : srv.mute_listen === "on" ? t("u7_030") : t("sf_005"));
    setSummary("notifs", notifsAvailable() ? notifsSummary(serverSettings.notif_levels) : "");
    setSummary("accords", confirmMode ? SHORT_CONFIRM[confirmMode] || confirmMode : t("u7_015"));
    const version = renderVersion();
    setSummary("apropos", aboutSummary(version, serverVersion));
  }

  // --- apparence : thème et style du rond (préférences de la page)
  function syncDisplayControls() {
    for (const radio of document.querySelectorAll('input[name="theme"]')) radio.checked = radio.value === display.theme;
    for (const radio of document.querySelectorAll('input[name="orb-style"]')) radio.checked = radio.value === display.orb;
    for (const radio of document.querySelectorAll('input[name="orb-sound"]')) radio.checked = radio.value === display.sound;
  }
  function drawThumbs() {
    if ($("sheet").classList.contains("open")) for (const canvas of document.querySelectorAll("canvas[data-thumb]")) orbView.thumb(canvas, canvas.dataset.thumb);
  }
  for (const radio of document.querySelectorAll('input[name="theme"]')) {
    radio.onchange = () => {
      if (!radio.checked) return;
      display.theme = radio.value; writeLocal("clovisTheme", display.theme);
      applyTheme(); orbView.refreshColors(); drawThumbs(); renderSummaries();
    };
  }
  for (const radio of document.querySelectorAll('input[name="orb-style"]')) {
    radio.onchange = () => {
      if (!radio.checked) return;
      display.orb = radio.value; writeLocal("clovisOrb", display.orb);
      orbView.setConcept(display.orb); renderSummaries();
    };
  }
  for (const radio of document.querySelectorAll('input[name="orb-sound"]')) {
    radio.onchange = () => {
      if (!radio.checked) return;
      display.sound = radio.value; writeLocal("clovisOrbSound", display.sound);
      orbView.wake();
    };
  }

  async function loadSettings() {
    try {
      const data = await api("/api/settings");
      if (data && data.settings && data.schema) {
        serverSettings = data.settings; serverSchema = data.schema;
        serverVersion = typeof data.version === "string" && /^\d+\.\d+$/.test(data.version) ? data.version : null;   // 1.65 : absent d'un serveur 1.64
        hasKeys = data.has_keys && typeof data.has_keys === "object" ? Object.assign({}, data.has_keys) : {};
        keyPreviews = data.key_previews && typeof data.key_previews === "object" ? Object.assign({}, data.key_previews) : {};
        keyHealth = data.key_health && typeof data.key_health === "object" ? Object.assign({}, data.key_health) : {};
        if (activeProvider() === "custom") { $("llm-base").value = String(serverSettings.llm_base_url || ""); $("llm-model").value = String(serverSettings.llm_model || ""); }
      }
    } catch (error) { /* ancien serveur, ou arrêté : les champs du serveur restent masqués */ }
    appSettings = appBridge() ? nativeJson("getAppSettings", null) : null;
    // Échec : le serveur garde l'ancienne valeur, la page se recale au prochain démarrage (loadName).
    if (serverSettings && serverSchema) serverSettings = await syncServerWake(serverSettings, serverSchema).catch(() => serverSettings);
    setNames({ server: (serverSettings && serverSettings.assistant_name) || names.server, app: (appSettings && appSettings.assistant_name) || names.app });
    // La forme d'adresse vit aux deux endroits : si l'app a perdu la valeur (réinstallation), le serveur fait foi.
    const srvForm = serverSettings && serverSettings.address_form;
    if (appSettings && srvForm && appSettings.address_form && appSettings.address_form !== srvForm
        && nativeCall("setAppSetting", "address_form", String(srvForm)) === true) {
      appSettings = Object.assign({}, appSettings, { address_form: srvForm });
    }
    renderSettings();
  }
  // Retour du réglage Android : l'état des accès se relit tout seul (la page « Ce que je sais faire », si elle est ouverte).
  function refreshAccess() {
    if (!$("sheet").classList.contains("open")) return;
    redrawCapabilities();
    if (!appBridge()) return;
    const fresh = nativeJson("getAppSettings", null);
    if (fresh) { appSettings = fresh; renderSummaries(); }
  }
  document.addEventListener("visibilitychange", () => { if (!document.hidden) refreshAccess(); });
  window.addEventListener("focus", refreshAccess);

