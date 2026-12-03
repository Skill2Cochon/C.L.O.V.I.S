  // ---------- réglages ----------
  function errText(error) {
    if (error && error.message === "unpaired") return t("ob_err_unpaired");
    if (!error || error instanceof TypeError || error instanceof SyntaxError) return t("ob_err_engine");
    return t("ob_err_refused", { msg: String(error.message).slice(0, 160) });
  }
  async function save(patch) {
    const data = await ctx.api("/api/config", patch);
    if (!data || data.error) throw new Error(data && data.error ? String(data.error) : t("ob_err_setting"));
    if (data.settings) set({ settings: Object.assign({}, S.settings, data.settings) });
    return data;
  }
  function saveQuiet(patch) { save(patch).catch((error) => { set({ err: errText(error) }); render(false); }); }
  async function validate(patch, nextScreen) {
    if (S.busy) return;
    set({ busy: true, err: "" }); render(false);
    try { await save(patch); }
    catch (error) { set({ busy: false, err: errText(error) }); render(false); return; }
    set({ busy: false });
    nextScreen();
  }

  // ---------- mascotte vivante dans l'accueil (bulle BD + formes 3D morphables) ----------
  let obRaf = 0, obT = 0, obLast = 0, obLevel = 0, obFlash = { mood: "", until: 0 };
  const obReduced = () => !!window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  function obMood() {
    if (obFlash.mood && performance.now() < obFlash.until) return obFlash.mood;
    if (!S) return "rest";
    if (S.screen === "a1") return "happy";
    if (S.screen === "a2") return S.testing ? "think" : S.keyCode === "ok" ? "happy" : S.keyCode && !KEY_PASS.includes(S.keyCode) ? "interro" : "ask";
    if (S.screen === "a3") return accessGate() ? "happy" : "listen";
    if (S.screen === "trial") return S.trial && S.trial.heard ? "happy" : "listen";
    if (S.screen === "ready") return "notify";
    if (S.screen === "status") return "interro";
    if (S.screen === "name" || S.screen === "wake" || S.screen === "lang") return "ask";
    if (S.screen === "enroll") {
      const ph = S.enroll ? S.enroll.phase : "idle";
      if (ph === "word" || ph === "alone" || ph === "presence" || ph === "reading") return "listen";
      if (ph === "finishing") return "think";
      if (ph === "done") return "happy";
      if (ph === "fail" || ph === "paused") return "interro";
      if (S.ambient && S.ambient.checking) return "listen";
      if (S.ambient && S.ambient.state === "loud") return "interro";
      return "notify";
    }
    return "rest";
  }
  function paintObMascot(now) {
    obRaf = 0;
    if (!S || !S.open || document.hidden) return;
    const cv = $(".ob-mascot-cv");
    if (!cv || !window.clovisMascot) return;
    const dt = obLast ? Math.min(0.08, Math.max(0.01, (now - obLast) / 1000)) : 0.016;
    obLast = now;
    obT += dt;
    const mood = obMood();
    const cyc = obT % 4.3;
    const blink = !obReduced() && mood !== "happy" && mood !== "love" && cyc > 4.12 ? Math.sin(((cyc - 4.12) / 0.18) * Math.PI) : 0;
    window.clovisMascot.paintCanvas(cv, { mood, t: obT, level: obLevel, blink, still: obReduced(), shadow: true });
    if (!obReduced()) obRaf = requestAnimationFrame(paintObMascot);
  }
  function startObMascot() {
    if (obRaf) { cancelAnimationFrame(obRaf); obRaf = 0; }
    obLast = 0;
    obRaf = requestAnimationFrame(paintObMascot);
  }
  function stopObMascot() {
    if (obRaf) { cancelAnimationFrame(obRaf); obRaf = 0; }
  }

  // ---------- rendu et parcours ----------
  const mainAfter = (id) => { const i = S.route.indexOf(id); return i >= 0 && i + 1 < S.route.length ? S.route[i + 1] : "trial"; };
  function show(screen) {
    clearTimers(); cancelEnroll(); leaveTrial();
    set({ screen, err: "", testing: false });
    if (screen === "a3") set({ access: readAccess() });
    if (screen === "trial") { startTrial(); return; }
    render(true);
  }
  function render(entered) {
    if (!S || !S.open) return;
    const sc = SCREENS[S.screen];
    const ae = document.activeElement, keep = ae && ae.dataset ? ae.dataset.k : null;
    const keyField = $("#ob-key"), typedKey = keyField && keyField.dataset.p === S.provider ? keyField.value : "";
    $("#ob-who").textContent = S.screen === "status" ? "Clovis" : S.name;
    $("#ob-count").textContent = COUNTS[S.screen] || "";
    $("#ob-cancel").hidden = !canCancel(); $("#ob-cancel").disabled = !!S.busy;
    $("#ob-dots").innerHTML = DOT_SCREENS.includes(S.screen) ? DOT_SCREENS.map((id) => `<i class="${id === S.screen ? "cur" : DOT_SCREENS.indexOf(id) < DOT_SCREENS.indexOf(S.screen) ? "done" : ""}"></i>`).join("") : "";
    const stage = `<div class="ob-stage"><button type="button" class="ob-mascot-btn" data-act="ob-pet" aria-label="${esc(shownName())}"><canvas class="ob-mascot-cv" data-size="112" aria-hidden="true"></canvas></button></div>`;
    const bubble = `<div class="ob-bubble">${sayLines(sc.say())}</div>`;
    $("#ob-feed").innerHTML = `<section class="ob-turn${entered ? " enter" : ""}" id="ob-now" aria-label="${esc(sc.say()[0].replace(/<[^>]+>/g, ""))}">${stage}${bubble}<div class="ob-block">${sc.block()}</div></section>`;
    $("#ob-dock").innerHTML = (S.err ? `<p class="ob-err" role="alert">${esc(S.err)}</p>` : "") + sc.dock();
    const fresh = $("#ob-key"); if (fresh && typedKey) fresh.value = typedKey;
    const live = $("#ob-now [data-live]"), text = live ? (live.dataset.live || live.textContent.trim()) : "";
    if (text !== lastLive) { lastLive = text; $("#ob-live").textContent = text; }
    if (keep) { const el = root.querySelector(`[data-k="${CSS.escape(keep)}"]`); if (el && !el.disabled) el.focus({ preventScroll: true }); }
    if (entered) $("#ob-feed").scrollTop = 0;
    startObMascot();
  }

  // ---------- événements ----------
  async function onClick(ev) {
    const el = ev.target.closest("[data-act]");
    if (!el || el.disabled || !S) return;
    const act = el.dataset.act, val = el.dataset.val;
    switch (act) {
      case "next": return stepNext();
      case "lang": set({ langSel: val }); break;
      case "lang-more": set({ langMore: true }); break;
      case "name-open": set({ nameTyped: "", nameErr: "", prevName: S.name, prevForm: S.wakeForm, names: readNames() }); show("name"); return;
      case "name": set({ name: val, nameErr: "" }); break;
      case "name-typed": takeTyped(); break;
      case "name-next": if (S.name) show("wake"); return;
      case "name-back": set({ name: S.prevName || S.name, wakeForm: S.prevForm || S.wakeForm }); show("a1"); return;
      case "wake": set({ wakeForm: val }); break;
      case "wake-next": if (isDefaultName()) { applyName(); show("a1"); } else openEnroll("a1"); return;
      case "keep-clovis": cancelEnroll(); set({ name: "Jarvis", enroll: freshEnroll() }); applyName(); show("a1"); return;
      case "enroll-voice": nativeCall("setEnrollTarget", "wake"); openEnroll("trial"); return;
      case "check-ambient": set({ ambient: { checking: true, state: "", db: 0 } }); render(false); nativeCall("checkAmbientNoise"); return;
      case "ob-pet": obFlash = { mood: "love", until: performance.now() + 1400 }; startObMascot(); return;
      case "enroll-start": cancelEnroll(); enrollStart(); return;
      case "enroll-back": leaveEnroll(); return;
      case "enroll-resume": { const back = S.enroll.resume || "word"; set({ enroll: Object.assign({}, S.enroll, { phase: back, msg: "", left: READING_S }) }); render(false); later(recordNext, 400); return; }
      case "provider": {
        const field = $("#ob-key");
        if (field && val !== S.provider) field.value = "";   // changer de fournisseur vide le champ clé
        set({ provider: val, keyCode: null, testing: false, err: "" });
        break;
      }
      case "try": tryKey(); return;
      case "fix": { set({ keyCode: null }); render(false); const f = $("#ob-key"); if (f) f.focus(); return; }
      case "later-key": return closeFlow();
      case "listen": set({ listen: val }); break;
      case "news-topic": {
        const cur = Array.isArray(S.newsTopics) ? S.newsTopics : [];
        set({ newsTopics: cur.includes(val) ? cur.filter((x) => x !== val) : cur.concat(val) });
        break;
      }
      case "perm": nativeCall("requestPhoneAccess", val); return;
      case "app-details": nativeCall("openAppDetails"); return;
      case "retry-server": nativeCall("retryServer"); return;   // l'application relance le serveur intégré, puis recharge la page
      case "back-termux": nativeCall("backToTermux"); return;
      case "not-now": ctx.api("/api/intro/reduced_later", {}).catch(() => null); return closeFlow();
      case "pass": return validate({ onboarding_done: "on", onboarding_step: 4, onboarding_replay: "off" }, () => closeFlow(true));
      case "review": set({ route: ["a1", "a2", "a3", "trial"], review: true, keyCode: "ok" }); show("a1"); return;
      case "go": return finish();
      case "cancel": return cancel();
      default: return;
    }
    render(false);
  }
  function stepNext() {
    const id = S.screen, after = () => show(mainAfter(id));
    if (id === "lang") return validate({ ui_lang: S.langSel }, () => { if (S.langSel !== window.clovisI18n.lang) window.clovisI18n.reload(S.langSel); else after(); });
    if (id === "a1") return validate(Object.assign({ welcome_read: "on", onboarding_step: 1 }, S.fresh ? { phone_backend: "app" } : {}), after);
    if (id === "a2") return KEY_PASS.includes(S.keyCode) && prov() ? validate(Object.assign(providerPatch(), { onboarding_step: 2 }), after) : undefined;
    if (id === "a3") return accessGate() ? validate(Object.assign({ listen_mode: S.listen, onboarding_step: 3 }, S.reduced ? {} : { topo_news_topics: S.newsTopics || [] }), after) : undefined;
    if (id === "enroll" && S.enroll.phase === "done") return leaveEnroll();
    return undefined;
  }
  function canCancel() { return !!(S && S.open && S.replaying && !S.fresh && S.screen !== "status"); }
  function cancel() {
    if (!canCancel() || S.busy) return;
    nativeCall("stopSpeaking");
    return validate({ onboarding_done: "on", onboarding_step: 4, onboarding_replay: "off" }, () => closeFlow(false));
  }
  // « C'est parti » : l'accueil est terminé. Accueil réduit : rien d'autre que le verrou levé (onboarding_done reste on).
  function finish() {
    if (S.reduced) return closeFlow(true);
    const patch = { onboarding_done: "on", onboarding_step: 4, onboarding_replay: "off" };
    if (releaseText) patch.whatsnew_seen = releaseText;
    return validate(patch, () => closeFlow(true));
  }
  async function closeFlow(ready) {
    stopObMascot(); clearTimers(); cancelEnroll(); leaveTrial();
    await setLock(false);
    writeLocal(REPLAY_MARK, "");
    const wake = S ? wakeText() : "Hey Jarvis";
    if (S) S = Object.assign({}, S, { open: false });
    root.hidden = true;
    document.body.classList.remove("ob-on");
    ctx.onClosed(ready ? { ready: true, wake } : null);
  }
  function onInput(ev) {
    const el = ev.target, k = el.dataset.in;
    if (k === "nameTyped") set({ nameTyped: el.value, nameErr: "" });
    else if (k === "endpoint") { set({ endpoint: el.value, keyCode: null }); const e = $("#ob-eperr"); if (e) e.hidden = !epBad(); }
    else if (k === "model") set({ model: el.value, keyCode: null });
    else if (k === "key" && S.keyCode) { set({ keyCode: null }); const r = $("#ob-keyres"); if (r) { r.className = "ob-muted"; r.textContent = ""; } $("#ob-dock").innerHTML = SCREENS.a2.dock(); }
  }
  function onKey(ev) {
    if (ev.key !== "Enter") return;
    const k = ev.target.dataset && ev.target.dataset.in;
    if (k === "nameTyped") { ev.preventDefault(); takeTyped(); render(false); }
    if (k === "key") { ev.preventDefault(); tryKey(); }
  }
  // Retour d'une page Android : l'app rappelle onPhoneAccess (onResume) ; l'écran se coche tout seul.
  function onAccess() {
    if (!S || !S.open || S.screen !== "a3") return;
    set({ access: readAccess() });
    render(false);
  }

  // ---------- ouverture, reprise, fermeture ----------
  // Installation neuve : aucune clé enregistrée, moteur du téléphone pas encore « app », app 1.24 et plus.
  function freshInstall(settings, hasKeys, replayed) {
    return !replayed && "phone_backend" in settings && settings.phone_backend !== "app" && has("getAppVersion")
      && !Object.keys(hasKeys).some((id) => hasKeys[id] === true);
  }
  // replay-pure:begin
  // Décisions pures sur la marque de rejeu. « Annuler » : rejeu direct, ou rechargement pendant un rejeu (marque ET clé
  // enregistrée, donc jamais une première installation). Une marque refusée ou périmée est effacée.
  function replayVerdict(marked, direct, keyed, fresh) {
    const show = direct === true || (marked === true && keyed === true && fresh !== true);
    return { show, clear: marked === true && !show };
  }
  function replayStale(onboardingDone, marked) { return onboardingDone === "on" && marked === true; }
  // 1.41 : l'état « rejeu » vit côté serveur (onboarding_replay) quand il le connaît ; serveur ancien : marque locale.
  function replayMarked(settings, local) { return (!!settings && settings.onboarding_replay === "on") || local === true; }
  function replayLeftOn(settings) { return !!settings && settings.onboarding_done === "on" && settings.onboarding_replay === "on"; }
  function anyKey(hasKeys) { return Object.keys(hasKeys).some((id) => hasKeys[id] === true); }
  // replay-pure:end
  async function keyProbe(settings, hasKeys) {
    const id = String(settings.llm_provider || "deepseek");
    if (hasKeys[id] !== true) return { id, code: "no_key" };
    const wait = new Promise((resolve) => setTimeout(() => resolve({ code: "network" }), TEST_WAIT_MS));
    const test = ctx.api("/api/llm/test", id === "custom" ? { provider: id, model: String(settings.llm_model || "") } : { provider: id }).then((t) => ({ code: t && t.ok === true ? "ok" : String(t && t.code || "network") })).catch(() => ({ code: "network" }));
    return Object.assign({ id }, await Promise.race([test, wait]));
  }
  // Les écrans à montrer, dans l'ordre fixe A1, A2, A3, essai ; les écrans déjà faits sont sautés (cahier 3.3).
  function buildRoute(o) {
    if (o.reduced) return ["a3", "trial"];
    const route = [];
    if (!o.welcome && o.uiLang === "auto") route.push("lang");   // premier lancement seulement : ui_lang encore « auto »
    if (!o.welcome) route.push("a1");
    if (!(o.keyed && (o.code === "ok" || o.code === "rate"))) route.push("a2");
    if (!(o.welcome && o.access && accessOk(o.access))) route.push("a3");
    return route.length ? route.concat("trial") : ["ready"];
  }
  async function open(settings, hasKeys, o) {
    const replayed = o.replayed === true, reduced = o.reduced === true, access = readAccess();
    const welcome = settings.welcome_read === "on", id = String(settings.llm_provider || "deepseek");
    const probe = reduced ? { id, code: "no_key" } : await keyProbe(settings, hasKeys);
    const route = buildRoute({ uiLang: String(settings.ui_lang || ""), reduced, welcome, keyed: hasKeys[id] === true, code: probe.code, access });
    const fresh = freshInstall(settings, hasKeys, replayed);
    const verdict = replayVerdict(replayMarked(settings, readLocal(REPLAY_MARK) === "1"), replayed, anyKey(hasKeys), fresh);
    if (verdict.clear) writeLocal(REPLAY_MARK, "");
    const d = ctx.display();
    S = { open: true, screen: route[0], route, settings: Object.assign({}, settings), hasKeys: Object.assign({}, hasKeys), busy: false, err: "", reduced, review: false,
      name: String(settings.assistant_name || "Jarvis") || "Jarvis", wakeForm: settings.wake_form === "name" ? "nom" : "hey", names: readNames(), nameTyped: "", nameErr: "",
      enroll: freshEnroll(), back: "a1", host: readHost(), provider: id, langSel: window.clovisI18n.lang, langMore: false, recommended: id,
      keyCode: hasKeys[id] === true ? probe.code : null,
      testing: false, endpoint: String(settings.llm_base_url || ""), model: "", listen: String(settings.listen_mode || "continuous"),
      newsTopics: Array.isArray(settings.topo_news_topics) ? settings.topo_news_topics.slice() : [],
      access, trial: { heard: false, over: false, noprint: false }, ambient: { checking: false, state: "", db: 0 },
      replaying: verdict.show, fresh, lockOn: false, sound: d.sound === "off" ? "off" : "on" };
    root.hidden = false;
    document.body.classList.add("ob-on");
    show(route[0]);
  }
  function showStatus() {
    S = { open: true, screen: "status", route: ["status"], name: "Jarvis", wakeForm: "hey", settings: {}, hasKeys: {}, busy: false, err: "", enroll: freshEnroll(), trial: {} , names: [], host: readHost() };
    root.hidden = false;
    document.body.classList.add("ob-on");
    render(true);
  }
  async function loadSettings() {
    const data = await ctx.api("/api/settings");
    return data && data.settings && data.schema && data.schema.onboarding_done ? data : null;
  }
  async function introView() { try { const v = await ctx.api("/api/intro?moment=poll"); return v && !v.error ? v : null; } catch (error) { return null; } }
  async function check() {
    try {
      const data = await loadSettings();
      if (!data) return false;
      const settings = data.settings, hasKeys = data.has_keys || {};
      if (replayStale(settings.onboarding_done, readLocal(REPLAY_MARK) === "1")) writeLocal(REPLAY_MARK, "");
      if (replayLeftOn(settings)) ctx.api("/api/config", { onboarding_replay: "off" }).catch(() => null);   // accueil fini : plus de rejeu en cours
      const view = await introView();
      releaseText = view && view.whatsnew && typeof view.whatsnew.release === "string" ? view.whatsnew.release : "";
      if (settings.onboarding_done === "off") { await open(settings, hasKeys, {}); return true; }
      const access = readAccess();
      if (access && !accessOk(access) && view && Number(view.reduced_later) < 2) { await open(settings, hasKeys, { reduced: true }); return true; }
      return true;
    } catch (error) {
      if (error && error.message === "unpaired") { showStatus(); return true; }   // 401 : ni accueil ni fil, un écran d'état
      return false;   // moteur arrêté ou ancien serveur : la page reste telle quelle
    }
  }
  // « Rejouer l'accueil » : remet onboarding_done à off et l'étape à 0 ; aucune autorisation ni aucun autre réglage n'est touché.
  async function replay() {
    const data = await loadSettings().catch(() => null);
    if (!data) return false;
    const saved = await ctx.api("/api/config", { onboarding_done: "off", onboarding_step: 0, onboarding_replay: "on" }).catch(() => null);
    if (!saved || saved.error) return false;
    writeLocal(REPLAY_MARK, "1");   // le rejeu survit à un rechargement : check() rouvre l'accueil avec « Annuler »
    const view = await introView();
    releaseText = view && view.whatsnew && typeof view.whatsnew.release === "string" ? view.whatsnew.release : releaseText;
    await open(Object.assign({}, data.settings, saved.settings || {}, { onboarding_done: "off", onboarding_step: 0 }), data.has_keys || {}, { replayed: true });
    return true;
  }
  function notify(name, args) {
    if (!S || !S.open) return;
    if (name === "onAudioLevel") { obLevel = Math.min(1, Math.max(0, Number(args[0]) || 0)); return; }
    if (name === "onAmbientNoise") {
      const d = args[0] || {};
      set({ ambient: { checking: false, state: d.ok ? String(d.state || "calm") : "noisy", db: Number(d.db) || 0 } });
      if (S.screen === "enroll") render(false);
      return;
    }
    if (name === "onPhoneAccess") onAccess();
    else if (name === "onEnrollStep" && S.screen === "enroll") onEnrollStep(args[0] || {});
    else if (name === "onEnrollDone" && S.screen === "enroll") onEnrollDone(args[0] || {});
    else if (name === "onSpeechState" && S.screen === "trial" && args[0] === "listening" && !S.trial.heard) { set({ trial: Object.assign({}, S.trial, { heard: true, over: false }) }); render(false); }
  }
  function attach(context) {
    ctx = context;
    root = document.getElementById("ob");
    root.addEventListener("click", onClick);
    root.addEventListener("input", onInput);
    root.addEventListener("keydown", onKey);
    document.addEventListener("visibilitychange", () => { if (document.hidden) stopObMascot(); else { onAccess(); if (S && S.open) startObMascot(); } });
    const api = { check, replay, notify, swallowSpeech, isOpen: () => !!(S && S.open), refreshColors: () => {} };
    window.clovisObApi = api;
    return api;
  }
  // Le panneau Connexions et le champ de clé des réglages reprennent ces tables (mêmes libellés, mêmes phrases).
  const frozenRows = (rows) => Object.freeze(rows.map((row) => Object.freeze(Object.assign({}, row))));
  const catalog = Object.freeze({ providers: frozenRows(PROVIDERS), perms: frozenRows(PERMS), results: Object.freeze(Object.assign({}, KEY_RESULTS)),
    accessMap, separationWeak, readLocal, writeLocal, keyView });
