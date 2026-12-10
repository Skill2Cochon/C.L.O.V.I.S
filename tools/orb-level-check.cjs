#!/usr/bin/env node
// Banc « rond sensible au son » : pour chacun des 5 styles (Couronne D, Astrolabe A, Galet B, Essaim C, Trait E),
// en écoute (source mic) et en parole (source voice), injecte un niveau 0, 0,5 puis 1 par window.clovisNative.onAudioLevel,
// capture le canevas du rond et mesure ce qui change.
//
// Deux passes, mêmes seuils :
//   - « rond » : le rond principal (#orb-canvas), affiché à 200 px ;
//   - « accueil » : l'écran Apparence de l'accueil (étape 8), servi par un faux serveur local (Playwright route) :
//     l'aperçu (canvas[data-ob-orb="sel"], min(200px, 50vw) comme le rond principal, soit 200 px ici) et la vignette
//     du style (canvas[data-ob-orb="<style>"], 44 px).
//
// Méthode : horloge Playwright figée (page.clock), donc trois pages identiques au temps près ; seule la valeur du niveau
// diffère. Les écarts mesurés viennent du niveau, pas de l'animation. Six instants sont échantillonnés et moyennés.
//
// Grandeurs (par image) : rayon extérieur (p95 des pixels encrés), largeur de la bande encrée (p95 - p5), couverture
// angulaire (part des 90 secteurs encrés), amplitude (écart type du rayon extérieur par secteur), encre (somme alpha).
// « Grandeur visible » = le plus grand écart relatif parmi les grandeurs GÉOMÉTRIQUES (rayon, bande, couverture,
// amplitude, rapportée au rayon) : un simple changement d'opacité ne compte pas.
//
// Seuils (niveau 1 contre niveau 0) :
//   - pixels changés >= 12 % de la zone encrée : un huitième du dessin qui bouge se voit sans chercher ;
//   - grandeur visible >= 10 % : au-dessus de la fraction de Weber des longueurs (3 à 10 %), donc nette à l'œil
//     sur un rond de 200 px (10 % du rayon d'environ 70 px = 7 px) ;
//   - croissance : la grandeur à 0,5 vaut au moins 25 % de celle à 1 et reste au moins 5 % sous elle ; les pixels
//     changés à 0,5 ne dépassent pas ceux à 1 (et suivent la même règle tant qu'ils restent sous 60 %, seuil de saturation).
// Contrôles annexes (rond et accueil) : réglage « Rond sensible au son » sur non => les trois niveaux donnent la même
// image (simulation inchangée) ; animations réduites => niveau réel ignoré, comme avant.
//
// Usage : node tools/orb-level-check.cjs [--json] [--only=A,B] [--pass=rond|accueil]   (code de sortie 1 si un cas échoue)
"use strict";
const path = require("path");
const { pathToFileURL } = require("url");
const fs = require("fs");
let playwrightPkg = null;
for (const cand of [
  path.join(__dirname, "..", "node_modules", "playwright"),
  path.join(__dirname, "..", "..", "playwright", "node_modules", "playwright"),
  "playwright",
]) {
  try {
    if (cand === "playwright" || fs.existsSync(cand)) { playwrightPkg = require(cand); break; }
  } catch (_) {}
}
if (!playwrightPkg) throw new Error("Playwright introuvable");
const { chromium } = playwrightPkg;

const PAGE_FILE = path.join(__dirname, "..", "clovis", "ui", "index.html");
const PAGE = pathToFileURL(PAGE_FILE).href;
const OB_ORIGIN = "http://clovis-banc.test";
const STYLES = ["D", "A", "B", "C", "E", "F", "G", "H"];
const NAMES = { D: "Original", A: "Neko", B: "Kumo", C: "Veilleur", E: "Majordome", F: "Usagi", G: "Luma", H: "Kuma" };
const STATES = [{ id: "ecoute", source: "mic" }, { id: "parole", source: "voice" }];
const LEVELS = [0, 0.5, 1];
const SAMPLES = 6, SAMPLE_GAP_MS = 170, SETTLE_MS = 1500;
const MIN_CHANGED = 0.12, MIN_SIZE = 0.10, MID_MIN_RATIO = 0.25, MID_MAX_RATIO = 0.95, PX_SATURATED = 0.6;
const START = new Date("2026-11-15T12:00:00Z");
// Faux serveur de l'accueil : reprise à l'étape Apparence (index 7), nom déjà validé. Fausse clé d'appairage (pas un secret).
const OB_STEP = 7;
const OB_SETTINGS = { settings: { onboarding_done: "off", onboarding_step: OB_STEP, assistant_name: "Alba", wake_form: "hey_name",
  llm_provider: "deepseek", listen_mode: "continuous", phone_backend: "app" }, schema: { onboarding_done: { kind: "enum" } },
  has_keys: { deepseek: true } };
