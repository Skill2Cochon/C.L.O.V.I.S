package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Règles pures des routes d'écran (lot 3, L5), testées par ScreenRulesCheck : bornes des gestes, touches, liens,
 * noms de paquet, composition du texte saisi, liste des apps au format du Portal, verdict de capture, erreurs de
 * takeScreenshot, lecture du réglage des services d'accessibilité activés. Aucune dépendance Android.
 */
final class ScreenRules {
    static final int TAP_MS = 60;
    static final int SWIPE_MIN_MS = 100;
    static final int SWIPE_MAX_MS = 2000;
    /** Attente du rappel de fin de geste, en plus de la durée du trait (spec §4 : 2 s). */
    static final int GESTURE_WAIT_MS = 2000;
    static final int TEXT_MAX_CHARS = 4000;
    static final int LINK_MAX_CHARS = 2048;
    static final int PACKAGE_MAX_CHARS = 255;
    /** Délai d'une opération sur les nœuds (fil d'accessibilité). */
    static final int NODE_WAIT_MS = 5000;
    /** Délai d'une capture (encodage PNG compris), nouvel essai inclus. */
    static final int SCREENSHOT_WAIT_MS = 12_000;
    static final int SCREENSHOT_RETRY_MS = 1000;
    static final List<String> KEYS = Collections.unmodifiableList(Arrays.asList("enter", "delete", "tab"));
    static final List<String> LINK_SCHEMES = Collections.unmodifiableList(
            Arrays.asList("https", "http", "geo", "mailto", "market"));
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");

    /** Constantes recopiées d'AccessibilityService (valeurs stables, vérifiées dans android.jar 35). */
    static final int SHOT_INTERNAL = 1;
    static final int SHOT_NO_ACCESS = 2;
    static final int SHOT_INTERVAL_SHORT = 3;
    static final int SHOT_INVALID_DISPLAY = 4;
    static final int SHOT_INVALID_WINDOW = 5;
    static final int SHOT_SECURE_WINDOW = 6;

    /** Volet des notifications et écrans système d'Android. */
    static final String SYSTEM_UI = "com.android.systemui";
    /** Paquet du sélecteur d'apps d'Android (resolveActivity quand plusieurs apps conviennent). */
    static final String RESOLVER_PACKAGE = "android";
    static final String NOT_STARTED_TEXT = UiText.t("err_phone_busy", "Le téléphone était occupé : rien n'a été fait, vous pouvez réessayer.");
    static final String MAYBE_DONE_TEXT =
            UiText.t("err_phone_late", "Le téléphone a répondu trop tard : le geste est peut-être fait, ne le relancez pas sans regarder l'écran.");

    /** Écrans de permission et d'installation d'Android (contrat screen_rules.permission_screens). */
    static final List<String> PERMISSION_PACKAGES = Collections.unmodifiableList(Arrays.asList(
            "com.android.packageinstaller", "com.android.permissioncontroller",
            "com.google.android.packageinstaller", "com.google.android.permissioncontroller",
            "com.lbe.security.miui", "com.miui.packageinstaller"));     // Xiaomi : permissions, installateur
    static final String SETTINGS_PACKAGE = "com.android.settings";
    /** Réglages fermés aux gestes pendant 3 minutes après une ouverture de page d'accès. */
    static final long SETTINGS_WINDOW_MS = 180_000L;
    static final String SYSTEM_SCREEN = "system_screen";
    static final String SHADE = "shade";
    static final String SYSTEM_SCREEN_TEXT =
            UiText.t("err_permission_screen", "Écran d'autorisation d'Android : Jarvis n'y touche pas, c'est à vous de choisir.");
    static final String SHADE_GUARD_TEXT = UiText.t("err_shade_open", "Volet ouvert, fermez-le d'abord.");
    /** Fenêtre active sans paquet lisible (racine absente, en transition) : geste refusé, code du contrat 500. */
    static final String UNREADABLE = "internal";
    static final String UNREADABLE_TEXT = UiText.t("err_screen_unreadable", "Écran illisible pour l'instant : rien n'a été fait, réessayez.");
    /** Racine de la fenêtre absente (1.29) : 1 lecture + 2 nouveaux essais espacés de 150 ms. */
    static final int ROOT_TRIES = 3;
    static final long ROOT_RETRY_MS = 150;
    /** Code du contrat pour une lecture d'écran impossible (503, PAS un manque d'accès : aucun need). */
    static final String SCREEN_UNREADABLE = "unreadable";
    static final String SCREEN_UNREADABLE_TEXT =
            UiText.t("err_screen_protected_or_unreadable", "Écran protégé ou momentanément illisible : ce n'est pas un manque d'accès. Rien n'a été fait.");
    /** Paquet de l'app (classe « jarvis » du journal). */
    static final String JARVIS_PACKAGE = "app.jarvis.pocket";
    private static final String GMS_PACKAGE = "com.google.android.gms";
    /** Routes refusées sur un écran de permission (et dans la fenêtre des Réglages). */
    static final List<String> GESTURE_GUARDED_ROUTES = Collections.unmodifiableList(Arrays.asList(
            "/v1/tap", "/v1/swipe", "/v1/text", "/v1/key", "/v1/global"));
    /** Routes refusées volet ouvert (/v1/global reste permis). */
    static final List<String> SHADE_GUARDED_ROUTES = Collections.unmodifiableList(Arrays.asList(
            "/v1/tap", "/v1/swipe", "/v1/text", "/v1/key", "/v1/state"));
    /** Fenêtre du processus : marquée par le pont (/v1/access/open) et par l'ouverture réelle d'une page. */
    static final AccessWindow PROCESS_WINDOW = new AccessWindow(() -> System.nanoTime() / 1_000_000L);

