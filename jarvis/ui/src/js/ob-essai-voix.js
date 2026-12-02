  // ---------- essai « Hey Jarvis » : jamais bloquant ----------
  function voiceprintMissing() { const v = has("getVoiceprint") ? nativeJson("getVoiceprint", null) : null; return !!v && v.enrolled === false; }
  function trialBlock() {
    const t = S.trial;
    const ring = `<div class="ob-rond${t.heard ? " heard" : ""}" role="img" aria-label="${S.listen === "on_demand" ? "Le rond de l'écran principal" : "Rond d'écoute"}"><i></i></div>`;
    if (S.listen === "on_demand") return ring;
    const state = t.heard ? `<p class="ob-ok" data-live>Je vous ai entendu.</p>` : t.over ? `<p class="ob-muted" data-live>Vous pourrez essayer plus tard.</p>` : "";
    const voice = t.noprint ? `<div class="ob-pcard"><p class="ob-ph">Je ne connais pas encore votre voix : je risque de ne pas vous entendre.</p><div class="ob-row">${btn("enroll-voice", "Apprendre ma voix")}</div></div>` : "";
    return ring + state + voice;
  }
  async function setLock(on) {
    clearInterval(lockTimer); lockTimer = 0;
    if (on) lockTimer = setInterval(() => { if (S && S.open && S.screen === "trial" && document.visibilityState === "visible") ctx.api("/api/onboarding/trial", { on: true }).catch(() => null); }, LOCK_MS);
    if (on) ctx.api("/api/onboarding/trial", { on: true }).catch(() => null);
    else if (S && S.lockOn) await ctx.api("/api/onboarding/trial", { on: false }).catch(() => null);
    set({ lockOn: on });
  }
  function startTrial() {
    set({ screen: "trial", trial: { heard: false, over: false, noprint: voiceprintMissing() }, err: "" });
    if (S.listen !== "on_demand") {
      setLock(true);
      later(() => { const w = has("getWakeState") ? nativeJson("getWakeState", null) : null; if (S.screen === "trial" && w && w.running === false) { set({ trial: Object.assign({}, S.trial, { over: true }) }); render(false); } }, WAKE_CHECK_MS);
      later(() => { if (S.screen === "trial" && !S.trial.heard) { set({ trial: Object.assign({}, S.trial, { over: true }) }); render(false); } }, TRIAL_MS);
    }
    render(true);
  }
  function leaveTrial() { if (S && S.screen === "trial") { swallowUntil = Date.now() + DROP_MS; setLock(false); } }
  // La page jette ce qui est dit après le mot d'éveil pendant l'essai et 5 s après sa fermeture.
  function swallowSpeech() { return !!(S && S.open && S.screen === "trial") || Date.now() < swallowUntil; }

  // ---------- apprentissage de la voix (startEnroll / enrollRecord / enrollFinish / enrollResult) ----------
  const freshEnroll = () => ({ phase: "idle", clips: 0, alone: 0, left: READING_S, msg: "", line: "", weak: false });
  function aloneSupported() {
    if (S.wakeForm !== "hey" || !has("enrollRecord") || !has("getAppSettings")) return false;
    const app = nativeJson("getAppSettings", null);
    return !!app && typeof app.enroll_alone_call === "string" && app.enroll_alone_call !== "";
  }
  function enrollSay() {
    return [`Apprenons votre voix : dites « ${esc(wakeText())} » huit fois, puis lisez un court texte.`, "Je vérifie ensuite que je reconnais bien ce nom, et que je ne me réveille pas pendant la lecture."];
  }
  function enrollBlock() {
    const e = S.enroll;
    const ticks = `<div class="ob-ticks" aria-hidden="true">${Array.from({ length: WORDS }, (_, i) => `<i class="${i < e.clips ? "on" : ""}"></i>`).join("")}</div>`;
    const msg = e.msg ? `<p class="ob-bad">${esc(e.msg)}</p>` : "";
    if (e.phase === "word") return `${ticks}<p class="ob-muted" data-live="${S.wakeForm === "hey" ? "Dites l'appel entier, huit fois." : "Dites le nom, huit fois."}">Dites « ${esc(wakeText())} »… ${e.clips} sur ${WORDS}</p>${msg}`;
    if (e.phase === "alone") return `${ticks}<p class="ob-muted" data-live="Dites le nom tout seul, trois fois, sans Hey.">Maintenant dites « ${esc(S.name)} » tout seul, ${ALONE} fois. J'apprends à ne pas me réveiller sans le « Hey ».</p><p class="ob-muted">Sans le Hey : ${Math.min(ALONE, e.alone + 1)}/${ALONE}</p>${msg}`;
    if (e.phase === "reading") return `${ticks}<p class="ob-passage">${PASSAGE}</p><p class="ob-muted" data-live="Lisez le texte à voix haute.">Lisez à voix haute. Encore ${e.left} s.</p>`;
    if (e.phase === "finishing") return `${ticks}<p class="ob-muted" data-live>Je vérifie…</p>`;
    if (e.phase === "done") return `${ticks}<p class="ob-ok" data-live>${esc(e.line)}</p>${e.weak ? `<p class="ob-muted">Avec votre voix, je distingue mal « Hey ${esc(S.name)} » de « ${esc(S.name)} » seul : je peux me réveiller sur « ${esc(S.name)} » seul.</p>` : ""}`;
    if (e.phase === "fail") return `${ticks}<p class="ob-bad" data-live>${S.back === "a1" && !isJarvis() ? "Je ne vous ai pas assez bien entendu. On recommence, ou on garde Jarvis ?" : esc(e.line)}</p>${S.back === "a1" && !isJarvis() ? `<p class="ob-muted">${esc(e.line)}</p>` : ""}`;
    if (e.phase === "paused") return `${ticks}${msg}`;
    return ticks + (!has("startEnroll") && !has("enrollStart") ? `<p class="ob-muted">Cette version de l'app ne sait pas apprendre une voix ici.</p>` : "");
  }
  function enrollDock() {
    const ph = S.enroll.phase, naming = S.back === "a1" && !isJarvis();
    if (ph === "done") return goBtn();
    if (ph === "fail") return `<div class="ob-row">${btn("enroll-start", "Recommencer")}${naming ? btn("keep-jarvis", "Garder Jarvis", { cls: "ob-btn yes" }) : btn("enroll-back", "Plus tard", { cls: "ob-btn yes" })}</div>`;
    if (ph === "paused") return `<div class="ob-row">${btn("enroll-start", "Recommencer")}${btn("enroll-resume", "Reprendre", { cls: "ob-btn yes" })}</div>`;
    if (["word", "alone", "reading", "finishing"].includes(ph)) return btn("enroll-back", "Arrêter", { cls: "ob-link" });
    const can = has("startEnroll") || (isJarvis() && has("enrollStart"));
    return `<div class="ob-row">${btn("enroll-back", "Plus tard")}${can ? btn("enroll-start", "Commencer", { cls: "ob-btn yes" }) : ""}</div>`;
  }
  function enrollStart() {
    clearTimers();
    let started = false;
    if (has("startEnroll")) started = nativeCall("startEnroll", S.name) === true;
    else if (isJarvis() && has("enrollStart")) { nativeCall("setEnrollTarget", "wake"); nativeCall("enrollStart"); started = true; }
    if (!started) { set({ enroll: Object.assign(freshEnroll(), { phase: "fail", line: "L'app n'a pas pu démarrer l'apprentissage (une séance est peut-être déjà en cours)." }) }); render(false); return; }
    set({ enroll: Object.assign(freshEnroll(), { phase: "word" }) });
    render(false);
    later(() => recordNext(), 600);
  }
  function recordNext() {
    const e = S.enroll;
    if (e.phase === "word") nativeCall("enrollRecord", "word");
    else if (e.phase === "alone") nativeCall("enrollRecord", "alone");
    else if (e.phase === "reading") {
      nativeCall("enrollRecord", "speech");
      const tick = setInterval(() => {
        if (S.enroll.phase !== "reading" || S.enroll.left <= 1) { clearInterval(tick); return; }
        set({ enroll: Object.assign({}, S.enroll, { left: S.enroll.left - 1 }) }); render(false);
      }, 1000);
      timers = timers.concat(tick);
    }
  }
  function onEnrollStep(info) {
    const e = S.enroll;
    if (!info || (e.phase !== "word" && e.phase !== "alone" && e.phase !== "reading")) return;
    if (!info.ok && e.phase === "alone" && e.alone === 0 && /rien n'a été enregistré/.test(String(info.message || ""))) {
      set({ enroll: Object.assign({}, e, { phase: "reading", left: READING_S, msg: "" }) }); render(false); later(recordNext, 400); return;
    }
    if (!info.ok) { clearTimers(); set({ enroll: Object.assign({}, e, { phase: "paused", resume: e.phase, msg: String(info.message || "Enregistrement refusé.") }) }); render(false); return; }
    if (e.phase === "word") {
      const clips = Math.min(WORDS, Number(info.count) || e.clips + 1);
      if (clips >= WORDS) { set({ enroll: Object.assign({}, e, { clips, phase: aloneSupported() ? "alone" : "reading", left: READING_S, msg: "" }) }); render(false); later(recordNext, 700); }
      else { set({ enroll: Object.assign({}, e, { clips, msg: "" }) }); render(false); later(recordNext, 500); }
      return;
    }
    if (e.phase === "alone") {
      const alone = Math.min(ALONE, Number(info.count) || e.alone + 1);
      if (alone >= ALONE) set({ enroll: Object.assign({}, e, { alone, phase: "reading", left: READING_S, msg: "" }) });
      else set({ enroll: Object.assign({}, e, { alone, msg: "" }) });
      render(false); later(recordNext, alone >= ALONE ? 700 : 500);
      return;
    }
    clearTimers();
    set({ enroll: Object.assign({}, e, { phase: "finishing", left: 0 }) }); render(false);
    nativeCall("enrollFinish");
  }
  function testLine(r, ok) {
    if (!r || r.tested !== true) return "";
    const wakes = Number(r.reading_wakes) || 0;
    return `${Number(r.recognized) || 0} sur ${Number(r.clips) || WORDS} reconnus, ${wakes ? wakes + (wakes > 1 ? " réveils" : " réveil") + " pendant la lecture" : "aucun réveil pendant la lecture"}.` + (ok ? " Le nom est validé." : "");
  }
  // Nom libre : validé seulement si l'auto-test de l'app est passé POUR CE nom (enrollResult), pas sur le seul info.ok.
  function selfTestPassed(r) {
    if (isJarvis()) return true;
    return !!r && r.tested === true && r.passed === true && String(r.name || "").trim().toLowerCase() === S.name.toLowerCase();
  }
  function onEnrollDone(info) {
    if (S.enroll.phase !== "finishing" || !info) return;
    const r = has("enrollResult") ? nativeJson("enrollResult", null) : null;
    if (info.ok && selfTestPassed(r)) {
      const line = testLine(r, true) || `Voix apprise${info.quality ? " (qualité " + String(info.quality) + ")" : ""}.`;
      set({ enroll: Object.assign({}, S.enroll, { phase: "done", line, weak: S.wakeForm === "hey" && separationWeak(info, () => (has("getAppSettings") ? nativeJson("getAppSettings", null) : null)) }) });
      if (!isJarvis()) saveQuiet({ assistant_name: S.name });
    } else {
      const line = testLine(r, false) || String((!info.ok && info.message) || (r && r.reason) || (info.ok ? "L'auto-test n'a pas validé ce nom." : "Apprentissage refusé."));
      set({ enroll: Object.assign({}, S.enroll, { phase: "fail", line }) });
    }
    render(false);
  }
  function cancelEnroll() {
    if (["word", "alone", "reading", "finishing", "paused"].includes(S.enroll.phase)) { nativeCall("enrollCancel"); set({ enroll: freshEnroll() }); }
  }
  function openEnroll(back) {
    clearTimers(); leaveTrial();
    set({ screen: "enroll", back, err: "", enroll: freshEnroll() });
    render(true);
    if (back === "trial") enrollStart();
  }
  function leaveEnroll() {
    clearTimers(); cancelEnroll();
    const back = S.back || "a1";
    if (back === "trial") { set({ enroll: freshEnroll() }); startTrial(); } else show(back);
  }
  function applyName() {
    if (has("setAppSetting")) nativeCall("setAppSetting", "wake_phrase", S.wakeForm);
    const patch = { wake_form: S.wakeForm === "hey" ? "hey_name" : "name" };
    if (isJarvis()) { patch.assistant_name = "Jarvis"; if (has("setAppSetting")) nativeCall("setAppSetting", "assistant_name", "Jarvis"); }
    saveQuiet(patch);
  }
  function takeTyped() {
    const raw = S.nameTyped.trim();
    if (!NAME_RE.test(raw)) { set({ nameErr: "Un nom de 2 à 20 lettres, sans espace ni signe." }); return; }
    if (raw.toLowerCase() === "jarvis") { set({ name: "Jarvis", nameErr: "" }); return; }
    const checked = has("checkWakeName") ? String(nativeCall("checkWakeName", raw) || "") : raw.charAt(0).toUpperCase() + raw.slice(1);
    if (!checked || !NAME_RE.test(checked)) { set({ nameErr: "L'app refuse ce nom : il ressemble à un mot réservé ou trop court." }); return; }
    set({ name: checked, nameErr: "" });
  }

