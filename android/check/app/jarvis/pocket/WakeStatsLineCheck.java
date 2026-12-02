package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Banc Java pur (1.43) de {@link WakeStatsLine} : aller-retour exact, clés inconnues refusées, tout mot hors liste
 * refusé (écriture ET relecture), motif général, aucune heure. usage : WakeStatsLineCheck
 */
public final class WakeStatsLineCheck {
    private static final String DAY = "2026-11-24";
    private static int failures;
    private static int total;

    private WakeStatsLineCheck() {
    }

    public static void main(String[] args) {
        patternCases();
        planSampleCases();
        roundTripCases();
        refusedOnReadCases();
        closedListCases();
        refusedOnWriteCases();
        fileCases();
        System.out.println(failures == 0 ? "WakeStatsLineCheck OK (" + total + " cas)"
                : "WakeStatsLineCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static boolean refused(String line) {
        try {
            WakeStatsLine.parse(line);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static boolean sameAfterParse(String line) {
        try {
            WakeStatsLine.Parsed p = WakeStatsLine.parse(line);
            return WakeStatsLine.format(p.day, p.row).equals(line);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static void patternCases() {
        expect("motif du plan, au caractère près",
                WakeStatsLine.LINE.pattern().equals("^\\d{4}-\\d{2}-\\d{2} [VNRSAPFDT]( [a-z0-9_]+(=[a-z0-9_]+)?)*$"));
        expect("limites : 31 jours, 64 Kio, 9 chiffres", WakeStatsLine.MAX_DAYS == 31
                && WakeStatsLine.MAX_BYTES == 65536 && WakeStatsLine.MAX_COUNT == 999_999_999L);
    }

    /** Les lignes d'exemple du § 4a (avec la clé iso_regle_autre ajoutée en 1.43 pour fermer la somme). */
    private static void planSampleCases() {
        String[] lines = {
            "2026-11-24 V v=43 mode=continuous forme=hey_name span=8 sep=faible seuil=861 base=891 relax=30 raise_max=0"
                    + " sens=0 src=vr dev=builtin pos=bas fx_agc_dispo=0 fx_ns_dispo=0 fx_aec_dispo=0 fx_actifs=0 muet_os=0",
            "2026-11-24 N e1=138 rej=136 ok=2 sansverdict=0 exc=0 bloque=40 garde=0 muet=0",
            "2026-11-24 R rien=12 nom_absent=90 place=3 conf=20 calme=8 tot=3 regle_autre=0 m1_hey=40 m1_leurre=30"
                    + " m1_inconnu=20",
            "2026-11-24 S rej_puis_ok=1 rej_iso=6 rej_rafale=30 rej_iso_calme=1 rej_iso_moyen=3 rej_iso_fort=2 iso_conf=2"
                    + " iso_place=0 iso_calme=1 iso_tot=0 iso_nom_absent=3 iso_rien=0 rej_geste=1",
            "2026-11-24 A ok_stop=0 ok_fort=0 ok_vide=0",
            "2026-11-24 P presque=14 presque_reprise=2 presque_puis_e1=1 presque_geste=0",
            "2026-11-24 F continuous calme n=7000 lt75=10 75=40 76=0 94=0 ge95=0",
            "2026-11-24 D s1 m0=90 m10=30 m20=10 m30=5 ge40=3",
            "2026-11-24 D c2 0=60 1=0 2=0 3=0 4=0 5=0 6=0 7=0 8=0 ge85=2",
            "2026-11-24 D fin lt10=0 lt20=0 lt40=0 ge40=0",
            "2026-11-24 T verif lt50=0 lt100=0 lt200=0 lt400=0 ge400=0",
        };
        for (String line : lines) {
            expect("exemple du plan relu et réécrit à l'identique : " + line.substring(11, 16), sameAfterParse(line));
        }
    }

    private static void roundTripCases() {
        WakeStats s = new WakeStats(DAY);
        s.setValue("v", "43");
        s.setValue("mode", "continuous");
        s.setValue("src", "vr");
        s.addOk();
        s.addRejected(WakeReject.NOM_ABSENT, WakeReject.FirstWord.LEURRE);
        s.addWindowMax("continuous", 100, 0.833);
        s.addWindowMax("conditional", 2500, 0.9);
        s.addS1Gap(12);
        s.addNameConfidence(0.9);
        s.addEndGap(15);
        s.addVerifyMs(70);
        s.count('S', "rej_iso");
        s.count('A', "ok_stop");
        s.count('P', "presque");
        String text = WakeStatsLine.render(Arrays.asList(s.snapshot()));
        List<WakeStats.Snapshot> back = WakeStatsLine.parseAll(text);
        expect("aller-retour : un jour relu", back.size() == 1 && back.get(0).day().equals(DAY));
        expect("aller-retour exact (texte identique)", WakeStatsLine.render(back).equals(text));
        expect("aller-retour : valeurs identiques", back.get(0).get("N", "e1") == 2
                && back.get(0).get("F continuous calme", "83") == 1 && back.get(0).text("V", "src").equals("vr"));
        int lines = text.split("\n").length;
        expect("jour complet : V N R S A P + F (2 modes x 3) + 3 D + T = 16 lignes", lines == 16);
    }

    private static void refusedOnReadCases() {
        String ok = "2026-11-24 N e1=1";
        expect("référence valide", !refused(ok));
        expect("clé inconnue refusée", refused("2026-11-24 N e1=1 foo=2"));
        expect("clé d'une autre ligne refusée", refused("2026-11-24 N ok_stop=1"));
        expect("clés dans le désordre refusées", refused("2026-11-24 N ok=1 e1=1"));
        expect("clé répétée refusée", refused("2026-11-24 N e1=1 e1=2"));
        expect("négatif refusé", refused("2026-11-24 N e1=-1"));
        expect("10 chiffres refusés", refused("2026-11-24 N e1=1000000000"));
        expect("zéro non significatif refusé", refused("2026-11-24 N e1=01"));
        expect("décimale refusée", refused("2026-11-24 N e1=1.5"));
        expect("valeur vide refusée", refused("2026-11-24 N e1="));
        expect("majuscule refusée", refused("2026-11-24 N E1=1"));
        expect("heure refusée", refused("2026-11-24 12:00 N e1=1"));
        expect("heure collée à la date refusée", refused("2026-11-24T12:00:00 N e1=1"));
        expect("date à mois 13 refusée", refused("2026-13-24 N e1=1"));
        expect("date à jour 32 refusée", refused("2026-11-32 N e1=1"));
        expect("type inconnu refusé", refused("2026-11-24 X e1=1"));
        expect("deux espaces refusés", refused("2026-11-24 N  e1=1"));
        expect("espace final refusé", refused("2026-11-24 N e1=1 "));
        expect("ligne vide refusée", refused(""));
        expect("null refusé", refused(null));
        expect("mot de tête sur N refusé", refused("2026-11-24 N hey e1=1"));
        expect("mot de tête après une valeur refusé", refused("2026-11-24 F continuous e1=1 calme"));
        expect("F sans niveau refusé", refused("2026-11-24 F continuous n=1"));
        expect("F mode inconnu refusé", refused("2026-11-24 F salon calme n=1"));
        expect("F niveau inconnu refusé", refused("2026-11-24 F continuous bruyant n=1"));
        expect("D id inconnu refusé", refused("2026-11-24 D s9 m0=1"));
        expect("D s1 avec clé de c2 refusée", refused("2026-11-24 D s1 0=1"));
        expect("T sans verif refusé", refused("2026-11-24 T lt50=1"));
        expect("F n sans mots refusé", refused("2026-11-24 F n=1"));
        expect("accent refusé", refused("2026-11-24 N e1=é"));
        expect("texte libre refusé", refused("2026-11-24 R rien=1 bonjour jarvis"));
    }

    private static void closedListCases() {
        String[][] lists = {
            {"mode", "continuous", "conditional", "on_demand", "autre"},
            {"forme", "name", "hey_name", "aucune", "autre"},
            {"sep", "bonne", "moyenne", "faible", "inconnue"},
            {"src", "vr", "mic", "unp", "autre"},
            {"dev", "builtin", "wired", "usb", "bt", "autre", "inconnu"},
            {"pos", "bas", "haut", "milieu", "peripherique", "inconnu"},
        };
        for (String[] list : lists) {
            for (int i = 1; i < list.length; i++) {
                expect(list[0] + "=" + list[i] + " accepté", !refused("2026-11-24 V " + list[0] + "=" + list[i]));
            }
            for (String bad : new String[] {"bonjour", "VR", "5", "", "vr2", "jarvis", "pixel_10", "-"}) {
                expect(list[0] + "=" + bad + " refusé à la relecture", refused("2026-11-24 V " + list[0] + "=" + bad));
            }
        }
        expect("v=43 entier accepté", !refused("2026-11-24 V v=43"));
        expect("v=abc refusé", refused("2026-11-24 V v=abc"));
        expect("span=8 accepté, span=huit refusé", !refused("2026-11-24 V span=8") && refused("2026-11-24 V span=huit"));
    }

    private static void refusedOnWriteCases() {
        List<String> none = new ArrayList<>();
        expect("Row : clé inconnue refusée", throwsOn(() -> new WakeStatsLine.Row('N', none, one("foo", "1"))));
        expect("Row : src=bonjour refusé", throwsOn(() -> new WakeStatsLine.Row('V', none, one("src", "bonjour"))));
        expect("Row : valeur à 10 chiffres refusée", throwsOn(() -> new WakeStatsLine.Row('N', none, one("e1",
                "1234567890"))));
        expect("Row : type inconnu refusé", throwsOn(() -> new WakeStatsLine.Row('Z', none, one("e1", "1"))));
        expect("Row : valeur null refusée", throwsOn(() -> new WakeStatsLine.Row('N', none, one("e1", null))));
        WakeStatsLine.Row good = new WakeStatsLine.Row('N', none, one("e1", "1"));
        expect("format : date avec heure refusée", throwsOn(() -> WakeStatsLine.format("2026-11-24 12:00", good)));
        expect("format : date null refusée", throwsOn(() -> WakeStatsLine.format(null, good)));
        expect("format : ligne valide", WakeStatsLine.format(DAY, good).equals("2026-11-24 N e1=1"));
    }

    private static void fileCases() {
        String text = "2026-11-24 N e1=1\n2026-11-24 N e1=2\nbonjour jarvis\n2026-11-24 N e1=1 foo=1\n2026-11-24 R rien=3\n"
                + "2026-11-23 A ok_stop=4\n\n";
        List<WakeStats.Snapshot> days = WakeStatsLine.parseAll(text);
        expect("relecture : lignes refusées ignorées, doublon ignoré, 2 jours triés", days.size() == 2
                && days.get(0).day().equals("2026-11-23") && days.get(1).day().equals("2026-11-24"));
        expect("relecture : premier N gardé (e1=1), R gardé", days.get(1).get("N", "e1") == 1
                && days.get(1).get("R", "rien") == 3);
        expect("relecture : null et vide donnent zéro jour", WakeStatsLine.parseAll(null).isEmpty()
                && WakeStatsLine.parseAll("").isEmpty());
        StringBuilder huge = new StringBuilder();
        while (huge.length() < 3 * WakeStatsLine.MAX_BYTES) {
            huge.append("2026-11-24 A ok_stop=1\n");
        }
        expect("relecture bornée : un fichier énorme ne plante pas", WakeStatsLine.parseAll(huge.toString()).size() == 1);
        // un jour écrit puis relu ne contient jamais d'heure
        String rendered = WakeStatsLine.render(WakeStatsLine.parseAll(text));
        expect("texte écrit sans heure", !rendered.contains(":"));
    }

    private static java.util.Map<String, String> one(String key, String value) {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put(key, value);
        return m;
    }

    private static boolean throwsOn(Runnable r) {
        try {
            r.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }
}
