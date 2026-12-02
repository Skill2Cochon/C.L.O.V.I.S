package app.jarvis.pocket;

import java.util.Arrays;
import java.util.List;

/**
 * Banc Java pur (1.43) de {@link WakeReject} : la raison de refus en code fermé, construite par
 * {@link PhraseRule#evaluate} sur de vraies listes de mots, dans le MÊME ordre que la raison du journal, et jamais
 * l'indice d'un leurre. usage : WakeRejectCheck
 */
public final class WakeRejectCheck {
    private static final int RATE = WakeDecision.SAMPLE_RATE;
    private static final int SPEECH = 3000;
    private static int failures;
    private static int total;

    private WakeRejectCheck() {
    }

    public static void main(String[] args) {
        realWordCases();
        orderMatchesJournalReason();
        allCombinations();
        firstWordCases();
        noLureIndexCases();
        singleEvaluationCases();
        System.out.println(failures == 0 ? "WakeRejectCheck OK (" + total + " cas)"
                : "WakeRejectCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static WakeDecision.Word w(String text, double conf, double start, double end) {
        return new WakeDecision.Word(text, conf, start, end);
    }

    private static short[] audio(double from, double to, int noise, int speech) {
        short[] out = new short[RATE * 2];
        for (int i = 0; i < out.length; i++) {
            double t = (double) i / RATE;
            boolean voiced = t >= from && t < to;
            int value = (i % 2 == 0 ? noise : -noise) + (voiced ? (int) (speech * Math.sin(i * 0.3)) : 0);
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, value));
        }
        return out;
    }

    private static PhraseRule.Report eval(List<WakeDecision.Word> words, short[] audio) {
        return PhraseRule.evaluate(words, audio, WakeName.DEFAULT);
    }

    private static void realWordCases() {
        short[] a = audio(0.80, 1.70, 20, SPEECH);
        List<WakeDecision.Word> none = Arrays.asList();
        expect("rien entendu -> RIEN", WakeReject.of(eval(none, a)) == WakeReject.RIEN);
        expect("nom absent (« elle ») -> NOM_ABSENT",
                WakeReject.of(eval(Arrays.asList(w("elle", 1.0, 0.8, 1.1)), a)) == WakeReject.NOM_ABSENT);
        expect("mal placé (2 mots avant le nom) -> PLACE", WakeReject.of(eval(Arrays.asList(w("toi", 1.0, 0.80, 1.00),
                w("et", 0.3, 1.00, 1.10), w("jarvis", 1.0, 1.10, 1.70)), a)) == WakeReject.PLACE);
        expect("confiance 0,849 -> CONF",
                WakeReject.of(eval(Arrays.asList(w("jarvis", 0.849, 0.80, 1.70)), a)) == WakeReject.CONF);
        expect("confiance 0,85 (seuil inclus) -> accepté, donc null",
                WakeReject.of(eval(Arrays.asList(w("jarvis", 0.85, 0.80, 1.70)), a)) == null);
        expect("bruit avant le nom -> CALME", WakeReject.of(eval(Arrays.asList(w("jarvis", 0.95, 0.80, 1.70)),
                audio(0.30, 1.70, 20, SPEECH))) == WakeReject.CALME);
        expect("début à 0,24 s -> CALME (le calme se juge avant le début : audio trop court)",
                WakeReject.of(eval(Arrays.asList(w("jarvis", 0.95, 0.24, 1.20)), audio(0.24, 1.20, 20, SPEECH)))
                        == WakeReject.CALME);
        expect("nom net après un calme -> null (pas un refus)",
                WakeReject.of(eval(Arrays.asList(w("jarvis", 0.95, 0.80, 1.70)), a)) == null);
        expect("rapport null -> REGLE_AUTRE", WakeReject.of(null) == WakeReject.REGLE_AUTRE);
        expect("other() -> REGLE_AUTRE", WakeReject.other() == WakeReject.REGLE_AUTRE);
    }

    /** La raison du journal commence par un préfixe par cause ; WakeReject doit désigner la même cause. */
    private static void orderMatchesJournalReason() {
        short[] a = audio(0.80, 1.70, 20, SPEECH);
        short[] noisy = audio(0.30, 1.70, 20, SPEECH);
        Object[][] scenarios = {
            {Arrays.asList(), a, "formule : rien", WakeReject.RIEN},
            {Arrays.asList(w("elle", 1.0, 0.8, 1.1)), a, "formule : pas de nom", WakeReject.NOM_ABSENT},
            {Arrays.asList(w("toi", 1.0, 0.8, 1.0), w("et", 0.3, 1.0, 1.1), w("jarvis", 1.0, 1.1, 1.7)), a,
                "formule : 2 mots avant le nom", WakeReject.PLACE},
            {Arrays.asList(w("hey", 0.3, 0.8, 1.4), w("jarvis", 1.0, 1.5, 1.7)), a, "formule : mot d'appel long",
                WakeReject.PLACE},
            {Arrays.asList(w("hey", 0.3, 0.8, 1.0), w("jarvis", 1.0, 1.4, 1.7)), a, "formule : écart",
                WakeReject.PLACE},
            {Arrays.asList(w("jarvis", 0.5, 0.8, 1.7)), a, "formule : confiance nom", WakeReject.CONF},
            {Arrays.asList(w("jarvis", 0.95, 0.8, 1.7)), noisy, "formule : bruit avant l'appel", WakeReject.CALME},
            {Arrays.asList(w("jarvis", 0.5, 0.8, 1.7)), noisy, "formule : confiance nom", WakeReject.CONF},
        };
        for (Object[] s : scenarios) {
            @SuppressWarnings("unchecked")
            List<WakeDecision.Word> words = (List<WakeDecision.Word>) s[0];
            PhraseRule.Report report = eval(words, (short[]) s[1]);
            expect("même cause que le journal : " + s[2], report.reason.startsWith((String) s[2])
                    && WakeReject.of(report) == s[3]);
        }
    }

    /** Les 32 combinaisons de drapeaux (a b c d e) : la première condition qui échoue, dans l'ordre. */
    private static void allCombinations() {
        for (int bits = 0; bits < 32; bits++) {
            boolean heard = (bits & 1) != 0;
            boolean placed = (bits & 2) != 0;
            boolean confident = (bits & 4) != 0;
            boolean quiet = (bits & 8) != 0;
            boolean late = (bits & 16) != 0;
            for (int named = 0; named < 2; named++) {
                PhraseRule.Report r = new PhraseRule.Report(heard, placed, confident, quiet, late,
                        named == 1 ? 0 : -1, 0.9, 0.5, 0.5, null, "x");
                WakeReject expected;
                if (!heard) {
                    expected = WakeReject.RIEN;
                } else if (named == 0) {
                    expected = WakeReject.NOM_ABSENT;
                } else if (!placed) {
                    expected = WakeReject.PLACE;
                } else if (!confident) {
                    expected = WakeReject.CONF;
                } else if (!quiet) {
                    expected = WakeReject.CALME;
                } else if (!late) {
                    expected = WakeReject.TOT;
                } else {
                    expected = null;
                }
                expect("combinaison " + bits + " nom=" + named + " -> " + expected, WakeReject.of(r) == expected);
            }
        }
    }

    private static void firstWordCases() {
        expect("« hey » -> HEY", WakeReject.firstWord("hey") == WakeReject.FirstWord.HEY);
        expect("« leurre n° 23 » -> LEURRE", WakeReject.firstWord("leurre n° 23") == WakeReject.FirstWord.LEURRE);
        expect("« leurre n° 2 » -> LEURRE", WakeReject.firstWord("leurre n° 2") == WakeReject.FirstWord.LEURRE);
        expect("« inconnu » -> INCONNU", WakeReject.firstWord("inconnu") == WakeReject.FirstWord.INCONNU);
        expect("« jarvis » -> INCONNU", WakeReject.firstWord("jarvis") == WakeReject.FirstWord.INCONNU);
        expect("null -> INCONNU", WakeReject.firstWord(null) == WakeReject.FirstWord.INCONNU);
        expect("classe réelle de PhraseRule pour « elle »",
                WakeReject.firstWord(PhraseRule.classOf("elle", WakeName.DEFAULT)) == WakeReject.FirstWord.LEURRE);
    }

    /** Aucune clé exportée ne porte un chiffre : l'indice du leurre ne peut ni sortir ni se déduire. */
    private static void noLureIndexCases() {
        boolean digits = false;
        for (WakeReject r : WakeReject.values()) {
            digits |= r.key.matches(".*\\d.*");
        }
        for (WakeReject.FirstWord f : WakeReject.FirstWord.values()) {
            digits |= f.key.matches(".*\\d.*");
        }
        expect("aucune clé de raison ni de 1er mot ne contient de chiffre", !digits);
        WakeStats stats = new WakeStats("2026-11-24");
        stats.addRejected(WakeReject.NOM_ABSENT, WakeReject.firstWord("leurre n° 23"));
        String text = WakeStatsLine.render(Arrays.asList(stats.snapshot()));
        String rLine = "";
        for (String line : text.split("\n")) {
            if (line.startsWith("2026-11-24 R ")) {
                rLine = line;
            }
        }
        expect("la ligne R écrite ne contient ni « 23 » ni « n° »", !rLine.isEmpty() && !rLine.contains("23")
                && !rLine.contains("n°"));
        expect("m1_leurre=1 écrit, nom_absent=1", rLine.contains("m1_leurre=1") && rLine.contains(" nom_absent=1"));
    }

    /**
     * 1.43 : {@code WakeVerifier.verifyHey} évalue UNE fois ({@code evaluate}) ; verdict, raison et diag en sont dérivés.
     * Même verdict, même raison et même diag que la double évaluation de la 1.42 ({@code judge} puis {@code WakeDiag.phrase}).
     */
    private static void singleEvaluationCases() {
        short[] a = audio(0.80, 1.70, 20, SPEECH);
        short[] noisy = audio(0.30, 1.70, 20, SPEECH);
        Object[][] scenarios = {
            {Arrays.asList(), a},
            {Arrays.asList(w("elle", 1.0, 0.8, 1.1)), a},
            {Arrays.asList(w("hey", 0.9, 0.8, 1.0), w("jarvis", 0.95, 1.0, 1.7)), a},
            {Arrays.asList(w("jarvis", 0.849, 0.8, 1.7)), a},
            {Arrays.asList(w("jarvis", 0.95, 0.8, 1.7)), a},
            {Arrays.asList(w("jarvis", 0.95, 0.8, 1.7)), noisy},
        };
        for (Object[] s : scenarios) {
            @SuppressWarnings("unchecked")
            List<WakeDecision.Word> words = (List<WakeDecision.Word>) s[0];
            short[] audio = (short[]) s[1];
            WakeDecision.HeyVerdict old = PhraseRule.judge(words, audio, WakeName.DEFAULT);
            PhraseRule.Report report = eval(words, audio);
            expect("une évaluation : même verdict " + old.accepted, report.accepted() == old.accepted
                    && report.reason.equals(old.reason));
            expect("une évaluation : même diag", WakeDiag.phrase(words, audio, WakeName.DEFAULT)
                    .equals(WakeDiag.phrase(words, audio, WakeName.DEFAULT, report)));
            expect("une évaluation : raison fermée nulle si et seulement si accepté",
                    (WakeReject.of(report) == null) == report.accepted());
        }
    }
}