    /** Verdict de capture : image rendue, paquet de la liste noire, volet ouvert, ou écran changé pendant la capture. */
    enum Capture { OK, BLOCKED, SHADE, CHANGED }

    /** Une app lançable (queryIntentActivities MAIN / LAUNCHER). */
    static final class App {
        final String packageName;
        final String label;
        final boolean system;
        final long versionCode;
        final String versionName;

        App(String packageName, String label, boolean system, long versionCode, String versionName) {
            this.packageName = ScreenDump.orEmpty(packageName);
            this.label = ScreenDump.orEmpty(label);
            this.system = system;
            this.versionCode = versionCode;
            this.versionName = ScreenDump.orEmpty(versionName);
        }
    }

    private ScreenRules() {
    }

    // ------------------------------------------------------------------ gestes

    /** Point dans l'écran : 0 <= x < largeur, 0 <= y < hauteur ; écran de taille inconnue -> faux. */
    static boolean inScreen(long x, long y, int width, int height) {
        return width > 0 && height > 0 && x >= 0 && y >= 0 && x < width && y < height;
    }

    static boolean swipeDuration(long ms) {
        return ms >= SWIPE_MIN_MS && ms <= SWIPE_MAX_MS;
    }

    /** 1 Retour, 2 Accueil, 3 Récents, 4 Notifications (= GLOBAL_ACTION_*). */
    static boolean globalAction(long action) {
        return action >= 1 && action <= 4;
    }

    static boolean key(String key) {
        return key != null && KEYS.contains(key);
    }

    // ------------------------------------------------------------------ texte

    static boolean textAllowed(String text) {
        return text != null && text.codePointCount(0, text.length()) <= TEXT_MAX_CHARS;
    }

    /** Texte à poser par ACTION_SET_TEXT : `text` seul si `clear`, sinon texte existant (vide si c'est l'indice) + `text`. */
    static String compose(String existing, boolean showingHint, String text, boolean clear) {
        if (clear) {
            return ScreenDump.orEmpty(text);
        }
        String before = showingHint ? "" : ScreenDump.orEmpty(existing);
        return before + ScreenDump.orEmpty(text);
    }

    /** Texte après la touche Effacer : dernier caractère retiré (emoji = 1) ; champ vide ou indice -> "". */
    static String deleteLast(String existing, boolean showingHint) {
        String value = showingHint ? "" : ScreenDump.orEmpty(existing);
        if (value.isEmpty()) {
            return "";
        }
        return value.substring(0, value.offsetByCodePoints(value.length(), -1));
    }

    // ------------------------------------------------------------------ apps et liens

    static boolean packageName(String name) {
        return name != null && name.length() <= PACKAGE_MAX_CHARS && PACKAGE.matcher(name).matches();
    }

    /** Lien permis : schéma de la liste (https, http, geo, mailto, market), aucun espace ni caractère de contrôle. */
    static boolean link(String link) {
        if (link == null || link.isEmpty() || link.length() > LINK_MAX_CHARS) {
            return false;
        }
        for (int i = 0; i < link.length(); i++) {
            char c = link.charAt(i);
            if (c <= ' ' || c == 0x7f || Character.isWhitespace(c) || Character.isISOControl(c)) {
                return false;
            }
        }
        int colon = link.indexOf(':');
        if (colon <= 0) {
            return false;
        }
        String scheme = link.substring(0, colon).toLowerCase(Locale.ROOT);
        if (!LINK_SCHEMES.contains(scheme)) {
            return false;
        }
        String rest = link.substring(colon + 1);
        if ("http".equals(scheme) || "https".equals(scheme)) {
            return rest.startsWith("//") && rest.length() > 2 && rest.charAt(2) != '/';
        }
        return !rest.isEmpty();
    }

