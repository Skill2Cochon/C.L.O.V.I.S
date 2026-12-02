package app.jarvis.pocket;

import java.util.Map;

/**
 * Banc Java pur (1.43) de {@link WakeChain} : classes fermées depuis des entiers, valeurs connues, inconnues, nulles.
 * usage : WakeChainCheck
 */
public final class WakeChainCheck {
    private static int failures;
    private static int total;

    private WakeChainCheck() {
    }

    public static void main(String[] args) {
        sourceCases();
        deviceCases();
        positionCases();
        stringCases();
        chainCases();
        System.out.println(failures == 0 ? "WakeChainCheck OK (" + total + " cas)"
                : "WakeChainCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static void sourceCases() {
        expect("source 6 -> vr", "vr".equals(WakeChain.source(6)));
        expect("source 1 -> mic", "mic".equals(WakeChain.source(1)));
        expect("source 9 -> unp", "unp".equals(WakeChain.source(9)));
        expect("source 0 -> autre", "autre".equals(WakeChain.source(0)));
        expect("source -1 -> autre", "autre".equals(WakeChain.source(-1)));
        expect("source 7 (communication) -> autre", "autre".equals(WakeChain.source(7)));
        expect("source MAX -> autre", "autre".equals(WakeChain.source(Integer.MAX_VALUE)));
    }

    private static void deviceCases() {
        expect("type 15 -> builtin", "builtin".equals(WakeChain.device(15)));
        expect("type 3 -> wired", "wired".equals(WakeChain.device(3)));
        expect("type 4 -> wired", "wired".equals(WakeChain.device(4)));
        expect("type 11 -> usb", "usb".equals(WakeChain.device(11)));
        expect("type 22 -> usb", "usb".equals(WakeChain.device(22)));
        expect("type 7 -> bt", "bt".equals(WakeChain.device(7)));
        expect("type 8 -> bt", "bt".equals(WakeChain.device(8)));
        expect("type 26 -> bt", "bt".equals(WakeChain.device(26)));
        expect("type 0 -> inconnu", "inconnu".equals(WakeChain.device(0)));
        expect("type 2 (haut-parleur) -> autre", "autre".equals(WakeChain.device(2)));
        expect("type négatif -> autre", "autre".equals(WakeChain.device(-5)));
    }

    private static void positionCases() {
        expect("périphérique -> peripherique", "peripherique".equals(WakeChain.position(3, 0)));
        expect("corps, y -21 -> bas", "bas".equals(WakeChain.position(1, -21)));
        expect("corps, y -20 -> milieu", "milieu".equals(WakeChain.position(1, -20)));
        expect("corps, y 20 -> milieu", "milieu".equals(WakeChain.position(1, 20)));
        expect("corps mobile, y 21 -> haut", "haut".equals(WakeChain.position(2, 21)));
        expect("corps sans position lue -> inconnu", "inconnu".equals(WakeChain.position(1, WakeChain.NO_POSITION)));
        expect("emplacement inconnu -> inconnu", "inconnu".equals(WakeChain.position(0, 50)));
        expect("emplacement hors liste -> inconnu", "inconnu".equals(WakeChain.position(99, 50)));
    }

    private static void stringCases() {
        expect("mode « continuous »", "continuous".equals(WakeChain.mode("continuous")));
        expect("mode « CONDITIONAL » (nom d'enum) -> conditional", "conditional".equals(WakeChain.mode("CONDITIONAL")));
        expect("mode « ON_DEMAND » -> on_demand", "on_demand".equals(WakeChain.mode("ON_DEMAND")));
        expect("mode inconnu jamais recopié", "autre".equals(WakeChain.mode("salon de Alex")));
        expect("mode null -> autre", "autre".equals(WakeChain.mode(null)));
        expect("forme hey_name", "hey_name".equals(WakeChain.form("hey_name")));
        expect("forme name", "name".equals(WakeChain.form("name")));
        expect("forme vide -> aucune", "aucune".equals(WakeChain.form("")));
        expect("forme null -> aucune", "aucune".equals(WakeChain.form(null)));
        expect("forme libre -> autre", "autre".equals(WakeChain.form("bonjour")));
        expect("séparation faible", "faible".equals(WakeChain.separation("faible")));
        expect("séparation libre -> inconnue", "inconnue".equals(WakeChain.separation("bonjour")));
        expect("séparation null -> inconnue", "inconnue".equals(WakeChain.separation(null)));
    }

    private static void chainCases() {
        WakeChain.Chain c = WakeChain.of(6, 15, 1, -50, true, false, true, 2, false);
        Map<String, String> v = c.toValues();
        expect("chaîne : vr builtin bas 1 0 1 2 0", v.toString().equals("{src=vr, dev=builtin, pos=bas, fx_agc_dispo=1, "
                + "fx_ns_dispo=0, fx_aec_dispo=1, fx_actifs=2, muet_os=0}"));
        WakeChain.Chain odd = WakeChain.of(-3, 999, -1, 0, false, false, false, 500, true);
        expect("chaîne inconnue : autre autre inconnu, effets bornés à 99, muet 1",
                odd.toValues().toString().equals("{src=autre, dev=autre, pos=inconnu, fx_agc_dispo=0, fx_ns_dispo=0, "
                        + "fx_aec_dispo=0, fx_actifs=99, muet_os=1}"));
        expect("effets négatifs bornés à 0", WakeChain.of(6, 15, 1, 0, false, false, false, -4, false)
                .toValues().get("fx_actifs").equals("0"));
        // chaque valeur de la chaîne est acceptée par le fichier de mesure (V)
        WakeStats stats = new WakeStats("2026-11-24");
        stats.setValues(c.toValues());
        stats.setValues(odd.toValues());
        expect("chaîne acceptée par la ligne V", stats.snapshot().text("V", "src").equals("autre"));
    }
}
