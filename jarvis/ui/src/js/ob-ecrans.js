  // ---------- état lu ----------
  function readAccess() { return accessMap(has("getPhoneAccess") ? nativeJson("getPhoneAccess", null) : null); }
  function readNames() {
    const data = has("getWakeNames") ? nativeJson("getWakeNames", null) : null;
    return data && Array.isArray(data.names) ? data.names.map((n) => String(n && n.name || "")).filter((n) => n && n.toLowerCase() !== "jarvis") : [];
  }
  // Le serveur intégré (cahier termux2, R5) : getServerHost absent ou illisible (ancienne application) ou mode termux = null,
  // donc les textes et l'absence de boutons d'avant. Mode « app » : { termux } dit si Termux est installé.
  function readHost() {
    const h = has("getServerHost") ? nativeJson("getServerHost", null) : null;
    return h && typeof h === "object" && h.host === "app" ? { termux: h.termux_installed === true } : null;
  }
  const backLink = () => (S.host && S.host.termux && has("backToTermux") ? btn("back-termux", "Revenir à Termux", { cls: "ob-link" }) : "");
  const granted = (access, id) => !!(access && access[id] && access[id].granted);
  const accessOk = (access) => granted(access, "mic") && granted(access, "post_notifications");

  // ---------- aides de texte ----------
  const isJarvis = () => S.name.toLowerCase() === "jarvis";
  const wakeText = () => (S.wakeForm === "hey" ? "Hey " + S.name : S.name);
  const prov = () => PROVIDERS.find((p) => p.id === S.provider) || null;
  const attrs = (act, val) => ` data-act="${act}"` + (val != null ? ` data-val="${esc(val)}"` : "") + ` data-k="${esc(act + ":" + (val == null ? "" : val))}"`;
  const btn = (act, label, o = {}) => `<button type="button" class="${o.cls || "ob-btn"}"${attrs(act, o.val)}${o.dis ? " disabled" : ""}>${label}</button>`;
  const chip = (act, val, label, pressed) => `<button type="button" class="ob-chip"${attrs(act, val)} aria-pressed="${!!pressed}">${label}</button>`;
  const opt = (act, val, title, line, checked) => `<button type="button" class="ob-opt" role="radio"${attrs(act, val)} aria-checked="${!!checked}"><span class="ob-rd" aria-hidden="true"></span><span class="ob-tx"><b>${title}</b>${line ? `<span>${line}</span>` : ""}</span></button>`;
  const sayLines = (lines) => lines.map((p) => `<p class="ob-say">${p}</p>`).join("");
  const goBtn = (label = "Continuer") => btn("next", label, { cls: "ob-btn yes wide", dis: S.busy });

  // ---------- écrans ----------
  function accessRow(id, title, state) {
    const v = state && state.granted ? "ok" : state && state.blocked ? "blocked" : "todo";
    const p = PERMS.find((x) => x.id === id);
    if (v === "ok") return `<div class="ob-pdone"><span class="ob-ck">${ICON_CHECK}</span><span class="ob-tx"><b>${title}</b><span>Accordé</span></span></div>`;
    const blocked = v === "blocked" ? `<p class="ob-st">Android a bloqué cet accès. Touchez « Ouvrir les réglages », puis Autorisations.</p>` : "";
    const open = v === "blocked" ? btn("app-details", "Ouvrir les réglages") : btn("perm", "Autoriser", { cls: "ob-btn yes", val: id });
    return `<div class="ob-pcard req"><div class="ob-ptop"><b>${title}</b><span class="ob-tag">${p ? esc(p.role) : ""}</span></div>${blocked}<div class="ob-row">${open}</div></div>`;
  }
  const SCREENS = {
    status: {
      say: () => ["Je ne suis pas encore relié à mon serveur."],
      block: () => (S.host
        ? `<p class="ob-muted">Le serveur intégré ne m'a pas encore reconnu. Réessayez${backLink() ? ", ou revenez à Termux" : ""}.</p>`
        : `<p class="ob-muted">Relancez l'appairage depuis le PC, puis rouvrez-moi. Rien n'est perdu : votre clé et vos réglages sont gardés sur le serveur.</p>`),
      dock: () => (S.host && has("retryServer") ? btn("retry-server", "Réessayer", { cls: "ob-btn yes wide" }) : "") + backLink() },
    a1: {
      say: () => [`Bonjour, je suis ${esc(S.name)}.`, "Je vis sur ce téléphone. Certaines choses partent quand même ailleurs. Les voici."],
      block: () => `<div class="ob-split"><div><h3>Reste sur ce téléphone</h3><ul><li>Votre voix et son empreinte</li><li>Le mot d'éveil</li><li>Vos réglages</li></ul></div>
        <div><h3>Part chez le service qui me fait réfléchir (vous le choisissez juste après)</h3><ul><li>Vos demandes</li><li>Le texte de l'écran, quand je le lis</li><li>Les messages que je résume pour vous</li></ul></div></div>
        <p class="ob-say">Vous m'appelez « ${esc(wakeText())} ».</p>${btn("name-open", "Changer de nom", { cls: "ob-link" })}`,
      dock: () => goBtn() + backLink() },
    a2: {
      say: () => ["Pour réfléchir, j'ai besoin d'un service.", "Choisissez-en un. Collez sa clé. Je vérifie qu'elle marche."],
      block: providerBlock,
      dock: () => btn("next", "Continuer", { cls: "ob-btn yes wide", dis: S.busy || !KEY_PASS.includes(S.keyCode) }) + btn("later-key", "Je reviens plus tard", { cls: "ob-link" }) },
    a3: {
      say: () => ["Pour vous entendre, il me faut le micro."],
      block: listenBlock,
      dock: () => (S.reduced ? `<p class="ob-why">Votre choix d'avant est gardé.</p>` : "") + (accessGate() ? "" : `<p class="ob-why">Le micro et les notifications sont nécessaires pour continuer.</p>`) + btn("next", "Continuer", { cls: "ob-btn yes wide", dis: S.busy || !accessGate() })
        + (S.reduced ? btn("not-now", "Pas maintenant", { cls: "ob-link" }) : "") },
    trial: { say: () => (S.listen === "on_demand" ? ["Touchez le rond quand vous voulez me parler."]
        : [`Dites « ${esc(wakeText())} » pour essayer.`, `Dites seulement « ${esc(wakeText())} ». Je réponds par un bip.`]),
      block: trialBlock, dock: () => btn("go", "C'est parti", { cls: "ob-btn yes wide", dis: S.busy }) },
    ready: {
      say: () => ["Tout est déjà prêt."],
      block: () => `<ul class="ob-checks"><li><span class="ob-ck">${ICON_CHECK}</span>Nom : ${esc(wakeText())}</li><li><span class="ob-ck">${ICON_CHECK}</span>Cerveau : ${esc(prov() ? prov().name : "")}, clé valide</li><li><span class="ob-ck">${ICON_CHECK}</span>Micro et notifications : accordés</li></ul>`,
      dock: () => btn("pass", "Passer", { cls: "ob-btn yes wide", dis: S.busy }) + btn("review", "Revoir quand même", { cls: "ob-link" }) },
    name: {
      say: () => ["Comment voulez-vous m'appeler ?", "Touchez un nom, ou tapez le vôtre."],
      block: () => {
        const list = ["Jarvis"].concat(S.names).map((n) => chip("name", n, esc(n), S.name === n)).join("");
        const typed = `<div><label for="ob-name">Un autre nom</label><div class="ob-inrow"><input id="ob-name" class="ob-field" data-in="nameTyped" data-k="in-name" maxlength="20" autocomplete="off" spellcheck="false" value="${esc(S.nameTyped)}">${btn("name-typed", "Prendre")}</div>${S.nameErr ? `<p class="ob-fielderr">${esc(S.nameErr)}</p>` : ""}</div>`;
        const old = !isJarvis() && !has("startEnroll") ? `<p class="ob-bad">Cette version de l'app ne sait apprendre que « Jarvis ». Mettez l'app à jour pour un autre nom.</p>` : "";
        return `<div class="ob-chips">${list}</div>${typed}${old}`;
      },
      dock: () => btn("name-next", "Continuer", { cls: "ob-btn yes wide", dis: !S.name || (!isJarvis() && !has("startEnroll")) }) + btn("name-back", "Garder le nom actuel", { cls: "ob-link" }) },
    wake: {
      say: () => [`« ${esc(S.name)} », c'est noté.`, `Vous direz « Hey ${esc(S.name)} », ou seulement « ${esc(S.name)} » ?`],
      block: () => `<div class="ob-chips">${chip("wake", "hey", "« Hey " + esc(S.name) + " »", S.wakeForm === "hey")}${chip("wake", "nom", "« " + esc(S.name) + " »", S.wakeForm === "nom")}</div>`,
      dock: () => btn("wake-next", "Continuer", { cls: "ob-btn yes wide" }) },
    enroll: { say: () => enrollSay(), block: enrollBlock, dock: enrollDock },
  };
  function accessGate() { return !S.access || accessOk(S.access); }
  function listenBlock() {
    const list = `<div class="ob-opts" role="radiogroup" aria-label="Mode d'écoute">${LISTEN.map((l) => opt("listen", l.id, l.name, "", S.listen === l.id)).join("")}</div>`;
    const lead = `<p class="ob-muted">Je garde le micro ouvert pour entendre « ${esc(wakeText())} ». Le petit point vert reste allumé.</p>`;
    const text = `<p class="ob-muted">Android va vous demander le micro, puis les notifications. Acceptez les deux : sans les notifications, Android me coupe.</p>`;
    const rows = S.access ? `<div class="ob-perms">${accessRow("mic", "Micro", S.access.mic)}${accessRow("post_notifications", "Notifications de l'app", S.access.post_notifications)}</div>`
      : `<p class="ob-muted">Cette version de l'app ne dit pas si le micro est accordé. Vous le vérifierez dans les réglages, rubrique Connexions.</p>`;
    return lead + list + text + rows;
  }

  // ---------- Mon cerveau : la clé ne vit que dans le champ, le temps de l'envoyer ----------
  function keyText() {
    if (S.testing) return `<p class="ob-muted" id="ob-keyres" data-live>J'essaie la clé…</p>`;
    if (!S.keyCode) return `<p class="ob-muted" id="ob-keyres" data-live></p>`;
    const p = prov(), text = (KEY_STATES[S.keyCode] || KEY_STATES.network).replace("{p}", p ? p.name : "le service");
    return `<p class="${S.keyCode === "ok" ? "ob-ok" : KEY_PASS.includes(S.keyCode) ? "ob-muted" : "ob-bad"}" id="ob-keyres" data-live>${esc(text)}</p>`;
  }
  function providerBlock() {
    const help = `<p class="ob-muted">Pas encore de clé ? Il faut créer un compte chez le service, souvent avec un paiement. Comptez une dizaine de minutes. Je garde votre place.</p>`;
    const warn = `<p class="ob-warn"><strong>Chaque fournisseur facture à l'usage sur votre propre carte. Fixez une limite de dépense chez lui. ${esc(S.name)} consomme davantage quand il agit sur l'écran ou que le copilote est actif.</strong></p>`;
    const list = `<div class="ob-opts" role="radiogroup" aria-label="Fournisseur">${PROVIDERS.map((p) => opt("provider", p.id, esc(p.name),
      (p.id === S.recommended ? "<em>Conseillé pour commencer</em> · " : "") + esc(p.line) + (S.hasKeys[p.id] ? " · clé déjà enregistrée" : ""), S.provider === p.id)).join("")}</div>`;
    const p = prov();
    if (!p) return help + warn + list;
    const custom = p.id === "custom", label = custom ? "ce service" : p.name;
    const ep = custom ? `<div><label for="ob-ep">Adresse du service</label><input id="ob-ep" class="ob-field" data-in="endpoint" data-k="in-ep" autocomplete="off" spellcheck="false" placeholder="https://… (se termine en général par /v1)" value="${esc(S.endpoint)}"><p class="ob-fielderr" id="ob-eperr"${epBad() ? "" : " hidden"}>L'adresse doit commencer par https://</p></div>
      <div><label for="ob-model">Nom du modèle</label><input id="ob-model" class="ob-field" data-in="model" data-k="in-model" autocomplete="off" spellcheck="false" value="${esc(S.model)}"></div>` : "";
    const page = custom ? "" : `<a class="ob-link" href="${esc(p.page)}" target="_blank" rel="noopener noreferrer" data-k="keypage">Où trouver ma clé</a>`;
    const saved = S.hasKeys[p.id] ? `<p class="ob-muted">Une clé est déjà enregistrée : « Essayer la clé » l'essaie si le champ reste vide.</p>` : "";
    const sent = `<p class="ob-muted">Part chez ${esc(label)} : vos demandes, le texte de l'écran lu, les messages résumés par le copilote. Pays : ${esc(p.country)}.</p>`;
    const key = `<div><label for="ob-key">Clé de ${esc(label)}</label><div class="ob-inrow"><input id="ob-key" class="ob-field" type="password" data-in="key" data-k="in-key" data-p="${esc(p.id)}"${S.hasKeys[p.id] ? ' placeholder="Clé enregistrée"' : ""} autocomplete="off" autocapitalize="off" spellcheck="false">${btn("try", S.testing ? "Essai…" : "Essayer la clé", { dis: S.testing })}</div></div>`;
    const fix = S.keyCode && !KEY_PASS.includes(S.keyCode) && S.keyCode !== "no_key" ? btn("fix", "Corriger", { cls: "ob-btn" }) : "";
    return `${help}${warn}${list}${ep}${key}${keyText()}${fix}${page}${saved}${sent}`;
  }
  const epBad = () => { const v = S.endpoint.trim().toLowerCase(); return !!v && !HTTPS_RE.test(v) && !"https://".startsWith(v); };
  async function tryKey() {
    const p = prov(), field = $("#ob-key");
    if (!p || S.testing) return;
    // Une clé tapée pour un autre fournisseur n'est jamais envoyée à celui-ci (spec §3.1) : elle est jetée.
    let key = field && field.dataset.p === p.id ? field.value.trim() : "";
    if (field) field.value = "";   // la clé ne reste jamais dans la page après l'envoi
    const custom = p.id === "custom", base = S.endpoint.trim();
    if (custom && (!HTTPS_RE.test(base) || !S.model.trim())) { key = ""; set({ err: "Pour « Autre », il faut une adresse https et un nom de modèle." }); render(false); return; }
    if (!key && !S.hasKeys[p.id]) { set({ keyCode: "no_key", err: "" }); render(false); return; }
    set({ testing: true, keyCode: null, err: "" }); render(false);
    try {
      if (custom && base.replace(/\/+$/, "") !== String(S.settings.llm_base_url || "")) await save({ llm_base_url: base });
      if (key) {
        const body = custom ? { provider: p.id, key, base_url: base } : { provider: p.id, key };
        key = "";
        const saved = ctx.api("/api/llm/key", body);
        body.key = "";
        const answer = await saved;
        if (!answer || answer.error) throw new Error(answer && answer.error ? String(answer.error) : "Clé refusée par le moteur.");
        set({ hasKeys: Object.assign({}, S.hasKeys, { [p.id]: answer.has_key === true }) });
      }
      const test = await ctx.api("/api/llm/test", custom ? { provider: p.id, model: S.model.trim() } : { provider: p.id });
      if (!test || test.error) throw new Error(test && test.error ? String(test.error) : "Essai impossible.");
      set({ testing: false, keyCode: test.ok === true ? "ok" : String(test.code || "network") });
    } catch (error) { set({ testing: false, keyCode: null, err: errText(error) }); }
    render(false);
  }
  function providerPatch() {
    const p = prov(), patch = { llm_provider: p.id };
    if (p.id === "custom") patch.llm_model = S.model.trim();
    else if (p.id !== S.settings.llm_provider) patch.llm_model = p.model;   // un modèle propre au fournisseur, jamais celui d'un autre
    return patch;
  }