const PASSES = {
  rond: { where: "main", targets: () => [["rond", "#orb-canvas"]] },
  // 1.61 : l'accueil v2 n'a plus d'écran Apparence ni de rond (choix dans Réglages > Apparence) : la passe « accueil » est retirée.
};

// Mesures faites dans la page : une image du canevas devient quelques nombres et un masque compact.
function grabInPage(selector) {
  const canvas = document.querySelector(selector);
  if (!canvas || !canvas.width) return null;
  const w = canvas.width, h = canvas.height, data = canvas.getContext("2d").getImageData(0, 0, w, h).data;
  const cx = w / 2, cy = h / 2, BINS = 90, radii = [], outer = new Array(BINS).fill(0);
  let ink = 0;
  const alpha = new Uint8Array(w * h);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const i = y * w + x, a = data[i * 4 + 3];
    alpha[i] = a;
    if (a < 40) continue;
    ink += a / 255;
    const r = Math.hypot(x + 0.5 - cx, y + 0.5 - cy);
    radii.push(r);
    const bin = Math.floor(((Math.atan2(y + 0.5 - cy, x + 0.5 - cx) + Math.PI) / (2 * Math.PI)) * BINS) % BINS;
    if (r > outer[bin]) outer[bin] = r;
  }
  radii.sort((p, q) => p - q);
  const pct = (p) => (radii.length ? radii[Math.min(radii.length - 1, Math.floor(p * radii.length))] : 0);
  const filled = outer.filter((r) => r > 0);
  const mean = filled.reduce((s, r) => s + r, 0) / (filled.length || 1);
  const sd = Math.sqrt(filled.reduce((s, r) => s + (r - mean) * (r - mean), 0) / (filled.length || 1));
  const rOut = pct(0.95), rIn = pct(0.05);
  window.__orbMasks = window.__orbMasks || {};
  (window.__orbMasks[selector] = window.__orbMasks[selector] || []).push(alpha);
  return { w, rOut, band: rOut - rIn, cover: filled.length / BINS, amp: sd, ink,
    state: document.getElementById("orb").className };
}

// Accueil : la page est servie sur une origine http simulée ; /api/settings rend un accueil ouvert à l'étape Apparence.
async function routeOnboarding(context) {
  await context.route(OB_ORIGIN + "/**", (route) => {
    const url = new URL(route.request().url());
    if (url.pathname === "/") return route.fulfill({ path: PAGE_FILE, contentType: "text/html; charset=utf-8" });
    if (url.pathname === "/api/settings") return route.fulfill({ json: OB_SETTINGS });
    if (url.pathname === "/api/events") return route.fulfill({ json: { events: [], last_id: 0, busy: false } });   // busy absent : la page bascule sa classe à chaque relève
    return route.fulfill({ json: {} });
  });
}

