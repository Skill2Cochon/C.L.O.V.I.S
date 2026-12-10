  // --- 1.51 : topo du matin (état seulement, jamais un contenu)
  // topo-pure:begin
  const _topoT = typeof t === "function";
  const TOPO_RESULTS = {
    absent: (_topoT ? t("topo_res_absent") : "rien dans le dossier pour l'instant"),
    nouveau: (_topoT ? t("topo_res_new") : "nouveau topo reçu"),
    deja: (_topoT ? t("topo_res_already") : "déjà reçu"),
    refuse: (_topoT ? t("topo_res_refused") : "fichier refusé (vérification échouée)"),
    drive_scope: (_topoT ? t("topo_res_drive") : "accès au Drive manquant"),
    non_relie: (_topoT ? t("topo_res_unlinked") : "compte non relié"),
  };
  function topoResultText(result) {
    if (typeof result !== "string") return "";
    if (Object.prototype.hasOwnProperty.call(TOPO_RESULTS, result)) return TOPO_RESULTS[result];
    return /^erreur [a-z0-9_]{1,40}$/.test(result)
      ? (_topoT ? t("topo_err_google", { code: result.slice(7) }) : "Google n'a pas répondu (" + result.slice(7) + ")")
      : "";
  }
  function topoDateText(date) {
    const match = typeof date === "string" ? /^[0-9]{4}-([0-9]{2})-([0-9]{2})$/.exec(date) : null;
    return match ? match[2] + "/" + match[1] : "";
  }
  const googleLinked = (gs) => !!gs && typeof gs === "object" && gs.connected === true;
  const googleDrive = (gs) => googleLinked(gs) && !!gs.services && gs.services.drive === true;
  const googleDriveFile = (gs) => googleLinked(gs) && !!gs.services && gs.services.drivefile === true;
  const topoAuto = (ts) => (ts && typeof ts === "object" && ts.auto && typeof ts.auto === "object" && ts.auto.on === true ? ts.auto : null);
  const TOPO_AUTO_CODES = {
    pas_de_cle: (_topoT ? t("topo_auto_nokey") : "Mode solo actif (voix masculine locale). Ajoute une clé Gemini dans Réglages → Modèle et clé pour les deux voix studio."),
    cle_refusee: (_topoT ? t("topo_auto_badkey") : "Google a refusé la clé Gemini du topo de Clovis : vérifie-la dans les réglages du modèle."),
    quota: (_topoT ? t("topo_auto_quota") : "Le quota de ta clé Gemini est atteint : le topo de Clovis réessaiera plus tard."),
    plafond: (_topoT ? t("topo_auto_cap") : "Le plafond de coût du topo de Clovis est atteint pour aujourd'hui ou pour ce mois."),
    pas_de_modele: (_topoT ? t("topo_auto_nomodel") : "Le topo de Clovis a besoin d'un modèle : ajoute sa clé dans les réglages du modèle."),
  };
  const TOPO_AUTO_OTHER = (_topoT ? t("topo_auto_other") : "Le topo de Clovis n'a pas pu être fabriqué aujourd'hui.");
  const TOPO_AUTO_STATES = {
    attente: (_topoT ? t("topo_auto_wait") : "Topo de Clovis : pas encore fait ce matin."),
    ecriture: (_topoT ? t("topo_auto_prep") : "Topo de Clovis : en préparation."),
    audio: (_topoT ? t("topo_auto_prep") : "Topo de Clovis : en préparation."),
    pret: (_topoT ? t("topo_auto_ready") : "Topo de Clovis : prêt."),
  };
  const TOPO_AUTO_DRIVE = {
    fait: (_topoT ? t("topo_drive_done") : "Rangé dans ton Drive, dossier Clovis puis Topos."),
    echec: (_topoT ? t("topo_drive_fail") : "Le rangement dans ton Drive n'a pas abouti : l'audio reste sur ton téléphone."),
    sans_droit: (_topoT ? t("topo_drive_noright") : "Pas rangé dans ton Drive : ajoute l'accès avec le bouton ci-dessous."),
    en_attente: (_topoT ? t("topo_drive_wait") : "Rangement dans ton Drive en attente."),
  };
  function topoAutoText(auto) {
    const code = typeof auto.code === "string" ? auto.code : "";
    const known = Object.prototype.hasOwnProperty.call(TOPO_AUTO_CODES, code);
    const parts = [];
    if (auto.etat === "echec" || (auto.etat === "attente" && known)) parts.push(known ? TOPO_AUTO_CODES[code] : TOPO_AUTO_OTHER);
    else if (Object.prototype.hasOwnProperty.call(TOPO_AUTO_STATES, auto.etat)) parts.push(TOPO_AUTO_STATES[auto.etat]);
    const drive = typeof auto.drive === "string" && Object.prototype.hasOwnProperty.call(TOPO_AUTO_DRIVE, auto.drive) ? auto.drive : "";
    if (drive && (drive !== "en_attente" || auto.etat === "pret")) parts.push(TOPO_AUTO_DRIVE[drive]);
    return parts.join(" ");
  }
  function topoView(gs, ts, mode) {
    if (!gs || typeof gs !== "object" || !gs.services || typeof gs.services !== "object") return { visible: false, text: "", button: "", fileButton: false };
    if (!googleLinked(gs)) return { visible: true, text: (_topoT ? t("topo_need_google") : "Le topo du matin est inactif : relie d'abord ton compte Google."), button: "", fileButton: false };
    const auto = topoAuto(ts);
    if (!auto && !googleDrive(gs) && !googleDriveFile(gs)) {
      const pending = gs.extra_pending === "drive";
      return { visible: true, fileButton: false,
        button: pending ? (_topoT ? t("topo_btn_retry") : "Recommencer l'autorisation") : (_topoT ? t("topo_btn_add_drive") : "Ajouter l'accès au Drive"),
        text: pending ? (_topoT ? t("topo_drive_pending") : "Autorisation du Drive en cours : termine dans le navigateur, puis reviens ici.")
          : (_topoT ? t("topo_drive_missing") : "Inactif : accès au Drive manquant. Il sert seulement à lire le dossier « Clovis-topo », sans rien y modifier.") };
    }
    if (mode === "off" || (ts && ts.reason === "off")) return { visible: true, text: (auto ? "" : (_topoT ? t("topo_drive_ok_prefix") : "Accès au Drive accordé. ")) + (_topoT ? t("topo_off_below") : "Le topo est coupé par le réglage ci-dessous."), button: "", fileButton: false };
    if (!ts || typeof ts.enabled !== "boolean") return { visible: true, text: (_topoT ? t("topo_drive_ok") : "Accès au Drive accordé."), button: "", fileButton: false };
    const fileButton = !!auto && gs.services.drivefile !== true;
    if (!ts.enabled && !auto) return { visible: true, text: (_topoT ? t("topo_inactive") : "Inactif pour l'instant."), button: "", fileButton: false };
    const parts = [ts.enabled ? (_topoT ? t("topo_active") : "Actif.") : (_topoT ? t("topo_inactive") : "Inactif pour l'instant.")];
    if (auto) {
      const line = topoAutoText(auto);
      if (line) parts.push(line);
      if (fileButton && gs.extra_pending === "drivefile") parts.push((_topoT ? t("topo_drive_pending") : "Autorisation du Drive en cours : termine dans le navigateur, puis reviens ici."));
    }
    const today = ts.today && typeof ts.today === "object" ? ts.today : null;
    if (!today) parts.push((_topoT ? t("topo_none_today") : "Aucun topo reçu aujourd'hui."));
    else {
      const when = topoDateText(today.date) || (_topoT ? t("topo_today") : "aujourd'hui");
      const status = today.finished === true ? (_topoT ? t("topo_listened") : ", écouté en entier")
        : today.auto_played === true ? (_topoT ? t("topo_played") : ", déjà lancé ce matin")
        : (_topoT ? t("topo_not_played") : ", pas encore lancé");
      parts.push((_topoT ? t("topo_last_prefix") : "Dernier topo reçu : ") + when + status + ".");
    }
    const last = ts.last_fetch && typeof ts.last_fetch === "object" && (!auto || googleDrive(gs)) ? topoResultText(ts.last_fetch.result) : "";
    if (last) parts.push((_topoT ? t("topo_last_fetch") : "Dernière relève : ") + last + ".");
    return { visible: true, text: parts.join(" "), button: "", fileButton: fileButton };
  }
  // topo-pure:end
  const topo = { state: null, ticket: 0, error: "" };
  const TOPO_CONNECT_ERRORS = { non_relie: t("u8_066"), deja: t("u8_067") };
  function renderTopo() {
    const view = topoView(google.status, topo.state, serverSettings ? serverSettings.topo_mode : null);
    $("topo-box").hidden = !view.visible;
    if (!view.visible) return;
    const auto = topoAuto(topo.state);
    const extraError = googleLinked(google.status) && (auto ? !googleDriveFile(google.status) : !googleDrive(google.status))
      ? googleErrorText(google.status.extra_error) : "";
    $("topo-state").textContent = view.text;
    $("topo-drive").hidden = !view.button; $("topo-drive").parentElement.hidden = !view.button;
    if (view.button) $("topo-drive").textContent = view.button;
    $("topo-drivefile").hidden = !view.fileButton; $("topo-drivefile").parentElement.hidden = !view.fileButton;
    const playBtn = $("topo-play-now");
    const redoBtn = $("topo-redo");
    const canPlay = googleLinked(google.status) && (!serverSettings || serverSettings.topo_mode !== "off");
    if (playBtn) { playBtn.hidden = !canPlay; if (playBtn.parentElement) playBtn.parentElement.hidden = !canPlay; }
    if (redoBtn) redoBtn.hidden = !(canPlay && !!(topo.state && topo.state.today));
    showError($("topo-error"), topo.error || extraError);
  }
  async function topoLoad() {
    const ticket = ++topo.ticket;
    let data = null;
    try { data = await api("/api/topo/state"); } catch (error) { data = null; }
    if (ticket !== topo.ticket) return;
    topo.state = data && typeof data.enabled === "boolean" ? data : null;
    renderTopo();
  }
  // 1.51 / 19.5 : consentement supplémentaire, même ouverture que « Se connecter avec Google ». `service` = "drive" | "drivefile".
  async function topoConnectExtra(buttonId, service, path) {
    const button = $(buttonId);
    topo.error = ""; google.error = ""; google.notice = "";
    button.disabled = true;
    let data = null;
    try { data = await api(path, {}); }
    catch (error) { data = { error: error.message === "unpaired" ? "unpaired" : "reseau" }; }
    button.disabled = false;
    if (!data || data.error) {
      const code = data && typeof data.error === "string" ? data.error : "";
      topo.error = code === "unpaired" ? unpaired() : own148(TOPO_CONNECT_ERRORS, code) ? TOPO_CONNECT_ERRORS[code]
        : t("u8_068");
      googleLoad();
      return;
    }
    if (!googleAuthUrlOk(data.auth_url)) { topo.error = t("u8_069"); renderTopo(); return; }
    google.status = Object.assign({}, google.status, { extra_pending: service, extra_error: "" });
    renderGoogle();
    googleWatchStart();
    clearTimeout(google.timer); google.timer = setTimeout(googleLoad, 3000);
    location.href = data.auth_url;   // l'app l'ouvre dans le navigateur du téléphone
  }
  $("topo-drive").onclick = () => topoConnectExtra("topo-drive", "drive", "/api/google/drive/connect");
  $("topo-drivefile").onclick = () => topoConnectExtra("topo-drivefile", "drivefile", "/api/google/drivefile/connect");
  async function launchTopoPlayNow(btn, force) {
    topo.error = "";
    btn.disabled = true;
    try {
      if (serverSettings && serverSettings.topo_auto !== "on") {
        await api("/api/config", { topo_auto: "on" });
        serverSettings.topo_auto = "on";
      }
      const data = await api("/api/topo/play_now", force ? { force: true } : {});
      if (data && data.ok) {
        if (typeof topoBriefOpen === "function") { closeSheet(); topoBriefOpen(data.state === "preparing"); }   // 2.10 : on arrive directement sur le topo en cartes
        $("topo-state").textContent = data.state === "playing"
          ? (_topoT ? t("topo_btn_playing") : "Lecture du topo lancée.")
          : (_topoT ? t("topo_btn_preparing") : "Préparation du topo en cours…");
        setTimeout(topoLoad, 4000);
      } else {
        topo.error = (typeof tbErrorText === "function" && data && data.error)
          ? tbErrorText(data.error)
          : (_topoT ? t("topo_auto_other") : "Le topo de Clovis n'a pas pu être lancé.");
        renderTopo();
      }
    } catch (e) {
      topo.error = e && e.message === "unpaired" ? unpaired() : (_topoT ? t("topo_auto_other") : "Le topo de Clovis n'a pas pu être lancé.");
      renderTopo();
    }
    btn.disabled = false;
  }
  if ($("topo-play-now")) $("topo-play-now").onclick = () => launchTopoPlayNow($("topo-play-now"), false);
  if ($("topo-redo")) $("topo-redo").onclick = () => launchTopoPlayNow($("topo-redo"), true);

  // --- L6 : compte Google (l'identifiant et le secret ne vivent que dans leurs champs, le temps de les envoyer)
  const google = { status: null, timer: 0, ticket: 0, error: "", notice: "", own: false, until: 0 };
  const GOOGLE_WATCH_MS = 120000;   // 1.50 : après le clic, relecture toutes les 3 s pendant 2 minutes (le retour passe par l'app)
  function googleViewVisible() {
    const view = document.querySelector('#sheet .view[data-view="connexions"]');
    return $("sheet").classList.contains("open") && !!view && !view.hidden;
  }
  function googleStopPolling() { clearTimeout(google.timer); google.timer = 0; }
  function googleOpened() {
    googleStopPolling(); google.error = ""; google.notice = ""; google.own = false; google.until = 0;
    googleLoad();
    if (typeof homeCastLoad === "function") homeCastLoad();
  }
  function googleWatchStart() { google.until = Date.now() + GOOGLE_WATCH_MS; }
  function googleWatching() { return google.until > Date.now(); }
  function renderGoogle() {
    const st = google.status;
    $("google-box").hidden = !st;
    if (!st) return;
    const connected = st.connected === true, pending = st.pending === true && (!connected || st.relink === true);
    const view = googleView(st, google.own);
    $("google-easy").hidden = !view.easy; $("google-own").hidden = !view.ownLink;
    $("google-form").hidden = !view.form;
    $("google-disconnect").hidden = !connected; $("google-disconnect").parentElement.hidden = !connected;
    $("google-connect").textContent = pending ? t("u8_070") : t("u8_071");
    $("google-builtin").textContent = pending ? t("u8_072") : t("u8_073");
    let line;
    if (connected) {
      const apps = googleScopesText(st.scopes);
      const dateLoc = typeof lang === "string" && lang !== "fr" ? lang : "fr-BE";
      const since = Number.isInteger(st.since) && st.since > 0 ? t("u8_074") + new Date(st.since * 1000).toLocaleDateString(dateLoc) : "";
      line = t("u8_075") + since + (apps ? " : " + apps + "." : ".");
    } else line = pending ? t("u8_076") : t("u8_077");
    $("google-state").textContent = line + (google.notice ? " " + google.notice : "");
    const relink = connected && (st.error === "revoked" || st.error === "bad_client");   // jeton refusé : compte « relié » mais muet
    showError($("google-error"), google.error || ((!connected && !pending) || relink ? googleErrorText(st.error) : ""));
    if (!connected) { $("google-log-box").hidden = true; $("google-profile").hidden = true; $("google-extras").hidden = true; }
    else renderGoogleExtras(st);
    if (typeof renderTopo === "function") renderTopo();   // 1.51 : le bloc du topo suit le compte
  }
  function googleModuleSpecs() {
    return [
      { id: "agenda", label: t("google_conn_agenda"), hint: t("google_conn_agenda_hint"), check: (sv) => sv.calendar === true && sv.calendar_list === true, any: (sv) => sv.calendar === true || sv.calendar_list === true },
      { id: "tasks", label: t("google_conn_tasks"), hint: t("google_conn_tasks_hint"), check: (sv) => sv.tasks === true },
      { id: "contacts", label: t("google_conn_contacts"), hint: t("google_conn_contacts_hint"), check: (sv) => sv.contacts === true },
      { id: "drivefile", label: t("google_conn_drivefile"), hint: t("google_conn_drivefile_hint"), check: (sv) => sv.drivefile === true || sv.drive === true },
      { id: "youtube", label: t("google_conn_youtube"), hint: t("google_conn_youtube_hint"), check: (sv) => sv.youtube === true },
      { id: "gmail", label: t("google_conn_gmail"), hint: t("google_conn_gmail_hint"), check: (sv) => sv.gmail === true },
    ];
  }
  function renderGoogleExtras(st) {
    const box = $("google-extras"), list = $("google-extras-list");
    if (!box || !list || typeof list.replaceChildren !== "function") return;
    if (!st || st.connected !== true) { box.hidden = true; return; }
    const sv = st && st.services && typeof st.services === "object" ? st.services : {};
    box.hidden = false;
    const rows = googleModuleSpecs().map((spec) => {
      const on = spec.check(sv);
      const hasAny = spec.any ? spec.any(sv) : on;
      const pending = st.extra_pending === spec.id;
      const row = el("div", "perm");
      const top = el("div", "perm-top");
      top.append(
        el("span", "perm-name", spec.label),
        el("span", "perm-state", pending ? t("google_conn_pending") : (on ? t("google_conn_on") : t("google_conn_off"))),
      );
      row.appendChild(top);
      row.appendChild(el("div", "hint", spec.hint));
      const actions = el("div", "row");
      if (!on) {
        const addBtn = el("button", "btn yes", t(pending ? "topo_btn_retry" : "set_google_connect"));
        addBtn.type = "button";
        addBtn.onclick = () => googleConnectExtraService(addBtn, spec.id);
        actions.appendChild(addBtn);
      }
      if (hasAny) {
        const rmBtn = el("button", "btn", t("google_conn_remove"));
        rmBtn.type = "button";
        rmBtn.onclick = () => googleDisconnectExtraService(rmBtn, spec.id);
        actions.appendChild(rmBtn);
      }
      row.appendChild(actions);
      return row;
    });
    list.replaceChildren(...rows);
  }
  async function googleDisconnectExtraService(button, service) {
    google.error = ""; google.notice = "";
    button.disabled = true;
    let data = null;
    try { data = await api("/api/google/extra/disconnect", { service }); }
    catch (error) { data = { error: error.message === "unpaired" ? "unpaired" : "reseau" }; }
    button.disabled = false;
    if (!data || data.ok !== true) {
      const code = data && typeof data.error === "string" ? data.error : "";
      google.error = code === "unpaired" ? unpaired() : t("u8_088");
      renderGoogle();
      return;
    }
    googleLoad();
  }
  async function googleConnectExtraService(button, service) {
    google.error = ""; google.notice = "";
    button.disabled = true;
    let data = null;
    try { data = await api("/api/google/extra/connect", { service }); }
    catch (error) { data = { error: error.message === "unpaired" ? "unpaired" : "reseau" }; }
    button.disabled = false;
    if (!data || data.error) {
      const code = data && typeof data.error === "string" ? data.error : "";
      google.error = code === "unpaired" ? unpaired() : t("u8_068");
      googleLoad();
      return;
    }
    if (!googleAuthUrlOk(data.auth_url)) { google.error = t("u8_069"); renderGoogle(); return; }
    google.status = Object.assign({}, google.status, { extra_pending: service, extra_error: "" });
    renderGoogle();
    googleWatchStart();
    clearTimeout(google.timer); google.timer = setTimeout(googleLoad, 3000);
    location.href = data.auth_url;
  }
  async function googleFetchProfile() {
    const node = $("google-profile");
    if (!node || !google.status || !google.status.connected || !(google.status.services && google.status.services.profile)) {
      if (node) node.hidden = true;
      return;
    }
    let data = null;
    try { data = await api("/api/google/profile"); } catch (error) { data = null; }
    const p = data && data.profile && typeof data.profile === "object" ? data.profile : null;
    const text = p ? [p.name, p.email ? "(" + p.email + ")" : ""].filter(Boolean).join(" ") : "";
    node.textContent = text;
    node.hidden = !text;
  }
  async function googleLoad() {
    clearTimeout(google.timer);
    const ticket = ++google.ticket;
    let data = null;
    try { data = await api("/api/google/status"); } catch (error) { data = null; }
    if (ticket !== google.ticket) return;
    if (!data || typeof data.connected !== "boolean") { google.status = null; renderGoogle(); return; }   // ancien serveur : bloc masqué
    google.status = data; renderGoogle();
    const driveDone = googleDrive(data);
    if (data.connected) { if (!data.extra_pending) google.until = 0; googleLoadLog(); googleFetchProfile(); if (typeof topoLoad === "function") topoLoad(); }
    else if (data.pending !== true && data.error) google.until = 0;   // refus lu : la raison s'affiche, plus de relecture
    if ((!data.connected || data.relink === true) && (data.pending === true || googleWatching()) && googleViewVisible()) google.timer = setTimeout(googleLoad, 3000);
    else if (data.connected && (Boolean(data.extra_pending) || (!driveDone && googleWatching())) && googleViewVisible()) {
      google.timer = setTimeout(googleLoad, 3000);   // 1.51 / 2.0 : consentement supplémentaire (Drive, YouTube...) en cours
    }
  }
  function buildGoogleLogRow(entry, failure) {
    const box = el("div", "perm"), top = el("div", "perm-top");
    const dateLoc = typeof lang === "string" && lang !== "fr" ? lang : "fr-BE";
    const when = Number.isInteger(entry.at) && entry.at > 0
      ? new Date(entry.at * 1000).toLocaleString(dateLoc, { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" }) : "";
    top.append(el("span", "perm-name", googleLogLabel(entry.action)), el("span", "perm-state", when));
    box.appendChild(top);
    if (entry.undone === true) { box.appendChild(el("div", "hint", t("u8_078"))); return box; }
    const button = el("button", "btn", t("u8_079")); button.type = "button";
    button.onclick = async () => {
      button.disabled = true; showError(failure, "");
      let answer = null;
      try { answer = await api("/api/google/mail/undo", { id: entry.id }); } catch (error) { answer = null; }
      if (answer && answer.ok === true) { googleLoadLog(); return; }
      showError(failure, answer && answer.error === "google" ? t("u8_080")
        : t("u8_081"));
      googleLoadLog();
    };
    box.appendChild(button);
    return box;
  }
  async function googleLoadLog() {
    let data = null;
    try { data = await api("/api/google/mail/log?limit=50"); } catch (error) { data = null; }
    const box = $("google-log-box");
    if (!data || data.connected !== true || !Array.isArray(data.entries)) { box.hidden = true; return; }
    box.hidden = false;
    const failure = el("div", "hint field-error"); failure.hidden = true;
    const rows = data.entries.filter((entry) => entry && googleLogIdOk(entry.id)).map((entry) => buildGoogleLogRow(entry, failure));
    $("google-log").replaceChildren(...(rows.length ? rows : [el("div", "hint", t("u8_082"))]), failure);
  }
  $("google-connect").onclick = async () => {
    const id = $("google-client-id").value.trim(), secret = $("google-client-secret").value;
    google.error = ""; google.notice = "";
    if (!googleIdOk(id)) { google.error = t("u8_083"); renderGoogle(); return; }
    if (!googleSecretOk(secret)) { google.error = t("u8_084"); renderGoogle(); return; }
    $("google-client-secret").value = "";   // vidé avant l'envoi : jamais gardé ni relu
    const button = $("google-connect");
    button.disabled = true;
    let data = null;
    try { data = await api("/api/google/connect", { client_id: id, client_secret: secret }); }
    catch (error) { data = { error: error.message === "unpaired" ? "unpaired" : "reseau" }; }
    button.disabled = false;
    if (!data || data.error) {
      const code = data && typeof data.error === "string" ? data.error : "";
      google.error = code === "unpaired" ? unpaired() : code === "deja" ? t("u8_085")
        : code === "client_id invalide" ? t("u8_086") : t("u8_087");
      if (code === "deja") googleLoad(); else renderGoogle();
      return;
    }
    if (!googleAuthUrlOk(data.auth_url)) { google.error = t("u8_069"); renderGoogle(); return; }
    google.status = Object.assign({}, google.status, { connected: false, pending: true, error: "" });
    renderGoogle();
    googleWatchStart();
    clearTimeout(google.timer); google.timer = setTimeout(googleLoad, 3000);
    location.href = data.auth_url;   // l'app l'ouvre dans le navigateur du téléphone
  };
  $("google-disconnect").onclick = async () => {
    const button = $("google-disconnect");
    button.disabled = true; google.error = ""; google.notice = "";
    let data = null;
    try { data = await api("/api/google/disconnect", {}); } catch (error) { data = null; }
    button.disabled = false;
    if (!data || data.ok !== true) { google.error = t("u8_088"); renderGoogle(); return; }
    google.notice = data.revoked === true ? t("u8_089")
      : t("u8_090");
    googleLoad();
  };
  const googleReturned = () => { if (googleWatching() && googleViewVisible()) googleLoad(); };   // retour au premier plan
  document.addEventListener("visibilitychange", () => { if (!document.hidden) googleReturned(); });
  window.addEventListener("focus", googleReturned);
  $("google-own").onclick = () => { google.own = true; renderGoogle(); $("google-client-id").focus(); };
  $("google-builtin").onclick = async () => {   // 1.49 : rien à coller, le serveur prend le client intégré
    const button = $("google-builtin");
    google.error = ""; google.notice = "";
    button.disabled = true;
    let data = null;
    try { data = await api("/api/google/connect", {}); }
    catch (error) { data = { error: error.message === "unpaired" ? "unpaired" : "reseau" }; }
    button.disabled = false;
    if (!data || data.error) {
      const code = data && typeof data.error === "string" ? data.error : "";
      google.error = code === "unpaired" ? unpaired() : code === "deja" ? t("u8_085")
        : t("u8_087");
      googleLoad();
      return;
    }
    if (!googleAuthUrlOk(data.auth_url)) { google.error = t("u8_069"); renderGoogle(); return; }
    google.status = Object.assign({}, google.status, { connected: false, pending: true, error: "" });
    renderGoogle();
    googleWatchStart();
    clearTimeout(google.timer); google.timer = setTimeout(googleLoad, 3000);
    location.href = data.auth_url;   // l'app l'ouvre dans le navigateur du téléphone
  };

