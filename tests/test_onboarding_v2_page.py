"""Accueil v2 (1.61, cahier notes internes) : la page. Trois écrans, essai, « Tout est déjà prêt », écran d'état sur 401.

Le serveur ne sert que « / » : l'accueil est un bloc de clovis/ui/index.html (window.clovisOnboarding). Ces tests lisent la page
comme un texte, confrontent ses écritures aux contrats du serveur, et exécutent par node les fonctions pures extraites."""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest
from _page_fr import FR as FR_TEXTS

from clovis import access, policy, providers, whatsnew

HTML = (Path(__file__).parent.parent / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
START = HTML.index("window.clovisOnboarding = (() => {")
BLOCK = HTML[START:HTML.index("</script>", START)]
MAIN = HTML[HTML.index("</script>", START):]
CSS = HTML[HTML.index("/* Accueil (lot 4, P1"):HTML.index("</style>")]

# Avant l'accueil v2 (page 1.60) : aucun appel /api/* ni ClovisNative ne doit disparaître (compte avant / après : 24 et 50).
# 1.63 : /api/self et /api/style/examples ne sont plus appelés par la page (24 devient 22) ; /api/style/forget est nouveau.
APIS_BEFORE = {
    "/api/audio/control", "/api/chat", "/api/config", "/api/confirm", "/api/events", "/api/google/connect",
    "/api/google/disconnect", "/api/google/drive/connect", "/api/google/mail/log", "/api/google/mail/undo",
    "/api/google/status", "/api/listen/undo", "/api/llm/key", "/api/llm/test", "/api/notifications/ledger",
    "/api/packages", "/api/reset", "/api/settings", "/api/stop", "/api/style",
    "/api/topo/state", "/api/upload"}
NATIVE_BEFORE = set("""checkWakeName clearSpeakerPrint clearVoiceprint dropFollowUp enrollCancel enrollFinish enrollRecord enrollResult
enrollStart expectFollowUp followUpUserStarted getAppSettings getAppVersion getPhoneAccess getPresencePrint getSpeakerPrint
getVoiceSettings getVoiceVolumes getVoiceprint getWakeNames getWakeState listEngines listVoices listen listenFollowUp
noteServerLastId openAppDetails openNotificationAccess previewVoice requestPhoneAccess setAppSetting setConfirmPending setEngine
setEnrollTarget setHighPrecision setSpeech setVoice setWakeSensitivity setWakeWord speak speakEvent speakerEnrollCancel
speakerEnrollFinish speakerEnrollRecord speakerEnrollStart startEnroll startSttDownload stopListening stopSpeaking
sttDownloadState""".split())
APIS_NEW = {"/api/lang", "/api/google/drivefile/connect", "/api/google/profile", "/api/google/extra/connect", "/api/google/extra/disconnect",
            "/api/home/cast/devices", "/api/home/cast/scan",
            "/api/intro", "/api/intro/shown", "/api/intro/decide", "/api/intro/ask", "/api/intro/reduced_later",
            "/api/onboarding/trial", "/api/style/forget", "/api/listen/notes", "/api/topo/play_now", "/api/topo/brief"}   # 2.14 : extra/disconnect, home/cast/* ; 2.10 : topo en cartes ; 1.63 : /api/style/forget ; 1.72 : /api/listen/notes ; 2.0 : profile & extra/connect ; 2.4 : topo play_now


def apis(text: str) -> set:
    return set(re.findall(r"""["'`](/api/[A-Za-z0-9_/]+)""", text))


def natives(text: str) -> set:
    return (set(re.findall(r'nativeCall\("(\w+)"', text)) | set(re.findall(r'nativeJson\("(\w+)"', text))
            | set(re.findall(r"native\.(\w+)\(", text)) | set(re.findall(r'has\("(\w+)"\)', text))
            | set(re.findall(r'hasMethod\("(\w+)"\)', text)))


def _as_catalog(text: str) -> str:
    """Un texte à variables du gabarit d'avant (`${esc(wakeText())}`) tel qu'il est écrit dans fr.json (`{wake}`)."""
    return text.replace("${esc(wakeText())}", "{wake}").replace("${esc(S.name)}", "{name}")


def fn(name: str, end: str, text: str = BLOCK) -> str:
    return text[text.index(name):text.index(end, text.index(name))]


# ---------- rien de retiré ----------

@pytest.mark.unit
def test_no_api_call_and_no_native_method_was_removed():
    assert len(APIS_BEFORE) == 22 and len(NATIVE_BEFORE) == 50
    assert APIS_BEFORE <= apis(HTML), sorted(APIS_BEFORE - apis(HTML))
    assert NATIVE_BEFORE <= natives(HTML), sorted(NATIVE_BEFORE - natives(HTML))
    assert apis(HTML) - APIS_BEFORE == APIS_NEW                    # seules les routes du second accueil sont nouvelles
    assert len(apis(HTML)) == 22 + len(APIS_NEW)


@pytest.mark.unit
def test_the_page_never_grants_an_access_itself():
    assert re.findall(r'nativeCall\("(\w+)", val\)', BLOCK) == ["requestPhoneAccess"]
    assert 'nativeCall("requestPhoneAccess", id)' in MAIN


# ---------- l'accueil : trois écrans, essai, prêt ----------

@pytest.mark.unit
def test_screens_and_exact_texts():
    texts = (
        "Bonjour, je suis ${esc(S.name)}.", "Je vis sur ce téléphone. Certaines choses partent quand même ailleurs. Les voici.",
        "Reste sur ce téléphone", "Part chez le service qui me fait réfléchir (vous le choisissez juste après)",
        "Votre voix et son empreinte", "Le mot d'éveil", "Vos réglages", "Vos demandes", "Le texte de l'écran, quand je le lis",
        "Les messages que je résume pour vous", "Vous m'appelez « ${esc(wakeText())} ».", "Changer de nom",
        "Pour réfléchir, j'ai besoin d'un service.", "Choisissez-en un. Collez sa clé. Je vérifie qu'elle marche.",
        "Pas encore de clé ? Il faut créer un compte chez le service, souvent avec un paiement. Comptez une dizaine de minutes. "
        "Je garde votre place.",
        "Conseillé pour commencer", "Où trouver ma clé", "Je reviens plus tard",
        "Pour vous entendre, il me faut le micro.", "En continu", "Seulement déverrouillé", "Seulement quand je touche",
        "Je garde le micro ouvert pour entendre « ${esc(wakeText())} ». Le petit point vert reste allumé.",
        "Android va vous demander le micro, puis les notifications. Acceptez les deux : sans les notifications, Android me coupe.",
        "Android a bloqué cet accès. Touchez « Ouvrir les réglages », puis Autorisations.", "Votre choix d'avant est gardé.",
        "Pas maintenant", "Dites « ${esc(wakeText())} » pour essayer.",
        "Dites seulement « ${esc(wakeText())} ». Je réponds par un bip.", "Touchez le rond quand vous voulez me parler.",
        "Je vous ai entendu.", "Vous pourrez essayer plus tard.",
        "Je ne connais pas encore votre voix : je risque de ne pas vous entendre.", "Apprendre ma voix", "C'est parti",
        "Tout est déjà prêt.", "Passer", "Revoir quand même", "Micro et notifications : accordés",
        "Je ne suis pas encore relié à mon serveur.",
        "Relancez l'appairage depuis le PC, puis rouvrez-moi. Rien n'est perdu : votre clé et vos réglages sont gardés sur le serveur.",
        "Je ne vous ai pas assez bien entendu. On recommence, ou on garde « Jarvis » (mot d'éveil par défaut) ?",
        "Garder « Jarvis » (mot d'éveil par défaut)", "Recommencer")
    for text in texts:
        assert text in BLOCK or _as_catalog(text) in FR_TEXTS.values(), text
    assert "Je suis prêt. Dites « {wake} », ou écrivez-moi." in FR_TEXTS.values() and 't("msg_ready"' in MAIN


@pytest.mark.unit
def test_old_screens_are_gone_from_the_welcome():
    assert "STEP_COUNT" not in BLOCK and "const STEPS" not in BLOCK
    for gone in ("Langue", "Apprentissage de la voix", "Récapitulatif", "Dictée haute précision", "Clovis PC", "Apparence"):
        assert f'title: "{gone}"' not in BLOCK
    assert re.findall(r"^    (status|a1|a2|a3|trial|ready|name|wake|enroll):", BLOCK, re.M) == [
        "status", "a1", "a2", "a3", "trial", "ready", "name", "wake", "enroll"]
    assert 'const DOT_SCREENS = ["a1", "a2", "a3", "trial"]' in BLOCK


@pytest.mark.unit
def test_welcome_texts_use_vous_never_tu():
    strings = [a or b for a, b in re.findall(r'"([^"\n]{12,})"|`([^`\n]{12,})`', BLOCK)]
    text = re.sub(r"\$\{[^}]*\}|<[^>]+>", " ", " ".join(strings))
    assert not re.search(r"\b(tu|ton|ta|tes|toi)\b", text, re.I), re.findall(r"\b(?:tu|ton|ta|tes|toi)\b", text, re.I)


@pytest.mark.unit
def test_key_states_are_the_exact_texts_and_continue_follows_them():
    for text in ("Clé valide.", "Clé refusée. Vérifiez-la.", "Ce compte n'a pas de crédit. Ajoutez-en chez {p}, puis réessayez.",
                 "Modèle inconnu.", "Pas de réseau : je n'ai pas pu vérifier la clé. Continuez, ou réessayez avec du réseau.",
                 "Le service est saturé. Réessayez dans une minute.", "Collez d'abord la clé.", "J'essaie la clé…"):
        assert text in BLOCK, text
    assert 'const KEY_PASS = ["ok", "rate", "network"]' in BLOCK
    assert "dis: S.busy || !KEY_PASS.includes(S.keyCode)" in BLOCK
    assert '"fix", "Corriger"' in BLOCK


@pytest.mark.unit
def test_skip_rules_a2_needs_a_valid_or_rate_test_and_network_never_skips():
    route = fn("function buildRoute", "async function open")
    assert 'o.keyed && (o.code === "ok" || o.code === "rate")' in route and "network" not in route
    assert "if (!o.welcome) route.push" in route and 'return route.length ? route.concat("trial") : ["ready"]' in route
    assert 'if (o.reduced) return ["a3", "trial"]' in route


def _node(code: str):
    node = shutil.which("node")
    if node is None:
        pytest.skip("node absent")
    out = subprocess.run([node, "-"], input=code.encode("utf-8"), capture_output=True, timeout=30, check=True)
    return json.loads(out.stdout.decode("utf-8"))


ROUTE_JS = ("const granted = (a, id) => !!(a && a[id] && a[id].granted);\n"
            "const accessOk = (a) => granted(a, 'mic') && granted(a, 'post_notifications');\n")
GRANTED = {"mic": {"granted": True}, "post_notifications": {"granted": True}}
HALF = {"mic": {"granted": True}, "post_notifications": {"granted": False}}


def _opts(**o):
    base = {"reduced": False, "welcome": False, "keyed": False, "code": "no_key", "access": None}
    return {**base, **o}


@pytest.mark.unit
@pytest.mark.parametrize("o, expected", [
    (_opts(), ["a1", "a2", "a3", "trial"]),
    (_opts(welcome=True, keyed=True, code="ok", access=GRANTED), ["ready"]),
    (_opts(welcome=True, keyed=True, code="rate", access=GRANTED), ["ready"]),
    (_opts(welcome=True, keyed=True, code="network", access=GRANTED), ["a2", "trial"]),    # réseau : A2 reste ouvert
    (_opts(welcome=True, keyed=True, code="bad_key", access=GRANTED), ["a2", "trial"]),
    (_opts(welcome=True, keyed=True, code="ok", access=HALF), ["a3", "trial"]),
    (_opts(keyed=True, code="ok", access=GRANTED), ["a1", "a3", "trial"]),                 # A3 jamais sauté avant welcome_read
    (_opts(keyed=True, code="ok"), ["a1", "a3", "trial"]),
    (_opts(reduced=True, welcome=True, keyed=True, code="ok", access=HALF), ["a3", "trial"]),   # accueil réduit
])
def test_route_skips_the_screens_already_done(o, expected):
    code = ROUTE_JS + fn("function buildRoute", "async function open") + "\nprocess.stdout.write(JSON.stringify(buildRoute(%s)));" % json.dumps(o)
    assert _node(code) == expected


@pytest.mark.unit
def test_writes_follow_the_cahier_and_exist_on_the_server():
    step = fn("function stepNext", "function canCancel")
    assert 'welcome_read: "on", onboarding_step: 1' in step and 'phone_backend: "app"' in step
    assert "providerPatch(), { onboarding_step: 2 }" in step and "listen_mode: S.listen, onboarding_step: 3" in step
    assert 'onboarding_done: "on", onboarding_step: 4, onboarding_replay: "off"' in fn("function finish", "async function closeFlow")
    assert "if (releaseText) patch.whatsnew_seen = releaseText;" in BLOCK
    # « Passer » n'écrit que la fin de l'accueil ; « Pas maintenant » et « Je reviens plus tard » n'écrivent ni accès ni réglage.
    assert 'case "pass": return validate({ onboarding_done: "on", onboarding_step: 4, onboarding_replay: "off" }' in BLOCK
    assert 'case "not-now": ctx.api("/api/intro/reduced_later", {})' in BLOCK
    assert 'case "later-key": return closeFlow();' in BLOCK
    assert "if (S.reduced) return closeFlow(true);" in BLOCK                      # accueil réduit : onboarding_done pas réécrit
    for key in ("welcome_read", "whatsnew_seen", "onboarding_done", "onboarding_step", "onboarding_replay", "listen_mode",
                "llm_provider", "phone_backend", "wake_form", "assistant_name"):
        assert key in policy.SETTINGS, key
    listen = fn("const LISTEN = [", "];")
    assert re.findall(r'\{ id: "(\w+)", name: "[^"]+" \},', listen) == list(policy.LISTEN_MODES)
    assert '"hey_name" : "name"' in BLOCK and set(policy.WAKE_FORMS) == {"hey_name", "name"}
    assert whatsnew.valid(whatsnew.RELEASE)


@pytest.mark.unit
def test_trial_lock_loss_of_speech_and_20_seconds():
    assert "TRIAL_MS = 20000, WAKE_CHECK_MS = 3000, LOCK_MS = 50000, DROP_MS = 5000" in BLOCK
    assert BLOCK.count('"/api/onboarding/trial", { on: true }') == 2 and '"/api/onboarding/trial", { on: false }' in BLOCK
    assert "w.running === false" in BLOCK and "v.enrolled === false" in BLOCK
    assert 'if (S.listen !== "on_demand") {' in fn("function startTrial", "function leaveTrial")
    assert 'onSpeechResult: (text) => { if (window.clovisObApi && window.clovisObApi.swallowSpeech()) return;' in MAIN
    assert "swallowUntil = Date.now() + DROP_MS" in BLOCK and 'S.screen === "trial") || Date.now() < swallowUntil' in BLOCK
    assert 'args[0] === "listening"' in BLOCK and '"onSpeechState"]' in MAIN
    assert 'btn("go", "C\'est parti"' in BLOCK


@pytest.mark.unit
def test_status_screen_on_401_and_the_key_never_stays_in_the_page():
    assert 'error.message === "unpaired") { showStatus(); return true; }' in BLOCK
    assert 'if (field) field.value = "";' in BLOCK and 'body.key = "";' in BLOCK
    assert not re.search(r"\bS\.key\b", BLOCK) and not re.search(r"console\.(log|warn|error|info|debug)", BLOCK)
    assert 'type="password"' in BLOCK and "field.dataset.p === p.id" in BLOCK
    assert set(re.findall(r"writeLocal\((\w+),", BLOCK)) == {"name", "REPLAY_MARK"}


@pytest.mark.unit
def test_providers_and_permission_catalog_are_unchanged_for_the_settings_panel():
    rows = re.findall(r'\{ id: "([^"]+)", name: "([^"]+)", line: "([^"]*)", country: "([^"]*)", page: "([^"]*)", '
                      r'model: "([^"]*)" \}', fn("const PROVIDERS = [", "];"))
    assert [r[0] for r in rows] == list(providers.DISPLAY_ORDER)
    for pid, _name, _line, _country, page, model in rows:
        assert (page, model) == (providers.PROVIDERS[pid].keys_page, providers.PROVIDERS[pid].default_model)
    perms = re.findall(r'\{ id: "([^"]+)", title: "[^"]+", role: "([^"]+)"', fn("const PERMS = [", "];"))
    assert [p[0] for p in perms] == list(access.ACCESS_IDS)
    assert "Object.freeze({ attach, catalog })" in BLOCK


@pytest.mark.unit
def test_css_targets_44px_reduced_motion_and_no_tiny_text():
    new = CSS[CSS.index("/* Accueil v2"):]
    assert "prefers-reduced-motion: reduce" in new and ".intro-btn, .cap-btn { min-height: 44px; min-width: 44px;" in new
    assert all(float(size) >= 13 for size in re.findall(r"font-size: (\d+(?:\.\d+)?)px", new))


@pytest.mark.unit
def test_replay_stays_in__the_settings_and_hooks_forward_callbacks():
    assert '"onVoicesChanged", "onSpeechState"]' in MAIN and "base(...args); onboarding.notify(name, args);" in MAIN
    assert 'id="replay-onboarding">Rejouer l\'accueil</button>' in HTML and "const opened = await onboarding.replay();" in MAIN
    assert BLOCK.count('onboarding_replay: "on"') == 1
    assert "replayLeftOn(settings)" in fn("async function check", "// « Rejouer")


# ---------- fonctions pures de rejeu (extraites de la page, exécutées par node) ----------

def _pure(expression: str):
    code = BLOCK[BLOCK.index("// replay-pure:begin"):BLOCK.index("// replay-pure:end")]
    return _node(code + "\nprocess.stdout.write(JSON.stringify(%s));" % expression)


@pytest.mark.unit
@pytest.mark.parametrize("args, show, clear", [
    ("false, true, true, false", True, False), ("true, true, true, false", True, False), ("true, false, true, false", True, False),
    ("true, false, false, true", False, True), ("true, false, false, false", False, True), ("true, false, true, true", False, True),
    ("false, false, false, true", False, False), ("false, false, true, false", False, False)])
def test_replay_verdict_cases(args, show, clear):
    assert _pure("replayVerdict(%s)" % args) == {"show": show, "clear": clear}


@pytest.mark.unit
@pytest.mark.parametrize("done, marked, stale", [("on", True, True), ("on", False, False), ("off", True, False), (None, True, False)])
def test_server_done_with_a_mark_makes_the_mark_stale(done, marked, stale):
    assert _pure("replayStale(%s, %s)" % (json.dumps(done), json.dumps(marked))) is stale


@pytest.mark.unit
@pytest.mark.parametrize("settings, left", [({"onboarding_done": "on", "onboarding_replay": "on"}, True),
                                            ({"onboarding_done": "off", "onboarding_replay": "on"}, False),
                                            ({"onboarding_done": "on"}, False)])
def test_replay_left_on_after_a_finished_welcome(settings, left):
    assert _pure("replayLeftOn(%s)" % json.dumps(settings)) is left
