package app.clovis.pocket;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Banc PC (java pur) de {@link ScreenRules} : bornes des gestes, touches, saisie (composition, effacement, emoji),
 * noms de paquet, liens (schémas de la liste seulement), liste des apps au format du Portal, verdict de capture
 * (liste noire avant et après l'image), erreurs de takeScreenshot, lecture du réglage des services d'accessibilité.
 * Sortie 0 = tout est bon.
 */
public final class ScreenRulesCheck {
    private static int failures;

    public static void main(String[] args) {
        expect("dans l'écran : coins inclus, bord droit et bas exclus", ScreenRules.inScreen(0, 0, 1280, 2856)
                && ScreenRules.inScreen(1279, 2855, 1280, 2856) && !ScreenRules.inScreen(1280, 10, 1280, 2856)
                && !ScreenRules.inScreen(10, 2856, 1280, 2856) && !ScreenRules.inScreen(-1, 10, 1280, 2856)
                && !ScreenRules.inScreen(10, -1, 1280, 2856));
        expect("taille d'écran inconnue -> aucun geste", !ScreenRules.inScreen(0, 0, 0, 0)
                && !ScreenRules.inScreen(0, 0, -5, 10));
        expect("très grands nombres refusés", !ScreenRules.inScreen(Long.MAX_VALUE, 1, 1280, 2856)
                && !ScreenRules.inScreen(1L << 33, 1, 1280, 2856));
        expect("durée du glissement : 100 à 2000 ms", ScreenRules.swipeDuration(100) && ScreenRules.swipeDuration(2000)
                && ScreenRules.swipeDuration(300) && !ScreenRules.swipeDuration(99) && !ScreenRules.swipeDuration(2001)
                && !ScreenRules.swipeDuration(-300));
        expect("appui : trait de 60 ms", ScreenRules.TAP_MS == 60);
        expect("touches globales : 1 à 4 seulement", ScreenRules.globalAction(1) && ScreenRules.globalAction(4)
                && !ScreenRules.globalAction(0) && !ScreenRules.globalAction(5) && !ScreenRules.globalAction(9));
        expect("touches : enter, delete, tab (casse exacte)", ScreenRules.key("enter") && ScreenRules.key("delete")
                && ScreenRules.key("tab") && !ScreenRules.key("Enter") && !ScreenRules.key("back")
                && !ScreenRules.key(null) && !ScreenRules.key(""));

        String max = "x".repeat(3999) + "😀";
        expect("saisie : 4 000 caractères (emoji = 1)", ScreenRules.textAllowed(max)
                && !ScreenRules.textAllowed(max + "y") && ScreenRules.textAllowed("") && !ScreenRules.textAllowed(null));
        expect("saisie clear : seul le texte neuf", "neuf".equals(ScreenRules.compose("ancien", false, "neuf", true)));
        expect("saisie sans clear : ancien + neuf", "ancien neuf".equals(
                ScreenRules.compose("ancien ", false, "neuf", false)));
        expect("saisie sans clear sur un indice : l'indice n'est pas recopié",
                "neuf".equals(ScreenRules.compose("Écrire un message", true, "neuf", false)));
        expect("saisie : null -> vide", "".equals(ScreenRules.compose(null, false, null, false)));
        expect("Effacer : dernier caractère retiré", "abc".equals(ScreenRules.deleteLast("abcd", false)));
        expect("Effacer : un emoji entier", "ab".equals(ScreenRules.deleteLast("ab😀", false)));
        expect("Effacer : champ vide ou indice -> vide", "".equals(ScreenRules.deleteLast("", false))
                && "".equals(ScreenRules.deleteLast("Rechercher", true)) && "".equals(ScreenRules.deleteLast(null, false)));

        expect("paquets valides", ScreenRules.packageName("com.whatsapp") && ScreenRules.packageName("app.essai")
                && ScreenRules.packageName("org.exemple.app_2"));
        String[] badPackages = {null, "", "whatsapp", ".com.x", "com..x", "com.x.", "com.1x", "com.x/y", "com.x y",
            "com.x;rm", "a." + "b".repeat(300)};
        boolean refused = true;
        for (String name : badPackages) {
            refused &= !ScreenRules.packageName(name);
        }
        expect("paquets invalides refusés (" + badPackages.length + ")", refused);

        String[] goodLinks = {"https://exemple.invalid/page?x=1", "http://exemple.invalid", "HTTPS://exemple.invalid",
            "geo:50.85,4.35", "mailto:personne@exemple.invalid", "market://details?id=app.essai"};
        boolean accepted = true;
        for (String link : goodLinks) {
            accepted &= ScreenRules.link(link);
        }
        expect("liens permis : https, http, geo, mailto, market", accepted);
        String[] badLinks = {null, "", "javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/x",
            "content://x/y", "tel:0470000000", "sms:0470000000", "https:", "https://", "https:///x",
            "https://exemple.invalid/a b", "https://exemple.invalid/\n", "exemple.invalid", ":x", "data:text/html,x",
            "https://" + "a".repeat(ScreenRules.LINK_MAX_CHARS)};
        refused = true;
        for (String link : badLinks) {
            refused &= !ScreenRules.link(link);
        }
        expect("liens refusés (" + badLinks.length + " : autres schémas, espaces, vides, trop longs)", refused);

        List<Object> apps = ScreenRules.apps(Arrays.asList(
                new ScreenRules.App("org.exemple.zeta", "zeta", false, 3, "3.0"),
                new ScreenRules.App("app.essai", "Essai", true, 7, null),
                new ScreenRules.App("app.essai", "Essai double", false, 8, "8"),
                new ScreenRules.App("", "sans paquet", false, 1, "1")));
        expect("apps : une par paquet, sans paquet écartée, tri par libellé", apps.size() == 2
                && "Essai".equals(((Map<?, ?>) apps.get(0)).get("label"))
                && "zeta".equals(((Map<?, ?>) apps.get(1)).get("label")));
        Map<?, ?> app = (Map<?, ?>) apps.get(0);
        expect("apps : clés et types du Portal", app.keySet().equals(new HashSet<>(Arrays.asList("isSystemApp", "label",
                "packageName", "versionCode", "versionName"))) && Boolean.TRUE.equals(app.get("isSystemApp"))
                && Long.valueOf(7).equals(app.get("versionCode")) && "".equals(app.get("versionName")));

        expect("capture : même app, hors liste noire -> image", ScreenRules.capture("app.essai", "app.essai")
                == ScreenRules.Capture.OK);
        expect("capture : app protégée avant ou après -> refus", ScreenRules.capture("com.ing.banking", "app.essai")
                == ScreenRules.Capture.BLOCKED && ScreenRules.capture("app.essai", "org.exemple.mywallet")
                == ScreenRules.Capture.BLOCKED);
        expect("capture : écran changé pendant la capture -> refus", ScreenRules.capture("app.essai", "org.exemple")
                == ScreenRules.Capture.CHANGED && ScreenRules.capture(null, "") == ScreenRules.Capture.OK);
        expect("erreurs de capture : fenêtre sécurisée -> secure, accès -> a11y_off, autres -> internal",
                "secure".equals(ScreenRules.screenshotCode(ScreenRules.SHOT_SECURE_WINDOW))
                        && "a11y_off".equals(ScreenRules.screenshotCode(ScreenRules.SHOT_NO_ACCESS))
                        && "rate".equals(ScreenRules.screenshotCode(ScreenRules.SHOT_INTERVAL_SHORT))
                        && "internal".equals(ScreenRules.screenshotCode(ScreenRules.SHOT_INTERNAL))
                        && "internal".equals(ScreenRules.screenshotCode(ScreenRules.SHOT_INVALID_DISPLAY))
                        && "internal".equals(ScreenRules.screenshotCode(99)));
        expect("codes de capture tous au contrat", BridgeFormat.STATUS_OF_CODE.containsKey("secure")
                && BridgeFormat.STATUS_OF_CODE.containsKey("rate") && BridgeFormat.STATUS_OF_CODE.containsKey("a11y_off"));

        ScreenRules.Ticket late = new ScreenRules.Ticket();
        expect("tâche abandonnée avant de commencer : ne s'exécute jamais", late.abandon() && !late.start());
        ScreenRules.Ticket begun = new ScreenRules.Ticket();
        expect("tâche commencée : l'abandon ne la retient plus", begun.start() && !begun.abandon() && !begun.start());
        expect("délai sans exécution : rien n'est fait, on peut réessayer",
                ScreenRules.timeoutText(true).contains("rien n'a été fait"));
        expect("délai après le début : peut-être fait, ne pas relancer",
                ScreenRules.timeoutText(false).contains("peut-être") && ScreenRules.timeoutText(false).contains("relance"));
        expect("capture refusée volet des notifications ouvert", ScreenRules.capture(
                "com.android.systemui", "com.android.systemui") == ScreenRules.Capture.SHADE
                && ScreenRules.capture("org.exemple.notes", "com.android.systemui") == ScreenRules.Capture.SHADE);
        expect("capture : liste noire avant le volet", ScreenRules.capture(
                "com.android.systemui", BridgeFormat.BLOCKED_PACKAGES.get(0)) == ScreenRules.Capture.BLOCKED);
        String bank = BridgeFormat.BLOCKED_PACKAGES.get(0);
        expect("lien : app protégée résolue -> refus", ScreenRules.linkBlocked(bank, Arrays.asList(bank)));
        expect("lien : sélecteur avec une app protégée -> refus", ScreenRules.linkBlocked("android",
                Arrays.asList("org.exemple.navigateur", bank)));
        expect("lien : navigateur seul -> permis", !ScreenRules.linkBlocked("org.exemple.navigateur",
                Arrays.asList("org.exemple.navigateur", bank)) && !ScreenRules.linkBlocked(null, null)
                && !ScreenRules.linkBlocked("android", Arrays.asList("org.exemple.navigateur")));

        String pkg = "app.clovis.pocket";
        String cls = "app.clovis.pocket.ClovisAccessibilityService";
        expect("réglage : forme courte", ScreenRules.serviceEnabled(
                "org.exemple/.Autre:app.clovis.pocket/.ClovisAccessibilityService", pkg, cls));
        expect("réglage : forme complète, casse ignorée", ScreenRules.serviceEnabled(
                "APP.CLOVIS.POCKET/app.clovis.pocket.ClovisAccessibilityService", pkg, cls));
        expect("réglage : absent, vide, null, autre service, préfixe seul", !ScreenRules.serviceEnabled(
                "org.exemple/.Autre", pkg, cls) && !ScreenRules.serviceEnabled("", pkg, cls)
                && !ScreenRules.serviceEnabled(null, pkg, cls)
                && !ScreenRules.serviceEnabled("app.clovis.pocket/.ClovisAccessibilityServiceBis", pkg, cls)
                && !ScreenRules.serviceEnabled("app.clovis.pocket/.Clovis", pkg, cls));

        guards();
        packageClasses();

        System.out.println(failures == 0 ? "ScreenRulesCheck OK" : "ScreenRulesCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /**
     * Lot 4 (A1) et raccourcis (R0) : écrans de permission et d'installation (5 gestes refusés, toujours), Réglages
     * pendant 3 minutes après une ouverture de page d'accès, volet des notifications (lecture et 4 gestes refusés ;
     * Retour, Accueil… permis). Les routes non citées par le contrat restent libres.
     */
    private static void guards() {
        List<String> five = Arrays.asList("/v1/tap", "/v1/swipe", "/v1/text", "/v1/key", "/v1/global");
        List<String> permissionScreens = Arrays.asList("com.android.packageinstaller", "com.android.permissioncontroller",
                "com.google.android.packageinstaller", "com.google.android.permissioncontroller",
                "com.lbe.security.miui", "com.miui.packageinstaller");
        expect("écrans de permission : les 6 paquets du contrat (dont Xiaomi)", new HashSet<>(
                ScreenRules.PERMISSION_PACKAGES).equals(new HashSet<>(permissionScreens))
                && ScreenRules.PERMISSION_PACKAGES.size() == 6);
        for (String pkg : permissionScreens) {
            for (String route : five) {
                expect("écran de permission " + pkg + " : " + route + " -> system_screen (hors fenêtre aussi)",
                        "system_screen".equals(ScreenRules.guard(route, pkg, false))
                                && "system_screen".equals(ScreenRules.guard(route, pkg, true)));
            }
            expect("écran de permission " + pkg + " : lecture /v1/state permise (aucun geste)",
                    ScreenRules.guard("/v1/state", pkg, false) == null);
        }
        expect("paquet voisin ou préfixe : pas un écran de permission", !ScreenRules.permissionScreen(
                "com.android.permissioncontroller.extra") && !ScreenRules.permissionScreen("com.android.package")
                && !ScreenRules.permissionScreen("") && !ScreenRules.permissionScreen(null)
                && !ScreenRules.permissionScreen("COM.ANDROID.PERMISSIONCONTROLLER"));
        for (String route : five) {
            expect("Réglages dans la fenêtre de garde : " + route + " -> system_screen",
                    "system_screen".equals(ScreenRules.guard(route, "com.android.settings", true)));
            expect("Réglages hors fenêtre : " + route + " permis",
                    ScreenRules.guard(route, "com.android.settings", false) == null);
            expect("autre app dans la fenêtre : " + route + " permis", ScreenRules.guard(route, "org.exemple.notes",
                    true) == null);
        }
        expect("fenêtre des Réglages : 180 000 ms", ScreenRules.SETTINGS_WINDOW_MS == 180_000L);
        long[] clock = {1_000_000L};
        ScreenRules.AccessWindow window = new ScreenRules.AccessWindow(() -> clock[0]);
        expect("fenêtre : fermée tant qu'aucune page n'a été ouverte", !window.active());
        window.opened();
        expect("fenêtre : ouverte juste après l'ouverture d'une page", window.active());
        clock[0] += 179_999L;
        expect("fenêtre : encore ouverte à 179 999 ms", window.active());
        clock[0] += 1L;
        expect("fenêtre : fermée à 180 000 ms", !window.active());
        window.opened();
        clock[0] -= 5_000L;
        expect("fenêtre : horloge revenue en arrière -> tenue pour ouverte (prudence)", window.active());

        List<String> shadeRoutes = Arrays.asList("/v1/tap", "/v1/swipe", "/v1/text", "/v1/key", "/v1/state");
        for (String route : shadeRoutes) {
            expect("volet ouvert : " + route + " -> shade", "shade".equals(ScreenRules.guard(route,
                    "com.android.systemui", false)));
        }
        expect("volet ouvert : /v1/global permis (Retour, Accueil pour en sortir)",
                ScreenRules.guard("/v1/global", "com.android.systemui", false) == null);
        expect("shadeBlocked : systemui seul", ScreenRules.shadeBlocked("com.android.systemui")
                && !ScreenRules.shadeBlocked("com.android.systemui2") && !ScreenRules.shadeBlocked("app.essai")
                && !ScreenRules.shadeBlocked(null));
        for (String route : Arrays.asList("/v1/tap", "/v1/swipe", "/v1/text", "/v1/key", "/v1/global", "/v1/state")) {
            expect("app ordinaire : " + route + " permis", ScreenRules.guard(route, "org.exemple.notes", false) == null);
        }
        for (String route : Arrays.asList("/v1/app", "/v1/link", "/v1/call", "/v1/packages", "/v1/screenshot")) {
            expect("route hors contrat des gardes : " + route + " non concernée", ScreenRules.guard(route,
                    "com.android.permissioncontroller", true) == null && ScreenRules.guard(route,
                    "com.android.systemui", true) == null);
        }
        for (String route : five) {
            for (String unknown : new String[] {"", null}) {
                expect("fenêtre illisible (paquet " + (unknown == null ? "null" : "vide") + ") : " + route
                        + " -> internal (rien n'est fait)", "internal".equals(ScreenRules.guard(route, unknown, false))
                        && "internal".equals(ScreenRules.guard(route, unknown, true)));
            }
        }
        expect("fenêtre illisible : /v1/state laissé à readState (qui refuse déjà une racine absente)",
                ScreenRules.guard("/v1/state", "", false) == null && ScreenRules.guard("/v1/state", null, false) == null);
        expect("fenêtre illisible : routes hors gardes non concernées", ScreenRules.guard("/v1/app", "", false) == null
                && ScreenRules.guard("/v1/packages", null, false) == null);
        expect("texte du refus illisible : réessayer, rien n'est fait", ScreenRules.guardText("internal")
                .contains("réessayez") && ScreenRules.guardText("internal").contains("rien n'a été fait"));
        expect("textes des refus : volet = phrase du contrat", "Volet ouvert, fermez-le d'abord.".equals(
                ScreenRules.guardText("shade")) && ScreenRules.guardText("system_screen").contains("autorisation"));
    }

    /** 1.29 : classe d'un paquet pour le journal (jamais le nom). */
    private static void packageClasses() {
        String[][] table = {
            {null, "vide"}, {"", "vide"},
            {"com.android.settings", "reglages"},
            {"com.google.android.permissioncontroller", "permission"},
            {"com.android.permissioncontroller", "permission"},
            {"com.lbe.security.miui", "permission"},
            {"com.google.android.packageinstaller", "installeur"},
            {"com.android.packageinstaller", "installeur"},
            {"com.miui.packageinstaller", "installeur"},
            {"com.google.android.gms", "gms"},
            {"com.google.android.gms.location", "gms"},
            {"com.google.android.gmsx", "autre"},
            {"com.android.systemui", "systemui"},
            {"app.clovis.pocket", "clovis"},
            {"com.ing.banking", "autre"},
            {"com.whatsapp", "autre"},
        };
        for (String[] row : table) {
            expect("packageClass(" + row[0] + ") = " + row[1], row[1].equals(ScreenRules.packageClass(row[0])));
        }
        expect("1.29 : UNREADABLE des gestes reste internal", "internal".equals(ScreenRules.UNREADABLE));
        expect("1.29 : SCREEN_UNREADABLE = unreadable, 3 essais espacés de 150 ms",
                "unreadable".equals(ScreenRules.SCREEN_UNREADABLE) && ScreenRules.ROOT_TRIES == 3
                        && ScreenRules.ROOT_RETRY_MS == 150);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-90s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
