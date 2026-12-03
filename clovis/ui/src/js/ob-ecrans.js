  // ---------- état lu ----------
  function readAccess() { return accessMap(has("getPhoneAccess") ? nativeJson("getPhoneAccess", null) : null); }
  function readNames() {
    const data = has("getWakeNames") ? nativeJson("getWakeNames", null) : null;
    return data && Array.isArray(data.names) ? data.names.map((n) => String(n && n.name || "")).filter((n) => n && n.toLowerCase() !== "jarvis") : [];
  }
  // Le serveur intégré (cahier termux2, R5) : getServerHost absent ou illisible (ancienne application) ou mode termux = null,
  // donc les textes et l'absence de boutons d'avant. Mode « app » : { termux } dit si Termux est installé.
  function readHost() {
    const h = has("getServerHost") ? nativeJson("getServerHost", null) : null;
    return h && typeof h === "object" && h.host === "app" ? { termux: h.termux_installed === true } : null;
  }
  const backLink = () => (S.host && S.host.termux && has("backToTermux") ? btn("back-termux", t("ob_back_termux"), { cls: "ob-link" }) : "");
  const granted = (access, id) => !!(access && access[id] && access[id].granted);
  const accessOk = (access) => granted(access, "mic") && granted(access, "post_notifications");

  // ---------- aides de texte ----------
  const isDefaultName = () => S.name.toLowerCase() === "jarvis";
  // Nom de l'assistant à l'écran : « Clovis » tant que le mot d'éveil est le défaut « Jarvis », sinon le nom choisi.
  const shownName = () => (isDefaultName() ? "Clovis" : S.name);
  const wakeText = () => (S.wakeForm === "hey" ? "Hey " + S.name : S.name);
  const prov = () => PROVIDERS.find((p) => p.id === S.provider) || null;
  const attrs = (act, val) => ` data-act="${act}"` + (val != null ? ` data-val="${esc(val)}"` : "") + ` data-k="${esc(act + ":" + (val == null ? "" : val))}"`;
  const btn = (act, label, o = {}) => `<button type="button" class="${o.cls || "ob-btn"}"${attrs(act, o.val)}${o.dis ? " disabled" : ""}>${label}</button>`;
  const chip = (act, val, label, pressed) => `<button type="button" class="ob-chip"${attrs(act, val)} aria-pressed="${!!pressed}">${label}</button>`;
  const opt = (act, val, title, line, checked) => `<button type="button" class="ob-opt" role="radio"${attrs(act, val)} aria-checked="${!!checked}"><span class="ob-rd" aria-hidden="true"></span><span class="ob-tx"><b>${title}</b>${line ? `<span>${line}</span>` : ""}</span></button>`;
  const sayLines = (lines) => lines.map((p) => `<p class="ob-say">${p}</p>`).join("");
  const goBtn = (label = t("ob_continue")) => btn("next", label, { cls: "ob-btn yes wide", dis: S.busy });

  // ---------- écrans ----------
  function accessRow(id, title, state) {
    const v = state && state.granted ? "ok" : state && state.blocked ? "blocked" : "todo";
    const p = PERMS.find((x) => x.id === id);
    if (v === "ok") return `<div class="ob-pdone"><span class="ob-ck">${ICON_CHECK}</span><span class="ob-tx"><b>${title}</b><span>${t("ob_granted")}</span></span></div>`;
    const blocked = v === "blocked" ? `<p class="ob-st">${t("ob_blocked_hint")}</p>` : "";
    const open = v === "blocked" ? btn("app-details", t("ob_open_settings")) : btn("perm", t("ob_allow"), { cls: "ob-btn yes", val: id });
    return `<div class="ob-pcard req"><div class="ob-ptop"><b>${title}</b><span class="ob-tag">${p ? esc(p.role) : ""}</span></div>${blocked}<div class="ob-row">${open}</div></div>`;
  }
  const SCREENS = {
    lang: {
      say: () => [t("ob_lang_say")],
      block: () => langBlock(),
      dock: () => btn("next", t("ob_continue"), { cls: "ob-btn yes wide", dis: S.busy }) },
    status: {
      say: () => [t("ob_status_say")],
      block: () => (S.host
        ? `<p class="ob-muted">${backLink() ? t("ob_status_builtin_termux") : t("ob_status_builtin")}</p>`
        : `<p class="ob-muted">${t("ob_status_repair")}</p>`),
      dock: () => (S.host && has("retryServer") ? btn("retry-server", t("ob_retry"), { cls: "ob-btn yes wide" }) : "") + backLink() },
    a1: {
      say: () => [t("ob_a1_hello", { name: esc(shownName()) }), t("ob_a1_lives")],
      block: () => `<div class="ob-split"><div><h3>${t("ob_a1_stays")}</h3><ul><li>${t("ob_a1_voice")}</li><li>${t("ob_a1_wake")}</li><li>${t("ob_a1_settings")}</li></ul></div>
        <div><h3>${t("ob_a1_goes")}</h3><ul><li>${t("ob_a1_requests")}</li><li>${t("ob_a1_screen")}</li><li>${t("ob_a1_msgs")}</li></ul></div></div>
        <p class="ob-say">${t("ob_a1_callme", { wake: esc(wakeText()) })}</p>${btn("name-open", t("ob_change_name"), { cls: "ob-link" })}`,
      dock: () => goBtn() + backLink() },
    a2: {
      say: () => [t("ob_a2_need"), t("ob_a2_pick")],
      block: providerBlock,
      dock: () => btn("next", t("ob_continue"), { cls: "ob-btn yes wide", dis: S.busy || !KEY_PASS.includes(S.keyCode) }) + btn("later-key", t("ob_later_key"), { cls: "ob-link" }) },
    a3: {
      say: () => [t("ob_a3_say")],
      block: listenBlock,
      dock: () => (S.reduced ? `<p class="ob-why">${t("ob_a3_kept")}</p>` : "") + (accessGate() ? "" : `<p class="ob-why">${t("ob_a3_needed")}</p>`) + btn("next", t("ob_continue"), { cls: "ob-btn yes wide", dis: S.busy || !accessGate() })
        + (S.reduced ? btn("not-now", t("ob_not_now"), { cls: "ob-link" }) : "") },
    trial: { say: () => (S.listen === "on_demand" ? [t("ob_trial_tap")]
        : [t("ob_trial_say", { wake: esc(wakeText()) }), t("ob_trial_only", { wake: esc(wakeText()) })]),
      block: trialBlock, dock: () => btn("go", t("ob_go"), { cls: "ob-btn yes wide", dis: S.busy }) },
    ready: {
      say: () => [t("ob_ready_say")],
      block: () => `<ul class="ob-checks"><li><span class="ob-ck">${ICON_CHECK}</span>${t("ob_ready_name", { wake: esc(wakeText()) })}</li><li><span class="ob-ck">${ICON_CHECK}</span>${t("ob_ready_brain", { name: esc(prov() ? prov().name : "") })}</li><li><span class="ob-ck">${ICON_CHECK}</span>${t("ob_ready_mic")}</li></ul>`,
      dock: () => btn("pass", t("ob_skip"), { cls: "ob-btn yes wide", dis: S.busy }) + btn("review", t("ob_review"), { cls: "ob-link" }) },
    name: {
      say: () => [t("ob_name_say"), t("ob_name_tap")],
      block: () => {
        const list = ["Jarvis"].concat(S.names).map((n) => chip("name", n, esc(n), S.name === n)).join("");
        const typed = `<div><label for="ob-name">${t("ob_name_other")}</label><div class="ob-inrow"><input id="ob-name" class="ob-field" data-in="nameTyped" data-k="in-name" maxlength="20" autocomplete="off" spellcheck="false" value="${esc(S.nameTyped)}">${btn("name-typed", t("ob_name_take"))}</div>${S.nameErr ? `<p class="ob-fielderr">${esc(S.nameErr)}</p>` : ""}</div>`;
        const old = !isDefaultName() && !has("startEnroll") ? `<p class="ob-bad">${t("ob_name_old_app")}</p>` : "";
        return `<div class="ob-chips">${list}</div>${typed}${old}`;
      },
      dock: () => btn("name-next", t("ob_continue"), { cls: "ob-btn yes wide", dis: !S.name || (!isDefaultName() && !has("startEnroll")) }) + btn("name-back", t("ob_name_keep"), { cls: "ob-link" }) },
    wake: {
      say: () => [t("ob_wake_noted", { name: esc(S.name) }), t("ob_wake_ask", { name: esc(S.name) })],
      block: () => `<div class="ob-chips">${chip("wake", "hey", t("ob_wake_form_hey", { name: esc(S.name) }), S.wakeForm === "hey")}${chip("wake", "nom", t("ob_wake_form_name", { name: esc(S.name) }), S.wakeForm === "nom")}</div>`,
      dock: () => btn("wake-next", t("ob_continue"), { cls: "ob-btn yes wide" }) },
    enroll: { say: () => enrollSay(), block: enrollBlock, dock: enrollDock },
  };
  // ---------- choix de la langue : présélection = langue résolue par le serveur (réglage auto + langue du système) ----------
  const LANG_MAIN = ["en", "fr"];
  function langBlock() {
    const names = window.clovisI18n.names, others = Object.keys(names).filter((c) => !LANG_MAIN.includes(c));
    const open = S.langMore || others.includes(S.langSel);
    const main = `<div class="ob-opts" role="radiogroup" aria-label="${esc(t("ob_lang_aria"))}">${LANG_MAIN.map((c) => opt("lang", c, esc(names[c]), "", S.langSel === c)).join("")}</div>`;
    if (!open) return main + btn("lang-more", t("ob_lang_other"), { cls: "ob-link" });
    return main + `<div class="ob-opts" role="radiogroup" aria-label="${esc(t("ob_lang_other"))}">${others.map((c) => opt("lang", c, esc(names[c]), "", S.langSel === c)).join("")}</div>`;
  }
  function accessGate() { return !S.access || accessOk(S.access); }
  const NEWS_LABELS = {
    monde: t("topo_news_monde"), tech: t("topo_news_tech"), sante: t("topo_news_sante"),
    auto: t("topo_news_auto"), moto: t("topo_news_moto"), economie: t("topo_news_economie"),
    sport: t("topo_news_sport"), culture: t("topo_news_culture"),
  };
  function newsBlock() {
    if (S.reduced) return "";
    const chips = Object.entries(NEWS_LABELS).map(([id, label]) => chip("news-topic", id, esc(label), (S.newsTopics || []).includes(id))).join("");
    return `<p class="ob-say">${t("ob_news_say")}</p><p class="ob-muted">${t("ob_news_hint")}</p><div class="ob-chips" role="group" aria-label="${esc(t("ob_news_say"))}">${chips}</div>`;
  }
  function listenBlock() {
    const list = `<div class="ob-opts" role="radiogroup" aria-label="${t("ob_listen_aria")}">${LISTEN.map((l) => opt("listen", l.id, l.name, "", S.listen === l.id)).join("")}</div>`;
    const lead = `<p class="ob-muted">${t("ob_listen_lead", { wake: esc(wakeText()) })}</p>`;
    const text = `<p class="ob-muted">${t("ob_listen_android")}</p>`;
    const rows = S.access ? `<div class="ob-perms">${accessRow("mic", t("ob_perm_mic_title"), S.access.mic)}${accessRow("post_notifications", t("ob_perm_post_notifications_title"), S.access.post_notifications)}</div>`
      : `<p class="ob-muted">${t("ob_listen_unknown")}</p>`;
    return lead + list + text + rows + newsBlock();
  }

  // ---------- Mon cerveau : la clé ne vit que dans le champ, le temps de l'envoyer ----------
  function keyText() {
    if (S.testing) return `<p class="ob-muted" id="ob-keyres" data-live>${t("ob_key_trying")}</p>`;
    if (!S.keyCode) return `<p class="ob-muted" id="ob-keyres" data-live></p>`;
    const p = prov(), text = (KEY_STATES[S.keyCode] || KEY_STATES.network).replace("{p}", p ? p.name : t("ob_the_service"));
    return `<p class="${S.keyCode === "ok" ? "ob-ok" : KEY_PASS.includes(S.keyCode) ? "ob-muted" : "ob-bad"}" id="ob-keyres" data-live>${esc(text)}</p>`;
  }
  function providerBlock() {
    const help = `<p class="ob-muted">${t("ob_prov_nokey")}</p>`;
    const warn = `<p class="ob-warn"><strong>${t("ob_prov_warn", { name: esc(shownName()) })}</strong></p>`;
    const list = `<div class="ob-opts" role="radiogroup" aria-label="${t("ob_prov_aria")}">${PROVIDERS.map((p) => opt("provider", p.id, esc(p.name),
      (p.id === S.recommended ? "<em>" + t("ob_prov_recommended") + "</em> · " : "") + esc(p.line) + (S.hasKeys[p.id] ? " · " + t("ob_prov_saved") : ""), S.provider === p.id)).join("")}</div>`;
    const p = prov();
    if (!p) return help + warn + list;
    const custom = p.id === "custom", label = custom ? t("ob_this_service") : p.name;
    const ep = custom ? `<div><label for="ob-ep">${t("ob_ep_label")}</label><input id="ob-ep" class="ob-field" data-in="endpoint" data-k="in-ep" autocomplete="off" spellcheck="false" placeholder="${t("ob_ep_placeholder")}" value="${esc(S.endpoint)}"><p class="ob-fielderr" id="ob-eperr"${epBad() ? "" : " hidden"}>${t("ob_ep_error")}</p></div>
      <div><label for="ob-model">${t("ob_model_label")}</label><input id="ob-model" class="ob-field" data-in="model" data-k="in-model" autocomplete="off" spellcheck="false" value="${esc(S.model)}"></div>` : "";
    const page = custom ? "" : `<a class="ob-link" href="${esc(p.page)}" target="_blank" rel="noopener noreferrer" data-k="keypage">${t("ob_key_where")}</a>`;
    const saved = S.hasKeys[p.id] ? `<p class="ob-muted">${t("ob_key_saved_note")}</p>` : "";
    const sent = `<p class="ob-muted">${t("ob_sent_to", { label: esc(label), country: esc(p.country) })}</p>`;
    const key = `<div><label for="ob-key">${t("ob_key_of", { label: esc(label) })}</label><div class="ob-inrow"><input id="ob-key" class="ob-field" type="password" data-in="key" data-k="in-key" data-p="${esc(p.id)}"${S.hasKeys[p.id] ? ' placeholder="${t("ob_key_placeholder")}"' : ""} autocomplete="off" autocapitalize="off" spellcheck="false">${btn("try", S.testing ? t("ob_try_busy") : t("ob_try"), { dis: S.testing })}</div></div>`;
    const fix = S.keyCode && !KEY_PASS.includes(S.keyCode) && S.keyCode !== "no_key" ? btn("fix", t("ob_fix"), { cls: "ob-btn" }) : "";
    return `${help}${warn}${list}${ep}${key}${keyText()}${fix}${page}${saved}${sent}`;
  }
  const epBad = () => { const v = S.endpoint.trim().toLowerCase(); return !!v && !validCustomBase(v) && !partialCustomBase(v); };
  async function tryKey() {
    const p = prov(), field = $("#ob-key");
    if (!p || S.testing) return;
    // Une clé tapée pour un autre fournisseur n'est jamais envoyée à celui-ci (spec §3.1) : elle est jetée.
    let key = field && field.dataset.p === p.id ? field.value.trim() : "";
    if (field) field.value = "";   // la clé ne reste jamais dans la page après l'envoi
    const custom = p.id === "custom", base = S.endpoint.trim(), local = custom && isLocalBase(base);
    if (custom && (!validCustomBase(base) || !S.model.trim())) { key = ""; set({ err: t("ob_err_other") }); render(false); return; }
    if (!key && !S.hasKeys[p.id] && !local) { set({ keyCode: "no_key", err: "" }); render(false); return; }
    set({ testing: true, keyCode: null, err: "" }); render(false);
    try {
      if (custom && base.replace(/\/+$/, "") !== String(S.settings.llm_base_url || "")) await save({ llm_base_url: base });
      if (key) {
        const body = custom ? { provider: p.id, key, base_url: base } : { provider: p.id, key };
        key = "";
        const saved = ctx.api("/api/llm/key", body);
        body.key = "";
        const answer = await saved;
        if (!answer || answer.error) throw new Error(answer && answer.error ? String(answer.error) : t("ob_err_key_refused"));
        set({ hasKeys: Object.assign({}, S.hasKeys, { [p.id]: answer.has_key === true }) });
      }
      const test = await ctx.api("/api/llm/test", custom ? { provider: p.id, model: S.model.trim() } : { provider: p.id });
      if (!test || test.error) throw new Error(test && test.error ? String(test.error) : t("ob_err_try"));
      set({ testing: false, keyCode: test.ok === true ? "ok" : String(test.code || "network") });
    } catch (error) { set({ testing: false, keyCode: null, err: errText(error) }); }
    render(false);
  }
  function providerPatch() {
    const p = prov(), patch = { llm_provider: p.id };
    if (p.id === "custom") patch.llm_model = S.model.trim();
    else if (p.id !== S.settings.llm_provider) patch.llm_model = p.model;   // un modèle propre au fournisseur, jamais celui d'un autre
    return patch;
  }

