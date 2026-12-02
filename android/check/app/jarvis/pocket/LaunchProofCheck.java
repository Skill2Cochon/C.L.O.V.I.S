package app.jarvis.pocket;

/** Banc PC (java pur) de {@link LaunchProof} (1.61, D1) : preuves d'une alarme posée et d'une fenêtre ouverte. */
public final class LaunchProofCheck {
    private static int failures;
    private static int cases;

    /** 2026-11-29T07:00:00Z. */
    private static final long SEVEN_UTC = 1_795_935_600_000L;

    public static void main(String[] args) {
        // alarme : heure et minute locales égales
        expect("alarme 07:00 UTC, décalage 0, demandée 7 h 0 : oui", "oui".equals(LaunchProof.alarm(SEVEN_UTC, 0, 7, 0)));
        expect("alarme égale mais une autre minute : inconnu", "inconnu".equals(LaunchProof.alarm(SEVEN_UTC + 60_000L, 0, 7, 0)));
        expect("alarme égale mais une autre heure : inconnu", "inconnu".equals(LaunchProof.alarm(SEVEN_UTC + 3_600_000L, 0, 7, 0)));
        expect("alarme absente (0) : inconnu", "inconnu".equals(LaunchProof.alarm(0L, 0, 7, 0)));
        expect("alarme absente (-1) : inconnu", "inconnu".equals(LaunchProof.alarm(-1L, 0, 7, 0)));
        expect("secondes ignorées : 07:00:45 vaut 7 h 0", "oui".equals(LaunchProof.alarm(SEVEN_UTC + 45_000L, 0, 7, 0)));
        // décalages
        expect("décalage +60 : 07:00 UTC = 8 h 0 local", "oui".equals(LaunchProof.alarm(SEVEN_UTC, 60, 8, 0))
                && "inconnu".equals(LaunchProof.alarm(SEVEN_UTC, 60, 7, 0)));
        expect("décalage +120 : 07:00 UTC = 9 h 0 local", "oui".equals(LaunchProof.alarm(SEVEN_UTC, 120, 9, 0)));
        expect("décalage -300 : 07:00 UTC = 2 h 0 local", "oui".equals(LaunchProof.alarm(SEVEN_UTC, -300, 2, 0)));
        expect("décalage demi-heure +330 : 12 h 30 local", "oui".equals(LaunchProof.alarm(SEVEN_UTC, 330, 12, 30)));
        // minuit : 23:30 UTC avec +60 -> 0 h 30 le lendemain ; 00:30 UTC avec -60 -> 23 h 30 la veille
        long utc2330 = SEVEN_UTC + (16L * 60 + 30) * 60_000L;
        expect("passage de minuit vers l'avant : 23:30 UTC, +60 = 0 h 30", "oui".equals(LaunchProof.alarm(utc2330, 60, 0, 30)));
        long utc0030 = SEVEN_UTC - (6L * 60 + 30) * 60_000L;
        expect("passage de minuit vers l'arrière : 00:30 UTC, -60 = 23 h 30", "oui".equals(LaunchProof.alarm(utc0030, -60, 23, 30)));
        expect("minuit pile : 00:00 local", "oui".equals(LaunchProof.alarm(SEVEN_UTC - 7L * 3_600_000L, 0, 0, 0)));
        // fenêtre
        String maps = "com.google.android.apps.maps";
        expect("fenêtre : bon paquet après le lancement : oui", "oui".equals(LaunchProof.window(maps, 5_000L, maps, 4_000L)));
        expect("fenêtre : même instant que le lancement : oui", "oui".equals(LaunchProof.window(maps, 4_000L, maps, 4_000L)));
        expect("fenêtre : bon paquet vu AVANT le lancement : inconnu", "inconnu".equals(LaunchProof.window(maps, 3_999L, maps, 4_000L)));
        expect("fenêtre : jamais vue (0) : inconnu", "inconnu".equals(LaunchProof.window(maps, 0L, maps, 4_000L)));
        expect("fenêtre : autre paquet : inconnu", "inconnu".equals(LaunchProof.window("com.autre.app", 5_000L, maps, 4_000L)));
        expect("fenêtre : paquet vu vide : inconnu", "inconnu".equals(LaunchProof.window("", 5_000L, maps, 4_000L)));
        expect("fenêtre : paquet vu nul : inconnu", "inconnu".equals(LaunchProof.window(null, 5_000L, maps, 4_000L)));
        expect("fenêtre : paquet visé vide ou nul : inconnu", "inconnu".equals(LaunchProof.window("", 5_000L, "", 4_000L))
                && "inconnu".equals(LaunchProof.window(maps, 5_000L, null, 4_000L)));
        // minuteur
        expect("minuteur : toujours inconnu", "inconnu".equals(LaunchProof.timer()));
        expect("délais : relecture 250 ms, attente 2 s", LaunchProof.POLL_MS == 250L && LaunchProof.MAX_WAIT_MS == 2_000L);
        System.out.println(failures == 0 ? "LaunchProofCheck OK (" + cases + " cas)"
                : "LaunchProofCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
