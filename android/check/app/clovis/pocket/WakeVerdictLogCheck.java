package app.clovis.pocket;

import java.util.Locale;

/**
 * Banc Java pur (1.43) de {@link WakeVerdictLog} : les chaînes attendues sont écrites EN DUR (texte de la 1.42 de
 * {@code WakeService.verifyWake}) et jouées sous une langue par défaut à virgule décimale ; une mutation de
 * {@code Locale} dans la classe casse ce banc. usage : WakeVerdictLogCheck
 */
public final class WakeVerdictLogCheck {
    private static int failures;
    private static int total;

    private WakeVerdictLogCheck() {
    }

    public static void main(String[] args) {
        Locale.setDefault(Locale.FRANCE);
        verdictCases();
        diagCases();
        acceptedCases();
        emitCases();
        System.out.println(failures == 0 ? "WakeVerdictLogCheck OK (" + total + " cas)"
                : "WakeVerdictLogCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static void verdictCases() {
        expect("accepté, mode hey : suffixe « autre » gardé",
                "mot d'éveil confirmé (étage 2 hey, confiance 0.987, 55 ms, formule : accepté (nom seul))"
                        .equals(WakeVerdictLog.verdict(true, "hey", 0.987, 55, true, "formule : accepté (nom seul)")));
        expect("accepté, mode nom : pas de suffixe",
                "mot d'éveil confirmé (étage 2 nom, confiance 0.950, 61 ms)"
                        .equals(WakeVerdictLog.verdict(true, "nom", 0.95, 61, false, "peu importe")));
        expect("rejeté, mode nom : suffixe gardé",
                "mot d'éveil rejeté (étage 2 nom, confiance 0.500, 48 ms, autre mot)"
                        .equals(WakeVerdictLog.verdict(false, "nom", 0.5, 48, false, "autre mot")));
        expect("rejeté, mode hey, rien entendu",
                "mot d'éveil rejeté (étage 2 hey, confiance 0.000, 3 ms, formule : rien)"
                        .equals(WakeVerdictLog.verdict(false, "hey", 0.0, 3, true, "formule : rien")));
        expect("durée longue en entier, sans séparateur de milliers",
                "mot d'éveil rejeté (étage 2 hey, confiance 0.001, 12345 ms, x)"
                        .equals(WakeVerdictLog.verdict(false, "hey", 0.0009, 12345, true, "x")));
    }

    private static void diagCases() {
        expect("diag2 refus complet",
                "diag2 s1=0.871/0.861 forme=hey_name span=8 sép=faible règle=formule tests=a1 b1 c0 d1 e1 → refus"
                        .equals(WakeVerdictLog.diag2(0.871f, 0.861f, "hey_name", 8, "faible",
                                "règle=formule tests=a1 b1 c0 d1 e1", false)));
        expect("diag2 accepté",
                "diag2 s1=0.900/0.876 forme=name span=1 sép=moyenne X → accepté"
                        .equals(WakeVerdictLog.diag2(0.9f, 0.876f, "name", 1, "moyenne", "X", true)));
        expect("diag2 : forme et séparation vides s'écrivent « - »",
                "diag2 s1=0.871/0.861 forme=- span=0 sép=- Y → refus"
                        .equals(WakeVerdictLog.diag2(0.871f, 0.861f, "", 0, "", "Y", false)));
    }

    private static void acceptedCases() {
        expect("ligne d'acceptation",
                "mot d'éveil accepté (règle formule, score 0.871, confiance 0.912)"
                        .equals(WakeVerdictLog.accepted("formule", 0.871f, 0.912)));
        expect("ligne d'acceptation, arrondis",
                "mot d'éveil accepté (règle hey, score 1.000, confiance 0.700)"
                        .equals(WakeVerdictLog.accepted("hey", 0.9996f, 0.7)));
    }

    private static void emitCases() {
        java.util.List<String> out = new java.util.ArrayList<>();
        WakeVerdictLog.emit(out::add, true, "hey", 0.987, 55, true, "formule : accepté (nom seul)", 0.9f, 0.876f,
                "hey_name", 8, "faible", "règle=formule tests=a1 b1 c1 d1 e1", "formule");
        expect("emit accepté : 3 lignes, dans l'ordre de la 1.42", out.size() == 3
                && "mot d'éveil confirmé (étage 2 hey, confiance 0.987, 55 ms, formule : accepté (nom seul))".equals(out.get(0))
                && "diag2 s1=0.900/0.876 forme=hey_name span=8 sép=faible règle=formule tests=a1 b1 c1 d1 e1 → accepté"
                        .equals(out.get(1))
                && "mot d'éveil accepté (règle formule, score 0.900, confiance 0.987)".equals(out.get(2)));
        out.clear();
        WakeVerdictLog.emit(out::add, false, "nom", 0.5, 48, false, "autre mot", 0.871f, 0.861f, "", 0, "", "Y", "nom");
        expect("emit refusé : 2 lignes", out.size() == 2
                && "mot d'éveil rejeté (étage 2 nom, confiance 0.500, 48 ms, autre mot)".equals(out.get(0))
                && "diag2 s1=0.871/0.861 forme=- span=0 sép=- Y → refus".equals(out.get(1)));
    }
}
