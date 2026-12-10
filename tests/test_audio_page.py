"""1.60 : page — mini-lecteur de l'audio lancé par Clovis (barre en haut, deux boutons, aucune fonction retirée).

Le HTML et le CSS sont lus en texte ; le JavaScript de la barre tourne pour de vrai dans node (faux DOM, faux `api`)."""
from __future__ import annotations

import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

PAGE = Path(__file__).resolve().parent.parent / "clovis" / "ui" / "index.html"
HTML = PAGE.read_text(encoding="utf-8")
NODE = shutil.which("node")

BLOCK_BEGIN, BLOCK_END = "// --- 1.60 : mini-lecteur", "async function poll()"
JS = HTML[HTML.index(BLOCK_BEGIN):HTML.index(BLOCK_END)]
CSS = HTML[HTML.index("/* Mini-lecteur (1.60)"):HTML.index("/* Accueil (lot 4")]
BAR = HTML[HTML.index('<div id="audio-bar"'):HTML.index('<div id="power-line"')]
POLL = HTML[HTML.index(BLOCK_END):HTML.index("// --- réglages : serveur")]

# Avant la 1.60 : identifiants, routes /api/* et appels ClovisNative de la page (aucun ne doit disparaître).
BASE_IDS = """advanced app-version assistant-empty attach
attach-menu chips confirm-mode confirm-warning copilot-hint dictation-state dot-key dot-portal en-action en-bar en-cancel en-count
en-fill en-msg en-text en-title enroll err-confirm err-copilot err-follow feed fields-actions fields-assistant fields-copilot
fields-listen fields-memory fields-topo fields-wake file follow-up-hint follow-up-mode google-box google-builtin
google-client-id google-client-secret google-connect google-disconnect google-easy google-error google-form google-log
google-log-box google-own google-state greeting grp-actions grp-assistant grp-copilot grp-listen grp-memory grp-notifs grp-style
grp-topo grp-voice grp-wake key key-hint key-label key-result key-try ledger-box ledger-counts ledger-error ledger-expired
ledger-filter ledger-list ledger-refresh listen-bar listen-clear listen-close listen-meta listen-missing listen-notready
listen-sheet listen-sheet-body listen-sheet-title listen-stop listen-sub listen-word llm-base llm-base-err llm-box llm-choice
llm-custom llm-line llm-model llm-page llm-page-row llm-provider llm-sent llm-test llm-use llm-warn menu-file menu-listen mic
native-box native-voice new-chat notif-error notif-list notif-search notif-state notif-system ob ob-cancel ob-count ob-dock ob-dots
ob-ep ob-eperr ob-feed ob-key ob-keyres ob-live ob-model ob-name ob-now ob-who open-settings opt-copilot
opt-notif opt-precision opt-voice opt-wake orb orb-canvas orb-wrap pending-card pending-read pending-text
power-line pp-learn pp-state queue-count replay-hint replay-onboarding replay-row screen-hint
screen-hint-box send set-title sheet sheet-scroll speaker-box speaker-forget speaker-learn speaker-state state state-word
stop style-box suggestions sum-accords sum-actions sum-apparence sum-apropos sum-assistant sum-connexions sum-copilote sum-ecoute
sum-eveil sum-memoire sum-notifs sum-voix text to-bottom topo-box topo-drive topo-error topo-state voice-engine voice-name voice-preview voice-rate vp-forget vp-learn vp-sens
vp-sens-label vp-state wake-state welcome""".split()
BASE_API = """/api/chat /api/config /api/confirm /api/events /api/google/connect /api/google/disconnect /api/google/drive/connect
/api/google/mail/log /api/google/mail/undo /api/google/status /api/listen/undo /api/llm/key /api/llm/test /api/notifications/ledger
/api/packages /api/reset /api/settings /api/stop /api/style /api/topo/state /api/upload""".split()
BASE_NATIVE = """checkWakeName clearSpeakerPrint clearVoiceprint dropFollowUp enrollCancel enrollFinish enrollRecord enrollStart
expectFollowUp followUpUserStarted getAppSettings getListenState getPhoneAccess getVoiceVolumes listen listenFollowUp
noteServerLastId openAppDetails openNotificationAccess previewVoice requestPhoneAccess setAppSetting setConfirmPending setEngine
setEnrollTarget setHighPrecision setSpeech setVoice setWakeSensitivity setWakeWord speak speakEvent speakerEnrollCancel
speakerEnrollFinish speakerEnrollRecord speakerEnrollStart startEnroll startSttDownload stopListening stopSpeaking""".split()


