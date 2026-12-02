  // --- L8 : vérification du locuteur (bloc masqué sans speakerEnrollStart)
  const SPEAKER_GUARD_MS = 12000;
  let spGuard = null;
  const sp = { phase: "closed", n: 0, total: 8 };
  const speakerOk = () => !!native && typeof native.speakerEnrollStart === "function";
  const speakerBoxShown = () => speakerOk() && !!nativeJson("getSpeakerPrint", null);
  function renderSpeaker() {
    const info = speakerOk() ? nativeJson("getSpeakerPrint", null) : null;
    $("speaker-box").hidden = !info;
    if (!info) return;
    $("speaker-state").textContent = speakerStateText(info);
    $("speaker-learn").disabled = info.model === "absent";
    $("speaker-forget").disabled = info.learned !== true && info.stale !== true;
  }
  function speakerRefresh() {
    if (appBridge()) { const fresh = nativeJson("getAppSettings", null); if (fresh) appSettings = fresh; }
    renderSettings(); renderSpeaker();
  }
  function speakerPrompt(message) {
    sp.phase = "prompt"; enProgress(0);
    enView({ title: "Apprendre ma voix", text: "Dis une phrase de ton choix, comme tu parles d'habitude, pendant 4 à 5 secondes sans t'arrêter. Appuie sur Enregistrer, puis parle.",
      count: Math.min(sp.n + 1, sp.total) + "/" + sp.total, msg: message, action: "Enregistrer" });
  }
  function speakerOpen() {
    if (sp.phase !== "closed" || en.phase !== "closed") return;
    if (nativeCall("speakerEnrollStart") !== true) {
      $("speaker-state").textContent = "Impossible de commencer : le modèle de voix est absent ou le micro est pris. Réessaie dans un instant.";
      return;
    }
    sp.n = 0; sp.total = 8;
    $("enroll").classList.add("open");
    speakerPrompt("");
  }
  function speakerClose(cancel) {
    if (cancel && ["prompt", "rec", "finishing"].indexOf(sp.phase) !== -1) nativeCall("speakerEnrollCancel");
    clearTimeout(spGuard);
    sp.phase = "closed"; enProgress(0);
    $("enroll").classList.remove("open");
    orbView.wake();
    speakerRefresh();
  }
  function speakerAction() {
    if (sp.phase === "prompt") {
      sp.phase = "rec";
      enView({ title: "Apprendre ma voix", text: "Parle maintenant…", count: Math.min(sp.n + 1, sp.total) + "/" + sp.total, busy: true, action: "Enregistrer" });
      enProgress(8000);
      nativeCall("speakerEnrollRecord");
      clearTimeout(spGuard);   // prise de 8 s au plus : sans réponse de l'application, l'écran ne reste pas bloqué
      spGuard = setTimeout(() => {
        if (sp.phase === "rec") speakerPrompt("L'application n'a pas répondu. Ferme Jarvis, rouvre-le, puis recommence.");
      }, SPEAKER_GUARD_MS);
    } else if (sp.phase === "done-ok") speakerClose(false);
    else if (sp.phase === "done-fail") { speakerClose(false); speakerOpen(); }
  }
  function speakerStep(n, total, state) {
    clearTimeout(spGuard);
    if (sp.phase !== "rec") return;
    sp.total = Number.isInteger(total) && total > 0 && total <= 50 ? total : 8;
    sp.n = Number.isInteger(n) ? Math.max(0, Math.min(n, sp.total)) : sp.n;
    if (state !== "ok") { speakerPrompt(speakerStepText(state)); return; }
    if (sp.n >= sp.total) {
      sp.phase = "finishing"; enProgress(0);
      enView({ title: "Calcul de l'empreinte…", text: "Un instant.", count: sp.total + "/" + sp.total });
      nativeCall("speakerEnrollFinish");
    } else speakerPrompt("");
  }
  function speakerDone(raw) {
    const info = typeof raw === "string" ? parseJson(raw) : raw;
    if (sp.phase === "closed" || !info || typeof info !== "object") return;
    enProgress(0);
    if (info.ok === true) {
      sp.phase = "done-ok";
      enView({ title: "Voix apprise", text: "Ton empreinte est enregistrée sur ce téléphone, sans aucun son. Allume « Vérifier que c'est ma voix » pour t'en servir.",
        action: "Terminer", cancel: "Fermer" });
    } else if (info.reason === "annule") speakerClose(false);
    else {
      sp.phase = "done-fail";
      enView({ title: "Apprentissage refusé", text: speakerDoneText(info.reason), action: info.reason === "modele_absent" ? "" : "Recommencer", cancel: "Fermer" });
    }
  }
  $("speaker-learn").onclick = speakerOpen;
  $("speaker-forget").onclick = () => { nativeCall("clearSpeakerPrint"); speakerRefresh(); };
  // v148:end

  // --- branchements
  orb.onclick = toggleListening;
  $("mic").onclick = toggleListening;
  $("send").onclick = () => send(input.value, { fromUser: true });
  // Entrée envoie (même pendant que Jarvis travaille : le serveur met la demande en file) ; Maj + Entrée va à la ligne.
  input.addEventListener("keydown", (event) => {
    if (event.key === "Enter" && !event.shiftKey && !event.isComposing) { event.preventDefault(); send(input.value, { fromUser: true }); }
  });
  input.addEventListener("input", () => { autoGrow(); renderAction(); });
  // STOP (à la place d'Envoyer) : même arrêt qu'avant (voix et demande en cours), et coupe aussi une écoute ouverte.
  $("stop").onclick = () => {
    stopSpeech(); api("/api/stop", {}).catch(() => {});
    if (listening) { if (native) native.stopListening(); else if (recognition) recognition.stop(); }
  };
  // « + » : un menu quand l'écoute est disponible (bloc écoute plus haut), sinon directement le sélecteur de fichiers.
  $("attach").onclick = () => listenAttachClick();
  $("file").onchange = (event) => { const files = [...event.target.files]; event.target.value = ""; attachFiles(files); };
  $("open-settings").onclick = () => {
    $("opt-voice").checked = prefs.voice; $("opt-notif").checked = prefs.notif;
    renderLegacy();
    $("key").value = ""; llm = freshLlm();
    $("advanced").open = false;
    showView("main");
    $("sheet").classList.add("open");
    if (native) { renderWake(null); loadVoices(); renderPresence(); }
    loadSettings();
  };
  $("sheet").onclick = (event) => {
    if (event.target.id === "sheet") { closeSheet(); return; }
    const target = event.target.closest ? event.target : event.target.parentElement;
    if (target.closest("[data-close]")) { closeSheet(); return; }
    if (target.closest("[data-back]")) { showView("main"); return; }
    const cat = target.closest("[data-cat]");
    if (cat) showView(cat.dataset.cat);
  };
  async function newConversation() {
    await api("/api/reset", {}).catch(() => {});
    feed.replaceChildren(); refreshEmpty(); closeSheet();
  }
  $("new-chat").onclick = newConversation;
  // Interrupteurs locaux : enregistrés dès qu'ils changent.
  $("opt-voice").onchange = () => {
    prefs.voice = $("opt-voice").checked;
    localStorage.setItem("jarvisVoice", prefs.voice ? "1" : "0");
  };
  $("opt-notif").onchange = () => {
    prefs.notif = $("opt-notif").checked;
    localStorage.setItem("jarvisNotif", prefs.notif ? "1" : "0");
  };
  // Plus de bouton « Enregistrer » (1.67) : la clé s'enregistre par « Essayer la clé » ou Entrée ; tous les autres réglages à la modification.