async function capture(browser, pass, style, state, level, opts) {
  const context = await browser.newContext({ viewport: { width: 412, height: 900 }, deviceScaleFactor: 1,
    reducedMotion: opts.reduced ? "reduce" : "no-preference" });
  const onboarding = pass.where === "ob";
  if (onboarding) await routeOnboarding(context);
  const page = await context.newPage();
  await page.clock.install({ time: START });
  await page.addInitScript(([orb, sound, paired]) => {
    try {
      localStorage.setItem("clovisOrb", orb); localStorage.setItem("clovisOrbSound", sound);
      if (paired) localStorage.setItem("clovisKey", "banc-fausse-cle");
    } catch (e) { /* rien */ }
  }, [style, opts.sound, onboarding]);
  if (onboarding) {
    // L'accueil cumule le temps image par image (orb.t += dt) : aucune image ne doit tourner en temps réel avant la
    // mesure, sinon leur nombre dépend de la charge du PC. Horloge en pause AVANT le chargement, attente côté node.
    await page.clock.pauseAt(new Date(START.getTime() + 500));
    await page.goto(OB_ORIGIN + "/");
    const deadline = Date.now() + 8000;
    const opened = (n) => { const ob = document.getElementById("ob"); return !!ob && !ob.hidden
      && document.getElementById("ob-count").textContent.startsWith(n + " "); };
    while (!(await page.evaluate(opened, OB_STEP + 1))) {
      if (Date.now() > deadline) throw new Error("accueil non ouvert à l'étape Apparence");
      await new Promise((resolve) => setTimeout(resolve, 50));
    }
  } else {
    await page.goto(PAGE);   // passe « rond » : méthode d'origine, inchangée
    await page.clock.pauseAt(new Date(START.getTime() + 1000));
  }
  // Rond affiché en grand quelle que soit la page (le banc mesure le dessin, pas la mise en page).
  if (!onboarding) await page.addStyleTag({ content: "#orb{width:200px!important;height:200px!important}" });
  await page.evaluate(([id, src, lvl, ob]) => {
    const n = window.clovisNative;
    if (!ob) { if (id === "ecoute") n.onSpeechState("listening"); else n.onTtsState("speaking"); }
    n.onAudioLevel(lvl, src);
    setInterval(() => n.onAudioLevel(lvl, src), 66);  // 15 mesures par seconde, comme l'app
  }, [state.id, state.source, level, onboarding]);
  await page.clock.runFor(SETTLE_MS);
  const targets = pass.targets(style), out = {};
  for (const [key] of targets) out[key] = { frames: [], masks: [] };
  for (let k = 0; k < SAMPLES; k++) {
    for (const [key, selector] of targets) out[key].frames.push(await page.evaluate(grabInPage, selector));
    await page.clock.runFor(SAMPLE_GAP_MS);
  }
  for (const [key, selector] of targets) {
    out[key].masks = await page.evaluate((sel) => (window.__orbMasks[sel] || []).map((m) => Array.from(m)), selector);
  }
  await context.close();
  return out;
}

function changedShare(maskA, maskB) {
  let union = 0, changed = 0;
  for (let i = 0; i < maskA.length; i++) {
    const a = maskA[i], b = maskB[i];
    if (a < 16 && b < 16) continue;
    union++;
    if (Math.abs(a - b) > 40) changed++;
  }
  return union ? changed / union : 0;
}

function compare(base, other) {
  let changed = 0, size = 0, inkGain = 0;
  const parts = { rOut: 0, band: 0, cover: 0, amp: 0 };
  for (let k = 0; k < SAMPLES; k++) {
    const a = base.frames[k], b = other.frames[k], R = Math.max(1, a.rOut);
    changed += changedShare(base.masks[k], other.masks[k]);
    const d = { rOut: Math.abs(b.rOut - a.rOut) / R, band: Math.abs(b.band - a.band) / Math.max(1, a.band),
      cover: Math.abs(b.cover - a.cover) / Math.max(0.05, a.cover), amp: Math.abs(b.amp - a.amp) / R };
    for (const key of Object.keys(parts)) parts[key] += d[key] / SAMPLES;
    size += Math.max(d.rOut, d.band, d.cover, d.amp);
    inkGain += (b.ink - a.ink) / Math.max(1, a.ink);
  }
  return { changed: changed / SAMPLES, size: size / SAMPLES, ink: inkGain / SAMPLES, parts };
}

function verdict(half, full) {
  const errors = [];
  if (full.changed < MIN_CHANGED) errors.push(`pixels ${pc(full.changed)} < ${pc(MIN_CHANGED)}`);
  if (full.size < MIN_SIZE) errors.push(`grandeur ${pc(full.size)} < ${pc(MIN_SIZE)}`);
  const sizeRatio = full.size ? half.size / full.size : 0;
  if (sizeRatio < MID_MIN_RATIO || sizeRatio > MID_MAX_RATIO) errors.push(`grandeur à 0,5 = ${pc(sizeRatio)} de celle à 1 (hors ${pc(MID_MIN_RATIO)}-${pc(MID_MAX_RATIO)})`);
  // Pixels changés : la part sature quand un dessin fin bouge plus que son épaisseur (nuage de points) ;
  // au-dessus de PX_SATURATED on exige seulement qu'elle ne baisse pas, en dessous la même croissance que la grandeur.
  const pxRatio = full.changed ? half.changed / full.changed : 0;
  if (half.changed > full.changed) errors.push(`pixels à 0,5 (${pc(half.changed)}) au-dessus de 1 (${pc(full.changed)})`);
  else if (full.changed < PX_SATURATED && (pxRatio < MID_MIN_RATIO || pxRatio > MID_MAX_RATIO)) errors.push(`pixels à 0,5 = ${pc(pxRatio)} de 1 (hors ${pc(MID_MIN_RATIO)}-${pc(MID_MAX_RATIO)})`);
  return errors;
}

