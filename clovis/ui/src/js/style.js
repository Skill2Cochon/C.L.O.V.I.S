  // Mon style d'écriture (1.63) : le portrait s'apprend seul (SMS envoyés, textes dictés) ; la page le montre en lecture
  // seule. Deux contrôles : « Écrire à ma façon » et « Tout oublier » (deux appuis). Le serveur ne rend jamais un SMS
  // lu ni un nom : seulement les lignes du portrait, le nombre de textes et la date.
  const STYLE_REGISTERS = [["pro", "Pro"], ["prive", "Privé"], ["ami", "Ami"], ["amour", "Amour"], ["inconnu", "Inconnu"]];
  let styleTicket = 0, styleForgetArmed = false;
  function styleUpdated(at) {
    const when = clockLabel(at);
    return "Mis à jour " + (when.indexOf(" à ") < 0 ? "à " : "le ") + when;
  }
  function buildStyleCard(label, portrait) {
    const card = el("div", "perm"), top = el("div", "perm-top");
    top.appendChild(el("span", "perm-name", label));
    const state = el("span", "perm-state");
    state.textContent = "Appris sur " + portrait.n + " textes";
    top.appendChild(state); card.appendChild(top);
    for (const line of portrait.lines) { const row = el("div", "hint"); row.textContent = String(line); card.appendChild(row); }
    const stamp = el("div", "hint"); stamp.textContent = styleUpdated(Number(portrait.at) || 0); card.appendChild(stamp);
    return card;
  }
  // Cartes du bloc : d'abord « Ta façon d'écrire » (portrait général, nourri de tous les textes), puis seulement les
  // registres qui ont un portrait ; une ligne discrète pour les autres. Aucune carte vide.
  function styleCards(data) {
    const found = data.portraits || {}, need = Number(data.need) || 0, total = Number(data.total) || 0;
    const cards = [];
    if (data.general) cards.push(buildStyleCard("Ta façon d'écrire", data.general));
    else if (data.style_off) cards.push(el("div", "hint", "Je n'apprends pas ta façon d'écrire tant que « Écrire à ma façon » est coupé."));
    else if (need > 0 && total < need) cards.push(el("div", "hint", "J'apprends ta façon d'écrire. " + total + (total > 1 ? " textes" : " texte") + " sur " + need + "."));
    else cards.push(el("div", "hint", "Je prépare ton portrait. Reviens dans quelques minutes."));
    let missing = false;
    for (const [id, label] of STYLE_REGISTERS) {
      if (found[id]) cards.push(buildStyleCard(label, found[id])); else missing = true;
    }
    if (missing) cards.push(el("div", "hint", "Par type de relation (pro, privé, ami…) : j'affinerai quand j'aurai assez de textes par personne."));
    return cards;
  }
  async function renderStyleExamples() {
    const box = $("style-box");
    $("grp-style").hidden = !(serverSettings && serverSettings.style_mode !== undefined);
    if ($("grp-style").hidden) { box.replaceChildren(); return; }
    $("style-on").checked = serverSettings.style_mode !== "off";
    const ticket = ++styleTicket;
    let data;
    try { data = await api("/api/style"); } catch (error) { data = null; }
    if (ticket !== styleTicket) return;
    if (!data || data.error) { showError($("style-error"), "Le serveur ne répond pas. Réessaie dans un moment."); return; }
    showError($("style-error"), "");
    box.replaceChildren(...styleCards({ ...data, style_off: serverSettings.style_mode === "off" }));
  }
  $("style-on").onchange = async () => {
    const toggle = $("style-on"), wanted = toggle.checked;
    showError($("style-error"), "");
    try { await writeSetting({ where: "server", key: "style_mode" }, wanted ? "exemples" : "off"); }
    catch (error) { toggle.checked = !wanted; showError($("style-error"), "Le réglage n'a pas pu être enregistré."); }
  };
  $("style-forget").onclick = async () => {
    const button = $("style-forget");
    if (!styleForgetArmed) {
      styleForgetArmed = true; button.textContent = "Confirmer : tout oublier";
      setTimeout(() => { if (styleForgetArmed) { styleForgetArmed = false; button.textContent = "Tout oublier"; } }, 6000);
      return;
    }
    styleForgetArmed = false; button.textContent = "Tout oublier";
    showError($("style-error"), "");
    try {
      const out = await api("/api/style/forget", {});
      if (!out || out.error) throw new Error("refused");
      await renderStyleExamples();
      showError($("style-error"), "Tout est oublié.");
    } catch (error) { showError($("style-error"), "L'effacement n'a pas pu se faire."); }
  };