    /** Liste au format du Portal : [{isSystemApp, label, packageName, versionCode, versionName}], tri par libellé. */
    static List<Object> apps(List<App> rows) {
        Map<String, App> unique = new LinkedHashMap<>();
        for (App row : rows) {
            if (!row.packageName.isEmpty() && !unique.containsKey(row.packageName)) {
                unique.put(row.packageName, row);
            }
        }
        List<App> sorted = new ArrayList<>(unique.values());
        sorted.sort(Comparator.comparing((App a) -> a.label, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(a -> a.packageName));
        List<Object> out = new ArrayList<>();
        for (App row : sorted) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("isSystemApp", row.system);
            item.put("label", row.label);
            item.put("packageName", row.packageName);
            item.put("versionCode", row.versionCode);
            item.put("versionName", row.versionName);
            out.add(Collections.unmodifiableMap(item));
        }
        return Collections.unmodifiableList(out);
    }

    // ------------------------------------------------------------------ capture

    /**
     * Paquet de la fenêtre active lu juste avant ET juste après l'image : la liste noire vaut pour les deux, puis le
     * volet des notifications (paquet systemui) est refusé, car l'image montrerait des notifications de toute app.
     */
    static Capture capture(String before, String after) {
        if (BridgeFormat.isBlocked(before) || BridgeFormat.isBlocked(after)) {
            return Capture.BLOCKED;
        }
        if (SYSTEM_UI.equals(before) || SYSTEM_UI.equals(after)) {
            return Capture.SHADE;
        }
        return ScreenDump.orEmpty(before).equals(ScreenDump.orEmpty(after)) ? Capture.OK : Capture.CHANGED;
    }

    // ------------------------------------------------------------------ liens

