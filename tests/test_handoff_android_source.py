"""Garde des sources Android de la passation, version B (cahier notes internes § 4.3, § 4.5, § 7, § 9
n° 25 bis, 29, 29 bis et 30).

Lecture de texte seulement : aucune compilation, aucun Android. Les bancs Java (ChooserCheck, ServerLauncherCheck) et la
compilation de l'APK se lancent à part (android/build.sh)."""
from __future__ import annotations

import re
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
POCKET = ROOT / "android/src/app/clovis/pocket"
MANIFEST = ROOT / "android/AndroidManifest.xml"
RULES = ROOT / "android/res/xml/data_extraction_rules.xml"
ANDROID = "{http://schemas.android.com/apk/res/android}"

# Composants exportés AVANT la version B : la liste ne grandit pas (« aucun composant exporté neuf »).
EXPORTED_BEFORE = {"MainActivity", "AssistActivity", "OAuthRedirectActivity", "MessageListener", "WorkSignalReceiver",
                   "ListenProbeReceiver", "RingProbeReceiver",
                   # 2.19 : VoiceInteractionService + RecognitionService (protégés par BIND_*)
                   "ClovisVoiceInteractionService", "ClovisRecognitionService"}
LOG_STATEMENT = re.compile(r"\b(?:Log\.[a-z]|env\.log)\((?:[^;\"]|\"(?:\\.|[^\"\\])*\")*;", re.DOTALL)
STRING_LITERAL = re.compile(r"\"(?:\\.|[^\"\\])*\"")
HANDOFF_LOG_FILES = ("HandoffImport.java", "HandoffFlow.java", "HandoffFs.java", "HandoffClient.java", "ServerHostChooser.java")
# Dans une instruction Log : jamais le secret, une clé, un chemin, un nom de fichier du manifeste ni un message d'exception.
FORBIDDEN_IN_LOG = re.compile(r"\b(secret|Secret|key|Key|pairKey|termuxKey|getMessage|getPath|getAbsolutePath|toString|"
                              r"entry|entries|manifest|child|file|path|name)\b")


def source(name: str) -> str:
    return (POCKET / name).read_text(encoding="utf-8")