# ---------------------------------------------------------------- texte : balisage, CSS, branchement
def test_bar_markup_hidden_by_default():
    assert re.search(r'<div id="audio-bar"[^>]*\bhidden\b', BAR)
    assert HTML.index('id="listen-bar"') < HTML.index('id="audio-bar"') < HTML.index('id="power-line"')   # sous l'en-tête, avant le fil
    assert HTML.index("</header>") < HTML.index('id="audio-bar"')
    assert BAR.count("<button") == 2 and 'id="audio-toggle"' in BAR and 'id="audio-stop"' in BAR


def test_aria_labels_and_progressbar():
    assert 'role="region" aria-label="Lecture en cours"' in BAR
    assert re.search(r'id="audio-toggle"[^>]*aria-label="Mettre en pause"', BAR)
    assert re.search(r'id="audio-stop"[^>]*aria-label="Couper la lecture"', BAR)
    assert 'role="progressbar" aria-label="Avancement" aria-valuemin="0"' in BAR
    assert re.search(r'id="audio-note" role="status" aria-live="polite"', BAR)
    assert BAR.count("<svg") == 2 and BAR.count('aria-hidden="true"') >= 3   # icônes et temps cachés aux lecteurs d'écran
    assert '"Reprendre la lecture"' in JS and "aria-valuetext" in JS


def test_touch_targets_44px():
    rule = re.search(r"\.ab-btn \{([^}]*)\}", CSS).group(1)
    assert "min-width: 44px" in rule and "min-height: 44px" in rule
    assert "min-height: 44px" in re.search(r"\.ab-main \{([^}]*)\}", CSS).group(1)
    assert 'class="icon-btn ab-btn"' in BAR and BAR.count("ab-btn") == 2
    assert "pointer-events: none" in re.search(r"\.ab-track \{([^}]*)\}", CSS).group(1)   # piste non interactive


def test_reduced_motion_rule():
    assert re.search(r"@media \(prefers-reduced-motion: reduce\) \{ #audio-bar, #audio-bar \* \{ animation: none !important; "
                     r"transition: none !important; \} \}", CSS)


def test_uses_theme_variables_only():
    assert not re.search(r"#[0-9A-Fa-f]{3,8}\b|rgba?\(|hsla?\(|oklch\(", CSS)
    assert not re.search(r"#[0-9A-Fa-f]{3,8}\b|rgba?\(|hsla?\(", BAR.replace("&#", ""))
    for name in ("--surface", "--line", "--muted", "--accent", "--sunk", "--danger"):
        assert "var(%s)" % name in CSS
    assert "http://" not in BAR + CSS + JS and "https://" not in BAR + CSS + JS.replace("http://www.w3.org", "")


def test_component_has_no_topo_literal():
    assert not re.search(r"topo", JS + BAR + CSS, re.I)
    assert "/api/topo/" not in JS
    used = set(re.findall(r"audio\.(\w+)", JS))
    assert used <= {"id", "label", "state", "position_s", "age_s", "duration_s"}


def test_posts_audio_control():
    assert len(re.findall(r'api\("/api/audio/control", \{ id: audio\.id, action \}\)', JS)) == 1
    assert JS.count("api(") == 1 and "fetch(" not in JS
    for action in ("pause", "resume", "stop"):
        assert '"%s"' % action in JS


def test_no_new_polling():
    tick = JS[JS.index("function audioDraw"):JS.index("function audioClearWait")]
    assert "api(" not in tick and "fetch(" not in tick and "setInterval(audioDraw, 1000)" in tick
    assert "setTimeout(poll" not in JS and "poll()" not in JS
    assert len(re.findall(r"setTimeout\(poll", HTML)) == 2   # les deux d'avant (150 ms, 4 s), pas un de plus
    assert "renderAudio(data.audio, received)" in POLL and "const received = performance.now()" in POLL


def test_handle_audio_case():
    handle = HTML[HTML.index("function handle(event)"):HTML.index("let confirmMode = null")]
    assert re.search(r'case "audio": break;', handle)


