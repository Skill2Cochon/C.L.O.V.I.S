  // --- fournisseur et clé (lot 4, P2) : mêmes routes et mêmes règles que l'accueil (/api/llm/key puis /api/llm/test).
  // La clé ne vit que dans le champ, le temps de l'envoyer : champ vidé avant l'envoi, jamais relue, jamais rendue par le
  // serveur, jamais gardée dans l'état de la page ni dans localStorage. Seuls has_keys et le code de l'essai sont gardés.
  const PROVIDERS = (catalog && catalog.providers) || [];
  const KEY_RESULTS = (catalog && catalog.results) || {};
  const HTTPS_RE = /^https:\/\/[^\s/]+/i;
  const LOCAL_BASE_RE = /^http:\/\/(?:127\.0\.0\.1|localhost):([1-9]\d{0,4})(?:\/[^\s?#]*)?$/i;
  const isLocalBase = (v) => { const m = LOCAL_BASE_RE.exec(v); if (!m) return false; const p = Number(m[1]); return p >= 1 && p <= 65535 && p !== 8765 && p !== 8766; };
  const validCustomBase = (v) => HTTPS_RE.test(v) || isLocalBase(v);
  const partialCustomBase = (v) => "https://".startsWith(v) || "http://127.0.0.1:".startsWith(v) || "http://localhost:".startsWith(v);
  const freshLlm = () => ({ picked: null, codes: {}, busy: false, err: "" });
  let llm = freshLlm(), hasKeys = {};
  const slot = (name) => document.querySelector('[data-slot="' + name + '"]');   // 1.62 : champs ajoutés sans nouvel identifiant
  let keyPreviews = {}, keyHealth = {}, forgetArmed = "";   // 1.62 : aperçu (placeholder seulement) et état de chaque clé
  const KEY_STATE_LABELS = catalog ? catalog.keyView("label") : {};   // 1.67 : une seule table d'états de clé (accueil, catalog.keyView)
  const backupList = () => (serverSettings && Array.isArray(serverSettings.llm_backup) ? serverSettings.llm_backup : []);
  const roleOf = (id) => (id === activeProvider() ? "principal" : (backupList().indexOf(id) < 0 ? "none" : String(backupList().indexOf(id) + 1)));
  const keyState = (id) => {   // l'état du serveur (relu après chaque panne) prime sur l'essai de la séance
    const served = keyHealth[id] && keyHealth[id].state;
    return served && served !== "untested" ? served : (llm.codes[id] === "ok" ? "ok" : "untested");
  };
  function clockLabel(seconds, now) {
    const d = new Date(seconds * 1000), today = now instanceof Date ? now : new Date();
    const isFr = typeof lang === "undefined" || lang === "fr";
    const hour = isFr
      ? d.getHours() + " h " + String(d.getMinutes()).padStart(2, "0")
      : String(d.getHours()).padStart(2, "0") + ":" + String(d.getMinutes()).padStart(2, "0");
    // 1.62 reprise : un état d'un autre jour porte sa date (sinon un succès de 3 jours passe pour un succès d'aujourd'hui)
    if (d.toDateString() === today.toDateString()) return hour;
    return isFr
      ? d.getDate() + "/" + (d.getMonth() + 1) + " à " + hour
      : (d.getMonth() + 1) + "/" + d.getDate() + " at " + hour;
  }
  function keyStateLine(id) {
    if (!hasKeys[id]) return "";
    const h = keyHealth[id], label = h && KEY_STATE_LABELS[h.state];
    if (!label || h.state === "untested") return KEY_STATE_LABELS.untested;
    if (!(h.at > 0)) return label;
    const when = clockLabel(h.at);
    if (typeof t === "function" && typeof lang === "string" && lang !== "fr") {
      return label + " · " + (when.indexOf(" at ") < 0 ? t("key_tested_at", { when }) : t("key_tested_on", { when }));
    }
    return label + " · essayée " + (when.indexOf(" à ") < 0 ? "à " : "le ") + when;
  }
  function backupHelp() {
    const countries = backupList().map((id) => (providerOf(id) || {}).country).filter(Boolean);
    if (!countries.length) return t("mc_01");
    return t("mc_02") + Array.from(new Set(countries)).join(", ")
      + t("mc_03");
  }
  const providerOf = (id) => PROVIDERS.find((p) => p.id === id) || null;
  const activeProvider = () => String((serverSettings && serverSettings.llm_provider) || "deepseek");
  const llmSupported = () => PROVIDERS.length > 0 && !!serverSettings && !!serverSchema && !!serverSchema.llm_provider;
  const llmPicked = () => providerOf(llm.picked || activeProvider()) || providerOf("deepseek") || PROVIDERS[0];
  const baseBad = () => { const v = $("llm-base").value.trim().toLowerCase(); return !!v && !validCustomBase(v) && !partialCustomBase(v); };
  function providerOptions(active) {
    return PROVIDERS.map((p) => {
      const option = el("option", "", p.name + (p.id === active ? t("mc_04") : "") + (hasKeys[p.id] ? t("mc_05") : ""));
      option.value = p.id;
      return option;
    });
  }
  function renderLlm() {
    const on = llmSupported();
    $("llm-choice").hidden = !on; $("llm-test").hidden = !on;
    if (!on) return;
    const p = llmPicked(), active = activeProvider(), custom = p.id === "custom", label = custom ? t("ob_this_service") : p.name;
    $("llm-provider").replaceChildren(...providerOptions(active));
    $("llm-provider").value = p.id;
    $("llm-warn").replaceChildren(el("strong", "", t("mc_06")
      + assistantName + t("mc_07")));
    $("llm-line").textContent = p.line;
    $("llm-custom").hidden = !custom;
    $("llm-base-err").hidden = !custom || !baseBad();
    $("llm-page-row").hidden = custom || !p.page;
    if (!custom && p.page) { $("llm-page").href = p.page; $("llm-page").textContent = t("mc_08") + p.name; }
    $("key-label").textContent = t("mc_09") + label;
    // 1.62 : l'aperçu (préfixe public et 4 derniers caractères) va dans le placeholder, jamais dans la valeur du champ
    $("key").placeholder = hasKeys[p.id] ? (keyPreviews[p.id] ? t("mc_10") + keyPreviews[p.id] : t("ob_key_placeholder"))
      : (p.id === "deepseek" ? "sk-…" : "");
    slot("key-health").textContent = keyStateLine(p.id);
    slot("key-forget").hidden = !hasKeys[p.id]; slot("key-forget").disabled = llm.busy;
    slot("key-forget").textContent = forgetArmed === p.id ? t("mc_11") : t("set_key_forget");
    slot("llm-role-box").hidden = custom || (!hasKeys[p.id] && backupList().indexOf(p.id) < 0);   // un secours sans clé reste retirable
    slot("llm-role").value = roleOf(p.id); slot("llm-role").disabled = llm.busy || p.id === activeProvider();
    slot("backup-help").textContent = backupHelp();
    $("key-hint").textContent = (hasKeys[p.id] ? t("mc_12") : "")
      + t("mc_13");
    $("llm-sent").textContent = t("mc_14") + label + t("mc_15") + p.country + ".";
    const code = llm.codes[p.id];
    $("key-result").textContent = llm.busy ? t("ob_key_trying") : llm.err || (code ? KEY_RESULTS[code] || t("ob_key_network_label") : "");
    $("key-try").disabled = llm.busy; $("key-try").textContent = llm.busy ? t("ob_try_busy") : t("ob_try");
    $("llm-use").hidden = !(code === "ok" && p.id !== active); $("llm-use").disabled = llm.busy;
    $("dot-key").title = t("mc_16") + (custom && active === "custom" ? t("mc_17") : (providerOf(active) || p).name);
  }
  // Pour « Autre » : adresse https (ou locale http://127.0.0.1:<port>/…) et nom de modèle obligatoires ; l'adresse est
  // enregistrée avant la clé (le serveur lie la clé « custom » à cette adresse et l'efface si elle change).
  async function prepareCustom() {
    const base = $("llm-base").value.trim();
    if (!validCustomBase(base) || !$("llm-model").value.trim()) throw new Error(t("mc_18"));
    if (base.replace(/\/+$/, "") !== String(serverSettings.llm_base_url || "")) await writeSetting({ where: "server", key: "llm_base_url" }, base);
  }
  async function sendKey(p, typed) {
    const body = p.id === "custom" ? { provider: p.id, key: typed, base_url: $("llm-base").value.trim() } : { provider: p.id, key: typed };
    const pending = api("/api/llm/key", body);
    body.key = "";
    const answer = await pending;
    if (!answer || answer.error) throw new Error(answer && answer.error ? String(answer.error) : t("ob_err_key_refused"));
    hasKeys = Object.assign({}, hasKeys, { [p.id]: answer.has_key === true });
    await refreshKeyInfo();
  }
  // Relit l'aperçu et l'état des clés (le serveur ne les rend que par /api/settings).
  async function refreshKeyInfo() {
    try {
      const data = await api("/api/settings");
      if (data && data.has_keys && typeof data.has_keys === "object") hasKeys = Object.assign({}, data.has_keys);
      keyPreviews = data && data.key_previews && typeof data.key_previews === "object" ? Object.assign({}, data.key_previews) : {};
      keyHealth = data && data.key_health && typeof data.key_health === "object" ? Object.assign({}, data.key_health) : {};
    } catch (error) { /* l'aperçu se recale au prochain chargement des réglages */ }
  }
  // Lit le champ et le vide aussitôt : la clé ne reste jamais affichée ni dans le DOM pendant l'envoi.
  function takeKey() { const field = $("key"), typed = field.value.trim(); field.value = ""; return typed; }
  function llmError(error) { return error.message === "unpaired" ? unpaired() : String(error.message || t("ob_err_try")); }
  async function tryKey() {
    if (!llmSupported() || llm.busy) return;
    const p = llmPicked(), custom = p.id === "custom", local = custom && isLocalBase($("llm-base").value.trim());
    let typed = takeKey();
    if (!typed && !hasKeys[p.id] && !local) { llm = Object.assign({}, llm, { err: t("mc_19") }); renderLlm(); return; }
    llm = Object.assign({}, llm, { busy: true, err: "", codes: Object.assign({}, llm.codes, { [p.id]: undefined }) }); renderLlm();
    try {
      if (custom) await prepareCustom();
      if (typed) { const sending = sendKey(p, typed); typed = ""; await sending; }
      const test = await api("/api/llm/test", custom ? { provider: p.id, model: $("llm-model").value.trim() } : { provider: p.id });
      if (!test || test.error) throw new Error(test && test.error ? String(test.error) : t("ob_err_try"));
      const code = test.ok === true ? "ok" : String(test.code || "network");
      keyHealth = Object.assign({}, keyHealth, { [p.id]: { state: code, at: Math.floor(Date.now() / 1000) } });   // sans recharger la page
      llm = Object.assign({}, llm, { busy: false, codes: Object.assign({}, llm.codes, { [p.id]: code }) });
    } catch (error) { typed = ""; llm = Object.assign({}, llm, { busy: false, err: llmError(error) }); }
    renderLlm(); renderSummaries();
  }
  // « Utiliser ce fournisseur » : seulement après un essai réussi, comme l'écran Fournisseur de l'accueil.
  async function useProvider() {
    const p = llmPicked();
    if (llm.codes[p.id] !== "ok" || llm.busy) return;
    const patch = { llm_provider: p.id };
    if (p.id === "custom") patch.llm_model = $("llm-model").value.trim();
    else if (p.id !== activeProvider()) patch.llm_model = p.model;   // un modèle propre au fournisseur, jamais celui d'un autre
    llm = Object.assign({}, llm, { busy: true, err: "" }); renderLlm();
    try {
      const data = await api("/api/config", patch);
      if (!data || data.error) throw new Error(data && data.error ? String(data.error) : t("mc_20"));
      serverSettings = Object.assign({}, serverSettings, data.settings || patch);
      llm = Object.assign({}, llm, { busy: false, picked: null });
    } catch (error) { llm = Object.assign({}, llm, { busy: false, err: llmError(error) }); }
    renderLlm(); renderSummaries();
  }
  // « Enregistrer » : la clé du fournisseur choisi (ancien serveur sans fournisseurs : la clé DeepSeek, comme avant).
  async function saveKey() {
    let typed = takeKey();
    if (!typed) return;
    if (!llmSupported()) { await api("/api/config", { deepseek_key: typed }).catch(() => add("msg error", t("mc_21"))); typed = ""; return; }
    const p = llmPicked();
    try {
      if (p.id === "custom") await prepareCustom();
      const sending = sendKey(p, typed); typed = ""; await sending;
    } catch (error) { typed = ""; add("msg error", t("mc_22") + llmError(error)); }
  }
  // « Oublier cette clé » : seul moyen d'effacer une clé (un envoi vide n'efface rien) ; deux appuis, sans boîte du navigateur.
  async function forgetKey() {
    if (!llmSupported() || llm.busy) return;
    const p = llmPicked();
    if (forgetArmed !== p.id) {
      forgetArmed = p.id;
      setTimeout(() => { if (forgetArmed === p.id) { forgetArmed = ""; renderLlm(); } }, 6000);
      renderLlm();
      return;
    }
    forgetArmed = "";
    llm = Object.assign({}, llm, { busy: true, err: "" }); renderLlm();
    try {
      const answer = await api("/api/llm/key", { provider: p.id, forget: true });
      if (!answer || answer.error) throw new Error(answer && answer.error ? String(answer.error) : t("mc_23"));
      hasKeys = Object.assign({}, hasKeys, { [p.id]: answer.has_key === true });
      await refreshKeyInfo();
      llm = Object.assign({}, llm, { busy: false, codes: Object.assign({}, llm.codes, { [p.id]: undefined }) });
    } catch (error) { llm = Object.assign({}, llm, { busy: false, err: llmError(error) }); }
    renderLlm(); renderSummaries();
  }
  // Rôle du fournisseur choisi : secours n° 1 à 3 ou non utilisé. Le principal ne se change que par « Utiliser ce
  // fournisseur » (après un essai réussi) ; un secours exige la même preuve : une clé qui fonctionne.
  async function setRole(value) {
    const p = llmPicked();
    if (value === "principal" && !llm.busy && p.id !== activeProvider()) {
      llm = Object.assign({}, llm, { err: t("mc_24") }); renderLlm(); return;
    }
    if (llm.busy || p.id === activeProvider() || value === "principal") { renderLlm(); return; }
    const rest = backupList().filter((id) => id !== p.id);
    if (value !== "none") {
      if (keyState(p.id) !== "ok") { llm = Object.assign({}, llm, { err: t("mc_25") }); renderLlm(); return; }
      rest.splice(Math.min(Number(value) - 1, rest.length), 0, p.id);
    }
    llm = Object.assign({}, llm, { busy: true, err: "" }); renderLlm();
    try {
      const data = await api("/api/config", { llm_backup: rest });
      if (!data || data.error) throw new Error(data && data.error ? String(data.error) : t("mc_20"));
      serverSettings = Object.assign({}, serverSettings, data.settings || { llm_backup: rest });
      llm = Object.assign({}, llm, { busy: false });
    } catch (error) { llm = Object.assign({}, llm, { busy: false, err: llmError(error) }); }
    renderLlm(); renderSummaries();
  }
  $("llm-provider").onchange = () => {
    $("key").value = "";   // une clé tapée pour un fournisseur ne part jamais chez un autre
    llm = Object.assign({}, llm, { picked: $("llm-provider").value, err: "" });
    if ($("llm-provider").value === "custom") {
      $("llm-base").value = String((serverSettings && serverSettings.llm_base_url) || "");
      $("llm-model").value = activeProvider() === "custom" ? String(serverSettings.llm_model || "") : "";
    }
    renderLlm();
  };
  $("llm-base").oninput = () => { $("llm-base-err").hidden = !baseBad(); };
  $("key-try").onclick = tryKey;
  $("llm-use").onclick = useProvider;
  slot("key-forget").onclick = forgetKey;
  slot("llm-role").onchange = () => setRole(slot("llm-role").value);
  // Entrée : essaie la clé (qui l'enregistre d'abord) ; ancien serveur sans fournisseurs : l'enregistre simplement (plus de bouton « Enregistrer »).
  // Ancien serveur : le champ s'enregistre aussi quand on le quitte ou valide (un clavier Android n'envoie pas toujours Entrée).
  function keyChanged() { if (!llmSupported() && $("key").value.trim()) saveKey(); }
  $("key").addEventListener("change", keyChanged);
  $("key").addEventListener("keydown", (event) => { if (event.key === "Enter") { event.preventDefault(); if (llmSupported()) tryKey(); else saveKey(); } });