def code_only(text: str) -> str:
    """Le texte sans commentaires (// et /* */), pour tester l'absence d'un mot dans le CODE."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.DOTALL)
    return re.sub(r"//[^\n]*", "", text)


def method_body(text: str, signature: str) -> str:
    start = text.index(signature)
    brace = text.index("{", text.index(")", start))
    depth = 0
    for i in range(brace, len(text)):
        if text[i] == "{":
            depth += 1
        elif text[i] == "}":
            depth -= 1
            if depth == 0:
                return text[brace:i + 1]
    raise AssertionError("accolade fermante introuvable : " + signature)


# ---------------------------------------------------------------------------------------------- manifeste (n° 25, 25 bis)

def test_manifest_still_18_permissions():
    manifest = MANIFEST.read_text(encoding="utf-8")
    assert len(re.findall(r"<uses-permission\b", manifest)) == 17   # 2.0 : 15 ; 2.14 : +2 Wi-Fi Cast


def test_manifest_has_data_extraction_rules():
    app = ET.parse(MANIFEST).getroot().find("application")
    assert app.get(ANDROID + "dataExtractionRules") == "@xml/data_extraction_rules"
    assert app.get(ANDROID + "allowBackup") == "false"
    root = ET.parse(RULES).getroot()
    assert root.tag == "data-extraction-rules"
    assert [child.tag for child in root] == ["cloud-backup", "device-transfer"]
    for section in root:
        assert [e.tag for e in section] == ["exclude"] * len(list(section)), "aucune inclusion"
        domains = {e.get("domain") for e in section}
        assert {"root", "file", "database", "sharedpref", "external"} <= domains, section.tag


def test_no_new_exported_component_nor_new_component():
    app = ET.parse(MANIFEST).getroot().find("application")
    exported = set()
    for component in app:
        if component.tag in ("activity", "service", "receiver", "provider"):
            if component.get(ANDROID + "exported") == "true":
                exported.add(component.get(ANDROID + "name").lstrip("."))
    assert exported == EXPORTED_BEFORE, exported ^ EXPORTED_BEFORE
    names = [c.get(ANDROID + "name") for c in app if c.tag in ("activity", "service", "receiver", "provider")]
    assert not [n for n in names if "andoff" in n], "aucun composant neuf pour la passation"


# ---------------------------------------------------------------------------------------------- chemins qui mènent à HandoffImport

def test_no_javascript_method_reaches_handoff_import():
    text = source("ClovisBridge.java")
    assert "Handoff" not in text, "ClovisBridge ne nomme aucune classe de la passation"
    for name in sorted(p.name for p in POCKET.glob("*.java")):
        if "@JavascriptInterface" in source(name):
            assert "HandoffImport" not in source(name), name


def test_import_run_is_called_from_the_native_chooser_only():
    callers = sorted(p.name for p in POCKET.glob("*.java") if "HandoffImport.run(" in p.read_text(encoding="utf-8"))
    assert callers == ["ServerHostChooser.java"], callers
    for name in ("HandoffClient", "HandoffSession", "HandoffStore", "HandoffFs"):
        users = sorted(p.name for p in POCKET.glob("*.java") if name in p.read_text(encoding="utf-8") and not p.name.startswith("Handoff"))
        assert set(users) <= {"ServerHostChooser.java", "Fs.java", "AppPairing.java"}, (name, users)   # hors de la famille Handoff*, seule la boîte les nomme


def test_no_exported_component_or_intent_leads_to_the_import():
    """Récepteurs, activités et services exportés : aucune mention de la copie ni de la boîte qui la lance."""
    for name in sorted(EXPORTED_BEFORE | {"BootReceiver", "ClovisWidget", "WidgetActionReceiver", "ConfirmReceiver"}):
        text = source(name + ".java")
        assert not re.search(r"HandoffImport\.run|HandoffClient|HandoffSession|ServerHostChooser", text), name
    # Aucune intention (action) neuve : le manifeste ne cite jamais la passation.
    assert "handoff" not in MANIFEST.read_text(encoding="utf-8").lower()
    # ServerHostActivity (ouvre la boîte) reste non exportée.
    assert re.search(r'android:name="\.ServerHostActivity"\s+android:exported="false"', MANIFEST.read_text(encoding="utf-8"))
    # Les seules lectures de `resume`/`resumePending` hors de la copie : le lanceur et le dépôt (aucune ne copie quoi que ce soit).
    resumers = sorted(p.name for p in POCKET.glob("*.java") if re.search(r"HandoffImport\.resume", p.read_text(encoding="utf-8")))
    assert resumers == ["ServerLauncher.java"], resumers


# ---------------------------------------------------------------------------------------------- reprise avant dépôt, drapeau

def test_resume_comes_before_any_deposit():
    launcher = source("ServerLauncher.java")
    ensure = method_body(launcher, "static String ensure(Context")
    # `ensure` et `restart` passent par la route RÉELLE (le troisième argument n'est plus un faux en dur)
    assert "ServerLauncherCore.route(mode(app), HandoffImport.active, HandoffImport.recoveryWanted(app))" in ensure
    assert "Route.RESUME" in ensure and "HandoffImport.recover(app)" in ensure
    assert "EXEC.execute(" in ensure and ensure.index("recoveryWanted") < ensure.index("launch(app)")
    restart = method_body(launcher, "static void restart(Context")
    assert "ServerLauncherCore.route(mode(app), HandoffImport.active, HandoffImport.recoveryWanted(app))" in restart
    assert "Route.RESUME" in restart and "HandoffImport.recover(app)" in restart
    assert "route(mode(app), HandoffImport.active, false)" in method_body(launcher, "private static String launch(Context")
    switch = method_body(launcher, "static void switchTo(Context context, String target, Runnable done)")
    assert "HandoffImport.resume(app, false)" in switch
    assert switch.index("HandoffImport.resume(") < switch.index("AppPairing.key(app)") < switch.index("startApp(app)")
    # le dépôt lui-même refuse de passer devant une copie complète en attente
    deposit = method_body(source("AppPairing.java"), "static void deposit(Context")
    assert deposit.index(".resumePending()") < deposit.index("PendingFiles.ensureDir(")
    # la reprise : jour J s'il manque, mode intégré par commit, puis démarrage
    enter = method_body(launcher, "static void enterApp(")
    assert enter.index("KEY_HANDOFF_DAY") < enter.index("setMode(app, MODE_APP)") < enter.index("startApp(app)")
    assert "commit()" in enter and "overwriteDay" in enter
    assert 'KEY_HANDOFF_DAY = "handoff_day"' in source("ServerMode.java")
    # le contrôle de reprise : une lecture de préférence, puis de simples exists
    wanted = method_body(source("HandoffImport.java"), "static boolean recoveryWanted(")
    assert wanted.index("ServerMode.copyRunning(app)") < wanted.index("resumePending()") and "leftoverMark()" in wanted
    assert "Files.isRegularFile(passation().resolve(MARK)" in source("HandoffStore.java")
    assert "Files.isRegularFile(clovis().resolve(MARK)" in source("HandoffStore.java")


def test_bridge_service_recovers_in_both_modes():
    service = source("BridgeService.java")
    start = method_body(service, "public int onStartCommand(")
    assert "ServerLauncher.isApp(this) || HandoffImport.recoveryWanted(this)" in start
    assert start.index("recoveryWanted") < start.index("ServerLauncher.ensure(this)")


def test_durable_preferences_for_the_copy():
    mode = source("ServerMode.java")
    for token in ('KEY_COPY_RUNNING = "handoff_running"', 'KEY_NO_RESUME = "handoff_noresume"', 'KEY_FORCED_NOTICE = "forced_notice"', ".commit()"):
        assert token in mode, token
    env = method_body(source("HandoffImport.java"), "public boolean setRunning(")
    assert "ServerMode.putFlag(app, ServerMode.KEY_COPY_RUNNING, on)" in env
    # la phrase du retour forcé n'est plus en mémoire seulement (constat 10)
    launcher = source("ServerLauncher.java")
    assert "volatile String forcedNotice" not in launcher
    assert "KEY_FORCED_NOTICE" in method_body(launcher, "static void setMode(")
    assert "KEY_FORCED_NOTICE" in method_body(launcher, "private static void forceTermux(")


def test_flow_is_pure_and_android_is_only_wired_in_the_import():
    flow = source("HandoffFlow.java")
    assert not re.findall(r"^import (android\.|java\.io\.File;)", flow, re.MULTILINE)
    assert "Log." not in code_only(flow) and "Toast" not in flow and "Context" not in code_only(flow)
    text = source("HandoffImport.java")
    for token in ("new HandoffFlow(new AndroidEnv(", "implements HandoffFlow.Env", "clovis-termux-watch"):
        assert token in text, token
    assert "waitFree(" not in code_only(text) and "markComplete(" not in code_only(text), "toute l'orchestration est dans HandoffFlow"
    assert len(text.splitlines()) < 400


def test_flow_order_is_the_cahier_order():
    flow = source("HandoffFlow.java")
    copy = method_body(flow, "String copy(")
    order = [copy.index(t) for t in ("setRunning(true)", "runSession()", "PORT_FREE_SUCCESS_MS", "mark(result)", "placeCopy(false)",
                                     "env.enterApp(", "finishMark()", "setRunning(false)")]
    assert order == sorted(order), order
    assert re.search(r"finally\s*\{[^}]*env\.setActive\(false\);", copy), "drapeau baissé dans un finally"
    to_termux = method_body(flow, "private void toTermux(")
    assert to_termux.index("setMode(") < to_termux.index("setActive(false)") < to_termux.index("spawnWatch(true")
    assert "WATCH_TOTAL_MS = 630_000L" in flow and "MAX_LAUNCHES = 3" in flow and "VERIFY_MS = 35_000L" in flow
    session = code_only(source("HandoffSession.java"))
    assert "markComplete" not in session and "eraseMark" not in code_only(source("HandoffImport.java"))
    assert "closeAll()" in method_body(session, "Result run(") and "closeQuietly()" in method_body(session, "private void fetch(")
    assert "resumeBanned" in method_body(flow, "Resumed resume(") and "abandon(" in flow
    assert "serverAlive()" in method_body(flow, "private Placed placeCopy(") and "stopServer()" in flow


def test_flag_is_lowered_in_a_finally_on_every_path():
    text = source("HandoffImport.java")
    assert "static volatile boolean active;" in text
    copy = method_body(text, "private static void copy(")
    assert re.search(r"finally\s*\{[^}]*active = false;", copy), "drapeau baissé dans un finally"
    assert "flow.recover(true)" in copy, "une erreur interne laisse l'état durable décider (reprise ou surveillance)"
    run = method_body(text, "static boolean run(")
    assert "active = true;" in run and "ServerLauncher.execute(" in run
    assert run.index("active = true;") < run.index("ServerLauncher.execute(")
    # la relance de Termux n'est PAS sur EXEC : un fil à elle
    spawn = method_body(text, "public void spawnWatch(")
    assert "new Thread(" in spawn and "ServerLauncher.execute" not in spawn and "EXEC" not in spawn
    assert "watchGen" in spawn and "force" in spawn
    env = text[text.index("implements HandoffFlow.Env"):]
    assert "TermuxLauncher.start(app)" in env and "BridgeIdentity.of(app)" in env and "termuxKey()" in env


def test_termux_is_never_launched_while_the_flag_is_up():
    text = source("ServerLauncher.java")
    for match in re.finditer(r"TermuxLauncher\.start\(", text):
        before = text[max(0, match.start() - 900):match.start()]
        assert "ServerLauncherCore.route(" in before or "ServerLauncherCore.mayLaunchTermux(" in before, text.count("\n", 0, match.start()) + 1
    assert text.count("TermuxLauncher.start(") == 5   # launch, restartNow, switchTo, stopStray, forceTermux
    switch = method_body(text, "static void switchTo(Context context, String target, Runnable done)")
    assert "switchAllowed(HandoffImport.active)" in switch and "REFUSED_BUSY" in switch
    assert switch.index("switchAllowed(") < switch.index("EXEC.execute(")
    assert text.count("HandoffImport.active") >= 6
    # la surveillance de Termux (HandoffFlow) ne passe pas par ces portes : elle ne dépend pas du drapeau, elle le laisse baissé
    assert "TermuxLauncher.start(" not in source("HandoffFlow.java") and "launchTermux()" in source("HandoffFlow.java")


def test_native_waiting_view_during_the_copy():
    loop = method_body(source("ServerGate.java"), "private void loop(")
    assert "HandoffImport.active" in loop and "HandoffPlan.TITLE_BUSY" in loop
    assert loop.index("HandoffImport.active") < loop.index("screen.launch()")
    assert loop.index("HandoffImport.active") < loop.index("queryHost(")
    waiting = method_body(source("MainActivity.java"), "private void showWaiting(")
    assert "HandoffImport.active" in waiting and "retryButton.setVisibility" in waiting
    assert "backToTermuxButton.setVisibility(!copying" in waiting


# ---------------------------------------------------------------------------------------------- client, système de fichiers

def test_client_never_sends_the_pairing_key_origin_or_referer():
    raw = source("HandoffClient.java")
    code = code_only(raw)
    assert "X-Clovis-Key" not in raw and "HEADER_KEY" not in raw
    for word in ("Origin", "Referer", "origin", "referer", "ClovisHttp"):
        assert word not in code, word
    for token in ("Proxy.NO_PROXY", "setInstanceFollowRedirects(false)", "setFixedLengthStreamingMode(body.length)",
                  "Config.SERVER_URL", '"POST"', "MAX_REPLY", "x-handoff-"):
        assert token in code, token
    assert "implements HandoffSession.Transport" in code


def test_fs_uses_os_open_with_exclusive_nofollow_0600_and_fsync():
    code = code_only(source("HandoffFs.java"))
    assert "implements Fs" in code
    for token in ("Os.open(", "O_CREAT", "O_EXCL", "O_WRONLY", "O_NOFOLLOW", "0600", "0700", "Os.fsync(", "Os.rename(",
                  "Os.mkdir(", "Os.chmod(", "Os.remove("):
        assert token in code, token
    create = method_body(code, "public Out create600(")
    assert "MODE_FILE" in create and "O_EXCL" in create
    rename = method_body(code, "public void rename(")
    assert rename.index("exists(to)") < rename.index("Os.rename(")   # jamais d'écrasement
    assert "Os.fsync(fd)" in method_body(code, "public void syncDir(")
    assert "path" not in re.findall(r'new IOException\(([^;]*)\);', code).__str__().lower().replace("chemin", "")


# ---------------------------------------------------------------------------------------------- journal (n° 30)

def test_no_log_carries_a_secret_a_key_a_path_a_name_or_an_exception_message():
    offenders = []
    for name in HANDOFF_LOG_FILES + ("ServerLauncher.java", "AppPairing.java"):
        text = source(name)
        for match in LOG_STATEMENT.finditer(text):
            bare = STRING_LITERAL.sub('""', match.group(0))
            tokens = FORBIDDEN_IN_LOG.findall(bare)
            if name in ("ServerLauncher.java", "AppPairing.java"):
                tokens = [t for t in tokens if t in ("secret", "Secret", "termuxKey", "pairKey", "getMessage", "getPath", "getAbsolutePath")]
            if tokens:
                offenders.append(f"{name}:{text.count(chr(10), 0, match.start()) + 1}:{tokens}")
    assert not offenders, offenders
    # La session et les décisions n'ont jamais de journal (existant) ; le client et le système de fichiers non plus.
    for name in ("HandoffClient.java", "HandoffFs.java", "HandoffPlan.java", "HandoffWire.java", "HandoffSession.java", "HandoffStore.java"):
        assert not re.search(r"\bLog\.", source(name)), name


def test_log_lines_have_the_form_of_handoff_files_describe():
    python = (ROOT / "clovis/handoff_files.py").read_text(encoding="utf-8")
    plan = source("HandoffPlan.java")
    for fragment in ('"%s, %d octets"', '", %d entrées"', '"journal, %d jours, %d octets"', '"topo, %d fichiers, %d octets"',
                     '"réglages, empreinte "', '"google, "', "client collé, non copié"):
        assert fragment in python, fragment
    for fragment in ('+ " octets"', '", " + entries + " entrées"', '"journal, " + days + " jours, " + bytes + " octets"',
                     '"topo, " + files + " fichiers, " + bytes + " octets"', '"réglages, empreinte "', '"google, copié"',
                     "google, client collé, non copié", '" fichiers, "', "empreintes égales", " ignorés"):
        assert fragment in plan, fragment
    counts = source("HandoffCounts.java")
    assert "HandoffPlan.TOP_FILES.contains(name)" in counts, "seuls les noms de la liste blanche sont journalisés"
    assert "settingsDigest12()" in counts and "store.counts(name)" in counts
    assert "journalLine(" in counts and "topoLine(" in counts and "googleLine(" in counts
    assert "summaryLine(" in source("HandoffFlow.java") and "HandoffCounts.log(" in source("HandoffImport.java")
    assert "Log." not in code_only(counts)


# ---------------------------------------------------------------------------------------------- boîte, retours, 503

def test_chooser_box_rules():
    code = code_only(source("ServerHostChooser.java"))
    assert code.count("setFilterTouchesWhenObscured(true)") == 1 and code.count("protect(dialog.getButton(") == 2
    assert "HandoffPlan.BUTTON_YES" in code and "HandoffPlan.BUTTON_NO" in code and "HandoffPlan.TITLE" in code
    assert 'HandoffPlan.dialogText("copie", trialData)' in code
    assert "HandoffPlan.answer(false, () -> startCopy(activity))" in code
    assert "CHECK_MS = 3_000L" in code and "future.get(CHECK_MS" in code
    assert "HandoffPlan.mayOfferCopy(" in code and "HandoffPlan.offersCopy(" in code
    check = method_body(code, "private static void offerCopyIfPossible(")
    assert "new Thread(" in check and "runOnUiThread" in check   # vérifications hors du fil principal
    assert "HandoffImport.run(activity, ServerGate::recreateLive)" in code
    assert "ServerGate.recreateIfUsable(activity)" in method_body(code, "private static void startCopy(")
    assert "HandoffPlan.returnQuestion(" in code and "HandoffPlan.preconditions(" in code
    assert code.index("hasEssaiData()") > 0
    # constats 6, 8 et 13 : relance possible exigée, jamais la boîte d'essai à la place de la copie, une seule boîte à la fois
    assert "Config.TERMUX_PERMISSION" in code and "TermuxReturn.installed(app)" in code and "canRelaunch" in code
    assert "HandoffPlan.noCopyMessage(preflight.decision)" in code
    offer = method_body(code, "private static void offerCopyIfPossible(")
    assert offer.index("noCopyMessage") < offer.index("showClassic(activity, onDone)")
    assert "AtomicBoolean BOX" in code and "BOX.compareAndSet(false, true)" in code and "BOX.set(false)" in code


def test_dated_return_phrase_on_every_return():
    launcher = source("ServerLauncher.java")
    assert "HandoffPlan.returnNotice(ServerMode.handoffDay(app)" in method_body(launcher, "static void switchTo(Context context, String target, Runnable done)")
    force = method_body(launcher, "private static void forceTermux(")
    assert force.index("setMode(app, MODE_TERMUX)") < force.index("KEY_FORCED_NOTICE") < force.index("refreshBridgeNotification(app)")
    assert "remove(ServerMode.KEY_FORCED_NOTICE)" in method_body(launcher, "static void setMode(")
    assert "ServerLauncher.forcedNotice(context)" in source("BridgeService.java")
    # un seul message par porte, et la phrase est dite quand Termux répond (pas à l'envoi de la demande)
    switch = method_body(launcher, "static void switchTo(Context context, String target, Runnable done)")
    assert "noticeWhenUp(app, notice)" in switch and "toastOnMain(app, notice)" not in switch
    assert "HandoffPlan.doorToast(" in source("ServerHostChooser.java") and "HandoffPlan.doorToast(" in source("ServerGate.java")
    # retour forcé juste après la passation : port tenu par Termux (constat 5), sans préparation anticipée
    gone = method_body(launcher, "private static ServerLauncherCore.Verdict onServerGone(")
    assert "returnIfTermuxHolds(app)" in gone
    assert "HandoffPlan.forceAfterAbandon(" in method_body(launcher, "private static void returnIfTermuxHolds(")
    assert "ServerLauncherCore.withNotice(" in source("BridgeService.java")
    # Les trois portes passent toutes par switchTo (termux) : bouton d'attente, page, raccourci (boîte), notification.
    assert "ServerLauncher.switchTo(activity, ServerLauncher.MODE_TERMUX" in source("ServerGate.java")
    assert "ServerLauncher.switchTo(this, ServerLauncher.MODE_TERMUX" in source("BridgeService.java")
    assert "ServerHostChooser.show(this" in source("ServerHostActivity.java")


def test_503_is_unavailable_never_a_refused_key():
    assert "status == 503" in source("WaitPlan.java") and "Verdict.UNAVAILABLE" in source("WaitPlan.java")
    assert "response.status == 503" in source("CopilotWatcher.java")
    headless = source("HeadlessRun.java")
    chat = method_body(headless, "private boolean sendChat(")
    assert "response.status == 503" in chat and chat.index("== 503") < chat.index("R.string.headless_refused")
    assert "MSG_NO_SERVER" in chat[chat.index("== 503"):chat.index("R.string.headless_refused")]
    assert "status == 503" in headless   # la livraison du copilote le gérait déjà
    # La clé n'est jugée refusée que sur un 401, jamais sur un autre statut.
    assert "== HTTP_UNAUTHORIZED" in source("ClovisHttp.java")
    for name in ("PairingStore.java", "ShareUploader.java"):
        assert "503" not in source(name), name
    callers = sorted(p.name for p in POCKET.glob("*.java") if "markRejected()" in p.read_text(encoding="utf-8") and p.name != "PairingStore.java")
    assert callers == ["ShareUploader.java"], callers
    assert "if (e.unauthorized)" in source("ShareUploader.java")


def test_benches_are_wired_and_pure():
    build = (ROOT / "android/build.sh").read_text(encoding="utf-8")
    assert re.search(r"for c in [^;]*\bChooserCheck\b[^;]*; do", build)
    for bench in ("ChooserCheck.java", "ServerLauncherCheck.java"):
        text = (ROOT / "android/check/app/clovis/pocket" / bench).read_text(encoding="utf-8")
        assert not re.search(r"^import android\.", text, re.MULTILINE), bench
    assert "handoff()" in (ROOT / "android/check/app/clovis/pocket/ServerLauncherCheck.java").read_text(encoding="utf-8")
    for name in ("HandoffPlan.java", "ServerLauncherCore.java"):
        assert not [i for i in re.findall(r"^import ([\w.]+)", source(name), re.MULTILINE) if i.startswith("android.")], name


def test_chooser_box_lock_is_released_when_the_box_is_gone():
    # F3 : références faibles au dialogue et à l'activité ; verrou libéré si le dialogue n'est plus affiché ou l'activité détruite.
    text = source("ServerHostChooser.java")
    assert "WeakReference<AlertDialog>" in text and "WeakReference<Activity>" in text
    assert "isShowing()" in text and "isDestroyed()" in text and "GEN.get() == mine" in text


def test_no_new_dependency_nor_library_in_the_build():
    build = (ROOT / "android/build.sh").read_text(encoding="utf-8")
    assert len(re.findall(r'^[A-Z_]+_(?:AAR|JAR)="\$ROOT/libs/', build, re.MULTILINE)) == 5
    assert not re.search(r"androidx|implementation\s|dependencies\s*\{", source("HandoffImport.java") + source("HandoffClient.java"))


def test_files_are_french_lf_and_ascii_names():
    for name in ("HandoffFs.java", "HandoffClient.java", "HandoffImport.java", "HandoffFlow.java", "HandoffCounts.java", "ServerHostChooser.java"):
        raw = (POCKET / name).read_bytes()
        assert b"\r" not in raw, name
    assert b"\r" not in RULES.read_bytes()
    assert b"\r" not in Path(__file__).read_bytes()


def test_import_bench_is_wired_pure_and_the_e2e_uses_the_real_client():
    build = (ROOT / "android/build.sh").read_text(encoding="utf-8")
    assert len(re.findall(r"\bHandoffImportCheck\b", build)) == 2, "compilé et lancé"
    bench = ROOT / "android/check/app/clovis/pocket"
    for name in ("HandoffImportCheck.java", "HandoffWorld.java"):
        assert not re.search(r"^import android\.", (bench / name).read_text(encoding="utf-8"), re.MULTILINE), name
    world = (bench / "HandoffWorld.java").read_text(encoding="utf-8")
    assert "extends Error" in world, "la mort simulée n'est jamais rattrapée par le code testé"
    for name in ("HandoffClient.java", "HandoffFlow.java", "HandoffCounts.java"):
        assert not re.search(r"^import android\.", source(name), re.MULTILINE), name
    e2e = (bench / "HandoffE2E.java").read_text(encoding="utf-8")
    assert "new HandoffClient(port)" in e2e and "SocketTransport" not in e2e and "markComplete(r.manifest)" in e2e
    # aucun fichier neuf n'a CR, et les fichiers de plus de 400 lignes sont ceux qui l'étaient déjà
    for path in (list(POCKET.glob("Handoff*.java")) + list(bench.glob("Handoff*.java"))):
        assert b"\r" not in path.read_bytes(), path.name
    for name in ("HandoffImport.java", "HandoffFlow.java", "HandoffCounts.java", "HandoffClient.java", "HandoffPlan.java", "HandoffWorld.java"):
        text = (POCKET / name).read_text(encoding="utf-8") if (POCKET / name).exists() else (bench / name).read_text(encoding="utf-8")
        assert len(text.splitlines()) < 400, name