def test_tutoiement_messages():
    texts = re.findall(r'"([^"]*(?:téléphone|Déverrouille|serveur)[^"]*)"', JS)
    assert "Déverrouille ton téléphone pour reprendre." in texts and "Le téléphone n'a pas répondu." in texts
    assert "Pas de réponse du serveur." in texts and "Le téléphone n'a pas pu reprendre." in texts
    assert not re.search(r"\b(vous|votre|vos|déverrouillez)\b", JS + BAR, re.I)


def test_nothing_existing_removed():
    ids = set(re.findall(r'\bid="([^"]+)"', HTML))
    api = set(re.findall(r'["\'`](/api/[A-Za-z0-9_/\-]+)', HTML))
    native = set(re.findall(r'(?:nativeCall\(\s*"|native\.|ClovisNative\.)([A-Za-z]+)', HTML))
    assert set(BASE_IDS) <= ids and set(BASE_API) <= api and set(BASE_NATIVE) <= native
    assert ids - set(BASE_IDS) - {"${id}"} == {"audio-bar", "audio-label", "audio-time", "audio-toggle", "audio-stop", "audio-fill",
                                                "audio-note", "cap-list", "sum-savoir",
                                                "style-on", "style-forget", "style-error", "sum-modele",
                                                "notif-read", "fields-speaker", "topo-drivefile", "topo-play-now", "topo-redo", "stt-dl-row", "stt-dl-btn", "stt-dl-prog",
                                                "report-problem", "report-hint", "open-licenses",
                                                "google-profile", "google-extras", "google-extras-list", "open-updates", "open-privacy",
                                                "open-brief", "topo-brief-sheet", "tb-close", "tb-status-pill", "tb-status-dot", "tb-status-text", "tb-eq", "tb-heading", "tb-date", "tb-clock", "tb-track", "tb-fill", "tb-play", "tb-stop", "tb-redo", "tb-note", "tb-cards",
                                                "home-cast-box", "home-cast-on", "home-cast-status", "home-cast-scan", "home-cast-list", "home-cast-manual-toggle", "home-cast-manual-wrap", "home-cast-manual", "home-cast-save",
                                                "aura-box", "aura-on", "aura-swatches", "aura-custom", "aura-intensity", "aura-intensity-val", "aura-preview", "aura-hint"}   # 2.15 : aura-* (8 identifiants) ; 2.14 : home-cast-* (9 identifiants) ; 2.10 : topo en cartes (17 identifiants) ; 2.0 : profil/extras Google + liens À propos ; 2.4 : topo-play-now, stt-dl
    assert api - set(BASE_API) == {"/api/lang", "/api/audio/control", "/api/intro", "/api/intro/shown", "/api/intro/decide", "/api/intro/ask", "/api/intro/reduced_later", "/api/onboarding/trial", "/api/style/forget", "/api/listen/notes", "/api/topo/play_now", "/api/topo/brief", "/api/google/drivefile/connect", "/api/google/profile", "/api/google/extra/connect", "/api/google/extra/disconnect", "/api/home/cast/devices", "/api/home/cast/scan"} and native == set(BASE_NATIVE) | {"sttDownloadState", "chooseServerHost", "isListenStart", "backToTermux", "retryServer", "reportProblem", "openLicenses", "checkAmbientNoise", "scanCastDevices", "setAuraSettings", "previewAura"}   # 2.15 : *Aura* ; 2.14 : extra/disconnect, home/cast/* & scanCastDevices ; 2.0 : profile, extra/connect & checkAmbientNoise ; 1.88 : openLicenses ; 1.72 : écran « status » (retour à Termux, réessayer) ; 1.71 : phrase d'écoute tapée ; accueil v2 : progression du téléchargement de la dictée ; 2.4 : topo/play_now


