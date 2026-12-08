  // --- Mascotte C.L.O.V.I.S. 2.0 : sphère rubis translucide Fresnel + nœuds dorés internes morphables + sautillements kawaii ---
  // Les 54 nœuds internes changent de géométrie selon l'activité de la mascotte :
  //   rest / sleep : sphère calme (immobile au repos)
  //   think        : cube 3D + impulsions de circuit électrique scintillantes
  //   listen       : ondes concentriques audio-réactives
  //   speak        : point d'exclamation / onde vocale + petits sautillements
  //   ask          : point d'interrogation « ? » doré (ou « ?! » si accord/alerte)
  //   notify       : point d'exclamation « ! » + double sautillement sympa
  //   happy / love : cœur / étoile dorée scintillante + sautillements squash-and-stretch
  window.clovisMascot = (() => {
    const PI = Math.PI, TAU = PI * 2, NB = 54;
    const O = "#e2941c", O2 = "#f4bd4a", O3 = "#ffe08a", C = "#fff6df";

    // 1. Sphère calme (Fibonacci, strictement dans le volume interne 0.63..0.79)
    const SPHERE = [], LK_SPHERE = [];
    const gAngle = PI * (3 - Math.sqrt(5));
    for (let i = 0; i < NB; i++) {
      const y = 1 - 2 * (i + 0.5) / NB, r = Math.sqrt(1 - y * y);
      const rad = 0.63 + 0.16 * ((Math.sin(i * 17.3) + 1) * 0.5);
      SPHERE.push([Math.cos(gAngle * i) * r * rad, y * rad, Math.sin(gAngle * i) * r * rad]);
    }
    for (let i = 0; i < NB; i++) {
      for (let j = i + 1; j < NB; j++) {
        const a = SPHERE[i], b = SPHERE[j];
        if (Math.hypot(a[0] - b[0], a[1] - b[1], a[2] - b[2]) < 0.42) LK_SPHERE.push([i, j, (i * 7.13 + j * 3.71) % 1]);
      }
    }

    // Helper : échantillonne NB points le long de polylignes / anneaux normalisés dans [-0.72, 0.72]
    function samplePaths(paths) {
      const segs = [];
      let total = 0;
      for (const path of paths) {
        for (let i = 0; i < path.length - 1; i++) {
          const a = path[i], b = path[i + 1];
          const len = Math.hypot(b[0] - a[0], b[1] - a[1], (b[2] || 0) - (a[2] || 0)) || 0.001;
          segs.push([a, b, len]);
          total += len;
        }
      }
      const pts = [];
      for (let i = 0; i < NB; i++) {
        let target = (i / NB) * total, acc = 0, p = segs[0][0];
        for (let s = 0; s < segs.length; s++) {
          const seg = segs[s];
          if (acc + seg[2] >= target || s === segs.length - 1) {
            const u = Math.min(1, Math.max(0, (target - acc) / seg[2]));
            const a = seg[0], b = seg[1];
            const z = ((a[2] || 0) + ((b[2] || 0) - (a[2] || 0)) * u) + Math.sin(i * 2.3) * 0.06;
            p = [a[0] + (b[0] - a[0]) * u, a[1] + (b[1] - a[1]) * u, z];
            break;
          }
          acc += seg[2];
        }
        pts.push(p);
      }
      return pts;
    }

    function linksFor(pts, maxDist) {
      const out = [];
      for (let i = 0; i < pts.length; i++) {
        for (let j = i + 1; j < pts.length; j++) {
          const a = pts[i], b = pts[j];
          const d = Math.hypot(a[0] - b[0], a[1] - b[1], a[2] - b[2]);
          if (d < maxDist) out.push([i, j, (i * 5.31 + j * 2.17) % 1]);
        }
      }
      return out;
    }

    // 2. Cube 3D (réflexion / circuit électrique)
    const S = 0.46;
    const V = [[-S, -S, -S], [S, -S, -S], [S, S, -S], [-S, S, -S], [-S, -S, S], [S, -S, S], [S, S, S], [-S, S, S]];
    const CUBE = samplePaths([
      [V[0], V[1], V[2], V[3], V[0]],
      [V[4], V[5], V[6], V[7], V[4]],
      [V[0], V[4]], [V[1], V[5]], [V[2], V[6]], [V[3], V[7]],
    ]);
    const LK_CUBE = linksFor(CUBE, 0.34);

    // 3. Point d'interrogation « ? » (question / attente d'accord)
    const QMARK = samplePaths([
      [[-0.22, -0.34, 0.08], [-0.14, -0.52, 0.12], [0.06, -0.56, 0.14], [0.24, -0.44, 0.12],
       [0.24, -0.22, 0.10], [0.06, -0.06, 0.08], [0.00, 0.08, 0.06], [0.00, 0.22, 0.06]],
      [[-0.06, 0.44, 0.10], [0.06, 0.44, 0.10], [0.06, 0.54, 0.10], [-0.06, 0.54, 0.10], [-0.06, 0.44, 0.10]],
    ]);
    const LK_QMARK = linksFor(QMARK, 0.22);

    // 4. Point d'exclamation « ! » (annonce sympa / quelque chose à dire)
    const EXCL = samplePaths([
      [[-0.06, -0.54, 0.10], [0.06, -0.54, 0.10], [0.04, 0.18, 0.08], [-0.04, 0.18, 0.08], [-0.06, -0.54, 0.10]],
      [[-0.07, 0.42, 0.10], [0.07, 0.42, 0.10], [0.07, 0.54, 0.10], [-0.07, 0.54, 0.10], [-0.07, 0.42, 0.10]],
    ]);
    const LK_EXCL = linksFor(EXCL, 0.22);

    // 5. Point d'interrogation-exclamation « ?! » (surprise / confirmation importante)
    const INTERRO = samplePaths([
      [[-0.36, -0.34, 0.08], [-0.28, -0.50, 0.10], [-0.10, -0.52, 0.12], [0.02, -0.40, 0.10],
       [0.02, -0.22, 0.08], [-0.14, -0.06, 0.06], [-0.16, 0.16, 0.06]],
      [[-0.21, 0.42, 0.08], [-0.11, 0.42, 0.08], [-0.11, 0.52, 0.08], [-0.21, 0.52, 0.08], [-0.21, 0.42, 0.08]],
      [[0.22, -0.52, 0.10], [0.30, -0.52, 0.10], [0.28, 0.18, 0.08], [0.24, 0.18, 0.08], [0.22, -0.52, 0.10]],
      [[0.21, 0.42, 0.10], [0.31, 0.42, 0.10], [0.31, 0.52, 0.10], [0.21, 0.52, 0.10], [0.21, 0.42, 0.10]],
    ]);
    const LK_INTERRO = linksFor(INTERRO, 0.20);

    // 6. Cœur kawaii (content / caressé / bonjour)
    const HEART = (() => {
      const pts = [];
      for (let i = 0; i < NB; i++) {
        const a = (i / NB) * TAU;
        const hx = 16 * Math.pow(Math.sin(a), 3) / 26;
        const hy = -(13 * Math.cos(a) - 5 * Math.cos(2 * a) - 2 * Math.cos(3 * a) - Math.cos(4 * a)) / 26;
        const ring = i % 3 === 0 ? 0.62 : 1.0;
        pts.push([hx * ring, hy * ring + 0.04, Math.sin(a * 2) * 0.14]);
      }
      return pts;
    })();
    const LK_HEART = linksFor(HEART, 0.26);

    // 7. Ondes concentriques (écoute active)
    const WAVE = (() => {
      const pts = [];
      for (let i = 0; i < NB; i++) {
        const ring = i < 18 ? 0.28 : i < 36 ? 0.50 : 0.70;
        const idx = i % 18, a = (idx / 18) * TAU;
        pts.push([Math.cos(a) * ring, Math.sin(a) * ring, (ring - 0.48) * 0.6]);
      }
      return pts;
    })();
    const LK_WAVE = linksFor(WAVE, 0.28);

    // 8. Spirale tournoyante (secoué / tournis kawaii)
    const SPIRAL = (() => {
      const pts = [];
      for (let i = 0; i < NB; i++) {
        const u = i / (NB - 1);
        const a = u * TAU * 2.6;
        const rad = 0.14 + u * 0.58;
        pts.push([Math.cos(a) * rad, Math.sin(a) * rad, (u - 0.5) * 0.35]);
      }
      return pts;
    })();
    const LK_SPIRAL = linksFor(SPIRAL, 0.25);

    const SHAPES = {
      rest: { pts: SPHERE, lk: LK_SPHERE, spin: 0.0, flat: false, elec: 0.0 },
      sleep: { pts: SPHERE, lk: LK_SPHERE, spin: 0.0, flat: false, elec: 0.0 },
      think: { pts: CUBE, lk: LK_CUBE, spin: 0.95, flat: false, elec: 1.0 },
      listen: { pts: WAVE, lk: LK_WAVE, spin: 0.25, flat: true, elec: 0.75 },
      speak: { pts: EXCL, lk: LK_EXCL, spin: 0.18, flat: true, elec: 0.65 },
      notify: { pts: EXCL, lk: LK_EXCL, spin: 0.22, flat: true, elec: 0.85 },
      ask: { pts: QMARK, lk: LK_QMARK, spin: 0.20, flat: true, elec: 0.55 },
      interro: { pts: INTERRO, lk: LK_INTERRO, spin: 0.18, flat: true, elec: 0.9 },
      happy: { pts: HEART, lk: LK_HEART, spin: 0.28, flat: true, elec: 0.7 },
      love: { pts: HEART, lk: LK_HEART, spin: 0.22, flat: true, elec: 0.8 },
      dizzy: { pts: SPIRAL, lk: LK_SPIRAL, spin: 3.4, flat: true, elec: 0.95 },
      curious: { pts: SPHERE, lk: LK_SPHERE, spin: 0.38, flat: false, elec: 0.65 },
    };

    // État de morphing par canevas (WeakMap pour transitions fluides entre formes sans fuite mémoire)
    const MORPH = new WeakMap();
    function getMorph(ctx, target) {
      let st = MORPH.get(ctx);
      if (!st) {
        st = { cur: target.map((p) => [p[0], p[1], p[2]]), lastT: 0 };
        MORPH.set(ctx, st);
      }
      return st;
    }

    function paint(ctx, w, opts) {
      if (!ctx || !w) return;
      const o = opts || {};
      const mood = SHAPES[o.mood] ? o.mood : "rest";
      const spec = SHAPES[mood];
      const t = Number(o.t) || 0;
      const still = !!o.still;
      const lvl = Math.min(1, Math.max(0, Number(o.level) || 0));
      const blink = Math.min(1, Math.max(0, Number(o.blink) || 0));
      const fx = Math.min(1, Math.max(-1, Number(o.fx) || 0));
      const fy = Math.min(1, Math.max(-1, Number(o.fy) || 0));
      const compact = w < 72;
      const sc = w / (compact ? 196 : 232);

      // Sautillements kawaii (squash & stretch) quand heureux, annonce sympa ou parle !
      let hopY = 0, sqX = 1, sqY = 1, tilt = 0;
      if (!still && !compact) {
        if (mood === "happy" || mood === "love" || mood === "notify") {
          const cyc = (t * 1.45) % 1;
          const jump = cyc < 0.62 ? Math.abs(Math.sin((cyc / 0.62) * PI)) : 0;
          const land = cyc >= 0.62 && cyc < 0.82 ? Math.sin(((cyc - 0.62) / 0.20) * PI) : 0;
          hopY = -jump * (mood === "notify" ? 16 : 14);
          sqY = 1 + jump * 0.08 - land * 0.11;
          sqX = 1 - jump * 0.06 + land * 0.10;
          tilt = Math.sin(t * 5.2) * 0.05;
        } else if (mood === "speak") {
          const bounce = Math.abs(Math.sin(t * 7.5)) * (0.35 + lvl * 0.65);
          hopY = -bounce * 9;
          sqY = 1 + bounce * 0.05;
          sqX = 1 - bounce * 0.04;
        } else if (mood === "ask" || mood === "interro") {
          hopY = Math.sin(t * 2.4) * 3.5;
          tilt = 0.06 + Math.sin(t * 2.4) * 0.03;
        } else if (mood === "think" || mood === "listen") {
          hopY = Math.sin(t * 2.2) * 2.8;
        } else if (mood === "dizzy") {
          const wob = Math.sin(t * 14);
          hopY = Math.sin(t * 7) * 5 - 3;
          sqX = 1 + wob * 0.09;
          sqY = 1 - wob * 0.09;
          tilt = Math.sin(t * 9.5) * 0.18;
        } else if (mood === "curious") {
          hopY = Math.sin(t * 3.0) * 3;
          tilt = 0.12 + fx * 0.14;
        } else if (mood === "sleep") {
          sqY = 0.96 + Math.sin(t * 0.9) * 0.02;
          sqX = 1.03 - Math.sin(t * 0.9) * 0.02;
          hopY = 5;
        } else if (mood === "rest") {
          // Micro-respiration douce + léger suivi de l'inclinaison du téléphone (vivant sans agitation)
          sqY = 1 + Math.sin(t * 1.45) * 0.012;
          sqX = 1 - Math.sin(t * 1.45) * 0.010;
          tilt = fx * 0.08;
        }
      }

      const R0 = 80 * (1 + (mood === "listen" || mood === "speak" ? lvl * 0.055 : 0));

      ctx.save();
      ctx.translate(w / 2, w / 2 + (compact ? 0 : -4 * sc));
      ctx.scale(sc, sc);

      if (!compact && o.shadow !== false) {
        const lift = Math.max(0.62, 1 + hopY / 42);
        ctx.beginPath();
        ctx.ellipse(0, 96, 54 * lift * sqX, 7 * lift, 0, 0, TAU);
        ctx.fillStyle = "rgba(24,38,30," + (0.16 * lift).toFixed(3) + ")";
        ctx.fill();
      }
      ctx.translate(0, hopY);
      ctx.rotate(tilt);
      ctx.translate(0, R0);
      ctx.scale(sqX, sqY);
      ctx.translate(0, -R0);

      // Halo doux
      if (!compact) {
        const aura = ctx.createRadialGradient(0, 0, R0 * 0.82, 0, 0, R0 * 1.16);
        const warmAura = mood === "listen" || mood === "think" || mood === "notify" || mood === "interro";
        aura.addColorStop(0, warmAura ? "rgba(244,189,74,0.24)" : "rgba(168,41,74,0.14)");
        aura.addColorStop(1, "rgba(168,41,74,0)");
        ctx.beginPath(); ctx.arc(0, 0, R0 * 1.16, 0, TAU); ctx.fillStyle = aura; ctx.fill();
      }

      const spherePath = () => {
        ctx.beginPath();
        if (compact || still || mood === "rest" || mood === "sleep") { ctx.arc(0, 0, R0, 0, TAU); return; }
        for (let i = 0; i <= 56; i++) {
          const a = i / 56 * TAU;
          const wob = 1 + (mood === "speak" ? lvl * 0.025 * Math.sin(6 * a + t * 9) : 0.007 * Math.sin(3 * a + t * 1.6));
          const px = Math.cos(a) * R0 * wob, py = Math.sin(a) * R0 * wob;
          if (i) ctx.lineTo(px, py); else ctx.moveTo(px, py);
        }
        ctx.closePath();
      };

      // Couche 1 : paroi arrière rubis translucide + lueur dorée au cœur
      ctx.save();
      spherePath();
      ctx.clip();
      const back = ctx.createRadialGradient(0, 0, R0 * 0.05, 0, 0, R0);
      back.addColorStop(0, "rgba(130,22,52,0.22)");
      back.addColorStop(0.5, "rgba(135,22,52,0.34)");
      back.addColorStop(0.8, "rgba(115,18,44,0.66)");
      back.addColorStop(1, "rgba(72,10,28,0.94)");
      ctx.fillStyle = back;
      ctx.fillRect(-R0 * 1.1, -R0 * 1.1, R0 * 2.2, R0 * 2.2);

      const glow = mood === "sleep" ? 0.16 : mood === "rest" ? 0.28 : 0.36 + lvl * 0.16 + spec.elec * 0.08;
      const core = ctx.createRadialGradient(0, 4, 2, 0, 0, R0 * 0.78);
      core.addColorStop(0, "rgba(255,222,126," + glow.toFixed(3) + ")");
      core.addColorStop(0.55, "rgba(226,148,28," + (glow * 0.48).toFixed(3) + ")");
      core.addColorStop(1, "rgba(226,148,28,0)");
      ctx.fillStyle = core;
      ctx.fillRect(-R0 * 1.1, -R0 * 1.1, R0 * 2.2, R0 * 2.2);

      // Couche 2 : morphing fluide des 54 nœuds dorés internes + circuit électrique quand occupé/agité
      const ms = getMorph(ctx, spec.pts);
      const dt = still ? 1 : Math.min(0.1, Math.max(0.016, Math.abs(t - ms.lastT) || 0.03));
      ms.lastT = t;
      const lerp = still ? 1 : Math.min(1, dt * 8.5);
      for (let i = 0; i < NB; i++) {
        const tgt = spec.pts[i], cur = ms.cur[i];
        cur[0] += (tgt[0] - cur[0]) * lerp;
        cur[1] += (tgt[1] - cur[1]) * lerp;
        cur[2] += (tgt[2] - cur[2]) * lerp;
      }

      const yaw = mood === "sleep"
        ? 0.62
        : mood === "rest"
          ? 0.62 + fx * 0.42
          : spec.flat
            ? (mood === "dizzy" ? t * spec.spin : Math.sin(t * 1.5) * spec.spin) + fx * 0.35
            : 0.62 + (Number(o.yaw) || t * spec.spin) * 0.85 + fx * 0.4;
      const pit = mood === "think" ? 0.38 + Math.sin(t * 0.9) * 0.18 : (spec.flat ? 0.06 : 0.24) - fy * 0.28;
      const cy = Math.cos(yaw), sy = Math.sin(yaw), cx = Math.cos(pit), sx = Math.sin(pit);
      const scaleShape = mood === "sleep" ? 0.82 : mood === "listen" ? (1 + lvl * 0.12) : 1;

      const P = ms.cur.map((v, i) => {
        const x = v[0] * cy + v[2] * sy, z0 = -v[0] * sy + v[2] * cy;
        const y = v[1] * cx - z0 * sx, z = v[1] * sx + z0 * cx;
        const pulseR = spec.elec > 0 && !still ? 1 + (mood === "listen" ? lvl * 0.09 : 0.025) * Math.sin(t * 8 + i) : 1;
        return [x * R0 * scaleShape * pulseR, y * R0 * scaleShape * pulseR, z];
      });

      const links = spec.lk;
      for (const front of [false, true]) {
        if (!compact || front) {
          for (let k = 0; k < links.length; k++) {
            const l = links[k], a = P[l[0]], b = P[l[1]], z = (a[2] + b[2]) / 2;
            if (!spec.flat && (z > 0) !== front) continue;
            if (spec.flat && !front) continue;
            const dc = Math.hypot((a[0] + b[0]) / 2, (a[1] + b[1]) / 2) / R0;
            const clarity = Math.max(0.45, 1 - Math.pow(dc, 2.2) * 0.52);
            // Impulsions de circuit électrique scintillantes quand occupé/agité
            const spark = !still && spec.elec > 0
              ? spec.elec * Math.max(0, 1 - Math.abs(((t * (1.1 + spec.elec * 0.8) + l[2]) % 1) - 0.5) * 9)
              : 0;
            ctx.globalAlpha = Math.min(1, ((front ? 0.94 : 0.44) * clarity) + spark * 0.55);
            ctx.beginPath(); ctx.moveTo(a[0], a[1]); ctx.lineTo(b[0], b[1]);
            ctx.lineCap = "round";
            ctx.lineWidth = (front ? 2.6 : 1.5) + spark * 2.1;
            ctx.strokeStyle = spark > 0.35 ? C : front ? (spec.elec > 0.5 ? O3 : O2) : O;
            ctx.stroke();
          }
        }
        for (let i = 0; i < P.length; i++) {
          const v = P[i];
          if (!spec.flat && (v[2] > 0) !== front) continue;
          if (spec.flat && !front) continue;
          const dc = Math.hypot(v[0], v[1]) / R0;
          const clarity = Math.max(0.48, 1 - Math.pow(dc, 2.2) * 0.48);
          const twinkle = !still && spec.elec > 0
            ? 0.5 + 0.5 * Math.sin(t * (7 + (i % 5)) + i * 1.7)
            : 0;
          ctx.globalAlpha = Math.min(1, (front ? 0.96 : 0.56) * clarity + twinkle * 0.25 * spec.elec);
          ctx.beginPath();
          ctx.arc(v[0], v[1], (front ? (3.1 + 1.4 * Math.max(0, v[2])) : 2.1) + twinkle * 1.1 * spec.elec, 0, TAU);
          ctx.fillStyle = twinkle > 0.72 && spec.elec > 0.4 ? C : front ? O3 : O;
          ctx.fill();
        }
      }
      ctx.globalAlpha = 1;

      // Couche 3 : verre rubis Fresnel — transparence maximale au centre (90°), bord rubis profond
      const fg = ctx.createRadialGradient(-R0 * 0.08 + fx * 5, -R0 * 0.1 + fy * 4, R0 * 0.04, 0, 0, R0);
      fg.addColorStop(0.00, "rgba(225,84,124,0.08)");
      fg.addColorStop(0.46, "rgba(186,40,82,0.20)");
      fg.addColorStop(0.74, "rgba(154,26,62,0.56)");
      fg.addColorStop(0.91, "rgba(118,16,46,0.84)");
      fg.addColorStop(1.00, "rgba(84,10,32,0.94)");
      ctx.fillStyle = fg;
      ctx.fillRect(-R0 * 1.1, -R0 * 1.1, R0 * 2.2, R0 * 2.2);

      const cc = ctx.createRadialGradient(R0 * 0.35, R0 * 0.46, 2, R0 * 0.28, R0 * 0.42, R0 * 0.56);
      cc.addColorStop(0, "rgba(255,215,115,0.26)");
      cc.addColorStop(1, "rgba(255,215,115,0)");
      ctx.fillStyle = cc;
      ctx.fillRect(-R0 * 1.1, -R0 * 1.1, R0 * 2.2, R0 * 2.2);

      ctx.save();
      ctx.translate(-R0 * 0.34, -R0 * 0.40);
      ctx.rotate(-0.62);
      ctx.beginPath(); ctx.ellipse(0, 0, R0 * 0.25, R0 * 0.105, 0, 0, TAU);
      const sg = ctx.createLinearGradient(0, -R0 * 0.11, 0, R0 * 0.11);
      sg.addColorStop(0, "rgba(255,248,232,0.54)");
      sg.addColorStop(1, "rgba(255,248,232,0.04)");
      ctx.fillStyle = sg; ctx.fill();
      ctx.restore();

      ctx.restore(); // fin clip sphère

      spherePath();
      ctx.lineWidth = compact ? 3 : 2.5;
      ctx.strokeStyle = "rgba(72,10,28,0.85)";
      ctx.stroke();

      // Couche 4 : visage kawaii (deux ovales crème #fff6df, micro-ombre rubis)
      const eyeShiftX = fx * 14 + (mood === "ask" || mood === "interro" ? 5 : 0);
      const eyeShiftY = fy * 10 - 2;
      ctx.lineCap = "round";
      for (const s of [-1, 1]) {
        const x = eyeShiftX + s * 21, y = eyeShiftY;
        if (mood === "sleep" || blink > 0.85) {
          ctx.save();
          ctx.shadowColor = "rgba(90,15,35,0.42)"; ctx.shadowBlur = 5;
          ctx.beginPath();
          ctx.moveTo(x - 11, y - 2);
          ctx.quadraticCurveTo(x, y + 10, x + 11, y - 2);
          ctx.lineWidth = 4.8; ctx.strokeStyle = C; ctx.stroke();
          ctx.restore();
          continue;
        }
        if (mood === "dizzy") {
          // Yeux spirales kawaii qui tournent (secousse)
          ctx.save();
          ctx.translate(x, y);
          ctx.rotate(t * (s > 0 ? 7.5 : -7.5));
          ctx.shadowColor = "rgba(90,15,35,0.45)"; ctx.shadowBlur = 5;
          ctx.beginPath();
          for (let k = 0; k <= 26; k++) {
            const ang = (k / 26) * TAU * 2.1;
            const rr = (k / 26) * 11.5;
            const px = Math.cos(ang) * rr, py = Math.sin(ang) * rr;
            if (k) ctx.lineTo(px, py); else ctx.moveTo(px, py);
          }
          ctx.lineWidth = 3.2; ctx.strokeStyle = C; ctx.stroke();
          ctx.restore();
          continue;
        }
        if (mood === "happy" || mood === "love") {
          ctx.save();
          ctx.shadowColor = "rgba(90,15,35,0.42)"; ctx.shadowBlur = 5;
          ctx.beginPath();
          ctx.moveTo(x - 11, y + 5);
          ctx.quadraticCurveTo(x, y - 12, x + 11, y + 5);
          ctx.lineWidth = 4.8; ctx.strokeStyle = C; ctx.stroke();
          ctx.restore();
          continue;
        }
        let rx = compact ? 11 : 9.5, ry = compact ? 16 : 14;
        if (mood === "listen" || mood === "notify" || mood === "interro") { rx *= 1.1; ry *= 1.14; }
        if (mood === "speak") { ry *= 1 + lvl * 0.14; }
        if (mood === "ask" || mood === "interro" || mood === "curious") { ry *= (s > 0 ? 1.18 : 0.90); }
        ry *= Math.max(0.12, 1 - blink);
        ctx.save();
        ctx.translate(x, y);
        ctx.shadowColor = "rgba(90,15,35,0.48)"; ctx.shadowBlur = 7; ctx.shadowOffsetY = 1.5;
        ctx.beginPath(); ctx.ellipse(0, 0, rx, ry, 0, 0, TAU);
        ctx.fillStyle = C; ctx.fill();
        ctx.restore();
      }
      if (mood === "happy" || mood === "love" || mood === "notify" || mood === "dizzy") {
        for (const s of [-1, 1]) {
          ctx.beginPath(); ctx.ellipse(eyeShiftX + s * 34, eyeShiftY + 14, 9, 5.5, 0, 0, TAU);
          ctx.fillStyle = mood === "dizzy" ? "rgba(255,134,168,0.68)" : "rgba(255,164,184,0.52)"; ctx.fill();
        }
      }
      if (!compact && mood === "dizzy") {
        // Petites étoiles dorées qui gravitent autour de la tête
        for (let i = 0; i < 3; i++) {
          const a = t * 4.2 + i * (TAU / 3);
          const sx = Math.cos(a) * 52, sy = -R0 * 0.92 + Math.sin(a) * 10;
          ctx.beginPath(); ctx.arc(sx, sy, 3.6 + (i % 2), 0, TAU);
          ctx.fillStyle = i === 0 ? C : O3; ctx.fill();
        }
      }
      ctx.restore();
    }

    function paintCanvas(cv, opts) {
      if (!cv) return;
      const box = cv.getBoundingClientRect();
      const w = box.width || Number(cv.dataset.size) || 120;
      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      const px = Math.round(w * dpr);
      if (cv.width !== px || cv.height !== px) { cv.width = px; cv.height = px; }
      const ctx = cv.getContext("2d");
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.clearRect(0, 0, w, w);
      paint(ctx, w, opts);
    }

    return Object.freeze({ paint, paintCanvas });
  })();
