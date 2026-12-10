  // --- Mascottes C.L.O.V.I.S. 2.17 : 8 compagnons en verre translucide Fresnel + 4 teintes pierres précieuses + animations vivantes ---
  // Styles :
  //   clovis (D) : sphère rubis originale + réseau doré 3D interne morphable
  //   neko   (A) : chaton verre soufflé, oreilles réactives, fines moustaches or, pelote de laine & jeu avec sa queue
  //   kumo   (B) : nuage verre opalin synchronisé météo (soleil, lune/étoiles, pluie, neige, orage, brume) + arc-en-ciel au câlin
  //   owl    (C) : hibou Veilleur, ailes déployables, bec bijou or, étirements d'ailes & rotation de tête à 180°
  //   butler (E) : Majordome, chapeau melon levé poliment, moustache bijou or, nœud papillon, monocle & tasse de thé
  //   usagi  (F) : lapin attentif aux grandes oreilles souples, petits bonds & oreille qui retombe curieusement
  //   luma   (G) : esprit méduse bioluminescent aux lobes ondulants & bulles lucioles
  //   kuma   (H) : ourson protecteur aux oreilles rondes, étirements câlins & bulles de sieste
  window.clovisMascot = (() => {
    const PI = Math.PI, TAU = PI * 2, NB = 54;
    const CREAM = "#fff6df", CREAMPINK = "rgba(255,158,184,0.62)";

    const TINTS = {
      ruby: {
        b0: "rgba(130,22,52,0.22)", b1: "rgba(135,22,52,0.34)", b2: "rgba(115,18,44,0.66)", b3: "rgba(72,10,28,0.94)",
        f0: "rgba(225,84,124,0.08)", f1: "rgba(186,40,82,0.20)", f2: "rgba(154,26,62,0.56)", f3: "rgba(118,16,46,0.84)", f4: "rgba(84,10,32,0.94)",
        rim: "rgba(72,10,28,0.85)", eyeSh: "rgba(90,15,35,0.48)", aura: "rgba(168,41,74,0.16)", auraWarm: "rgba(244,189,74,0.26)",
        c0: "rgba(255,222,126,", c1: "rgba(226,148,28,", caustic: "rgba(255,215,115,0.26)",
        o1: "#e2941c", o2: "#f4bd4a", o3: "#ffe08a", hatMid: "#6f122d", hatRim: "#3b0716", innerEar: "rgba(255,176,196,0.32)",
      },
      amber: {
        b0: "rgba(148,84,14,0.20)", b1: "rgba(158,92,16,0.34)", b2: "rgba(132,70,10,0.66)", b3: "rgba(88,42,4,0.94)",
        f0: "rgba(255,224,132,0.10)", f1: "rgba(232,162,36,0.24)", f2: "rgba(188,108,14,0.58)", f3: "rgba(138,70,8,0.86)", f4: "rgba(92,42,4,0.94)",
        rim: "rgba(92,42,4,0.86)", eyeSh: "rgba(92,42,4,0.58)", aura: "rgba(226,148,28,0.18)", auraWarm: "rgba(255,224,132,0.30)",
        c0: "rgba(255,244,196,", c1: "rgba(244,189,74,", caustic: "rgba(255,242,188,0.30)",
        o1: "#d98810", o2: "#ffd15c", o3: "#fff3b8", hatMid: "#995308", hatRim: "#522602", innerEar: "rgba(255,236,178,0.34)",
      },
      emerald: {
        b0: "rgba(14,82,56,0.22)", b1: "rgba(16,96,64,0.34)", b2: "rgba(12,72,48,0.66)", b3: "rgba(6,38,24,0.94)",
        f0: "rgba(82,218,158,0.09)", f1: "rgba(30,148,98,0.23)", f2: "rgba(15,96,62,0.58)", f3: "rgba(10,64,42,0.86)", f4: "rgba(6,38,24,0.94)",
        rim: "rgba(6,38,24,0.86)", eyeSh: "rgba(8,46,30,0.52)", aura: "rgba(28,148,98,0.16)", auraWarm: "rgba(244,189,74,0.26)",
        c0: "rgba(255,224,132,", c1: "rgba(226,148,28,", caustic: "rgba(164,244,204,0.24)",
        o1: "#e2941c", o2: "#f4bd4a", o3: "#ffe28a", hatMid: "#0c5939", hatRim: "#052618", innerEar: "rgba(144,238,196,0.28)",
      },
      amethyst: {
        b0: "rgba(74,24,118,0.22)", b1: "rgba(88,30,142,0.34)", b2: "rgba(66,18,108,0.66)", b3: "rgba(38,10,66,0.94)",
        f0: "rgba(196,126,255,0.09)", f1: "rgba(136,58,204,0.22)", f2: "rgba(92,28,148,0.58)", f3: "rgba(62,16,104,0.86)", f4: "rgba(38,10,66,0.94)",
        rim: "rgba(38,10,66,0.86)", eyeSh: "rgba(42,12,72,0.52)", aura: "rgba(136,58,204,0.18)", auraWarm: "rgba(246,204,104,0.28)",
        c0: "rgba(255,232,164,", c1: "rgba(230,168,50,", caustic: "rgba(224,182,255,0.24)",
        o1: "#e29e28", o2: "#f5cb62", o3: "#ffeba8", hatMid: "#4d177d", hatRim: "#260842", innerEar: "rgba(224,178,255,0.30)",
      },
    };
    const VARIANTS = ["clovis", "neko", "kumo", "owl", "butler", "usagi", "luma", "kuma"];
    let defaultVariant = "clovis", defaultTint = "ruby";
    let weatherState = { kind: "auto", day: true, temp: null };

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

    function samplePaths(paths) {
      const segs = []; let total = 0;
      for (const path of paths) {
        for (let i = 0; i < path.length - 1; i++) {
          const a = path[i], b = path[i + 1];
          const len = Math.hypot(b[0] - a[0], b[1] - a[1], (b[2] || 0) - (a[2] || 0)) || 0.001;
          segs.push([a, b, len]); total += len;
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
          if (Math.hypot(a[0] - b[0], a[1] - b[1], a[2] - b[2]) < maxDist) out.push([i, j, (i * 5.31 + j * 2.17) % 1]);
        }
      }
      return out;
    }

    const S = 0.46;
    const V = [[-S, -S, -S], [S, -S, -S], [S, S, -S], [-S, S, -S], [-S, -S, S], [S, -S, S], [S, S, S], [-S, S, S]];
    const CUBE = samplePaths([[V[0], V[1], V[2], V[3], V[0]], [V[4], V[5], V[6], V[7], V[4]], [V[0], V[4]], [V[1], V[5]], [V[2], V[6]], [V[3], V[7]]]);
    const LK_CUBE = linksFor(CUBE, 0.34);

    const QMARK = samplePaths([
      [[-0.22, -0.34, 0.08], [-0.14, -0.52, 0.12], [0.06, -0.56, 0.14], [0.24, -0.44, 0.12],
       [0.24, -0.22, 0.10], [0.06, -0.06, 0.08], [0.00, 0.08, 0.06], [0.00, 0.22, 0.06]],
      [[-0.06, 0.44, 0.10], [0.06, 0.44, 0.10], [0.06, 0.54, 0.10], [-0.06, 0.54, 0.10], [-0.06, 0.44, 0.10]],
    ]);
    const LK_QMARK = linksFor(QMARK, 0.22);

    const EXCL = samplePaths([
      [[-0.06, -0.54, 0.10], [0.06, -0.54, 0.10], [0.04, 0.18, 0.08], [-0.04, 0.18, 0.08], [-0.06, -0.54, 0.10]],
      [[-0.07, 0.42, 0.10], [0.07, 0.42, 0.10], [0.07, 0.54, 0.10], [-0.07, 0.54, 0.10], [-0.07, 0.42, 0.10]],
    ]);
    const LK_EXCL = linksFor(EXCL, 0.22);

    const INTERRO = samplePaths([
      [[-0.36, -0.34, 0.08], [-0.28, -0.50, 0.10], [-0.10, -0.52, 0.12], [0.02, -0.40, 0.10],
       [0.02, -0.22, 0.08], [-0.14, -0.06, 0.06], [-0.16, 0.16, 0.06]],
      [[-0.21, 0.42, 0.08], [-0.11, 0.42, 0.08], [-0.11, 0.52, 0.08], [-0.21, 0.52, 0.08], [-0.21, 0.42, 0.08]],
      [[0.22, -0.52, 0.10], [0.30, -0.52, 0.10], [0.28, 0.18, 0.08], [0.24, 0.18, 0.08], [0.22, -0.52, 0.10]],
      [[0.21, 0.42, 0.10], [0.31, 0.42, 0.10], [0.31, 0.52, 0.10], [0.21, 0.52, 0.10], [0.21, 0.42, 0.10]],
    ]);
    const LK_INTERRO = linksFor(INTERRO, 0.20);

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

    const SPIRAL = (() => {
      const pts = [];
      for (let i = 0; i < NB; i++) {
        const u = i / (NB - 1), a = u * TAU * 2.6, rad = 0.14 + u * 0.58;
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

    const MORPH = new WeakMap();
    function getMorph(ctx, target) {
      let st = MORPH.get(ctx);
      if (!st) {
        st = { cur: target.map((p) => [p[0], p[1], p[2]]), lastT: 0 };
        MORPH.set(ctx, st);
      }
      return st;
    }

    function ease01(u) { const c = Math.max(0, Math.min(1, u)); return c * c * (3 - 2 * c); }

    // Contours unifiés (le gradient Fresnel et le réseau 3D interne sont clipsés sur toute la silhouette soufflée)
    function traceOrb(ctx, R0, wobFreq, wobAmp, t) {
      ctx.beginPath();
      if (!(wobAmp > 0)) { ctx.arc(0, 0, R0, 0, TAU); return; }
      for (let i = 0; i <= 56; i++) {
        const a = (i / 56) * TAU;
        const wob = 1 + wobAmp * Math.sin(wobFreq * a + t);
        const px = Math.cos(a) * R0 * wob, py = Math.sin(a) * R0 * wob;
        if (i) ctx.lineTo(px, py); else ctx.moveTo(px, py);
      }
      ctx.closePath();
    }

    function traceKumoCloud(ctx, R0, t, still, lvl) {
      // Nuage soufflé à 4 lobes harmonieux (plus large que haut, dessous doux et moelleux)
      const puff = still ? 0 : Math.sin(t * 1.9) * 0.025 + lvl * 0.04;
      const rx = R0 * (1.24 + puff), ry = R0 * (0.94 + puff * 0.7);
      ctx.beginPath();
      ctx.moveTo(-rx * 0.64, ry * 0.60);
      ctx.bezierCurveTo(-rx * 1.12, ry * 0.58, -rx * 1.12, -ry * 0.24, -rx * 0.60, -ry * 0.30);
      ctx.bezierCurveTo(-rx * 0.42, -ry * 1.02, rx * 0.42, -ry * 1.02, rx * 0.60, -ry * 0.30);
      ctx.bezierCurveTo(rx * 1.12, -ry * 0.24, rx * 1.12, ry * 0.58, rx * 0.64, ry * 0.60);
      ctx.bezierCurveTo(rx * 0.28, ry * 0.90, -rx * 0.28, ry * 0.90, -rx * 0.64, ry * 0.60);
      ctx.closePath();
    }

    function traceLumaSpirit(ctx, R0, t, still, lvl) {
      // Dôme translucide fluide prolongeant vers 4 lobes ondulants façon méduse kawaii
      const waveA = still ? 0 : t * 3.4;
      const sway = still ? 0 : Math.sin(t * 2.1) * R0 * 0.05;
      const r = R0 * (1.01 + lvl * 0.03);
      ctx.beginPath();
      ctx.moveTo(-r, r * 0.14);
      ctx.bezierCurveTo(-r * 1.02, -r * 0.72, -r * 0.52, -r * 1.04, 0, -r * 1.04);
      ctx.bezierCurveTo(r * 0.52, -r * 1.04, r * 1.02, -r * 0.72, r, r * 0.14);
      ctx.quadraticCurveTo(r * 1.06, r * 0.64, r * 0.92 + sway * 0.4, r * 0.78 + Math.sin(waveA) * r * 0.08);
      const pts = [-0.88, -0.44, 0.0, 0.44, 0.88];
      for (let i = pts.length - 1; i > 0; i--) {
        const x1 = pts[i] * r + sway, x0 = pts[i - 1] * r + sway;
        const xm = (x1 + x0) / 2;
        const d1 = Math.sin(waveA + i * 1.55) * r * (0.09 + lvl * 0.06);
        const d0 = Math.sin(waveA + (i - 1) * 1.55) * r * (0.09 + lvl * 0.06);
        const valleyY = r * 0.62 + (d1 + d0) * 0.5;
        const crestY = r * 1.04 + d0;
        ctx.quadraticCurveTo(xm, valleyY, x0, crestY);
      }
      ctx.quadraticCurveTo(-r * 1.05, r * 0.66, -r, r * 0.14);
      ctx.closePath();
    }

    function drawGlassEar(ctx, T, x0, y0, x1, y1, x2, y2, innerScale) {
      // Oreille de verre soufflé reliée à l'orbe principal
      const mx = (x0 + x1 + x2) / 3, my = (y0 + y1 + y2) / 3;
      const rad = Math.max(12, Math.hypot(x1 - x0, y1 - y0));
      ctx.beginPath();
      ctx.moveTo(x0, y0);
      ctx.quadraticCurveTo(x1, y1, x2, y2);
      ctx.closePath();
      const g = ctx.createRadialGradient(mx, my, 2, mx, my, rad);
      g.addColorStop(0, T.f2);
      g.addColorStop(0.65, T.f3);
      g.addColorStop(1, T.f4);
      ctx.fillStyle = g;
      ctx.fill();
      ctx.lineWidth = 2.0; ctx.strokeStyle = T.rim; ctx.stroke();

      if (innerScale > 0) {
        const cx = mx, cy = my;
        ctx.beginPath();
        ctx.moveTo(cx + (x0 - cx) * innerScale, cy + (y0 - cy) * innerScale);
        ctx.quadraticCurveTo(cx + (x1 - cx) * innerScale, cy + (y1 - cy) * innerScale,
          cx + (x2 - cx) * innerScale, cy + (y2 - cy) * innerScale);
        ctx.closePath();
        ctx.fillStyle = T.innerEar;
        ctx.fill();
      }
    }

    function drawGoldStroke(ctx, T, x0, y0, cx, cy, x1, y1, lw) {
      ctx.save();
      ctx.lineCap = "round";
      ctx.shadowColor = T.eyeSh; ctx.shadowBlur = 3.5; ctx.shadowOffsetY = 1.2;
      const g = ctx.createLinearGradient(x0, y0, x1, y1);
      g.addColorStop(0, T.o1); g.addColorStop(0.5, T.o3); g.addColorStop(1, T.o2);
      ctx.beginPath();
      ctx.moveTo(x0, y0);
      ctx.quadraticCurveTo(cx, cy, x1, y1);
      ctx.lineWidth = lw;
      ctx.strokeStyle = g;
      ctx.stroke();
      ctx.restore();
    }

    function paintGlassAppendages(ctx, variant, mood, T, R0, t, still, lvl, trick) {
      // Oreilles / ailes / queue derrière ou intégrées à la silhouette principale
      if (variant === "neko") {
        // Queue de chaton translucide derrière qui s'anime au repos ou lors de la poursuite de queue
        const chase = trick === "tail_chase";
        const wag = still ? 0 : Math.sin(t * (chase ? 8.5 : 3.2)) * (chase ? 0.65 : 0.25);
        ctx.save();
        ctx.rotate(wag);
        ctx.lineCap = "round";
        ctx.beginPath();
        ctx.moveTo(R0 * 0.74, R0 * 0.42);
        ctx.bezierCurveTo(R0 * 1.28, R0 * 0.36, R0 * 1.38, -R0 * 0.20, R0 * 1.06, -R0 * 0.36);
        ctx.lineWidth = Math.max(7, R0 * 0.16);
        ctx.strokeStyle = T.f3;
        ctx.stroke();
        ctx.lineWidth = Math.max(2.2, R0 * 0.04);
        ctx.strokeStyle = T.rim;
        ctx.stroke();
        // Pointe dorée lumineuse au bout de la queue
        ctx.beginPath();
        ctx.arc(R0 * 1.06, -R0 * 0.36, Math.max(4.5, R0 * 0.095), 0, TAU);
        ctx.fillStyle = T.o3; ctx.fill();
        ctx.restore();

        // Deux oreilles triangulaires douces en verre soufflé
        const earWig = still ? 0 : (mood === "happy" || mood === "love" ? Math.sin(t * 14) * 0.11 : Math.sin(t * 3.8) * lvl * 0.08);
        const droop = mood === "sleep" ? 0.24 : 0;
        for (const s of [-1, 1]) {
          ctx.save();
          ctx.rotate(s * (0.04 + earWig * (s > 0 ? 1 : -0.8) + droop));
          drawGlassEar(ctx, T, s * R0 * 0.26, -R0 * 0.86, s * R0 * 0.88, -R0 * 1.44, s * R0 * 0.90, -R0 * 0.34, 0.56);
          ctx.restore();
        }
      } else if (variant === "usagi") {
        // Grandes oreilles souples de lapin ; l'oreille droite bascule avec charme
        const flop = trick === "ear_flop" ? (still ? 0.5 : ease01(Math.sin(((t % 4.5) / 4.5) * PI))) : 0;
        const sleepDroop = mood === "sleep" ? 0.38 : 0;
        const hopLag = still ? 0 : Math.sin(t * 5.2) * (mood === "listen" ? 0.09 : 0.04) + lvl * 0.08;
        for (const s of [-1, 1]) {
          ctx.save();
          ctx.translate(s * R0 * 0.34, -R0 * 0.72);
          ctx.rotate(s * (0.12 + sleepDroop + (s > 0 ? flop * 0.52 : -hopLag)) - (s < 0 ? hopLag * 0.5 : 0));
          ctx.beginPath();
          ctx.ellipse(0, -R0 * 0.32, R0 * 0.19, R0 * 0.37, s * 0.05, 0, TAU);
          const g = ctx.createRadialGradient(-R0 * 0.05, -R0 * 0.38, 2, 0, -R0 * 0.32, R0 * 0.37);
          g.addColorStop(0, T.f1); g.addColorStop(0.65, T.f3); g.addColorStop(1, T.f4);
          ctx.fillStyle = g; ctx.fill();
          ctx.lineWidth = 2.0; ctx.strokeStyle = T.rim; ctx.stroke();
          ctx.beginPath();
          ctx.ellipse(0, -R0 * 0.31, R0 * 0.09, R0 * 0.23, s * 0.05, 0, TAU);
          ctx.fillStyle = T.innerEar; ctx.fill();
          ctx.restore();
        }
      } else if (variant === "kuma") {
        // Deux oreilles rondes d'ourson sur le haut des épaules
        const wig = still ? 0 : Math.sin(t * 4.8) * (mood === "happy" || mood === "love" ? 0.09 : lvl * 0.05);
        for (const s of [-1, 1]) {
          ctx.save();
          ctx.translate(s * R0 * 0.72, -R0 * 0.68);
          ctx.rotate(s * wig);
          ctx.beginPath(); ctx.arc(0, 0, R0 * 0.31, 0, TAU);
          const g = ctx.createRadialGradient(-4, -4, 2, 0, 0, R0 * 0.31);
          g.addColorStop(0, T.f1); g.addColorStop(0.62, T.f3); g.addColorStop(1, T.f4);
          ctx.fillStyle = g; ctx.fill();
          ctx.lineWidth = 2.0; ctx.strokeStyle = T.rim; ctx.stroke();
          ctx.beginPath(); ctx.arc(0, 0, R0 * 0.16, 0, TAU);
          ctx.fillStyle = T.innerEar; ctx.fill();
          ctx.restore();
        }
      } else if (variant === "owl") {
        // Petites ailes translucides de hibou : battent joyeusement pendant wing_stretch / happy / speak / listen !
        const stretch = trick === "wing_stretch";
        const flapFreq = stretch ? 13 : mood === "happy" || mood === "notify" ? 11 : 6;
        const flapAmp = stretch ? 0.56 : (mood === "happy" || mood === "notify" ? 0.42 : mood === "speak" || mood === "listen" ? 0.14 + lvl * 0.34 : 0.04);
        const flap = still ? 0 : Math.abs(Math.sin(t * flapFreq)) * flapAmp;
        for (const s of [-1, 1]) {
          ctx.save();
          ctx.translate(s * R0 * 0.88, R0 * 0.02);
          ctx.rotate(s * (-0.16 - flap));
          ctx.beginPath();
          ctx.ellipse(s * R0 * 0.10, R0 * 0.24, R0 * 0.19, R0 * 0.42, s * -0.18, 0, TAU);
          const g = ctx.createRadialGradient(0, R0 * 0.16, 2, s * R0 * 0.10, R0 * 0.24, R0 * 0.42);
          g.addColorStop(0, T.f1); g.addColorStop(0.65, T.f3); g.addColorStop(1, T.f4);
          ctx.fillStyle = g; ctx.fill();
          ctx.lineWidth = 2.0; ctx.strokeStyle = T.rim; ctx.stroke();
          ctx.restore();
        }
      }
    }

    function paintKumoBackdrop(ctx, T, R0, wKind, isDay, t, still, mood) {
      // Soleil / lune / petit soleil qui passe une tête / arc-en-ciel derrière Kumo
      if (mood === "love" || mood === "happy") {
        // Mini arc-en-ciel doré-pastel au câlin
        const cols = ["rgba(255,152,174,0.62)", "rgba(255,212,118,0.68)", "rgba(148,224,186,0.58)"];
        for (let c = 0; c < cols.length; c++) {
          ctx.beginPath();
          ctx.arc(0, R0 * 0.10, R0 * (1.26 - c * 0.10), PI * 1.12, PI * 1.88);
          ctx.lineWidth = 4.2; ctx.lineCap = "round"; ctx.strokeStyle = cols[c]; ctx.stroke();
        }
      }
      if (wKind === "sun") {
        if (isDay) {
          // 12 rayons solaires dorés qui tournent doucement autour de Kumo transformé en soleil radieux
          const rot = still ? 0 : t * 0.45;
          ctx.save();
          ctx.rotate(rot);
          for (let i = 0; i < 12; i++) {
            const a = (i / 12) * TAU;
            const pulse = still ? 1 : 0.92 + 0.14 * Math.sin(t * 3.2 + i * 0.8);
            const r1 = R0 * 1.08, r2 = R0 * (1.28 * pulse);
            ctx.beginPath();
            ctx.moveTo(Math.cos(a) * r1, Math.sin(a) * r1);
            ctx.lineTo(Math.cos(a) * r2, Math.sin(a) * r2);
            ctx.lineWidth = 5.2; ctx.lineCap = "round";
            ctx.strokeStyle = i % 2 === 0 ? T.o3 : T.o2;
            ctx.stroke();
          }
          ctx.restore();
        } else {
          // Nuit claire : croissant de lune doré et étoiles scintillantes
          ctx.save();
          ctx.translate(R0 * 0.92, -R0 * 0.72);
          ctx.fillStyle = T.o3;
          ctx.beginPath(); ctx.arc(0, 0, R0 * 0.24, 0, TAU); ctx.fill();
          ctx.globalCompositeOperation = "destination-out";
          ctx.beginPath(); ctx.arc(R0 * 0.10, -R0 * 0.06, R0 * 0.20, 0, TAU); ctx.fill();
          ctx.globalCompositeOperation = "source-over";
          ctx.restore();
          const stars = [[-R0 * 0.96, -R0 * 0.64], [-R0 * 0.72, -R0 * 0.98], [R0 * 1.12, -R0 * 0.22]];
          for (let i = 0; i < stars.length; i++) {
            const al = still ? 0.85 : 0.45 + 0.55 * Math.abs(Math.sin(t * 2.5 + i * 1.7));
            ctx.globalAlpha = al; ctx.fillStyle = CREAM;
            ctx.beginPath(); ctx.arc(stars[i][0], stars[i][1], 2.8 + (i % 2), 0, TAU); ctx.fill();
          }
          ctx.globalAlpha = 1;
        }
      } else if (wKind === "partly" || (wKind === "auto" && !still && Math.sin(t * 0.45) > 0.25)) {
        // Petit soleil doré espiègle qui passe la tête derrière l'épaule droite du nuage
        const peek = wKind === "partly" ? 1 : ease01((Math.sin(t * 0.45) - 0.25) / 0.75);
        ctx.save();
        ctx.translate(R0 * (0.68 + 0.20 * peek), -R0 * (0.52 + 0.18 * peek));
        ctx.globalAlpha = 0.95 * peek;
        const sg = ctx.createRadialGradient(-3, -3, 2, 0, 0, R0 * 0.36);
        sg.addColorStop(0, CREAM); sg.addColorStop(0.55, T.o3); sg.addColorStop(1, T.o1);
        ctx.beginPath(); ctx.arc(0, 0, R0 * 0.34, 0, TAU); ctx.fillStyle = sg; ctx.fill();
        for (let i = 0; i < 8; i++) {
          const a = (i / 8) * TAU + (still ? 0 : t * 0.7);
          ctx.beginPath();
          ctx.moveTo(Math.cos(a) * R0 * 0.40, Math.sin(a) * R0 * 0.40);
          ctx.lineTo(Math.cos(a) * R0 * 0.50, Math.sin(a) * R0 * 0.50);
          ctx.lineWidth = 2.6; ctx.lineCap = "round"; ctx.strokeStyle = T.o3; ctx.stroke();
        }
        ctx.restore();
      }
    }

    function paintKumoWeatherFx(ctx, T, R0, wKind, t, still, compact) {
      if (compact) return;
      if (wKind === "rain" || wKind === "storm") {
        // Gouttes de pluie cristallines & reflets d'éclaboussure sous le nuage
        const xs = [-0.62, -0.22, 0.20, 0.58];
        for (let i = 0; i < xs.length; i++) {
          const p = still ? (0.25 + i * 0.18) % 1 : (t * 1.45 + i * 0.27) % 1;
          const x = xs[i] * R0, y = R0 * (0.78 + p * 0.52);
          ctx.save();
          ctx.globalAlpha = Math.sin(p * PI) * 0.94;
          ctx.fillStyle = i % 2 === 0 ? "#2f8ee6" : "#d9a422";
          ctx.strokeStyle = i % 2 === 0 ? "rgba(24,79,140,0.45)" : T.rim;
          ctx.lineWidth = 1.1;
          ctx.beginPath();
          ctx.moveTo(x, y - 6.5);
          ctx.quadraticCurveTo(x + 4.4, y + 1, x, y + 6);
          ctx.quadraticCurveTo(x - 4.4, y + 1, x, y - 6.5);
          ctx.fill(); ctx.stroke();
          ctx.restore();
        }
      }
      if (wKind === "storm") {
        // Éclair doré brillant sous le nuage (flash rythmique ou fixe en capture)
        const flash = still ? 1 : Math.max(0, Math.sin(t * 3.1) - 0.35) / 0.65;
        if (flash > 0.05) {
          ctx.save();
          ctx.globalAlpha = Math.min(1, flash * 1.15);
          ctx.shadowColor = T.o3; ctx.shadowBlur = 10;
          ctx.strokeStyle = CREAM; ctx.fillStyle = T.o3;
          ctx.beginPath();
          ctx.moveTo(R0 * 0.08, R0 * 0.58);
          ctx.lineTo(-R0 * 0.14, R0 * 0.94);
          ctx.lineTo(R0 * 0.04, R0 * 0.94);
          ctx.lineTo(-R0 * 0.12, R0 * 1.32);
          ctx.lineTo(R0 * 0.22, R0 * 0.84);
          ctx.lineTo(R0 * 0.03, R0 * 0.84);
          ctx.closePath();
          ctx.fill(); ctx.lineWidth = 1.6; ctx.stroke();
          ctx.restore();
        }
      }
      if (wKind === "snow") {
        // Flocons crème/or légers en zigzag sinusoïdal
        const xs = [-0.66, -0.30, 0.06, 0.42, 0.70];
        for (let i = 0; i < xs.length; i++) {
          const p = still ? (0.2 + i * 0.19) % 1 : (t * 0.65 + i * 0.21) % 1;
          const x = xs[i] * R0 + Math.sin(p * TAU + i) * 7;
          const y = R0 * (0.76 + p * 0.56);
          ctx.save();
          ctx.globalAlpha = Math.sin(p * PI) * 0.96;
          ctx.lineCap = "round";
          for (let k = 0; k < 3; k++) {
            const a = (k / 3) * PI + (still ? 0 : t + i);
            const dx = Math.cos(a) * 4.8, dy = Math.sin(a) * 4.8;
            ctx.beginPath();
            ctx.moveTo(x - dx, y - dy);
            ctx.lineTo(x + dx, y + dy);
            ctx.strokeStyle = "rgba(64,104,132,0.58)"; ctx.lineWidth = 3.4; ctx.stroke();
            ctx.strokeStyle = CREAM; ctx.lineWidth = 1.8; ctx.stroke();
          }
          ctx.restore();
        }
      }
      if (wKind === "fog" || wKind === "cloudy") {
        // Rubans de brume nacrés doux
        const shift = still ? 0 : Math.sin(t * 1.3) * 8;
        ctx.save();
        ctx.globalAlpha = wKind === "fog" ? 0.58 : 0.30;
        ctx.strokeStyle = CREAM; ctx.lineCap = "round"; ctx.lineWidth = 4.2;
        ctx.beginPath(); ctx.moveTo(-R0 * 0.72 + shift, R0 * 0.84); ctx.lineTo(R0 * 0.32 + shift, R0 * 0.84); ctx.stroke();
        ctx.beginPath(); ctx.moveTo(-R0 * 0.30 - shift, R0 * 0.98); ctx.lineTo(R0 * 0.70 - shift, R0 * 0.98); ctx.stroke();
        ctx.restore();
      }
    }

    function paintAccessories(ctx, variant, mood, T, R0, t, still, compact, lvl, eyeShiftX, eyeShiftY, headRot, trick) {
      // Moustaches, bec, monocle, nœud papillon, chapeau melon, tasse de thé, pelote de laine, étincelles !
      if (variant === "neko") {
        // Fines moustaches dorées façon bijou sur chaque joue
        const wig = still ? 0 : Math.sin(t * (mood === "speak" || mood === "happy" ? 11 : 3)) * 1.4;
        for (const s of [-1, 1]) {
          const bx = eyeShiftX + s * 32, by = eyeShiftY + 6;
          drawGoldStroke(ctx, T, bx, by - 2, bx + s * 15, by - 5 + wig, bx + s * 28, by - 2 + wig * 1.4, 2.3);
          drawGoldStroke(ctx, T, bx - s * 2, by + 6, bx + s * 14, by + 6 - wig * 0.6, bx + s * 26, by + 10 - wig, 2.1);
        }
        if (!compact && trick === "yarn") {
          // Pelote de laine dorée qui roule joyeusement devant Neko + petite patte qui joue avec !
          const bx = Math.sin(t * 2.1) * R0 * 0.56;
          const bounce = Math.abs(Math.sin(t * 4.2)) * 5;
          const by = R0 * 0.98 - bounce;
          // Fil doré ondulant
          drawGoldStroke(ctx, T, bx, by + 5, bx - 18, by + 12, bx - 36, by + 3 + Math.sin(t * 5) * 4, 2.0);
          ctx.save();
          ctx.translate(bx, by);
          ctx.rotate(bx * 0.08);
          ctx.beginPath(); ctx.arc(0, 0, 12.5, 0, TAU);
          const yg = ctx.createRadialGradient(-4, -4, 2, 0, 0, 12.5);
          yg.addColorStop(0, CREAM); yg.addColorStop(0.45, T.o3); yg.addColorStop(1, T.o1);
          ctx.fillStyle = yg; ctx.fill();
          ctx.lineWidth = 1.6; ctx.strokeStyle = T.rim; ctx.stroke();
          ctx.strokeStyle = T.o1; ctx.lineWidth = 1.4;
          ctx.beginPath(); ctx.arc(-2, -1, 8.5, -0.4, 2.4); ctx.stroke();
          ctx.beginPath(); ctx.arc(3, 2, 7.5, 1.4, 4.4); ctx.stroke();
          ctx.restore();
          // Petite patte de verre qui tapote vers la pelote
          ctx.save();
          ctx.translate(bx * 0.55, R0 * 0.80 - bounce * 0.7);
          ctx.beginPath(); ctx.ellipse(0, 0, 9, 7, -0.3, 0, TAU);
          ctx.fillStyle = T.f3; ctx.fill();
          ctx.lineWidth = 1.6; ctx.strokeStyle = T.rim; ctx.stroke();
          ctx.restore();
        }
      } else if (variant === "owl") {
        // Petites aigrettes + lunettes subtiles + bec bijou doré (tournent ensemble lors de head_180 !)
        ctx.save();
        ctx.rotate(headRot);
        for (const s of [-1, 1]) {
          drawGlassEar(ctx, T, s * R0 * 0.42, -R0 * 0.84, s * R0 * 0.90, -R0 * 1.24, s * R0 * 0.78, -R0 * 0.62, 0.45);
          ctx.beginPath();
          ctx.arc(eyeShiftX + s * 20, eyeShiftY, 22, 0, TAU);
          ctx.lineWidth = 1.3; ctx.strokeStyle = "rgba(255,246,223,0.34)"; ctx.stroke();
        }
        // Bec bijou en losange doré
        const open = mood === "speak" ? lvl * 2.6 : 0;
        const bx = eyeShiftX, by = eyeShiftY + 12;
        ctx.save();
        ctx.shadowColor = T.eyeSh; ctx.shadowBlur = 4; ctx.shadowOffsetY = 1.5;
        const bg = ctx.createLinearGradient(bx - 6, by - 5, bx + 6, by + 10);
        bg.addColorStop(0, T.o3); bg.addColorStop(0.55, T.o2); bg.addColorStop(1, T.o1);
        ctx.fillStyle = bg;
        ctx.beginPath();
        ctx.moveTo(bx, by - 6);
        ctx.lineTo(bx + 7, by + 1);
        ctx.lineTo(bx, by + 10 + open);
        ctx.lineTo(bx - 7, by + 1);
        ctx.closePath();
        ctx.fill();
        ctx.restore();
        ctx.restore();
        if (!compact && trick === "wing_stretch") {
          // 3 petites étincelles de plume dorée quand il bat des ailes
          for (let i = 0; i < 3; i++) {
            const p = (t * 1.1 + i * 0.33) % 1;
            ctx.save();
            ctx.globalAlpha = Math.sin(p * PI) * 0.85;
            ctx.fillStyle = T.o3;
            ctx.beginPath();
            ctx.ellipse((i - 1) * R0 * 0.95, R0 * (0.2 + p * 0.5), 4, 2, p * 3, 0, TAU);
            ctx.fill();
            ctx.restore();
          }
        }
      } else if (variant === "butler") {
        // 1. Moustache bijou dorée sous les yeux
        const mWig = still ? 0 : (mood === "speak" ? Math.sin(t * 15) * lvl * 0.08 : trick === "hat_tip" ? 0.07 : 0);
        const mx = eyeShiftX, my = eyeShiftY + 21;
        ctx.save();
        ctx.translate(mx, my);
        ctx.rotate(mWig);
        ctx.shadowColor = T.eyeSh; ctx.shadowBlur = 4.5; ctx.shadowOffsetY = 1.5;
        const mg = ctx.createLinearGradient(-22, -4, 22, 6);
        mg.addColorStop(0, T.o1); mg.addColorStop(0.5, T.o3); mg.addColorStop(1, T.o2);
        ctx.fillStyle = mg;
        for (const s of [-1, 1]) {
          ctx.beginPath();
          ctx.moveTo(0, -1.5);
          ctx.bezierCurveTo(s * 6, -7, s * 17, -4, s * 22, 1.5);
          ctx.bezierCurveTo(s * 24, 3.5, s * 20, 6.5, s * 17.5, 4.2);
          ctx.bezierCurveTo(s * 14, 1.5, s * 7, 4.5, 0, 2.2);
          ctx.closePath();
          ctx.fill();
        }
        ctx.restore();

        // 2. Monocle doré + fine chaînette (pendant think, ask ou monocle idle)
        const showMonocle = !compact && (mood === "think" || mood === "ask" || mood === "curious" || trick === "monocle");
        if (showMonocle) {
          const ox = eyeShiftX + 21, oy = eyeShiftY;
          ctx.save();
          ctx.shadowColor = T.eyeSh; ctx.shadowBlur = 4;
          ctx.beginPath(); ctx.arc(ox, oy, 15.5, 0, TAU);
          ctx.lineWidth = 2.4; ctx.strokeStyle = T.o3; ctx.stroke();
          ctx.beginPath(); ctx.moveTo(ox + 15, oy + 4);
          ctx.quadraticCurveTo(ox + 23, oy + 26, ox + 17, oy + 44);
          ctx.lineWidth = 1.3; ctx.strokeStyle = T.o2; ctx.stroke();
          ctx.restore();
        }

        // 3. Petit nœud papillon bijou doré au menton
        const bowGlow = still ? 1 : 1 + Math.sin(t * 4) * 0.04;
        ctx.save();
        ctx.translate(0, R0 * 0.94);
        ctx.scale(bowGlow, bowGlow);
        ctx.shadowColor = T.eyeSh; ctx.shadowBlur = 5; ctx.shadowOffsetY = 1.5;
        const bg = ctx.createLinearGradient(-15, -7, 15, 7);
        bg.addColorStop(0, T.o1); bg.addColorStop(0.5, T.o3); bg.addColorStop(1, T.o2);
        ctx.fillStyle = bg;
        for (const s of [-1, 1]) {
          ctx.beginPath();
          ctx.moveTo(0, 0);
          ctx.lineTo(s * 15.5, -8.5);
          ctx.quadraticCurveTo(s * 18.5, 0, s * 15.5, 8.5);
          ctx.closePath();
          ctx.fill();
        }
        ctx.beginPath(); ctx.arc(0, 0, 4.0, 0, TAU); ctx.fillStyle = CREAM; ctx.fill();
        ctx.restore();

        // 4. Chapeau melon brillant (se soulève avec distinction pour saluer !)
        const hatLift = still ? 0
          : trick === "hat_tip" ? ease01(Math.sin(((t % 5) / 5) * PI)) * 16
            : (mood === "happy" || mood === "love" || mood === "notify" ? Math.abs(Math.sin(t * 4.5)) * 13
              : mood === "sleep" ? -4 : mood === "speak" ? lvl * 5 : 0);
        const hatTilt = trick === "hat_tip" ? 0.56 - (hatLift / 16) * 0.16 : mood === "ask" ? 0.44 : 0.58;
        ctx.save();
        ctx.translate(R0 * 0.44 + hatLift * 0.35, -R0 * 0.72 - hatLift);
        ctx.rotate(hatTilt);
        ctx.shadowColor = T.eyeSh; ctx.shadowBlur = 6; ctx.shadowOffsetY = 2;
        // Calotte du melon
        const hg = ctx.createRadialGradient(-6, -18, 2, 0, -11, 28);
        hg.addColorStop(0, T.f1); hg.addColorStop(0.5, T.hatMid); hg.addColorStop(1, T.hatRim);
        ctx.beginPath();
        ctx.moveTo(-20, 0);
        ctx.bezierCurveTo(-20, -28, 20, -28, 20, 0);
        ctx.closePath();
        ctx.fillStyle = hg; ctx.fill();
        ctx.lineWidth = 1.6; ctx.strokeStyle = T.rim; ctx.stroke();
        // Ruban doré du chapeau
        ctx.beginPath();
        ctx.rect(-19, -6, 38, 4.8);
        ctx.fillStyle = T.o2; ctx.fill();
        // Bord incurvé du chapeau melon
        ctx.beginPath();
        ctx.ellipse(0, 0.5, 29, 6.8, 0, 0, TAU);
        ctx.fillStyle = T.hatRim; ctx.fill();
        ctx.lineWidth = 1.5; ctx.strokeStyle = T.o1; ctx.stroke();
        // Reflet vitré sur la calotte
        ctx.beginPath();
        ctx.ellipse(-6, -12, 6, 3, -0.45, 0, TAU);
        ctx.fillStyle = "rgba(255,246,223,0.42)"; ctx.fill();
        ctx.restore();

        // 5. Tasse de thé fumante (moment calme du majordome)
        if (!compact && trick === "tea_time") {
          const tx = -R0 * 0.96, ty = R0 * 0.74 + Math.sin(t * 2.5) * 2.5;
          ctx.save();
          ctx.translate(tx, ty);
          // Soucoupe
          ctx.beginPath(); ctx.ellipse(0, 9, 15, 4, 0, 0, TAU);
          ctx.fillStyle = T.o2; ctx.fill();
          // Tasse crème & liseré or
          ctx.beginPath();
          ctx.moveTo(-10, -4); ctx.lineTo(10, -4);
          ctx.bezierCurveTo(10, 7, -10, 7, -10, -4);
          ctx.fillStyle = CREAM; ctx.fill();
          ctx.lineWidth = 1.6; ctx.strokeStyle = T.o1; ctx.stroke();
          // Anse
          ctx.beginPath(); ctx.arc(10.5, 0.5, 4.5, -PI / 2, PI / 2); ctx.stroke();
          // Vapeur douce
          for (let k = 0; k < 2; k++) {
            const sp = (t * 0.9 + k * 0.5) % 1;
            ctx.globalAlpha = Math.sin(sp * PI) * 0.72;
            ctx.beginPath();
            ctx.moveTo(-3 + k * 6, -7 - sp * 14);
            ctx.quadraticCurveTo(k === 0 ? -7 : 7, -13 - sp * 14, -2 + k * 5, -19 - sp * 14);
            ctx.lineWidth = 1.8; ctx.strokeStyle = CREAM; ctx.stroke();
          }
          ctx.restore();
        }
      }
    }

    function paint(ctx, w, opts) {
      if (!ctx || !w) return;
      const o = opts || {};
      const variant = VARIANTS.includes(o.variant) ? o.variant : defaultVariant;
      const tintKey = TINTS[o.tint] ? o.tint : defaultTint;
      const T = TINTS[tintKey];
      const mood = SHAPES[o.mood] ? o.mood : "rest";
      const spec = SHAPES[mood];
      const t = Number(o.t) || 0;
      const still = !!o.still;
      const compact = w < 38;
      const lvl = Math.min(1, Math.max(0, Number(o.level) || 0));
      const blink = Math.min(1, Math.max(0, Number(o.blink) || 0));
      const fx = Math.min(1, Math.max(-1, Number(o.fx) || 0));
      const fy = Math.min(1, Math.max(-1, Number(o.fy) || 0));
      const wInfo = o.weather && typeof o.weather === "object" ? o.weather : weatherState;
      const wKind = wInfo && wInfo.kind ? wInfo.kind : "auto";
      const isDay = !wInfo || wInfo.day !== false;

      // Détermine automatiquement l'animation signature du compagnon au repos (ou utilise o.trick)
      let trick = typeof o.trick === "string" ? o.trick : "";
      if (!trick && !still && !compact && mood === "rest") {
        const slot = t % 24;
        if (variant === "neko") trick = slot > 16 ? "tail_chase" : slot > 7 && slot <= 14 ? "yarn" : "";
        else if (variant === "owl") trick = slot > 15 && slot <= 21 ? "head_180" : slot > 6 && slot <= 12 ? "wing_stretch" : "";
        else if (variant === "butler") trick = slot > 17 ? "tea_time" : slot > 10 && slot <= 15 ? "monocle" : slot > 4 && slot <= 9 ? "hat_tip" : "";
        else if (variant === "usagi") trick = slot > 14 && slot <= 19 ? "ear_flop" : slot > 6 && slot <= 11 ? "double_hop" : "";
        else if (variant === "kuma") trick = slot > 14 && slot <= 20 ? "hug" : "";
        else if (variant === "luma") trick = slot > 12 ? "fireflies" : "";
      }

      const sc = w / (compact ? 196 : 232);
      // Sautillements kawaii + mouvements propres à chaque espèce
      let hopY = 0, sqX = 1, sqY = 1, tilt = 0, orbSpin = 0;
      if (!still && !compact) {
        if (mood === "happy" || mood === "love" || mood === "notify" || trick === "double_hop") {
          const cyc = (t * 1.45) % 1;
          const jump = cyc < 0.62 ? Math.abs(Math.sin((cyc / 0.62) * PI)) : 0;
          const land = cyc >= 0.62 && cyc < 0.82 ? Math.sin(((cyc - 0.62) / 0.20) * PI) : 0;
          hopY = -jump * (mood === "notify" ? 15 : 13);
          sqY = 1 + jump * 0.08 - land * 0.11;
          sqX = 1 - jump * 0.06 + land * 0.10;
          tilt = Math.sin(t * 5.2) * 0.06;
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
          sqX = 1 + wob * 0.09; sqY = 1 - wob * 0.09;
          tilt = Math.sin(t * 9.5) * 0.18;
        } else if (mood === "curious") {
          hopY = Math.sin(t * 3.0) * 3;
          tilt = 0.12 + fx * 0.14;
        } else if (mood === "sleep") {
          sqY = 0.96 + Math.sin(t * 0.9) * 0.02;
          sqX = 1.03 - Math.sin(t * 0.9) * 0.02;
          hopY = 5;
        } else {
          sqY = 1 + Math.sin(t * 1.55) * 0.015;
          sqX = 1 - Math.sin(t * 1.55) * 0.012;
          tilt = fx * 0.08;
          if (variant === "kumo" || variant === "luma") hopY = -4 + Math.sin(t * 1.9) * 4.5;
          if (trick === "tail_chase") {
            const sp = Math.sin(t * 6.5);
            tilt += sp * 0.20;
            orbSpin = sp * 0.25;
            hopY = -Math.abs(Math.sin(t * 6.5)) * 5;
          } else if (trick === "wing_stretch") {
            hopY = -6 - Math.abs(Math.sin(t * 13)) * 6;
            sqY = 1.04; sqX = 0.97;
          } else if (trick === "hug") {
            const p = ease01(Math.sin(((t % 6) / 6) * PI));
            sqX = 1 + p * 0.07; sqY = 1 - p * 0.05;
          }
        }
      }

      // Expansion monotone liée à la voix (16,5 % à niveau 1, garantit une excellente lisibilité sonore sur les 8 compagnons)
      const R0 = 68 * (1 + (mood === "listen" || mood === "speak" ? lvl * 0.165 : 0));

      ctx.save();
      const usagiY = variant === "usagi" ? (compact ? 10 : 14) : 0;
      ctx.translate(w / 2, w / 2 + (compact ? usagiY : (-2 + usagiY) * sc));
      ctx.scale(sc, sc);

      if (!compact && o.shadow !== false) {
        const lift = Math.max(0.60, 1 + hopY / 42);
        const sw = variant === "kumo" ? 64 : 50;
        const rx = sw * lift * sqX, ry = 6.5 * lift;
        ctx.beginPath();
        ctx.ellipse(0, 94, rx, ry, 0, 0, TAU);
        ctx.fillStyle = "rgba(24,38,30," + (0.14 * lift).toFixed(3) + ")";
        ctx.fill();
        // Trame pointilliste Ben-Day discrète sur l'ombre au sol (alpha <= 0.13)
        ctx.save();
        ctx.beginPath();
        ctx.ellipse(0, 94, rx * 1.06, ry * 1.35, 0, 0, TAU);
        ctx.clip();
        ctx.fillStyle = T.rim;
        for (let sx = -rx + 4; sx < rx; sx += 7) {
          for (const sy of [-2.4, 2.4]) {
            const dist = Math.hypot(sx / (rx * 1.05), sy / (ry * 1.4));
            if (dist < 1) {
              ctx.globalAlpha = 0.12 * lift * (1 - dist * 0.65);
              ctx.beginPath();
              ctx.arc(sx + (sy > 0 ? 3.5 : 0), 94 + sy, 1.35, 0, TAU);
              ctx.fill();
            }
          }
        }
        ctx.restore();
      }
      ctx.translate(0, hopY);
      ctx.rotate(tilt + orbSpin);
      ctx.translate(0, R0);
      ctx.scale(sqX, sqY);
      ctx.translate(0, -R0);

      // Halo ambiant doux
      if (!compact) {
        const aura = ctx.createRadialGradient(0, 0, R0 * 0.80, 0, 0, R0 * 1.18);
        const warmAura = mood === "listen" || mood === "think" || mood === "notify" || mood === "interro" || (variant === "kumo" && wKind === "sun" && isDay);
        aura.addColorStop(0, warmAura ? T.auraWarm : T.aura);
        aura.addColorStop(1, "rgba(0,0,0,0)");
        ctx.beginPath(); ctx.arc(0, 0, R0 * 1.18, 0, TAU); ctx.fillStyle = aura; ctx.fill();
      }

      if (variant === "kumo") paintKumoBackdrop(ctx, T, R0, wKind, isDay, t, still, mood);
      paintGlassAppendages(ctx, variant, mood, T, R0, t, still, lvl, trick);

      const drawShellPath = () => {
        if (variant === "kumo" && !(wKind === "sun" && isDay)) traceKumoCloud(ctx, R0, t, still, lvl);
        else if (variant === "luma") traceLumaSpirit(ctx, R0, t, still, lvl);
        else if (compact || still || mood === "rest" || mood === "sleep") traceOrb(ctx, R0, 0, 0, 0);
        else traceOrb(ctx, R0, mood === "speak" ? 6 : 3, mood === "speak" ? lvl * 0.025 : 0.008, t * (mood === "speak" ? 9 : 1.6));
      };

      // Couche 1 : paroi arrière translucide + lueur dorée interne
      ctx.save();
      drawShellPath();
      ctx.clip();
      const back = ctx.createRadialGradient(0, 0, R0 * 0.05, 0, 0, R0 * 1.15);
      back.addColorStop(0, T.b0); back.addColorStop(0.5, T.b1); back.addColorStop(0.8, T.b2); back.addColorStop(1, T.b3);
      ctx.fillStyle = back;
      ctx.fillRect(-R0 * 1.5, -R0 * 1.5, R0 * 3, R0 * 3);

      const stormBoost = variant === "kumo" && wKind === "storm" && !still ? Math.max(0, Math.sin(t * 3.1) - 0.5) * 0.35 : 0;
      const glow = (mood === "sleep" ? 0.16 : mood === "rest" ? 0.28 : 0.36 + lvl * 0.16 + spec.elec * 0.08) + stormBoost;
      const core = ctx.createRadialGradient(0, 4, 2, 0, 0, R0 * 0.82);
      core.addColorStop(0, T.c0 + glow.toFixed(3) + ")");
      core.addColorStop(0.55, T.c1 + (glow * 0.48).toFixed(3) + ")");
      core.addColorStop(1, T.c1 + "0)");
      ctx.fillStyle = core;
      ctx.fillRect(-R0 * 1.5, -R0 * 1.5, R0 * 3, R0 * 3);

      // Couche 2 : morphing des 54 nœuds dorés internes
      const ms = getMorph(ctx, spec.pts);
      const dt = still ? 1 : Math.min(0.1, Math.max(0.016, Math.abs(t - ms.lastT) || 0.03));
      ms.lastT = t;
      const lerp = still ? 1 : Math.min(1, dt * 8.5);
      for (let i = 0; i < NB; i++) {
        const tgt = spec.pts[i], cur = ms.cur[i];
        cur[0] += (tgt[0] - cur[0]) * lerp; cur[1] += (tgt[1] - cur[1]) * lerp; cur[2] += (tgt[2] - cur[2]) * lerp;
      }

      const yaw = mood === "sleep" ? 0.62 : mood === "rest" ? 0.62 + fx * 0.42
        : spec.flat ? (mood === "dizzy" ? t * spec.spin : Math.sin(t * 1.5) * spec.spin) + fx * 0.35
          : 0.62 + (Number(o.yaw) || t * spec.spin) * 0.85 + fx * 0.4;
      const pit = mood === "think" ? 0.38 + Math.sin(t * 0.9) * 0.18 : (spec.flat ? 0.06 : 0.24) - fy * 0.28;
      const cy = Math.cos(yaw), sy = Math.sin(yaw), cx = Math.cos(pit), sx = Math.sin(pit);
      const scaleShape = mood === "sleep" ? 0.82 : (mood === "listen" || mood === "speak") ? (1 + lvl * 0.14) : 1;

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
            const spark = !still && (spec.elec > 0 || variant === "luma" || stormBoost > 0.1)
              ? Math.max(spec.elec, stormBoost * 2.2, variant === "luma" ? 0.45 : 0) * Math.max(0, 1 - Math.abs(((t * 1.9 + l[2]) % 1) - 0.5) * 9)
              : 0;
            ctx.globalAlpha = Math.min(1, ((front ? 0.94 : 0.44) * clarity) + spark * 0.55);
            ctx.beginPath(); ctx.moveTo(a[0], a[1]); ctx.lineTo(b[0], b[1]);
            ctx.lineCap = "round";
            ctx.lineWidth = (front ? 2.4 : 1.4) + spark * 2.0;
            ctx.strokeStyle = spark > 0.35 ? CREAM : front ? (spec.elec > 0.5 ? T.o3 : T.o2) : T.o1;
            ctx.stroke();
          }
        }
        for (let i = 0; i < P.length; i++) {
          const v = P[i];
          if (!spec.flat && (v[2] > 0) !== front) continue;
          if (spec.flat && !front) continue;
          const dc = Math.hypot(v[0], v[1]) / R0;
          const clarity = Math.max(0.48, 1 - Math.pow(dc, 2.2) * 0.48);
          const twinkle = !still && (spec.elec > 0 || variant === "kumo" || variant === "luma")
            ? 0.5 + 0.5 * Math.sin(t * (7 + (i % 5)) + i * 1.7) : 0;
          const twStr = spec.elec > 0 ? spec.elec : 0.45;
          ctx.globalAlpha = Math.min(1, (front ? 0.96 : 0.56) * clarity + twinkle * 0.25 * twStr);
          ctx.beginPath();
          ctx.arc(v[0], v[1], (front ? (2.9 + 1.3 * Math.max(0, v[2])) : 1.9) + twinkle * 1.0 * twStr, 0, TAU);
          ctx.fillStyle = twinkle > 0.72 && twStr > 0.4 ? CREAM : front ? T.o3 : T.o1;
          ctx.fill();
        }
      }
      ctx.globalAlpha = 1;

      // Couche 3 : verre translucide Fresnel + caustique + reflet spéculaire
      const fg = ctx.createRadialGradient(-R0 * 0.08 + fx * 5, -R0 * 0.1 + fy * 4, R0 * 0.04, 0, 0, R0 * 1.15);
      fg.addColorStop(0.00, T.f0); fg.addColorStop(0.46, T.f1); fg.addColorStop(0.74, T.f2); fg.addColorStop(0.91, T.f3); fg.addColorStop(1.00, T.f4);
      ctx.fillStyle = fg;
      ctx.fillRect(-R0 * 1.5, -R0 * 1.5, R0 * 3, R0 * 3);

      const cc = ctx.createRadialGradient(R0 * 0.35, R0 * 0.46, 2, R0 * 0.28, R0 * 0.42, R0 * 0.56);
      cc.addColorStop(0, T.caustic); cc.addColorStop(1, "rgba(0,0,0,0)");
      ctx.fillStyle = cc;
      ctx.fillRect(-R0 * 1.5, -R0 * 1.5, R0 * 3, R0 * 3);

      // Ombre pointilliste Pop-Art / Manga années 70-80 (trame Ben-Day sur le croissant bas-droit, clippée)
      if (!compact) {
        const step = 7.6;
        const lim = R0 * 1.24;
        ctx.fillStyle = T.rim;
        let row = 0;
        for (let py = -R0 * 0.35; py <= lim; py += step * 0.88, row++) {
          const xOff = (row & 1) ? step * 0.5 : 0;
          for (let px = -R0 * 0.55 + xOff; px <= lim; px += step) {
            const shade = (px * 0.58 + py * 0.82) / R0;
            const edge = Math.hypot(px, py) / R0;
            if (shade > 0.36 && edge > 0.52) {
              const str = shade - 0.36;
              ctx.globalAlpha = Math.min(0.32, str * 0.38);
              ctx.beginPath();
              ctx.arc(px, py, Math.min(2.35, 0.75 + str * 2.1), 0, TAU);
              ctx.fill();
            }
          }
        }
        ctx.globalAlpha = 1;
      }

      ctx.save();
      ctx.translate(-R0 * 0.34, -R0 * 0.40);
      ctx.rotate(-0.62);
      ctx.beginPath(); ctx.ellipse(0, 0, R0 * 0.25, R0 * 0.105, 0, 0, TAU);
      const sg = ctx.createLinearGradient(0, -R0 * 0.11, 0, R0 * 0.11);
      sg.addColorStop(0, "rgba(255,248,232,0.54)"); sg.addColorStop(1, "rgba(255,248,232,0.04)");
      ctx.fillStyle = sg; ctx.fill();
      ctx.restore();
      ctx.restore(); // fin clip silhouette

      drawShellPath();
      ctx.lineWidth = compact ? 2.6 : 2.3;
      ctx.strokeStyle = T.rim;
      ctx.stroke();

      // Rotation de tête à 180° du hibou Veilleur (corps & ailes immobiles, tête & yeux à l'envers avec un clignement curieux !)
      let owlHeadRot = 0;
      if (variant === "owl" && trick === "head_180") {
        const u = (t % 6) / 6;
        if (still) owlHeadRot = PI;
        else if (u < 0.22) owlHeadRot = ease01(u / 0.22) * PI;
        else if (u < 0.72) owlHeadRot = PI + Math.sin((u - 0.22) * TAU * 2) * 0.05;
        else owlHeadRot = (1 - ease01((u - 0.72) / 0.28)) * PI;
      }

      // Effets météo sous Kumo (pluie, éclairs, neige, brume)
      if (variant === "kumo") paintKumoWeatherFx(ctx, T, R0, wKind, t, still, compact);

      // Couche 4 : visage kawaii (yeux crème orientés vers le regard, la pelote ou pivotés à 180° sur Veilleur)
      const yarnFocusX = trick === "yarn" && variant === "neko" && !still ? Math.sin(t * 2.1) * 0.65 : 0;
      const tailFocusX = trick === "tail_chase" && variant === "neko" && !still ? Math.cos(t * 6.5) * 0.65 : 0;
      const eyeShiftX = (fx + yarnFocusX + tailFocusX) * 11 + (mood === "ask" || mood === "interro" ? 4.5 : 0);
      const eyeShiftY = (fy + (trick === "yarn" ? 0.35 : 0)) * 9 - 2;
      const eyeSpan = variant === "kumo" || variant === "owl" ? 18.5 : 19.5;

      ctx.save();
      ctx.rotate(owlHeadRot);
      ctx.lineCap = "round";
      for (const s of [-1, 1]) {
        const x = eyeShiftX + s * eyeSpan, y = eyeShiftY;
        if (mood === "sleep" || blink > 0.85) {
          ctx.save();
          ctx.shadowColor = T.eyeSh; ctx.shadowBlur = 5;
          ctx.beginPath(); ctx.moveTo(x - 10, y - 2); ctx.quadraticCurveTo(x, y + 9, x + 10, y - 2);
          ctx.lineWidth = 4.4; ctx.strokeStyle = CREAM; ctx.stroke();
          ctx.restore();
          continue;
        }
        if (mood === "dizzy") {
          ctx.save();
          ctx.translate(x, y); ctx.rotate(t * (s > 0 ? 7.5 : -7.5));
          ctx.shadowColor = T.eyeSh; ctx.shadowBlur = 5;
          ctx.beginPath();
          for (let k = 0; k <= 26; k++) {
            const ang = (k / 26) * TAU * 2.1, rr = (k / 26) * 10.5;
            const px = Math.cos(ang) * rr, py = Math.sin(ang) * rr;
            if (k) ctx.lineTo(px, py); else ctx.moveTo(px, py);
          }
          ctx.lineWidth = 3.0; ctx.strokeStyle = CREAM; ctx.stroke();
          ctx.restore();
          continue;
        }
        if (mood === "happy" || mood === "love" || trick === "hug") {
          ctx.save();
          ctx.shadowColor = T.eyeSh; ctx.shadowBlur = 5;
          ctx.beginPath(); ctx.moveTo(x - 10, y + 4); ctx.quadraticCurveTo(x, y - 11, x + 10, y + 4);
          ctx.lineWidth = 4.4; ctx.strokeStyle = CREAM; ctx.stroke();
          ctx.restore();
          continue;
        }
        let rx = compact ? 10 : 8.5, ry = compact ? 14 : 12.2;
        if (mood === "listen" || mood === "notify" || mood === "interro") { rx *= 1.08; ry *= 1.14; }
        if (mood === "speak") { ry *= 1 + lvl * 0.16; }
        if (mood === "ask" || mood === "interro" || mood === "curious") { ry *= (s > 0 ? 1.18 : 0.90); }
        ry *= Math.max(0.12, 1 - blink);
        ctx.save();
        ctx.translate(x, y);
        ctx.shadowColor = T.eyeSh; ctx.shadowBlur = 6; ctx.shadowOffsetY = 1.5;
        ctx.beginPath(); ctx.ellipse(0, 0, rx, ry, 0, 0, TAU);
        ctx.fillStyle = CREAM; ctx.fill();
        ctx.restore();
      }
      if (mood === "happy" || mood === "love" || mood === "notify" || mood === "dizzy" || variant === "neko" || trick === "hug") {
        const al = mood === "rest" && variant === "neko" ? 0.34 : 0.56;
        for (const s of [-1, 1]) {
          ctx.beginPath(); ctx.ellipse(eyeShiftX + s * 31, eyeShiftY + 13, 8, 4.8, 0, 0, TAU);
          ctx.fillStyle = mood === "dizzy" ? "rgba(255,134,168,0.68)" : al < 0.45 ? "rgba(255,172,194,0.34)" : CREAMPINK;
          ctx.fill();
        }
      }
      ctx.restore(); // fin éventuelle rotation tête 180°

      paintAccessories(ctx, variant, mood, T, R0, t, still, compact, lvl, eyeShiftX, eyeShiftY, owlHeadRot, trick);

      // Petits détails d'attention flottants (cœurs, bulles lucioles, zZz de sieste, étoiles de tournis)
      if (!compact && !still) {
        if (mood === "dizzy") {
          for (let i = 0; i < 3; i++) {
            const a = t * 4.2 + i * (TAU / 3);
            ctx.beginPath(); ctx.arc(Math.cos(a) * 50, -R0 * 0.95 + Math.sin(a) * 9, 3.4 + (i % 2), 0, TAU);
            ctx.fillStyle = i === 0 ? CREAM : T.o3; ctx.fill();
          }
        } else if (mood === "love" || mood === "happy" || trick === "hug") {
          for (let i = 0; i < 2; i++) {
            const p = (t * 0.9 + i * 0.5) % 1;
            const hx = (i === 0 ? -36 : 38) + Math.sin(p * TAU) * 5;
            const hy = -R0 * 0.72 - p * 26;
            ctx.save();
            ctx.globalAlpha = Math.sin(p * PI) * 0.9;
            ctx.fillStyle = i === 0 ? T.o3 : "#ff9eb8";
            ctx.beginPath(); ctx.arc(hx - 2.5, hy, 2.8, 0, TAU); ctx.arc(hx + 2.5, hy, 2.8, 0, TAU);
            ctx.lineTo(hx, hy + 5.5); ctx.closePath(); ctx.fill();
            ctx.restore();
          }
        } else if (trick === "fireflies" && variant === "luma") {
          for (let i = 0; i < 4; i++) {
            const p = (t * 0.55 + i * 0.25) % 1;
            const fx0 = (i - 1.5) * 26 + Math.sin(p * TAU + i) * 7;
            const fy0 = R0 * 0.65 - p * R0 * 1.9;
            ctx.save();
            ctx.globalAlpha = Math.sin(p * PI) * 0.85;
            ctx.fillStyle = i % 2 === 0 ? T.o3 : CREAM;
            ctx.beginPath(); ctx.arc(fx0, fy0, 2.6 + (i % 2), 0, TAU); ctx.fill();
            ctx.restore();
          }
        } else if (mood === "sleep") {
          for (let i = 0; i < 2; i++) {
            const p = (t * 0.35 + i * 0.5) % 1;
            ctx.save();
            ctx.globalAlpha = Math.sin(p * PI) * 0.75;
            ctx.font = "700 " + (11 + i * 3) + "px sans-serif";
            ctx.fillStyle = CREAM;
            ctx.fillText("z", R0 * 0.42 + p * 18, -R0 * 0.58 - p * 24);
            ctx.restore();
          }
        }
      }
      ctx.restore();
    }

    function setStyle(variant, tint) {
      if (VARIANTS.includes(variant)) defaultVariant = variant;
      if (TINTS[tint]) defaultTint = tint;
    }
    function setWeather(info) {
      if (info && typeof info === "object") {
        weatherState = {
          kind: typeof info.kind === "string" ? info.kind : "auto",
          day: info.day !== false,
          temp: Number.isFinite(Number(info.temp)) ? Number(info.temp) : null,
        };
      }
    }
    function getPrefs() { return { variant: defaultVariant, tint: defaultTint, weather: weatherState }; }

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

    return Object.freeze({ paint, paintCanvas, setStyle, setWeather, getPrefs, VARIANTS, TINTS: Object.keys(TINTS) });
  })();