# ---------------------------------------------------------------- comportement (node)
HARNESS = r"""
const nodes = {};
function node(id) {
  if (!nodes[id]) nodes[id] = { id, hidden: false, textContent: "", innerHTML: "", disabled: false, onclick: null, attrs: {}, style: {},
    classes: new Set(), setAttribute(k, v) { this.attrs[k] = String(v); },
    classList: { toggle: (c, on) => { on ? nodes[id].classes.add(c) : nodes[id].classes.delete(c); } } };
  return nodes[id];
}
const $ = (id) => node(id);
const document = { querySelector: () => node("track") };
let clock = 0;
const performance = { now: () => clock };
let timers = [], intervals = [], nextId = 1;
const setTimeout = (fn, ms) => { const t = { id: nextId++, fn, ms }; timers.push(t); return t.id; };
const clearTimeout = (id) => { timers = timers.filter((t) => t.id !== id); };
const setInterval = (fn, ms) => { const t = { id: nextId++, fn, ms }; intervals.push(t); return t.id; };
const clearInterval = (id) => { intervals = intervals.filter((t) => t.id !== id); };
const calls = [];
let reply = null;
async function api(path, body) { calls.push({ path, body }); return reply(path, body); }
__JS__
const snap = () => ({ hidden: $("audio-bar").hidden, time: $("audio-time").textContent, label: $("audio-label").textContent,
  toggle: $("audio-toggle").attrs["aria-label"], disabled: $("audio-toggle").disabled && $("audio-stop").disabled,
  anyDisabled: $("audio-toggle").disabled || $("audio-stop").disabled, ariaDisabled: $("audio-toggle").attrs["aria-disabled"],
  note: $("audio-note").textContent, err: $("audio-note").classes.has("err"), fill: $("audio-fill").style.width,
  trackHidden: node("track").hidden, ticking: intervals.length, now: node("track").attrs["aria-valuenow"],
  text: node("track").attrs["aria-valuetext"], max: node("track").attrs["aria-valuemax"] });
const flush = () => new Promise((r) => setImmediate(r));
const PLAYING = { id: "x:1", label: "Titre court", state: "playing", position_s: 72, age_s: 3.4, duration_s: 432 };
async function scenario() {
__STEPS__
}
scenario().then((out) => process.stdout.write(JSON.stringify(out)), (e) => { process.stderr.write(String(e)); process.exit(3); });
"""


def run(steps: str):
    if NODE is None:
        pytest.skip("node absent")
    script = HARNESS.replace("__JS__", JS).replace("__STEPS__", steps)
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True, timeout=30)
    assert out.returncode == 0, out.stderr.decode("utf-8", "replace")
    return json.loads(out.stdout.decode("utf-8"))


def test_hidden_without_audio_and_ignores_garbage():
    out = run("""
      const first = (renderAudio(null, 0), snap());
      renderAudio(undefined, 0); renderAudio({ id: "x", state: "stopped" }, 0); renderAudio("playing", 0);
      return { first, after: snap() };""")
    assert out["first"]["hidden"] is True and out["first"]["ticking"] == 0 and out["after"]["hidden"] is True


def test_playing_shows_time_progress_and_ticks_on_its_own():
    out = run("""
      renderAudio(PLAYING, 0);
      const a = snap();
      clock = 5000; intervals[0].fn();
      const b = snap();
      clock = 10 ** 9; intervals[0].fn();
      const c = snap();
      return { a, b, c, calls: calls.length };""")
    a, b, c = out["a"], out["b"], out["c"]
    assert a["hidden"] is False and a["label"] == "Titre court" and a["time"] == "1:15 / 7:12" and a["toggle"] == "Mettre en pause"
    assert a["ticking"] == 1 and a["note"] == "" and a["trackHidden"] is False and a["max"] == "432" and a["now"] == "75"
    assert a["text"] == "1 min 15 sur 7 min 12" and a["fill"] == "17.5%"
    assert b["time"] == "1:20 / 7:12" and c["time"] == "7:12 / 7:12" and c["fill"] == "100.0%"   # borné par la durée
    assert out["calls"] == 0   # le minuteur d'affichage ne lance aucune requête


def test_paused_freezes_time_stops_the_timer_and_offers_resume():
    out = run("""
      renderAudio(PLAYING, 0);
      renderAudio({ ...PLAYING, state: "paused", position_s: 90, age_s: 40 }, 1000);
      clock = 60000;
      return { s: snap(), clear: intervals.length };""")
    s = out["s"]
    assert s["time"] == "1:30 / 7:12" and s["toggle"] == "Reprendre la lecture" and s["note"] == "En pause" and s["ticking"] == 0


def test_unknown_duration_hides_the_track_and_long_audio_uses_hours():
    out = run("""
      renderAudio({ ...PLAYING, duration_s: null, position_s: 72, age_s: 0 }, 0);
      const a = snap();
      renderAudio({ ...PLAYING, duration_s: 4000, position_s: 3700, age_s: 0 }, 0);
      return { a, b: snap() };""")
    assert out["a"]["time"] == "1:12" and out["a"]["trackHidden"] is True
    assert out["b"]["time"] == "1:01:40 / 1:06:40"


