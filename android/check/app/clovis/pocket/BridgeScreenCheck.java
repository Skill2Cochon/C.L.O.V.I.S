package app.clovis.pocket;

import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Banc PC (java pur) des routes d'écran du pont (lot 3, L5 ; {@link ScreenRoutes} par {@link BridgeRouter}) avec un faux
 * écran : schémas exacts, ordre des gardes (accessibilité absente 503, verrouillé 423 sauf l'appel, liste noire 403 pour
 * lecture, capture, gestes et ouverture, bornes de l'écran 400), refus du téléphone rendus tels quels (mot de passe,
 * champ absent, Entrée absente, écran protégé, permission d'appel), appel une seule fois par requête, et jamais
 * d'appel au téléphone quand une garde refuse. Noms et numéros inventés. Sortie 0 = tout est bon.
 */
public final class BridgeScreenCheck {
    private static final String SECRET = "Q".repeat(30) + "r-_" + "s".repeat(10);
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 1, 2};
    private static int failures;
    private static int counter;

    /** Faux écran : enregistre chaque geste ; refus programmables. */
    static final class FakeScreen implements ScreenActions {
        boolean connected = true;
        boolean locked;
        String foreground = "app.essai";
        String shotBefore = "app.essai";
        String shotAfter = "app.essai";
        PhoneActions.Failure refuse;
        final List<String> calls = new ArrayList<>();

        private void maybeRefuse(String call) throws PhoneActions.Failure {
            calls.add(call);
            if (refuse != null) {
                throw refuse;
            }
        }

        @Override
        public boolean connected() {
            return connected;
        }

        @Override
        public boolean locked() {
            return locked;
        }

        @Override
        public int[] screenSize() {
            return new int[] {1280, 2856};
        }

        @Override
        public String foregroundPackage() {
            return foreground;
        }

        @Override
        public State readScreen() throws PhoneActions.Failure {
            maybeRefuse("state");
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("a11y_tree", Collections.emptyList());
            state.put("phone_state", ScreenDump.phoneState(new ScreenDump.Phone(foreground, "", "", null, false,
                    false)));
            return new State(state, foreground);
        }

        @Override
        public void tap(int x, int y) throws PhoneActions.Failure {
            maybeRefuse("tap " + x + "," + y);
        }

        @Override
        public void swipe(int startX, int startY, int endX, int endY, int durationMs) throws PhoneActions.Failure {
            maybeRefuse("swipe " + startX + "," + startY + "," + endX + "," + endY + "," + durationMs);
        }

        @Override
        public void typeText(String text, boolean clear) throws PhoneActions.Failure {
            maybeRefuse("text " + text.length() + " " + clear);
        }

        @Override
        public void globalAction(int action) throws PhoneActions.Failure {
            maybeRefuse("global " + action);
        }

        @Override
        public void key(String key) throws PhoneActions.Failure {
            maybeRefuse("key " + key);
        }

        @Override
        public List<ScreenRules.App> apps() throws PhoneActions.Failure {
            maybeRefuse("apps");
            return Arrays.asList(new ScreenRules.App("org.exemple.zeta", "Zeta", false, 2, "2.0"),
                    new ScreenRules.App("app.essai", "Essai", false, 7, "1.0"));
        }

        @Override
        public void openApp(String packageName) throws PhoneActions.Failure {
            maybeRefuse("app " + packageName);
        }

        @Override
        public void openLink(String link) throws PhoneActions.Failure {
            maybeRefuse("link");
        }

        @Override
        public void call(String number) throws PhoneActions.Failure {
            maybeRefuse("call " + number);
        }

        @Override
        public Shot screenshot() throws PhoneActions.Failure {
            maybeRefuse("shot");
            return new Shot(PNG, shotBefore, shotAfter);
        }
    }

    public static void main(String[] args) throws Exception {
        BridgeAuth auth = new BridgeAuth(SECRET);
        FakeScreen screen = new FakeScreen();
        BridgeRouter router = new BridgeRouter(new NoPhone(), screen, "1.22", auth, ZoneOffset.UTC,
                new SmsRules.Ledger(64));

        Map<?, ?> hello = result(get(router, "/v1/hello?nonce=" + "a".repeat(32), "a".repeat(32)));
        expect("hello : les 11 routes de L5 annoncées", ((List<?>) hello.get("routes")).containsAll(Arrays.asList(
                "/v1/state", "/v1/tap", "/v1/swipe", "/v1/text", "/v1/global", "/v1/key", "/v1/packages", "/v1/app",
                "/v1/link", "/v1/call", "/v1/screenshot")));

        reads(router, screen);
        gestures(router, screen);
        keysAndText(router, screen);
        launches(router, screen);
        calls(router, screen);
        guards(auth);

        BridgeRouter bare = new BridgeRouter(new NoPhone(), "1.22", auth, ZoneOffset.UTC,
                new SmsRules.Ledger(8));
        expect("routeur sans écran : /v1/state -> 503 a11y_off", code(get(bare, "/v1/state")).equals("a11y_off")
                && get(bare, "/v1/state").status == 503);
        expect("routeur sans écran : appui -> 503 a11y_off", post(bare, "/v1/tap", "{\"x\":1,\"y\":1}").status == 503);

        System.out.println(failures == 0 ? "BridgeScreenCheck OK" : "BridgeScreenCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void reads(BridgeRouter router, FakeScreen screen) {
        BridgeRouter.Reply state = get(router, "/v1/state");
        expect("état : 200, forme du Portal", state.status == 200 && result(state).containsKey("phone_state"));
        expect("état : paramètre inattendu -> 400", get(router, "/v1/state?x=1").status == 400);
        screen.foreground = "com.ing.banking";
        BridgeRouter.Reply blocked = get(router, "/v1/state");
        expect("état d'une app protégée : 403 blocked, rien de l'écran rendu", blocked.status == 403
                && "blocked".equals(code(blocked)) && !body(blocked).contains("phone_state"));
        screen.foreground = "org.exemple.cryptobox";
        expect("état d'une app protégée par mot-clé : 403 blocked", get(router, "/v1/state").status == 403);
        screen.foreground = "app.essai";
        screen.locked = true;
        screen.calls.clear();
        BridgeRouter.Reply locked = get(router, "/v1/state");
        expect("état verrouillé : 423 locked, écran jamais lu", locked.status == 423 && "locked".equals(code(locked))
                && screen.calls.isEmpty());
        expect("capture verrouillé : 423 locked, aucune capture", get(router, "/v1/screenshot").status == 423
                && screen.calls.isEmpty());
        expect("liste des apps verrouillé : permise (comme Termux)", get(router, "/v1/packages").status == 200);
        screen.locked = false;
        screen.connected = false;
        screen.calls.clear();
        BridgeRouter.Reply off = get(router, "/v1/state");
        expect("état sans accessibilité : 503 a11y_off, phrase claire", off.status == 503 && "a11y_off".equals(code(off))
                && body(off).contains("Accessibilité de Clovis non activée") && screen.calls.isEmpty());
        expect("capture sans accessibilité : 503", get(router, "/v1/screenshot").status == 503);
        BridgeRouter.Reply apps = get(router, "/v1/packages");
        List<?> list = (List<?>) envelope(apps).get("result");
        expect("apps sans accessibilité : 200, format du Portal, tri par libellé", apps.status == 200 && list.size() == 2
                && "Essai".equals(((Map<?, ?>) list.get(0)).get("label"))
                && ((Map<?, ?>) list.get(0)).get("versionCode") instanceof Long);
        screen.connected = true;

        BridgeRouter.Reply shot = get(router, "/v1/screenshot");
        Map<?, ?> image = result(shot);
        expect("capture : 200 {image PNG base64, packageName}", shot.status == 200 && "app.essai".equals(
                image.get("packageName")) && Arrays.equals(PNG, Base64.getDecoder().decode((String) image.get("image"))));
        screen.shotBefore = "com.coinbase.android";
        expect("capture d'une app protégée (avant) : 403 blocked, aucune image", get(router, "/v1/screenshot").status
                == 403 && !body(get(router, "/v1/screenshot")).contains("image"));
        screen.shotBefore = "app.essai";
        screen.shotAfter = "be.bmid.itsme";
        expect("capture d'une app protégée (après) : 403 blocked", "blocked".equals(code(get(router, "/v1/screenshot"))));
        screen.shotAfter = "com.android.systemui";
        BridgeRouter.Reply shade = get(router, "/v1/screenshot");
        expect("capture volet des notifications ouvert : 403 blocked, aucune image", shade.status == 403
                && "blocked".equals(code(shade)) && !body(shade).contains("image") && body(shade).contains("Volet"));
        screen.shotAfter = "org.exemple";
        BridgeRouter.Reply changed = get(router, "/v1/screenshot");
        expect("capture pendant un changement d'app : 500, aucune image", changed.status == 500
                && !body(changed).contains("image"));
        screen.shotAfter = "app.essai";
        screen.refuse = new PhoneActions.Failure("secure", "Écran protégé par l'app : capture impossible.");
        BridgeRouter.Reply secure = get(router, "/v1/screenshot");
        expect("écran protégé : 403 secure, dit dans l'erreur", secure.status == 403 && "secure".equals(code(secure))
                && body(secure).contains("protégé"));
        screen.refuse = null;

        // 1.29 : racine de la fenêtre absente -> 503 unreadable, sans need, jamais 500.
        screen.refuse = new PhoneActions.Failure("unreadable", ScreenRules.SCREEN_UNREADABLE_TEXT);
        BridgeRouter.Reply unreadable = get(router, "/v1/state");
        expect("1.29 : écran illisible : 503 unreadable, sans need, texte du contrat", unreadable.status == 503
                && "unreadable".equals(code(unreadable)) && !envelope(unreadable).containsKey("need")
                && ScreenRules.SCREEN_UNREADABLE_TEXT.equals(envelope(unreadable).get("error")));
        expect("1.29 : écran illisible : jamais 500", unreadable.status != 500
                && BridgeFormat.statusOf("unreadable") == 503 && BridgeFormat.needOf("unreadable") == null
                && ScreenRules.SCREEN_UNREADABLE_TEXT.equals(BridgeFormat.messageOf("unreadable")));
        screen.refuse = null;
    }

    private static void gestures(BridgeRouter router, FakeScreen screen) {
        screen.calls.clear();
        expect("appui : 200 {}", post(router, "/v1/tap", "{\"x\":640,\"y\":1400}").status == 200
                && "{}".equals(BridgeJson.write(result(post(router, "/v1/tap", "{\"x\":0,\"y\":0}"))))
                && screen.calls.contains("tap 640,1400"));
        String[] badTaps = {"{\"x\":-1,\"y\":10}", "{\"x\":1280,\"y\":10}", "{\"x\":10,\"y\":2856}",
            "{\"x\":1.5,\"y\":10}", "{\"x\":\"10\",\"y\":10}", "{\"x\":10}", "{\"x\":10,\"y\":10,\"z\":1}",
            "{\"x\":99999999999,\"y\":10}", "[]"};
        screen.calls.clear();
        for (String raw : badTaps) {
            BridgeRouter.Reply reply = post(router, "/v1/tap", raw);
            expect("appui refusé : " + raw, reply.status == 400 && "bad_request".equals(code(reply)));
        }
        expect("appuis refusés : aucun geste", screen.calls.isEmpty());

        expect("glissement : 200, durée transmise", post(router, "/v1/swipe",
                "{\"startX\":640,\"startY\":2000,\"endX\":640,\"endY\":800,\"duration\":300}").status == 200
                && screen.calls.contains("swipe 640,2000,640,800,300"));
        expect("glissement : 100 et 2000 ms acceptés", post(router, "/v1/swipe",
                "{\"startX\":1,\"startY\":1,\"endX\":2,\"endY\":2,\"duration\":100}").status == 200
                && post(router, "/v1/swipe", "{\"startX\":1,\"startY\":1,\"endX\":2,\"endY\":2,\"duration\":2000}")
                .status == 200);
        screen.calls.clear();
        String[] badSwipes = {"{\"startX\":1,\"startY\":1,\"endX\":2,\"endY\":2,\"duration\":99}",
            "{\"startX\":1,\"startY\":1,\"endX\":2,\"endY\":2,\"duration\":2001}",
            "{\"startX\":1,\"startY\":1,\"endX\":1280,\"endY\":2,\"duration\":300}",
            "{\"startX\":1,\"startY\":-1,\"endX\":2,\"endY\":2,\"duration\":300}",
            "{\"startX\":1,\"startY\":1,\"endX\":2,\"endY\":2}"};
        for (String raw : badSwipes) {
            expect("glissement refusé : " + raw, post(router, "/v1/swipe", raw).status == 400);
        }
        expect("glissements refusés : aucun geste", screen.calls.isEmpty());

        screen.locked = true;
        BridgeRouter.Reply locked = post(router, "/v1/tap", "{\"x\":1,\"y\":1}");
        expect("appui verrouillé : 423 locked, aucun geste", locked.status == 423 && screen.calls.isEmpty());
        expect("glissement verrouillé : 423", post(router, "/v1/swipe",
                "{\"startX\":1,\"startY\":1,\"endX\":2,\"endY\":2,\"duration\":300}").status == 423);
        expect("touche globale verrouillé : 423", post(router, "/v1/global", "{\"action\":2}").status == 423);
        screen.locked = false;
        screen.connected = false;
        expect("appui sans accessibilité : 503", post(router, "/v1/tap", "{\"x\":1,\"y\":1}").status == 503
                && screen.calls.isEmpty());
        screen.connected = true;
        screen.foreground = "com.google.android.apps.authenticator2";
        BridgeRouter.Reply blocked = post(router, "/v1/tap", "{\"x\":1,\"y\":1}");
        expect("appui sur une app protégée : 403 blocked, aucun geste", blocked.status == 403
                && "blocked".equals(code(blocked)) && screen.calls.isEmpty());
        expect("glissement sur une app protégée : 403 blocked", post(router, "/v1/swipe",
                "{\"startX\":1,\"startY\":1,\"endX\":2,\"endY\":2,\"duration\":300}").status == 403);
        expect("Retour et Accueil permis sur une app protégée (pour en sortir)", post(router, "/v1/global",
                "{\"action\":1}").status == 200 && post(router, "/v1/global", "{\"action\":2}").status == 200);
        screen.foreground = "app.essai";
        for (int action = 1; action <= 4; action++) {
            expect("touche globale " + action + " : 200", post(router, "/v1/global", "{\"action\":" + action + "}")
                    .status == 200 && screen.calls.contains("global " + action));
        }
        expect("touches globales 0, 5, 9 et texte refusées", post(router, "/v1/global", "{\"action\":0}").status == 400
                && post(router, "/v1/global", "{\"action\":5}").status == 400
                && post(router, "/v1/global", "{\"action\":9}").status == 400
                && post(router, "/v1/global", "{\"action\":\"home\"}").status == 400);
        screen.refuse = new PhoneActions.Failure("internal", "Geste annulé par Android.");
        BridgeRouter.Reply cancelled = post(router, "/v1/tap", "{\"x\":1,\"y\":1}");
        expect("geste annulé : 500 avec phrase", cancelled.status == 500 && body(cancelled).contains("annulé"));
        screen.refuse = new PhoneActions.Failure("timeout", null);
        expect("geste sans retour : 504 timeout", post(router, "/v1/tap", "{\"x\":1,\"y\":1}").status == 504);
        screen.refuse = null;
    }

    private static void keysAndText(BridgeRouter router, FakeScreen screen) {
        screen.calls.clear();
        String max = BridgeJson.write(Collections.singletonMap("text", "x".repeat(3999) + "😀"));
        expect("saisie : 4 000 caractères acceptés, clear transmis", post(router, "/v1/text",
                max.substring(0, max.length() - 1) + ",\"clear\":false}").status == 200
                && screen.calls.contains("text 4001 false"));
        expect("saisie : 4 001 caractères refusés", post(router, "/v1/text",
                max.substring(0, max.length() - 2) + "y\",\"clear\":true}").status == 400);
        expect("saisie : clear manquant ou non booléen -> 400", post(router, "/v1/text", "{\"text\":\"a\"}").status == 400
                && post(router, "/v1/text", "{\"text\":\"a\",\"clear\":\"true\"}").status == 400);
        screen.refuse = new PhoneActions.Failure("password", "Champ de mot de passe : Clovis n'y écrit pas.");
        BridgeRouter.Reply password = post(router, "/v1/text", "{\"text\":\"a\",\"clear\":true}");
        expect("saisie dans un mot de passe : 403 password", password.status == 403 && "password".equals(code(password)));
        screen.refuse = new PhoneActions.Failure("no_field", "Aucun champ de saisie actif.");
        BridgeRouter.Reply noField = post(router, "/v1/text", "{\"text\":\"a\",\"clear\":true}");
        expect("saisie sans champ actif : 400 no_field", noField.status == 400 && "no_field".equals(code(noField)));
        screen.refuse = null;
        screen.locked = true;
        screen.calls.clear();
        expect("saisie verrouillé : 423, rien écrit", post(router, "/v1/text", "{\"text\":\"a\",\"clear\":true}").status
                == 423 && screen.calls.isEmpty());
        expect("touche verrouillé : 423", post(router, "/v1/key", "{\"key\":\"enter\"}").status == 423);
        screen.locked = false;
        screen.foreground = "com.wallet.crypto.trustapp";
        expect("saisie sur une app protégée : 403 blocked, rien écrit", post(router, "/v1/text",
                "{\"text\":\"a\",\"clear\":true}").status == 403 && screen.calls.isEmpty());
        expect("touche sur une app protégée : 403 blocked", post(router, "/v1/key", "{\"key\":\"delete\"}").status == 403);
        screen.foreground = "app.essai";

        for (String key : ScreenRules.KEYS) {
            expect("touche " + key + " : 200", post(router, "/v1/key", "{\"key\":\"" + key + "\"}").status == 200
                    && screen.calls.contains("key " + key));
        }
        expect("touches inconnues refusées (Enter, back, 66)", post(router, "/v1/key", "{\"key\":\"Enter\"}").status == 400
                && post(router, "/v1/key", "{\"key\":\"back\"}").status == 400
                && post(router, "/v1/key", "{\"key\":66}").status == 400);
        screen.refuse = new PhoneActions.Failure("no_enter", "L'app ne propose pas Entrée ici.");
        BridgeRouter.Reply noEnter = post(router, "/v1/key", "{\"key\":\"enter\"}");
        expect("Entrée absente : 409 no_enter", noEnter.status == 409 && "no_enter".equals(code(noEnter)));
        screen.refuse = new PhoneActions.Failure("not_found", "Aucun champ suivant.");
        expect("Tab sans champ suivant : 404", post(router, "/v1/key", "{\"key\":\"tab\"}").status == 404);
        screen.refuse = null;
    }

    private static void launches(BridgeRouter router, FakeScreen screen) {
        screen.calls.clear();
        expect("ouvrir une app : 200", post(router, "/v1/app", "{\"package\":\"com.whatsapp\"}").status == 200
                && screen.calls.contains("app com.whatsapp"));
        screen.calls.clear();
        BridgeRouter.Reply bank = post(router, "/v1/app", "{\"package\":\"com.ing.banking\"}");
        expect("ouvrir une app protégée : 403 blocked, rien lancé", bank.status == 403 && "blocked".equals(code(bank))
                && screen.calls.isEmpty());
        expect("ouvrir : nom de paquet invalide -> 400, rien lancé", post(router, "/v1/app",
                "{\"package\":\"whatsapp; rm\"}").status == 400 && post(router, "/v1/app", "{\"package\":\"\"}").status
                == 400 && screen.calls.isEmpty());
        screen.refuse = new PhoneActions.Failure("not_found", "App introuvable ou non lançable.");
        expect("ouvrir une app non lançable : 404", post(router, "/v1/app", "{\"package\":\"org.exemple\"}").status
                == 404);
        screen.refuse = null;
        screen.locked = true;
        screen.calls.clear();
        expect("ouvrir verrouillé : 423, rien lancé", post(router, "/v1/app", "{\"package\":\"com.whatsapp\"}").status
                == 423 && post(router, "/v1/link", "{\"link\":\"https://exemple.invalid\"}").status == 423
                && screen.calls.isEmpty());
        screen.locked = false;
        expect("lien https : 200", post(router, "/v1/link", "{\"link\":\"https://exemple.invalid/a\"}").status == 200);
        expect("liens hors liste refusés (javascript, intent, file)", post(router, "/v1/link",
                "{\"link\":\"javascript:alert(1)\"}").status == 400 && post(router, "/v1/link",
                "{\"link\":\"intent://x#Intent;end\"}").status == 400 && post(router, "/v1/link",
                "{\"link\":\"file:///sdcard/x\"}").status == 400);
        screen.connected = false;
        expect("ouvrir sans accessibilité : 503 (aucun lancement depuis l'arrière-plan)", post(router, "/v1/app",
                "{\"package\":\"com.whatsapp\"}").status == 503 && post(router, "/v1/link",
                "{\"link\":\"https://exemple.invalid\"}").status == 503);
        screen.connected = true;
    }

    private static void calls(BridgeRouter router, FakeScreen screen) {
        screen.calls.clear();
        String nonce = nonce();
        expect("appel : numéro brut nettoyé, 200", post(router, "/v1/call", "{\"number\":\"0470 00 00 00\"}", nonce).status
                == 200 && screen.calls.equals(Collections.singletonList("call 0470000000")));
        BridgeRouter.Reply again = post(router, "/v1/call", "{\"number\":\"0470 00 00 00\"}", nonce);
        expect("appel : même requête rejouée -> 401, aucun second appel", again.status == 401
                && screen.calls.size() == 1);
        expect("appel : +32 (0)470.00-00-00 accepté", post(router, "/v1/call", "{\"number\":\"+32 470.00-00-00\"}")
                .status == 200 && screen.calls.contains("call +32470000000"));
        screen.calls.clear();
        String[] badNumbers = {"*123#", "#31#0470000000", "1", "abc", "", "0470 00 00 00 ext", "+" + "1".repeat(21)};
        for (String number : badNumbers) {
            expect("appel refusé : « " + number + " »", post(router, "/v1/call",
                    BridgeJson.write(Collections.singletonMap("number", number))).status == 400);
        }
        expect("appels refusés : aucun appel", screen.calls.isEmpty());
        screen.locked = true;
        expect("appel téléphone verrouillé : permis (spec §4)", post(router, "/v1/call", "{\"number\":\"0470000001\"}")
                .status == 200);
        screen.locked = false;
        screen.refuse = new PhoneActions.Failure("permission", "Téléphone");
        BridgeRouter.Reply permission = post(router, "/v1/call", "{\"number\":\"0470000002\"}");
        expect("appel sans CALL_PHONE : 403 permission, error = « Téléphone »", permission.status == 403
                && "permission".equals(code(permission)) && body(permission).contains("\"error\":\"Téléphone\""));
        screen.refuse = null;
        screen.connected = false;
        expect("appel sans accessibilité : 503", post(router, "/v1/call", "{\"number\":\"0470000003\"}").status == 503);
        screen.connected = true;
    }

    // ------------------------------------------------------------------ outils

    /**
     * Gardes du lot 4 (A1) et des raccourcis (R0) à travers le vrai routeur : écran de permission (5 gestes en 403
     * system_screen, aucun geste transmis), Réglages pendant la fenêtre ouverte par /v1/access/open, volet ouvert
     * (lecture et 4 gestes en 403 shade, touche globale permise).
     */
    private static void guards(BridgeAuth auth) {
        FakeScreen screen = new FakeScreen();
        long[] clock = {5_000_000L};
        ScreenRules.AccessWindow window = new ScreenRules.AccessWindow(() -> clock[0]);
        BridgeRouter router = new BridgeRouter(new NoPhone(), screen, AccessActions.NONE, window, "1.24", auth,
                ZoneOffset.UTC, new SmsRules.Ledger(64));
        String[][] gestures = {
            {"/v1/tap", "{\"x\":10,\"y\":10}"},
            {"/v1/swipe", "{\"startX\":10,\"startY\":10,\"endX\":20,\"endY\":900,\"duration\":300}"},
            {"/v1/text", "{\"text\":\"texte inventé\",\"clear\":false}"},
            {"/v1/key", "{\"key\":\"enter\"}"},
            {"/v1/global", "{\"action\":1}"},
        };
        for (String pkg : ScreenRules.PERMISSION_PACKAGES) {
            screen.foreground = pkg;
            for (String[] gesture : gestures) {
                screen.calls.clear();
                BridgeRouter.Reply reply = post(router, gesture[0], gesture[1]);
                expect("écran de permission " + pkg + " : " + gesture[0] + " -> 403 system_screen, rien transmis",
                        reply.status == 403 && "system_screen".equals(code(reply)) && screen.calls.isEmpty());
            }
        }
        screen.foreground = "com.android.settings";
        for (String[] gesture : gestures) {
            expect("Réglages sans page ouverte par Clovis : " + gesture[0] + " permis",
                    post(router, gesture[0], gesture[1]).status == 200);
        }
        window.opened();
        clock[0] += 60_000L;
        for (String[] gesture : gestures) {
            screen.calls.clear();
            BridgeRouter.Reply reply = post(router, gesture[0], gesture[1]);
            expect("Réglages 1 min après une page d'accès : " + gesture[0] + " -> 403 system_screen",
                    reply.status == 403 && "system_screen".equals(code(reply)) && screen.calls.isEmpty());
        }
        clock[0] += 120_000L;
        expect("Réglages 3 min après : appui permis de nouveau", post(router, "/v1/tap", "{\"x\":10,\"y\":10}").status
                == 200);
        screen.foreground = "com.android.systemui";
        for (String[] gesture : gestures) {
            screen.calls.clear();
            BridgeRouter.Reply reply = post(router, gesture[0], gesture[1]);
            if ("/v1/global".equals(gesture[0])) {
                expect("volet ouvert : /v1/global permis (Retour pour en sortir)", reply.status == 200
                        && screen.calls.equals(Collections.singletonList("global 1")));
            } else {
                expect("volet ouvert : " + gesture[0] + " -> 403 shade, phrase du contrat, rien transmis",
                        reply.status == 403 && "shade".equals(code(reply)) && screen.calls.isEmpty()
                                && body(reply).contains("Volet ouvert, fermez-le d'abord"));
            }
        }
        BridgeRouter.Reply state = get(router, "/v1/state");
        expect("volet ouvert : /v1/state -> 403 shade, aucun arbre rendu", state.status == 403
                && "shade".equals(code(state)) && !body(state).contains("phone_state"));
        screen.foreground = "org.exemple.notes";
        expect("app ordinaire : lecture et appui permis", get(router, "/v1/state").status == 200
                && post(router, "/v1/tap", "{\"x\":10,\"y\":10}").status == 200);
    }

    private static String nonce() {
        return String.format("%032x", ++counter);
    }

    private static BridgeRouter.Reply get(BridgeRouter router, String target) {
        return get(router, target, nonce());
    }

    private static BridgeRouter.Reply get(BridgeRouter router, String target, String nonce) {
        return router.route(request("GET", target, ""), nonce);
    }

    private static BridgeRouter.Reply post(BridgeRouter router, String path, String body) {
        return post(router, path, body, nonce());
    }

    private static BridgeRouter.Reply post(BridgeRouter router, String path, String body, String nonce) {
        return router.route(request("POST", path, body), nonce);
    }

    private static BridgeHttp.Request request(String method, String target, String body) {
        String head = method + " " + target + " HTTP/1.1\r\nHost: 127.0.0.1:8766\r\n"
                + ("POST".equals(method) ? "Content-Type: application/json\r\n" : "") + "\r\n";
        try {
            BridgeHttp.Head parsed = BridgeHttp.readHead(
                    new java.io.ByteArrayInputStream(head.getBytes(StandardCharsets.US_ASCII)));
            return new BridgeHttp.Request(parsed, body.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Téléphone sans geste de L2 à L4 (seul hello sert ici). */
    static final class NoPhone implements PhoneActions {
        @Override
        public Map<String, Object> battery() {
            return Collections.emptyMap();
        }

        @Override
        public Map<String, Object> setVolume(int streamType, int level) {
            return Collections.emptyMap();
        }

        @Override
        public Map<String, Object> torch(boolean on) {
            return Collections.emptyMap();
        }

        @Override
        public void setClipboard(String text) {
        }

        @Override
        public void setWallpaper(byte[] image, boolean lockscreen) {
        }

        @Override
        public List<PhoneRows.Contact> contacts() {
            return Collections.emptyList();
        }

        @Override
        public List<PhoneRows.Call> callLog(int limit) {
            return Collections.emptyList();
        }

        @Override
        public List<PhoneRows.Sms> smsList(int limit) {
            return Collections.emptyList();
        }

        @Override
        public List<PhoneRows.Notice> notifications() {
            return Collections.emptyList();
        }

        @Override
        public int sendSms(String number, List<String> parts) {
            return parts.size();
        }

        @Override
        public Map<String, Boolean> permissions() {
            return Collections.singletonMap("CALL_PHONE", true);
        }

        @Override
        public boolean accessibilityConnected() {
            return true;
        }

        @Override
        public boolean listenerConnected() {
            return false;
        }
    }

    private static Map<?, ?> envelope(BridgeRouter.Reply reply) {
        try {
            return (Map<?, ?>) BridgeJson.parse(reply.body);
        } catch (BridgeJson.ParseError e) {
            return Collections.emptyMap();
        }
    }

    private static Map<?, ?> result(BridgeRouter.Reply reply) {
        Object value = envelope(reply).get("result");
        return value instanceof Map ? (Map<?, ?>) value : Collections.emptyMap();
    }

    private static String code(BridgeRouter.Reply reply) {
        return String.valueOf(envelope(reply).get("code"));
    }

    private static String body(BridgeRouter.Reply reply) {
        return new String(reply.body, StandardCharsets.UTF_8);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-90s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
