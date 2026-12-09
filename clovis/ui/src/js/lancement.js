  renderWelcome();
  renderWakeTexts();
  setupNativeBox();
  renderCategories();
  renderSummaries();
  renderAction();
  if (typeof uxWireInteractions === "function") uxWireInteractions();
  setNames({ app: readAppName() });
  if (!pairKey) add("msg error", unpaired()); else { poll(); loadName(); if (typeof topoBriefLoad === "function") topoBriefLoad(); }

  // --- accueil (lot 4, P1) : crochet vers window.clovisOnboarding (bloc plus haut). Sans lui, la page est celle d'avant.
  const OB_WAIT_MS = 3000;
  const onboarding = window.clovisOnboarding && typeof window.clovisOnboarding.attach === "function"
    ? window.clovisOnboarding.attach({
      api, nativeCall, nativeJson,
      hasMethod: (name) => !!native && typeof native[name] === "function",
      paintOrb: orbView.paintWith,
      display: () => Object.assign({}, display),
      // Même chemin que les boutons de Réglages > Apparence (localStorage clovisTheme / clovisOrb, rond et couleurs).
      setDisplay: (name, value) => {
        const radio = document.querySelector('#sheet input[name="' + name + '"][value="' + value + '"]');
        if (radio && typeof radio.onchange === "function") { radio.checked = true; radio.onchange(); }
      },
      onClosed: (info) => {
        orbView.wake(); renderWakeTexts(); renderSummaries(); loadName();
        if (info && info.ready) add("msg clovis", t("msg_ready", { wake: info.wake }));   // bulle locale, non dite
        refreshIntro("open");
      },
    })
    : null;
  if (onboarding) {
    // Les rappels de l'app vont d'abord à la page, comme avant, puis à l'accueil.
    for (const name of ["onAudioLevel", "onPhoneAccess", "onEnrollStep", "onEnrollDone", "onVoicesChanged", "onSpeechState"]) {
      const base = window.clovisNative[name];
      window.clovisNative[name] = (...args) => { base(...args); onboarding.notify(name, args); };
    }
    if (window.clovisNative.onAmbientNoise) {
      const baseAmbient = window.clovisNative.onAmbientNoise;
      window.clovisNative.onAmbientNoise = (...args) => { baseAmbient(...args); onboarding.notify("onAmbientNoise", args); };
    }
    $("replay-row").hidden = false; $("replay-hint").hidden = false;
    $("replay-onboarding").onclick = async () => {
      $("replay-onboarding").disabled = true;
      const opened = await onboarding.replay();
      $("replay-onboarding").disabled = false;
      if (opened) closeSheet(); else add("msg error", t("err_welcome_unavailable"));
    };
    // L'écran principal reste masqué tant que l'on ne sait pas si l'accueil doit s'ouvrir (au plus OB_WAIT_MS).
    document.body.classList.add("ob-wait");
    const reveal = () => document.body.classList.remove("ob-wait");
    const waitCap = setTimeout(reveal, OB_WAIT_MS);
    onboarding.check().finally(() => { clearTimeout(waitCap); reveal(); if (!onboarding.isOpen()) refreshIntro("open"); });
  }
