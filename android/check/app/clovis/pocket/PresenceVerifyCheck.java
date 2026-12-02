package app.clovis.pocket;

import org.vosk.Model;

import java.io.File;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Banc d'essai PC (hors APK) de l'étage 2 du mot « parle » : {@link PresenceVerifier} (Vosk à grammaire fermée) + décision
 * {@link PresenceDecision}, sur les WAV de {@code tools/voiceprint-check/gen-wavs-parle.ps1}.
 * usage : PresenceVerifyCheck &lt;dossier modèle Vosk&gt; &lt;dossier WAV&gt;. Sans arguments : cas texte seulement.
 * Positifs (« parle » seul, « Jarvis, parle ») : la fenêtre de 1,6 s finit 320 ms après la fin du mot. Cas du bip : un bip
 * synthétique fini 300 ms avant le mot, compté comme calme jusqu'à sa fin + 150 ms. Négatifs ({@code neg-context-*}) :
 * toutes les fins de fenêtre (pas de 400 ms), aucune acceptation permise. Les leurres hors vocabulaire du modèle sont
 * signalés par Vosk sur la sortie d'erreur (« Ignoring word missing in vocabulary ») : à retirer de la grammaire.
 */
public final class PresenceVerifyCheck {
    private static final int RATE = CommandTranscriber.SAMPLE_RATE;
    private static final int WINDOW = RATE * 16 / 10;
    private static final int STEP = RATE * 4 / 10;
    private static final int POST_TRIGGER = 4 * 1280;
    private static final int SILENCE_LEVEL = 400;
    private static final int BEEP_SAMPLES = RATE * 120 / 1000;
    private static final int BEEP_GAP = RATE * 300 / 1000;
    private static final int QUIET_AFTER_BEEP = RATE * 150 / 1000;

    /**
     * Textes que la dictée libre (supposée juste) rendrait pour les négatifs cmd-neg-13 à cmd-neg-19 de
     * gen-wavs-parle.ps1 (même ordre) : phrases courtes qui finissent par « parle ». La grammaire fermée les accepte (elle
     * avale le mot de tête) ; elles sont refusées parce que la dictée a au moins deux mots ({@link CommandParle#replaces}).
     */
    private static final String[] DICTATED_LONG = {"Ne parle", "Non parle", "On parle", "Je parle", "Tu parles",
            "Le chien parle", "Jarvis, ne parle"};
    private static final int FIRST_DICTATED_LONG = 13;
    private static final int PREAMBLE_SAMPLES = 4 * 1280;

    private static int failures;
    private static int leadSamples;
    private static int leadAccepted;
    private static final int[] LEAD_WORDS = new int[5];
    private static long totalMs;
    private static long maxMs;
    private static int calls;

