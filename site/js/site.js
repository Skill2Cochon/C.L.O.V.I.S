/* Clovis site: live data from the public GitHub API, cached, with data/feed.json as fallback. */
(function () {
  'use strict';
  var REPO = 'Skill2Cochon/C.L.O.V.I.S';
  var API = 'https://api.github.com/repos/' + REPO;
  var CACHE_KEY = 'clovis-feed-v1';
  var CACHE_MS = 10 * 60 * 1000;
  var REFRESH_MS = 5 * 60 * 1000;
  var $ = function (id) { return document.getElementById(id); };

  var M = window.ClovisMascot;
  var hcv = $('hero-mascot');
  function freeDrag(e, d) { // lets the mascot be dragged anywhere on the page
    if (!d.f) { var r = hcv.getBoundingClientRect(); d.f = { dx: d.cx - r.left, dy: d.cy - r.top }; hcv.style.width = r.width + 'px'; hcv.classList.add('free'); }
    var w = hcv.offsetWidth;
    hcv.style.left = Math.max(-w / 3, Math.min(innerWidth - w * 2 / 3, e.clientX - d.f.dx)) + 'px';
    hcv.style.top = Math.max(-w / 3, Math.min(innerHeight - w * 2 / 3, e.clientY - d.f.dy)) + 'px';
  }
  var hero = M && hcv ? M.mount(hcv, { greet: true, onDrag: freeDrag }) : null;

  // i18n: English in the page source, other languages from i18n/<lang>.json
  var LANGS = ['en', 'fr', 'es', 'de', 'pt-BR', 'ru', 'hi', 'id', 'ja', 'zh-CN'], T = {}, currentLang = 'en';
  var lastData = null, lastSource = null, lastOffline = false, allReleases = [], logFilter = 'latest', logQuery = '';
  function pickLang() {
    try { var s = localStorage.getItem('clovis-lang'); if (LANGS.indexOf(s) >= 0) return s; } catch (e) {}
    var n = (navigator.language || 'en'), full = LANGS.filter(function (l) { return l.toLowerCase() === n.toLowerCase(); })[0];
    return full || LANGS.filter(function (l) { return l.split('-')[0] === n.split('-')[0]; })[0] || 'en';
  }
  function applyLang(lang) {
    var load = function (l) { return fetch('i18n/' + l + '.json').then(function (r) { if (!r.ok) throw 0; return r.json(); }); };
    return load('en').then(function (en) { return lang === 'en' ? en : load(lang).then(function (x) { return Object.assign({}, en, x); }, function () { return en; }); })
      .then(function (t) {
        currentLang = lang; T = t; document.documentElement.lang = lang;
        if (t.title) document.title = t.title;
        Array.prototype.forEach.call(document.querySelectorAll('[data-i18n]'), function (n) { var k = n.getAttribute('data-i18n'); if (t[k]) n.textContent = t[k]; });
        Array.prototype.forEach.call(document.querySelectorAll('[data-i18n-aria]'), function (n) { var k = n.getAttribute('data-i18n-aria'); if (t[k]) n.setAttribute('aria-label', t[k]); });
        Array.prototype.forEach.call(document.querySelectorAll('[data-i18n-placeholder]'), function (n) { var k = n.getAttribute('data-i18n-placeholder'); if (t[k]) n.setAttribute('placeholder', t[k]); });
        $('lang').value = lang;
        if (allReleases.length) renderChangelog();
        if (lastData) render(lastData, lastSource);
        else if (lastOffline && $('status')) $('status').textContent = t.gh_offline || 'GitHub is not answering right now. See the repository directly.';
      });
  }
  if ($('lang')) {
    applyLang(pickLang());
    $('lang').addEventListener('change', function () { var l = this.value; try { localStorage.setItem('clovis-lang', l); } catch (e) {} applyLang(l); });
  } else {
    applyLang(pickLang());
  }

  // changelog: compact era tabs + instant filter inside a bounded scroll box
  function minorOf(ver) { var p = String(ver || '').split('.'); var maj = parseInt(p[0] || '0', 10) || 0; var min = parseInt(p[1] || '0', 10) || 0; return (maj > 1 ? (maj - 1) * 100 : 0) + min; }
  var ERAS = [
    { id: 'latest', key: 'log_latest', fallback: 'Latest', match: function (_v, i) { return i < 5; } },
    { id: '2.0', label: '2.0+', match: function (v) { return minorOf(v.version) >= 100; } },
    { id: '1.70', label: '1.70–1.99', match: function (v) { var m = minorOf(v.version); return m >= 70 && m < 100; } },
    { id: '1.50', label: '1.50–1.69', match: function (v) { var m = minorOf(v.version); return m >= 50 && m < 70; } },
    { id: '1.30', label: '1.30–1.49', match: function (v) { var m = minorOf(v.version); return m >= 30 && m < 50; } },
    { id: 'all', key: 'log_all', fallback: 'All', match: function () { return true; } }
  ];
  function renderChangelog() {
    var box = $('changelog'), tabs = $('log-tabs'), badge = $('log-count');
    if (!box || !tabs) return;
    tabs.textContent = '';
    ERAS.forEach(function (era) {
      var b = document.createElement('button');
      b.type = 'button'; b.className = 'log-tab'; b.setAttribute('role', 'tab');
      b.setAttribute('aria-selected', String(!logQuery && logFilter === era.id));
      b.textContent = era.label || (T[era.key] || era.fallback);
      b.addEventListener('click', function () { logFilter = era.id; logQuery = ''; if ($('log-search')) $('log-search').value = ''; renderChangelog(); });
      tabs.appendChild(b);
    });
    var q = logQuery.trim().toLowerCase();
    var era = ERAS.filter(function (e) { return e.id === logFilter; })[0] || ERAS[0];
    var shown = allReleases.filter(function (v, i) {
      if (q) {
        var hay = ('v' + v.version + ' ' + (v.date || '') + ' ' + (v.items || []).join(' ')).toLowerCase();
        return hay.indexOf(q) >= 0;
      }
      return era.match(v, i);
    });
    if (badge) badge.textContent = (T.log_count || '{n} releases').replace('{n}', String(allReleases.length));
    box.textContent = '';
    if (!shown.length) {
      var p = document.createElement('p'); p.className = 'log-empty'; p.textContent = T.log_empty || 'No matching releases.';
      box.appendChild(p); return;
    }
    shown.forEach(function (v, i) {
      var d = document.createElement('details'); if (i < (q ? 5 : 2)) d.open = true;
      var s = document.createElement('summary'); s.textContent = 'v' + v.version + ' ';
      if (v.date) { var sp = document.createElement('span'); sp.textContent = v.date; s.appendChild(sp); }
      var ul = document.createElement('ul');
      (v.items || []).forEach(function (it) { var li = document.createElement('li'); li.textContent = it; ul.appendChild(li); });
      d.appendChild(s); d.appendChild(ul); box.appendChild(d);
    });
  }
  if ($('log-search')) $('log-search').addEventListener('input', function () { logQuery = this.value; renderChangelog(); });
  fetch('data/changelog.json').then(function (r) { return r.ok ? r.json() : []; }).then(function (list) {
    allReleases = Array.isArray(list) ? list : [];
    renderChangelog();
  }).catch(function () {});
  var mini = M && $('live-mascot') ? M.mount($('live-mascot'), { mood: 'listen', touch: false }) : null;

  // The big mascot reacts to the buttons.
  Array.prototype.forEach.call(document.querySelectorAll('[data-mood]'), function (el) {
    var mood = el.getAttribute('data-mood');
    var on = function () { if (hero) M.mood(hero, mood); };
    var off = function () { if (hero) M.mood(hero, 'rest'); };
    el.addEventListener('pointerenter', on); el.addEventListener('focus', on);
    el.addEventListener('pointerleave', off); el.addEventListener('blur', off);
  });

  function readCache() {
    try { var c = JSON.parse(localStorage.getItem(CACHE_KEY)); return c && c.data ? c : null; } catch (e) { return null; }
  }
  function writeCache(data) {
    try { localStorage.setItem(CACHE_KEY, JSON.stringify({ at: Date.now(), data: data })); } catch (e) { /* private mode */ }
  }

  function getJSON(url) {
    return fetch(url, { headers: { Accept: 'application/vnd.github+json' } }).then(function (r) {
      if (!r.ok) { var err = new Error('HTTP ' + r.status); err.status = r.status; throw err; }
      return r.json();
    });
  }

  function typeOf(msg) {
    var m = /^(\w+)(\(.+?\))?!?:\s*/.exec(msg);
    return m ? { type: m[1].toLowerCase(), text: msg.slice(m[0].length) } : { type: '', text: msg };
  }

  function normalize(repo, commits, release, contributors) {
    return {
      generatedAt: new Date().toISOString(),
      repo: { stars: repo.stargazers_count, forks: repo.forks_count, issues: repo.open_issues_count, url: repo.html_url },
      release: release ? { tag: release.tag_name, name: release.name || release.tag_name, date: release.published_at, url: release.html_url } : null,
      commits: commits.map(function (c) {
        return {
          sha: c.sha, url: c.html_url, message: (c.commit.message || '').split('\n')[0],
          author: c.author ? c.author.login : (c.commit.author && c.commit.author.name) || 'unknown',
          avatar: c.author ? c.author.avatar_url : '', date: c.commit.author ? c.commit.author.date : ''
        };
      }),
      contributors: (contributors || []).filter(function (p) { return p.type !== 'Bot'; }).map(function (p) {
        return { login: p.login, avatar: p.avatar_url, url: p.html_url, contributions: p.contributions };
      })
    };
  }

  function fetchLive() {
    return Promise.all([
      getJSON(API),
      getJSON(API + '/commits?per_page=20'),
      getJSON(API + '/releases/latest').catch(function (e) { if (e.status === 404) return null; throw e; }),
      getJSON(API + '/contributors?per_page=24').catch(function () { return []; })
    ]).then(function (r) { return normalize(r[0], r[1], r[2], r[3]); });
  }

  function fetchFallback() {
    return fetch('data/feed.json', { cache: 'no-cache' }).then(function (r) { if (!r.ok) throw new Error('feed'); return r.json(); });
  }

  function ago(iso) {
    var s = (Date.now() - new Date(iso).getTime()) / 1000;
    if (!isFinite(s)) return '';
    if (s < 60) return T.just_now || 'just now';
    var u = [[31536000, 'year'], [2592000, 'month'], [86400, 'day'], [3600, 'hour'], [60, 'minute']];
    for (var i = 0; i < u.length; i++) {
      var n = Math.floor(s / u[i][0]);
      if (n >= 1) {
        try { if (typeof Intl !== 'undefined' && Intl.RelativeTimeFormat) return new Intl.RelativeTimeFormat(currentLang, { numeric: 'auto' }).format(-n, u[i][1]); } catch (e) {}
        return n + ' ' + u[i][1] + (n > 1 ? 's' : '') + ' ago';
      }
    }
    return '';
  }
  function dayLabel(iso) {
    var d = new Date(iso), t = new Date(); var y = new Date(); y.setDate(t.getDate() - 1);
    if (d.toDateString() === t.toDateString()) return T.today || 'Today';
    if (d.toDateString() === y.toDateString()) return T.yesterday || 'Yesterday';
    try { return d.toLocaleDateString(currentLang, { weekday: 'long', day: 'numeric', month: 'long' }); } catch (e) {}
    return d.toLocaleDateString('en', { weekday: 'long', day: 'numeric', month: 'long' });
  }
  function el(tag, cls, text) { var e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; }
  function safeUrl(u, fallback) { return /^https:\/\/(github\.com|avatars\.githubusercontent\.com)\//.test(u || '') ? u : fallback; }

  var lastTop = null;
  function render(data, source) {
    lastData = data; lastSource = source; lastOffline = false;
    var repo = data.repo || {};
    setStat('st-stars', repo.stars); setStat('st-forks', repo.forks); setStat('st-issues', repo.issues);
    var rel = $('st-release');
    if (data.release) {
      if (rel) {
        rel.querySelector('.v').textContent = data.release.tag;
        rel.querySelector('.d').textContent = ago(data.release.date);
        rel.href = safeUrl(data.release.url, rel.href);
      }
      if ($('dl-v')) $('dl-v').textContent = data.release.tag;
    }

    var list = $('commits');
    var commits = data.commits || [];
    var top = commits.length ? commits[0].sha : null, fresh = lastTop && top !== lastTop;
    if (list) {
      list.textContent = '';
      if (!commits.length) list.appendChild(el('li', 'empty', T.no_commits || 'No commits to show yet.'));
      var day = '';
      commits.forEach(function (c, i) {
        var dl = dayLabel(c.date);
        if (dl !== day) { day = dl; list.appendChild(el('li', 'day', dl)); }
        var li = el('li', 'commit' + (fresh && i === 0 ? ' fresh' : ''));
        li.style.animationDelay = Math.min(i, 12) * 40 + 'ms';
        var t = typeOf(c.message);
        var a = el('a', 'msg', t.text || c.message); a.href = safeUrl(c.url, 'https://github.com/' + REPO + '/commits/main');
        var meta = el('div', 'meta');
        if (t.type) meta.appendChild(el('span', 'type ' + t.type.replace(/[^a-z]/g, ''), t.type));
        if (c.avatar) { var im = el('img'); im.src = safeUrl(c.avatar, ''); im.alt = ''; im.loading = 'lazy'; im.width = 20; im.height = 20; meta.appendChild(im); }
        meta.appendChild(el('span', '', c.author));
        meta.appendChild(el('span', '', '· ' + ago(c.date)));
        if (c.sha && !c.sample) meta.appendChild(el('span', 'sha', c.sha.slice(0, 7)));
        if (c.sample) meta.appendChild(el('span', 'sha', T.sample || 'sample'));
        li.appendChild(a); li.appendChild(meta); list.appendChild(li);
      });
    }

    var ppl = $('contributors');
    if (ppl) {
      ppl.textContent = '';
      (data.contributors || []).forEach(function (p) {
        var li = el('li'), a = el('a'), im = el('img');
        a.href = safeUrl(p.url, '#'); a.title = p.login + ' (' + p.contributions + ')';
        im.src = safeUrl(p.avatar, ''); im.alt = p.login; im.loading = 'lazy'; im.width = 44; im.height = 44;
        a.appendChild(im); li.appendChild(a); ppl.appendChild(li);
      });
    }

    var srcLabel = source === 'live' ? (T.src_live || 'Live from GitHub') : source === 'cache' ? (T.src_cache || 'From GitHub') : (T.src_snapshot || 'Snapshot');
    var when = data.generatedAt ? ago(data.generatedAt) : '';
    if ($('status')) $('status').textContent = when ? (T.status_updated || '{src}, updated {when}').replace('{src}', srcLabel).replace('{when}', when) : srcLabel;
    if (fresh && M) { if (mini) M.flash(mini, 'happy', 2); if (hero) M.flash(hero, 'happy', 1.6); }
    lastTop = top;
  }
  function setStat(id, v) { var n = $(id); if (n) n.querySelector('.v').textContent = v == null ? '—' : String(v); }

  function load(force) {
    var c = readCache();
    if (c && !force && Date.now() - c.at < CACHE_MS) { render(c.data, 'cache'); return Promise.resolve(); }
    if (mini) M.mood(mini, 'think');
    return fetchLive().then(function (d) { writeCache(d); render(d, 'live'); })
      .catch(function () {
        if (c) { render(c.data, 'cache'); return; }
        return fetchFallback().then(function (d) { render(d, 'snapshot'); }).catch(function () {
          lastOffline = true;
          if ($('status')) $('status').textContent = T.gh_offline || 'GitHub is not answering right now. See the repository directly.';
        });
      })
      .then(function () { if (mini) M.mood(mini, 'listen'); });
  }

  load(false);
  setInterval(function () { if (document.visibilityState === 'visible') load(true); }, REFRESH_MS);
  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'visible') { var c = readCache(); if (!c || Date.now() - c.at > REFRESH_MS) load(true); }
  });
})();
