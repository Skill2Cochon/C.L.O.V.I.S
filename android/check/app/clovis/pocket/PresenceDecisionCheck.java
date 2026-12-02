package app.clovis.pocket;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Banc d'essai PC (hors APK) de {@link PresenceDecision} : décision de l'étage 2 du mot « parle », grammaire, calme du début.
 * Cas texte, fonctions pures. usage : PresenceDecisionCheck
 */
public final class PresenceDecisionCheck {
    private static int failures;

    public static void main(String[] args) {
        decisions();
        grammar();
        lead();
        noise();
        leadRule();
        System.out.println(failures == 0 ? "PresenceDecisionCheck OK" : "PresenceDecisionCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static List<String> w(String... words) {
        return Arrays.asList(words);
    }

    private static List<Double> c(Double... values) {
        return Arrays.asList(values);
    }

    private static void decisions() {
        expect("« parle » + leadQuiet -> oui", PresenceDecision.accepts(w("parle"), c(0.95), true));
        expect("« parle » sans leadQuiet -> non", !PresenceDecision.accepts(w("parle"), c(0.95), false));
        expect("« jarvis parle » -> oui", PresenceDecision.accepts(w("jarvis", "parle"), c(0.9, 0.9), true));
        expect("« jarvis parle » sans leadQuiet -> oui", PresenceDecision.accepts(w("jarvis", "parle"), c(0.9, 0.9), false));
        expect("« il parle » -> non", !PresenceDecision.accepts(w("il", "parle"), c(0.99, 0.99), true));
        expect("« on en parle » -> non", !PresenceDecision.accepts(w("on", "en", "parle"), c(0.9, 0.9, 0.9), true));
        expect("« [unk] parle » -> non", !PresenceDecision.accepts(w("[unk]", "parle"), c(0.99, 0.99), true));
        expect("« parle [unk] » -> non", !PresenceDecision.accepts(w("parle", "[unk]"), c(0.99, 0.99), true));
        expect("« parler » -> non", !PresenceDecision.accepts(w("parler"), c(0.99), true));
        expect("« perle » -> non", !PresenceDecision.accepts(w("perle"), c(0.99), true));
        expect("« parle parle » -> non", !PresenceDecision.accepts(w("parle", "parle"), c(0.99, 0.99), true));
        expect("« parle jarvis » -> non", !PresenceDecision.accepts(w("parle", "jarvis"), c(0.99, 0.99), true));
        expect("aucun mot -> non", !PresenceDecision.accepts(w(), c(), true));
        expect("confiance 0,80 -> oui", PresenceDecision.accepts(w("parle"), c(0.80), true));
        expect("confiance 0,79 -> non", !PresenceDecision.accepts(w("parle"), c(0.79), true));
        expect("NaN -> non", !PresenceDecision.accepts(w("parle"), c(Double.NaN), true));
        expect("« jarvis parle », jarvis à 0,69 -> non", !PresenceDecision.accepts(w("jarvis", "parle"), c(0.69, 0.95), true));
        expect("« jarvis parle », parle à 0,79 -> non", !PresenceDecision.accepts(w("jarvis", "parle"), c(0.95, 0.79), true));
        expect("confiance manquante -> non", !PresenceDecision.accepts(w("parle"), c(), true));
        expect("majuscules et espaces tolérés", PresenceDecision.accepts(w(" Parle "), c(0.9), true));
    }

    private static void grammar() {
        String json = PresenceDecision.grammarJson();
        expect("JSON : tableau entre crochets, se termine par [unk]", json.startsWith("[\"parle\", \"jarvis\"")
                && json.endsWith(", \"[unk]\"]"));
        String inner = json.substring(1, json.length() - 1);
        String[] parts = inner.split(", ");
        Set<String> seen = new HashSet<>();
        boolean quoted = true;
        boolean unique = true;
        for (String part : parts) {
            quoted &= part.length() >= 2 && part.startsWith("\"") && part.endsWith("\"");
            unique &= seen.add(part);
        }
        expect("chaque mot entre guillemets", quoted);
        expect("aucun doublon", unique);
        expect("nombre de mots = parle + jarvis + leurres + [unk]", parts.length == 3 + PresenceDecision.decoyCount() - 1 + 0
                || parts.length == PresenceDecision.decoyCount() + 3);
        String reduced = PresenceDecision.grammarJson(Arrays.asList("balle", "pâle"));
        expect("leurres exclus retirés", !reduced.contains("\"balle\"") && !reduced.contains("\"pâle\"")
                && reduced.contains("\"perle\"") && reduced.contains("\"parle\""));
    }

    private static short[] noise(int length, short amplitude, int from, int to) {
        short[] out = new short[length];
        for (int i = from; i < to && i < length; i++) {
            out[i] = (i % 2 == 0) ? amplitude : (short) -amplitude;
        }
        return out;
    }

    private static void noise() {
        expect("noiseFloor : plus petit des blocs", PresenceDecision.noiseFloor(new double[] {300, 90, 200, 400}) == 90.0);
        expect("noiseFloor : un seul bloc", PresenceDecision.noiseFloor(new double[] {123.5}) == 123.5);
        expect("noiseFloor : tableau vide -> 0 (plancher fixe 350 seul)", PresenceDecision.noiseFloor(new double[0]) == 0.0);
        expect("noiseFloor : null -> 0", PresenceDecision.noiseFloor(null) == 0.0);
        expect("noiseFloor : valeurs mixtes (zéro, grand)", PresenceDecision.noiseFloor(new double[] {5000, 0, 70}) == 0.0);
        expect("noiseFloor : NaN compté comme 0, jamais propagé", PresenceDecision.noiseFloor(new double[] {Double.NaN, 40}) == 0.0);
        expect("rms : bloc constant", Math.abs(PresenceDecision.rms(noise(1280, (short) 500, 0, 1280)) - 500.0) < 1e-9);
        expect("rms : bloc vide ou null -> 0", PresenceDecision.rms(new short[0]) == 0.0 && PresenceDecision.rms(null) == 0.0);
        // Plancher fixe jamais relâché : bruit estimé à 0, voix à 500 -> refusée (350).
        expect("bruit 0 : plancher 350 refuse 500", !PresenceDecision.leadQuiet(noise(25600, (short) 500, 0, 25600), 0,
                PresenceDecision.noiseFloor(new double[0])));
    }

    // 1.33 bis : ouverture = bip de 120 ms (1 920 éch.), écho ignoré jusqu'à 270 ms (4 320 éch.), fenêtre vérifiée de 400 ms (6 400).
    private static final int BEEP_END = 1920;
    private static final int QUIET_UNTIL = 4320;

    /** Audio de l'essai du 19/11 : bip fort de 0 à 1 920, silence, puis la voix de {@code speechFrom} à 22 000. */
    private static short[] beepThenSpeech(int speechFrom) {
        short[] audio = noise(25600, (short) 8000, 0, BEEP_END);
        for (int i = speechFrom; i < 22000; i++) {
            audio[i] = (i % 2 == 0) ? (short) 4000 : (short) -4000;
        }
        return audio;
    }

    private static PresenceDecision.Lead leadOf(short[] audio, double wordStartSeconds) {
        return PresenceDecision.lead(audio, QUIET_UNTIL, BEEP_END, 50, wordStartSeconds);
    }

    private static boolean accepted(List<String> words, List<Double> confs, short[] audio, double wordStartSeconds) {
        return PresenceDecision.accepts(words, confs, leadOf(audio, wordStartSeconds).passed);
    }

    private static void leadRule() {
        // Fait établi du 19/11 : « parle » seul, confiance 1,00, dit juste après le bip (début à 0,30 s), pas de calme.
        short[] fact = beepThenSpeech(4800);
        expect("fait établi : l'ancienne règle seule refuse (pas de calme)", !PresenceDecision.leadQuiet(fact, QUIET_UNTIL, 50));
        PresenceDecision.Lead lead = leadOf(fact, 0.30);
        expect("fait établi : « parle » seul à 1,00, mot à 0,30 s -> accepté",
                PresenceDecision.accepts(w("parle"), c(1.00), lead.passed) && lead.rule == PresenceDecision.LeadRule.AFTER_BEEP);
        expect("... journal : règle et nombre, aucun mot", lead.describe().contains("mot après la fin du bip")
                && lead.describe().contains("+180 ms") && !lead.describe().contains("parle"));
        expect("... mot à la fin du bip pile (0,12 s) -> accepté", accepted(w("parle"), c(1.0), beepThenSpeech(1920), 0.12));
        expect("... mot à 0,119 s (avant la fin du bip) -> refusé", !accepted(w("parle"), c(1.0), beepThenSpeech(1904), 0.119));
        expect("... mot à 0,399 s (juste avant les 400 ms) -> accepté", accepted(w("parle"), c(1.0), beepThenSpeech(6384), 0.399));
        // seuil de confiance inchangé
        expect("confiance 0,79 -> refusée même mot après le bip", !accepted(w("parle"), c(0.79), fact, 0.30));
        expect("confiance 0,80 -> acceptée mot après le bip", accepted(w("parle"), c(0.80), fact, 0.30));
        expect("MIN_CONFIDENCE reste 0,80", PresenceDecision.MIN_CONFIDENCE == 0.80);
        // mot pendant le bip ou avant (voix de Jarvis, parole d'avant)
        PresenceDecision.Lead inBeep = leadOf(beepThenSpeech(800), 0.05);
        expect("mot qui commence pendant le bip (0,05 s) -> refusé", !inBeep.passed
                && inBeep.rule == PresenceDecision.LeadRule.BEFORE_BEEP_END && inBeep.describe().contains("-70 ms"));
        expect("mot dès l'échantillon 0 (voix de Jarvis encore là) -> refusé", !accepted(w("parle"), c(1.0), beepThenSpeech(0), 0.0));
        // plusieurs mots, leurres, inconnus : refusés quelle que soit la règle
        expect("« il parle » (mot après le bip) -> refusé", !accepted(w("il", "parle"), c(1.0, 1.0), fact, 0.30));
        expect("« on en parle » -> refusé", !accepted(w("on", "en", "parle"), c(1.0, 1.0, 1.0), fact, 0.30));
        expect("« [unk] parle » -> refusé", !accepted(w("[unk]", "parle"), c(1.0, 1.0), fact, 0.30));
        expect("« parle [unk] » -> refusé", !accepted(w("parle", "[unk]"), c(1.0, 1.0), fact, 0.30));
        expect("« parle parle » -> refusé", !accepted(w("parle", "parle"), c(1.0, 1.0), fact, 0.30));
        boolean decoyAccepted = false;
        for (String decoy : PresenceDecision.decoys()) {
            decoyAccepted |= accepted(w(decoy), c(1.0), fact, 0.30);
        }
        expect("les " + PresenceDecision.decoyCount() + " leurres seuls, mot après le bip -> refusés", !decoyAccepted);
        expect("aucun mot -> refusé", !accepted(w(), c(), fact, 0.30));
        // mot non horodaté, ou plus tard que les 400 ms : l'ancienne règle du calme s'applique
        PresenceDecision.Lead untimed = leadOf(fact, Double.NaN);
        expect("non horodaté + voix dans les 400 ms -> refusé (règle d'avant)", !untimed.passed
                && untimed.rule == PresenceDecision.LeadRule.FIXED && untimed.describe().contains("calme sur les 400"));
        expect("non horodaté + début calme -> accepté", leadOf(beepThenSpeech(9000), Double.NaN).passed);
        expect("horodatage négatif = inconnu -> règle d'avant", leadOf(fact, -1.0).rule == PresenceDecision.LeadRule.FIXED);
        PresenceDecision.Lead late = leadOf(beepThenSpeech(9000), 0.56);
        expect("mot à 0,56 s, début calme -> accepté par la règle d'avant", late.passed && late.rule == PresenceDecision.LeadRule.FIXED
                && late.describe().contains("+"));
        short[] tail = noise(25600, (short) 8000, QUIET_UNTIL, 9000);
        expect("mot à 0,56 s mais voix dans les 400 ms (queue de Jarvis) -> refusé", !leadOf(tail, 0.56).passed);
        expect("mot à 0,40 s pile -> règle d'avant", leadOf(beepThenSpeech(6400), 0.40).rule == PresenceDecision.LeadRule.FIXED);
        expect("audio vide -> refusé", !leadOf(new short[0], 0.30).passed && !leadOf(null, 0.30).passed);
        // « jarvis parle » ne dépend pas de la règle
        expect("« jarvis parle » : accepté quelle que soit la règle", PresenceDecision.accepts(w("jarvis", "parle"), c(0.9, 0.9),
                leadOf(beepThenSpeech(800), 0.05).passed));
    }

    private static void lead() {
        int total = 25600; // 1,6 s
        expect("silence -> calme", PresenceDecision.leadQuiet(new short[total], 0, 50));
        expect("bruit faible (100) -> calme", PresenceDecision.leadQuiet(noise(total, (short) 100, 0, total), 0, 50));
        expect("voix forte dès le début -> pas calme", !PresenceDecision.leadQuiet(noise(total, (short) 3000, 0, total), 0, 50));
        expect("bruit ambiant élevé (3 x 200 = 600) tolère 500",
                PresenceDecision.leadQuiet(noise(total, (short) 500, 0, total), 0, 200));
        expect("bruit ambiant faible : plancher 350 refuse 500",
                !PresenceDecision.leadQuiet(noise(total, (short) 500, 0, total), 0, 20));
        // bip fort dans les 400 premières ms, mais avant quietUntilSample : calme
        short[] beep = noise(total, (short) 8000, 0, 4000);
        expect("bip fort avant quietUntilSample -> calme", PresenceDecision.leadQuiet(beep, 4000, 50));
        expect("même bip sans quietUntilSample -> pas calme", !PresenceDecision.leadQuiet(beep, 0, 50));
        // parole après le bip, dans les 400 premières ms
        short[] speech = noise(total, (short) 8000, 0, 6000);
        expect("parole après quietUntilSample, dans les 400 ms -> pas calme", !PresenceDecision.leadQuiet(speech, 4000, 50));
        // parole après les 400 premières ms : le début reste calme
        expect("parole après 400 ms -> calme", PresenceDecision.leadQuiet(noise(total, (short) 8000, 7000, total), 0, 50));
        expect("audio vide -> pas calme", !PresenceDecision.leadQuiet(new short[0], 0, 50));
    }
}
