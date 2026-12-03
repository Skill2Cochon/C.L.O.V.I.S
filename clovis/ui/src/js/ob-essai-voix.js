  // ---------- essai « Hey Jarvis » : jamais bloquant ----------
  function voiceprintMissing() { const v = has("getVoiceprint") ? nativeJson("getVoiceprint", null) : null; return !!v && v.enrolled === false; }
  function trialBlock() {
    const tr = S.trial;
    const ring = `<div class="ob-rond${tr.heard ? " heard" : ""}" role="img" aria-label="${S.listen === "on_demand" ? t("ob_ring_main") : t("ob_ring_listen")}"><i></i></div>`;
    if (S.listen === "on_demand") return ring;
    const state = tr.heard ? `<p class="ob-ok" data-live>${t("ob_heard")}</p>` : tr.over ? `<p class="ob-muted" data-live>${t("ob_try_later")}</p>` : "";
    const voice = tr.noprint ? `<div class="ob-pcard"><p class="ob-ph">${t("ob_noprint")}</p><div class="ob-row">${btn("enroll-voice", t("ob_learn_voice"))}</div></div>` : "";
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
  const PRESENCE_WORDS = 5;
  const freshEnroll = () => ({ phase: "idle", clips: 0, alone: 0, presence: 0, presenceOk: false, left: READING_S, msg: "", line: "", weak: false });
  function aloneSupported() {
    if (S.wakeForm !== "hey" || !has("enrollRecord") || !has("getAppSettings")) return false;
    const app = nativeJson("getAppSettings", null);
    return !!app && typeof app.enroll_alone_call === "string" && app.enroll_alone_call !== "";
  }
  function unifiedPresenceOn() {
    return isDefaultName() && has("checkAmbientNoise") && has("enrollRecord");
  }
  function ambientCard() {
    const a = S.ambient || { checking: false, state: "", db: 0 };
    const status = a.checking
      ? `<p class="ob-muted" data-live>${t("ob_calm_checking")}</p>`
      : a.state === "calm"
        ? `<p class="ob-ok" data-live>${t("ob_calm_ok", { db: a.db })}</p>`
        : a.state === "noisy"
          ? `<p class="ob-muted" data-live>${t("ob_calm_noisy", { db: a.db })}</p>`
          : a.state === "loud"
            ? `<p class="ob-bad" data-live>${t("ob_calm_loud", { db: a.db })}</p>`
            : "";
    const pct = a.state ? Math.min(100, Math.max(8, Math.round(((a.db - 22) / 56) * 100))) : 0;
    const meter = a.state ? `<div class="ob-calm-meter"><i class="ob-calm-fill ${esc(a.state)}" style="width:${pct}%"></i></div>` : "";
    const checkBtn = has("checkAmbientNoise") ? `<div class="ob-row">${btn("check-ambient", a.checking ? t("ob_calm_checking") : t("ob_calm_check"), { dis: a.checking })}</div>` : "";
    const unified = unifiedPresenceOn() ? `<p class="ob-muted">${t("ob_enroll_unified_note")}</p>` : "";
    return `<div class="ob-calm"><p class="ob-calm-t">${t("ob_calm_title")}</p><p class="ob-muted">${t("ob_calm_hint")}</p>${unified}${meter}${status}${checkBtn}</div>`;
  }
  function enrollSay() {
    return [t("ob_enroll_say", { wake: esc(wakeText()) }), t("ob_enroll_then")];
  }
  function enrollBlock() {
    const e = S.enroll;
    const total = e.phase === "presence" ? PRESENCE_WORDS : WORDS;
    const doneCount = e.phase === "presence" ? e.presence : e.clips;
    const ticks = `<div class="ob-ticks" aria-hidden="true">${Array.from({ length: total }, (_, i) => `<i class="${i < doneCount ? "on" : ""}"></i>`).join("")}</div>`;
    const msg = e.msg ? `<p class="ob-bad">${esc(e.msg)}</p>` : "";
    if (e.phase === "word") return `${ticks}<p class="ob-muted" data-live="${S.wakeForm === "hey" ? t("ob_enroll_full8") : t("ob_enroll_name8")}">${t("ob_enroll_say_n", { wake: esc(wakeText()), n: e.clips, total: WORDS })}</p>${msg}`;
    if (e.phase === "alone") return `${ticks}<p class="ob-muted" data-live="${t("ob_enroll_alone_live")}">${t("ob_enroll_alone", { name: esc(S.name), n: ALONE })}</p><p class="ob-muted">${t("ob_enroll_alone_count", { i: Math.min(ALONE, e.alone + 1), n: ALONE })}</p>${msg}`;
    if (e.phase === "presence") return `${ticks}<p class="ob-muted" data-live>${t("ob_enroll_presence_step", { n: Math.min(PRESENCE_WORDS, e.presence + 1), total: PRESENCE_WORDS })}</p>${msg}`;
    if (e.phase === "reading") return `${ticks}<p class="ob-passage">${PASSAGE}</p><p class="ob-muted" data-live="${t("ob_enroll_read_live")}">${t("ob_enroll_read", { s: e.left })}</p>`;
    if (e.phase === "finishing") return `${ticks}<p class="ob-muted" data-live>${t("ob_enroll_checking")}</p>`;
    if (e.phase === "done") return `${ticks}<p class="ob-ok" data-live>${esc(e.line)}</p>${e.presenceOk ? `<p class="ob-ok">${t("ob_enroll_presence_ok")}</p>` : ""}${e.weak ? `<p class="ob-muted">${t("ob_enroll_weak", { name: esc(S.name) })}</p>` : ""}`;
    if (e.phase === "fail") return `${ticks}<p class="ob-bad" data-live>${S.back === "a1" && !isDefaultName() ? t("ob_enroll_fail") : esc(e.line)}</p>${S.back === "a1" && !isDefaultName() ? `<p class="ob-muted">${esc(e.line)}</p>` : ""}${ambientCard()}`;
    if (e.phase === "paused") return `${ticks}${msg}`;
    return ambientCard() + (!has("startEnroll") && !has("enrollStart") ? `<p class="ob-muted">${t("ob_enroll_old_app")}</p>` : "");
  }
  function enrollDock() {
    const ph = S.enroll.phase, naming = S.back === "a1" && !isDefaultName();
    if (ph === "done") return goBtn();
    if (ph === "fail") return `<div class="ob-row">${btn("enroll-start", t("ob_restart"))}${naming ? btn("keep-clovis", t("ob_keep_clovis"), { cls: "ob-btn yes" }) : btn("enroll-back", t("ob_later"), { cls: "ob-btn yes" })}</div>`;
    if (ph === "paused") return `<div class="ob-row">${btn("enroll-start", t("ob_restart"))}${btn("enroll-resume", t("ob_resume"), { cls: "ob-btn yes" })}</div>`;
    if (["word", "alone", "presence", "reading", "finishing"].includes(ph)) return btn("enroll-back", t("ob_stop"), { cls: "ob-link" });
    const can = has("startEnroll") || (isDefaultName() && has("enrollStart"));
    return `<div class="ob-row">${btn("enroll-back", t("ob_later"))}${can ? btn("enroll-start", t("ob_begin"), { cls: "ob-btn yes" }) : ""}</div>`;
  }
  function enrollStart() {
    clearTimers();
    let started = false;
    if (has("startEnroll")) started = nativeCall("startEnroll", S.name) === true;
    else if (isDefaultName() && has("enrollStart")) { nativeCall("setEnrollTarget", "wake"); nativeCall("enrollStart"); started = true; }
    if (!started) { set({ enroll: Object.assign(freshEnroll(), { phase: "fail", line: t("ob_enroll_cant") }) }); render(false); return; }
    set({ enroll: Object.assign(freshEnroll(), { phase: "word" }) });
    render(false);
    later(() => recordNext(), 600);
  }
  function recordNext() {
    const e = S.enroll;
    if (e.phase === "word") nativeCall("enrollRecord", "word");
    else if (e.phase === "alone") nativeCall("enrollRecord", "alone");
    else if (e.phase === "presence") nativeCall("enrollRecord", "presence");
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
    if (!info || (e.phase !== "word" && e.phase !== "alone" && e.phase !== "presence" && e.phase !== "reading")) return;
    if (!info.ok && e.phase === "alone" && e.alone === 0 && /rien n'a été enregistré/.test(String(info.message || ""))) {
      set({ enroll: Object.assign({}, e, { phase: unifiedPresenceOn() ? "presence" : "reading", left: READING_S, msg: "" }) }); render(false); later(recordNext, 400); return;
    }
    if (!info.ok && e.phase === "presence" && e.presence === 0 && /rien n'a été enregistré/.test(String(info.message || ""))) {
      set({ enroll: Object.assign({}, e, { phase: "reading", left: READING_S, msg: "" }) }); render(false); later(recordNext, 400); return;
    }
    if (!info.ok) { clearTimers(); set({ enroll: Object.assign({}, e, { phase: "paused", resume: e.phase, msg: String(info.message || t("ob_enroll_refused")) }) }); render(false); return; }
    if (e.phase === "word") {
      const clips = Math.min(WORDS, Number(info.count) || e.clips + 1);
      if (clips >= WORDS) {
        const next = aloneSupported() ? "alone" : unifiedPresenceOn() ? "presence" : "reading";
        set({ enroll: Object.assign({}, e, { clips, phase: next, left: READING_S, msg: "" }) }); render(false); later(recordNext, 700);
      }
      else { set({ enroll: Object.assign({}, e, { clips, msg: "" }) }); render(false); later(recordNext, 500); }
      return;
    }
    if (e.phase === "alone") {
      const alone = Math.min(ALONE, Number(info.count) || e.alone + 1);
      if (alone >= ALONE) set({ enroll: Object.assign({}, e, { alone, phase: unifiedPresenceOn() ? "presence" : "reading", left: READING_S, msg: "" }) });
      else set({ enroll: Object.assign({}, e, { alone, msg: "" }) });
      render(false); later(recordNext, alone >= ALONE ? 700 : 500);
      return;
    }
    if (e.phase === "presence") {
      const presence = Math.min(PRESENCE_WORDS, Number(info.count) || e.presence + 1);
      if (presence >= PRESENCE_WORDS) set({ enroll: Object.assign({}, e, { presence, phase: "reading", left: READING_S, msg: "" }) });
      else set({ enroll: Object.assign({}, e, { presence, msg: "" }) });
      render(false); later(recordNext, presence >= PRESENCE_WORDS ? 700 : 450);
      return;
    }
    clearTimers();
    set({ enroll: Object.assign({}, e, { phase: "finishing", left: 0 }) }); render(false);
    nativeCall("enrollFinish");
  }
  function testLine(r, ok) {
    if (!r || r.tested !== true) return "";
    const wakes = Number(r.reading_wakes) || 0;
    return t("ob_test_line", { ok: Number(r.recognized) || 0, total: Number(r.clips) || WORDS, wakes: wakes ? (wakes > 1 ? t("ob_test_wakes", { n: wakes }) : t("ob_test_wake", { n: wakes })) : t("ob_test_nowake") }) + (ok ? " " + t("ob_test_valid") : "");
  }
  // Nom libre : validé seulement si l'auto-test de l'app est passé POUR CE nom (enrollResult), pas sur le seul info.ok.
  function selfTestPassed(r) {
    if (isDefaultName()) return true;
    return !!r && r.tested === true && r.passed === true && String(r.name || "").trim().toLowerCase() === S.name.toLowerCase();
  }
  function onEnrollDone(info) {
    if (S.enroll.phase !== "finishing" || !info) return;
    const r = has("enrollResult") ? nativeJson("enrollResult", null) : null;
    if (info.ok && selfTestPassed(r)) {
      const line = testLine(r, true) || (info.quality ? t("ob_voice_learned_q", { q: String(info.quality) }) : t("ob_voice_learned"));
      set({ enroll: Object.assign({}, S.enroll, { phase: "done", line, presenceOk: info.presenceOk === true, weak: S.wakeForm === "hey" && separationWeak(info, () => (has("getAppSettings") ? nativeJson("getAppSettings", null) : null)) }) });
      if (!isDefaultName()) saveQuiet({ assistant_name: S.name });
    } else {
      const line = testLine(r, false) || String((!info.ok && info.message) || (r && r.reason) || (info.ok ? t("ob_selftest_fail") : t("ob_learn_refused")));
      set({ enroll: Object.assign({}, S.enroll, { phase: "fail", line }) });
    }
    render(false);
  }
  function cancelEnroll() {
    if (["word", "alone", "presence", "reading", "finishing", "paused"].includes(S.enroll.phase)) { nativeCall("enrollCancel"); set({ enroll: freshEnroll() }); }
  }
  function openEnroll(back) {
    clearTimers(); leaveTrial();
    set({ screen: "enroll", back, err: "", enroll: freshEnroll(), ambient: { checking: false, state: "", db: 0 } });
    render(true);
  }
  function leaveEnroll() {
    clearTimers(); cancelEnroll();
    const back = S.back || "a1";
    if (back === "trial") { set({ enroll: freshEnroll() }); startTrial(); } else show(back);
  }
  function applyName() {
    if (has("setAppSetting")) nativeCall("setAppSetting", "wake_phrase", S.wakeForm);
    const patch = { wake_form: S.wakeForm === "hey" ? "hey_name" : "name" };
    if (isDefaultName()) { patch.assistant_name = "Jarvis"; if (has("setAppSetting")) nativeCall("setAppSetting", "assistant_name", "Jarvis"); }
    saveQuiet(patch);
  }
  function takeTyped() {
    const raw = S.nameTyped.trim();
    if (!NAME_RE.test(raw)) { set({ nameErr: t("ob_name_err_format") }); return; }
    if (raw.toLowerCase() === "jarvis") { set({ name: "Jarvis", nameErr: "" }); return; }
    const checked = has("checkWakeName") ? String(nativeCall("checkWakeName", raw) || "") : raw.charAt(0).toUpperCase() + raw.slice(1);
    if (!checked || !NAME_RE.test(checked)) { set({ nameErr: t("ob_name_err_refused") }); return; }
    set({ name: checked, nameErr: "" });
  }

