  const t = window.clovisI18n.t;   // textes : clovis/ui/src/i18n/<langue>.json
  const $ = (id) => document.getElementById(id);
  const feed = $("feed"), orb = $("orb"), stateLine = $("state"), input = $("text");
  // Tables de l'accueil (fournisseurs, accès, résultats d'essai de clé), partagées pour que les réglages disent la même chose.
  const catalog = (window.clovisOnboarding && window.clovisOnboarding.catalog) || null;

  // --- préférences d'affichage (thème, style du rond) : localStorage, repli silencieux s'il est indisponible
  // 1.67 : un seul lecteur et un seul écrivain de localStorage, ceux de l'accueil (catalog).
  // Sans le bloc de l'accueil (catalog nul), la page vit avec ces deux repli locaux, identiques aux anciens.
  const readLocal = catalog ? catalog.readLocal : (name, allowed, fallback) => {
    try { const value = localStorage.getItem(name); return allowed.includes(value) ? value : fallback; }
    catch (error) { return fallback; }
  };
  const writeLocal = catalog ? catalog.writeLocal : (name, value) => { try { localStorage.setItem(name, value); } catch (error) { /* sans stockage */ } };
  const THEMES = ["auto", "light", "dark"], ORB_STYLES = ["D", "A", "B", "C", "E", "F", "G", "H"];
  const ORB_VARIANT = { D: "clovis", A: "neko", B: "kumo", C: "owl", E: "butler", F: "usagi", G: "luma", H: "kuma" };
  const ORB_TINTS = ["ruby", "amber", "emerald", "amethyst"];
  const THEME_LABELS = { auto: t("theme_auto"), light: t("theme_light"), dark: t("theme_dark") };
  const ORB_NAMES = { D: t("orb_d"), A: t("orb_a"), B: t("orb_b"), C: t("orb_c"), E: t("orb_e"), F: t("orb_f"), G: t("orb_g"), H: t("orb_h") };
  const TINT_NAMES = { ruby: t("tint_ruby"), amber: t("tint_amber"), emerald: t("tint_emerald"), amethyst: t("tint_amethyst") };
  const display = { theme: readLocal("clovisTheme", THEMES, "auto"), orb: readLocal("clovisOrb", ORB_STYLES, "D"),
    tint: readLocal("clovisOrbTint", ORB_TINTS, "ruby"), sound: readLocal("clovisOrbSound", ["on", "off"], "on") };
  if (window.clovisMascot && window.clovisMascot.setStyle) {
    window.clovisMascot.setStyle(ORB_VARIANT[display.orb] || "clovis", display.tint);
  }
  const darkQuery = window.matchMedia ? window.matchMedia("(prefers-color-scheme: dark)") : null;
  const motionQuery = window.matchMedia ? window.matchMedia("(prefers-reduced-motion: reduce)") : null;
  function applyTheme() {
    const dark = display.theme === "dark" || (display.theme === "auto" && !!darkQuery && darkQuery.matches);
    document.documentElement.setAttribute("data-theme", dark ? "dark" : "light");
    const meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.setAttribute("content", dark ? "#161E1B" : "#E8F0EA");
  }
  applyTheme();

  // --- le rond : cinq styles dessinés sur un canevas ; il suit setState (repos, écoute, réflexion, parole)
  const orbView = (() => {
    const TAU = Math.PI * 2, STATES = ["repos", "ecoute", "reflexion", "parole"];
    const REST_FRAME_MS = 1000 / 18, REDUCED_FRAME_MS = 1000 / 12;
    const canvas = $("orb-canvas"), ctx = canvas.getContext("2d");
    const o = { concept: display.orb, state: "repos", m: { repos: 1, ecoute: 0, reflexion: 0, parole: 0 }, phase: 3, t: 3, w: 0 };
    let C = {}, raf = 0, timer = null, last = 0, weatherTimer = 0;
    const W = (m, a, b, c, d) => m.repos * a + m.ecoute * b + m.reflexion * c + m.parole * d;
    const reduced = () => !!motionQuery && motionQuery.matches;
    let mascotFlash = { mood: "", until: 0 };
    const motion = { fx: 0, fy: 0, tx: 0, ty: 0, at: 0, petClickUntil: 0, noteTimer: 0 };
    let dizzyIdx = 0, petIdx = 0;
    function flashMood(mood, ms) {
      mascotFlash = { mood: mood || "", until: performance.now() + (ms || 1400) };
      wake();
    }
    function showMascotNote(text, ms) {
      if (!stateLine || o.state !== "repos") return;
      clearTimeout(motion.noteTimer);
      stateLine.textContent = text;
      motion.noteTimer = setTimeout(() => {
        if (o.state === "repos" && stateLine.textContent === text) stateLine.textContent = "";
      }, ms || 2800);
    }
    function setMotion(tx, ty, shake, mag) {
      const now = performance.now();
      if (Number.isFinite(Number(tx))) motion.tx = Math.max(-1, Math.min(1, Number(tx)));
      if (Number.isFinite(Number(ty))) motion.ty = Math.max(-1, Math.min(1, Number(ty)));
      motion.at = now;
      if (Number(shake) === 1 && !reduced()) {
        flashMood("dizzy", 2300);
        setTimeout(() => { if (o.state === "repos") flashMood("happy", 1100); }, 2350);
        const notes = [t("mascot_dizzy_1"), t("mascot_dizzy_2"), t("mascot_dizzy_3")];
        showMascotNote(notes[dizzyIdx++ % notes.length], 3200);
      } else if (Number(mag) === 1 && !reduced() && o.state === "repos") {
        flashMood("curious", 1800);
        showMascotNote(t("mascot_mag"), 2400);
      }
    }
    function petMascot() {
      motion.petClickUntil = performance.now() + 550;
      flashMood("love", 1900);
      try { if (navigator.vibrate) navigator.vibrate(18); } catch (e) { /* sans vibreur */ }
      const notes = [t("mascot_pet_1"), t("mascot_pet_2")];
      showMascotNote(notes[petIdx++ % notes.length], 2400);
    }
    function consumePetClick() {
      const ok = performance.now() < motion.petClickUntil;
      motion.petClickUntil = 0;
      return ok;
    }
    function drawCompanion(variant, x, s, l) { /* 8 compagnons C.L.O.V.I.S. 2.17 + 4 teintes pierres précieuses */
      if (window.clovisMascot) {
        const m = s.m || { repos: 1, ecoute: 0, reflexion: 0, parole: 0 };
        const nowMs = performance.now();
        const activeFlash = mascotFlash.mood && nowMs < mascotFlash.until ? mascotFlash.mood : "";
        const hour = new Date().getHours();
        const mood = activeFlash
          || (m.ecoute > 0.4 ? "listen" : m.reflexion > 0.4 ? "think" : m.parole > 0.4 ? "speak"
            : (hour >= 23 || hour < 6) && m.repos > 0.9 ? "sleep" : "rest");
        const blinkCycle = (s.t || 0) % 4.4;
        const blink = !reduced() && mood === "rest" && blinkCycle > 4.22 ? Math.sin(((blinkCycle - 4.22) / 0.18) * Math.PI) : 0;
        let gx = motion.fx, gy = motion.fy;
        if (!reduced() && mood === "rest" && (nowMs - motion.at > 2500 || (Math.abs(gx) < 0.08 && Math.abs(gy) < 0.08))) {
          const glance = (s.t || 0) % 7.5;
          if (glance > 4.8 && glance < 6.4) {
            const k = Math.sin(((glance - 4.8) / 1.6) * Math.PI);
            gx += (((Math.floor((s.t || 0) / 7.5) % 2) === 0 ? 1 : -1) * 0.42) * k;
            gy += -0.14 * k;
          }
        }
        window.clovisMascot.paint(x, s.w, {
          variant: variant || "clovis", tint: display.tint,
          mood, t: s.t || 0, yaw: 0.62 + (s.phase || 0) * 0.42, level: l || 0,
          fx: gx, fy: gy, blink, still: reduced(), shadow: s.w >= 72,
        });
        return;
      }
      const w = s.w, c = w / 2, R0 = w * 0.24, m = s.m, N = 90;
      x.lineCap = "round"; x.lineWidth = Math.max(1.4, w * 0.009);
      for (let i = 0; i < N; i++) {
        const a = i / N * TAU - Math.PI / 2;
        const v = W(m, 0.04, 0.05 + l * 0.3, 0.12, 0.08 + l * 0.3);
        const r2 = R0 + v * w * 0.36;
        x.strokeStyle = C.accent; x.beginPath(); x.moveTo(c + Math.cos(a) * R0, c + Math.sin(a) * R0); x.lineTo(c + Math.cos(a) * r2, c + Math.sin(a) * r2); x.stroke();
      }
    }
    const DRAW = {
      D: (x, s, l) => drawCompanion("clovis", x, s, l),
      A: (x, s, l) => drawCompanion("neko", x, s, l),
      B: (x, s, l) => drawCompanion("kumo", x, s, l),
      C: (x, s, l) => drawCompanion("owl", x, s, l),
      E: (x, s, l) => drawCompanion("butler", x, s, l),
      F: (x, s, l) => drawCompanion("usagi", x, s, l),
      G: (x, s, l) => drawCompanion("luma", x, s, l),
      H: (x, s, l) => drawCompanion("kuma", x, s, l),
    };
    // Niveau réel reçu de l'app (onAudioLevel) : un nombre seulement, jamais de son. `sm` = niveau lissé pour le dessin.
    const AUDIO_STALE_MS = 400, SHIVER_MIX = 0.22;
    // Un niveau et une heure par source : un « mic » reçu pendant la parole n'écrase pas la voix (et inversement).
    const audio = { mic: { level: 0, at: -Infinity }, voice: { level: 0, at: -Infinity }, sm: 0 };
    function setAudioLevel(value, source) {
      const n = Number(value);
      const slot = source === "voice" ? audio.voice : audio.mic;
      slot.level = Number.isFinite(n) ? Math.min(1, Math.max(0, n)) : 0;
      slot.at = performance.now();
    }
    // Source attendue selon l'état ; repos : le micro (frémissement). Réglage coupé ou animations réduites : rien de réel.
    function liveSource() {
      if (reduced() || display.sound !== "on") return "";
      return o.state === "ecoute" ? "mic" : o.state === "parole" ? "voice" : o.state === "repos" ? "mic" : "";
    }
    function liveFresh() {
      const src = liveSource();
      return !!src && performance.now() - audio[src].at <= AUDIO_STALE_MS;
    }
    // Lissage : montée rapide, descente lente (le dessin est plus rapide que les 15 mesures par seconde).
    function smoothAudio(dt) {
      const target = liveFresh() ? audio[liveSource()].level : 0;
      const rate = target > audio.sm ? 18 : 4;
      audio.sm += (target - audio.sm) * Math.min(1, dt * rate);
      if (audio.sm < 0.002) audio.sm = 0;
    }
    // Repos : la part « frémissement » est un léger mélange vers le look d'écoute, proportionnel au niveau du micro.
    function drawState() {
      const mix = o.m.repos * SHIVER_MIX * audio.sm;
      if (!mix || o.state !== "repos" || !liveSource()) return o;
      return Object.assign({}, o, { m: { repos: o.m.repos - mix, ecoute: o.m.ecoute + mix, reflexion: o.m.reflexion, parole: o.m.parole } });
    }
    // Porte unique du niveau de voix : réel si l'app en envoie, sinon la simulation (repli).
    function level(t) {
      if (o.state === "repos") return liveSource() ? audio.sm : simulated(t);
      if (liveFresh()) return audio.sm;
      return simulated(t);
    }
    function simulated(t) {
      if (reduced()) return 0.35 + 0.1 * Math.sin(t);
      const env = Math.max(0, Math.sin(t * 2.1) * 0.6 + Math.sin(t * 0.7 + 1) * 0.5 + 0.2);
      const syl = 0.55 + 0.45 * Math.sin(t * 11) * Math.sin(t * 5.3 + 0.6);
      return Math.min(1, Math.max(0, env * syl * 1.3));
    }
    function readColors() {
      const style = getComputedStyle(document.documentElement);
      C = { accent: style.getPropertyValue("--accent").trim(), accent2: style.getPropertyValue("--accent-2").trim(),
        ink: style.getPropertyValue("--text").trim(), muted: style.getPropertyValue("--muted").trim() };
    }
    function fit(target, context) {
      const box = target.getBoundingClientRect(), ratio = Math.min(window.devicePixelRatio || 1, 2);
      if (!box.width) return 0;
      target.width = Math.round(box.width * ratio); target.height = Math.round(box.width * ratio);
      context.setTransform(ratio, 0, 0, ratio, 0, 0);
      return box.width;
    }
    function paint() {
      if (!o.w) return;
      ctx.clearRect(0, 0, o.w, o.w);
      DRAW[o.concept](ctx, drawState(), level(o.t));
    }
    const settled = () => o.m[o.state] > 0.995;
    // Repos installé : 12 images/s (ou arrêt si animations réduites) ; écoute, réflexion, parole : fluide (12 images/s si réduites).
    function frameDelay() {
      if (mascotFlash.mood && performance.now() < mascotFlash.until) return reduced() ? REDUCED_FRAME_MS : 0;
      if (o.state === "repos" && settled()) return reduced() ? null : REST_FRAME_MS;
      return reduced() ? REDUCED_FRAME_MS : 0;
    }
    function step(now) {
      const dt = Math.min(0.1, Math.max(0, (now - last) / 1000)); last = now;
      const ease = Math.min(1, dt * (reduced() ? 20 : 3.5));
      for (const name of STATES) o.m[name] += ((name === o.state ? 1 : 0) - o.m[name]) * ease;
      if (settled()) for (const name of STATES) o.m[name] = name === o.state ? 1 : 0;
      const mEase = Math.min(1, dt * 8);
      motion.fx += (motion.tx - motion.fx) * mEase;
      motion.fy += (motion.ty - motion.fy) * mEase;
      const k = reduced() ? 0.18 : 1;
      smoothAudio(dt);
      o.phase += dt * W(o.m, 0.3, 0.6, 2.2, 0.9) * k; o.t += dt * k;
      paint();
    }
    // Le rond est masqué par la feuille des réglages ou l'écran d'apprentissage : on ne l'anime pas derrière.
    function covered() { const brief = document.getElementById("topo-brief-sheet"); return document.getElementById("sheet").classList.contains("open") || document.getElementById("enroll").classList.contains("open") || (!!brief && brief.classList.contains("open")); }
    function tick(now) { raf = 0; if (document.hidden) return; step(now); schedule(); }
    function schedule() {
      if (raf || timer || document.hidden || covered()) return;
      const delay = frameDelay();
      if (delay === null) return;
      if (delay === 0) { raf = requestAnimationFrame(tick); return; }
      timer = setTimeout(() => { timer = null; raf = requestAnimationFrame(tick); }, delay);
    }
    function halt() { cancelAnimationFrame(raf); raf = 0; clearTimeout(timer); timer = null; }
    function wake() { halt(); last = performance.now(); schedule(); }
    const STATE_OF = { listening: "ecoute", thinking: "reflexion", speaking: "parole" };
    function setMode(mode) {
      const next = STATE_OF[mode] || "repos";
      if (next === o.state) return;
      o.state = next; wake();
    }
    function resize() { o.w = fit(canvas, ctx); paint(); }
    function setConcept(concept) {
      o.concept = DRAW[concept] ? concept : "D";
      if (window.clovisMascot && window.clovisMascot.setStyle) window.clovisMascot.setStyle(ORB_VARIANT[o.concept], display.tint);
      paint(); wake();
    }
    function setTint(tint) {
      display.tint = ORB_TINTS.includes(tint) ? tint : "ruby";
      if (window.clovisMascot && window.clovisMascot.setStyle) window.clovisMascot.setStyle(ORB_VARIANT[o.concept], display.tint);
      paint(); wake();
    }
    function setWeather(info) {
      if (window.clovisMascot && window.clovisMascot.setWeather) window.clovisMascot.setWeather(info);
      paint(); wake();
    }
    function refreshColors() { readColors(); paint(); }
    // Vignette fixe des réglages : une seule image, aucune boucle.
    function thumb(target, concept) {
      const context = target.getContext("2d"), w = fit(target, context);
      if (!w || !DRAW[concept]) return;
      context.clearRect(0, 0, w, w);
      if (window.clovisMascot) {
        window.clovisMascot.paint(context, w, {
          variant: ORB_VARIANT[concept] || "clovis", tint: display.tint,
          mood: "rest", t: concept === "B" ? 1.8 : 0.4, level: 0, still: true, shadow: false,
          weather: concept === "B" ? { kind: "partly", day: true } : undefined,
        });
        return;
      }
      DRAW[concept](context, { w, m: { repos: 0, ecoute: 1, reflexion: 0, parole: 0 }, phase: 2.2, t: 1.7 }, 0.55);
    }
    // Accueil (lot 4, P1) : un style dessiné par ce même code dans un autre canevas, avec l'état et le niveau donnés.
    function paintWith(context, w, concept, s, l) {
      if (!w || !DRAW[concept]) return;
      context.clearRect(0, 0, w, w);
      DRAW[concept](context, Object.assign({}, s, { w }), l);
    }
    readColors();
    if (window.ResizeObserver) new ResizeObserver(resize).observe(canvas); else window.addEventListener("resize", resize);
    document.addEventListener("visibilitychange", () => { if (document.hidden) halt(); else wake(); });
    if (motionQuery && motionQuery.addEventListener) motionQuery.addEventListener("change", wake);
    if (!weatherTimer) {
      weatherTimer = setInterval(() => {
        if (o.concept === "B" && typeof topoBriefLoad === "function" && !document.hidden) topoBriefLoad();
      }, 20 * 60 * 1000);
    }
    // Caresses directes sur la mascotte (glisser le doigt sur #orb >= 14..28 px -> cœur & joues roses, sans ouvrir le micro)
    let petDrag = null;
    const petTarget = $("orb") || canvas;
    petTarget.addEventListener("pointerdown", (ev) => {
      petDrag = { x: ev.clientX, y: ev.clientY, dist: 0, fired: false };
    });
    petTarget.addEventListener("pointermove", (ev) => {
      if (!petDrag) return;
      petDrag.dist += Math.hypot(ev.clientX - petDrag.x, ev.clientY - petDrag.y);
      petDrag.x = ev.clientX; petDrag.y = ev.clientY;
      const minPet = Math.min(28, Math.max(14, (petTarget.clientWidth || 100) * 0.25));
      if (!petDrag.fired && petDrag.dist >= minPet) { petDrag.fired = true; petMascot(); }
    });
    const endPet = () => { petDrag = null; };
    petTarget.addEventListener("pointerup", endPet);
    petTarget.addEventListener("pointercancel", endPet);
    resize(); wake();
    return { setMode, setConcept, setTint, setWeather, refreshColors, thumb, wake, setAudioLevel, paintWith, flashMood, setMotion, consumePetClick };
  })();
  if (darkQuery && darkQuery.addEventListener) darkQuery.addEventListener("change", () => { if (display.theme === "auto") { applyTheme(); orbView.refreshColors(); drawThumbs(); } });

  // --- appairage : la clé arrive une fois dans le fragment de l'URL, puis reste en local
  const hash = new URLSearchParams(location.hash.slice(1));
  if (hash.get("k")) {
    localStorage.setItem("clovisKey", hash.get("k"));
    history.replaceState(null, "", location.pathname);
  }
  const pairKey = localStorage.getItem("clovisKey") || "";
  const prefs = {
    voice: localStorage.getItem("clovisVoice") !== "0",
    notif: localStorage.getItem("clovisNotif") === "1",
  };

  const STEP_LABELS = {
    read_screen: t("u7_075"), tap: t("step_tap"), type_text: t("u7_076"), swipe: t("u7_077"), press: t("step_press"),
    open_app: t("step_open_app"), open_link: t("u7_078"), list_notifications: t("u7_079"),
    find_contact: t("u7_080"), call: t("step_call"), send_sms: t("u7_081"),
    set_wallpaper: t("u7_082"), device: t("u7_083"), wait: t("step_wait"),
  };

