  // --- 2.14 : Google Home & TV Cast (100 % gratuit, Wi-Fi local)
  let homeCastTicket = 0;

  function renderHomeCastDevices(devices) {
    const list = $("home-cast-list");
    if (!list || typeof list.replaceChildren !== "function") return;
    if (!Array.isArray(devices) || devices.length === 0) {
      list.replaceChildren(el("div", "hint", t("home_cast_none")));
      return;
    }
    const rows = devices.map((dev) => {
      const box = el("div", "perm");
      const top = el("div", "perm-top");
      const name = String(dev.name || dev.host || "Cast");
      const src = dev.source === "manual" ? t("home_cast_src_manual") : t("home_cast_src_wifi");
      top.append(el("span", "perm-name", name), el("span", "perm-state", src));
      box.appendChild(top);
      const sub = [dev.model, dev.host ? `${dev.host}:${dev.port || 8009}` : ""].filter(Boolean).join(" — ");
      if (sub) box.appendChild(el("div", "hint", sub));
      return box;
    });
    list.replaceChildren(...rows);
  }

  async function homeCastLoad() {
    const box = $("home-cast-box");
    if (!box) return;
    const ticket = ++homeCastTicket;
    let data = null;
    try { data = await api("/api/home/cast/devices"); } catch (e) { data = null; }
    if (ticket !== homeCastTicket) return;
    if (!data || typeof data.enabled !== "boolean") { box.hidden = true; return; }
    box.hidden = false;
    const toggle = $("home-cast-on");
    if (toggle) toggle.checked = data.enabled === true;
    const status = $("home-cast-status");
    if (status) status.textContent = data.enabled ? t("home_cast_state_on") : t("home_cast_state_off");
    const manual = $("home-cast-manual");
    if (manual && typeof data.manual === "string") manual.value = data.manual;
    renderHomeCastDevices(data.devices || []);
  }

  if ($("home-cast-on")) {
    $("home-cast-on").onchange = async () => {
      const on = $("home-cast-on").checked === true;
      try {
        await api("/api/config", { home_mode: on ? "on" : "off" });
        if (typeof serverSettings === "object" && serverSettings) serverSettings.home_mode = on ? "on" : "off";
        homeCastLoad();
      } catch (e) {
        homeCastLoad();
      }
    };
  }

  if ($("home-cast-scan")) {
    $("home-cast-scan").onclick = async () => {
      const btn = $("home-cast-scan");
      const status = $("home-cast-status");
      btn.disabled = true;
      if (status) status.textContent = t("home_cast_scanning");
      if (window.ClovisNative && typeof window.ClovisNative.scanCastDevices === "function") {
        try { window.ClovisNative.scanCastDevices(); } catch (e) {}
      }
      let data = null;
      try { data = await api("/api/home/cast/scan", {}); } catch (e) { data = null; }
      if (window.ClovisNative && typeof window.ClovisNative.scanCastDevices === "function") {
        setTimeout(homeCastLoad, 3800);
      } else {
        homeCastLoad();
      }
      if (data && Array.isArray(data.devices) && data.devices.length > 0) renderHomeCastDevices(data.devices);
      btn.disabled = false;
    };
  }

  if ($("home-cast-manual-toggle")) {
    $("home-cast-manual-toggle").onclick = () => {
      const wrap = $("home-cast-manual-wrap");
      if (wrap) wrap.hidden = !wrap.hidden;
    };
  }

  if ($("home-cast-save")) {
    $("home-cast-save").onclick = async () => {
      const btn = $("home-cast-save");
      const input = $("home-cast-manual");
      if (!input) return;
      btn.disabled = true;
      try {
        await api("/api/config", { home_cast_manual: input.value.trim() });
        if (typeof uxToast === "function") uxToast(t("ux_saved"));
        if (typeof uxBuzz === "function") uxBuzz(8);
        homeCastLoad();
      } catch (e) {}
      btn.disabled = false;
    };
  }
