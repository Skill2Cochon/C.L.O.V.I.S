  // --- mot d'éveil cité dans les textes : réglage de l'app wake_phrase (« hey » : « Hey Jarvis », « nom » : « Jarvis »).
  // Ancien APK (état sans wakePhrase) : « Jarvis », comme en 1.14. Page hors de l'app : le défaut, « hey ».
  let wakePhrase = native ? "nom" : "hey";
  function wakeCall() { return wakePhrase === "hey" ? "Hey " + wakeName : wakeName; }
  function renderWakeTexts() {
    $("follow-up-hint").textContent = t("u7_084") + wakeCall() + t("u7_085");
    $("copilot-hint").textContent = t("u7_086") + assistantName + t("u7_087") + wakeCall() + t("u7_088");
    renderPresence(); renderVoiceprint();
  }
  // --- nom de l'assistant (lot 4, P2) : réglage serveur assistant_name, sinon celui de l'app ; « Clovis » affiché
  // tant que le nom d'éveil est « Jarvis » (défaut). Les textes disent « Clovis » (l'assistant) et « Jarvis » (le mot d'éveil)
  // et prennent le nom choisi à l'affichage : avec le défaut, rien ne change.
  // Le mot à dire pour réveiller vient d'abord de l'app (c'est elle qui écoute), puis du serveur.
  const NAME_RE = /^[A-Za-zÀ-ÖØ-öø-ÿ]{2,20}$/;
  const validName = (value) => (typeof value === "string" && NAME_RE.test(value.trim()) ? value.trim() : "");
  let assistantName = "Clovis", wakeName = "Jarvis", names = { server: "", app: "" };
  const withName = (text, name) => String(text).replace(/\bJarvis\b/g, wakeName).replace(/\bClovis\b/g, name || assistantName);
  function applyNames() {
    document.title = assistantName;
    for (const node of document.querySelectorAll("[data-an]")) node.textContent = assistantName;
    if (window.clovisI18n && window.clovisI18n.applyNamed) window.clovisI18n.applyNamed(document, assistantName);
    orb.setAttribute("aria-label", t("u7_089") + assistantName);
    $("mic").setAttribute("aria-label", t("u7_089") + assistantName);
    input.placeholder = t("u7_090") + assistantName + "…";
    input.setAttribute("aria-label", t("u7_091") + assistantName);
    if (en.phase === "closed") en.word = wakeName;
    renderWakeTexts();
    if ($("sheet").classList.contains("open") && serverSettings !== null) renderSettings();
    if ($("sheet").classList.contains("open") && typeof uxRenderAssistantCard === "function") uxRenderAssistantCard();
  }
  function setNames(patch) {
    names = Object.assign({}, names, patch);
    const server = validName(names.server), app = validName(names.app);
    const picked = server || app, nextName = picked && picked.toLowerCase() !== "jarvis" ? picked : "Clovis", nextWake = app || server || "Jarvis";
    if (nextName === assistantName && nextWake === wakeName) return;
    assistantName = nextName; wakeName = nextWake;
    applyNames();
  }
  function readAppName() {
    const settings = appBridge() ? nativeJson("getAppSettings", null) : null;
    const state = native ? nativeJson("getWakeState", null) : null;
    return (settings && settings.assistant_name) || (state && state.assistantName) || "";
  }
  async function loadName() {
    setNames({ app: readAppName() });
    try {
      const data = await api("/api/settings");
      if (data && data.settings) setNames({ server: data.settings.assistant_name || "" });
      if (data && data.settings && data.schema) await syncServerWake(data.settings, data.schema);
    } catch (error) { /* moteur arrêté ou ancien serveur : le nom reste celui de l'app, ou « Clovis » */ }
  }
  // L'app est celle qui écoute : si elle a appris un nom (empreinte du même nom) ou une forme d'éveil que le serveur
  // n'a pas (envoi perdu, réglage changé ailleurs), le serveur est remis d'accord, au démarrage et à l'ouverture des réglages.
  const WAKE_FORM_OF = { hey: "hey_name", nom: "name" };
  async function syncServerWake(settings, schema) {
    const app = appBridge() ? nativeJson("getAppSettings", null) : null;
    if (!app) return settings;
    const patch = {}, learned = validName(app.assistant_name);
    if (schema.assistant_name && app.voiceprint_matches_name === true && learned && learned !== settings.assistant_name) patch.assistant_name = learned;
    const form = WAKE_FORM_OF[app.wake_phrase];
    if (schema.wake_form && form && form !== settings.wake_form) patch.wake_form = form;
    if (!Object.keys(patch).length) return settings;
    const data = await api("/api/config", patch);
    if (!data || data.error) throw new Error(data && data.error ? String(data.error) : t("rc_04"));
    const saved = Object.assign({}, settings, data.settings || patch);
    if (saved.assistant_name) setNames({ server: saved.assistant_name });
    return saved;
  }
  // Appelée par l'état du service (renderWake) ; à rappeler quand le réglage wake_phrase change dans la page.
  function applyWakePhrase(value) {
    if ((value === "hey" || value === "nom") && value !== wakePhrase) { wakePhrase = value; renderWakeTexts(); }
  }
  let sttDlTimer = 0;
  function renderSttDownload() {
    const row = $("stt-dl-row"), btn = $("stt-dl-btn"), prog = $("stt-dl-prog");
    if (!row || !btn || !prog) return;
    if (!native || typeof native.startSttDownload !== "function") { row.hidden = true; return; }
    const dl = nativeJson("sttDownloadState", null);
    if (!dl || dl.state === "done") {
      row.hidden = true;
      if (sttDlTimer) { clearInterval(sttDlTimer); sttDlTimer = 0; }
      return;
    }
    row.hidden = false;
    const busy = dl.state === "downloading";
    btn.disabled = busy;
    btn.textContent = busy ? t("stt_dl_progress", { pct: Number(dl.pct) || 0 }) : t("stt_dl_btn");
    prog.hidden = !busy && dl.state !== "failed";
    prog.textContent = dl.state === "failed" ? t("stt_dl_failed") : (busy ? t("stt_dl_hint") : "");
    if (busy && !sttDlTimer) {
      sttDlTimer = setInterval(() => {
        renderSttDownload();
        const cur = nativeJson("sttDownloadState", null);
        if (cur && cur.state === "done") renderWake();
      }, 1200);
    } else if (!busy && sttDlTimer) {
      clearInterval(sttDlTimer); sttDlTimer = 0;
    }
  }
  function renderWake(info) {
    if (!info) info = nativeJson("getWakeState", {});
    if (typeof info.assistantName === "string") setNames({ app: info.assistantName });
    applyWakePhrase(info.wakePhrase);
    $("opt-wake").checked = !!info.enabled;
    $("wake-state").textContent = String(info.message || "");
    $("opt-precision").checked = info.highPrecision !== false;
    $("dictation-state").textContent = String(info.dictation || "");
    renderSttDownload();
    renderSummaries();
  }
  if ($("stt-dl-btn")) {
    $("stt-dl-btn").onclick = () => {
      nativeCall("startSttDownload");
      renderSttDownload();
    };
  }
  // --- empreinte vocale : état dans les réglages
  const SENS_LABELS = [t("u7_092"), t("sens_low"), t("sens_normal"), t("sens_high"), t("u7_093")];
  function weakText() {
    return t("u7_094") + wakeCall() + t("u7_095") + wakeName + t("u7_096") + wakeName + t("u7_097");
  }
  const separationWeak = (info) => (catalog ? catalog.separationWeak(info, () => (appBridge() ? nativeJson("getAppSettings", null) : null)) : false);
  function renderVoiceprint() {
    const info = nativeJson("getVoiceprint", {});
    const learned = !!info.enrolled;
    $("vp-state").textContent = learned
      ? t("u7_098") + Number(info.samples || 0) + t("u7_099") + String(info.quality || "") + ")"
      : t("u7_100");
    const presence = nativeJson("getPresencePrint", null);
    const app = appBridge() ? nativeJson("getAppSettings", null) : null;
    let relearn = document.querySelector("[data-vp-relearn]");
    if (!relearn) {
      relearn = document.createElement("div");
      relearn.className = "hint"; relearn.hidden = true; relearn.setAttribute("data-vp-relearn", "");
      $("vp-state").after(relearn);
    }
    const stale = !!app && wakePhrase === "hey" && learned && typeof app.voiceprint_form === "string" && app.voiceprint_form !== "hey_name";
    relearn.hidden = !stale;
    relearn.textContent = stale ? t("u7_101") + wakeName + t("u7_102") + wakeCall() + t("u7_103") : "";
    let sep = document.querySelector("[data-vp-weak]");
    if (!sep) {
      sep = document.createElement("div");
      sep.className = "hint"; sep.hidden = true; sep.setAttribute("data-vp-weak", "");
      relearn.after(sep);
    }
    const weak = !!app && wakePhrase === "hey" && learned && app.voiceprint_separation === "faible";
    sep.hidden = !weak;
    sep.textContent = weak ? weakText() : "";
    $("vp-forget").disabled = !learned && !(presence && presence.enrolled);
    $("vp-sens").disabled = !learned;
    const level = Math.max(-2, Math.min(2, Number(info.sensitivity) || 0));
    $("vp-sens").value = String(level);
    $("vp-sens-label").textContent = SENS_LABELS[level + 2];
    renderSpeaker();
  }

  // --- empreinte du mot « parle » (porte vocale du copilote)
  function renderPresence() {
    const info = nativeJson("getPresencePrint", null);
    $("pp-state").hidden = !info; $("pp-learn").hidden = !info;
    if (!info) return;
    $("pp-state").textContent = info.enrolled
      ? t("u7_104") + Number(info.samples || 0) + t("u7_099") + String(info.quality || "") + "). « " + wakeCall() + t("u7_105")
      : t("u7_106") + wakeCall() + t("u7_107");
  }

  // --- séance guidée d'apprentissage (plein écran : avertissement calme + mesure ambiante + séance unifiée éveil + « parle »)
  const ENROLL_WORDS = 8, ENROLL_SPEECH_MS = 20000, ENROLL_WORD_MS = 2500, ENROLL_PHRASE_MS = 3000;
  const ENROLL_TEXT = t("u7_108");
  const ENROLL_ADVICE = t("u7_109");
  const ENROLL_ALONE = 3, ENROLL_PRESENCE = 5;
  const en = { phase: "closed", count: 0, alone: 0, presence: 0, aloneOn: false, unified: false, timer: null, target: "wake", word: "Jarvis", customName: "", ambient: null, raf: 0, t: 0, last: 0 };
  const canCheckAmbient = () => !!native && typeof native.checkAmbientNoise === "function";
  const enTargetWakeName = () => en.customName || wakeName;
  function enBeginNativeSession() {
    if (en.customName && native && typeof native.startEnroll === "function") {
      if (nativeCall("startEnroll", en.customName) === true) return true;
      en.phase = "result-fail";
      enView({ title: t("u7_057"), text: t("ob_enroll_cant"), msg: ENROLL_ADVICE, action: t("ob_restart"), cancel: t("btn_close") });
      return false;
    }
    nativeCall("setEnrollTarget", en.target);
    nativeCall("enrollStart");
    return true;
  }
  // Étape « nom seul » : forme « Hey <nom> » seulement, et si l'app la connaît (enroll_alone_call). Sinon la séance est celle d'avant.
  function enAloneAvailable() {
    if (en.target !== "wake" || wakePhrase !== "hey" || !appBridge()) return false;
    const app = nativeJson("getAppSettings", null);
    return !!app && typeof app.enroll_alone_call === "string" && app.enroll_alone_call !== "";
  }
  // La formule entière n'est apprise que par une app qui expose voiceprint_form (1.26+) ; sinon on reste sur « Dis : <nom> » (1.25).
  function appLearnsPhrase() {
    if (wakePhrase !== "hey" || !appBridge()) return false;
    const app = nativeJson("getAppSettings", null);
    return !!app && typeof app.voiceprint_form === "string";
  }
  function enWordMs() { return en.target === "wake" && appLearnsPhrase() ? ENROLL_PHRASE_MS : ENROLL_WORD_MS; }
  function enAloneCounter() { return t("u7_110") + Math.min(en.alone + 1, ENROLL_ALONE) + "/" + ENROLL_ALONE; }
  function enPresenceCounter() { return "« parle » " + Math.min(en.presence + 1, ENROLL_PRESENCE) + "/" + ENROLL_PRESENCE; }
  function enPresencePrompt(msg) {
    en.phase = "presence-prompt"; enProgress(0);
    enView({ title: "« parle »", text: t("ob_enroll_presence_step", { n: Math.min(en.presence + 1, ENROLL_PRESENCE), total: ENROLL_PRESENCE }),
      count: enPresenceCounter(), msg, action: t("btn_record") });
  }
  function enAlonePrompt(msg) {
    const targetName = enTargetWakeName();
    en.phase = "alone-prompt"; enProgress(0);
    enView({ title: t("u7_111") + targetName + t("u7_112"), text: t("u7_113") + targetName + t("u7_114") + ENROLL_ALONE + t("u7_115"),
      count: enAloneCounter(), msg, action: t("btn_record") });
  }
  function enFinish() {
    en.phase = "finishing"; enProgress(0);
    enView({ title: t("u7_053"), text: t("u7_054"), count: ENROLL_WORDS + "/" + ENROLL_WORDS });
    nativeCall("enrollFinish");
  }
  function enEnsureChrome() {
    const box = $("enroll");
    if (!box.querySelector(".en-stage")) {
      const stage = document.createElement("div");
      stage.className = "en-stage";
      const cv = document.createElement("canvas");
      cv.className = "en-mascot-cv";
      cv.dataset.size = "108";
      cv.setAttribute("aria-hidden", "true");
      stage.appendChild(cv);
      box.prepend(stage);
    }
    let calmBtn = box.querySelector(".en-calm-btn");
    if (!calmBtn) {
      calmBtn = document.createElement("button");
      calmBtn.type = "button";
      calmBtn.className = "btn en-calm-btn";
      calmBtn.hidden = true;
      calmBtn.onclick = () => {
        en.ambient = { checking: true, state: "", db: 0 };
        calmBtn.disabled = true;
        calmBtn.textContent = t("ob_calm_checking");
        $("en-msg").textContent = t("ob_calm_checking");
        nativeCall("checkAmbientNoise");
      };
      $("en-msg").after(calmBtn);
    }
    return calmBtn;
  }
  function enMascotMood() {
    if (en.phase === "speech-rec" || en.phase === "word-rec" || en.phase === "alone-rec" || en.phase === "presence-rec") return "listen";
    if (en.phase === "finishing") return "think";
    if (en.phase === "result-ok") return "happy";
    if (en.phase === "result-fail") return "interro";
    if (en.ambient && en.ambient.checking) return "listen";
    if (en.ambient && en.ambient.state === "loud") return "interro";
    return "notify";
  }
  function enPaintMascot(now) {
    en.raf = 0;
    if (en.phase === "closed" || document.hidden) return;
    const cv = $("enroll").querySelector(".en-mascot-cv");
    if (!cv || !window.clovisMascot) return;
    const dt = en.last ? Math.min(0.08, Math.max(0.01, (now - en.last) / 1000)) : 0.016;
    en.last = now; en.t += dt;
    const still = !!motionQuery && motionQuery.matches;
    window.clovisMascot.paintCanvas(cv, { mood: enMascotMood(), t: en.t, level: en.phase.endsWith("-rec") ? 0.5 : 0, still, shadow: true });
    if (!still) en.raf = requestAnimationFrame(enPaintMascot);
  }
  function enStopMascot() { if (en.raf) { cancelAnimationFrame(en.raf); en.raf = 0; } }
  function onEnAmbientNoise(info) {
    if (en.phase !== "calm-intro") return;
    const d = info || {};
    const state = d.ok ? String(d.state || "calm") : "noisy";
    const db = Number(d.db) || 0;
    en.ambient = { checking: false, state, db };
    const calmBtn = enEnsureChrome();
    calmBtn.disabled = false;
    calmBtn.textContent = t("ob_calm_check");
    $("en-msg").textContent = state === "calm" ? t("ob_calm_ok", { db }) : state === "loud" ? t("ob_calm_loud", { db }) : t("ob_calm_noisy", { db });
  }

  function enView(view) {
    const calmBtn = enEnsureChrome();
    $("en-title").textContent = view.title || "";
    $("en-text").textContent = view.text || "";
    $("en-count").textContent = view.count || "";
    $("en-msg").textContent = view.msg || "";
    $("en-cancel").textContent = view.cancel || t("btn_cancel");
    calmBtn.hidden = !view.calmCheck;
    if (view.calmCheck) { calmBtn.disabled = false; calmBtn.textContent = t("ob_calm_check"); }
    const action = $("en-action");
    action.textContent = view.action || "";
    action.hidden = !view.action;
    action.disabled = !!view.busy;
  }
  function enProgress(ms) {
    clearInterval(en.timer);
    const fill = $("en-fill"), start = Date.now();
    fill.style.width = "0%";
    if (!ms) return;
    en.timer = setInterval(() => {
      const share = Math.min(1, (Date.now() - start) / ms);
      fill.style.width = (share * 100) + "%";
      if (share >= 1) clearInterval(en.timer);
    }, 100);
  }
  function enCounter() { return Math.min(en.count + 1, ENROLL_WORDS) + "/" + ENROLL_WORDS; }
  function enCalmIntro() {
    en.phase = "calm-intro"; en.ambient = null; enProgress(0);
    enView({
      title: t("ob_calm_title"),
      text: t("ob_calm_hint") + (en.unified ? " " + t("ob_enroll_unified_note") : ""),
      count: "",
      msg: "",
      calmCheck: canCheckAmbient(),
      action: t("ob_begin"),
    });
  }
  function enSpeechIntro(msg) {
    en.phase = "speech-intro"; enProgress(0);
    enView({ title: t("u7_116"), text: ENROLL_TEXT, msg, action: "Commencer" });
  }
  function enWordPrompt(msg) {
    en.phase = "word-prompt"; enProgress(0);
    enView({ title: t("u7_111") + en.word, text: t("u7_117") + en.word + t("u7_118"),
      count: enCounter(), msg, action: "Enregistrer" });
  }
  function enOpen(target, customName) {
    en.target = target === "presence" ? "presence" : "wake";
    en.customName = en.target === "wake" && typeof customName === "string" ? customName.trim() : "";
    const isCustom = !!en.customName && en.customName.toLowerCase() !== "jarvis";
    const targetName = enTargetWakeName();
    const targetCall = wakePhrase === "hey" ? "Hey " + targetName : targetName;
    en.unified = en.target === "wake" && !isCustom && canCheckAmbient();
    en.word = en.target === "presence" ? "parle" : (appLearnsPhrase() ? targetCall : targetName);
    en.count = 0; en.alone = 0; en.presence = 0; en.aloneOn = enAloneAvailable();
    $("enroll").classList.add("open");
    en.last = 0; en.raf = requestAnimationFrame(enPaintMascot);
    if (canCheckAmbient()) { enCalmIntro(); return; }
    if (enBeginNativeSession()) enSpeechIntro("");
  }
  function enClose() {
    enProgress(0);
    enStopMascot();
    if (en.phase !== "result-ok" && en.phase !== "result-fail" && en.phase !== "closed" && en.phase !== "calm-intro") nativeCall("enrollCancel");
    en.phase = "closed";
    en.customName = "";
    $("enroll").classList.remove("open");
    orbView.wake();
    renderVoiceprint(); renderPresence(); renderSummaries();
    if (typeof uxRenderAssistantCard === "function") uxRenderAssistantCard();
  }
  function enAction() {
    if (en.phase === "calm-intro") {
      if (enBeginNativeSession()) enSpeechIntro("");
    } else if (en.phase === "speech-intro") {
      en.phase = "speech-rec";
      enView({ title: t("u7_119"), text: ENROLL_TEXT, msg: t("u7_120"), busy: true, action: "Commencer" });
      enProgress(ENROLL_SPEECH_MS);
      nativeCall("enrollRecord", "speech");
    } else if (en.phase === "word-prompt") {
      en.phase = "word-rec";
      enView({ title: t("u7_111") + en.word, text: t("u7_051"), count: enCounter(), busy: true, action: "Enregistrer" });
      enProgress(enWordMs());
      nativeCall("enrollRecord", "word");
    } else if (en.phase === "alone-prompt") {
      en.phase = "alone-rec";
      enView({ title: t("u7_111") + enTargetWakeName() + t("u7_112"), text: t("u7_051"), count: enAloneCounter(), busy: true, action: "Enregistrer" });
      enProgress(ENROLL_WORD_MS);
      nativeCall("enrollRecord", "alone");
    } else if (en.phase === "presence-prompt") {
      en.phase = "presence-rec";
      enView({ title: "« parle »", text: t("u7_051"), count: enPresenceCounter(), busy: true, action: "Enregistrer" });
      enProgress(ENROLL_WORD_MS);
      nativeCall("enrollRecord", "presence");
    } else if (en.phase === "result-fail") {
      en.count = 0; en.alone = 0; en.presence = 0; en.aloneOn = enAloneAvailable();
      if (canCheckAmbient()) { enCalmIntro(); } else if (enBeginNativeSession()) { enSpeechIntro(""); }
    } else if (en.phase === "result-ok") {
      enClose();
    }
  }
  function enrollStep(info) {
    const message = String(info.message || "");
    if (en.phase === "speech-rec") {
      if (info.ok) { en.count = 0; enWordPrompt(""); } else enSpeechIntro(message);
    } else if (en.phase === "word-rec") {
      if (!info.ok) { enWordPrompt(message); return; }
      en.count = Number(info.count) || en.count + 1;
      if (en.count >= ENROLL_WORDS) {
        if (en.aloneOn) enAlonePrompt("");
        else if (en.unified) enPresencePrompt("");
        else enFinish();
      } else enWordPrompt("");
    } else if (en.phase === "alone-rec") {
      if (!info.ok) {
        // Refus de l'étape par l'app (forme « nom », rien enregistré) : la séance se termine comme avant, sans erreur visible.
        if (en.alone === 0 && /rien n'a été enregistré/.test(message)) { en.aloneOn = false; if (en.unified) enPresencePrompt(""); else enFinish(); } else enAlonePrompt(message);
        return;
      }
      en.alone = Math.min(ENROLL_ALONE, Number(info.count) || en.alone + 1);
      if (en.alone >= ENROLL_ALONE) { if (en.unified) enPresencePrompt(""); else enFinish(); } else enAlonePrompt("");
    } else if (en.phase === "presence-rec") {
      if (!info.ok) {
        if (en.presence === 0 && /rien n'a été enregistré/.test(message)) { en.unified = false; enFinish(); } else enPresencePrompt(message);
        return;
      }
      en.presence = Math.min(ENROLL_PRESENCE, Number(info.count) || en.presence + 1);
      if (en.presence >= ENROLL_PRESENCE) enFinish(); else enPresencePrompt("");
    }
  }
  function enrollDone(info) {
    if (en.phase !== "finishing") return;
    enProgress(0);
    const isCustom = !!en.customName && en.customName.toLowerCase() !== "jarvis";
    const res = isCustom ? nativeJson("enrollResult", null) : null;
    const passed = !!info.ok && (!isCustom || (!!res && res.tested === true && res.passed === true && String(res.name || "").trim().toLowerCase() === en.customName.toLowerCase()));
    if (passed) {
      en.phase = "result-ok";
      if (en.customName) {
        const applied = en.customName;
        if (applied.toLowerCase() === "jarvis" && appBridge()) nativeCall("setAppSetting", "assistant_name", "Jarvis");
        if (appBridge()) appSettings = nativeJson("getAppSettings", appSettings);
        api("/api/config", { assistant_name: applied }).then((d) => {
          if (d && !d.error && serverSettings) serverSettings = Object.assign({}, serverSettings, d.settings || { assistant_name: applied });
        }).catch(() => null);
        setNames({ app: applied, server: applied });
        if (typeof uxRenderAssistantCard === "function") uxRenderAssistantCard();
      }
      const weak = en.target === "wake" && wakePhrase === "hey" && separationWeak(info);
      const both = info.presenceOk === true ? t("ob_enroll_presence_ok") : "";
      enView({ title: en.target === "presence" ? t("u7_121") : t("u7_055"), text: t("u7_122") + String(info.quality || "") + " (" + Number(info.samples || 0) + t("u7_123"),
        msg: [both, weak ? weakText() : ""].filter(Boolean).join(" "), action: "Terminer", cancel: "Fermer" });
    } else {
      en.phase = "result-fail";
      const why = String((!info.ok && info.message) || (res && res.reason) || (info.ok ? t("ob_selftest_fail") : ""));
      enView({ title: t("u7_057"), text: why, msg: ENROLL_ADVICE, action: "Recommencer", cancel: "Fermer" });
    }
  }

  function loadVoices() {
    const settings = nativeJson("getVoiceSettings", {});
    fillSelect($("voice-engine"), nativeJson("listEngines", []), String(settings.engine || ""), t("u7_124"));
    fillSelect($("voice-name"), nativeJson("listVoices", []), String(settings.voice || ""), t("u7_125"));
    if (settings.rate) $("voice-rate").value = String(settings.rate);
  }
  function setupNativeBox() {
    if (!native) return;
    $("native-box").classList.add("on");
    document.body.classList.add("native");
    renderWake(null);
    loadVoices();
    $("opt-wake").onchange = (event) => { nativeCall("setWakeWord", event.target.checked); renderSummaries(); };
    $("opt-precision").onchange = (event) => nativeCall("setHighPrecision", event.target.checked);
    renderVoiceprint(); renderPresence();
    if (canCheckAmbient()) $("vp-learn").textContent = t("en_unified_btn");
    $("vp-learn").onclick = () => enOpen("wake");
    $("pp-learn").onclick = () => enOpen("presence");
    $("en-action").onclick = () => { if (sp.phase !== "closed") speakerAction(); else enAction(); };
    $("en-cancel").onclick = () => { if (sp.phase !== "closed") speakerClose(true); else enClose(); };
    $("vp-sens").oninput = (event) => {
      const level = Number(event.target.value);
      nativeCall("setWakeSensitivity", level);
      $("vp-sens-label").textContent = SENS_LABELS[level + 2];
    };
    $("vp-sens").onchange = () => renderVoiceprint();
    $("vp-forget").onclick = () => { nativeCall("clearVoiceprint"); renderVoiceprint(); renderPresence(); renderSummaries(); };
    $("voice-engine").onchange = (event) => nativeCall("setEngine", event.target.value);
    $("voice-name").onchange = (event) => nativeCall("setVoice", event.target.value);
    $("voice-rate").onchange = (event) => nativeCall("setSpeech", Number(event.target.value), Number(nativeJson("getVoiceSettings", {}).pitch) || 1);
    $("voice-preview").onclick = () => { nativeCall("stopSpeaking"); nativeCall("previewVoice"); };
  }

