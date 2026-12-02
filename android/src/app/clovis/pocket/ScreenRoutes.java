package app.clovis.pocket;

import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Routes d'écran du pont (lot 3, L5), java pur, appelées par {@link BridgeRouter} pour une requête déjà bien signée.
 * Ordre des gardes, pour chaque route : schéma exact (400) -> service d'accessibilité relié (503 a11y_off) ->
 * écran verrouillé (423 locked ; seul l'appel reste permis, comme Termux) -> liste noire (403 blocked : lecture,
 * capture et gestes sur une app protégée, ouverture d'une app protégée) -> bornes de l'écran (400) -> geste.
 * Les touches globales (Retour, Accueil…) restent permises sur une app protégée : elles servent à en sortir et ne
 * lisent rien. Un identifiant de requête d'appel déjà accepté ne repart jamais (même registre que les SMS).
 * Lot 4 (A1) et raccourcis (R0) : après la liste noire, {@link ScreenRules#guard} refuse les gestes sur un écran de
 * permission ou d'installation, dans les Réglages pendant la fenêtre d'une page d'accès ouverte par Clovis (403
 * system_screen), et la lecture et les gestes libres volet ouvert (403 shade). La même garde est relue par le service
 * d'accessibilité dans la tâche du geste : ce premier contrôle évite seulement un aller-retour inutile.
 */
final class ScreenRoutes {
    static final String STATE = "/v1/state";
    static final String TAP = "/v1/tap";
    static final String SWIPE = "/v1/swipe";
    static final String TEXT = "/v1/text";
    static final String GLOBAL = "/v1/global";
    static final String KEY = "/v1/key";
    static final String PACKAGES = "/v1/packages";
    static final String APP = "/v1/app";
    static final String LINK = "/v1/link";
    static final String CALL = "/v1/call";
    static final String SCREENSHOT = "/v1/screenshot";

    static final String BLOCKED_TEXT = UiText.t("err_app_protected", "App protégée (banque, crypto ou authentification) : Clovis n'y touche pas.");
    static final String SHADE_TEXT = UiText.t("err_shade_open_capture", "Volet des notifications ouvert : pas de capture, fermez-le d'abord.");
    static final String CHANGED_TEXT =UiText.t("err_screen_changed", "L'écran a changé pendant la capture, réessayez.");

    private final ScreenActions screen;
    private final SmsRules.Ledger ledger;
    private final ScreenRules.AccessWindow window;

    ScreenRoutes(ScreenActions screen, SmsRules.Ledger ledger) {
        this(screen, ledger, ScreenRules.PROCESS_WINDOW);
    }

    ScreenRoutes(ScreenActions screen, SmsRules.Ledger ledger, ScreenRules.AccessWindow window) {
        this.screen = screen == null ? ScreenActions.OFF : screen;
        this.ledger = ledger;
        this.window = window == null ? ScreenRules.PROCESS_WINDOW : window;
    }

    BridgeRouter.Reply get(BridgeHttp.Head head) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.noQuery(head);
        switch (head.path) {
            case PACKAGES:
                return BridgeRouter.Reply.ok(ScreenRules.apps(screen.apps()));
            case STATE: {
                ready(true);
                guarded(STATE, screen.foregroundPackage());
                ScreenActions.State state = screen.readScreen();
                if (BridgeFormat.isBlocked(state.packageName)) {
                    return BridgeRouter.Reply.error("blocked", BLOCKED_TEXT);
                }
                guarded(STATE, state.packageName);
                return BridgeRouter.Reply.ok(state.state);
            }
            default:
                return screenshot();
        }
    }

    private BridgeRouter.Reply screenshot() throws PhoneActions.Failure {
        ready(true);
        ScreenActions.Shot shot = screen.screenshot();
        switch (ScreenRules.capture(shot.packageBefore, shot.packageAfter)) {
            case BLOCKED:
                return BridgeRouter.Reply.error("blocked", BLOCKED_TEXT);
            case SHADE:
                return BridgeRouter.Reply.error("blocked", SHADE_TEXT);
            case CHANGED:
                return BridgeRouter.Reply.error("internal", CHANGED_TEXT);
            default:
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("image", Base64.getEncoder().encodeToString(shot.png));
                out.put("packageName", ScreenDump.orEmpty(shot.packageAfter));
                return BridgeRouter.Reply.ok(out);
        }
    }

    BridgeRouter.Reply post(String path, Map<String, Object> body, String nonce)
            throws BridgeRouter.BadField, PhoneActions.Failure {
        switch (path) {
            case TAP: return tap(body);
            case SWIPE: return swipe(body);
            case TEXT: return text(body);
            case GLOBAL: return global(body);
            case KEY: return key(body);
            case APP: return app(body);
            case LINK: return link(body);
            default: return call(body, nonce);
        }
    }

    private BridgeRouter.Reply tap(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "x", "y");
        long x = BridgeRouter.integer(body, "x");
        long y = BridgeRouter.integer(body, "y");
        ready(true);
        foreground(TAP);
        point(x, y, "x");
        screen.tap((int) x, (int) y);
        return done();
    }

    private BridgeRouter.Reply swipe(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "startX", "startY", "endX", "endY", "duration");
        long startX = BridgeRouter.integer(body, "startX");
        long startY = BridgeRouter.integer(body, "startY");
        long endX = BridgeRouter.integer(body, "endX");
        long endY = BridgeRouter.integer(body, "endY");
        long duration = BridgeRouter.integer(body, "duration");
        if (!ScreenRules.swipeDuration(duration)) {
            throw new BridgeRouter.BadField("duration");
        }
        ready(true);
        foreground(SWIPE);
        point(startX, startY, "startX");
        point(endX, endY, "endX");
        screen.swipe((int) startX, (int) startY, (int) endX, (int) endY, (int) duration);
        return done();
    }

    private BridgeRouter.Reply text(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "text", "clear");
        String text = BridgeRouter.string(body, "text");
        boolean clear = BridgeRouter.bool(body, "clear");
        if (!ScreenRules.textAllowed(text)) {
            throw new BridgeRouter.BadField("text");
        }
        ready(true);
        foreground(TEXT);
        screen.typeText(text, clear);
        return done();
    }

    private BridgeRouter.Reply global(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "action");
        long action = BridgeRouter.integer(body, "action");
        if (!ScreenRules.globalAction(action)) {
            throw new BridgeRouter.BadField("action");
        }
        ready(true);
        guarded(GLOBAL, screen.foregroundPackage());
        screen.globalAction((int) action);
        return done();
    }

    private BridgeRouter.Reply key(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "key");
        String key = BridgeRouter.string(body, "key");
        if (!ScreenRules.key(key)) {
            throw new BridgeRouter.BadField("key");
        }
        ready(true);
        foreground(KEY);
        screen.key(key);
        return done();
    }

    private BridgeRouter.Reply app(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "package");
        String name = BridgeRouter.string(body, "package");
        if (!ScreenRules.packageName(name)) {
            throw new BridgeRouter.BadField("package");
        }
        ready(true);
        if (BridgeFormat.isBlocked(name)) {
            return BridgeRouter.Reply.error("blocked", BLOCKED_TEXT);
        }
        screen.openApp(name);
        return done();
    }

    private BridgeRouter.Reply link(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "link");
        String link = BridgeRouter.string(body, "link");
        if (!ScreenRules.link(link)) {
            throw new BridgeRouter.BadField("link");
        }
        ready(true);
        screen.openLink(link);
        return done();
    }

    /** Appel : numéro au motif du contrat (ni « * » ni « # »), permis verrouillé, une seule fois par requête. */
    private BridgeRouter.Reply call(Map<String, Object> body, String nonce)
            throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "number");
        String number = SmsRules.cleanNumber(BridgeRouter.string(body, "number"));
        if (number == null) {
            throw new BridgeRouter.BadField("number");
        }
        ready(false);
        if (!ledger.claim(nonce)) {
            return BridgeRouter.Reply.error("signature", UiText.t("err_call_replay", "Requête d'appel déjà reçue : rien n'est relancé."));
        }
        screen.call(number);
        return done();
    }

    // ------------------------------------------------------------------ gardes

    /** Service relié, puis (si `lockMatters`) écran non verrouillé. */
    private void ready(boolean lockMatters) throws PhoneActions.Failure {
        if (!screen.connected()) {
            throw new PhoneActions.Failure("a11y_off", null);
        }
        if (lockMatters && screen.locked()) {
            throw new PhoneActions.Failure("locked", null);
        }
    }

    /** Paquet au premier plan lu une fois : liste noire, puis gardes des écrans système pour `route`. */
    private void foreground(String route) throws PhoneActions.Failure {
        String pkg = screen.foregroundPackage();
        if (BridgeFormat.isBlocked(pkg)) {
            throw new PhoneActions.Failure("blocked", BLOCKED_TEXT);
        }
        guarded(route, pkg);
    }

    private void guarded(String route, String pkg) throws PhoneActions.Failure {
        String code = ScreenRules.guard(route, pkg, window.active());
        if (code != null) {
            throw new PhoneActions.Failure(code, ScreenRules.guardText(code));
        }
    }

    private void point(long x, long y, String field) throws BridgeRouter.BadField, PhoneActions.Failure {
        int[] size = screen.screenSize();
        if (size == null || size.length != 2 || !ScreenRules.inScreen(x, y, size[0], size[1])) {
            throw new BridgeRouter.BadField(field + " hors de l'écran");
        }
    }

    private static BridgeRouter.Reply done() {
        return BridgeRouter.Reply.ok(Collections.unmodifiableMap(new LinkedHashMap<String, Object>()));
    }
}
