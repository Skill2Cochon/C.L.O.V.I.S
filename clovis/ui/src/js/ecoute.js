  // --- écoute muette (1.36) : bandeau en haut pendant l'écoute, feuille du bas pour le résultat, carte dans le fil,
  // menu « + », section « Écoute » des réglages. Tout passe par listenCall : sans méthode d'écoute dans l'app (1.34),
  // rien ne s'affiche et aucune erreur n'est levée. La page ne parle au serveur que pour lire ce qui est gardé
  // (GET /api/listen/notes?session=) et pour annuler (/api/listen/undo) : rien d'autre, l'app s'en charge.
  // Rien de ce qui est entendu n'est gardé ici : seulement des états, des nombres et le résultat tant que l'app le tient.
  // listen-pure:begin
  const _lT = typeof t === "function";
  const LISTEN_WORDS = {
    ARMING: (_lT ? t("listen_w_arming") : "Préparation de l'écoute…"),
    ROOM: (_lT ? t("listen_w_room") : "Écoute en cours"),
    CALL: (_lT ? t("listen_w_call") : "Appel transcrit"),
    CLOSING: (_lT ? t("listen_w_closing") : "J'analyse ce que j'ai entendu…"),
  };
  const LISTEN_ACTIONS = {
    timer: (_lT ? t("listen_act_timer") : "Lancer le minuteur"),
    alarm: (_lT ? t("listen_act_alarm") : "Régler l'alarme"),
    mail: (_lT ? t("listen_act_mail") : "Ouvrir le brouillon"),
  };
  const LISTEN_KINDS = {
    appel: (_lT ? t("listen_kind_call") : "Écoute · appel"),
    "pièce": (_lT ? t("listen_kind_room") : "Écoute · pièce"),
  };
  function listenStateWord(state) { return Object.prototype.hasOwnProperty.call(LISTEN_WORDS, state) ? LISTEN_WORDS[state] : ""; }
  function listenDuration(seconds) { return seconds < 60 ? (_lT ? t("listen_lt_1m") : "moins d'1 min") : Math.round(seconds / 60) + " min"; }
  function listenMeta(state, seconds, sent) {
    if (state !== "ROOM" && state !== "CALL") return "";
    const blocks = Math.max(0, Number(sent) || 0);
    return " · " + listenDuration(Math.max(0, Number(seconds) || 0)) + " · " + blocks + (blocks > 1 ? (_lT ? t("listen_blocks_p") : " blocs envoyés") : (_lT ? t("listen_blocks_s") : " bloc envoyé"));
  }
  function listenCardLine(kind, seconds, count, accepted) {
    const kindLbl = kind === "appel" ? (_lT ? t("listen_k_call") : "appel") : kind === "pièce" ? (_lT ? t("listen_k_room") : "pièce") : kind;
    const parts = [(_lT ? t("listen_prefix") : "Écoute"), kindLbl];
    if (typeof seconds === "number" && isFinite(seconds) && seconds >= 0) parts.push(listenDuration(seconds));
    parts.push(count > 0 ? count + (count > 1 ? (_lT ? t("listen_props_p") : " propositions") : (_lT ? t("listen_props_s") : " proposition")) : (_lT ? t("listen_props_0") : "aucune proposition"));
    if (accepted > 0) parts.push(accepted + (accepted > 1 ? (_lT ? t("listen_acc_p") : " acceptées") : (_lT ? t("listen_acc_s") : " acceptée")));
    return parts.join(" · ");
  }
  function listenActionLabel(action) {
    const type = action && typeof action === "object" ? action.type : "";
    return typeof type === "string" && Object.prototype.hasOwnProperty.call(LISTEN_ACTIONS, type) ? LISTEN_ACTIONS[type] : "";
  }
  // Le sondage tourne tant que l'app n'est pas au repos : l'app ne pousse pas chaque passage (IDLE vers CONFIRM, refus).
  function listenPollWanted(state) { return ["OFFERED", "CONFIRM", "ARMING", "ROOM", "CALL", "CLOSING"].indexOf(state) !== -1; }
  // Sous-ligne du bandeau : montrée une fois par message, minuteur armé une seule fois, puis repliée.
  function listenSubAction(message, shown, folded) {
    if (!message || message === folded) return "none";
    return message === shown ? "keep" : "show";
  }
  // Un message de l'app à l'état IDLE n'est une erreur à écrire dans le fil que s'il suit un geste de la page ou une séance vue.
  function listenIdleMessage(previous, message, alreadyShown, afterAction) {
    if (!message || message === alreadyShown) return false;
    return afterAction === true || ["OFFERED", "CONFIRM", "ARMING", "ROOM", "CALL", "CLOSING"].indexOf(previous) !== -1;
  }
  // Nouvelle séance : la durée et le type de la précédente ne passent pas à la suivante.
  function listenFreshSession(previous, state) {
    if (state === "ARMING" || state === "CONFIRM" || state === "OFFERED") return true;
    return (state === "ROOM" || state === "CALL") && ["", "IDLE", "OFF", "CANCELLED"].indexOf(previous) !== -1;
  }
  // « Écoute effacée » : après « Tout effacer » de la page, au premier IDLE ou CANCELLED ; un CANCELLED vu seul compte aussi.
  function listenClearedLine(clearedHere, previous, state) {
    if (clearedHere) return state === "IDLE" || state === "CANCELLED";
    return state === "CANCELLED" && previous !== "CANCELLED" && previous !== "";
  }
  // Pendant un appel ou une séance, la page ne propose aucun démarrage.
  function listenCanStart(info) { return !!info && info.call !== true && (info.state === "IDLE" || info.state === ""); }
  // Ce qu'une séance finie a gardé (GET /api/listen/notes?session=) : résumé, notes et listes, sans bouton. Réponse sans « notes »
  // ou sans « keep » (serveur ancien, erreur 4xx ou 5xx) = échec. Pas de DOM, pas de pont.
  const KEPT_FOOT = (_lT ? t("kept_foot") : "Les rappels, rendez-vous et mails acceptés ne sont pas ici : ils sont dans leur application.");
  const KEPT_NOTHING = (_lT ? t("kept_nothing") : "Rien n'est gardé de cette écoute.");
  const KEPT_HOW = (_lT ? t("kept_how") : "Pour garder aussi le résumé 7 jours : Réglages → Écoute → « Ce qui est gardé ».");
  const KEPT_FAIL = (_lT ? t("kept_fail") : "Je n'arrive pas à relire ce qui est gardé. Réessaie.");
  function listenKeptView(answer) {
    const ok = !!answer && typeof answer === "object" && Array.isArray(answer.notes) && typeof answer.keep === "string";
    if (!ok) return { summary: "", entries: [], lines: [KEPT_FAIL] };
    let summary = "";
    const entries = [];
    for (const note of answer.notes) {
      if (!note || typeof note !== "object") continue;
      if (note.kind === "resume") { if (!summary) summary = String(note.title || ""); continue; }
      if (note.kind !== "note" && note.kind !== "liste") continue;
      entries.push({ kind: note.kind, title: String(note.title || ""), items: Array.isArray(note.items) ? note.items.map(String) : [] });
    }
    const lines = [];
    if (!summary && !entries.length) {
      lines.push(KEPT_NOTHING);
      if (answer.keep !== "resume_7j") lines.push(KEPT_HOW);
    }
    return { summary, entries, lines };
  }
  // listen-pure:end

  const listenOk = () => !!native && typeof native.getListenState === "function";
  const listen = { service: undefined, on: false, state: "", seconds: null, kind: "", session: "", count: 0, accepted: 0, card: null,
    mode: "", returnTo: null, pushed: false, errorShown: "", folded: "", subShown: "", subTimer: 0, clearTimer: 0, clearArmed: false,
    clearedHere: false, afterAction: false, canStart: true, pullTimers: [], poll: 0, nodes: {}, pending: {}, keptTicket: 0 };
  // Présente et utilisable : l'app a les méthodes, et le service d'accessibilité n'est pas déclaré absent (service faux = comme sans méthode).
  const listenUsable = () => listenOk() && listen.service !== false;
  function listenCall(name, ...args) {
    if (!listenOk()) return undefined;
    return nativeCall(name, ...args);
  }
  function setText(node, value) { if (node.textContent !== value) node.textContent = value; }

  // --- bandeau
  function listenPaintBar(info, state) {
    const word = listenStateWord(state);
    const bar = $("listen-bar");
    const wasHidden = bar.hidden;
    bar.hidden = !word;
    if (!word) { clearTimeout(listen.subTimer); listen.folded = ""; listen.subShown = ""; setText($("listen-word"), ""); return; }
    // Le mot d'état s'écrit juste après l'apparition du bandeau : une région vivante qui vient d'apparaître n'est pas annoncée.
    if (wasHidden) { setText($("listen-word"), ""); setTimeout(() => setText($("listen-word"), listenStateWord(listen.state)), 60); }
    else setText($("listen-word"), word);
    setText($("listen-meta"), listenMeta(state, info.elapsed_s, info.sent));
    $("listen-stop").hidden = state !== "ROOM" && state !== "CALL";
    $("listen-clear").hidden = state === "ARMING";
    let sub = "";
    const message = typeof info.message === "string" ? info.message : "";
    if (state === "ROOM") sub = t("u8_091");
    else if (state === "CALL") {
      const action = listenSubAction(message, listen.subShown, listen.folded);
      if (action !== "none") sub = message;
      if (action === "show") {
        listen.subShown = message;
        clearTimeout(listen.subTimer);
        listen.subTimer = setTimeout(() => { listen.folded = message; $("listen-sub").hidden = true; }, 8000);   // une fois par séance, puis se replie
      }
    }
    setText($("listen-sub"), sub);
    $("listen-sub").hidden = !sub;
  }
  // La durée avance et un état non poussé (IDLE vers CONFIRM, refus) est relu tant que l'app n'est pas au repos.
  function listenStartPoll() { if (!listen.poll) listen.poll = setInterval(listenPull, 5000); }
  function listenStopPoll() { if (listen.poll) { clearInterval(listen.poll); listen.poll = 0; } }
  // Après un geste de la page (démarrer, confirmer, arrêter, effacer), l'app ne pousse pas toujours l'état : relire trois fois.
  function listenPullSoon() {
    for (const timer of listen.pullTimers) clearTimeout(timer);
    listen.pullTimers = [300, 1000, 2000].map((delay) => setTimeout(listenPull, delay));
  }
  function listenAct(name, ...args) {
    listen.afterAction = true;
    const result = listenCall(name, ...args);
    listenPullSoon();
    return result;
  }
  function listenResetClear() {
    clearTimeout(listen.clearTimer); listen.clearArmed = false;
    setText($("listen-clear"), t("u8_092"));
  }
  // « Tout effacer » demande une seconde touche dans les 3 secondes.
  function listenClearPress() {
    if (listen.clearArmed) { listenResetClear(); listen.clearedHere = true; listenAct("cancelListen"); return; }
    listen.clearArmed = true;
    setText($("listen-clear"), t("u8_093"));
    listen.clearTimer = setTimeout(listenResetClear, 3000);
  }
  $("listen-clear").onclick = listenClearPress;
  $("listen-stop").onclick = () => { listenAct("stopListen"); };

  // --- état poussé par l'app
  function listenState(raw) {
    const info = typeof raw === "string" ? parseJson(raw) : raw;
    if (info && typeof info === "object") listenApply(info);
  }
  function listenPull() {
    if (!listenOk()) return;
    listenState(listenCall("getListenState"));
  }
  function listenApply(info) {
    const previous = listen.state;
    const state = typeof info.state === "string" ? info.state : "";
    const wasUsable = listenUsable();
    listen.service = info.service !== false;
    listen.on = info.enabled === true && listen.service;
    listen.state = state;
    listen.canStart = listenCanStart(info);
    listenSyncAttach();
    if (wasUsable !== listenUsable() && serverSettings !== null) renderSettings();
    if (!listen.on) {
      $("listen-bar").hidden = true; listenStopPoll(); listenResetClear(); listen.clearedHere = false;
      if (listen.mode === "confirm") listenSheetClose(); listenMenuClose(false);
      return;
    }
    if (listenFreshSession(previous, state)) { listen.seconds = null; listen.kind = ""; listen.subShown = ""; listen.folded = ""; }
    if (state === "ROOM" || state === "CALL") {
      if (typeof info.elapsed_s === "number" && info.elapsed_s >= 0) listen.seconds = info.elapsed_s;
      listen.kind = state === "CALL" ? "appel" : "pièce";
    }
    if (state === "ARMING") listen.kind = info.call === true ? "appel" : "pièce";
    if (state !== "ROOM" && state !== "CALL" && state !== "CLOSING") listenResetClear();
    listenPaintBar(info, state);
    if (listenPollWanted(state)) listenStartPoll(); else listenStopPoll();
    if (state === "CONFIRM") listenShowConfirm(); else if (listen.mode === "confirm") listenSheetClose();
    let clearedLine = false;
    if (listenClearedLine(listen.clearedHere, previous, state)) {
      clearedLine = true; listen.clearedHere = false;
      add("msg dropped", t("u8_094"));
    }
    const message = typeof info.message === "string" ? info.message : "";
    // Un message vu pendant l'écoute est déjà montré dans le bandeau : il ne revient pas dans le fil à la fin.
    if (state === "ROOM" || state === "CALL") listen.errorShown = message;
    if (state === "IDLE" && !clearedLine && listenIdleMessage(previous, message, listen.errorShown, listen.afterAction)) {
      listen.errorShown = message; add("msg error", message);
    } else if (!message) listen.errorShown = "";
    if (state === "IDLE") listen.afterAction = false;
    if (info.result === true) listenTakeResult(); else listenResultGone();
  }
  // L'app a (ou n'a plus) un résultat : une nouvelle séance ouvre la feuille et pose la carte dans le fil.
  function listenTakeResult() {
    const result = parseJson(listenCall("getListenResult"));
    if (!result || typeof result.session !== "string" || !result.session || result.session === listen.session) return;
    const previous = listen.card;                                   // l'app ne garde qu'un résultat : la carte d'avant n'ouvre plus rien
    if (previous && previous.isConnected && previous.dataset.gone !== "1") { previous.dataset.gone = "1"; listenPaintCard(previous); }
    listen.session = result.session; listen.accepted = 0;
    listen.count = Array.isArray(result.proposals) ? result.proposals.length : 0;
    listen.nodes = {}; listen.pending = {};
    listenAddCard();
    if (Array.isArray(result.proposals)) listenCardAuto(listen.card, result.session, result.proposals);
    if (!$("sheet").classList.contains("open") && listen.mode !== "confirm") listenOpenResult(result);   // jamais au-dessus des réglages
  }
  function listenResultGone() {
    const card = listen.card;
    if (!card || !card.isConnected || card.dataset.gone === "1" || !listen.session) return;
    card.dataset.gone = "1";
    listenPaintCard(card);
  }

  // --- carte du fil : une trace courte, [Revoir] tant que le résultat existe
  function listenKindNow() { return listen.kind || "pièce"; }
  function listenAddCard() {
    const card = el("div", "card listen");
    card.setAttribute("role", "group");
    card.setAttribute("aria-label", t("u8_095"));
    card.tabIndex = -1;
    card.appendChild(el("span", "ltext"));
    card.dataset.kind = listenKindNow();
    card.dataset.session = listen.session;
    card.dataset.seconds = listen.seconds === null ? "" : String(listen.seconds);
    card.dataset.count = String(listen.count);
    card.dataset.accepted = "0";
    listen.card = card;
    listenPaintCard(card);
    feed.appendChild(card); refreshEmpty(); scrollFeed();
  }
  function listenPaintCard(target) {
    const card = target || listen.card;
    if (!card) return;
    const seconds = card.dataset.seconds === "" ? null : Number(card.dataset.seconds);
    setText(card.querySelector(".ltext"), listenCardLine(card.dataset.kind, seconds, Number(card.dataset.count), Number(card.dataset.accepted)));
    const old = card.querySelector(".lrev");
    if (old) old.remove();
    const button = el("button", "linkbtn lrev", t("u8_096")); button.type = "button";
    // « gone » ne sert qu'à choisir la voie : l'app tient encore le résultat (feuille des propositions) ou non (ce qui est gardé).
    button.onclick = () => {
      listen.returnTo = button;
      const result = card.dataset.gone === "1" ? null : parseJson(listenCall("getListenResult"));
      if (result && result.session === card.dataset.session) { listenOpenResult(result); return; }
      card.dataset.gone = "1";
      listenOpenKept(card);
    };
    card.appendChild(button);
  }

  // --- feuille : résultat et confirmation de pièce (même composant)
  function returnFocus() {
    const target = listen.returnTo; listen.returnTo = null;
    // Jamais le champ de saisie : cela ouvrirait le clavier sans qu'on l'ait demandé. À défaut, la carte du fil.
    const fallback = listen.card && listen.card.isConnected ? listen.card : null;
    if (target && target.isConnected && typeof target.focus === "function") target.focus();
    else if (fallback) fallback.focus();
  }
  function listenSheetOpen() {
    if ($("listen-sheet").hidden) {
      if (!listen.returnTo) listen.returnTo = document.activeElement;
      $("listen-sheet").hidden = false;
      try { history.pushState({ listen: 1 }, ""); listen.pushed = true; } catch (error) { listen.pushed = false; }   // le geste retour la ferme
    }
    $("listen-sheet-title").focus();
  }
  function listenSheetClose() {
    if ($("listen-sheet").hidden) return;
    $("listen-sheet").hidden = true; listen.mode = "";
    if (listen.pushed) { listen.pushed = false; try { history.back(); } catch (error) { /* sans historique : rien à défaire */ } }
    returnFocus();
  }
  // Fermer, Échap, appui à côté ou retour : pour la confirmation, c'est « Annuler ».
  function listenDismiss() {
    if (listen.mode === "confirm") listenAct("confirmListen", false);
    listenSheetClose();
  }
  $("listen-close").onclick = listenDismiss;
  $("listen-sheet").onclick = (event) => { if (event.target.id === "listen-sheet") listenDismiss(); };
  window.addEventListener("popstate", () => {
    if (!$("listen-sheet").hidden && listen.pushed) { listen.pushed = false; listenDismiss(); }
  });

  function listenShowConfirm() {
    listen.keptTicket = (listen.keptTicket || 0) + 1;                // une relecture en attente ne recouvrira pas cette feuille
    if (listen.mode === "confirm" || $("sheet").classList.contains("open")) return;
    listen.mode = "confirm";
    setText($("listen-sheet-title"), t("u8_097"));
    $("listen-close").hidden = true;
    const row = el("div", "row");
    const no = el("button", "btn", t("u8_079")); no.type = "button";
    const yes = el("button", "btn yes", t("u8_098")); yes.type = "button";
    no.onclick = listenDismiss;
    yes.onclick = () => { listenAct("confirmListen", true); listenSheetClose(); };
    row.append(no, yes);
    $("listen-sheet-body").replaceChildren(el("p", "", t("u8_099")), row);
    listenSheetOpen();
  }

  function listenTimeText(time) {
    if (!time || typeof time !== "object") return "";
    if (typeof time.in_minutes === "number") return t("u8_100") + time.in_minutes + t("u8_101");
    return typeof time.at === "string" ? t("u8_102") + time.at : "";
  }
  function listenProposalNode(session, proposal, index, decided) {
    const node = el("div", "card lprop");
    const kinds = { note: t("u8_103"), liste: t("u8_104"), rappel: t("u8_105"), agenda: t("u8_106"), mail: t("u8_107") };
    node.appendChild(el("small", "", kinds[proposal.kind] || t("u8_108")));
    node.appendChild(el("b", "", String(proposal.title || "")));
    if (Array.isArray(proposal.items) && proposal.items.length) {
      const list = el("ul");
      for (const item of proposal.items) list.appendChild(el("li", "", String(item)));
      node.appendChild(list);
    }
    const when = listenTimeText(proposal.time);
    if (when) node.appendChild(el("div", "", when));
    if (proposal.body) node.appendChild(el("div", "lbody", String(proposal.body)));
    if (proposal.why) node.appendChild(el("div", "hint", String(proposal.why)));
    const row = el("div", "row");
    node.appendChild(row);
    if (decided) {
      // L'app ne dit pas si c'était un oui ou un non : pour un rappel ou un mail, l'action reste proposée (sans accord, l'app refuse).
      row.replaceWith(el("div", "hint", proposal.auto === true ? t("u8_109") : t("u8_110")));
      if (proposal.auto === true) listenAutoUndoButton(node, session, index, proposal);
      if (proposal.kind === "rappel" || proposal.kind === "mail") {
        const again = el("button", "btn", t("u8_111")); again.type = "button";
        again.onclick = () => {
          again.disabled = true;
          if (listenCall("runListenAction", session, index) !== true) { again.disabled = false; again.after(el("div", "hint", t("u8_112"))); }
        };
        node.appendChild(again);
      }
      return node;
    }
    const refuse = el("button", "btn", t("u8_113")), accept = el("button", "btn yes", t("u8_114"));
    refuse.type = "button"; accept.type = "button";
    const choose = (accepted) => {
      refuse.disabled = true; accept.disabled = true;
      listen.pending[index] = accepted;
      listenCall("decideListen", session, index, accepted);
      setTimeout(() => { if (listen.nodes[index] === node) { refuse.disabled = false; accept.disabled = false; } }, 10000);   // pas de réponse : on rend la main
    };
    refuse.onclick = () => choose(false);
    accept.onclick = () => choose(true);
    row.append(refuse, accept);
    listen.nodes[index] = node;
    return node;
  }
  function listenOpenResult(result) {
    listen.keptTicket = (listen.keptTicket || 0) + 1;                // une relecture en attente ne recouvrira pas cette feuille
    listen.mode = "result";
    const kind = listen.card && listen.card.dataset.kind ? listen.card.dataset.kind : (result.call_note ? "appel" : "pièce");
    setText($("listen-sheet-title"), LISTEN_KINDS[kind] || LISTEN_KINDS["pièce"]);
    $("listen-close").hidden = false;
    const parts = [];
    const shownSeconds = listen.card && listen.card.dataset.seconds ? Number(listen.card.dataset.seconds) : null;
    if (shownSeconds !== null) parts.push(el("div", "hint", listenDuration(shownSeconds)));
    if (result.summary) parts.push(el("p", "", String(result.summary)));
    if (result.message) parts.push(el("div", "hint", String(result.message)));
    listen.nodes = {};
    const flags = Array.isArray(result.decided) ? result.decided : [];
    const proposals = Array.isArray(result.proposals) ? result.proposals : [];
    proposals.forEach((proposal, index) => parts.push(listenProposalNode(result.session, proposal || {}, index, flags[index] === true)));
    if (result.call_note) parts.push(el("div", "hint", String(result.call_note)));
    $("listen-sheet-body").replaceChildren(...parts);
    listenSheetOpen();
  }
  // Ce qui est gardé d'une séance dont l'app n'a plus le résultat : feuille en lecture seule, instantané pris à l'ouverture.
  function listenKeptNode(entry) {
    const node = el("div", "card lprop");
    node.appendChild(el("small", "", entry.kind === "liste" ? t("u8_104") : t("u8_103")));
    node.appendChild(el("b", "", entry.title));
    if (entry.items.length) {
      const list = el("ul");
      for (const item of entry.items) list.appendChild(el("li", "", item));
      node.appendChild(list);
    }
    return node;
  }
  async function listenOpenKept(card) {
    const ticket = (listen.keptTicket = (listen.keptTicket || 0) + 1);
    let answer = null;
    try { answer = await api("/api/listen/notes?session=" + encodeURIComponent(card.dataset.session)); } catch (error) { answer = null; }
    // Une ouverture plus récente, la confirmation, un résultat neuf ou les Réglages passent avant : la réponse tardive se tait.
    if (ticket !== listen.keptTicket || listen.mode === "confirm" || listen.mode === "result" || $("sheet").classList.contains("open")) return;
    const view = listenKeptView(answer || null);
    listen.mode = "kept";
    setText($("listen-sheet-title"), LISTEN_KINDS[card.dataset.kind] || LISTEN_KINDS["pièce"]);
    $("listen-close").hidden = false;
    const parts = [];
    if (view.summary) parts.push(el("p", "", view.summary));
    for (const entry of view.entries) parts.push(listenKeptNode(entry));
    for (const line of view.lines) parts.push(el("p", "hint", line));
    parts.push(el("div", "hint", KEPT_FOOT));
    $("listen-sheet-body").replaceChildren(...parts);
    listenSheetOpen();
  }
  // Réponse de l'app à une décision : Gardé, ou le bouton qui lance l'action acceptée (minuteur, alarme, brouillon).
  function listenDecided(raw) {
    const info = typeof raw === "string" ? parseJson(raw) : raw;
    if (!info || typeof info !== "object") return;
    const node = listen.nodes[info.index];
    if (!node) return;
    const row = node.querySelector(".row");
    if (info.ok !== true) {
      for (const button of node.querySelectorAll("button")) button.disabled = false;
      let failure = node.querySelector(".field-error");
      if (!failure) { failure = el("div", "hint field-error"); node.appendChild(failure); }
      failure.textContent = typeof info.error === "string" && info.error ? info.error : t("u8_115");
      return;
    }
    const accepted = listen.pending[info.index] === true;
    delete listen.nodes[info.index];
    if (!row) return;
    if (!accepted) { row.replaceWith(el("div", "hint", t("u8_116"))); return; }
    listen.accepted += 1;
    if (listen.card) { listen.card.dataset.accepted = String(listen.accepted); listenPaintCard(listen.card); }
    const label = listenActionLabel(info.action);
    if (!label) { row.replaceWith(el("div", "hint", t("u8_117"))); return; }
    const run = el("button", "btn yes", label); run.type = "button";
    const session = listen.session, index = info.index;
    run.onclick = () => {
      run.disabled = true;
      if (listenCall("runListenAction", session, index) !== true) { run.disabled = false; row.after(el("div", "hint", t("u8_112"))); }
      else row.replaceWith(el("div", "hint", t("u8_118")));
    };
    row.replaceChildren(run);
  }

  // --- menu « + » : deux entrées quand l'écoute est disponible, sinon le sélecteur de fichiers comme avant
  function listenMenuAvailable() { return listenUsable() && listen.on === true; }
  // Le menu reste un menu (fichier + écoute) ; l'entrée d'écoute se cache pendant un appel ou une séance.
  function listenSyncEntry() { $("menu-listen").hidden = !listen.canStart; }
  function listenSyncAttach() {
    if (listenMenuAvailable()) $("attach").setAttribute("aria-haspopup", "menu");
    else { $("attach").removeAttribute("aria-haspopup"); $("attach").removeAttribute("aria-expanded"); $("attach-menu").hidden = true; }
  }
  function listenMenuOpen() {
    listenSyncEntry();
    $("attach-menu").hidden = false;
    $("attach").setAttribute("aria-expanded", "true");
    $("menu-file").focus();
  }
  function listenMenuClose(restore) {
    if ($("attach-menu").hidden) return;
    $("attach-menu").hidden = true;
    $("attach").setAttribute("aria-expanded", "false");
    if (restore) $("attach").focus();
  }
  function listenAttachClick() {
    if (!listenMenuAvailable()) { $("file").click(); return; }
    if ($("attach-menu").hidden) listenMenuOpen(); else listenMenuClose(true);
  }
  $("menu-file").onclick = () => { listenMenuClose(true); $("file").click(); };
  $("menu-listen").onclick = () => {
    listenMenuClose(true);
    listenAct("startListen");   // l'app rend toujours true : l'état (confirmation ou refus) se relit trois fois
  };
  function listenStartMeeting(retried) {
    listenPull();
    if (listen.state === "ROOM" || listen.state === "CALL" || listen.state === "ARMING" || listen.state === "CONFIRM") {
      if ($("sheet").classList.contains("open")) closeSheet();
      return;
    }
    if (listenMenuAvailable() && listen.canStart) {
      if ($("sheet").classList.contains("open")) closeSheet();
      listenAct("startListen");
      return;
    }
    if (!retried && listenOk() && serverSettings && serverSettings.mute_listen === "on") {
      listenCall("listenSettingsChanged");
      setTimeout(() => listenStartMeeting(true), 600);
      return;
    }
    openSheetOn("ecoute");
  }
  document.addEventListener("click", (event) => {
    if ($("attach-menu").hidden) return;
    const target = event.target;
    if (target && target.closest && (target.closest("#attach-menu") || target.closest("#attach"))) return;
    listenMenuClose(false);
  });
  document.addEventListener("keydown", (event) => {
    if (event.key === "Escape") {
      if (!$("listen-sheet").hidden) { event.preventDefault(); listenDismiss(); }
      else if (!$("attach-menu").hidden) { event.preventDefault(); listenMenuClose(true); }
      return;
    }
    if (!$("attach-menu").hidden && (event.key === "ArrowDown" || event.key === "ArrowUp")) {
      event.preventDefault();
      const items = [$("menu-file"), $("menu-listen")].filter((item) => !item.hidden);
      const at = items.indexOf(document.activeElement);
      items[(at + (event.key === "ArrowDown" ? 1 : items.length - 1)) % items.length].focus();
    }
  });

  // --- réglages : la section n'a de sens qu'avec une app qui sait écouter
  function renderListenSection() {
    const known = serverSchema !== null && serverSchema.mute_listen !== undefined;
    $("listen-missing").hidden = !known || listenOk();
    $("listen-notready").hidden = !known || !listenOk() || listen.service !== false;
  }
  function renderListen() {
    if (!listenOk()) { $("listen-bar").hidden = true; listenSyncAttach(); return; }
    listenPull();
  }
  // Après tout enregistrement d'un réglage mute_listen* : l'app relit le serveur, puis la page relit l'état de l'app.
  function listenSettingsSaved() {
    listenCall("listenSettingsChanged");
    setTimeout(listenPull, 400);
  }
  document.addEventListener("visibilitychange", () => { if (!document.hidden) listenPull(); });
  renderListen();
  // listen:end

  // v148:begin
