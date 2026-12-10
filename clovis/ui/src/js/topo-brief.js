  // --- 2.10 : topo du matin en cartes. Un lecteur en haut (voix réelle, temps restant, plage de dates), un bloc par sujet
  // (météo, agenda, tâches, mails, actualités) ; pendant la lecture, le bloc dont la voix parle s'allume.
  // Les cartes viennent de GET /api/topo/brief (clé d'appairage obligatoire) ; la lecture, la pause et l'arrêt passent par
  // le mini-lecteur (audioPress). Le niveau de voix est celui que l'app mesure (onAudioLevel, source « topo ») : à zéro, les barres retombent.
  const TB_EQ_REST = 0.14, TB_EQ_GATE = 0.03, TB_EQ_WEIGHTS = [0.72, 0.9, 1, 0.88, 0.7];
  const TB_STALE_MS = 380, TB_TICK_MS = 125, TB_PREP_POLL_MS = 3000;
  const TB_ICONS = {
    weather: '<svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="4"/><path d="M12 2v2"/><path d="M12 20v2"/><path d="m4.9 4.9 1.4 1.4"/><path d="m17.7 17.7 1.4 1.4"/><path d="M2 12h2"/><path d="M20 12h2"/><path d="m6.3 17.7-1.4 1.4"/><path d="m19.1 4.9-1.4 1.4"/></svg>',
    calendar: '<svg viewBox="0 0 24 24"><rect x="3" y="4" width="18" height="18" rx="3"/><path d="M16 2v4"/><path d="M8 2v4"/><path d="M3 10h18"/></svg>',
    tasks: '<svg viewBox="0 0 24 24"><path d="m4 12 5 5L20 6"/></svg>',
    mails: '<svg viewBox="0 0 24 24"><rect x="2" y="4" width="20" height="16" rx="2"/><path d="m22 7-8.97 5.7a1.94 1.94 0 0 1-2.06 0L2 7"/></svg>',
    news: '<svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="9"/><path d="M3 12h18"/><path d="M12 3a14 14 0 0 1 0 18"/><path d="M12 3a14 14 0 0 0 0 18"/></svg>',
    script: '<svg viewBox="0 0 24 24"><path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/></svg>',
  };
  const TB_STATUS = { ready: t("tb_status_ready"), playing: t("tb_status_playing"), paused: t("tb_status_paused"), preparing: t("tb_status_preparing"), error: t("tb_status_error"), empty: t("tb_status_empty") };
  const tb = { data: null, open: false, audio: null, audioAt: 0, tick: 0, prep: 0, ticket: 0, hist: [0, 0, 0, 0, 0], levelAt: -Infinity,
    cardsKey: "", activeId: "", note: "", busy: false, err: false };

  // --- fonctions pures (testées sous node)
  function tbPad(n) { return n < 10 ? "0" + n : String(n); }
  function tbClock(seconds) {
    const s = Math.max(0, Math.floor(seconds)), h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60);
    return h ? h + ":" + tbPad(m) + ":" + tbPad(s % 60) : tbPad(m) + ":" + tbPad(s % 60);
  }
  // Décompte : temps RESTANT (« -02:14 ») pendant la lecture, durée totale avant, « --:-- » si la durée est inconnue.
  function tbFormatCountdown(positionS, durationS, isActive) {
    const duration = Number(durationS) || 0;
    if (!(duration > 0)) return "--:--";
    if (!isActive) return tbClock(duration);
    const remaining = Math.max(0, Math.ceil(duration - Math.max(0, Number(positionS) || 0)));
    return (remaining > 0 ? "-" : "") + tbClock(remaining);
  }
  // « 8 – 9 déc. » / « Dec 8 – 9 » ; un seul jour : « 9 déc. ».
  function tbFormatDateRange(dateStr, fromStr, toStr, locale) {
    const parse = (s) => { const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(s || "")); return m ? new Date(Date.UTC(+m[1], +m[2] - 1, +m[3], 12)) : null; };
    const day = parse(dateStr);
    if (!day) return "";
    const from = parse(fromStr) || day, to = parse(toStr) || day;
    let fmt = null;
    try { fmt = new Intl.DateTimeFormat(locale || "fr-BE", { day: "numeric", month: "short", timeZone: "UTC" }); } catch (error) { fmt = null; }
    if (!fmt) return String(dateStr);
    if (+from === +to) return fmt.format(from);
    if (typeof fmt.formatRange === "function") { try { return fmt.formatRange(from, to); } catch (error) { /* repli ci-dessous */ } }
    return fmt.format(from) + " – " + fmt.format(to);
  }
  // Carte dont la voix parle à cet instant ; rien si le topo ne joue pas.
  function tbActiveCardId(segments, positionS, isActive) {
    if (!isActive || !Array.isArray(segments) || !segments.length) return "";
    const pos = Math.max(0, Number(positionS) || 0);
    for (const seg of segments) if (pos >= Number(seg.start_s) && pos < Number(seg.end_s)) return String(seg.card_id || "");
    const last = segments[segments.length - 1];
    return String((pos >= Number(last.start_s) ? last : segments[0]).card_id || "");
  }
  // Cinq barres à partir du VRAI niveau de la voix (0..1) : cinq instants récents, jamais une boucle. Niveau nul : tout retombe.
  function tbEqBarsFromLevel(level, hist) {
    const lvl = Math.min(1, Math.max(0, Number(level) || 0));
    if (lvl <= TB_EQ_GATE) return { bars: [TB_EQ_REST, TB_EQ_REST, TB_EQ_REST, TB_EQ_REST, TB_EQ_REST], hist: [0, 0, 0, 0, 0] };
    const prev = Array.isArray(hist) && hist.length === 5 ? hist : [0, 0, 0, 0, 0];
    const next = prev.slice(1).concat(lvl);
    const bars = next.map((v, i) => (v <= TB_EQ_GATE ? TB_EQ_REST : Math.min(1, TB_EQ_REST + (1 - TB_EQ_REST) * Math.min(1, v * 1.15) * TB_EQ_WEIGHTS[i])));
    return { bars, hist: next };
  }

  // Lien de source affichable : HTTPS seulement, hôte public, aucun identifiant ; sinon vide (jamais un lien reçu tel quel).
  function tbSafeUrl(raw) {
    if (typeof raw !== "string" || raw.length > 512 || !raw.startsWith("https://") || /[\s\u0000-\u001f\u007f<>"']/.test(raw)) return "";
    let u = null;
    try { u = new URL(raw); } catch (error) { return ""; }
    const host = u.hostname.toLowerCase();
    if (u.protocol !== "https:" || u.username || u.password || !host || host === "localhost" || host.endsWith(".local")
        || host.indexOf(".") < 0 || /^[\d.]+$/.test(host) || host.indexOf(":") >= 0 || (u.port && u.port !== "443")) return "";
    return u.href;
  }

  const TB_ERRORS = {
    budget: t("tb_err_budget"),
    plafond: t("topo_auto_cap"),
    quota: t("topo_auto_quota"),
    cle_refusee: t("topo_auto_badkey"),
    pas_de_modele: t("topo_auto_nomodel"),
    pas_de_cle: t("topo_auto_nokey"),
    non_relie: t("topo_need_google"),
  };
  function tbErrorText(code) {
    return typeof code === "string" && Object.prototype.hasOwnProperty.call(TB_ERRORS, code) ? TB_ERRORS[code] : t("topo_auto_other");
  }

  // --- affichage
  const tbIsTopoAudio = (audio) => !!audio && typeof audio.id === "string" && audio.id.indexOf("topo:") === 0;
  function tbAudioNow() {
    const audio = tb.audio;
    return tbIsTopoAudio(audio) && (audio.state === "playing" || audio.state === "paused") ? audio : null;
  }
  function tbPaintEq(level) {
    const box = $("tb-eq");
    if (!box) return;
    const result = tbEqBarsFromLevel(level, tb.hist);
    tb.hist = result.hist;
    const bars = box.children;
    for (let i = 0; i < bars.length && i < result.bars.length; i++) bars[i].style.transform = "scaleY(" + result.bars[i].toFixed(3) + ")";
    box.classList.toggle("live", Number(level) > TB_EQ_GATE);
  }
  function tbLink(className, href, text) {
    const a = document.createElement("a");
    a.className = className; a.href = href; a.target = "_blank"; a.rel = "noopener noreferrer"; a.textContent = text;
    a.onclick = (ev) => ev.stopPropagation();   // le lien s'ouvre seul (app Android ou navigateur) ; la carte ne réagit pas
    return a;
  }
  function tbBuildCard(card) {
    const node = document.createElement("article");
    node.className = "tb-card"; node.dataset.cid = String(card.id || ""); node.setAttribute("role", "listitem"); node.tabIndex = 0;
    const icon = document.createElement("span");
    icon.className = "tb-icon " + (card.tone === "plum" ? "plum" : "gold"); icon.setAttribute("aria-hidden", "true");
    icon.innerHTML = TB_ICONS[card.kind] || TB_ICONS.script;   // constantes du fichier, jamais un texte reçu
    const main = document.createElement("div");
    main.className = "tb-main";
    const meta = document.createElement("div"); meta.className = "tb-meta"; meta.textContent = String(card.meta || "");
    const body = document.createElement("div"); body.className = "tb-body"; body.textContent = String(card.title || "");
    main.append(meta, body);
    const items = Array.isArray(card.items) ? card.items.filter((x) => (typeof x === "string" && x) || (x && typeof x.text === "string" && x.text)) : [];
    if (items.length) {
      const list = document.createElement("ul"); list.className = "tb-items";
      for (const entry of items) {
        const li = document.createElement("li");
        const href = typeof entry === "string" ? "" : tbSafeUrl(entry.url);
        const text = typeof entry === "string" ? entry : entry.text;
        if (href) li.appendChild(tbLink("tb-item-link", href, text + " ↗")); else li.textContent = text;
        list.appendChild(li);
      }
      main.appendChild(list);
    }
    const cardUrl = tbSafeUrl(card.url), query = String(card.query || "").trim();
    let source = null;
    if (cardUrl || query) {
      const acts = document.createElement("div"); acts.className = "tb-card-acts";
      if (cardUrl) { source = tbLink("tb-act tb-src", cardUrl, (String(card.source_label || "") || t("tb_open_source")) + " ↗"); acts.appendChild(source); }
      if (query) {
        const ask = document.createElement("button");
        ask.type = "button"; ask.className = "tb-act tb-ask"; ask.textContent = t("tb_discuss");
        ask.onclick = (ev) => { ev.stopPropagation(); tbAsk(card); };
        acts.appendChild(ask);
      }
      main.appendChild(acts);
    }
    node.append(icon, main);
    const open = () => { if (source) source.click(); else tbAsk(card); };   // toucher la carte ouvre la source ; sans source, on en parle
    node.onclick = open;
    node.onkeydown = (ev) => { if (ev.key === "Enter" || ev.key === " ") { ev.preventDefault(); open(); } };
    return node;
  }
  function tbRenderCards(cards, status, errorCode) {
    const box = $("tb-cards");
    const key = cards.length
      ? cards.map((c) => [c.id, c.meta, c.title, c.url, c.query, (c.items || []).map((x) => (typeof x === "string" ? x : x.text + "@" + x.url)).join("|")].join("~")).join("§")
      : "@empty:" + (status || "") + ":" + (errorCode || "");
    if (key === tb.cardsKey) return;
    tb.cardsKey = key; tb.activeId = "";
    box.replaceChildren();
    if (!cards.length) {
      const empty = document.createElement("p"); empty.className = "tb-empty";
      empty.textContent = status === "preparing" ? t("tb_note_preparing") : status === "error" ? tbErrorText(errorCode) : t("tb_note_empty");
      box.appendChild(empty);
      return;
    }
    for (const card of cards) box.appendChild(tbBuildCard(card));
  }
  function tbPaintActive(activeId) {
    if (activeId === tb.activeId) return;
    tb.activeId = activeId;
    let target = null;
    for (const node of $("tb-cards").querySelectorAll(".tb-card")) {
      const on = !!activeId && node.dataset.cid === activeId;
      node.classList.toggle("active", on);
      if (on) target = node;
    }
    if (target && typeof target.scrollIntoView === "function") {
      try { target.scrollIntoView({ behavior: motionQuery && motionQuery.matches ? "auto" : "smooth", block: "nearest" }); } catch (error) { /* sans défilement */ }
    }
  }
  function tbRender() {
    const sheet = $("topo-brief-sheet");
    if (!sheet || sheet.hidden) return;
    const data = tb.data || {}, audio = tbAudioNow(), active = !!audio, playing = !!audio && audio.state === "playing";
    const status = audio ? audio.state : (tb.busy ? "preparing" : (tb.err && (!data.status || data.status === "empty") ? "error" : (data.status || "empty")));
    const errCode = status === "error" ? (data.error_code || "") : "";
    const pill = $("tb-status-pill");
    pill.classList.toggle("playing", playing);
    pill.classList.toggle("ready", !playing && status === "ready");
    pill.classList.toggle("preparing", !playing && status === "preparing");
    pill.classList.toggle("error", status === "error");
    $("tb-status-text").textContent = TB_STATUS[status] || TB_STATUS.empty;
    const uiLang = (window.clovisI18n && window.clovisI18n.lang) || "en", locale = uiLang === "fr" ? "fr-BE" : uiLang;
    $("tb-date").textContent = tbFormatDateRange(data.date, data.window_from, data.window_to, locale);
    const duration = Number(data.duration_s) || (audio && Number(audio.duration_s)) || 0;
    const position = audio ? audioPosition(audio, tb.audioAt, performance.now()) : 0;
    const clock = tbFormatCountdown(position, duration, active);
    $("tb-clock").textContent = clock;
    $("tb-clock").setAttribute("aria-label", t("tb_clock_aria", { time: clock }));
    const track = $("tb-track");
    track.hidden = !(duration > 0);
    if (duration > 0) {
      track.setAttribute("aria-valuemax", String(duration)); track.setAttribute("aria-valuenow", String(Math.floor(position)));
      $("tb-fill").style.width = (Math.min(1, position / duration) * 100).toFixed(1) + "%";
    }
    const pending = !!audioBar.pending, canPlay = data.can_play === true;
    const play = $("tb-play");
    play.textContent = playing ? t("tb_pause") : active ? t("tb_resume") : status === "error" ? t("tb_retry") : t("tb_play");
    play.disabled = pending || tb.busy || status === "preparing" || (!active && !canPlay);
    $("tb-stop").hidden = !active; $("tb-stop").disabled = pending;
    $("tb-redo").hidden = active || !(data.available && canPlay); $("tb-redo").disabled = tb.busy || status === "preparing";
    const noteEl = $("tb-note");
    noteEl.textContent = tb.note || audioBar.error || (pending ? audioNote().text : "") || (status === "preparing" ? t("tb_note_preparing") : status === "error" ? tbErrorText(errCode) : "");
    noteEl.classList.toggle("error", status === "error" || tb.err);
    tbRenderCards(Array.isArray(data.cards) ? data.cards : [], status, errCode);
    tbPaintActive(tbActiveCardId(data.segments, position, active));
    if (!playing || performance.now() - tb.levelAt > TB_STALE_MS) tbPaintEq(0);   // pause, silence ou niveau perdu : barres à plat
  }
  function tbSyncHome() {
    const welcome = $("welcome"), data = tb.data;
    if (!welcome) return;
    let pill = welcome.querySelector(".tb-home-pill");
    const live = !!tbAudioNow();
    const show = !!data && data.available === true && (live || data.status === "ready");
    if (!show) { if (pill) pill.hidden = true; return; }
    if (!pill) {
      pill = document.createElement("button"); pill.type = "button"; pill.className = "ux-setup-chip tb-home-pill";
      pill.onclick = () => { if (typeof uxBuzz === "function") uxBuzz(8); topoBriefOpen(); };
      welcome.insertBefore(pill, $("suggestions"));
    }
    pill.hidden = false;
    pill.textContent = live ? t("tb_home_pill_live") : t("tb_home_pill");
  }
  function tbAsk(card) {
    const query = String((card && card.query) || "").trim();
    if (!query) return;
    topoBriefClose();
    input.value = query; autoGrow(); renderAction(); input.focus();
    if (typeof uxToast === "function") uxToast(t("tb_ask_toast"));
  }

  // --- chargement et synchronisation
  async function topoBriefLoad() {
    const ticket = ++tb.ticket;
    let data = null;
    try { data = await api("/api/topo/brief"); } catch (error) { data = null; }
    if (ticket !== tb.ticket) return;
    tb.data = data && typeof data === "object" && Array.isArray(data.cards) ? data : null;
    if (tb.data && typeof orbView !== "undefined" && typeof orbView.setWeather === "function") {
      if (tb.data.weather_now && typeof tb.data.weather_now === "object") {
        orbView.setWeather(tb.data.weather_now);
      } else {
        const wCard = tb.data.cards.find((c) => c && c.kind === "weather");
        if (wCard && wCard.title) {
          const s = String(wCard.title).toLowerCase();
          const kind = /orage|storm|thunder/.test(s) ? "storm" : /neige|snow/.test(s) ? "snow"
            : /pluie|bruine|averse|rain|drizzle/.test(s) ? "rain" : /brouillard|brume|fog|mist/.test(s) ? "fog"
              : /partiel|partly|éclairc/.test(s) ? "partly" : /dégag|soleil|clear|sun/.test(s) ? "sun" : "cloudy";
          const h = new Date().getHours();
          orbView.setWeather({ kind, day: h >= 6 && h < 21 });
        }
      }
    }
    const button = $("open-brief");
    if (button) button.hidden = !(tb.data && (tb.data.available === true || tb.data.can_play === true));
    tbSyncHome();
    clearTimeout(tb.prep); tb.prep = 0;
    if (tb.open) {
      tbRender();
      if (tb.data && tb.data.status === "preparing") tb.prep = setTimeout(topoBriefLoad, TB_PREP_POLL_MS);
    }
  }
  function topoBriefSyncAudio(audio, receivedAt) {
    const before = tbIsTopoAudio(tb.audio) ? tb.audio.id : "";
    tb.audio = audio && typeof audio === "object" ? audio : null;
    tb.audioAt = Number.isFinite(receivedAt) ? receivedAt : performance.now();
    const now = tbIsTopoAudio(tb.audio) ? tb.audio.id : "";
    if ((now && (now !== before || !tb.data)) || (!now && before)) topoBriefLoad();   // lecture lancée ou finie : cartes et état frais
    tbSyncHome();
    if (tb.open) tbRender();
  }
  function topoBriefAudioLevel(level) {
    const n = Number(level);
    tb.levelAt = performance.now();
    if (tb.open) tbPaintEq(Number.isFinite(n) ? Math.min(1, Math.max(0, n)) : 0);
  }
  async function tbPlayNow(force) {
    tb.busy = true; tb.err = false; tb.note = t("tb_note_preparing"); tbRender();
    try {
      if (serverSettings && serverSettings.topo_auto !== "on") {
        await api("/api/config", { topo_auto: "on" });
        serverSettings.topo_auto = "on";
      }
      const data = await api("/api/topo/play_now", force ? { force: true } : {});
      if (data && data.ok) { tb.note = ""; tb.err = false; }
      else { tb.note = tbErrorText(data && data.error); tb.err = true; }
    } catch (error) {
      tb.note = error && error.message === "unpaired" ? unpaired() : t("topo_auto_other");
      tb.err = true;
    }
    await topoBriefLoad();
    tb.busy = false;
    tbRender();
  }
  function topoBriefOpen(preparing) {
    const sheet = $("topo-brief-sheet");
    if (!sheet || tb.open) return;
    tb.open = true; tb.hist = [0, 0, 0, 0, 0]; tb.cardsKey = ""; tb.activeId = ""; tb.note = ""; tb.err = false;
    if (preparing) tb.busy = true;
    sheet.hidden = false; sheet.classList.add("open");
    tbRender();
    topoBriefLoad().then(() => { if (preparing) { tb.busy = false; tbRender(); } });
    clearInterval(tb.tick); tb.tick = setInterval(tbRender, TB_TICK_MS);
    try { $("tb-close").focus({ preventScroll: true }); } catch (error) { /* sans focus */ }
  }
  function topoBriefClose() {
    const sheet = $("topo-brief-sheet");
    if (!sheet || !tb.open) return;
    tb.open = false; sheet.hidden = true; sheet.classList.remove("open");
    clearInterval(tb.tick); tb.tick = 0; clearTimeout(tb.prep); tb.prep = 0;
    orbView.wake();
  }
  $("open-brief").onclick = () => { if (typeof uxBuzz === "function") uxBuzz(8); topoBriefOpen(); };
  $("tb-close").onclick = topoBriefClose;
  $("tb-play").onclick = () => {
    const audio = tbAudioNow();
    if (audio) audioPress(audio.state === "playing" ? "pause" : "resume");
    else tbPlayNow(Boolean((tb.data && tb.data.status === "error") || tb.err));
  };
  $("tb-stop").onclick = () => audioPress("stop");
  $("tb-redo").onclick = () => tbPlayNow(true);
  document.addEventListener("keydown", (ev) => { if (ev.key === "Escape" && tb.open) { ev.preventDefault(); topoBriefClose(); } });
  const tbAudioLabel = $("audio-label");
  if (tbAudioLabel) {   // un appui sur le titre du mini-lecteur ouvre le topo en cartes (seulement pour le topo)
    if (typeof tbAudioLabel.setAttribute === "function") { tbAudioLabel.setAttribute("role", "button"); }
    tbAudioLabel.tabIndex = 0;
    tbAudioLabel.onclick = () => { if (tbIsTopoAudio(audioBar.cur)) topoBriefOpen(); };
    tbAudioLabel.onkeydown = (ev) => { if ((ev.key === "Enter" || ev.key === " ") && tbIsTopoAudio(audioBar.cur)) { ev.preventDefault(); topoBriefOpen(); } };
  }