const pc = (v) => (v * 100).toFixed(1) + " %";
const missing = (cap) => cap.frames.some((f) => f === null);

async function runPass(browser, passName, rows, failures) {
  const pass = PASSES[passName];
  for (const style of STYLES) for (const state of STATES) {
    const caps = [];
    for (const level of LEVELS) caps.push(await capture(browser, pass, style, state, level, { sound: "on" }));
    for (const [key] of pass.targets(style)) {
      const label = `${NAMES[style]} ${key}`;
      const series = caps.map((c) => c[key]);
      if (series.some(missing)) { failures.push(`${label} ${state.id} : canevas introuvable`); continue; }
      const wrongState = pass.where === "main"
        && series.some((c) => c.frames.some((f) => f.state !== (state.id === "ecoute" ? "listening" : "speaking")));
      const half = compare(series[0], series[1]), full = compare(series[0], series[2]);
      const errors = verdict(half, full);
      if (wrongState) errors.push("état du rond perdu pendant la mesure");
      rows.push({ style, name: label, state: state.id, half, full, errors });
      if (errors.length) failures.push(`${label} ${state.id} : ${errors.join(" ; ")}`);
    }
  }
  // Réglage coupé et animations réduites : le niveau réel ne doit rien changer (simulation comme avant).
  for (const [label, opts] of [["son coupé", { sound: "off" }], ["animations réduites", { sound: "on", reduced: true }]]) {
    for (const state of pass.where === "ob" ? STATES : [STATES[0]]) for (const style of STYLES) {
      const a = await capture(browser, pass, style, state, 0, opts), b = await capture(browser, pass, style, state, 1, opts);
      for (const [key] of pass.targets(style)) {
        const name = `${NAMES[style]} ${key}`;
        if (missing(a[key]) || missing(b[key])) { failures.push(`${name} ${label} : canevas introuvable`); continue; }
        const diff = compare(a[key], b[key]);
        rows.push({ style, name, state: `${label} (${state.id})`, half: null, full: diff, errors: [] });
        if (diff.changed > 0.001) failures.push(`${name} ${label} ${state.id} : le niveau réel change l'image (${pc(diff.changed)})`);
      }
    }
  }
}

async function main() {
  const asJson = process.argv.includes("--json");
  const only = (process.argv.find((a) => a.startsWith("--only=")) || "").slice(7).split(",").filter((s) => STYLES.includes(s));
  if (only.length) STYLES.splice(0, STYLES.length, ...only);
  const passArg = (process.argv.find((a) => a.startsWith("--pass=")) || "").slice(7);
  const passes = PASSES[passArg] ? [passArg] : Object.keys(PASSES);
  const browser = await chromium.launch({ headless: true });
  const rows = [], failures = [];
  try {
    for (const passName of passes) await runPass(browser, passName, rows, failures);
  } finally {
    await browser.close();
  }
  if (asJson) console.log(JSON.stringify({ rows, failures }, null, 1));
  else {
    console.log("style               état                       px@0,5   px@1   grand@0,5 grand@1  (rayon/bande/couv./ampl. @1)  encre@1");
    for (const r of rows) {
      const f = r.full, h = r.half, p = f.parts;
      console.log(`${r.name.padEnd(19)} ${r.state.padEnd(26)} ${(h ? pc(h.changed) : "-").padStart(7)} ${pc(f.changed).padStart(7)} `
        + `${(h ? pc(h.size) : "-").padStart(8)} ${pc(f.size).padStart(7)}  (${pc(p.rOut)}/${pc(p.band)}/${pc(p.cover)}/${pc(p.amp)})  ${pc(f.ink)}`
        + (r.errors.length ? "  ÉCHEC" : ""));
    }
    console.log(failures.length ? `\n${failures.length} échec(s) :\n- ` + failures.join("\n- ") : "\nTous les styles réagissent au son.");
  }
  process.exitCode = failures.length ? 1 : 0;
}

main().catch((error) => { console.error(error); process.exitCode = 2; });
