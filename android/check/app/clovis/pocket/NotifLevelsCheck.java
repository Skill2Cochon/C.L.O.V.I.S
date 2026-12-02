package app.clovis.pocket;

import app.clovis.pocket.NotifLevels.Level;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Banc PC de {@link NotifLevels} (1.48, L1) : niveaux, défauts, bornes, paquets invalides. Textes inventés. */
public final class NotifLevelsCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        defaults();
        parsing();
        bounds();
        legacy();
        validity();
        System.out.println(failures == 0 ? "NotifLevelsCheck OK (" + cases + " cas)"
                : "NotifLevelsCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }

    private static void defaults() {
        NotifLevels d = NotifLevels.defaults();
        expect("9 paquets par défaut", d.size() == 9 && NotifLevels.DEFAULT_PACKAGES.size() == 9);
        expect("WhatsApp inform", d.levelOf("com.whatsapp") == Level.INFORM);
        expect("Gmail inform", d.levelOf("com.google.android.gm") == Level.INFORM);
        expect("1.69 : Outlook et Teams ignorés, jamais envoyés", d.levelOf("com.microsoft.office.outlook") == Level.IGNORE
                && !d.sends("com.microsoft.office.outlook") && !d.sends("com.microsoft.teams"));
        expect("1.69 : Outlook absent des défauts", !NotifLevels.DEFAULT_PACKAGES.contains("com.microsoft.office.outlook"));
        expect("composeur inform, appels permis", d.levelOf(NotifLevels.DIALER) == Level.INFORM && d.callsEnabled());
        expect("tout le reste : ignore", d.levelOf("com.example.game") == Level.IGNORE && !d.sends("com.example.game"));
        expect("paquet nul : ignore", d.levelOf(null) == Level.IGNORE);
    }

    private static Map<String, String> map(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    private static void parsing() {
        NotifLevels n = NotifLevels.parse(map("com.whatsapp", "important", "com.example.mail", "silent",
                "com.example.noisy", "ignore"));
        expect("important lu", n.levelOf("com.whatsapp") == Level.IMPORTANT);
        expect("silent lu, envoyé au serveur", n.levelOf("com.example.mail") == Level.SILENT && n.sends("com.example.mail"));
        expect("ignore : jamais envoyé", !n.sends("com.example.noisy"));
        expect("apps = paquets non ignorés", n.apps().equals(new java.util.HashSet<>(Arrays.asList("com.whatsapp",
                "com.example.mail"))));
        expect("sans composeur, pas d'événement d'appel", !n.callsEnabled());
        NotifLevels bad = NotifLevels.parse(map("pas un paquet", "inform", "com.x", "inconnu", "..", "inform"));
        expect("entrées invalides écartées : liste de secours", bad.equals(NotifLevels.defaults()));
        expect("liste vide : liste de secours", NotifLevels.parse(map()).equals(NotifLevels.defaults())
                && NotifLevels.parse(null).equals(NotifLevels.defaults()));
        expect("tout ignorer : liste de secours (contrat)", NotifLevels.parse(map("com.whatsapp", "ignore"))
                .equals(NotifLevels.defaults()));
    }

    private static void validity() {
        expect("paquet valide", NotifLevels.validPackage("com.whatsapp") && NotifLevels.validPackage("a.b_c.D1"));
        expect("paquets invalides", !NotifLevels.validPackage(null) && !NotifLevels.validPackage("")
                && !NotifLevels.validPackage("com") && !NotifLevels.validPackage("pas un paquet")
                && !NotifLevels.validPackage("1com.x") && !NotifLevels.validPackage("com.a\"b"));
    }

    private static void bounds() {
        Map<String, String> big = new LinkedHashMap<>();
        for (int i = 0; i < 600; i++) {
            big.put("com.example.app" + i, "inform");
        }
        expect("500 applis au plus", NotifLevels.parse(big).size() == NotifLevels.MAX_APPS);
        StringBuilder longName = new StringBuilder("com.");
        for (int i = 0; i < 210; i++) {
            longName.append('a');
        }
        expect("nom de plus de 200 caractères refusé", NotifLevels.parse(map(longName.toString(), "inform",
                "com.ok.app", "inform")).levelOf(longName.toString()) == Level.IGNORE);
        expect("clés de niveau exactes (casse)", Level.of("Inform") == null && Level.of("inform") == Level.INFORM);
    }

    private static void legacy() {
        NotifLevels l = NotifLevels.fromApps(Arrays.asList("com.whatsapp", "org.telegram.messenger"));
        expect("ancienne liste : inform", l.levelOf("org.telegram.messenger") == Level.INFORM && l.size() == 2);
        expect("ancienne liste vide : secours", NotifLevels.fromApps(Arrays.<String>asList()).equals(NotifLevels.defaults()));
    }
}
