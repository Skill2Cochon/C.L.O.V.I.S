  async function poll() {
    try {
      const data = await api("/api/events?since=" + lastId);
      const received = performance.now();
      // Les identifiants repartent à 1 quand le serveur redémarre : le registre des lectures est alors périmé.
      if (Number.isInteger(data.last_id)) {
        if (data.last_id < lastId) { spokenIds.clear(); lastId = data.last_id; }
        nativeCall("noteServerLastId", data.last_id);
      }
      for (const event of data.events) { handle(event); lastId = event.id; }
      live = true;
      if (confirmId && data.awaiting === false) setConfirmPending("");
      if (data.confirm_mode) { confirmMode = data.confirm_mode; $("confirm-mode").disabled = false; }
      if (data.follow_up_mode) { followUpMode = data.follow_up_mode; $("follow-up-mode").disabled = false; }
      if (data.copilot) { copilotMode = data.copilot; $("opt-copilot").disabled = false; }
      document.body.classList.toggle("busy", data.busy);
      serverBusy = data.busy === true; offline = false;
      renderQueue(data.queue);
      renderAction();
      renderPower(data.power_saver);
      renderPending(data.copilot_ready);
      renderAudio(data.audio, received);   // 1.60 : mini-lecteur (champ absent d'un ancien serveur = barre masquée)
      if (typeof topoBriefSyncAudio === "function") topoBriefSyncAudio(data.audio, received);   // 2.10 : topo en cartes (même audio, même horloge)
      $("dot-key").className = "dot " + (data.has_key ? "on" : "off");
      $("dot-portal").className = "dot " + (data.has_portal ? "on" : "off");
      const screenHint = typeof data.screen_hint === "string" ? data.screen_hint.slice(0, 300) : "";
      $("dot-portal").title = (data.phone_backend === "app" ? t("u8_146") : t("u8_147")) + (screenHint ? " : " + screenHint : "");
      $("screen-hint").textContent = screenHint;
      $("screen-hint-box").hidden = !screenHint;
      link.screen = data.phone_backend === "app";
      link.key = !!data.has_key; link.portal = !!data.has_portal;
      if (typeof uxRefreshSmartBanner === "function") uxRefreshSmartBanner();
      setTimeout(poll, 150);
    } catch (error) {
      if (error.message === "unpaired") { add("msg error", unpaired()); return; }
      serverBusy = false; offline = true;
      setState("", t("state_name_stopped", { name: assistantName }));
      setTimeout(poll, 4000);
    }
  }

