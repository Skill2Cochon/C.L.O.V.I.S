  // --- 1.48 : niveaux de notification (L1), registre (L2), compte Google (L6), vérification du locuteur (L8),
  // ligne d'économie d'énergie (L7), carte « En attente » (L9), annulation des actions d'office (L5).
  // Contrat : notes internes. Une méthode du pont ou une route absente (app 1.47, ancien serveur) masque la fonction.
  // Rien de privé ici : ni titre, ni texte, ni nom, ni objet de mail ; seulement des libellés d'appli, des états et des nombres.
  // v148-pure:begin
  const NOTIF_LEVELS = [["ignore", "Ignorer"], ["silent", "Sans parler"], ["inform", "Annoncer"], ["important", "Important"]];
  const NOTIF_PKG_RE = /^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$/;
  const NOTIF_MAX = 500;
  const own148 = (table, key) => typeof key === "string" && Object.prototype.hasOwnProperty.call(table, key);
  function notifLevelOf(levels, pkg) {
    const value = levels && own148(levels, pkg) ? levels[pkg] : "ignore";
    return NOTIF_LEVELS.some((pair) => pair[0] === value) ? value : "ignore";
  }
  // La réponse de /api/packages, nettoyée : paquet au bon motif, libellé en texte, système en booléen.
  function notifCleanApps(raw) {
    if (!Array.isArray(raw)) return null;
    const out = [];
    for (const item of raw) {
      if (!item || typeof item.package !== "string" || item.package.length > 200 || !NOTIF_PKG_RE.test(item.package)) continue;
      const label = typeof item.label === "string" && item.label.trim() ? item.label.trim().slice(0, 120) : item.package;
      out.push({ package: item.package, label, system: item.system === true });
    }
    return out;
  }
  // 1.69 : « Applications que Clovis gère ». Recherche vide : les applis cochées (niveau autre qu'« ignore ») plus les
  // applis vues (`seen` : paquets qui ont posté une notification, donnés par l'app ; absent = aucune). Recherche non
  // vide : toutes les applis. Paquets du dict ou vus, absents de la liste : ligne au libellé du paquet. Une appli système
  // cochée reste visible même sans « Afficher les applis système » (sinon on ne pourrait plus la décocher).
  function notifRows(apps, levels, query, showSystem, seen) {
    const known = new Set(apps.map((app) => app.package));
    const all = apps.map((app) => ({ package: app.package, label: app.label, system: app.system, known: true }));
    const seenSet = new Set(Array.isArray(seen) ? seen.filter((pkg) => typeof pkg === "string" && pkg.length <= 200 && NOTIF_PKG_RE.test(pkg)) : []);
    for (const pkg of new Set([...Object.keys(levels || {}), ...seenSet])) {
      if (!known.has(pkg) && NOTIF_PKG_RE.test(pkg) && pkg.length <= 200) all.push({ package: pkg, label: pkg, system: false, known: false });
    }
    const needle = String(query || "").trim().toLowerCase();
    return all
      .filter((row) => (showSystem || !row.system || notifLevelOf(levels, row.package) !== "ignore")
        && (needle ? row.label.toLowerCase().includes(needle) || row.package.toLowerCase().includes(needle)
          : notifLevelOf(levels, row.package) !== "ignore" || seenSet.has(row.package)))
      .map((row) => Object.assign({}, row, { level: notifLevelOf(levels, row.package) }))
      .sort((a, b) => a.label.localeCompare(b.label, "fr", { sensitivity: "base" }) || a.package.localeCompare(b.package));
  }
  const NOTIF_CHOICES = NOTIF_LEVELS.filter((pair) => pair[0] !== "ignore");   // le choix d'une appli cochée
  const notifChecked = (levels, pkg) => notifLevelOf(levels, pkg) !== "ignore";
  const notifToggleLevel = (checked) => (checked ? "inform" : "ignore");        // cocher = Annoncer, décocher = Ignorer
  // Le dict COMPLET à envoyer après un changement (jamais modifié en place) ; « Ignorer » = absent du dict.
  function notifNextLevels(levels, pkg, level, max) {
    if (typeof pkg !== "string" || pkg.length > 200 || !NOTIF_PKG_RE.test(pkg)) return { error: "Nom d'appli invalide." };
    if (!NOTIF_LEVELS.some((pair) => pair[0] === level)) return { error: "Niveau inconnu." };
    const next = Object.assign({}, levels);
    if (level === "ignore") delete next[pkg]; else next[pkg] = level;
    const limit = Number.isInteger(max) && max > 0 ? max : NOTIF_MAX;
    if (Object.keys(next).length > limit) return { error: "Tu suis déjà " + limit + " applis : mets-en une sur Ignorer d'abord." };
    return { levels: next };
  }
  function notifsSummary(levels) {
    const _nt = typeof t === "function";
    const count = Object.keys(levels || {}).filter((pkg) => notifLevelOf(levels, pkg) !== "ignore").length;
    return count === 0
      ? (_nt ? t("notifs_none") : "Aucune appli suivie")
      : count + (count > 1 ? (_nt ? t("notifs_many") : " applis suivies") : (_nt ? t("notifs_one") : " appli suivie"));
  }
  const LEDGER_STATES = [["nouvelle", "Nouvelle", "Nouvelles"], ["dite", "Dite", "Dites"], ["accusee", "Accusée", "Accusées"],
    ["rangee", "Rangée", "Rangées"], ["expiree", "Sans accusé", "Sans accusé"]];
  const LEDGER_REASONS = { niveau_ignore: "niveau Ignorer", niveau_silent: "niveau Sans parler", groupe: "notification de groupe",
    code_2fa: "code ou sécurité", doublon: "déjà vue", bloquee: "appli protégée", sensible: "message sensible",
    hors_carnet: "expéditeur hors carnet", titre_generique: "titre trop vague", retiree: "retirée de l'écran",
    economie: "économie d'énergie d'Android" };
  function ledgerAge(at, nowMs) {
    if (!Number.isFinite(at) || at <= 0 || !Number.isFinite(nowMs)) return "";
    const s = Math.max(0, Math.floor(nowMs / 1000 - at));
    if (s < 60) return "à l'instant";
    if (s < 3600) return "il y a " + Math.floor(s / 60) + " min";
    if (s < 86400) return "il y a " + Math.floor(s / 3600) + " h";
    return "il y a " + Math.floor(s / 86400) + " j";
  }
  function ledgerCountsText(counts) {
    const parts = [];
    for (const [id, one, many] of LEDGER_STATES) {
      const n = counts && Number.isInteger(counts[id]) ? counts[id] : 0;
      if (n > 0) parts.push((n > 1 ? many : one) + " : " + n);
    }
    return parts.length ? parts.join(" · ") : "Rien de reçu depuis 7 jours.";
  }
  function ledgerExpiredText(counts) {
    const n = counts && Number.isInteger(counts.expiree) ? counts.expiree : 0;
    if (n <= 0) return "";
    return n + (n > 1 ? " notifications importantes n'ont pas eu d'accusé" : " notification importante n'a pas eu d'accusé")
      + ". Après une annonce, dis « merci » ou « bien reçu » pour que Clovis arrête de la répéter.";
  }
  // Une ligne du registre : titre = libellé de l'appli, jamais un texte reçu. Entrée invalide : null.
  function ledgerEntryParts(entry, nowMs) {
    if (!entry || typeof entry !== "object") return null;
    const state = LEDGER_STATES.find((item) => item[0] === entry.state);
    const level = NOTIF_LEVELS.find((item) => item[0] === entry.level);
    if (!state) return null;
    const label = typeof entry.label === "string" && entry.label ? entry.label.slice(0, 120)
      : typeof entry.package === "string" ? entry.package.slice(0, 120) : "Appli";
    const bits = [];
    if (level) bits.push(level[1]);
    const age = ledgerAge(Number(entry.at), nowMs);
    if (age) bits.push(age);
    if (Number.isInteger(entry.reminders) && entry.reminders > 0) bits.push(entry.reminders + (entry.reminders > 1 ? " rappels" : " rappel"));
    if (own148(LEDGER_REASONS, entry.reason)) bits.push(LEDGER_REASONS[entry.reason]);
    return { title: label, state: state[1], detail: bits.join(" · ") };
  }
  const GOOGLE_ID_RE = /^[0-9]{6,20}-[a-z0-9]{8,64}\.apps\.googleusercontent\.com$/;
  const _gT = typeof t === "function";
  const GOOGLE_ERRORS = {
    not_connected: (_gT ? t("gerr_not_connected") : "Aucun compte relié."),
    bad_client: (_gT ? t("gerr_bad_client") : "Google a refusé cet identifiant ou ce secret."),
    denied: (_gT ? t("gerr_denied") : "Tu as refusé l'accès chez Google."),
    state: (_gT ? t("gerr_state") : "La connexion n'a pas abouti (vérification échouée). Recommence."),
    exchange: (_gT ? t("gerr_exchange") : "Google n'a pas accepté le code. Vérifie le secret, puis recommence."),
    revoked: (_gT ? t("gerr_revoked") : "L'accès a été retiré chez Google. Reconnecte-toi."),
    network: (_gT ? t("gerr_network") : "Pas de réseau pour joindre Google."),
    expired: (_gT ? t("gerr_expired") : "La connexion a expiré. Recommence."),
    no_pending: (_gT ? t("gerr_no_pending") : "Aucune connexion en cours. Recommence."),
    api_coupee: (_gT ? t("gerr_api_off") : "Une API Google n'est pas activée dans le projet de l'appli : active-la dans la console Google Cloud."),
    portee: (_gT ? t("gerr_scope") : "Google n'a pas accordé cet accès : ajoute-le ici, dans Connexions."),
    quota: (_gT ? t("gerr_quota") : "Google limite les demandes pour l'instant. Réessaie plus tard."),
  };
  function googleErrorText(code) {
    if (typeof code !== "string" || !code) return "";
    if (own148(GOOGLE_ERRORS, code)) return GOOGLE_ERRORS[code];
    return /^http_[0-9]{3}$/.test(code) ? (_gT ? t("gerr_http", { code: code.slice(5) }) : "Google a répondu par une erreur (" + code.slice(5) + ").") : (_gT ? t("gerr_generic") : "La connexion à Google a échoué.");
  }
  function googleIdOk(id) { return typeof id === "string" && GOOGLE_ID_RE.test(id); }
  function googleSecretOk(secret) { return typeof secret === "string" && secret.length <= 100; }
  function googleAuthUrlOk(url) { return typeof url === "string" && url.length <= 4000 && /^https:\/\/accounts\.google\.com\//.test(url); }
  // 1.49 : client intégré (`builtin` vrai) = un bouton, la saisie sous « Utiliser mon propre accès » ; sinon la vue 1.48
  function googleView(st, own) {
    const connected = !!st && st.connected === true && st.relink !== true, builtin = !!st && st.builtin === true && !connected;
    return { easy: builtin, form: !connected && (!builtin || own === true), ownLink: builtin && own !== true };
  }
  function googleScopesText(scopes) {
    const list = Array.isArray(scopes) ? scopes.map(String) : [];
    const names = [];
    if (list.some((s) => /gmail/.test(s))) names.push("Gmail");
    if (list.some((s) => /calendar/.test(s))) names.push((_gT ? t("gscope_calendar") : "Agenda"));
    if (list.some((s) => /tasks/.test(s))) names.push((_gT ? t("gscope_tasks") : "Tâches"));
    if (list.some((s) => /contacts/.test(s))) names.push((_gT ? t("google_conn_contacts") : "Contacts"));
    if (list.some((s) => /drive\.file/.test(s))) names.push((_gT ? t("google_conn_drivefile") : "Docs & Sheets"));
    else if (list.some((s) => /drive/.test(s))) names.push((_gT ? t("gscope_drive") : "Drive (lecture seule)"));
    if (list.some((s) => /youtube/.test(s))) names.push("YouTube");
    return names.join(", ");
  }
  function googleLogLabel(action) { return action === "pub_archive" ? (_gT ? t("glog_promo") : "Publicité rangée") : (_gT ? t("glog_mail") : "Mail rangé"); }
  function googleLogIdOk(id) { return typeof id === "string" && /^g[0-9]{1,12}$/.test(id); }
  const UNDO_WINDOW_MS = 60000;
  // Temps restant pour annuler une action d'office : la fin donnée par le serveur si elle est plausible, sinon 60 s depuis la première vue.
  function undoRemainingMs(nowMs, seenAtMs, untilMs) {
    if (Number.isFinite(untilMs) && untilMs > 0) return Math.max(0, Math.min(untilMs - nowMs, UNDO_WINDOW_MS));
    return Math.max(0, seenAtMs + UNDO_WINDOW_MS - nowMs);
  }
  function undoAnswerText(answer) {
    if (answer && answer.done === true) return (_gT ? t("undo_done") : "Annulé.");
    const code = answer && typeof answer.error === "string" ? answer.error : "";
    if (code === "deja") return (_gT ? t("undo_already") : "Déjà annulée.");
    if (code === "trop_tard") return (_gT ? t("undo_late") : "Trop tard pour annuler.");
    if (code === "inconnue") return (_gT ? t("undo_unknown") : "Action introuvable.");
    return (_gT ? t("undo_fail") : "Annulation impossible pour l'instant.");
  }
  function speakerStepText(state) {
    if (state === "ok") return "";
    if (state === "court") return (_gT ? t("spk_short") : "Trop court ou trop faible : parle pendant 4 à 5 secondes, sans t'arrêter, le téléphone près de toi.");
    if (state === "long") return (_gT ? t("spk_long") : "Trop long : 8 secondes au plus.");
    if (state === "bruit") return (_gT ? t("spk_noise") : "Trop de bruit : va dans un endroit plus calme.");
    return (_gT ? t("spk_refused") : "Enregistrement refusé. Recommence.");
  }
  function speakerDoneText(reason) {
    if (reason === "court") return (_gT ? t("spk_done_short") : "Les phrases étaient trop courtes ou trop faibles. Recommence en parlant de 3 à 5 secondes par phrase.");
    if (reason === "modele_absent") return (_gT ? t("spk_no_model") : "Le modèle de voix n'est pas dans l'application : la vérification reste coupée.");
    return (_gT ? t("spk_done_fail") : "L'empreinte n'a pas pu être enregistrée. Recommence dans un endroit calme.");
  }
  function speakerStateText(info) {
    if (!info || typeof info !== "object") return "";
    if (info.model === "absent") return (_gT ? t("spk_no_model") : "Le modèle de voix n'est pas dans l'application : la vérification reste coupée.");
    if (info.learned === true) {
      const n = Number.isInteger(info.phrases) ? info.phrases : 0;
      return (_gT ? t("spk_learned") : "Empreinte apprise") + (n > 0 ? " (" + n + " " + (_gT ? t("spk_phrases") : "phrases") + ")." : ".");
    }
    if (info.stale === true) return (_gT ? t("spk_stale") : "La vérification a été corrigée : réapprends ta voix. Tant qu'elle est allumée, tes commandes sont refusées téléphone verrouillé.");
    return (_gT ? t("spk_not_learned") : "Empreinte non apprise : apprends ta voix avant d'allumer la vérification.");
  }
  // v148-pure:end
  // copilote167-pure:begin
  // Sous-titre de Copilote : les applis que Clovis annonce (niveau « Annoncer » ou « Important ») quand le serveur connaît
  // `notif_levels` ; sinon l'ancienne liste `copilot_apps` ; null si aucune des deux.
  function copilotAppCount(settings) {
    const s = settings || {};
    if (s.notif_levels && typeof s.notif_levels === "object") {
      return Object.keys(s.notif_levels).filter((pkg) => ["inform", "important"].includes(notifLevelOf(s.notif_levels, pkg))).length;
    }
    return Array.isArray(s.copilot_apps) ? s.copilot_apps.length : null;
  }
  // copilote167-pure:end

  // --- L1 : niveau par application
  const notifs = { apps: null, unavailable: false, ticket: 0, queue: Promise.resolve() };
  const notifsAvailable = () => serverSchema !== null && serverSchema !== undefined && serverSchema.notif_levels !== undefined
    && serverSettings !== null && serverSettings.notif_levels !== null && typeof serverSettings.notif_levels === "object";
  const notifLevelsNow = () => Object.assign({}, notifsAvailable() ? serverSettings.notif_levels : {});
  function notifMax() { const spec = serverSchema && serverSchema.notif_levels; return spec && Number.isInteger(spec.max) ? spec.max : NOTIF_MAX; }
  function notifSetLevel(pkg, level, revert) {
    const errorNode = $("notif-error");
    notifs.queue = notifs.queue.then(async () => {
      showError(errorNode, "");
      const next = notifNextLevels(notifLevelsNow(), pkg, level, notifMax());
      if (next.error) { showError(errorNode, next.error); revert(); return; }
      try { await writeSetting({ where: "server", key: "notif_levels" }, next.levels); }
      catch (error) { showError(errorNode, error.message); revert(); return; }
      renderSummaries();
    });
  }
  // Une ligne = une case (cochée si Clovis gère l'appli) + le choix des 3 autres niveaux, visible seulement si cochée.
  function buildNotifRow(row) {
    const wrap = el("div", "perm nrow"), top = el("div", "perm-top");
    top.appendChild(el("span", "perm-name", row.label));
    const box = el("input"); box.type = "checkbox"; box.checked = row.level !== "ignore";
    box.setAttribute("aria-label", t("u8_119") + row.label);
    const select = el("select"); select.setAttribute("aria-label", t("u8_120") + row.label);
    for (const pair of NOTIF_CHOICES) { const option = el("option", "", pair[1]); option.value = pair[0]; select.appendChild(option); }
    select.value = row.level === "ignore" ? "inform" : row.level;
    select.hidden = !box.checked;
    const back = () => {
      const now = notifLevelOf(notifLevelsNow(), row.package);
      box.checked = now !== "ignore"; select.hidden = !box.checked; select.value = now === "ignore" ? "inform" : now;
    };
    box.onchange = () => {
      select.hidden = !box.checked; if (box.checked) select.value = "inform";
      notifSetLevel(row.package, notifToggleLevel(box.checked), back);
    };
    select.onchange = () => notifSetLevel(row.package, select.value, back);
    top.appendChild(box); wrap.appendChild(top); wrap.appendChild(select);
    if (row.label !== row.package) wrap.appendChild(el("div", "hint", row.package));
    return wrap;
  }
  function renderNotifList() {
    if (!notifsAvailable()) return;
    const seen = nativeJson("getNotifSeen", []);   // paquets qui ont posté une notification (l'app ; absent = aucune)
    const rows = notifRows(notifs.apps || [], notifLevelsNow(), $("notif-search").value, $("notif-system").checked, seen);
    const count = rows.length + (rows.length > 1 ? t("u8_121") : t("u8_122"));
    $("notif-state").textContent = notifs.unavailable
      ? t("u8_123") + (rows.length ? t("u8_124") + count + ")." : ".")
      : notifs.apps === null ? t("u8_125")
        : rows.length === 0 ? t("u8_126") : count;
    const fragment = document.createDocumentFragment();
    for (const row of rows.slice(0, NOTIF_MAX)) fragment.appendChild(buildNotifRow(row));
    $("notif-list").replaceChildren(fragment);
  }
  // « Lire les messages quand le copilote est coupé » : dans Notifications ; dans Voix tant que Notifications est masquée.
  function placeNotifRead() {
    const wrap = $("notif-read"), target = notifsAvailable() ? $("grp-notifs") : $("grp-voice");
    if (wrap.parentElement === target) return;
    if (target === $("grp-notifs")) target.insertBefore(wrap, target.firstChild);
    else $("opt-voice").closest(".toggle").after(wrap);
  }
  function renderNotifsPane() {
    placeNotifRead();
    const ok = notifsAvailable();
    $("grp-notifs").hidden = !ok;
    if (!ok) $("ledger-box").hidden = true;
    else renderNotifList();
  }
  async function loadNotifApps() {
    const ticket = ++notifs.ticket;
    let data = null;
    try { data = await api("/api/packages"); } catch (error) { data = null; }
    if (ticket !== notifs.ticket) return;
    const apps = data && !data.error ? notifCleanApps(data.apps) : null;
    notifs.unavailable = apps === null;
    notifs.apps = apps;
    renderNotifList();
  }
  // --- L2 : registre
  const ledger = { ticket: 0 };
  function buildLedgerRow(parts) {
    const box = el("div", "perm"), top = el("div", "perm-top");
    top.append(el("span", "perm-name", parts.title), el("span", "perm-state", parts.state));
    box.appendChild(top);
    if (parts.detail) box.appendChild(el("div", "hint", parts.detail));
    return box;
  }
  async function loadLedger() {
    if (!notifsAvailable()) { $("ledger-box").hidden = true; return; }
    const ticket = ++ledger.ticket, state = $("ledger-filter").value;
    let data = null;
    try { data = await api("/api/notifications/ledger?limit=50" + (state ? "&state=" + encodeURIComponent(state) : "")); }
    catch (error) { data = null; }
    if (ticket !== ledger.ticket) return;
    const valid = data && !data.error && data.counts && typeof data.counts === "object" && Array.isArray(data.entries);
    $("ledger-box").hidden = !notifsAvailable();
    showError($("ledger-error"), valid ? "" : t("u8_127"));
    if (!valid) return;
    $("ledger-counts").textContent = ledgerCountsText(data.counts);
    const expired = ledgerExpiredText(data.counts);
    $("ledger-expired").textContent = withName(expired); $("ledger-expired").hidden = !expired;
    const now = Date.now();
    const rows = data.entries.map((entry) => ledgerEntryParts(entry, now)).filter(Boolean).map(buildLedgerRow);
    $("ledger-list").replaceChildren(...rows);
  }
  function notifsOpened() {
    if (!notifsAvailable()) return;
    loadNotifApps(); loadLedger();
  }
  $("notif-search").oninput = renderNotifList;
  $("notif-system").onchange = renderNotifList;
  $("ledger-refresh").onclick = loadLedger;
  $("ledger-filter").onchange = loadLedger;
  $("ledger-filter").replaceChildren(...[["", t("u8_128")]].concat(LEDGER_STATES.map((item) => [item[0], item[2]])).map((pair) => {
    const option = el("option", "", pair[1]); option.value = pair[0]; return option;
  }));

  // --- L7 : économiseur de batterie d'Android (ligne d'état) ; L9 : carte « En attente »
  function renderPower(flag) { $("power-line").hidden = flag !== true; }
  function renderPending(count) {
    const n = Number.isInteger(count) && count > 0 ? count : 0;
    $("pending-card").hidden = n === 0;
    if (n > 0) setText($("pending-text"), t("u8_129") + n);
  }
  $("pending-read").onclick = async () => {
    const button = $("pending-read");
    button.disabled = true;
    try {
      const answer = await api("/api/chat", { text: "parle", source: "page" });
      if (answer && answer.error) add("msg error", String(answer.error));
    } catch (error) { add("msg error", error.message === "unpaired" ? unpaired() : assistantName + t("u8_130")); }
    setTimeout(() => { button.disabled = false; }, 2000);
  };

  // --- L5 : annuler une action d'office (60 s)
  const autoSeen = {};
  function autoKey(session, index) { return String(session) + ":" + index; }
  function autoLeft(session, index, proposal) {
    const key = autoKey(session, index);
    if (autoSeen[key] === undefined) autoSeen[key] = Date.now();
    return undoRemainingMs(Date.now(), autoSeen[key], proposal ? Number(proposal.undo_until_ms) : NaN);
  }
  async function listenUndo(session, index) {
    try { return await api("/api/listen/undo", { session, index }); } catch (error) { return null; }
  }
  // Bouton « Annuler » d'une proposition faite d'office (feuille) : disparaît au bout de la fenêtre.
  function listenAutoUndoButton(host, session, index, proposal) {
    const left = autoLeft(session, index, proposal);
    if (left <= 0) return;
    const button = el("button", "btn", t("u8_079")); button.type = "button";
    button.onclick = async () => {
      button.disabled = true;
      const answer = await listenUndo(session, index);
      button.replaceWith(el("div", "hint", undoAnswerText(answer)));
    };
    host.appendChild(button);
    setTimeout(() => { if (button.isConnected) button.remove(); }, left);
  }
  // Carte du fil : un bouton tant qu'une action d'office de la séance peut encore être annulée.
  function listenCardAuto(card, session, proposals) {
    const indexes = proposals.map((p, i) => (p && p.auto === true ? i : -1)).filter((i) => i >= 0);
    if (!indexes.length) return;
    const left = Math.max(...indexes.map((i) => autoLeft(session, i, proposals[i])));
    if (left <= 0) return;
    const button = el("button", "linkbtn lundo", indexes.length > 1 ? t("u8_131") : t("u8_079")); button.type = "button";
    let partial = null;
    button.onclick = async () => {
      button.disabled = true;
      let answer = null;
      try { answer = await api("/api/listen/undo", { session, all: true }); } catch (error) { answer = null; }
      if (partial) { partial.remove(); partial = null; }
      const failedAll = answer && (answer.error === "google" || answer.error === "ecriture");   // échec entier : réessai possible
      if (answer && ((answer.done === true && answer.failed > 0) || failedAll)) {   // une annulation a échoué : même texte que le fil, on peut réessayer
        partial = el("span", "hint lundone", t("u8_132"));
        card.appendChild(partial);
        button.disabled = false;
        return;
      }
      button.replaceWith(el("span", "hint lundone", undoAnswerText(answer)));
    };
    card.appendChild(button);
    setTimeout(() => { if (button.isConnected) button.remove(); }, left);
  }

