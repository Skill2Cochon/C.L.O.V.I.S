  // --- voix
  // eventId : identifiant d'événement serveur ; une seule voix (page ou service d'éveil) lit une réponse.
  // Renvoie true si cette page a pris la lecture.
  const spokenIds = new Set();
  function claimSpoken(eventId) {
    if (spokenIds.has(eventId)) return false;
    spokenIds.add(eventId);
    if (spokenIds.size > 200) spokenIds.delete(spokenIds.values().next().value);
    return true;
  }
  function speak(text, eventId) {
    if (!prefs.voice || !text) return false;
    if (document.body.classList.contains("ob-on")) return false;   // accueil ouvert : la page ne parle pas par-dessus
    if (native) {
      // APK <= 1.12 : pas de speakEvent, la page lit comme avant.
      if (eventId == null || typeof native.speakEvent !== "function") { native.speak(text); return true; }
      return nativeCall("speakEvent", String(eventId), text) === true;
    }
    if (eventId != null && !claimSpoken(eventId)) return false;
    if (!("speechSynthesis" in window)) return false;
    speechSynthesis.cancel();
    const utterance = new SpeechSynthesisUtterance(text);
    utterance.lang = lang === "fr" ? "fr-FR" : (lang || "en-US");
    utterance.onstart = () => setState("speaking", t("state_name_speaks", { name: assistantName }));
    utterance.onend = () => setState("", "");
    speechSynthesis.speak(utterance);
    return true;
  }

  const Recognition = window.SpeechRecognition || window.webkitSpeechRecognition;
  let recognition = null;
  function toggleListening() {
    if (native) {
      if (listening) { native.stopListening(); return; }
      cancelFollowUp(); native.stopSpeaking(); native.listen(); return;
    }
    if (!Recognition) { add("msg error", t("err_dictation")); return; }
    if (listening) { recognition.stop(); return; }
    speechSynthesis.cancel();
    recognition = new Recognition();
    recognition.lang = lang === "fr" ? "fr-FR" : (lang || "en-US");
    recognition.interimResults = true;
    recognition.onstart = () => { listening = true; setState("listening", t("state_hearing")); };
    recognition.onresult = (event) => {
      const result = event.results[event.results.length - 1];
      stateLine.textContent = result[0].transcript;
      if (result.isFinal) send(result[0].transcript, { voice: true });
    };
    recognition.onerror = (event) => {
      if (event.error === "not-allowed") add("msg error", t("err_mic_denied"));
    };
    recognition.onend = () => { listening = false; if (orb.className === "listening") setState("", ""); };
    recognition.start();
  }

  // --- envoi et arrêt
  // 1.71 : phrase de démarrage d'écoute (tapée ou dite au micro de la page) reconnue par le pont : la feuille de
  // consentement s'ouvre, rien ne part au serveur. Pont absent, ancien ou en erreur, réglage éteint, appel ou séance en cours :
  // faux, l'envoi se fait normalement. La liste des phrases reste côté app, jamais ici.
  function listenTypedStart(text) {
    try {
      return listenUsable() && listen.on === true && listen.canStart === true && listenCanStart(listen)
        && nativeCall("isListenStart", text) === true;
    } catch (error) { return false; }
  }
  async function send(text, opts) {
    text = (text || "").trim();
    if (!text && pending.length === 0) return;
    cancelFollowUp();
    // Seul un vrai geste (Envoyer, Entrée) relance la chaîne ; la parole captée par une écoute de suite ne la remet pas à zéro.
    if (opts && opts.fromUser) nativeCall("followUpUserStarted");
    const ids = pending.map((item) => item.id);
    if (typeof uxTrackHabit === "function") uxTrackHabit(text);
    if (typeof uxClearFollowUps === "function") uxClearFollowUps();
    if (typeof uxBuzz === "function") uxBuzz(8);
    try { sessionStorage.removeItem("clovisDraft"); } catch (error) { /* rien */ }
    input.value = ""; autoGrow(); renderAction();
    if (ids.length === 0 && listenTypedStart(text)) {
      add("msg user", text);   // la ligne s'affiche comme un envoi ; la feuille « J'ai prévenu, écouter » suit, rien n'est envoyé
      listenAct("startListen");
      return;
    }
    try {
      // « source » (cahier §4.1) : « voix » quand le texte vient du micro, « page » sinon.
      const answer = await api("/api/chat", { text, attachments: ids, source: opts && opts.voice ? "voix" : "page" });
      if (answer.error) { add("msg error", answer.error); return; }
      pending = pending.filter((item) => !ids.includes(item.id));
      renderChips();
    } catch (error) { add("msg error", error.message === "unpaired" ? unpaired() : t("err_no_answer", { name: assistantName })); }
  }
  const unpaired = () => t("err_unpaired");

  // --- pièces jointes
  const SMALL_IMAGE_BYTES = 300 * 1024, MAX_SIDE = 1600;
  let pending = [];

  function renderChips() {
    const chips = $("chips");
    chips.replaceChildren();
    for (const item of pending) {
      const chip = document.createElement("div"); chip.className = "chip";
      const label = document.createElement("span"); label.textContent = item.name;
      const remove = document.createElement("button");
      remove.textContent = "✕"; remove.setAttribute("aria-label", t("remove_item", { name: item.name }));
      remove.onclick = () => { pending = pending.filter((other) => other.id !== item.id); renderChips(); };
      chip.append(label, remove); chips.appendChild(chip);
    }
    renderAction();
  }
  function addPending(item) { pending = [...pending.filter((other) => other.id !== item.id), item]; renderChips(); }

  async function shrinkImage(file) {
    if (file.type === "image/gif" || file.size < SMALL_IMAGE_BYTES) return { blob: file, name: file.name };
    const bitmap = await createImageBitmap(file);
    const scale = Math.min(1, MAX_SIDE / Math.max(bitmap.width, bitmap.height));
    const canvas = document.createElement("canvas");
    canvas.width = Math.round(bitmap.width * scale); canvas.height = Math.round(bitmap.height * scale);
    canvas.getContext("2d").drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, "image/jpeg", 0.85));
    if (!blob) return { blob: file, name: file.name };
    return { blob, name: file.name.replace(/\.[^.]*$/, "") + ".jpg" };
  }

  async function uploadFile(file) {
    let prepared = { blob: file, name: file.name || "fichier" };
    if (file.type.startsWith("image/")) {
      try { prepared = await shrinkImage(file); } catch (error) { /* image envoyée telle quelle */ }
    }
    const response = await fetch("/api/upload?name=" + encodeURIComponent(prepared.name), {
      method: "POST",
      headers: { "X-Clovis-Key": pairKey, "Content-Type": prepared.blob.type || "application/octet-stream" },
      body: prepared.blob,
    });
    if (response.status === 401) throw new Error("unpaired");
    const data = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(data.error || t("err_send_refused", { status: response.status }));
    addPending(data);
  }

  async function attachFiles(files) {
    for (const file of files) {
      try { await uploadFile(file); }
      catch (error) { add("msg error", error.message === "unpaired" ? unpaired() : file.name + " : " + error.message); }
    }
  }

  let confirmId = "";
  // `nonce` : celui de la carte (événement confirm), donné à l'app pour la preuve du « oui » vocal ; jamais une clé.
  function setConfirmPending(id, nonce) { confirmId = id; nativeCall("setConfirmPending", id, nonce || ""); }
  function confirmCard(data) {
    const card = add("card confirm", data.summary, t("approval_required") + data.reason);
    if (orbView && orbView.flashMood) orbView.flashMood("interro", 3200);
    setConfirmPending(String(data.id), String(data.voice_nonce || ""));
    const row = document.createElement("div"); row.className = "row";
    const no = document.createElement("button"); no.className = "btn"; no.textContent = t("u8_142");
    const yes = document.createElement("button"); yes.className = "btn yes"; yes.textContent = t("u8_143");
    const answer = (accepted) => {
      no.disabled = yes.disabled = true;
      if (typeof uxBuzz === "function") uxBuzz(14);
      if (confirmId === String(data.id)) setConfirmPending("");
      if (accepted && orbView && orbView.flashMood) orbView.flashMood("happy", 1400);
      api("/api/confirm", { id: data.id, accepted }).catch(() => {});
    };
    no.onclick = () => answer(false); yes.onclick = () => answer(true);
    row.append(no, yes); card.appendChild(row);
    scrollFeed();
  }

  // --- flux d'événements
  // Lecture à voix haute d'une notification (cahier 1.15 §5.3) : case cochée, interrupteur du copilote COUPÉ (`copilot`
  // de /api/events), message d'une appli de messagerie (messaging: true) et non pris en charge. Copilote allumé ou mode
  // inconnu : rien n'est lu, même un message que le copilote ne prend pas en charge (groupe, autre notification).
  function readsNotificationAloud(d, notifPref, copilot) {
    return notifPref === true && copilot === "off" && d.messaging === true && d.copilot !== true;
  }

  let lastId = 0, live = false;
  // Page rouverte (ex. depuis la notification d'un texte long, sans bouton « Oui ») : la carte relue, seulement si rien ne l'a close depuis.
  let replayedCard = null;
  function showReplayedCard() { const d = replayedCard; replayedCard = null; if (d && live) confirmCard(d); }
  const AUTO_SUMMARY_MAP = {
    "Événement ajouté à l'agenda": t("auto_cal_added"),
    "Événement modifié dans l'agenda": t("auto_cal_updated"),
    "Brouillon Gmail créé": t("auto_gmail_draft"),
    "Tâche ajoutée": t("auto_task_added"),
    "Liste Google Tasks créée": t("auto_task_list_created"),
    "Tâche modifiée": t("auto_task_updated"),
    "Tâche marquée faite": t("auto_task_done"),
    "Google Doc créé dans Clovis/Notes": t("auto_doc_created"),
    "Google Sheet créée dans Clovis/Feuilles": t("auto_sheet_created"),
    "Ligne ajoutée dans Google Sheets": t("auto_sheet_row_added"),
  };
  function autoSummaryText(raw) {
    const s = String(raw || "");
    if (Object.prototype.hasOwnProperty.call(AUTO_SUMMARY_MAP, s)) return AUTO_SUMMARY_MAP[s];
    if (s.startsWith("Envoyer la réponse dans ")) return t("auto_reply_sent_in", { app: s.slice("Envoyer la réponse dans ".length) });
    return s;
  }
  function handle(event) {
    const d = event.data || {};
    if (replayedCard && ["user", "reply", "idle", "error"].includes(event.type)) replayedCard = null;
    switch (event.type) {
      case "user": {
        const bubble = add("msg user", [d.text, ...(d.attachments || []).map((a) => "📎 " + a.name)].filter(Boolean).join("\n"));
        bubble.dataset.text = String(d.text || "");
        introState.lastUser = String(d.text || "");   // mémoire de la page seulement, jamais écrite
        if (live) { pinned = true; scrollFeed(); setState("thinking", t("state_name_thinks", { name: assistantName })); }
        break;
      }
      case "step": {
        const detail = Object.values(d.args || {}).join(" · ");
        addStep("› " + (STEP_LABELS[d.tool] || d.tool) + (detail ? " " + detail : ""));
        break;
      }
      case "intro": if (live) introEvent(); break;
      case "queued": markQueued(d); break;
      case "dropped": markDropped(d); break;
      case "reply":
        if (typeof uxSetThinking === "function") uxSetThinking(false);
        add(d.own === true ? "msg clovis own" : "msg clovis", d.text);   // 1.69 : « own » = Clovis a agi de lui-même
        if (d.quiet === true) break;   // 1.66 : réveil accidentel, écrite dans le fil seulement : ni lue ni écoute de suite
        if (live) {
          if (d.own !== true && typeof uxShowFollowUps === "function") uxShowFollowUps(d.text, d.expects_answer === true);
          if (orbView && orbView.flashMood) orbView.flashMood(d.expects_answer === true ? "ask" : "notify", 2000);
          // Une seule écoute de suite par réponse : seule la voix qui a vraiment pris la lecture la demande.
          // Page muette : elle ne réclame rien, le service (exécution sans interface) lit et demande la suite.
          if (speak(d.text, event.id) && d.expects_answer === true) followUpAfterSpeech(true);
        }
        break;
      case "auto": addStep(t("u8_144") + autoSummaryText(d.summary)); break;
      case "llm_failover": addStep(t("failover", { name: String((providerOf(d.to) || {}).name || d.to || t("backup")) })); refreshKeyInfo().then(() => { renderLlm(); renderSummaries(); }); break;
      case "error": if (typeof uxSetThinking === "function") uxSetThinking(false); add("msg error", d.text); if (live) setState("", ""); break;
      case "confirm": if (live) confirmCard(d); else { replayedCard = d; setTimeout(showReplayedCard, 0); } break;
      case "notification":
        add("card note", (d.title ? d.title + " — " : "") + d.text, t("notification_dot") + d.app);
        if (live && orbView && orbView.flashMood) orbView.flashMood("notify", 1800);
        if (live && readsNotificationAloud(d, prefs.notif, copilotMode)) speak(t("u8_145") + d.title + ". " + d.text, event.id);
        break;
      case "audio": break;   // 1.60 : réveil seulement, le champ `audio` de la réponse suffit
      case "idle": if (typeof uxSetThinking === "function") uxSetThinking(false); if (confirmId) setConfirmPending(""); if (live && orb.className === "thinking") setState("", ""); break;
    }
  }

  let confirmMode = null; // inconnu tant que le serveur n'a pas répondu
  let followUpMode = null;
  let copilotMode = null;
  const link = { key: null, portal: null, screen: false }; // état des connexions vu par /api/events (null : inconnu)
  function showConfirmWarning() { $("confirm-warning").hidden = $("confirm-mode").value !== "never"; }
  $("confirm-mode").onchange = showConfirmWarning;

