  // --- zone de saisie : le champ grandit avec le texte (jusqu'à environ 5 lignes, puis défile)
  function autoGrow() {
    input.style.height = "auto";
    input.style.height = Math.min(input.scrollHeight, 148) + "px";
  }
  // --- accueil (fil vide) : salut selon l'heure, ciel du Nid, pastille compagnon interactive et suggestions à toucher
  const SUGGESTIONS = [t("sugg_notifs"), t("sugg_whatsapp"), t("sugg_sms"), t("sugg_call")];
  let compPetTimer = 0;
  function companionTod(hour) {
    return hour >= 6 && hour < 12 ? "morning" : hour >= 12 && hour < 18 ? "day" : hour >= 18 && hour < 23 ? "evening" : "night";
  }
  function ensureCompanionPill() {
    let pill = $("orb-wrap").querySelector(".comp-pill");
    if (!pill) {
      pill = document.createElement("button");
      pill.type = "button";
      pill.className = "comp-pill";
      pill.onclick = () => {
        if (typeof uxBuzz === "function") uxBuzz(10);
        if (orbView && orbView.flashMood) orbView.flashMood("love", 1800);
        pill.classList.add("pet");
        pill.textContent = t("comp_pet_react");
        clearTimeout(compPetTimer);
        compPetTimer = setTimeout(() => { pill.classList.remove("pet"); updateCompanionMood(orb.className || ""); }, 1800);
      };
      $("orb-wrap").prepend(pill);
    }
    return pill;
  }
  function updateCompanionMood(mode) {
    const pill = ensureCompanionPill();
    if (pill.classList.contains("pet")) return;
    const hour = new Date().getHours();
    document.body.dataset.tod = companionTod(hour);
    const busy = mode === "listening" || mode === "thinking" || mode === "speaking";
    pill.classList.toggle("busy", busy);
    pill.textContent = mode === "listening" ? t("comp_mood_listen")
      : mode === "thinking" ? t("comp_mood_think")
      : (hour >= 23 || hour < 6) && !busy ? t("comp_mood_sleep")
      : t("comp_mood_ready");
  }
  function renderWelcome() {
    const hour = new Date().getHours();
    document.body.dataset.tod = companionTod(hour);
    updateCompanionMood(orb.className || "");
    $("greeting").textContent = (hour >= 18 || hour < 5 ? t("greeting_evening") : t("greeting_day"));
    const box = $("suggestions");
    box.replaceChildren();
    const items = typeof uxPredictiveSuggestions === "function"
      ? uxPredictiveSuggestions()
      : SUGGESTIONS.map((text) => ({ text, habit: false }));
    for (const item of items) {
      const text = item.text;
      const button = el("button", item.habit ? "sugg habit" : "sugg", item.habit ? "★ " + text : text);
      button.onclick = () => {
        if (typeof uxBuzz === "function") uxBuzz(8);
        if (!text.endsWith("…")) { send(text, { fromUser: true }); return; }
        input.value = text.slice(0, -1); autoGrow(); renderAction(); input.focus();
      };
      box.appendChild(button);
    }
    if (typeof uxRefreshSmartBanner === "function") uxRefreshSmartBanner();
  }

  // listen:begin
