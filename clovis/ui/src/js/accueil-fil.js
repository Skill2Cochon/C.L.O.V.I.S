  // --- zone de saisie : le champ grandit avec le texte (jusqu'à environ 5 lignes, puis défile)
  function autoGrow() {
    input.style.height = "auto";
    input.style.height = Math.min(input.scrollHeight, 148) + "px";
  }
  // --- accueil (fil vide) : salut selon l'heure et demandes à toucher ; « … » = texte à compléter avant l'envoi
  const SUGGESTIONS = [t("sugg_notifs"), t("sugg_whatsapp"), t("sugg_sms"), t("sugg_call")];
  function renderWelcome() {
    const hour = new Date().getHours();
    $("greeting").textContent = (hour >= 18 || hour < 5 ? t("greeting_evening") : t("greeting_day"));
    const box = $("suggestions");
    box.replaceChildren();
    for (const text of SUGGESTIONS) {
      const button = el("button", "sugg", text);
      button.onclick = () => {
        if (!text.endsWith("…")) { send(text, { fromUser: true }); return; }
        input.value = text.slice(0, -1); autoGrow(); renderAction(); input.focus();
      };
      box.appendChild(button);
    }
  }

  // listen:begin