    public static void main(String[] args) throws Exception {
        textCases();
        if (args.length >= 2) {
            wavCases(args[0], args[1]);
        } else {
            System.out.println("(pas de modèle/WAV : cas texte seulement)");
        }
        System.out.println(failures == 0 ? "PresenceVerifyCheck OK" : "PresenceVerifyCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void textCases() {
        PresenceVerifier.Outcome decoy = new PresenceVerifier.Outcome(Arrays.asList("perle", "[unk]"),
                Arrays.asList(0.9, 0.4));
        String described = decoy.describe();
        expect("journal : classe du leurre, jamais le mot (" + described + ")",
                described.contains("leurre n° " + (PresenceDecision.decoys().indexOf("perle") + 1)) && described.contains("inconnu") && !described.contains("perle"));
        expect("confiance de parle absente -> 0", decoy.parleConfidence() == 0.0);
        PresenceVerifier.Outcome two = new PresenceVerifier.Outcome(Arrays.asList("jarvis", "parle"),
                Arrays.asList(0.95, 0.88));
        expect("jarvis parle : confiance 0,88, autre : jarvis", two.parleConfidence() == 0.88
                && two.describe().contains("jarvis"));
        expect("grammaire : parle, jarvis, [unk]", PresenceDecision.grammarJson().startsWith("[\"parle\", \"jarvis\"")
                && PresenceDecision.grammarJson().endsWith("\"[unk]\"]"));
        chainCases();
    }

    private static PresenceVerifier.Outcome parleAt(double... starts) {
        List<Double> list = new ArrayList<>();
        for (double start : starts) {
            list.add(start);
        }
        return new PresenceVerifier.Outcome(Arrays.asList("parle"), Arrays.asList(1.0), WakeName.DEFAULT, list);
    }

    /**
     * 19/11 : la chaîne Outcome.parleStart -> PresenceTap.judge (indices de bip ramenés dans l'audio) -> PresenceDecision.lead.
     * Audio fabriqué : bip de 120 ms, puis un bruit fort de 300 ms à 500 ms (la règle du calme d'avant le refuserait). Le
     * compteur d'échantillons de la fenêtre commence à 10 000 ; le bip finit à 120 ms.
     */
    private static void chainCases() {
        short[] audio = new short[WINDOW];
        for (int i = 0; i < BEEP_SAMPLES; i++) {
            audio[i] = 12000;
        }
        for (int i = RATE * 3 / 10; i < RATE / 2; i++) {
            audio[i] = 6000;
        }
        long base = 10000;
        long beepEnd = base + BEEP_SAMPLES;
        long quiet = beepEnd + QUIET_AFTER_BEEP;
        PresenceTap.Verdict ok = PresenceTap.judge(parleAt(0.30), audio, base, quiet, beepEnd, 0.0);
        expect("chaîne : mot à 0,30 s, bip fini à 0,12 s : accepté, mot à +180 ms (" + ok.lead.describe() + ")",
                ok.accepted && ok.lead.rule == PresenceDecision.LeadRule.AFTER_BEEP && ok.lead.wordAfterBeepMs == 180);
        PresenceTap.Verdict untimed = PresenceTap.judge(parleAt(Double.NaN), audio, base, quiet, beepEnd, 0.0);
        expect("chaîne : début du mot inconnu : règle d'avant, refusé (bruit dans les 400 ms)",
                !untimed.accepted && untimed.lead.rule == PresenceDecision.LeadRule.FIXED);
        PresenceTap.Verdict during = PresenceTap.judge(parleAt(0.05), audio, base, quiet, beepEnd, 0.0);
        expect("chaîne : mot à 0,05 s (pendant le bip) : refusé",
                !during.accepted && during.lead.rule == PresenceDecision.LeadRule.BEFORE_BEEP_END);
        PresenceTap.Verdict late = PresenceTap.judge(parleAt(0.30), audio, base + 4000, quiet, beepEnd, 0.0);
        expect("chaîne : fenêtre commencée après la fin du bip : indices ramenés à 0, mot à +300 ms",
                late.lead.wordAfterBeepMs == 300);
        PresenceTap.Verdict none = PresenceTap.judge(new PresenceVerifier.Outcome(Arrays.asList("parle"),
                Arrays.asList(1.0)), audio, base, quiet, beepEnd, 0.0);
        expect("chaîne : Outcome sans horodatage : règle d'avant", none.lead.rule == PresenceDecision.LeadRule.FIXED);
    }

    private static void wavCases(String modelDir, String wavDir) throws Exception {
        File[] files = new File(wavDir).listFiles((d, n) -> n.endsWith(".wav"));
        if (files == null) {
            expect("dossier WAV lisible", false);
            return;
        }
        Arrays.sort(files);
        try (Model model = new Model(modelDir); PresenceVerifier verifier = new PresenceVerifier(model)) {
            System.out.println("grammaire : " + PresenceDecision.grammarJson() + "   confiance min "
                    + PresenceDecision.MIN_CONFIDENCE);
            System.out.println("(leurres hors vocabulaire : lignes « Ignoring word missing in vocabulary » ci-dessus,"
                    + " sur la sortie d'erreur)");
            verifier.verify(new short[WINDOW]);
            int positives = 0;
            int negatives = 0;
            int commandNegatives = 0;
            File pre = new File(wavDir, "pre-jarvis.wav");
            short[] clovisTail = pre.exists() ? tail(TranscriberCheck.readWav(pre.toPath()), PREAMBLE_SAMPLES) : null;
            for (File file : files) {
                String id = file.getName().replace(".wav", "");
                short[] audio = TranscriberCheck.readWav(Paths.get(wavDir, file.getName()));
                if (id.startsWith("pos-parle-") || id.startsWith("pos-jarvis-parle-")) {
                    positive(verifier, id, audio);
                    commandCase(verifier, id, audio, true);
                    if (id.startsWith("pos-parle-") && clovisTail != null) {
                        preambleCase(verifier, id, clovisTail, audio);
                    }
                    positives++;
                } else if (id.startsWith("cmd-neg-")) {
                    commandCase(verifier, id, audio, false);
                    commandNegatives++;
                } else if (id.startsWith("neg-context-")) {
                    negative(verifier, id, audio, true);
                    negatives++;
                } else if (id.startsWith("neg-test-") || id.startsWith("other-parle-")) {
                    informative(verifier, id, audio);
                }
                if (id.equals("pos-parle-00")) {
                    beepCase(verifier, audio);
                    repeatCase(verifier, audio);
                }
            }
            expect("positifs trouvés (" + positives + ")", positives > 0);
            expect("négatifs de contexte trouvés (" + negatives + ")", negatives > 0);
            expect("négatifs de commande trouvés (" + commandNegatives + ")", commandNegatives > 0);
            if (clovisTail != null) {
                System.out.printf(Locale.ROOT, "préambule (fin de « Jarvis » 320 ms + bip 120 ms + mot) : %d acceptés sur %d ;"
                        + " mots de tête obtenus : 0 -> %d, 1 -> %d, 2 -> %d, 3 et plus -> %d%n", leadAccepted, leadSamples,
                        LEAD_WORDS[0], LEAD_WORDS[1], LEAD_WORDS[2], LEAD_WORDS[3] + LEAD_WORDS[4]);
                expect("préambule + bip : tous les « parle » acceptés par CommandParle", leadAccepted == leadSamples);
            }
        }
        System.out.printf(Locale.ROOT, "durée d'une vérification (1,6 s d'audio) : moyenne %d ms, max %d ms sur %d appels%n",
                totalMs / Math.max(1, calls), maxMs, calls);
    }

    private static void positive(PresenceVerifier verifier, String id, short[] audio) {
        short[] window = window(audio, speechEnd(audio) + POST_TRIGGER);
        boolean lead = PresenceDecision.leadQuiet(window, 0, 0.0);
        PresenceVerifier.Outcome outcome = timed(verifier, window);
        boolean ok = PresenceDecision.accepts(outcome.words, outcome.confidences, lead);
        expect(String.format(Locale.ROOT, "%-22s positif  conf %.3f  calme %s  %s", id, outcome.parleConfidence(),
                lead ? "oui" : "non", outcome.describe()), ok);
    }

    /**
     * 1.33 : l'audio entier d'une commande (moins de 4 s), sans calme exigé au début : {@link CommandParle} doit accepter
     * « parle » et « Jarvis, parle » ({@code expected}), et refuser prénoms en « pa… », « parle plus fort », abandons.
     */
    private static void commandCase(PresenceVerifier verifier, String id, short[] audio, boolean expected) {
        PresenceVerifier.Outcome outcome = timed(verifier, audio);
        boolean accepted = CommandParle.accepts(outcome.words, outcome.confidences, WakeName.DEFAULT);
        String note = "";
        if (id.startsWith("cmd-neg-") && !expected) {
            int index = Integer.parseInt(id.substring("cmd-neg-".length()));
            int longIndex = index - FIRST_DICTATED_LONG;
            if (longIndex >= 0 && longIndex < DICTATED_LONG.length) {
                // la grammaire peut accepter ; c'est le texte de la dictée (au moins deux mots) qui empêche le remplacement
                accepted = accepted && CommandParle.replaces(DICTATED_LONG[longIndex]);
                note = "  (grammaire seule : "
                        + (CommandParle.accepts(outcome.words, outcome.confidences, WakeName.DEFAULT) ? "acceptée" : "refusée")
                        + ", texte dicté de 2 mots ou plus)";
            }
        }
        expect(String.format(Locale.ROOT, "%-22s commande %s  conf %.3f  %s%s", id, expected ? "positive" : "négative",
                outcome.parleConfidence(), outcome.describe(), note), accepted == expected);
    }

    /**
     * 19/11 : début réel d'une commande : les 320 ms de préambule (fin de « Jarvis »), le bip de 120 ms enregistré par le
     * micro, 100 ms de calme, puis « parle ». {@link CommandParle} doit l'accepter ; on compte les mots de tête obtenus.
     */
    private static void preambleCase(PresenceVerifier verifier, String id, short[] clovisTail, short[] word) {
        int beepEnd = PREAMBLE_SAMPLES + BEEP_SAMPLES;
        int gap = RATE / 10;
        short[] audio = new short[beepEnd + gap + word.length];
        System.arraycopy(clovisTail, 0, audio, 0, Math.min(PREAMBLE_SAMPLES, clovisTail.length));
        for (int i = PREAMBLE_SAMPLES; i < beepEnd; i++) {
            audio[i] = (short) (12000 * Math.sin(2 * Math.PI * 1000 * i / (double) RATE));
        }
        System.arraycopy(word, 0, audio, beepEnd + gap, word.length);
        PresenceVerifier.Outcome outcome = timed(verifier, audio);
        boolean accepted = CommandParle.accepts(outcome.words, outcome.confidences, WakeName.DEFAULT);
        int lead = 0;
        for (String heard : outcome.words) {
            if (!heard.trim().isEmpty() && !PresenceDecision.WORD.equals(heard.trim())) {
                lead++;
            }
        }
        LEAD_WORDS[Math.min(4, lead)]++;
        leadSamples++;
        leadAccepted += accepted ? 1 : 0;
        System.out.printf(Locale.ROOT, "%-22s préambule + bip  %s  %s%n", id, accepted ? "accepté" : "REFUSÉ",
                outcome.describe());
    }

    /** Les {@code count} derniers échantillons de PAROLE (le silence final de la synthèse est écarté : le micro réel entend la voix jusqu'au bout). */
    private static short[] tail(short[] audio, int count) {
        int end = speechEnd(audio);
        int n = Math.min(count, end);
        short[] out = new short[n];
        System.arraycopy(audio, end - n, out, 0, n);
        return out;
    }

    /** Bip de 120 ms fini 300 ms avant le mot ; compté comme calme jusqu'à sa fin + 150 ms : « parle » doit passer. */
    private static void beepCase(PresenceVerifier verifier, short[] audio) {
        int start = speechStart(audio);
        int end = speechEnd(audio);
        int beepEnd = start - BEEP_GAP;
        int pad = Math.max(0, BEEP_SAMPLES - beepEnd);
        short[] withBeep = new short[audio.length + pad];
        System.arraycopy(audio, 0, withBeep, pad, audio.length);
        beepEnd += pad;
        for (int i = beepEnd - BEEP_SAMPLES; i < beepEnd; i++) {
            withBeep[i] = (short) (12000 * Math.sin(2 * Math.PI * 1000 * i / (double) RATE));
        }
        int windowEnd = end + pad + POST_TRIGGER;
        short[] window = window(withBeep, windowEnd);
        int windowStart = windowEnd - WINDOW;
        int quietIndex = Math.max(0, Math.min(WINDOW, beepEnd + QUIET_AFTER_BEEP - windowStart));
        boolean leadWith = PresenceDecision.leadQuiet(window, quietIndex, 0.0);
        boolean leadWithout = PresenceDecision.leadQuiet(window, 0, 0.0);
        PresenceVerifier.Outcome outcome = timed(verifier, window);
        boolean ok = PresenceDecision.accepts(outcome.words, outcome.confidences, leadWith);
        expect(String.format(Locale.ROOT, "bip à -300 ms, calme jusqu'au bip+150 ms : conf %.3f, calme %s (sans repère : %s)",
                outcome.parleConfidence(), leadWith ? "oui" : "non", leadWithout ? "oui" : "non"), ok);
    }

    /**
     * 19/11 : Vosk ne remet pas ses horodatages à zéro au reset ; le vérificateur doit donc rendre le même début de mot à
     * chaque vérification d'une session (sinon, dès la deuxième, la règle du début retombe sur l'ancienne règle du calme).
     * Audio réel de l'essai : le bip occupe le début de l'audio vérifié, le mot le suit de 100 ms ({@code gapSamples}) ;
     * le début rendu par Vosk passe dans {@link PresenceDecision#lead} avec la vraie fin de bip : accepté (règle « mot après
     * la fin du bip ») ; le même mot posé pendant le bip : refusé.
     */
    private static void repeatCase(PresenceVerifier verifier, short[] audio) {
        short[] word = Arrays.copyOfRange(audio, speechStart(audio), speechEnd(audio));
        short[] after = beepThenWord(word, RATE / 10);
        double first = timed(verifier, after).parleStart();
        boolean same = !Double.isNaN(first);
        StringBuilder starts = new StringBuilder(String.format(Locale.ROOT, "%.3f", first));
        for (int pass = 1; pass < 4; pass++) {
            double again = timed(verifier, after).parleStart();
            starts.append(String.format(Locale.ROOT, " / %.3f", again));
            same &= Math.abs(again - first) < 0.1; // Vosk bouge d'une image (30 ms) ; le cumul serait de 1 s ou plus
        }
        expect("bip puis mot, 4 vérifications d'affilée : même début de mot, à 0,1 s près (" + starts + " s)", same);
        PresenceDecision.Lead lead = PresenceDecision.lead(after, BEEP_SAMPLES + QUIET_AFTER_BEEP, BEEP_SAMPLES, 0.0, first);
        expect("mot 100 ms après le bip : " + lead.describe(),
                lead.passed && lead.rule == PresenceDecision.LeadRule.AFTER_BEEP);
        boolean everyTime = true;
        long base = 0;
        for (int pass = 0; pass < 3; pass++) {
            base += RATE * 5;
            PresenceVerifier.Outcome outcome = timed(verifier, after);
            everyTime &= PresenceTap.judge(outcome, after, base, base + BEEP_SAMPLES + QUIET_AFTER_BEEP,
                    base + BEEP_SAMPLES, 0.0).accepted;
        }
        expect("vrai bip puis mot, 3 vérifications d'une session : PresenceTap.judge accepte chaque fois", everyTime);
        double during = timed(verifier, beepThenWord(word, -BEEP_SAMPLES / 2)).parleStart();
        PresenceDecision.Lead refused = PresenceDecision.lead(after, BEEP_SAMPLES + QUIET_AFTER_BEEP, BEEP_SAMPLES, 0.0, during);
        expect("mot posé pendant le bip : " + refused.describe(),
                !refused.passed && refused.rule == PresenceDecision.LeadRule.BEFORE_BEEP_END);
    }

    /** Bip de 120 ms au tout début, puis le mot {@code gapSamples} après la fin du bip (négatif : pendant le bip). */
    private static short[] beepThenWord(short[] word, int gapSamples) {
        int wordAt = BEEP_SAMPLES + gapSamples;
        short[] out = new short[wordAt + word.length + 2 * RATE / 10];
        for (int i = 0; i < BEEP_SAMPLES; i++) {
            out[i] = (short) (12000 * Math.sin(2 * Math.PI * 1000 * i / (double) RATE));
        }
        for (int i = 0; i < word.length; i++) {
            out[wordAt + i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, out[wordAt + i] + word[i]));
        }
        return out;
    }

