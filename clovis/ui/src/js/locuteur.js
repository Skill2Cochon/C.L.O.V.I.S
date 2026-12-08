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
    enView({ title: t("ob_learn_voice"), text: t("u7_049"),
      count: Math.min(sp.n + 1, sp.total) + "/" + sp.total, msg: message, action: "Enregistrer" });
  }
  function speakerOpen() {
    if (sp.phase !== "closed" || en.phase !== "closed") return;
    if (nativeCall("speakerEnrollStart") !== true) {
      $("speaker-state").textContent = t("u7_050");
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
      enView({ title: t("ob_learn_voice"), text: t("u7_051"), count: Math.min(sp.n + 1, sp.total) + "/" + sp.total, busy: true, action: "Enregistrer" });
      enProgress(8000);
      nativeCall("speakerEnrollRecord");
      clearTimeout(spGuard);   // prise de 8 s au plus : sans réponse de l'application, l'écran ne reste pas bloqué
      spGuard = setTimeout(() => {
        if (sp.phase === "rec") speakerPrompt(t("u7_052"));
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
      enView({ title: t("u7_053"), text: t("u7_054"), count: sp.total + "/" + sp.total });
      nativeCall("speakerEnrollFinish");
    } else speakerPrompt("");
  }
  function speakerDone(raw) {
    const info = typeof raw === "string" ? parseJson(raw) : raw;
    if (sp.phase === "closed" || !info || typeof info !== "object") return;
    enProgress(0);
    if (info.ok === true) {
      sp.phase = "done-ok";
      enView({ title: t("u7_055"), text: t("u7_056"),
        action: "Terminer", cancel: "Fermer" });
    } else if (info.reason === "annule") speakerClose(false);
    else {
      sp.phase = "done-fail";
      enView({ title: t("u7_057"), text: speakerDoneText(info.reason), action: info.reason === "modele_absent" ? "" : "Recommencer", cancel: "Fermer" });
    }
  }
  $("speaker-learn").onclick = speakerOpen;
  $("speaker-forget").onclick = () => { nativeCall("clearSpeakerPrint"); speakerRefresh(); };
  // v148:end

  // --- branchements
  orb.onclick = () => { if (orbView.consumePetClick && orbView.consumePetClick()) return; toggleListening(); };
  $("mic").onclick = toggleListening;
  $("send").onclick = () => send(input.value, { fromUser: true });
  // Entrée envoie (même pendant que Clovis travaille : le serveur met la demande en file) ; Maj + Entrée va à la ligne.
  input.addEventListener("keydown", (event) => {
    if (event.key === "Enter" && !event.shiftKey && !event.isComposing) { event.preventDefault(); send(input.value, { fromUser: true }); }
  });
  input.addEventListener("input", () => { autoGrow(); renderAction(); });
  // STOP (à la place d'Envoyer) : même arrêt qu'avant (voix et demande en cours), et coupe aussi une écoute ouverte.
  $("stop").onclick = () => {
    stopSpeech(); api("/api/stop", {}).catch(() => {});
    if (listening) { if (native) native.stopListening(); else if (recognition) recognition.stop(); }
    if (typeof uxSetThinking === "function") uxSetThinking(false);
    if (typeof uxSetVoiceLive === "function") uxSetVoiceLive("");
    if (typeof uxToast === "function") { uxBuzz(12); uxToast(t("ux_stopped")); }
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
    if (typeof uxBuzz === "function") uxBuzz(10);
    await api("/api/reset", {}).catch(() => {});
    feed.replaceChildren();
    if (typeof uxClearFollowUps === "function") uxClearFollowUps();
    if (typeof uxSetThinking === "function") uxSetThinking(false);
    renderWelcome(); refreshEmpty(); closeSheet();
  }
  $("new-chat").onclick = newConversation;
  // Interrupteurs locaux : enregistrés dès qu'ils changent.
  $("opt-voice").onchange = () => {
    prefs.voice = $("opt-voice").checked;
    localStorage.setItem("clovisVoice", prefs.voice ? "1" : "0");
    if (typeof uxToast === "function") { uxToast(t("ux_saved")); uxBuzz(8); }
  };
  $("opt-notif").onchange = () => {
    prefs.notif = $("opt-notif").checked;
    localStorage.setItem("clovisNotif", prefs.notif ? "1" : "0");
    if (typeof uxToast === "function") { uxToast(t("ux_saved")); uxBuzz(8); }
  };
  // Plus de bouton « Enregistrer » (1.67) : la clé s'enregistre par « Essayer la clé » ou Entrée ; tous les autres réglages à la modification.

