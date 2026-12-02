  // --- 1.60 : mini-lecteur de l'audio lancé par Clovis. Générique : il ne lit que id, label, state, position_s, age_s et
  // duration_s de `audio` (réponse de /api/events). Entre deux réponses, l'affichage avance seul (aucune requête).
  // Un appui passe par /api/audio/control ; la barre attend que `audio` change (10 s au plus), puis revient à l'état du serveur.
  const AUDIO_PLAY_ICON = '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M8 5.5v13a1 1 0 0 0 1.5.86l10.5-6.5a1 1 0 0 0 0-1.72L9.5 4.64A1 1 0 0 0 8 5.5z"/></svg>';
  const AUDIO_PAUSE_ICON = '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><rect x="6" y="5" width="4" height="14" rx="1"/><rect x="14" y="5" width="4" height="14" rx="1"/></svg>';
  const AUDIO_WAIT_MS = 10000, AUDIO_ERROR_MS = 4000;
  const AUDIO_WANT = { pause: "paused", resume: "playing", stop: null };
  const AUDIO_WAIT_NOTES = { pause: "Pause…", resume: "Reprise…", stop: "Arrêt…" };
  const audioBar = { cur: null, at: 0, pending: null, error: "", tick: 0, waitTimer: 0, errorTimer: 0 };

  function audioClock(seconds, long) {
    const total = Math.max(0, Math.floor(seconds));
    const h = Math.floor(total / 3600), m = Math.floor((total % 3600) / 60), s = total % 60;
    const pad = (n) => (n < 10 ? "0" : "") + n;
    return long ? h + ":" + pad(m) + ":" + pad(s) : Math.floor(total / 60) + ":" + pad(s);
  }
  function audioSpoken(seconds) {
    const total = Math.max(0, Math.floor(seconds));
    const h = Math.floor(total / 3600), m = Math.floor((total % 3600) / 60), s = total % 60;
    return (h ? h + " h " : "") + (h || m ? m + " min " : "") + s + (h || m ? "" : " s");
  }
  function audioPosition(audio, at, now) {
    const base = Number(audio.position_s) || 0;
    let value = audio.state === "playing" ? base + (Number(audio.age_s) || 0) + Math.max(0, now - at) / 1000 : base;
    if (audio.duration_s > 0) value = Math.min(value, audio.duration_s);
    return Math.max(0, value);
  }
  function audioNote() {
    if (audioBar.error) return { text: audioBar.error, err: true };
    if (audioBar.pending) return { text: AUDIO_WAIT_NOTES[audioBar.pending.action] || "", err: false };
    return { text: audioBar.cur && audioBar.cur.state === "paused" ? "En pause" : "", err: false };
  }
  function audioDraw() {
    const audio = audioBar.cur, bar = $("audio-bar");
    if (!audio) { bar.hidden = true; return; }
    const position = audioPosition(audio, audioBar.at, performance.now());
    const known = audio.duration_s > 0, long = known ? audio.duration_s >= 3600 : position >= 3600;
    $("audio-label").textContent = String(audio.label || "").slice(0, 40);
    $("audio-time").textContent = audioClock(position, long) + (known ? " / " + audioClock(audio.duration_s, long) : "");
    const track = document.querySelector("#audio-bar .ab-track");
    track.hidden = !known;
    if (known) {
      track.setAttribute("aria-valuemax", String(audio.duration_s));
      track.setAttribute("aria-valuenow", String(Math.floor(position)));
      track.setAttribute("aria-valuetext", audioSpoken(position) + " sur " + audioSpoken(audio.duration_s));
      $("audio-fill").style.width = (Math.min(1, position / audio.duration_s) * 100).toFixed(1) + "%";
    }
    const playing = audio.state === "playing", busy = !!audioBar.pending;
    const toggle = $("audio-toggle");
    toggle.innerHTML = playing ? AUDIO_PAUSE_ICON : AUDIO_PLAY_ICON;
    toggle.setAttribute("aria-label", playing ? "Mettre en pause" : "Reprendre la lecture");
    for (const button of [toggle, $("audio-stop")]) { button.disabled = busy; button.setAttribute("aria-disabled", busy ? "true" : "false"); }
    const note = audioNote(), noteBox = $("audio-note");
    noteBox.textContent = note.text; noteBox.classList.toggle("err", note.err);
    bar.hidden = false;
    // Minuteur d'affichage : une seconde, seulement en lecture et barre visible ; il ne lance aucune requête.
    if (playing && !audioBar.tick) audioBar.tick = setInterval(audioDraw, 1000);
    if (!playing && audioBar.tick) { clearInterval(audioBar.tick); audioBar.tick = 0; }
  }
  function audioClearWait() { audioBar.pending = null; clearTimeout(audioBar.waitTimer); audioBar.waitTimer = 0; }
  function audioFail(text) {
    audioClearWait();
    audioBar.error = text;
    clearTimeout(audioBar.errorTimer);
    audioBar.errorTimer = setTimeout(() => { audioBar.error = ""; audioDraw(); }, AUDIO_ERROR_MS);
    audioDraw();
  }
  function renderAudio(audio, now) {
    const valid = audio && typeof audio === "object" && typeof audio.id === "string" && (audio.state === "playing" || audio.state === "paused");
    if (!valid) {
      audioBar.cur = null; audioClearWait();
      audioBar.error = ""; clearTimeout(audioBar.errorTimer);
      if (audioBar.tick) { clearInterval(audioBar.tick); audioBar.tick = 0; }
      audioDraw();
      return;
    }
    audioBar.cur = audio; audioBar.at = now;
    const wanted = audioBar.pending ? AUDIO_WANT[audioBar.pending.action] : undefined;
    if (wanted === audio.state) audioClearWait();
    audioDraw();
  }
  async function audioPress(action) {
    const audio = audioBar.cur;
    if (!audio || audioBar.pending) return;
    audioBar.error = "";
    audioBar.pending = { action, until: performance.now() + AUDIO_WAIT_MS };
    clearTimeout(audioBar.waitTimer);
    audioBar.waitTimer = setTimeout(() => audioFail("Le téléphone n'a pas répondu."), AUDIO_WAIT_MS);
    audioDraw();
    try {
      const answer = await api("/api/audio/control", { id: audio.id, action });
      if (!audioBar.pending) return;   // l'état du serveur est déjà arrivé par le sondage
      if (answer && answer.ok === true) {
        if (answer.state === "playing" || answer.state === "paused") { audioClearWait(); audioDraw(); }
        return;   // « pending » : on attend que `audio` change
      }
      const code = answer && answer.error;
      if (code === "aucun_audio") { renderAudio(null, 0); return; }
      if (code === "verrouille") audioFail("Déverrouille ton téléphone pour reprendre.");
      else audioFail(action === "resume" ? "Le téléphone n'a pas pu reprendre." : "Le téléphone n'a pas pu le faire.");
    } catch (error) {
      if (error && error.message === "unpaired") { audioClearWait(); audioDraw(); return; }
      audioFail("Pas de réponse du serveur.");
    }
  }
  $("audio-toggle").onclick = () => audioPress(audioBar.cur && audioBar.cur.state === "playing" ? "pause" : "resume");
  $("audio-stop").onclick = () => audioPress("stop");

