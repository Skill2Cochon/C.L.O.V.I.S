  // --- mot d'éveil cité dans les textes : réglage de l'app wake_phrase (« hey » : « Hey Jarvis », « nom » : « Jarvis »).
  // Ancien APK (état sans wakePhrase) : « Jarvis », comme en 1.14. Page hors de l'app : le défaut, « hey ».
  let wakePhrase = native ? "nom" : "hey";
  function wakeCall() { return wakePhrase === "hey" ? "Hey " + wakeName : wakeName; }
  function renderWakeTexts() {
    $("follow-up-hint").textContent = "Le micro se rouvre tout seul, sans dire « " + wakeCall() + " », quand il attend ta réponse.";
    $("copilot-hint").textContent = "Message privé ou appel manqué : " + assistantName + " prépare une réponse, puis te pose sa question de présence. Rien n'est dit à voix haute avant que tu répondes « " + wakeCall() + ", parle » (ou « parle » si le mot est appris).";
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
    orb.setAttribute("aria-label", "Parler à " + assistantName);
    $("mic").setAttribute("aria-label", "Parler à " + assistantName);
    input.placeholder = "Écris à " + assistantName + "…";
    input.setAttribute("aria-label", "Message à " + assistantName);
    if (en.phase === "closed") en.word = wakeName;
    renderWakeTexts();
    if ($("sheet").classList.contains("open") && serverSettings !== null) renderSettings();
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
    if (!data || data.error) throw new Error(data && data.error ? String(data.error) : "réglage refusé");
    const saved = Object.assign({}, settings, data.settings || patch);
    if (saved.assistant_name) setNames({ server: saved.assistant_name });
    return saved;
  }
  // Appelée par l'état du service (renderWake) ; à rappeler quand le réglage wake_phrase change dans la page.
  function applyWakePhrase(value) {
    if ((value === "hey" || value === "nom") && value !== wakePhrase) { wakePhrase = value; renderWakeTexts(); }
  }
  function renderWake(info) {
    if (!info) info = nativeJson("getWakeState", {});
    if (typeof info.assistantName === "string") setNames({ app: info.assistantName });
    applyWakePhrase(info.wakePhrase);
    $("opt-wake").checked = !!info.enabled;
    $("wake-state").textContent = String(info.message || "");
    $("opt-precision").checked = info.highPrecision !== false;
    $("dictation-state").textContent = String(info.dictation || "");
    renderSummaries();
  }
  // --- empreinte vocale : état dans les réglages
  const SENS_LABELS = ["très basse", "basse", "normale", "haute", "très haute"];
  function weakText() {
    return "Avec ta voix, je distingue mal « " + wakeCall() + " » de « " + wakeName + " » seul : je peux me réveiller sur « " + wakeName + " » seul.";
  }
  const separationWeak = (info) => (catalog ? catalog.separationWeak(info, () => (appBridge() ? nativeJson("getAppSettings", null) : null)) : false);
  function renderVoiceprint() {
    const info = nativeJson("getVoiceprint", {});
    const learned = !!info.enrolled;
    $("vp-state").textContent = learned
      ? "Voix apprise (" + Number(info.samples || 0) + " enregistrements, qualité " + String(info.quality || "") + ")"
      : "Voix non apprise";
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
    relearn.textContent = stale ? "Ta voix a été apprise sur « " + wakeName + " » seul. Réapprends-la en disant « " + wakeCall() + " » pour que l'appel marche." : "";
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
      ? "Mot « parle » appris (" + Number(info.samples || 0) + " enregistrements, qualité " + String(info.quality || "") + "). « " + wakeCall() + ", parle » marche aussi, à tout moment."
      : "Mot « parle » non appris : à sa question de présence, réponds « " + wakeCall() + ", parle ».";
  }

  // --- séance guidée d'apprentissage (plein écran)
  const ENROLL_WORDS = 8, ENROLL_SPEECH_MS = 20000, ENROLL_WORD_MS = 2500, ENROLL_PHRASE_MS = 3000;
  const ENROLL_TEXT = "Ce matin, j'ai ouvert la fenêtre et le ciel était clair. Je prépare un café, puis je regarde mes messages avant de partir. Cet après-midi, je dois passer au marché acheter du pain, des pommes et un peu de fromage. Ce soir, nous mangerons tôt, et demain je me lèverai de bonne heure pour aller marcher au bord de l'eau.";
  const ENROLL_ADVICE = "Recommence dans un endroit calme, en parlant comme d'habitude.";
  const ENROLL_ALONE = 3;
  const en = { phase: "closed", count: 0, alone: 0, aloneOn: false, timer: null, target: "wake", word: "Jarvis" };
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
  function enAloneCounter() { return "Sans le Hey : " + Math.min(en.alone + 1, ENROLL_ALONE) + "/" + ENROLL_ALONE; }
  function enAlonePrompt(msg) {
    en.phase = "alone-prompt"; enProgress(0);
    enView({ title: "Dis : " + wakeName + " (sans Hey)", text: "Maintenant dis « " + wakeName + " » tout seul, " + ENROLL_ALONE + " fois. J'apprends à ne pas me réveiller sans le « Hey ».",
      count: enAloneCounter(), msg, action: "Enregistrer" });
  }
  function enFinish() {
    en.phase = "finishing"; enProgress(0);
    enView({ title: "Calcul de l'empreinte…", text: "Un instant.", count: ENROLL_WORDS + "/" + ENROLL_WORDS });
    nativeCall("enrollFinish");
  }

  function enView(view) {
    $("en-title").textContent = view.title || "";
    $("en-text").textContent = view.text || "";
    $("en-count").textContent = view.count || "";
    $("en-msg").textContent = view.msg || "";
    $("en-cancel").textContent = view.cancel || "Annuler";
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
  function enSpeechIntro(msg) {
    en.phase = "speech-intro"; enProgress(0);
    enView({ title: "Lis ce texte à voix haute pendant 20 secondes", text: ENROLL_TEXT, msg, action: "Commencer" });
  }
  function enWordPrompt(msg) {
    en.phase = "word-prompt"; enProgress(0);
    enView({ title: "Dis : " + en.word, text: "Appuie sur Enregistrer, puis dis « " + en.word + " » une fois, naturellement.",
      count: enCounter(), msg, action: "Enregistrer" });
  }
  function enOpen(target) {
    en.target = target === "presence" ? "presence" : "wake";
    en.word = en.target === "presence" ? "parle" : (appLearnsPhrase() ? wakeCall() : wakeName);
    nativeCall("setEnrollTarget", en.target);
    nativeCall("enrollStart");
    en.count = 0; en.alone = 0; en.aloneOn = enAloneAvailable();
    $("enroll").classList.add("open");
    enSpeechIntro("");
  }
  function enClose() {
    enProgress(0);
    if (en.phase !== "result-ok" && en.phase !== "result-fail" && en.phase !== "closed") nativeCall("enrollCancel");
    en.phase = "closed";
    $("enroll").classList.remove("open");
    orbView.wake();
    renderVoiceprint(); renderPresence(); renderSummaries();
  }
  function enAction() {
    if (en.phase === "speech-intro") {
      en.phase = "speech-rec";
      enView({ title: "Lis le texte à voix haute…", text: ENROLL_TEXT, msg: "Enregistrement en cours.", busy: true, action: "Commencer" });
      enProgress(ENROLL_SPEECH_MS);
      nativeCall("enrollRecord", "speech");
    } else if (en.phase === "word-prompt") {
      en.phase = "word-rec";
      enView({ title: "Dis : " + en.word, text: "Parle maintenant…", count: enCounter(), busy: true, action: "Enregistrer" });
      enProgress(enWordMs());
      nativeCall("enrollRecord", "word");
    } else if (en.phase === "alone-prompt") {
      en.phase = "alone-rec";
      enView({ title: "Dis : " + wakeName + " (sans Hey)", text: "Parle maintenant…", count: enAloneCounter(), busy: true, action: "Enregistrer" });
      enProgress(ENROLL_WORD_MS);
      nativeCall("enrollRecord", "alone");
    } else if (en.phase === "result-fail") {
      nativeCall("setEnrollTarget", en.target); nativeCall("enrollStart"); en.count = 0; en.alone = 0; en.aloneOn = enAloneAvailable(); enSpeechIntro("");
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
        if (en.aloneOn) enAlonePrompt(""); else enFinish();
      } else enWordPrompt("");
    } else if (en.phase === "alone-rec") {
      if (!info.ok) {
        // Refus de l'étape par l'app (forme « nom », rien enregistré) : la séance se termine comme avant, sans erreur visible.
        if (en.alone === 0 && /rien n'a été enregistré/.test(message)) { en.aloneOn = false; enFinish(); } else enAlonePrompt(message);
        return;
      }
      en.alone = Math.min(ENROLL_ALONE, Number(info.count) || en.alone + 1);
      if (en.alone >= ENROLL_ALONE) enFinish(); else enAlonePrompt("");
    }
  }
  function enrollDone(info) {
    if (en.phase !== "finishing") return;
    enProgress(0);
    if (info.ok) {
      en.phase = "result-ok";
      const weak = en.target === "wake" && wakePhrase === "hey" && separationWeak(info);
      enView({ title: en.target === "presence" ? "Mot « parle » appris" : "Voix apprise", text: "Qualité : " + String(info.quality || "") + " (" + Number(info.samples || 0) + " enregistrements).",
        msg: weak ? weakText() : "", action: "Terminer", cancel: "Fermer" });
    } else {
      en.phase = "result-fail";
      enView({ title: "Apprentissage refusé", text: String(info.message || ""), msg: ENROLL_ADVICE, action: "Recommencer", cancel: "Fermer" });
    }
  }

  function loadVoices() {
    const settings = nativeJson("getVoiceSettings", {});
    fillSelect($("voice-engine"), nativeJson("listEngines", []), String(settings.engine || ""), "Aucun moteur");
    fillSelect($("voice-name"), nativeJson("listVoices", []), String(settings.voice || ""), "Voix par défaut");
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

