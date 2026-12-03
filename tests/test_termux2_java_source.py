"""Garde des sources Java du lot « serveur intégré sans Termux » (cahier notes internes, R7, R11, R14).

Lecture de texte seulement : aucun Android, aucune compilation. La compilation complète et les bancs Java se lancent à part."""
from __future__ import annotations

import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
POCKET = ROOT / "android/src/app/clovis/pocket"
MANIFEST = ROOT / "android/AndroidManifest.xml"
# Les textes visibles sont dans les ressources (i18n du 02/12/2026) : le code cite la clé, values-fr garde le français.
FR_STRINGS = (ROOT / "android/res/values-fr/strings.xml").read_text(encoding="utf-8")

# Noms de variables ou de constantes qui portent un secret ou une clé : jamais dans une instruction Log.
SECRET_NAMES = re.compile(r"\b(secret|keyApp|appKey|pairKey|pair_key|key_app|KEY_APP|KEY_SECRET|PREF_KEY)\b")
# Fichiers du lot : noms plus génériques (key, fresh, current, candidate) interdits aussi.
LOT_FILES = {"AppPairing.java", "BridgeIdentity.java", "PairingStore.java", "BridgeService.java", "ServerLauncher.java",
             "ServerGate.java", "TermuxReturn.java", "ServerHostChooser.java", "ServerHostActivity.java", "ClovisBridge.java"}
LOT_NAMES = re.compile(r"\b(key|fresh|current|candidate|pending)\b")
LOG_STATEMENT = re.compile(r"\bLog\.[a-z]\((?:[^;\"]|\"(?:\\.|[^\"\\])*\")*;", re.DOTALL)
STRING_LITERAL = re.compile(r"\"(?:\\.|[^\"\\])*\"")


def source(name: str) -> str:
    return (POCKET / name).read_text(encoding="utf-8")


def method_body(text: str, signature: str) -> str:
    """Corps (accolades comprises) de la première méthode dont la déclaration contient `signature`."""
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


def test_server_host_activity_not_exported():
    manifest = MANIFEST.read_text(encoding="utf-8")
    match = re.search(r"<activity\b[^>]*android:name=\"\.ServerHostActivity\"[^>]*>", manifest)
    assert match, "ServerHostActivity absente du manifeste"
    tag = match.group(0)
    assert 'android:exported="false"' in tag
    assert "android:excludeFromRecents=\"true\"" in tag
    assert "<intent-filter" not in manifest[match.end():match.end() + 200].split("</activity>")[0] or tag.endswith("/>")
    assert (POCKET / "ServerHostActivity.java").is_file()


def test_still_eighteen_permissions():
    manifest = MANIFEST.read_text(encoding="utf-8")
    assert len(re.findall(r"<uses-permission\b", manifest)) == 15   # 2.0 Play Store : READ_SMS, SEND_SMS, READ_CALL_LOG retirées


def test_no_log_line_carries_a_key_or_secret():
    offenders = []
    for path in sorted(POCKET.glob("*.java")):
        text = path.read_text(encoding="utf-8")
        for match in LOG_STATEMENT.finditer(text):
            statement = match.group(0)
            line = text.count("\n", 0, match.start()) + 1
            if re.search(r"key_app|pair_key", statement):
                offenders.append(f"{path.name}:{line}")
                continue
            bare = STRING_LITERAL.sub('""', statement)
            if SECRET_NAMES.search(bare) or (path.name in LOT_FILES and LOT_NAMES.search(bare)):
                offenders.append(f"{path.name}:{line}")
    assert not offenders, "valeur de clé ou de secret possible au journal : " + ", ".join(offenders)


def test_new_classes_log_only_exception_classes():
    for name in ("AppPairing.java", "BridgeIdentity.java"):
        text = source(name)
        for match in LOG_STATEMENT.finditer(text):
            statement = match.group(0)
            if "Exception" in statement or "RuntimeException" in statement or "e." in statement:
                assert "getClass().getSimpleName()" in statement, f"{name} : journal sans classe seule"


def test_start_app_deposits_before_bind():
    text = source("ServerLauncher.java")
    body = method_body(text, "private static void startApp(")
    deposit = body.find("AppPairing.deposit(")
    assert deposit >= 0, "startApp ne dépose rien"
    binds = [body.find(token) for token in ("tryBind(", "bindService(") if body.find(token) >= 0]
    assert binds and deposit < min(binds), "le dépôt doit précéder la liaison"
    assert text.count("AppPairing.deposit(") >= 1


def test_deposit_never_throws_and_uses_pure_classes():
    text = source("AppPairing.java")
    assert "static synchronized String key(Context" in text
    assert "static void deposit(Context" in text
    for token in ("PairingSlots.create(", "PendingFiles.ensureDir(", "PendingFiles.depositSecret(", "PendingFiles.depositPair(", ".commit()"):
        assert token in text, token
    body = method_body(text, "static void deposit(Context")
    assert "catch (" in body


