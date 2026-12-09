  // --- fil : défilement automatique vers le bas, sauf si l'utilisateur est remonté
  const PIN_SLACK_PX = 48;
  let pinned = true;
  function scrollFeed() { if (pinned) feed.scrollTop = feed.scrollHeight; }
  feed.addEventListener("scroll", () => {
    pinned = feed.scrollHeight - feed.scrollTop - feed.clientHeight < PIN_SLACK_PX;
    $("to-bottom").hidden = pinned;
  }, { passive: true });
  $("to-bottom").onclick = () => { pinned = true; $("to-bottom").hidden = true; feed.scrollTop = feed.scrollHeight; };
  // Fil vide : grand rond, accueil et suggestions ; sinon rond réduit en haut.
  function refreshEmpty() {
    const empty = feed.childElementCount === 0;
    document.body.classList.toggle("empty", empty);
    $("new-chat").hidden = empty;
    if (empty) { pinned = true; $("to-bottom").hidden = true; }
  }

  function add(className, text, small) {
    const node = document.createElement("div");
    node.className = className;
    if (small) { const s = document.createElement("small"); s.textContent = small; node.appendChild(s); }
    node.appendChild(document.createTextNode(text));
    if (typeof uxEnhanceBubble === "function") uxEnhanceBubble(node, className, text);
    feed.appendChild(node);
    refreshEmpty();
    scrollFeed();
    return node;
  }

  // --- gestes : les étapes qui se suivent sont repliées dans une ligne « N gestes » qui se déplie
  function addStep(text) {
    let group = feed.lastElementChild;
    if (!group || !group.classList.contains("gestes")) {
      group = document.createElement("details"); group.className = "gestes";
      const summary = document.createElement("summary");
      summary.append(document.createElement("b"), Object.assign(document.createElement("span"), { className: "last" }));
      const list = document.createElement("div"); list.className = "list-g";
      group.append(summary, list);
      feed.appendChild(group);
      refreshEmpty();
    }
    const list = group.querySelector(".list-g");
    const line = document.createElement("div"); line.className = "step"; line.textContent = text;
    list.appendChild(line);
    const count = list.childElementCount;
    group.querySelector("summary b").textContent = count + (count > 1 ? t("u8_136") : t("u8_137"));
    group.querySelector("summary .last").textContent = text;
    scrollFeed();
    return line;
  }

  // --- file d'attente du serveur (événements « queued » / « dropped », champ « queue » de /api/events)
  const DROP_LABELS = { sans_reponse: t("drop_no_reply"), remplacee: t("drop_replaced"), file_pleine: t("drop_queue_full"), silence: t("drop_stopped") };
  const QUEUE_TEXT_MAX = 80;
  const norm = (value) => String(value || "").replace(/…$/, "").trim().toLowerCase();
  function findUserBubble(text) {
    const wanted = norm(text).slice(0, QUEUE_TEXT_MAX);
    const bubbles = [...feed.querySelectorAll(".msg.user")].reverse();
    if (!wanted) return null;
    return bubbles.find((node) => norm(node.dataset.text).slice(0, QUEUE_TEXT_MAX).startsWith(wanted)) || null;
  }
  function pillOf(bubble) {
    const next = bubble && bubble.nextElementSibling;
    return next && next.classList.contains("queue-pill") ? next : null;
  }
  function markQueued(d) {
    const position = Number.isInteger(d.position) && d.position >= 1 ? d.position : null;
    const bubble = findUserBubble(d.text);
    if (!bubble) { // demande introuvable dans le fil : pastille seule, avec le début du texte
      add("queue-pill", (position ? t("u8_138") + position + ")" : t("u8_139")) + (d.text ? " : " + String(d.text).slice(0, QUEUE_TEXT_MAX) : ""));
      return;
    }
    const pill = pillOf(bubble) || document.createElement("div");
    pill.className = "queue-pill";
    pill.textContent = position ? t("u8_138") + position + ")" : t("u8_139");
    if (!pill.parentNode) bubble.after(pill);
    scrollFeed();
  }
  function markDropped(d) {
    const pill = pillOf(findUserBubble(d.text));
    if (pill) pill.remove();
    const reason = DROP_LABELS[d.reason];
    if (d.reason === "silence") { add("msg dropped", reason); return; }   // 1.66 : ordre de silence, rien n'est dit
    add("msg dropped", t("dropped") + (reason ? " : " + reason : ""));
  }
  function renderQueue(count) {
    const box = $("queue-count");
    if (!Number.isInteger(count)) { box.hidden = true; return; } // ancien serveur : pas de compteur
    box.hidden = count <= 0;
    box.textContent = count + t("u8_140");
    if (count === 0) for (const pill of feed.querySelectorAll(".queue-pill")) pill.remove();
  }

  // --- état : en un mot dans l'en-tête ; le bouton rond devient STOP dès qu'il y a quelque chose à arrêter
  let serverBusy = false, offline = false;
  const STATE_WORDS = { listening: t("state_listening"), thinking: t("state_thinking"), speaking: t("state_speaking") };
  function stoppable() { return serverBusy || orb.className === "listening" || orb.className === "speaking"; }
  function renderAction() {
    document.body.classList.toggle("stoppable", stoppable());
    $("send").classList.toggle("ready", !!input.value.trim() || pending.length > 0);
    $("mic").classList.toggle("on", orb.className === "listening");
    const word = $("state-word");
    word.textContent = offline ? t("state_offline") : STATE_WORDS[orb.className] || (serverBusy ? t("state_working") : t("state_ready"));
    word.className = offline ? "off" : (orb.className || serverBusy ? "live" : "");
  }

  function setState(mode, label) {
    orb.className = mode || "";
    orbView.setMode(mode || "");
    stateLine.textContent = label || t("state_tap");
    if (typeof updateCompanionMood === "function") updateCompanionMood(mode || "");
    if (typeof uxSetThinking === "function") uxSetThinking(mode === "thinking");
    if (mode !== "listening" && typeof uxSetVoiceLive === "function") uxSetVoiceLive("");
    renderAction();
  }

  async function api(path, body) {
    const response = await fetch(path, {
      method: body === undefined ? "GET" : "POST",
      headers: { "X-Clovis-Key": pairKey, "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    if (response.status === 401) throw new Error("unpaired");
    return response.json();
  }

  // --- pont natif : l'app Android injecte window.ClovisNative et rappelle window.clovisNative
  const native = window.ClovisNative || null;
  let listening = false;
  function stopSpeech() {
    if (native) native.stopSpeaking(); else if ("speechSynthesis" in window) speechSynthesis.cancel();
  }
  window.clovisNative = {
    onSpeechPartial: (text) => { stateLine.textContent = String(text || ""); if (typeof uxSetVoiceLive === "function") uxSetVoiceLive(text); },
    onSpeechResult: (text) => { if (window.clovisObApi && window.clovisObApi.swallowSpeech()) return; send(String(text || ""), { voice: true }); },
    onSpeechError: (message) => { if (window.clovisObApi && window.clovisObApi.swallowSpeech()) { listening = false; return; } listening = false; add("msg error", String(message || t("u8_141"))); setState("", ""); },
    onSpeechState: (value) => {
      listening = value === "listening";
      if (listening) setState("listening", t("state_hearing")); else if (orb.className === "listening") setState("", "");
    },
    onTtsState: (value) => {
      if (value === "speaking") { maybeVoiceLink(); clearTimeout(followUpTimer); setState("speaking", t("state_name_speaks", { name: assistantName })); }
      else {
        if (orb.className === "speaking") setState("", "");
        if (followUpWanted) { clearTimeout(followUpTimer); followUpTimer = setTimeout(fireFollowUp, FOLLOW_UP_SETTLE_MS); }
      }
    },
    onAttachment: (info) => { if (info && info.id) addPending({ id: String(info.id), name: String(info.name || "fichier"), kind: String(info.kind || "other"), size: Number(info.size) || 0 }); },
    onAssist: () => { native.stopSpeaking(); native.listen(); },
    onMeeting: () => { if (typeof listenStartMeeting === "function") listenStartMeeting(); },
    onWakeState: (info) => renderWake(info),
    // Niveau sonore (0 à 1) mesuré par l'app : un nombre, jamais de son. source : "mic" ou "voice".
    onAudioLevel: (level, source) => {
      if (source === "topo") { if (typeof topoBriefAudioLevel === "function") topoBriefAudioLevel(level); return; }   // la voix du topo anime le lecteur du topo, pas la couronne
      orbView.setAudioLevel(level, source);
    },
    // Capteurs physiques au premier plan (inclinaison gyro/accéléro, secousse, aimant) : 4 nombres seulement.
    onMotion: (tx, ty, shake, mag) => { if (orbView.setMotion) orbView.setMotion(tx, ty, shake, mag); },
    onEnrollStep: (info) => enrollStep(info || {}),
    onEnrollDone: (info) => enrollDone(info || {}),
    onAmbientNoise: (info) => onEnAmbientNoise(info || {}),
    onVoicesChanged: () => loadVoices(),
    // L'état des autorisations a pu changer (retour au premier plan, réponse à la demande Android).
    onPhoneAccess: () => { redrawCapabilities(); },
    // Écoute muette (1.36) : l'app pousse l'état (JSON) et la réponse à une décision. Absents d'une app 1.34 : jamais appelés.
    onListenState: (json) => listenState(json),
    onListenDecided: (info) => listenDecided(info),
    // Vérification du locuteur (1.48) : absents d'une app 1.47, jamais appelés.
    onSpeakerEnrollStep: (n, total, state) => speakerStep(n, total, state),
    onSpeakerEnrollDone: (info) => speakerDone(info),
  };
  function parseJson(raw) { try { return JSON.parse(raw); } catch (error) { return null; } }

  // --- réglages natifs : mot d'éveil et voix (chaque appel est protégé pour les anciennes versions de l'app)
  function nativeCall(name, ...args) {
    try { return native && typeof native[name] === "function" ? native[name](...args) : undefined; }
    catch (error) { return undefined; }
  }
  // --- écoute de suite : Clovis a fini par une question, le micro s'ouvre quand il a fini de parler
  // App 1.27 et plus (expectFollowUp) : l'app ouvre l'écoute elle-même à la fin exacte de la parole, micro déjà ouvert.
  // App plus ancienne : minuteur d'avant (FOLLOW_UP_SETTLE_MS après la fin de la parole), inchangé.
  const FOLLOW_UP_SETTLE_MS = 400, FOLLOW_UP_MAX_WAIT_MS = 30000;
  let followUpWanted = false, followUpTimer = null;
  function cancelFollowUp() { followUpWanted = false; clearTimeout(followUpTimer); nativeCall("dropFollowUp"); }
  function fireFollowUp() { cancelFollowUp(); nativeCall("listenFollowUp"); }
  function followUpAfterSpeech(spoken) {
    if (!native) return;
    cancelFollowUp();
    if (spoken && nativeCall("expectFollowUp") === true) return;
    followUpWanted = true;
    // Pas de voix (ou rien à dire) : tout de suite. Sinon à la fin de la synthèse (onTtsState), avec une borne de secours.
    followUpTimer = setTimeout(fireFollowUp, spoken ? FOLLOW_UP_MAX_WAIT_MS : 0);
  }
  function nativeJson(name, fallback) {
    try { const raw = nativeCall(name); return raw ? JSON.parse(raw) : fallback; }
    catch (error) { return fallback; }
  }
  function fillSelect(select, items, current, emptyLabel) {
    select.replaceChildren();
    if (!items.length) {
      const option = document.createElement("option");
      option.value = ""; option.textContent = emptyLabel; select.appendChild(option);
      return;
    }
    for (const item of items) {
      const option = document.createElement("option");
      option.value = String(item.id); option.textContent = String(item.label);
      option.selected = String(item.id) === current;
      select.appendChild(option);
    }
  }
