  // --- langue de la page. UNE règle de résolution, côté serveur (clovis/i18n.py) : la page envoie navigator.language à
  // GET /api/lang?sys=… et reçoit la langue effective (réglage ui_lang, ou langue du système si « auto »).
  // Les catalogues (clovis/ui/src/i18n/<code>.json) sont embarqués dans la page par tools/page/assembler.py : aucun réseau.
  // Repli d'un texte : langue -> en -> la clé. Changer de langue enregistre ui_lang puis recharge la page.
  const CAT = window.CLOVIS_I18N || {};
  const LANG_KEY = "clovisLang";
  function readLang() {
    let sys = "";
    try { sys = navigator.language || (navigator.languages && navigator.languages[0]) || ""; } catch (error) { sys = ""; }
    try {
      const xhr = new XMLHttpRequest();
      xhr.open("GET", "/api/lang?sys=" + encodeURIComponent(sys), false);   // synchrone : la langue est connue avant le premier affichage
      xhr.send();
      const code = xhr.status === 200 ? String(JSON.parse(xhr.responseText).lang || "") : "";
      if (code) { try { localStorage.setItem(LANG_KEY, code); } catch (error) { /* sans stockage */ } return code; }
    } catch (error) { /* serveur injoignable : dernière langue connue */ }
    try { return localStorage.getItem(LANG_KEY) || "en"; } catch (error) { return "en"; }
  }
  const lang = readLang();
  const t = (key, vars) => {
    const text = (CAT[lang] && CAT[lang][key]) ?? (CAT.en && CAT.en[key]) ?? key;
    return vars ? text.replace(/\{(\w+)\}/g, (m, name) => (name in vars ? String(vars[name]) : m)) : text;
  };
  // Textes statiques de la page : data-i18n (texte), data-i18n-an (avec {name}), data-i18n-aria, data-i18n-placeholder, data-i18n-title.
  function applyNamed(root, name) {
    const h1 = root.querySelector ? root.querySelector("h1[data-an]") : null;
    const shown = name || (h1 && h1.textContent) || "";
    root.querySelectorAll("[data-i18n-an]").forEach((el) => {
      el.textContent = t(el.getAttribute("data-i18n-an"), { name: shown });
    });
  }
  function applyStatic(root) {
    for (const [attr, set] of [["data-i18n", (el, v) => { el.textContent = v; }], ["data-i18n-aria", (el, v) => el.setAttribute("aria-label", v)],
      ["data-i18n-placeholder", (el, v) => el.setAttribute("placeholder", v)], ["data-i18n-title", (el, v) => el.setAttribute("title", v)]]) {
      root.querySelectorAll("[" + attr + "]").forEach((el) => set(el, t(el.getAttribute(attr))));
    }
    applyNamed(root, "");
    document.documentElement.lang = lang;
  }
  // Noms des langues, chacun dans sa propre langue (jamais traduits).
  const names = { en: "English", fr: "Français", es: "Español", "pt-BR": "Português (Brasil)", hi: "हिन्दी", id: "Bahasa Indonesia",
    "zh-CN": "简体中文", ru: "Русский", de: "Deutsch", ja: "日本語" };
  // Après l'enregistrement de ui_lang : on garde la langue choisie en cache et on recharge la page.
  function reload(code) {
    try { if (code) localStorage.setItem(LANG_KEY, code); else localStorage.removeItem(LANG_KEY); } catch (error) { /* sans stockage */ }
    // L'appli Android lit aussi ui_lang (notifications, voix, dictée) : même valeur, par le pont natif s'il existe.
    try { if (window.ClovisNative && typeof window.ClovisNative.setAppSetting === "function") window.ClovisNative.setAppSetting("ui_lang", code || "auto"); } catch (error) { /* hors appli */ }
    location.reload();
  }
  window.clovisI18n = Object.freeze({ lang, t, applyStatic, applyNamed, names, reload, catalog: CAT });
  applyStatic(document);