def test_bridge_identity_shape():
    text = source("BridgeIdentity.java")
    assert "static synchronized String of(Context" in text
    assert ".commit()" in text
    service = source("BridgeService.java")
    assert "private String secret()" not in service
    assert "static void registerTermux(Context" in service


def test_flush_uses_pyline():
    body = method_body(source("ServerService.java"), "private static void flush(")
    assert "PyLine.describe(" in body
    assert '"py: " + line' not in body


def test_headless_uses_host_check():
    text = source("HeadlessRun.java")
    assert "HostCheck.headlessReady(" in method_body(text, "private boolean serverReady(")
    body = method_body(text, "private boolean ensureServer(")
    assert "serverReady()" in body
    assert "ClovisHttp.isServerUp()" not in body


def test_pairing_store_modes():
    text = source("PairingStore.java")
    assert "PairingSlots.pairAllowed(" in text
    assert "PairingSlots.rejectAllowed(" in text


def test_javascript_bridge_exposes_three_methods():
    text = source("ClovisBridge.java")
    for name in ("getServerHost", "backToTermux", "retryServer"):
        assert re.search(r"@JavascriptInterface\s+public\s+\w+\s+" + name + r"\(", text), name
    assert "termux_installed" in source("ServerGate.java")           # la réponse de getServerHost est bâtie par ServerGate.hostJson
    assert "ServerGate.hostJson(" in method_body(text, "public String getServerHost(")
    assert "ServerGate.backToTermux(" in method_body(text, "public void backToTermux(")
    assert "recreateIfUsable(" in method_body(text, "public void retryServer(")


def test_switch_to_keeps_two_arguments_and_adds_callback():
    text = source("ServerLauncher.java")
    assert "static void switchTo(Context context, String target)" in text
    assert "static void switchTo(Context context, String target, Runnable done)" in text


def test_main_activity_delegates_new_logic():
    text = source("MainActivity.java")
    gate = source("ServerGate.java")
    assert "ServerGate.boot(this, new ServerGate.Screen()" in method_body(text, "private void boot(")
    assert "static void boot(Context context, Screen screen)" in gate
    for name in ("showPage", "onResume"):
        assert "PageReload.mustRecreate(" in method_body(text, "void " + name + "(")
    for decision in ("HostCheck.decide(", "HostCheck.shouldQuery("):
        assert decision in method_body(gate, "private void loop(")


# ---------------------------------------------------------------- relecture 02 (notes internes)

def test_c2_headless_never_loops_ensure_on_a_held_port():
    text = source("HeadlessRun.java")
    body = method_body(text, "private boolean ensureServer(")
    first_ensure = body.index("ServerLauncher.ensure(")
    assert "HostCheck.headlessBlocked(" in body and body.index("HostCheck.headlessBlocked(") < first_ensure
    loop = body[body.index("while ("):]
    assert "HostCheck.headlessBlocked(" in loop, "port tenu : à revérifier à chaque tour"
    assert "HostCheck.headlessShouldEnsure(" in loop
    assert "ServerLauncher.processAlive(context)) {" not in loop, "l'ancien ensure sans garde du port est resté"
    assert "MSG_PORT_HELD" in text


def test_c2_headless_control_request_is_the_gate_one():
    text = source("HeadlessRun.java")
    body = method_body(text, "private boolean serverReady(")
    for token in ("HostCheck.headlessReady(", "HostCheck.headlessNeedsQuery(", "ServerGate.queryHost(",
                  "HostCheck.headlessAnswerGood(", "hostConfirmed = true"):
        assert token in body, token
    assert body.index("HostCheck.headlessNeedsQuery(") < body.index("ServerGate.queryHost(")
    assert "/api/settings" not in text, "une seule implémentation de la requête de contrôle : ServerGate.queryHost"
    assert source("ServerGate.java").count('"/api/settings"') == 1
    assert "queryHost(context)" in method_body(source("ServerGate.java"), "private void loop(")
    assert "private boolean hostConfirmed" in text           # un drapeau par exécution (HeadlessRun est créé par commande)


def test_c3_notification_and_crash_guard_recreate_the_live_activity():
    activity = source("MainActivity.java")
    focus = method_body(activity, "public void onWindowFocusChanged(")
    assert "hasFocus" in focus and "PageReload.mustRecreate(" in focus and "recreateOnce()" in focus
    assert "ServerGate.setLive(this)" in method_body(activity, "protected void onResume(")
    assert "ServerGate.clearLive(this)" in method_body(activity, "protected void onPause(")
    gate = source("ServerGate.java")
    assert "WeakReference<MainActivity>" in gate
    assert "recreateOnce()" in method_body(gate, "static void recreateLive(")
    assert "ServerGate::recreateLive" in method_body(source("BridgeService.java"), "public int onStartCommand(")
    assert "ServerGate::recreateLive" in method_body(source("ServerLauncher.java"), "private static void forceTermux(")


