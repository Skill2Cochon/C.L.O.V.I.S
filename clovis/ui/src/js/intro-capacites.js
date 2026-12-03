  // --- second accueil (1.61, cahier accueil-v2-final.md §4 à §7) : cartes de présentation dans le fil, carte de mise à jour,
  // page « Ce que je sais faire ». Le serveur juge les déclencheurs (événement `intro`, GET /api/intro) ; la page affiche,
  // filtre ce qui est déjà fait, et envoie « Plus tard » / « Non merci » (POST /api/intro/decide). Rien n'est gardé de la demande.
  const INTRO_WAIT_MS = 600000;
  const INTRO_LABEL = { later: "Plus tard", never: "Non merci" };
  const introState = { shown: new Set(), card: null, timer: 0, voiceLink: false, lastUser: "" };
  function openSheetOn(view) { $("open-settings").onclick(); showView(view); }
  function ouvrir(id) {
    // App sans requestPhoneAccess : seul l'accès aux notifications avait une ouverture à lui (openNotificationAccess).
    if (id === "notifications" && !(native && typeof native.requestPhoneAccess === "function")) { nativeCall("openNotificationAccess"); return; }
    nativeCall("requestPhoneAccess", id);
  }
  function dlAvailable() { return !!native && typeof native.startSttDownload === "function"; }   // 1.61 : l'app 1.59 n'a pas ce pont
  // Écrit un réglage serveur ; après un succès, la copie en mémoire (lue par « Ce que je sais faire ») est remplacée par une copie neuve.
  async function reglage(key, value) {
    try {
      const data = await api("/api/config", { [key]: value });
      if (data && !data.error && serverSettings) serverSettings = Object.assign({}, serverSettings, data.settings || { [key]: value });
    } catch (error) { /* le réglage reste tel quel */ }
  }
  function learn(button) { openSheetOn("eveil"); $(button).click(); }
  // Cartes de présentation : texte exact du cahier 4.2. main / second = [libellé, action]. plain : ni « Plus tard » ni « Non merci ».
  const CARDS = {
    notifications: { title: "Je peux vous annoncer vos messages.", main: ["Ouvrir la page", () => ouvrir("notifications")],
      text: () => "Quand un message privé arrive, je dis qui écrit. Vous me dites quoi faire par « " + wakeCall() + ", parle ». Il me faut l'accès aux notifications : vous l'activez vous-même dans Android." },
    battery: { title: "Android risque de me couper la nuit.", text: () => "Laissez-moi tourner sans limite de batterie, pour que je vous entende toujours.", main: ["Ouvrir la page", () => ouvrir("battery")] },
    assistant_role: { title: "Je peux m'ouvrir par un appui long.", text: () => "Choisissez-moi comme assistant par défaut. Android me confie aussi les appels et les SMS.", main: ["Ouvrir la page", () => ouvrir("assistant_role")] },
    voiceprint: { title: "Je vous entendrai mieux si j'apprends votre voix.", text: () => "Vous dites « " + wakeCall() + " » quelques fois. Deux minutes. Rien n'est enregistré, seule l'empreinte reste ici.", main: ["Commencer", () => learn("vp-learn")] },
    parle: { title: "Vous pouvez dire « parle » tout seul.", text: () => "Quand je vous demande si vous êtes là, un seul mot suffit. Apprenez-le-moi : 8 fois, une minute.", main: ["Apprendre « parle »", () => learn("pp-learn")] },
    speaker_check: { title: "Téléphone verrouillé, je ne lis rien de privé sans reconnaître votre voix.", text: () => "Apprenez-moi votre voix : une phrase, quelques fois.", main: ["Commencer", () => learn("speaker-learn")] },
    appearance: { title: "Vous pouvez changer mon allure.", text: () => "Clair ou sombre, et cinq formes pour mon rond.", main: ["Choisir", () => openSheetOn("apparence")] },
    dictation: { title: "Je peux mieux comprendre tout ce que vous me dites.", text: () => (dlAvailable() ? "Il faut télécharger 670 Mo, en Wi-Fi." : "Le modèle haute précision arrivera dans une mise à jour de l'app."),
      main: () => (dlAvailable() ? ["Télécharger", () => nativeCall("startSttDownload")] : ["Compris", null]) },
    google: { title: "Je ne vois pas encore votre courrier ni votre agenda.", text: () => "Reliez votre compte Google. Je lis, je n'envoie rien sans vous.", main: ["Relier Google", () => openSheetOn("connexions")] },
    drive: { title: "Pour lire votre Drive, il faut un accord de plus.", text: () => "En lecture seule.", main: ["Autoriser le Drive", () => { openSheetOn("connexions"); $("topo-drive").click(); }] },
    topo: { title: "Chaque matin, je peux vous lire votre topo.", text: () => "Quand vous dites bonjour, je le lis. Je vous demande d'abord si vous êtes là.", main: ["Compris", null], second: ["Ne pas le lire", () => reglage("topo_mode", "off")] },
    routines: { title: "Vous voulez que je le fasse à chaque fois ?", text: () => "Je peux en faire une routine. Vous pourrez l'éteindre.",
      main: () => (introState.lastUser ? ["Créer la routine", () => send("Crée une routine : " + introState.lastUser)] : ["Voir les routines", () => openSheetOn("actions")]) },
    mute_listen: { title: "Je peux prendre des notes pendant une conversation ou un appel.", text: () => "Vous le lancez, ou je le propose à chaque appel. Prévenez la personne. Rien n'est gardé sauf ce que vous acceptez.", main: ["Voir comment", () => openSheetOn("ecoute")] },
    style: { title: "J'ai écrit ce message comme vous.", text: () => "J'apprends de vos SMS envoyés, sur ce téléphone.", main: ["Garder", null], second: ["Ne plus imiter", () => reglage("style_mode", "off")] },
    confirm: { title: "Je vous demande votre accord pour l'argent et les réglages du téléphone.", text: () => "Vous pouvez en vouloir plus ou moins.", main: ["Compris", null], second: ["Changer", () => openSheetOn("accords")] },
    notes: { title: "Je garde vos notes et vos listes sur ce téléphone.", text: () => "Je peux aussi vous rappeler une chose à l'heure dite.", main: ["Compris", null], plain: true },
    media: { title: "Pour la musique, j'utilise YouTube Music.", text: () => "Vous pouvez choisir une autre appli.", main: ["Garder", null], second: ["Changer d'appli", () => openSheetOn("actions")] },
    notif_levels: { title: "Une appli que je ne connais pas m'envoie des notifications.", text: () => "Par défaut, je ne vous les lis pas. Vous choisissez appli par appli.", main: ["Choisir", () => openSheetOn("notifs")] },
  };
  // 1.61 : la carte `confirm` suit `confirm_mode` (cahier 4.2) ; les autres gardent leur titre fixe.
  const TITLE_BY_MODE = { confirm: { always: "Je vous demande votre accord pour tout geste définitif.", never: "Je ne vous demande jamais votre accord." } };
  const cardTitle = (id, spec) => ((TITLE_BY_MODE[id] || {})[String((serverSettings && serverSettings.confirm_mode) || "money_system")]) || spec.title;
  const introFlat = (spec) => (typeof spec.main === "function" ? spec.main() : spec.main);
  async function introDecide(id, choice) { try { return await api("/api/intro/decide", { id, choice }); } catch (error) { return null; } }
  // Filtre « déjà fait » pour les fonctions dont l'état vit dans l'app : jamais un objet vide, des champs précis.
  function introDone(id) {
    const grab = (name) => (native && typeof native[name] === "function" ? nativeJson(name, null) : null);
    if (id === "voiceprint") { const v = grab("getVoiceprint"); return !!v && v.enrolled === true; }
    if (id === "parle") { const v = grab("getPresencePrint"); return !!v && v.enrolled === true; }
    if (id === "speaker_check") { const v = grab("getSpeakerPrint"); return !!v && (v.learned === true || v.model !== "present"); }
    if (id === "dictation") { const w = grab("getWakeState"); return !!w && /Parakeet/.test(String(w.dictation || "")); }
    if (id === "battery" || id === "assistant_role" || id === "notifications") { const a = phoneAccess(); return !!a && !!a[id] && a[id].granted === true; }
    return false;
  }
  function introQuiet() {
    if (document.body.classList.contains("ob-on") || confirmId) return false;
    if (orb.className === "listening" || orb.className === "speaking") return false;
    const ls = native && typeof native.getListenState === "function" ? nativeJson("getListenState", null) : null;
    return !(ls && ls.call);
  }
  function showIntro(pending) {
    const spec = CARDS[pending.id];
    if (!spec || introState.card) return;
    const box = document.createElement("div");
    box.className = "intro-card"; box.dataset.intro = pending.id; box.setAttribute("role", "group"); const title = cardTitle(pending.id, spec); box.setAttribute("aria-label", title);
    const [mainLabel, mainAct] = introFlat(spec);
    const h = document.createElement("b"); h.textContent = title;
    const p = document.createElement("p"); p.textContent = spec.text();
    box.append(h, p);
    const rows = document.createElement("div"); rows.className = "intro-row";
    const mk = (label, fn) => { const b = document.createElement("button"); b.type = "button"; b.className = "intro-btn"; b.textContent = label; b.onclick = fn; return b; };
    const close = (choice) => { box.remove(); introState.card = null; introState.shown.add(pending.id); if (choice) introDecide(pending.id, choice); };
    const main = mk(mainLabel, () => { close(mainAct ? "" : "done"); if (mainAct) mainAct(); });
    main.classList.add("main"); rows.append(main);
    if (spec.second) rows.append(mk(spec.second[0], () => { close("done"); spec.second[1](); }));
    box.append(rows);
    if (!spec.plain) {
      const lower = document.createElement("div"); lower.className = "intro-row";
      lower.append(mk(INTRO_LABEL.later, () => close("later")), mk(INTRO_LABEL.never, () => close("never")));
      box.append(lower);
    }
    feed.append(box); scrollFeed();
    introState.card = box;
    if (pending.voice && pending.spoken && native && prefs.voice) nativeCall("speak", pending.spoken);   // phrase fixe, aucun contenu privé
  }
  async function placeIntro(pending, since) {
    if (!pending || !CARDS[pending.id] || introState.shown.has(pending.id)) return;
    if (introDone(pending.id)) { introDecide(pending.id, "done"); return; }
    if (!introQuiet()) {
      if (Date.now() - since > INTRO_WAIT_MS) return;   // le serveur la met de côté (held) : elle revient à la prochaine ouverture
      clearTimeout(introState.timer); introState.timer = setTimeout(() => placeIntro(pending, since), 1000); return;
    }
    let answer = null;
    try { answer = await api("/api/intro/shown", { id: pending.id }); } catch (error) { answer = null; }
    if (answer && answer.ok === true) showIntro(pending);
  }
  function showUpdateCard(whatsnew) {
    if (!whatsnew || !Array.isArray(whatsnew.entries) || !whatsnew.entries.length || document.body.classList.contains("ob-on") || $("whatsnew-card")) return;
    const lines = whatsnew.entries.flatMap((e) => e.lines || []);
    const box = document.createElement("div"); box.id = "whatsnew-card"; box.className = "intro-card hl"; box.setAttribute("role", "group"); box.setAttribute("aria-label", "Nouveau dans cette version");
    const h = document.createElement("b"); h.textContent = "Nouveau dans cette version";
    const ul = document.createElement("ul");
    for (const line of lines.slice(0, 3)) { const li = document.createElement("li"); li.textContent = line; ul.append(li); }
    box.append(h, ul);
    if (lines.length > 3) {
      const more = document.createElement("details"); const s = document.createElement("summary"); s.textContent = "et " + (lines.length - 3) + (lines.length - 3 > 1 ? " autres changements" : " autre changement");
      more.append(s);
      for (const line of lines.slice(3)) { const q = document.createElement("p"); q.textContent = line; more.append(q); }
      box.append(more);
    }
    const rows = document.createElement("div"); rows.className = "intro-row";
    const ok = document.createElement("button"); ok.type = "button"; ok.className = "intro-btn main"; ok.textContent = "Compris";
    ok.onclick = async () => { box.remove(); await reglage("whatsnew_seen", String(whatsnew.release)); };
    rows.append(ok); box.append(rows);
    feed.prepend(box);
  }
  async function refreshIntro(moment) {
    let view = null;
    try { view = await api("/api/intro?moment=" + moment); } catch (error) { return; }
    if (!view || view.error) return;
    showUpdateCard(view.whatsnew);
    voiceResync(view.items);
    if (view.pending) placeIntro(view.pending, Date.now());
  }
  // 1.61 : app remise à zéro (empreintes perdues) : les cartes de la voix données pour faites repassent à faire (jamais « non merci »).
  const VOICE_CHECKS = { voiceprint: "getVoiceprint", parle: "getPresencePrint", speaker_check: "getSpeakerPrint" };
  function voiceResync(items) {
    if (!Array.isArray(items) || !native) return;
    for (const it of items) {
      const method = VOICE_CHECKS[it.id];
      if (!method || typeof native[method] !== "function" || !["done", "later", "parked"].includes(it.state)) continue;
      if (nativeJson(method, null) && !introDone(it.id)) api("/api/intro/decide", { id: it.id, choice: "reopen", reset: true }).catch(() => null);
    }
  }
  function introEvent() { refreshIntro("poll"); }
  // Lien « Changer ma voix » sous la première réponse dite, page visible, une seule fois (jamais une carte).
  async function maybeVoiceLink() {
    if (introState.voiceLink || !native || document.visibilityState !== "visible" || document.body.classList.contains("ob-on")) return;
    const vs = nativeJson("getVoiceSettings", null);
    if (!vs || vs.voice) return;
    introState.voiceLink = true;
    let answer = null;
    try { answer = await api("/api/intro/ask", { id: "voice" }); } catch (error) { return; }
    if (!answer || answer.allowed !== true) return;
    const a = document.createElement("button"); a.type = "button"; a.className = "intro-link"; a.textContent = "Changer ma voix"; a.onclick = () => { a.remove(); openSheetOn("voix"); };
    feed.append(a); scrollFeed();
  }

  // --- page « Ce que je sais faire » (cahier §5) : états recalculés à chaque ouverture, jamais pris dans le ledger seul.
  // 1.67 : seul endroit des autorisations. Les 12 accès de PERMS y sont tous : micro et notifications de l'app dans « M'entendre »,
  // les paramètres restreints sur leur ligne (« Bloquée »), les sous-accès de « Contacts, appels et SMS » nommés quand ils manquent.
  let capDownload = -1;
  const CAP_STATES = { todo: t("cap_state_todo"), ready: t("cap_state_ready"), off: t("cap_state_off"), dev: t("cap_state_dev"), blocked: t("cap_state_blocked") };
  const CAP_ROWS = [
    ["notifications", t("cap_row_notifications")], ["accessibility", t("cap_row_accessibility")], ["restricted", t("cap_row_restricted")],
    ["contacts", t("cap_row_contacts")], ["hear", t("cap_row_hear")],
    ["assistant_role", t("cap_row_assistant_role")], ["battery", t("cap_row_battery")], ["voiceprint", t("cap_row_voiceprint")],
    ["parle", t("cap_row_parle")], ["speaker_check", t("cap_row_speaker_check")], ["voice", t("cap_row_voice")], ["appearance", t("cap_row_appearance")],
    ["dictation", t("cap_row_dictation")], ["google", t("cap_row_google")], ["drive", t("cap_row_drive")], ["topo", t("cap_row_topo")],
    ["routines", t("cap_row_routines")], ["mute_listen", t("cap_row_mute_listen")], ["style", t("cap_row_style")], ["confirm", t("cap_row_confirm")],
    ["notes", t("cap_row_notes")], ["media", t("cap_row_media")], ["notif_levels", t("cap_row_notif_levels")], ["pc", t("cap_row_pc")],
  ];
  const CAP_ACCESS = { notifications: ["notifications"], accessibility: ["accessibility"], restricted: ["restricted"],
    contacts: ["contacts", "call_log", "sms_read", "sms_send", "call"], hear: ["mic", "post_notifications"], assistant_role: ["assistant_role"], battery: ["battery"] };
  const CAP_RESTRICTED_HINT = t("cap_restricted_hint");
  const CAP_MISSING_SHOWN = ["contacts", "hear"];   // lignes à plusieurs accès : on dit lesquels manquent
  const CAP_ACTIONS = {   // lignes sans carte de présentation : bouton direct
    accessibility: [t("cap_btn_open"), () => ouvrir("accessibility")], contacts: [t("cap_btn_open"), () => ouvrir("contacts")],
    hear: [t("cap_btn_open"), () => ouvrir("mic")], restricted: [t("cap_btn_app_details"), () => nativeCall("openAppDetails")],
    voice: [t("cap_btn_choose"), () => openSheetOn("voix")],
  };
  function redrawCapabilities() {
    const view = document.querySelector('#sheet .view[data-view="savoir"]');
    if ($("sheet").classList.contains("open") && view && !view.hidden) renderCapabilities();
  }
  async function capStates() {
    const grab = (name) => (native && typeof native[name] === "function" ? nativeJson(name, null) : null);
    // 1.67 : l'état déjà en mémoire (réglages, compte Google) ; relu seulement s'il manque.
    const srv = serverSettings || (await api("/api/settings").then((d) => d && d.settings).catch(() => null)) || {};
    const items = await api("/api/intro?moment=poll").then((v) => (v && v.items) || []).catch(() => []);
    const ledger = {}; for (const it of items) ledger[it.id] = it.state;
    const access = phoneAccess(), got = (id) => !!(access && access[id] && access[id].granted);
    const notifGranted = access ? got("notifications") : !!(appSettings && appSettings.notification_access === true);   // app sans getPhoneAccess
    const dl = native && typeof native.sttDownloadState === "function" ? nativeJson("sttDownloadState", null) : null;   // téléchargement de la dictée haute précision en cours : pourcentage affiché sur la ligne
    capDownload = dl && dl.state && !["none", "idle", "done", "failed"].includes(dl.state) ? Math.max(0, Math.min(100, Number(dl.pct) || 0)) : -1;
    const vp = grab("getVoiceprint"), pp = grab("getPresencePrint"), sp = grab("getSpeakerPrint"), vs = grab("getVoiceSettings"), wk = grab("getWakeState");
    const gs = google.status || await api("/api/google/status").catch(() => null);
    const connected = googleLinked(gs), driveOn = googleDrive(gs);   // la définition du topo : une seule pour « relié » et « Drive accordé »
    const on = (k, d) => (srv[k] === undefined ? d : srv[k] === "on");
    const ready = {
      notifications: notifGranted && srv.copilot !== "off", accessibility: got("accessibility"), restricted: got("restricted"),
      contacts: CAP_ACCESS.contacts.every(got), hear: CAP_ACCESS.hear.every(got), assistant_role: got("assistant_role"),
      battery: got("battery") || srv.listen_mode === "on_demand", voiceprint: !!vp && vp.enrolled === true, parle: !!pp && pp.enrolled === true,
      speaker_check: !!sp && (sp.learned === true || sp.model !== "present"), voice: !!vs && !!vs.voice, appearance: ledger.appearance === "done" || !!localStorage.getItem("clovisTheme"),
      dictation: !!wk && /Parakeet/.test(String(wk.dictation || "")), google: connected, drive: driveOn && on("drive_mode", true),
      topo: on("topo_mode", true) && driveOn, routines: on("routines_mode", true), mute_listen: on("mute_listen", false), style: srv.style_mode !== "off",
      confirm: true, notes: on("notes_mode", true), media: true, notif_levels: true,
    };
    const off = { topo: srv.topo_mode === "off", routines: srv.routines_mode === "off", style: srv.style_mode === "off", notes: srv.notes_mode === "off" };
    return CAP_ROWS.map(([id, label]) => {
      if ((id === "restricted" || id === "hear") && !access) return null;   // accès illisibles (app ancienne) : ni « Bloquée » ni bouton sans effet
      let state = id === "pc" ? "dev" : ledger[id] === "never" || off[id] ? "off" : ready[id] ? "ready" : "todo";
      if (id === "restricted" && state === "todo" && access.restricted && access.restricted.blocked) state = "blocked";
      if (id === "speaker_check" && sp && sp.model !== "present") return null;   // ligne cachée sans modèle (F-D9)
      if (id === "battery" && srv.listen_mode === "on_demand") return null;
      const missing = CAP_MISSING_SHOWN.includes(id) ? CAP_ACCESS[id].filter((a) => !got(a)) : [];
      const extra = id === "notifications" && !access && state === "todo" ? CAP_RESTRICTED_HINT : "";   // app sans getPhoneAccess : la consigne de l'ancien panneau
      return { id, label, state, missing, extra };
    }).filter(Boolean);
  }
  async function renderCapabilities() {
    const box = $("cap-list"); box.setAttribute("aria-busy", "true");
    const rows = await capStates();
    box.replaceChildren();
    const mk = (label, fn) => { const b = document.createElement("button"); b.type = "button"; b.className = "cap-btn"; b.textContent = label; b.onclick = fn; return b; };
    for (const row of rows) {
      const li = document.createElement("div"); li.className = "cap-row" + (row.state === "dev" ? " dim" : ""); li.dataset.cap = row.id;
      const name = document.createElement("span"); name.className = "cap-name"; name.textContent = row.label + (row.id === "dictation" && capDownload >= 0 ? " : " + capDownload + " %" : "");
      const st = document.createElement("span"); st.className = "cap-state " + (row.state === "blocked" ? "todo" : row.state); st.textContent = CAP_STATES[row.state];
      li.append(name, st);
      const spec = CARDS[row.id], act = row.missing.length ? [t("cap_btn_open"), () => ouvrir(row.missing[0])] : CAP_ACTIONS[row.id] || (spec && introFlat(spec));
      if (row.state === "off") li.append(mk(t("cap_btn_enable"), async () => { await introDecide(row.id, "reopen"); const back = { topo: ["topo_mode", "on"], routines: ["routines_mode", "on"], style: ["style_mode", "exemples"], notes: ["notes_mode", "on"] }[row.id]; if (back) await reglage(back[0], back[1]); renderCapabilities(); }));
      else if ((row.state === "todo" || row.state === "blocked") && act) li.append(mk(act[0], () => { if (act[1]) act[1](); else introDecide(row.id, "done").then(renderCapabilities); }));
      if (CAP_ACCESS[row.id] && row.state !== "ready" && row.state !== "off" && ["notifications", "accessibility", "contacts"].includes(row.id)) li.append(mk(t("cap_btn_dismiss"), async () => { await introDecide(row.id === "contacts" ? "contacts" : row.id, "never"); renderCapabilities(); }));
      if (PHONE_ACCESS_NOTES[row.id] && row.state !== "ready" && row.state !== "off") li.append(el("div", "hint", withName(PHONE_ACCESS_NOTES[row.id])));
      if (row.extra) li.append(el("div", "hint", row.extra));
      if (row.missing.length && row.state !== "ready") li.append(el("div", "hint", t("cap_to_grant") + row.missing.map((a) => (PHONE_ACCESS[a] ? PHONE_ACCESS[a][0] : a)).join(", ") + "."));
      box.append(li);
    }
    if (native && typeof native.openAppDetails === "function") {   // les autres accès : la liste d'Android elle-même
      const more = el("button", "linkbtn", t("cap_all_perms")); more.type = "button"; more.dataset.capLink = "android";
      more.onclick = () => nativeCall("openAppDetails"); box.append(more);
    }
    box.removeAttribute("aria-busy");
  }
