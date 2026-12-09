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
  const THEMES = ["auto", "light", "dark"], ORB_STYLES = ["D", "A", "B", "C", "E"];
  const THEME_LABELS = { auto: t("theme_auto"), light: t("theme_light"), dark: t("theme_dark") };
  const ORB_NAMES = { D: t("orb_d"), A: t("orb_a"), B: t("orb_b"), C: t("orb_c"), E: t("orb_e") };
  const display = { theme: readLocal("clovisTheme", THEMES, "auto"), orb: readLocal("clovisOrb", ORB_STYLES, "D"), sound: readLocal("clovisOrbSound", ["on", "off"], "on") };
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
    const REST_FRAME_MS = 1000 / 12, REDUCED_FRAME_MS = 1000 / 12;
    const canvas = $("orb-canvas"), ctx = canvas.getContext("2d");
    const o = { concept: display.orb, state: "repos", m: { repos: 1, ecoute: 0, reflexion: 0, parole: 0 }, phase: 3, t: 3, w: 0 };
    let C = {}, raf = 0, timer = null, last = 0;
    const W = (m, a, b, c, d) => m.repos * a + m.ecoute * b + m.reflexion * c + m.parole * d;
    const ring = (x, cx, cy, r) => { x.beginPath(); x.arc(cx, cy, r, 0, TAU); };
    const reduced = () => !!motionQuery && motionQuery.matches;

    function drawA(x, s, l) { /* Astrolabe */
      // Écoute et parole : instrument resserré de 6 % pour que le son ait la place de pousser les graduations au bord.
      const w = s.w, c = w / 2, m = s.m, p = s.phase, R = w * 0.44 * (1 - 0.06 * (m.ecoute + m.parole));
      x.lineCap = "round";
      x.save(); x.translate(c, c); x.rotate(p * 0.06);
      // Graduations en vumètre : le son les allonge vers l'extérieur (écoute : vagues tournantes ; parole : deux lobes).
      const live = (m.ecoute + m.parole) * l, sw = 0.5 + 0.5 * Math.sin(s.t * 9);
      for (let i = 0; i < 120; i++) {
        const a = i / 120 * TAU, major = i % 10 === 0, len = major ? R * 0.07 : R * 0.035;
        const wave = m.ecoute * (0.5 + 0.5 * Math.sin(i * 1.7 + s.t * 5)) + m.parole * Math.abs(Math.sin(a)) * (0.6 + 0.4 * sw);
        const lift = live * R * 0.12 * (0.4 + 0.6 * wave), out = live * R * 0.18 * (0.45 + 0.55 * wave);
        x.strokeStyle = major ? C.ink : C.muted; x.globalAlpha = major ? 0.85 : 0.4 + 0.3 * live; x.lineWidth = major ? 1.4 : 1;
        x.beginPath(); x.moveTo(Math.cos(a) * (R + out), Math.sin(a) * (R + out)); x.lineTo(Math.cos(a) * (R - len - lift), Math.sin(a) * (R - len - lift)); x.stroke();
      }
      x.restore();
      const r2 = R * 0.78; x.save(); x.translate(c, c); x.rotate(-p * 0.18);
      x.globalAlpha = 0.25; x.strokeStyle = C.muted; x.lineWidth = 1; ring(x, 0, 0, r2); x.stroke();
      const arc = W(m, 0.5, 0.9 + l * 1.2, 0.6 + 2.2 * (0.5 + 0.5 * Math.sin(s.t * 1.6)), 1.2 + l * 2.5);
      x.globalAlpha = 1; x.strokeStyle = C.accent; x.lineWidth = 2.5; x.beginPath(); x.arc(0, 0, r2, -arc / 2, arc / 2); x.stroke();
      x.fillStyle = C.accent; x.beginPath(); x.arc(-r2, 0, 2.5, 0, TAU); x.fill();
      x.restore();
      const r3 = R * (0.58 + m.ecoute * l * 0.1 + m.parole * l * 0.09);
      x.save(); x.translate(c, c); x.rotate(p * 0.35); x.setLineDash([2, 6]); x.strokeStyle = C.ink; x.globalAlpha = 0.5; x.lineWidth = 1.2; ring(x, 0, 0, r3); x.stroke(); x.setLineDash([]); x.restore();
      const r4 = R * (0.4 + (m.ecoute + m.parole) * l * 0.08); x.save(); x.translate(c, c); x.rotate(-p * 0.6); x.strokeStyle = C.muted; x.globalAlpha = 0.7; x.lineWidth = 1;
      for (let i = 0; i < 3; i++) { x.beginPath(); x.arc(0, 0, r4, i * 2.094, i * 2.094 + 1.2); x.stroke(); }
      x.restore();
      const cr = R * (0.06 + m.parole * l * 0.1 + m.ecoute * (0.02 + l * 0.05) + m.repos * 0.012 * Math.sin(s.t * 1.3));
      x.globalAlpha = 1; x.fillStyle = C.accent; x.beginPath(); x.arc(c, c, Math.max(2, cr), 0, TAU); x.fill();
    }
    function drawB(x, s, l) { /* Galet */
      const w = s.w, c = w / 2, R = w * 0.3, m = s.m, t = s.t, p = s.phase;
      // Écoute : 0,18 (et non 0,12) pour que le galet grossisse nettement avec la voix à toute taille (banc : 180 px et 132 px).
      const breathe = 1 + 0.045 * Math.sin(t * 1.1) * (m.repos + m.reflexion) + m.ecoute * l * 0.18 + m.parole * l * 0.14;
      const amp = W(m, 0.035, 0.05 + l * 0.1, 0.08, 0.05 + l * 0.12);
      for (let layer = 1; layer >= 0; layer--) {
        x.beginPath();
        for (let i = 0; i <= 120; i++) {
          const a = i / 120 * TAU;
          const d = Math.sin(a * 2 + p * 0.7 + layer) * 0.5 + Math.sin(a * 3 - p * 0.9) * 0.3 + Math.sin(a * 5 + p * 1.3 + layer * 2) * 0.2 * (m.ecoute + m.parole) + Math.sin(a * 7 + t * 6) * 0.15 * m.parole * l;
          const r = Math.min(w * 0.49, R * breathe * (layer ? 1.18 : 1) * (1 + amp * d * (layer ? 1.4 : 1)));
          const px = c + Math.cos(a) * r, py = c + Math.sin(a) * r;
          if (i) x.lineTo(px, py); else x.moveTo(px, py);
        }
        x.closePath();
        if (layer === 0) {
          const g = x.createRadialGradient(c - R * 0.3, c - R * 0.35, R * 0.1, c, c, R * 1.2);
          g.addColorStop(0, C.accent2); g.addColorStop(1, C.accent);
          x.fillStyle = g; x.globalAlpha = 1; x.fill();
        } else { x.globalAlpha = 0.35; x.strokeStyle = C.accent; x.lineWidth = 1.2; x.stroke(); }
      }
      x.globalAlpha = 1;
    }
    const PTS = (() => { const n = 320, a = [], g = Math.PI * (3 - Math.sqrt(5));
      for (let i = 0; i < n; i++) { const y = 1 - 2 * (i + 0.5) / n, r = Math.sqrt(1 - y * y), th = g * i; a.push([Math.cos(th) * r, y, Math.sin(th) * r]); } return a; })();
    function drawC(x, s, l) { /* Essaim */
      const w = s.w, c = w / 2, R = w * 0.34, m = s.m, t = s.t, rot = s.phase * 0.35;
      const cr = Math.cos(rot), sr = Math.sin(rot), ct = Math.cos(0.35), st = Math.sin(0.35);
      for (let i = 0; i < PTS.length; i++) {
        let px = PTS[i][0], py = PTS[i][1], pz = PTS[i][2];
        const band = Math.round(py * 3) / 3; py = py + (band - py) * m.reflexion * 0.85;
        const rr = Math.sqrt(Math.max(0, 1 - py * py)), nr = Math.hypot(px, pz) || 1, k = 1 + (rr / nr - 1) * m.reflexion;
        px *= k; pz *= k;
        const sc = 1 + m.ecoute * l * 0.18 * Math.sin(i * 0.37 + t * 4) + m.parole * l * 0.14 + m.repos * 0.02 * Math.sin(t * 1.2);
        px *= sc; py *= sc; pz *= sc;
        const x1 = px * cr - pz * sr, z1 = px * sr + pz * cr, y2 = py * ct - z1 * st, z2 = py * st + z1 * ct;
        const depth = Math.min(1, Math.max(0, (z2 + 1.3) / 2.6));
        x.globalAlpha = 0.18 + depth * 0.82; x.fillStyle = depth > 0.55 ? C.accent : C.muted;
        x.beginPath(); x.arc(c + x1 * R, c + y2 * R, (0.6 + depth * 1.8) * Math.max(0.5, w / 240), 0, TAU); x.fill();
      }
      x.globalAlpha = 1;
    }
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
    function drawD(x, s, l) { /* Mascotte C.L.O.V.I.S. 2.0 (sphère rubis Fresnel + nœuds dorés internes) */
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
        // Regard : suit le gyroscope/accéléromètre, ou fait de doux coups d'œil curieux au repos si posé à plat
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
          mood, t: s.t || 0, yaw: 0.62 + (s.phase || 0) * 0.42, level: l || 0,
          fx: gx, fy: gy, blink, still: reduced(), shadow: s.w >= 72,
        });
        return;
      }
      const w = s.w, c = w / 2, R0 = w * 0.24, m = s.m, t = s.t, N = 90, head = s.phase * 0.8;
      x.lineCap = "round"; x.lineWidth = Math.max(1.4, w * 0.009);
      for (let i = 0; i < N; i++) {
        const a = i / N * TAU - Math.PI / 2;
        const v = W(m, 0.04, 0.05 + l * 0.3, 0.12, 0.08 + l * 0.3);
        const r2 = R0 + v * w * 0.36;
        x.strokeStyle = C.accent; x.beginPath(); x.moveTo(c + Math.cos(a) * R0, c + Math.sin(a) * R0); x.lineTo(c + Math.cos(a) * r2, c + Math.sin(a) * r2); x.stroke();
      }
    }
    function drawE(x, s, l) { /* Trait */
      const w = s.w, c = w / 2, R = w * 0.3, m = s.m, t = s.t;
      const sc = Math.max(0.35, w / 240);
      x.lineCap = "round";
      x.globalAlpha = 0.12; x.strokeStyle = C.ink; x.lineWidth = 1; ring(x, c, c, R); x.stroke();
      const len = Math.min(TAU - 0.25, W(m, 0.25 + 0.05 * Math.sin(t * 1.1), 0.6 + l * 1.8, 1.5, 4.6 + l * 1.2));
      const head = -Math.PI / 2 + s.phase * 0.9;
      const lw = W(m, 2.5, 3, 3, 3 + l * 5) * sc * (w < 60 ? 1.6 : 1), seg = 24;
      for (let k = 0; k < seg; k++) {
        const a0 = head - len * (k + 1) / seg, a1 = head - len * k / seg;
        x.globalAlpha = Math.pow(1 - k / seg, 1.2) * 0.95; x.strokeStyle = C.accent; x.lineWidth = lw * (1 - k / seg * 0.6);
        x.beginPath(); x.arc(c, c, R, a0, a1 + 0.01); x.stroke();
      }
      x.globalAlpha = 1; x.fillStyle = C.accent; x.beginPath(); x.arc(c + Math.cos(head) * R, c + Math.sin(head) * R, lw * 0.9 + sc, 0, TAU); x.fill();
      x.globalAlpha = 0.55 * (m.repos + m.reflexion * 0.5); x.beginPath(); x.arc(c, c, 1.6 * sc + 0.4, 0, TAU); x.fill(); x.globalAlpha = 1;
    }
    const DRAW = { A: drawA, B: drawB, C: drawC, D: drawD, E: drawE };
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
    function setConcept(concept) { o.concept = DRAW[concept] ? concept : "D"; paint(); wake(); }
    function refreshColors() { readColors(); paint(); }
    // Vignette fixe des réglages : une seule image, aucune boucle.
    function thumb(target, concept) {
      const context = target.getContext("2d"), w = fit(target, context);
      if (!w || !DRAW[concept]) return;
      context.clearRect(0, 0, w, w);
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
    return { setMode, setConcept, refreshColors, thumb, wake, setAudioLevel, paintWith, flashMood, setMotion, consumePetClick };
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