def test_buttons_disabled_while_pending_then_follow_the_server_state():
    out = run("""
      reply = async () => ({ ok: true, state: "pending" });
      renderAudio(PLAYING, 0);
      $("audio-toggle").onclick();
      const during = snap();
      await flush();
      const sent = snap();
      $("audio-toggle").onclick();   // second appui pendant l'attente : ignoré
      renderAudio({ ...PLAYING, state: "paused" }, 100);
      return { during, sent, after: snap(), calls, waits: timers.length };""")
    assert out["during"]["disabled"] is True and out["during"]["ariaDisabled"] == "true" and out["during"]["note"] == "Pause…"
    assert out["sent"]["disabled"] is True and out["sent"]["note"] == "Pause…"
    assert len(out["calls"]) == 1 and out["calls"][0] == {"path": "/api/audio/control", "body": {"id": "x:1", "action": "pause"}}
    assert out["after"]["anyDisabled"] is False and out["after"]["ariaDisabled"] == "false" and out["after"]["note"] == "En pause"
    assert out["waits"] == 0   # l'attente de 10 s est annulée quand l'état arrive


def test_pending_timeout_10s():
    out = run("""
      reply = async () => ({ ok: true, state: "pending" });
      renderAudio(PLAYING, 0);
      $("audio-stop").onclick(); await flush();
      const wait = timers.find((t) => t.ms === 10000);
      const during = snap();
      wait.fn();
      return { during, after: snap(), has: !!wait, hasErrTimer: timers.some((t) => t.ms === 4000) };""")
    assert out["has"] and out["during"]["note"] == "Arrêt…" and out["during"]["disabled"] is True
    assert out["after"]["note"] == "Le téléphone n'a pas répondu." and out["after"]["err"] is True
    assert out["after"]["anyDisabled"] is False and out["hasErrTimer"]


def test_stop_succeeds_when_audio_becomes_null():
    out = run("""
      reply = async () => ({ ok: true, state: "pending" });
      renderAudio(PLAYING, 0);
      $("audio-stop").onclick(); await flush();
      renderAudio(null, 50);
      return { s: snap(), timers: timers.length };""")
    assert out["s"]["hidden"] is True and out["timers"] == 0


@pytest.mark.parametrize("answer,expected,err", [
    ('{ ok: false, error: "verrouille" }', "Déverrouille ton téléphone pour reprendre.", True),
    ('{ ok: false, error: "indisponible" }', "Le téléphone n'a pas pu reprendre.", True),
    ('{ ok: false, error: "autre" }', "Le téléphone n'a pas pu reprendre.", True),
])
def test_resume_errors_show_a_message_and_re_enable(answer, expected, err):
    out = run("""
      reply = async () => (%s);
      renderAudio({ ...PLAYING, state: "paused" }, 0);
      $("audio-toggle").onclick(); await flush();
      const shown = snap();
      timers.find((t) => t.ms === 4000).fn();
      return { shown, later: snap() };""" % answer)
    assert out["shown"]["note"] == expected and out["shown"]["err"] is err and out["shown"]["anyDisabled"] is False
    assert out["later"]["note"] == "En pause" and out["later"]["err"] is False   # retour à l'état du serveur après 4 s


def test_unknown_audio_hides_and_network_error_is_told():
    out = run("""
      reply = async () => ({ ok: false, error: "aucun_audio" });
      renderAudio(PLAYING, 0);
      $("audio-stop").onclick(); await flush();
      const hidden = snap();
      reply = async () => { throw new Error("Failed to fetch"); };
      renderAudio(PLAYING, 0);
      $("audio-toggle").onclick(); await flush();
      return { hidden, net: snap() };""")
    assert out["hidden"]["hidden"] is True
    assert out["net"]["note"] == "Pas de réponse du serveur." and out["net"]["anyDisabled"] is False


def test_already_in_state_clears_the_wait_without_a_command():
    out = run("""
      reply = async () => ({ ok: true, state: "paused" });
      renderAudio({ ...PLAYING, state: "paused" }, 0);
      $("audio-toggle").onclick(); await flush();
      return { s: snap(), timers: timers.length };""")
    assert out["s"]["anyDisabled"] is False and out["timers"] == 0