def test_c4_termux_mode_asks_to_stop_a_stray_server():
    gate = source("ServerGate.java")
    loop = method_body(gate, "private void loop(")
    assert "case STOP_STRAY:" in loop
    assert "HostCheck.mustStopStray(" in loop and "ServerLauncher.stopStray(context)" in loop
    assert "R.string.gate_stopping_title" in gate and "Arrêt du serveur intégré en cours" in FR_STRINGS
    assert "strayAlive" in method_body(gate, "private String timeoutDetail(")
    launcher = source("ServerLauncher.java")
    body = method_body(launcher, "static void stopStray(Context")
    assert "EXEC.execute(" in body and "stopAndWait(" in body


def test_c5_shortcut_is_disabled_in_termux_mode_and_chooser_guarded():
    body = method_body(source("TermuxReturn.java"), "static void sync(")
    assert "disableShortcuts(" in body and "R.string.already_termux" in body
    assert "enableShortcuts(" in body and body.index("enableShortcuts(") < body.index("setDynamicShortcuts(")
    assert re.search(r"(if\s*\(\s*!?\s*manager\.setDynamicShortcuts\(|boolean\s+\w+\s*=\s*manager\.setDynamicShortcuts\()", body), "valeur rendue ignorée"
    create = method_body(source("ServerHostActivity.java"), "protected void onCreate(")
    guard = create.index("ServerLauncher.isApp(this)")
    assert "finish()" in create[guard:] and "return;" in create[guard:]
    assert guard < create.index("ServerHostChooser.show(")
    assert "R.string.already_termux" in create and "Déjà sur Termux" in FR_STRINGS


def test_c7_main_thread_only_reads_the_app_key():
    store = source("PairingStore.java")
    assert "AppPairing.peek(" in method_body(store, "String key()")
    assert "AppPairing.key(" not in store
    pairing = source("AppPairing.java")
    peek = method_body(pairing, "static String peek(")
    assert "commit()" not in peek and "apply()" not in peek and "create(" not in peek
    callers = sorted(p.name for p in POCKET.glob("*.java") if "AppPairing.key(" in p.read_text(encoding="utf-8"))
    assert callers == ["ServerLauncher.java"], callers   # le dépôt (AppPairing.deposit) l'appelle en interne, sur le fil EXEC
    switch = method_body(source("ServerLauncher.java"), "static void switchTo(Context context, String target, Runnable done)")
    assert "AppPairing.key(app)" in switch
    assert switch.index("AppPairing.key(app)") < switch.index("startApp(app)")


def test_c8_recreate_is_requested_once_and_pair_recreates_directly():
    activity = source("MainActivity.java")
    assert re.search(r"private boolean recreating;", activity)
    once = method_body(activity, "void recreateOnce(")
    assert "PageReload.canRecreate(recreating" in once and "recreating = true" in once
    new_intent = method_body(activity, "protected void onNewIntent(")
    assert "this::recreateOnce" in new_intent and "this::showPage" not in new_intent
    assert "recreateOnce()" in method_body(activity, "private void showPage(")
    assert "recreateOnce()" in method_body(activity, "protected void onResume(")
    gate = method_body(source("ServerGate.java"), "static void recreateIfUsable(")
    assert "recreateOnce()" in gate


def test_c10_store_goes_through_pick_and_no_dead_code():
    assert "PairingSlots.pick(" in method_body(source("PairingStore.java"), "String key()")
    slots = source("PairingSlots.java")
    assert "static String slot(" not in slots
    production = "".join(p.read_text(encoding="utf-8") for p in POCKET.glob("*.java") if p.name != "PairingSlots.java")
    for name in re.findall(r"^    static \w+(?:<[^>]*>)? (\w+)\(", slots, re.M):
        uses = slots.count(name + "(") - 1 + production.count("PairingSlots." + name + "(")   # appels internes + externes, hors définition
        assert uses >= 1, "code mort : PairingSlots." + name


def test_stop_stray_rereads_the_mode_before_stopping():
    """Vérification 04, constat 1 : un passage au mode intégré entre-temps n'arrête jamais le serveur intégré légitime."""
    source = (Path(__file__).resolve().parent.parent / "android/src/app/clovis/pocket/ServerLauncher.java").read_text(encoding="utf-8")
    body = source[source.index("static void stopStray"):]
    assert body.index("if (isApp(app))") < body.index("stopAndWait(app)")
