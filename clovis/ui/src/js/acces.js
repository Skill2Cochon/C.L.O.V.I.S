  // Champs d'avant 1.15 : mêmes éléments, désormais écrits à la modification.
  function renderLegacy() {
    if (serverSettings) {
      confirmMode = serverSettings.confirm_mode || confirmMode;
      followUpMode = serverSettings.follow_up_mode || followUpMode;
      copilotMode = serverSettings.copilot || copilotMode;
    }
    $("confirm-mode").disabled = confirmMode === null; if (confirmMode) $("confirm-mode").value = confirmMode; showConfirmWarning();
    $("follow-up-mode").disabled = followUpMode === null; if (followUpMode) $("follow-up-mode").value = followUpMode;
    $("opt-copilot").disabled = copilotMode === null; if (copilotMode) $("opt-copilot").checked = copilotMode === "on";
  }
  function bindLegacy(controlId, key, errorId, valueOf, restore) {
    $(controlId).onchange = () => {
      showConfirmWarning();
      const def = { where: "server", key };
      const node = $(errorId);
      showError(node, "");
      writeSetting(def, valueOf()).then(renderSummaries, (error) => { showError(node, error.message); restore(); });
    };
  }
  bindLegacy("confirm-mode", "confirm_mode", "err-confirm", () => $("confirm-mode").value,
    () => { if (confirmMode) $("confirm-mode").value = confirmMode; showConfirmWarning(); });
  bindLegacy("follow-up-mode", "follow_up_mode", "err-follow", () => $("follow-up-mode").value,
    () => { if (followUpMode) $("follow-up-mode").value = followUpMode; });
  bindLegacy("opt-copilot", "copilot", "err-copilot", () => ($("opt-copilot").checked ? "on" : "off"),
    () => { $("opt-copilot").checked = copilotMode === "on"; });

  // Autorisations (1.67) : « Ce que je sais faire » est le seul endroit qui les montre (plus de panneau dans Connexions).
  // Lot 4, P2 : libellé et phrase de rôle de chaque accès repris de l'accueil (catalog.perms), jamais l'id brut.
  const PHONE_ACCESS = Object.fromEntries((catalog && catalog.perms || []).map((p) => [p.id, [p.title, p.role]]));
  // Phrases d'explication gardées de l'ancien panneau, affichées sous la ligne tant que l'accès manque.
  const PHONE_ACCESS_NOTES = {
    accessibility: "Elle s'active dans les réglages Android (Accessibilité), jamais par Clovis. Clovis ne lit jamais un champ de mot de passe.",
    restricted: PHONE_ACCESS.restricted ? PHONE_ACCESS.restricted[1] : "",
  };
  // UN seul lecteur des accès : {id: {granted, blocked}}, ou null (pont absent ou réponse illisible). Même forme que l'accueil.
  function phoneAccess() { return native && typeof native.getPhoneAccess === "function" && catalog ? catalog.accessMap(nativeJson("getPhoneAccess", null)) : null; }
  // --- version de l'app (lot 4, P2) : lue par getAppVersion() ; une app plus ancienne garde le texte d'avant.
  function appVersion() {
    const info = nativeJson("getAppVersion", null);
    return info && typeof info.version === "string" && /^[\w.+-]{1,24}$/.test(info.version) ? info : null;
  }
  // 1.65 : un seul numéro pour l'application et le serveur. Les numéros se comparent en nombres (jamais en texte).
  const versionParts = (text) => String(text).split(".").map(Number);
  function sameVersion(a, b) {
    const x = versionParts(a), y = versionParts(b);
    return x.length === y.length && x.every((n, i) => n === y[i]);
  }
  function versionText(info, server) {
    if (info && server) {
      return sameVersion(info.version, server) ? "Version " + server + "."
        : "Application " + info.version + ", serveur " + server + ". Mets l'application à jour pour avoir le même numéro.";
    }
    if (info) return "Application, version " + info.version + ". Le serveur ne donne pas encore son numéro.";
    if (server) return "Serveur, version " + server + ". Cette application est trop ancienne pour donner son numéro.";
    return "Numéro de version indisponible : l'application est trop ancienne et le serveur ne répond pas.";
  }
  // 1.66 : le résumé replié montre l'écart quand l'application et le serveur n'ont pas le même numéro.
  function aboutSummary(info, server) {
    if (info && server && !sameVersion(info.version, server)) return "Application " + info.version + " · serveur " + server;
    return info || server ? "Version " + (server || info.version) : "";
  }
  function renderVersion() {
    const info = appVersion();
    $("app-version").textContent = versionText(info, serverVersion);
    return info;
  }
  (function bindReport() {
    if (!native || typeof native.reportProblem !== "function") return;
    $("report-problem").hidden = false;
    $("report-hint").hidden = false;
    $("report-problem").addEventListener("click", () => native.reportProblem());
  })();
  (function bindLicenses() {
    if (!native || typeof native.openLicenses !== "function") return;
    $("open-licenses").hidden = false;
    $("open-licenses").addEventListener("click", () => native.openLicenses());
  })();
  // 1.69 (essais, caché) : appui long (~1,5 s) sur le numéro de version = boîte NATIVE du choix du serveur (Termux / intégré).
  // L'élément est dans le HTML statique : le geste marche même si les appels d'API échouent. Aucune entrée visible.
  (function bindServerGesture() {
    const node = $("app-version");
    let timer = null;
    let fired = false;
    const choose = () => { if (native && typeof native.chooseServerHost === "function") native.chooseServerHost(); };
    const cancel = () => { if (timer !== null) { clearTimeout(timer); timer = null; } };
    let x0 = 0, y0 = 0;
    node.addEventListener("pointerdown", (event) => {
      cancel();
      fired = false;
      x0 = event.clientX; y0 = event.clientY;
      timer = setTimeout(() => { timer = null; fired = true; choose(); }, 1500);
    });
    for (const type of ["pointerup", "pointercancel", "pointerleave"]) node.addEventListener(type, cancel);
    node.addEventListener("pointermove", (event) => { if (Math.hypot(event.clientX - x0, event.clientY - y0) > 12) cancel(); });
    // Secours (V14) : l'appui long natif de la WebView envoie « contextmenu » ; le garde `fired` évite le double appel.
    node.addEventListener("contextmenu", (event) => { event.preventDefault(); if (!fired) { fired = true; choose(); } });
  })();