    /**
     * Vrai si un lien ouvrirait une app de la liste noire : app résolue protégée (App Link vérifié), ou sélecteur
     * d'Android (`android`) qui proposerait une app protégée parmi les candidates.
     */
    static boolean linkBlocked(String resolvedPackage, List<String> candidates) {
        if (BridgeFormat.isBlocked(resolvedPackage)) {
            return true;
        }
        if (!RESOLVER_PACKAGE.equals(resolvedPackage) || candidates == null) {
            return false;
        }
        for (String candidate : candidates) {
            if (BridgeFormat.isBlocked(candidate)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ tâches du fil d'accessibilité

    /**
     * Sort d'une tâche postée sur le fil d'accessibilité : elle n'agit que si le pont l'attend encore. Le pont qui
     * renonce (délai dépassé) appelle {@link #abandon()} ; la tâche appelle {@link #start()} avant d'agir. Un seul
     * des deux gagne, donc un geste, un appel ou un lancement n'arrive jamais après la réponse 504.
     */
    static final class Ticket {
        private static final int WAITING = 0;
        private static final int STARTED = 1;
        private static final int ABANDONED = 2;
        private final AtomicInteger state = new AtomicInteger(WAITING);

        /** Faux si le pont a déjà renoncé : la tâche ne fait rien. */
        boolean start() {
            return state.compareAndSet(WAITING, STARTED);
        }

        /** Vrai si la tâche n'avait pas commencé : elle ne s'exécutera jamais. */
        boolean abandon() {
            return state.compareAndSet(WAITING, ABANDONED);
        }
    }

    /** Texte du 504 : rien n'a été fait si la tâche n'a jamais commencé, sinon peut-être fait (comme le SMS). */
    static String timeoutText(boolean neverStarted) {
        return neverStarted ? NOT_STARTED_TEXT : MAYBE_DONE_TEXT;
    }

    /** Code du contrat pour une erreur de takeScreenshot (l'intervalle trop court est réessayé une fois avant). */
    static String screenshotCode(int error) {
        switch (error) {
            case SHOT_SECURE_WINDOW: return "secure";
            case SHOT_NO_ACCESS: return "a11y_off";
            case SHOT_INTERVAL_SHORT: return "rate";
            default: return "internal";
        }
    }

    // ------------------------------------------------------------------ gardes des écrans système (lot 4 A1, R0)

    /**
     * Garde d'écran du pont : code d'erreur du contrat (« system_screen » ou « shade ») si `route` est refusée avec
     * `pkg` au premier plan, sinon null. Appelée deux fois : par {@link ScreenRoutes} avant le geste, puis par le
     * service d'accessibilité DANS la même tâche que le geste (le paquet est relu juste avant d'agir).
     * Écrans de permission et d'installation : appui, glissement, saisie, touche et touche globale refusés, toujours.
     * Réglages (`com.android.settings`) : mêmes refus pendant la fenêtre qui suit une ouverture de page d'accès.
     * Volet (`com.android.systemui`) : lecture et gestes libres refusés, touches globales permises (pour en sortir).
     */
    static String guard(String route, String pkg, boolean settingsWindowActive) {
        if (route == null) {
            return null;
        }
        if (GESTURE_GUARDED_ROUTES.contains(route) && (pkg == null || pkg.isEmpty())) {
            return UNREADABLE;     // fenêtre illisible (dialogue qui s'ouvre) : on refuse plutôt que d'appuyer
        }
        if (GESTURE_GUARDED_ROUTES.contains(route)
                && (permissionScreen(pkg) || (settingsWindowActive && SETTINGS_PACKAGE.equals(pkg)))) {
            return SYSTEM_SCREEN;
        }
        if (SHADE_GUARDED_ROUTES.contains(route) && shadeBlocked(pkg)) {
            return SHADE;
        }
        return null;
    }

    /** Écran où Android demande une autorisation ou installe une app : Jarvis n'y agit jamais. */
    static boolean permissionScreen(String pkg) {
        return pkg != null && PERMISSION_PACKAGES.contains(pkg);
    }

    /**
     * Classe d'un paquet pour le journal (1.29), jamais le nom : vide, autre (liste noire comprise), reglages,
     * installeur, permission, gms, systemui, jarvis. La première règle qui s'applique gagne.
     */
    static String packageClass(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return "vide";
        }
        if (BridgeFormat.isBlocked(pkg)) {
            return "autre";
        }
        if (SETTINGS_PACKAGE.equals(pkg)) {
            return "reglages";
        }
        if (pkg.contains("packageinstaller")) {
            return "installeur";
        }
        if (PERMISSION_PACKAGES.contains(pkg)) {
            return "permission";
        }
        if (GMS_PACKAGE.equals(pkg) || pkg.startsWith(GMS_PACKAGE + ".")) {
            return "gms";
        }
        if (SYSTEM_UI.equals(pkg)) {
            return "systemui";
        }
        if (JARVIS_PACKAGE.equals(pkg)) {
            return "jarvis";
        }
        return "autre";
    }

    /** Volet des notifications et des réglages rapides ouvert (fenêtre active de SystemUI). */
    static boolean shadeBlocked(String pkg) {
        return SYSTEM_UI.equals(pkg);
    }

    /** Phrase française du refus d'une garde (jamais de contenu de l'écran). */
    static String guardText(String code) {
        if (UNREADABLE.equals(code)) {
            return UNREADABLE_TEXT;
        }
        return SHADE.equals(code) ? SHADE_GUARD_TEXT : SYSTEM_SCREEN_TEXT;
    }

    /**
     * Heure de la dernière ouverture d'une page d'accès par Jarvis (horloge monotone, en ms). Une instance par
     * processus ({@link #PROCESS_WINDOW}) : le pont la marque, le service d'accessibilité la lit. Une horloge revenue
     * en arrière garde la fenêtre ouverte (prudence : on refuse plutôt que d'appuyer).
     */
    static final class AccessWindow {
        private static final long NEVER = Long.MIN_VALUE;
        private final java.util.function.LongSupplier clockMs;
        private final java.util.concurrent.atomic.AtomicLong openedAt =
                new java.util.concurrent.atomic.AtomicLong(NEVER);

        AccessWindow(java.util.function.LongSupplier clockMs) {
            this.clockMs = clockMs;
        }

        void opened() {
            openedAt.set(clockMs.getAsLong());
        }

        boolean active() {
            long at = openedAt.get();
            if (at == NEVER) {
                return false;
            }
            return clockMs.getAsLong() - at < SETTINGS_WINDOW_MS;
        }
    }

    // ------------------------------------------------------------------ réglage Android

    /**
     * Vrai si `setting` (Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, liste séparée par « : ») contient le service,
     * sous sa forme complète (`paquet/paquet.Classe`) ou courte (`paquet/.Classe`), sans tenir compte de la casse.
     */
    static boolean serviceEnabled(String setting, String packageName, String className) {
        if (setting == null || packageName == null || className == null) {
            return false;
        }
        String full = (packageName + "/" + className).toLowerCase(Locale.ROOT);
        String shortName = className.startsWith(packageName + ".")
                ? (packageName + "/" + className.substring(packageName.length())).toLowerCase(Locale.ROOT) : full;
        for (String entry : setting.split(":")) {
            String value = entry.trim().toLowerCase(Locale.ROOT);
            if (value.equals(full) || value.equals(shortName)) {
                return true;
            }
        }
        return false;
    }
}
