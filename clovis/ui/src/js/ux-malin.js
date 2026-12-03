  // --- UX intelligente & prédictive (2.0) : suggestions adaptatives, suites contextuelles, copie/réécoute/réessai,
  // recherche instantanée dans les Réglages, gestes de glissement (swipe), brouillon auto et retours haptiques/toasts.
  const UX_DRAFT_STORE = "clovisDraft";
  const UX_HABITS_STORE = "clovisHabits";
  let uxLastPrompt = "", uxToastTimer = 0, uxSearchAdvWasOpen = false;

  function uxBuzz(ms) {
    try {
      if (motionQuery && motionQuery.matches) return;
      if (navigator && typeof navigator.vibrate === "function") navigator.vibrate(ms || 10);
    } catch (error) { /* vibration indisponible */ }
  }

  function uxToast(message) {
    if (!message) return;
    let node = document.querySelector(".ux-toast");
    if (!node) {
      node = document.createElement("div");
      node.className = "ux-toast";
      node.setAttribute("role", "status");
      node.setAttribute("aria-live", "polite");
      document.body.appendChild(node);
    }
    node.textContent = String(message);
    node.classList.add("on");
    clearTimeout(uxToastTimer);
    uxToastTimer = setTimeout(() => node.classList.remove("on"), 1700);
  }

  function uxCopyText(text) {
    const clean = String(text || "").trim();
    if (!clean) return;
    const done = () => { uxBuzz(12); uxToast(t("ux_copied")); };
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      navigator.clipboard.writeText(clean).then(done, () => uxCopyFallback(clean, done));
    } else uxCopyFallback(clean, done);
  }
  function uxCopyFallback(text, done) {
    try {
      const ta = document.createElement("textarea");
      ta.value = text; ta.setAttribute("readonly", "");
      ta.style.position = "fixed"; ta.style.opacity = "0";
      document.body.appendChild(ta); ta.select();
      document.execCommand("copy");
      ta.remove(); done();
    } catch (error) { /* presse-papiers indisponible */ }
  }

  // --- bulle de réflexion animée dans le fil ---
  function uxSetThinking(on) {
    const existing = feed.querySelector(".ux-thinking");
    if (!on) { if (existing) existing.remove(); return; }
    if (existing) { scrollFeed(); return; }
    const box = document.createElement("div");
    box.className = "ux-thinking";
    box.setAttribute("aria-live", "polite");
    box.innerHTML = '<span class="ux-dots" aria-hidden="true"><i></i><i></i><i></i></span><span>' + t("ux_thinking") + "</span>";
    feed.appendChild(box);
    scrollFeed();
  }

  // --- bandeau de dictée vocale en direct juste au-dessus de la zone de saisie ---
  function uxEnsureVoiceLive() {
    const foot = document.querySelector("footer");
    if (!foot) return null;
    let bar = foot.querySelector(".ux-voice-live");
    if (!bar) {
      bar = document.createElement("div");
      bar.className = "ux-voice-live";
      bar.hidden = true;
      bar.setAttribute("aria-live", "polite");
      foot.prepend(bar);
    }
    return bar;
  }
  function uxSetVoiceLive(text) {
    const bar = uxEnsureVoiceLive();
    if (!bar) return;
    const clean = String(text || "").trim();
    bar.hidden = !clean;
    bar.textContent = clean;
  }

  // --- barre de suites prédictives dans la zone du pouce (juste au-dessus du champ) ---
  function uxEnsureQuickBar() {
    const foot = document.querySelector("footer");
    if (!foot) return null;
    let bar = foot.querySelector(".ux-quick-bar");
    if (!bar) {
      bar = document.createElement("div");
      bar.className = "ux-quick-bar";
      bar.hidden = true;
      const composer = foot.querySelector(".composer");
      if (composer) foot.insertBefore(bar, composer); else foot.prepend(bar);
    }
    return bar;
  }
  function uxClearFollowUps() {
    const bar = document.querySelector(".ux-quick-bar");
    if (bar) { bar.replaceChildren(); bar.hidden = true; }
  }
  function uxShowFollowUps(replyText, expectsAnswer) {
    const bar = uxEnsureQuickBar();
    if (!bar || !replyText || document.body.classList.contains("empty")) return;
    const raw = String(replyText || "").trim();
    const low = raw.toLowerCase();
    const picks = [];
    if (expectsAnswer || /\?\s*$/.test(raw)) {
      picks.push(t("ux_fu_yes"), t("ux_fu_no"), t("ux_fu_shorter"));
    } else if (/agenda|rendez-vous|\brdv\b|calend|meeting|event|horaire|demain|schedule/i.test(low)) {
      picks.push(t("ux_fu_tomorrow"), t("ux_fu_add_event"), t("ux_sugg_tasks"));
    } else if (raw.length > 180) {
      picks.push(t("ux_fu_shorter"), t("ux_fu_more"));
    } else {
      picks.push(t("ux_fu_more"), t("ux_fu_shorter"));
    }
    bar.replaceChildren();
    for (const label of picks) {
      const b = document.createElement("button");
      b.type = "button"; b.className = "ux-qchip"; b.textContent = label;
      b.onclick = () => {
        uxBuzz(8);
        uxClearFollowUps();
        if (label.endsWith("…")) {
          input.value = label.slice(0, -1) + " ";
          autoGrow(); renderAction(); input.focus();
        } else {
          send(label, { fromUser: true });
        }
      };
      bar.appendChild(b);
    }
    bar.hidden = false;
  }

  // --- micro-actions sous chaque réponse (Copier / Réécouter) et Réessayer sous les erreurs ---
  function uxEnhanceBubble(node, className, text) {
    if (!node) return;
    const clean = String(text || "").trim();
    if (className === "msg clovis" && clean) {
      const row = document.createElement("div");
      row.className = "msg-acts";
      const copyBtn = document.createElement("button");
      copyBtn.type = "button"; copyBtn.className = "msg-act"; copyBtn.textContent = t("ux_copy");
      copyBtn.onclick = () => uxCopyText(clean);
      const replayBtn = document.createElement("button");
      replayBtn.type = "button"; replayBtn.className = "msg-act"; replayBtn.textContent = t("ux_replay");
      replayBtn.onclick = () => { uxBuzz(8); speak(clean); };
      row.append(copyBtn, replayBtn);
      node.appendChild(row);
    } else if (className === "msg error" && uxLastPrompt) {
      const retry = document.createElement("button");
      retry.type = "button"; retry.className = "msg-act retry"; retry.textContent = t("ux_retry");
      const again = uxLastPrompt;
      retry.onclick = () => { uxBuzz(10); retry.remove(); send(again, { fromUser: true }); };
      node.appendChild(retry);
    }
  }

  // --- mémoire locale légère des habitudes courtes (hors secrets/nombres longs, jamais envoyée) ---
  function uxReadHabits() {
    try {
      const parsed = JSON.parse(localStorage.getItem(UX_HABITS_STORE) || "[]");
      return Array.isArray(parsed) ? parsed.filter((x) => x && typeof x.text === "string" && Number.isFinite(x.n)) : [];
    } catch (error) { return []; }
  }
  function uxTrackHabit(promptText) {
    const clean = String(promptText || "").trim();
    uxLastPrompt = clean;
    if (clean.length < 4 || clean.length > 46) return;
    if (/@|https?:\/\/|sk-|\d{6,}/i.test(clean)) return;
    try {
      const list = uxReadHabits();
      const low = clean.toLowerCase();
      const found = list.find((x) => x.text.toLowerCase() === low);
      if (found) { found.n = Math.min(99, found.n + 1); found.at = Date.now(); }
      else list.push({ text: clean, n: 1, at: Date.now() });
      list.sort((a, b) => (b.n - a.n) || (b.at - a.at));
      localStorage.setItem(UX_HABITS_STORE, JSON.stringify(list.slice(0, 8)));
    } catch (error) { /* stockage indisponible */ }
  }

  function uxPredictiveSuggestions() {
    const hour = new Date().getHours();
    let base;
    if (hour >= 5 && hour < 12) base = [t("ux_sugg_agenda"), t("sugg_notifs"), t("ux_sugg_tasks"), t("sugg_whatsapp")];
    else if (hour >= 12 && hour < 18) base = [t("sugg_notifs"), t("sugg_whatsapp"), t("sugg_sms"), t("sugg_call")];
    else if (hour >= 18 && hour < 23) base = [t("ux_sugg_alarm"), t("ux_sugg_agenda"), t("sugg_notifs"), t("sugg_sms")];
    else base = [t("ux_sugg_alarm"), t("ux_sugg_note"), t("ux_sugg_tasks"), t("sugg_notifs")];
    const top = uxReadHabits().find((h) => h.n >= 2 && !base.some((b) => b.toLowerCase() === h.text.toLowerCase()));
    if (top) base = [top.text].concat(base.slice(0, 3));
    return base.map((text, idx) => ({ text, habit: !!(top && idx === 0) }));
  }

  // --- puce prédictive « Prochain réglage utile » sur l'accueil (disparaît dès que tout est prêt) ---
  function uxRefreshSmartBanner() {
    const welcome = $("welcome");
    if (!welcome) return;
    let chip = welcome.querySelector(".ux-setup-chip");
    let label = "", targetView = "";
    if (link.key === false) { label = t("ux_setup_key"); targetView = "modele"; }
    else if (link.portal === false) { label = t("ux_setup_access"); targetView = "savoir"; }
    else if (native) {
      const vp = nativeJson("getVoiceprint", null);
      if (vp && vp.enrolled === false) { label = t("ux_setup_voice"); targetView = "eveil"; }
    }
    if (!label) { if (chip) chip.hidden = true; return; }
    if (!chip) {
      chip = document.createElement("button");
      chip.type = "button";
      chip.className = "ux-setup-chip";
      const sugg = $("suggestions");
      if (sugg) welcome.insertBefore(chip, sugg); else welcome.appendChild(chip);
    }
    chip.hidden = false;
    chip.textContent = label;
    chip.onclick = () => { uxBuzz(10); openSheetOn(targetView); };
  }

  // --- recherche instantanée dans les Réglages + gestes de glissement + touche Échap ---
  function uxInstallSettingsSearch() {
    const mainView = document.querySelector('#sheet .view[data-view="main"]');
    if (!mainView || mainView.querySelector(".set-search")) return;
    const head = mainView.querySelector(".view-head");
    const box = document.createElement("div");
    box.className = "set-search-wrap";
    const field = document.createElement("input");
    field.type = "text"; field.className = "set-search";
    field.autocomplete = "off"; field.spellcheck = false;
    field.placeholder = t("ux_search_settings");
    field.setAttribute("aria-label", t("ux_search_settings"));
    const empty = document.createElement("div");
    empty.className = "hint set-empty"; empty.hidden = true;
    empty.textContent = t("ux_no_settings_match");
    box.append(field, empty);
    if (head) head.after(box); else mainView.prepend(box);

    const filter = () => {
      const q = field.value.trim().toLowerCase();
      const adv = $("advanced");
      if (q && !uxSearchAdvWasOpen) { uxSearchAdvWasOpen = adv.open; adv.open = true; }
      else if (!q) { adv.open = uxSearchAdvWasOpen; }
      let shown = 0;
      for (const cat of mainView.querySelectorAll(".cat[data-cat]")) {
        if (!q) { cat.classList.remove("ux-hide"); if (!cat.hidden) shown++; continue; }
        const id = cat.dataset.cat;
        const pane = document.querySelector('#sheet .view[data-view="' + id + '"]');
        const hay = (cat.textContent + " " + (pane ? pane.textContent : "")).toLowerCase();
        const hit = !cat.hidden && hay.includes(q);
        cat.classList.toggle("ux-hide", !hit);
        if (hit) shown++;
      }
      for (const list of mainView.querySelectorAll(".list")) {
        const any = !!list.querySelector(".cat:not([hidden]):not(.ux-hide)");
        list.classList.toggle("ux-hide", !any);
      }
      empty.hidden = !q || shown > 0;
    };
    field.addEventListener("input", filter);
    field.dataset.uxClear = "1";
  }
  function uxResetSettingsSearch() {
    const field = document.querySelector("#sheet .set-search");
    if (!field || !field.value) return;
    field.value = "";
    field.dispatchEvent(new Event("input"));
  }

  function uxInstallSheetGestures() {
    const inner = document.querySelector("#sheet .inner");
    const scroller = $("sheet-scroll");
    if (!inner || !scroller) return;
    let sx = 0, sy = 0, tracking = false, mode = "";
    inner.addEventListener("touchstart", (ev) => {
      if (ev.touches.length !== 1) return;
      sx = ev.touches[0].clientX; sy = ev.touches[0].clientY;
      tracking = true; mode = "";
    }, { passive: true });
    inner.addEventListener("touchmove", (ev) => {
      if (!tracking || ev.touches.length !== 1) return;
      const dx = ev.touches[0].clientX - sx, dy = ev.touches[0].clientY - sy;
      if (!mode) {
        if (Math.abs(dy) > 14 && dy > 0 && scroller.scrollTop <= 2) mode = "down";
        else if (Math.abs(dx) > 16 && dx > 0 && sx < 56) mode = "back";
      }
      if (mode === "down" && dy > 0) inner.style.transform = "translateY(" + Math.min(140, Math.round(dy * 0.55)) + "px)";
    }, { passive: true });
    const finish = (ev) => {
      if (!tracking) return;
      tracking = false;
      inner.style.transform = "";
      const touch = (ev.changedTouches && ev.changedTouches[0]) || null;
      if (!touch) return;
      const dx = touch.clientX - sx, dy = touch.clientY - sy;
      if (mode === "down" && dy > 78 && scroller.scrollTop <= 2) { uxBuzz(8); closeSheet(); }
      else if (mode === "back" && dx > 72) {
        const cur = document.querySelector("#sheet .view:not([hidden])");
        if (cur && cur.dataset.view !== "main") { uxBuzz(8); showView("main"); }
      }
    };
    inner.addEventListener("touchend", finish, { passive: true });
    inner.addEventListener("touchcancel", finish, { passive: true });
    document.addEventListener("keydown", (ev) => {
      if (ev.key !== "Escape" || !$("sheet").classList.contains("open")) return;
      const cur = document.querySelector("#sheet .view:not([hidden])");
      if (cur && cur.dataset.view !== "main") showView("main"); else closeSheet();
    });
  }

  // --- voyants d'en-tête interactifs + brouillon automatique du champ texte ---
  function uxWireInteractions() {
    const dotKey = $("dot-key"), dotPortal = $("dot-portal"), stateWord = $("state-word");
    if (dotKey) {
      dotKey.setAttribute("role", "button"); dotKey.tabIndex = 0;
      dotKey.onclick = () => { uxBuzz(8); openSheetOn("modele"); };
    }
    if (dotPortal) {
      dotPortal.setAttribute("role", "button"); dotPortal.tabIndex = 0;
      dotPortal.onclick = () => { uxBuzz(8); openSheetOn("savoir"); };
    }
    if (stateWord) {
      stateWord.setAttribute("role", "button"); stateWord.tabIndex = 0;
      stateWord.onclick = () => {
        uxBuzz(8);
        if (stoppable()) $("stop").click(); else toggleListening();
      };
    }
    try {
      const savedDraft = sessionStorage.getItem(UX_DRAFT_STORE) || "";
      if (savedDraft && !input.value) { input.value = savedDraft; autoGrow(); }
    } catch (error) { /* sessionStorage indisponible */ }
    input.addEventListener("input", () => {
      if (input.value.trim()) uxClearFollowUps();
      try {
        if (input.value) sessionStorage.setItem(UX_DRAFT_STORE, input.value);
        else sessionStorage.removeItem(UX_DRAFT_STORE);
      } catch (error) { /* sessionStorage indisponible */ }
    });
    uxInstallSettingsSearch();
    uxInstallSheetGestures();
  }
