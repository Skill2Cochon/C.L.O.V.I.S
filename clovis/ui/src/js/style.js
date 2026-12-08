  // Mon style d'écriture (1.63) : le portrait s'apprend seul (SMS envoyés, textes dictés) ; la page le montre en lecture
  // seule. Deux contrôles : « Écrire à ma façon » et « Tout oublier » (deux appuis). Le serveur ne rend jamais un SMS
  // lu ni un nom : seulement les lignes du portrait, le nombre de textes et la date.
  const STYLE_REGISTERS = [["pro", "Pro"], ["prive", t("u7_031")], ["ami", t("u7_032")], ["amour", t("u7_033")], ["inconnu", t("u7_034")]];
  let styleTicket = 0, styleForgetArmed = false;
  function styleUpdated(at) {
    const when = clockLabel(at);
    if (typeof lang === "string" && lang !== "fr") {
      return t("u7_035") + (when.indexOf(" at ") < 0 ? t("time_at") : t("time_on")) + when;
    }
    return t("u7_035") + (when.indexOf(" à ") < 0 ? "à " : "le ") + when;
  }
  function buildStyleCard(label, portrait) {
    const card = el("div", "perm"), top = el("div", "perm-top");
    top.appendChild(el("span", "perm-name", label));
    const state = el("span", "perm-state");
    state.textContent = t("u7_036") + portrait.n + t("u7_037");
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
    if (data.general) cards.push(buildStyleCard(t("u7_038"), data.general));
    else if (data.style_off) cards.push(el("div", "hint", t("u7_039")));
    else if (need > 0 && total < need) cards.push(el("div", "hint", t("u7_040") + total + (total > 1 ? t("u7_037") : t("u7_041")) + t("count_of") + need + "."));
    else cards.push(el("div", "hint", t("u7_042")));
    let missing = false;
    for (const [id, label] of STYLE_REGISTERS) {
      if (found[id]) cards.push(buildStyleCard(label, found[id])); else missing = true;
    }
    if (missing) cards.push(el("div", "hint", t("u7_043")));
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
    if (!data || data.error) { showError($("style-error"), t("u7_044")); return; }
    showError($("style-error"), "");
    box.replaceChildren(...styleCards({ ...data, style_off: serverSettings.style_mode === "off" }));
  }
  $("style-on").onchange = async () => {
    const toggle = $("style-on"), wanted = toggle.checked;
    showError($("style-error"), "");
    try { await writeSetting({ where: "server", key: "style_mode" }, wanted ? "exemples" : "off"); }
    catch (error) { toggle.checked = !wanted; showError($("style-error"), t("u7_045")); }
  };
  $("style-forget").onclick = async () => {
    const button = $("style-forget");
    if (!styleForgetArmed) {
      styleForgetArmed = true; button.textContent = t("u7_046");
      setTimeout(() => { if (styleForgetArmed) { styleForgetArmed = false; button.textContent = t("set_style_forget"); } }, 6000);
      return;
    }
    styleForgetArmed = false; button.textContent = t("set_style_forget");
    showError($("style-error"), "");
    try {
      const out = await api("/api/style/forget", {});
      if (!out || out.error) throw new Error("refused");
      await renderStyleExamples();
      showError($("style-error"), t("u7_047"));
    } catch (error) { showError($("style-error"), t("u7_048")); }
  };

