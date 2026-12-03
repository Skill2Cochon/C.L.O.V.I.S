  // --- 1.51 : topo du matin (état seulement, jamais un contenu)
  // topo-pure:begin
  const TOPO_RESULTS = { absent: "rien dans le dossier pour l'instant", nouveau: "nouveau topo reçu", deja: "déjà reçu",
    refuse: "fichier refusé (vérification échouée)", drive_scope: "accès au Drive manquant", non_relie: "compte non relié" };
  function topoResultText(result) {
    if (typeof result !== "string") return "";
    if (Object.prototype.hasOwnProperty.call(TOPO_RESULTS, result)) return TOPO_RESULTS[result];
    return /^erreur [a-z0-9_]{1,40}$/.test(result) ? "Google n'a pas répondu (" + result.slice(7) + ")" : "";
  }
  function topoDateText(date) {
    const match = typeof date === "string" ? /^[0-9]{4}-([0-9]{2})-([0-9]{2})$/.exec(date) : null;
    return match ? match[2] + "/" + match[1] : "";
  }
  // Ce que la page dit du topo : jamais un contenu, seulement l'état. gs = /api/google/status, ts = /api/topo/state ou null,
  // mode = réglage `topo_mode` lu côté serveur ("on" | "off" | null).
  // UNE définition de « compte relié » et de « Drive accordé » (1.67) : le topo et « Ce que je sais faire » s'en servent.
  const googleLinked = (gs) => !!gs && typeof gs === "object" && gs.connected === true;
  const googleDrive = (gs) => googleLinked(gs) && !!gs.services && gs.services.drive === true;
  const googleDriveFile = (gs) => googleLinked(gs) && !!gs.services && gs.services.drivefile === true;
  // 19.5 : topo fabriqué par Clovis. ts.auto (facultatif) = {on, etat: attente|ecriture|audio|pret|echec, code, drive: en_attente|fait|echec|sans_droit}.
  const topoAuto = (ts) => (ts && typeof ts === "object" && ts.auto && typeof ts.auto === "object" && ts.auto.on === true ? ts.auto : null);
  const TOPO_AUTO_CODES = {
    pas_de_cle: "Le topo de Clovis a besoin d'une clé Gemini : ajoute-la dans les réglages du modèle.",
    cle_refusee: "Google a refusé la clé Gemini du topo de Clovis : vérifie-la dans les réglages du modèle.",
    quota: "Le quota de ta clé Gemini est atteint : le topo de Clovis réessaiera plus tard.",
    plafond: "Le plafond de coût du topo de Clovis est atteint pour aujourd'hui ou pour ce mois.",
    pas_de_modele: "Le topo de Clovis a besoin d'un modèle : ajoute sa clé dans les réglages du modèle." };
  const TOPO_AUTO_OTHER = "Le topo de Clovis n'a pas pu être fabriqué aujourd'hui.";
  const TOPO_AUTO_STATES = { attente: "Topo de Clovis : pas encore fait ce matin.", ecriture: "Topo de Clovis : en préparation.",
    audio: "Topo de Clovis : en préparation.", pret: "Topo de Clovis : prêt." };
  const TOPO_AUTO_DRIVE = { fait: "Rangé dans ton Drive, dossier Clovis puis Topos.",
    echec: "Le rangement dans ton Drive n'a pas abouti : l'audio reste sur ton téléphone.",
    sans_droit: "Pas rangé dans ton Drive : ajoute l'accès avec le bouton ci-dessous.", en_attente: "Rangement dans ton Drive en attente." };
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
    if (!googleLinked(gs)) return { visible: true, text: "Le topo du matin est inactif : relie d'abord ton compte Google.", button: "", fileButton: false };
    const auto = topoAuto(ts);
    if (!auto && !googleDrive(gs)) {
      const pending = gs.extra_pending === "drive";
      return { visible: true, fileButton: false, button: pending ? "Recommencer l'autorisation" : "Ajouter l'accès au Drive",
        text: pending ? "Autorisation du Drive en cours : termine dans le navigateur, puis reviens ici."
          : "Inactif : accès au Drive manquant. Il sert seulement à lire le dossier « Clovis-topo », sans rien y modifier." };
    }
    if (mode === "off" || (ts && ts.reason === "off")) return { visible: true, text: (auto ? "" : "Accès au Drive accordé. ") + "Le topo est coupé par le réglage ci-dessous.", button: "", fileButton: false };
    if (!ts || typeof ts.enabled !== "boolean") return { visible: true, text: "Accès au Drive accordé.", button: "", fileButton: false };
    const fileButton = !!auto && gs.services.drivefile !== true;
    if (!ts.enabled && !auto) return { visible: true, text: "Inactif pour l'instant.", button: "", fileButton: false };
    const parts = [ts.enabled ? "Actif." : "Inactif pour l'instant."];
    if (auto) {
      const line = topoAutoText(auto);
      if (line) parts.push(line);
      if (fileButton && gs.extra_pending === "drivefile") parts.push("Autorisation du Drive en cours : termine dans le navigateur, puis reviens ici.");
    }
    const today = ts.today && typeof ts.today === "object" ? ts.today : null;
    if (!today) parts.push("Aucun topo reçu aujourd'hui.");
    else {
      const when = topoDateText(today.date);
      parts.push("Dernier topo reçu : " + (when || "aujourd'hui") + (today.finished === true ? ", écouté en entier"
        : today.auto_played === true ? ", déjà lancé ce matin" : ", pas encore lancé") + ".");
    }
    const last = ts.last_fetch && typeof ts.last_fetch === "object" && (!auto || googleDrive(gs)) ? topoResultText(ts.last_fetch.result) : "";
    if (last) parts.push("Dernière relève : " + last + ".");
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

  // --- L6 : compte Google (l'identifiant et le secret ne vivent que dans leurs champs, le temps de les envoyer)
  const google = { status: null, timer: 0, ticket: 0, error: "", notice: "", own: false, until: 0 };
  const GOOGLE_WATCH_MS = 120000;   // 1.50 : après le clic, relecture toutes les 3 s pendant 2 minutes (le retour passe par l'app)
  function googleViewVisible() {
    const view = document.querySelector('#sheet .view[data-view="connexions"]');
    return $("sheet").classList.contains("open") && !!view && !view.hidden;
  }
  function googleStopPolling() { clearTimeout(google.timer); google.timer = 0; }
  function googleOpened() { googleStopPolling(); google.error = ""; google.notice = ""; google.own = false; google.until = 0; googleLoad(); }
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
      const since = Number.isInteger(st.since) && st.since > 0 ? t("u8_074") + new Date(st.since * 1000).toLocaleDateString("fr-BE") : "";
      line = t("u8_075") + since + (apps ? " : " + apps + "." : ".");
    } else line = pending ? t("u8_076") : t("u8_077");
    $("google-state").textContent = line + (google.notice ? " " + google.notice : "");
    const relink = connected && (st.error === "revoked" || st.error === "bad_client");   // jeton refusé : compte « relié » mais muet
    showError($("google-error"), google.error || ((!connected && !pending) || relink ? googleErrorText(st.error) : ""));
    if (!connected) { $("google-log-box").hidden = true; $("google-profile").hidden = true; $("google-extras").hidden = true; }
    else renderGoogleExtras(st);
    if (typeof renderTopo === "function") renderTopo();   // 1.51 : le bloc du topo suit le compte
  }
  const GOOGLE_EXTRA_SPECS = [
    ["profile", t("google_extra_profile")],
    ["contacts", t("google_extra_contacts")],
    ["drivefile", t("google_extra_drivefile")],
    ["youtube", t("google_extra_youtube")],
    ["calendar_list", t("google_extra_calendar_list")],
  ];
  function renderGoogleExtras(st) {
    const box = $("google-extras"), list = $("google-extras-list");
    if (!box || !list) return;
    const sv = st && st.services && typeof st.services === "object" ? st.services : {};
    if (!st || st.connected !== true || st.builtin !== true || st.redirect !== "scheme") { box.hidden = true; return; }
    const missing = GOOGLE_EXTRA_SPECS.filter(([id]) => sv[id] !== true);
    box.hidden = missing.length === 0;
    if (box.hidden) return;
    list.replaceChildren(...missing.map(([id, label]) => {
      const btn = el("button", "btn", label); btn.type = "button";
      btn.onclick = () => googleConnectExtraService(btn, id);
      return btn;
    }));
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
    else if (data.connected && (!driveDone || data.extra_pending === "drivefile") && (data.extra_pending === "drive" || data.extra_pending === "drivefile" || googleWatching()) && googleViewVisible()) {
      google.timer = setTimeout(googleLoad, 3000);   // 1.51 : consentement du Drive en cours, le retour passe par l'app
    }
  }
  function buildGoogleLogRow(entry, failure) {
    const box = el("div", "perm"), top = el("div", "perm-top");
    const when = Number.isInteger(entry.at) && entry.at > 0
      ? new Date(entry.at * 1000).toLocaleString("fr-BE", { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" }) : "";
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

