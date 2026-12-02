package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Banc PC (java pur) de {@link TraceView} (1.39) : une ligne par tentative regroupée par identifiant complet,
 * « inachevee » sans FIN, lignes de mot d'éveil par jour, mode brut limité à 50 lignes. Sortie 0 = tout est bon.
 */
public final class TraceViewCheck {
    private static int failures;

    private static String l(String time, String id, String step, String code) {
        return "2026-11-23T" + time + ".000+01:00 #" + id + " +10ms " + step + " " + code;
    }

    public static void main(String[] args) {
        List<String> lines = new ArrayList<>(Arrays.asList(
                l("10:00:00", "k1-0", "DEBUT", "processus"),
                l("10:00:01", "k1-1", "DEBUT", "mot_eveil"),
                l("10:00:02", "k1-1", "CAPTURE", "silence n=1"),
                l("10:00:03", "k1-1", "ENVOI", "ok n=12"),
                l("10:00:03", "k1-1", "HTTP", "ok http=202"),
                l("10:00:09", "k1-1", "FIN", "fini"),
                l("10:05:00", "k1-2", "DEBUT", "bouton"),
                l("10:05:01", "k1-2", "TEXTE", "vosk n=4"),
                l("10:05:01", "k1-2", "FIN", "vide"),
                l("10:06:00", "k1-3", "DEBUT", "assistant"),
                l("10:06:02", "k1-3", "CAPTURE", "aucune_parole n=0"),
                l("10:07:00", "k1-4", "FIN", "widget:ignore")));
        String[] out = TraceView.summary(lines, false).split("\n");
        // 28. 3 tentatives + 1 rejetée = 4 lignes justes
        expect("28. une ligne par tentative (" + out.length + ")", out.length == 4);
        expect("28. tentative finie", out[0].equals("#k1-1 10:00:01 mot_eveil FIN fini"));
        expect("28. tentative vide", out[1].equals("#k1-2 10:05:00 bouton FIN vide"));
        // 29. sans FIN -> inachevee
        expect("29. sans FIN : inachevee", out[2].equals("#k1-3 10:06:00 assistant CAPTURE aucune_parole inachevee"));
        expect("28. rejetée d'une ligne : source et code", out[3].equals("#k1-4 10:07:00 widget FIN ignore"));

        // 31. deux processus au même n -> deux lignes
        List<String> twin = Arrays.asList(
                l("09:00:00", "aa-1", "DEBUT", "bouton"), l("09:00:01", "aa-1", "FIN", "fini"),
                l("09:30:00", "bb-1", "DEBUT", "bouton"), l("09:30:01", "bb-1", "FIN", "rejete"));
        String[] two = TraceView.summary(twin, false).split("\n");
        expect("31. deux processus au même n : deux lignes", two.length == 2 && two[0].startsWith("#aa-1 ")
                && two[1].startsWith("#bb-1 "));

        // lignes EVEIL par jour
        List<String> wake = Arrays.asList(
                l("08:00:00", "k1-0", "EVEIL", "ok e1=3 e2=2 ok=1"), l("08:30:00", "k1-0", "EVEIL", "ok e1=1 e2=1 ok=0"));
        expect("EVEIL regroupé par jour", TraceView.summary(wake, false).equals("2026-11-23 EVEIL e1=4 e2=3 ok=1"));
        expect("rien : texte fixe", TraceView.summary(new ArrayList<String>(), false).equals("aucune demande tracée"));

        // 1.66 (B7) : l'ordre de silence ferme la tentative par le code « silence » (FIN), lu comme une sortie
        List<String> order = Arrays.asList(l("12:00:00", "s-1", "DEBUT", "mot_eveil"), l("12:00:01", "s-1", "TEXTE", "parakeet n=7"),
                l("12:00:01", "s-1", "FIN", "ordre_silence"));
        expect("B7. FIN silence relu", TraceView.summary(order, false).equals("#s-1 12:00:00 mot_eveil FIN ordre_silence"));

        // 30. brut <= 50 lignes
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            many.add(l("11:00:00", "z-" + (i + 1), "FIN", "fini"));
        }
        String brut = TraceView.summary(many, true);
        long raw = Arrays.stream(brut.split("\n")).filter(s -> s.contains(" +10ms ")).count();
        expect("30. brut : 50 dernières lignes (" + raw + ")", raw == 50 && brut.contains("#z-120 +10ms")
                && !brut.contains("#z-70 +10ms"));
        expect("30. résumé : jamais de ligne brute", !TraceView.summary(many, false).contains(" +10ms "));

        System.out.println(failures == 0 ? "TraceViewCheck OK" : "TraceViewCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-100s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