    private static void negative(PresenceVerifier verifier, String id, short[] audio, boolean strict) {
        int accepted = 0;
        int ends = 0;
        double maxConf = 0;
        for (int end = Math.min(audio.length, STEP); ; end += STEP) {
            short[] window = window(audio, Math.min(end, audio.length));
            PresenceVerifier.Outcome outcome = timed(verifier, window);
            maxConf = Math.max(maxConf, outcome.parleConfidence());
            if (PresenceDecision.accepts(outcome.words, outcome.confidences, PresenceDecision.leadQuiet(window, 0, 0.0))) {
                accepted++;
            }
            ends++;
            if (end >= audio.length) {
                break;
            }
        }
        String label = String.format(Locale.ROOT, "%-22s négatif  %d accepté(s) sur %d fenêtres, conf parle max %.3f",
                id, accepted, ends, maxConf);
        if (strict) {
            expect(label, accepted == 0);
        } else {
            System.out.println(label + "   (informatif)");
        }
    }

    private static void informative(PresenceVerifier verifier, String id, short[] audio) {
        if (id.startsWith("other-")) {
            short[] window = window(audio, speechEnd(audio) + POST_TRIGGER);
            PresenceVerifier.Outcome outcome = timed(verifier, window);
            boolean ok = PresenceDecision.accepts(outcome.words, outcome.confidences,
                    PresenceDecision.leadQuiet(window, 0, 0.0));
            System.out.printf(Locale.ROOT, "%-22s autre voix  conf %.3f  %s  (informatif : l'étage 2 vérifie le mot,"
                    + " pas la voix)%n", id, outcome.parleConfidence(), ok ? "accepté" : "rejeté");
        } else {
            negative(verifier, id, audio, false);
        }
    }

    private static PresenceVerifier.Outcome timed(PresenceVerifier verifier, short[] window) {
        long t0 = System.nanoTime();
        PresenceVerifier.Outcome outcome = verifier.verify(window);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        totalMs += ms;
        maxMs = Math.max(maxMs, ms);
        calls++;
        return outcome;
    }

    /** Les 1,6 s qui finissent à {@code end} (silence au début si le signal est plus court). */
    private static short[] window(short[] audio, int end) {
        short[] out = new short[WINDOW];
        int from = end - WINDOW;
        for (int i = 0; i < WINDOW; i++) {
            int src = from + i;
            out[i] = src >= 0 && src < audio.length ? audio[src] : 0;
        }
        return out;
    }

    private static int speechEnd(short[] audio) {
        int end = audio.length;
        while (end > 0 && Math.abs(audio[end - 1]) < SILENCE_LEVEL) {
            end--;
        }
        return end;
    }

    private static int speechStart(short[] audio) {
        int start = 0;
        while (start < audio.length && Math.abs(audio[start]) < SILENCE_LEVEL) {
            start++;
        }
        return start;
    }

    private PresenceVerifyCheck() {
    }
}
