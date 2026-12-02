  renderWelcome();
  renderWakeTexts();
  setupNativeBox();
  renderCategories();
  renderSummaries();
  renderAction();
  setNames({ app: readAppName() });
  if (!pairKey) add("msg error", unpaired()); else { poll(); loadName(); }

  // --- accueil (lot 4, P1) : crochet vers window.jarvisOnboarding (bloc plus haut). Sans lui, la page est celle d'avant.
  const OB_WAIT_MS = 3000;
  const onboarding = window.jarvisOnboarding && typeof window.jarvisOnboarding.attach === "function"
    ? window.jarvisOnboarding.attach({
      api, nativeCall, nativeJson,
      hasMethod: (name) => !!native && typeof native[name] === "function",
      paintOrb: orbView.paintWith,
      display: () => Object.assign({}, display),
      // Même chemin que les boutons de Réglages > Apparence (localStorage jarvisTheme / jarvisOrb, rond et couleurs).
      setDisplay: (name, value) => {
        const radio = document.querySelector('#sheet input[name="' + name + '"][value="' + value + '"]');
        if (radio && typeof radio.onchange === "function") { radio.checked = true; radio.onchange(); }
      },
      onClosed: (info) => {
        orbView.wake(); renderWakeTexts(); renderSummaries(); loadName();
        if (info && info.ready) add("msg jarvis", "Je suis prêt. Dites « " + info.wake + " », ou écrivez-moi.");   // bulle locale, non dite
        refreshIntro("open");
      },
    })
    : null;
  if (onboarding) {
    // Les rappels de l'app vont d'abord à la page, comme avant, puis à l'accueil.
    for (const name of ["onAudioLevel", "onPhoneAccess", "onEnrollStep", "onEnrollDone", "onVoicesChanged", "onSpeechState"]) {
      const base = window.jarvisNative[name];
      window.jarvisNative[name] = (...args) => { base(...args); onboarding.notify(name, args); };
    }
    $("replay-row").hidden = false; $("replay-hint").hidden = false;
    $("replay-onboarding").onclick = async () => {
      $("replay-onboarding").disabled = true;
      const opened = await onboarding.replay();
      $("replay-onboarding").disabled = false;
      if (opened) closeSheet(); else add("msg error", "Accueil indisponible : le moteur ne répond pas ou ne le connaît pas encore.");
    };
    // L'écran principal reste masqué tant que l'on ne sait pas si l'accueil doit s'ouvrir (au plus OB_WAIT_MS).
    document.body.classList.add("ob-wait");
    const reveal = () => document.body.classList.remove("ob-wait");
    const waitCap = setTimeout(reveal, OB_WAIT_MS);
    onboarding.check().finally(() => { clearTimeout(waitCap); reveal(); if (!onboarding.isOpen()) refreshIntro("open"); });
  }
