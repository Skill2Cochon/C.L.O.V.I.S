package app.clovis.pocket;

import org.vosk.Model;

import java.io.File;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Banc d'essai PC (hors APK) de l'étage 2 du mot d'éveil : cas texte de {@link WakeDecision} et {@link AudioRing}, puis
 * (si un modèle Vosk et un dossier de WAV sont donnés) {@link WakeVerifier} sur des phrases de synthèse.
 * usage : WakeVerifyCheck [&lt;dossier modèle Vosk&gt; &lt;dossier WAV&gt; [hey]]. Noms des WAV : voix__pos-N-... / voix__neg-N-...
 * Positifs : la fenêtre se termine POST_TRIGGER (4 blocs, 320 ms) APRÈS la fin du mot (la vérification attend ce délai) ;
 * pour « Jarvis quelle heure est-il », fin du premier mot. Négatifs : toutes les fins de fenêtre possibles (pas de 400 ms),
 * car l'étage 1 peut se déclencher n'importe où.
 * <p>
 * Argument {@code hey} : banc du mode « Hey Jarvis » (cahier 1.15 §8) sur les WAV de
 * {@code tools/voiceprint-check/gen-wavs-hey.ps1} ({@code voix__pos|neg|info-<id>-<débit>.wav}) : fenêtre de 2 s ;
 * positifs : fin de fenêtre 320 ms après la fin de « jarvis » (repérée sur le fichier entier), décalages de ±160 ms
 * affichés ; négatifs : TOUTES les fins de fenêtre, bloc par bloc (80 ms), jusqu'à 400 ms après la fin du fichier ;
 * {@code info} : affichés, hors critère. {@code -Dnoise=N} ajoute un bruit gaussien d'écart type N (graine fixe).
 * <p>
 * Argument {@code phrase} (1.26) : mêmes WAV, mêmes fenêtres, mais règle {@link PhraseRule} (empreinte « formule
 * entière » : l'étage 2 ne cherche plus le mot « hey »). Positifs : critère. Négatifs : NON comptés comme échecs, car
 * cette règle accepte par conception le nom dit seul après un silence (c'est l'empreinte qui porte le « hey ») ; ils
 * sont listés par classe avec le nombre de fenêtres acceptées. Pour chaque positif, la classe et le début du 1er mot,
 * et le début du son dans la fenêtre (comment Vosk date le nom quand il a avalé le « hey »).
 */
public final class WakeVerifyCheck {
    private static final int RATE = CommandTranscriber.SAMPLE_RATE;
    private static final int WINDOW = RATE * 16 / 10;
    private static final int STEP = RATE * 4 / 10;
    private static final String LONG_POSITIVE = "pos-2-jarvis-heure";
    private static final String SHORT_POSITIVE = "pos-1-jarvis";
    private static final int SILENCE_LEVEL = 400;
    private static final int POST_TRIGGER = Integer.getInteger("postBlocks", 4) * 1280;
    private static final int BLOCK = 1280;
    private static final int HEY_TAIL = 5 * BLOCK;
    private static final int HEY_PAD = RATE / 2;
    private static final int HEY_SHIFT = 2 * BLOCK;
    private static final int NOISE = Integer.getInteger("noise", 0);

    private static int failures;
    private static long totalMs;
    private static long maxMs;
    private static int calls;

    public static void main(String[] args) throws Exception {
        textCases();
        otherClassCases();
        ringCases();
        parseCases();
        if (args.length >= 3 && "hey".equals(args[2])) {
            HeyBench.run(args[0], args[1], false);
        } else if (args.length >= 3 && "phrase".equals(args[2])) {
            HeyBench.run(args[0], args[1], true);
        } else if (args.length >= 2) {
            wavCases(args[0], args[1]);
        } else {
            System.out.println("(pas de modèle/WAV : cas texte seulement)");
        }
        System.out.println(failures == 0 ? "WakeVerifyCheck OK" : "WakeVerifyCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-60s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void textCases() {
        expect("jarvis conf 0.95 -> accepté", WakeDecision.isWakeWord(Arrays.asList("jarvis"), Arrays.asList(0.95)));
        expect("jarvis conf 0.70 -> accepté (seuil inclus)",
                WakeDecision.isWakeWord(Arrays.asList("jarvis"), Arrays.asList(0.70)));
        expect("jarvis conf 0.69 -> rejeté", !WakeDecision.isWakeWord(Arrays.asList("jarvis"), Arrays.asList(0.69)));
        expect("jarvis conf 0 (indisponible) -> rejeté",
                !WakeDecision.isWakeWord(Arrays.asList("jarvis"), Arrays.asList(0.0)));
        expect("jarvis conf NaN -> rejeté", !WakeDecision.accepts(Double.NaN));
        expect("leurre seul -> rejeté", !WakeDecision.isWakeWord(Arrays.asList("jamais"), Arrays.asList(1.0)));
        expect("aucun mot -> rejeté", !WakeDecision.isWakeWord(Arrays.<String>asList(), Arrays.<Double>asList()));
        expect("[unk] jarvis (0.9) -> accepté",
                WakeDecision.isWakeWord(Arrays.asList("[unk]", "Jarvis"), Arrays.asList(1.0, 0.9)));
        expect("deux jarvis, le meilleur compte",
                WakeDecision.wakeConfidence(Arrays.asList("jarvis", "jarvis"), Arrays.asList(0.4, 0.8)) == 0.8);
        expect("grammaire contient jarvis et [unk]", WakeDecision.grammarJson().contains("\"jarvis\"")
                && WakeDecision.grammarJson().endsWith("\"[unk]\"]"));
        expect("grammaire sans mot exclu", !WakeDecision.grammarJson(Arrays.asList("jardin")).contains("jardin"));
    }

    private static void parseCases() {
        List<WakeDecision.Word> words = new java.util.ArrayList<>();
        WakeVerifier.parseWords("{\"result\" : [{\"conf\" : 1.000000, \"end\" : 0.690000, \"start\" : 0.420000, "
                + "\"word\" : \"hey\"}, {\"conf\" : 0.950000, \"end\" : 1.260000, \"start\" : 0.690000, "
                + "\"word\" : \"jarvis\"}], \"text\" : \"hey jarvis\"}", words);
        expect("lecture JSON Vosk : 2 mots datés", words.size() == 2 && "hey".equals(words.get(0).text)
                && words.get(0).start == 0.42 && words.get(1).end == 1.26 && words.get(1).conf == 0.95);
        List<WakeDecision.Word> partial = new java.util.ArrayList<>();
        WakeVerifier.parseWords("{\"result\" : [{\"conf\" : 0.9, \"word\" : \"hé\"}]}", partial);
        expect("lecture JSON Vosk : début absent -> 0 (refus)", partial.size() == 1 && partial.get(0).start == 0.0);
        List<WakeDecision.Word> none = new java.util.ArrayList<>();
        WakeVerifier.parseWords("{\"text\" : \"\"}", none);
        WakeVerifier.parseWords(null, none);
        expect("lecture JSON Vosk : rien", none.isEmpty());
    }

    private static void otherClassCases() {
        expect("autre : rien", WakeDecision.otherClass(Arrays.<String>asList(), Arrays.<Double>asList()).equals("autre : rien"));
        expect("autre : seul jarvis -> rien",
                WakeDecision.otherClass(Arrays.asList("jarvis"), Arrays.asList(0.9)).equals("autre : rien"));
        expect("autre : inconnu", WakeDecision.otherClass(Arrays.asList("[unk]"), Arrays.asList(0.5))
                .equals("autre : inconnu (confiance 0.500)"));
        String decoy = WakeDecision.otherClass(Arrays.asList("jamais", "[unk]"), Arrays.asList(0.8, 0.3));
        expect("autre : leurre n° 2 (indice, pas le mot)", decoy.equals("autre : leurre n° 2 (confiance 0.800)")
                && !decoy.contains("jamais"));
        expect("leurres comptés", WakeDecision.decoyCount() == 23);
    }

    private static void ringCases() {
        AudioRing ring = new AudioRing(8);
        ring.push(new short[] {1, 2, 3});
        expect("tampon : 3 échantillons", Arrays.equals(ring.tail(10), new short[] {1, 2, 3}));
        ring.push(new short[] {4, 5, 6, 7, 8, 9});
        expect("tampon : écrasement des plus anciens", Arrays.equals(ring.tail(8), new short[] {2, 3, 4, 5, 6, 7, 8, 9}));
        expect("tampon : fin de 3", Arrays.equals(ring.tail(3), new short[] {7, 8, 9}));
        ring.clear();
        expect("tampon : vide après clear", ring.tail(5).length == 0);
    }

    private static void wavCases(String modelDir, String wavDir) throws Exception {
        File[] files = new File(wavDir).listFiles((d, n) -> n.endsWith(".wav") && n.contains("__"));
        Arrays.sort(files);
        List<String> voices = Arrays.asList("Hortense", "Zira");
        try (Model model = new Model(modelDir); WakeVerifier verifier = new WakeVerifier(model)) {
            System.out.println("grammaire : " + WakeDecision.grammarJson() + "   seuil " + WakeDecision.MIN_WAKE_CONFIDENCE);
            verifier.verify(new short[WINDOW]); // chauffe
            for (String voice : voices) {
                System.out.println("--- voix " + voice);
                for (File file : files) {
                    if (file.getName().startsWith(voice + "__")) {
                        check(verifier, wavDir, voice, file.getName().substring(voice.length() + 2).replace(".wav", ""));
                    }
                }
            }
        }
        System.out.printf(Locale.ROOT, "durée d'une vérification (1,6 s d'audio) : moyenne %d ms, max %d ms sur %d appels%n",
                totalMs / Math.max(1, calls), maxMs, calls);
    }

    private static void check(WakeVerifier verifier, String wavDir, String voice, String id) throws Exception {
        short[] audio = TranscriberCheck.readWav(Paths.get(wavDir, voice + "__" + id + ".wav"));
        if (id.startsWith("pos")) {
            int wordEnd = id.equals(LONG_POSITIVE) ? speechEnd(Paths.get(wavDir, voice + "__" + SHORT_POSITIVE + ".wav")) : speechEnd(audio);
            // Le téléphone vérifie 320 ms après le déclenchement : la fenêtre finit 320 ms après la fin du mot.
            double conf = timed(verifier, window(audio, wordEnd + POST_TRIGGER, WINDOW));
            boolean accepted = WakeDecision.accepts(conf);
            expect(String.format(Locale.ROOT, "%-24s positif  conf %.3f  %s", id, conf, accepted ? "accepté" : "rejeté"), accepted);
        } else {
            double max = 0;
            int ends = 0;
            for (int end = Math.min(audio.length, STEP); ; end += STEP) {
                max = Math.max(max, timed(verifier, window(audio, Math.min(end, audio.length), WINDOW)));
                ends++;
                if (end >= audio.length) {
                    break;
                }
            }
            boolean rejected = !WakeDecision.accepts(max);
            expect(String.format(Locale.ROOT, "%-24s négatif  conf max %.3f sur %d fenêtres  %s", id, max, ends,
                    rejected ? "rejeté" : "ACCEPTÉ"), rejected);
        }
    }

    private static double timed(WakeVerifier verifier, short[] window) {
        long t0 = System.nanoTime();
        double conf = verifier.verify(window);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        totalMs += ms;
        maxMs = Math.max(maxMs, ms);
        calls++;
        return conf;
    }

    /**
     * Les {@code length} échantillons qui finissent à {@code end} (complétés de silence avant et après le signal), plus un
     * bruit gaussien d'écart type {@code -Dnoise} (graine tirée de {@code end} : même résultat d'un passage à l'autre).
     */
    static short[] window(short[] audio, int end, int length) {
        short[] out = new short[length];
        int from = end - length;
        java.util.Random random = new java.util.Random(end);
        for (int i = 0; i < length; i++) {
            int src = from + i;
            double value = (src >= 0 && src < audio.length ? audio[src] : 0) + (NOISE > 0 ? random.nextGaussian() * NOISE : 0);
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(value)));
        }
        return out;
    }

    /** Banc du mode hey sur WAV de synthèse (voir l'en-tête). */
    private static final class HeyBench {
        private int posOk;
        private int posTotal;
        private int negOk;
        private int negTotal;
        private int negWindows;
        private int infoOk;
        private int infoTotal;
        private long totalMs;
        private long maxMs;
        private int calls;
        private final boolean phrase;
        private final java.util.Map<String, int[]> negByClass = new java.util.TreeMap<>();

        HeyBench(boolean phrase) {
            this.phrase = phrase;
        }

        static void run(String modelDir, String wavDir, boolean phrase) throws Exception {
            File[] files = new File(wavDir).listFiles((d, n) -> n.endsWith(".wav") && n.contains("__"));
            if (files == null || files.length == 0) {
                expect("banc Hey Jarvis : WAV trouvés dans " + wavDir, false);
                return;
            }
            Arrays.sort(files);
            HeyBench bench = new HeyBench(phrase);
            try (Model model = new Model(modelDir);
                    WakeVerifier verifier = phrase
                            ? new WakeVerifier(model, WakeDecision.Mode.HEY, WakeName.DEFAULT, true)
                            : new WakeVerifier(model, WakeDecision.Mode.HEY)) {
                System.out.println("grammaire hey : " + WakeDecision.grammarJson(WakeDecision.Mode.HEY));
                System.out.println("règle : " + verifier.rule());
                System.out.printf(Locale.ROOT, "fenêtre %d ms, bruit %d%n", verifier.windowSamples() * 1000 / RATE, NOISE);
                for (File file : files) {
                    bench.check(verifier, file);
                }
            }
            bench.report();
        }

        private void check(WakeVerifier verifier, File file) throws Exception {
            String name = file.getName().replace(".wav", "");
            String id = name.substring(name.indexOf("__") + 2);
            short[] audio = TranscriberCheck.readWav(file.toPath());
            if (id.startsWith("neg")) {
                negative(verifier, name, audio);
            } else {
                positive(verifier, name, audio, id.startsWith("pos"));
            }
        }

        /** Fin de « jarvis » dans le fichier (reconnu sur le fichier entier entouré de silence) ; -1 si absent. */
        private static int wakeEnd(WakeVerifier verifier, short[] audio) {
            short[] padded = new short[audio.length + 2 * HEY_PAD];
            System.arraycopy(audio, 0, padded, HEY_PAD, audio.length);
            for (WakeDecision.Word word : verifier.recognize(padded)) {
                if (WakeDecision.WAKE_WORD.equals(word.text)) {
                    return (int) Math.round(word.end * RATE) - HEY_PAD;
                }
            }
            return -1;
        }

        private void positive(WakeVerifier verifier, String name, short[] audio, boolean counted) {
            int end = wakeEnd(verifier, audio);
            WakeVerifier.Outcome nominal = end < 0 ? null : timed(verifier, window(audio, end + POST_TRIGGER, RATE * 2));
            boolean ok = nominal != null && nominal.accepted;
            String shifts = end < 0 ? "" : String.format(" (±160 ms : %s / %s)",
                    yes(timed(verifier, window(audio, end + POST_TRIGGER - HEY_SHIFT, RATE * 2))),
                    yes(timed(verifier, window(audio, end + POST_TRIGGER + HEY_SHIFT, RATE * 2))));
            String detail = nominal == null ? "jarvis introuvable" : nominal.other;
            if (phrase && nominal != null) {
                detail += "  " + firstWordTiming(verifier, window(audio, end + POST_TRIGGER, RATE * 2));
            }
            if (counted) {
                posTotal++;
                posOk += ok ? 1 : 0;
                expect(String.format("%-34s positif %s%s  %s", name, ok ? "accepté" : "REJETÉ", shifts, detail), ok);
            } else {
                infoTotal++;
                infoOk += ok ? 1 : 0;
                System.out.printf("%-34s informatif %s%s  %s%n", name, ok ? "accepté" : "rejeté", shifts, detail);
            }
        }

        private void negative(WakeVerifier verifier, String name, short[] audio) {
            int accepted = 0;
            int windows = 0;
            String example = "";
            for (int end = BLOCK; end <= audio.length + HEY_TAIL; end += BLOCK) {
                WakeVerifier.Outcome outcome = timed(verifier, window(audio, end, RATE * 2));
                windows++;
                if (outcome.accepted) {
                    accepted++;
                    if (example.isEmpty()) {
                        example = String.format(Locale.ROOT, " ex. fin %.2f s : %s", (double) end / RATE, outcome.other);
                    }
                }
            }
            negTotal++;
            negWindows += windows;
            negOk += accepted == 0 ? 1 : 0;
            String line = String.format("%-34s négatif %s (%d/%d fenêtres acceptées)%s", name,
                    accepted == 0 ? "refusé" : "ACCEPTÉ", accepted, windows, example);
            if (phrase) {
                String id = name.substring(name.indexOf("__") + 2);
                String kind = id.substring(0, id.lastIndexOf('-'));
                int[] counts = negByClass.computeIfAbsent(kind, k -> new int[3]);
                counts[0]++;
                counts[1] += accepted > 0 ? 1 : 0;
                counts[2] += accepted;
                System.out.println(line); // informatif : la règle formule accepte le nom seul par conception
            } else {
                expect(line, accepted == 0);
            }
        }

        /** Classe, confiance et début du 1er mot, et début du son (premier bloc audible) dans la fenêtre. */
        private static String firstWordTiming(WakeVerifier verifier, short[] window) {
            List<WakeDecision.Word> words = WakeDecision.heardWords(verifier.recognize(window));
            int onset = 0;
            while (onset < window.length && Math.abs(window[onset]) < SILENCE_LEVEL) {
                onset++;
            }
            String first = words.isEmpty() ? "rien" : String.format(Locale.ROOT, "%s %.2f-%.2f s",
                    PhraseRule.classOf(words.get(0).text, WakeName.DEFAULT), words.get(0).start, words.get(0).end);
            return String.format(Locale.ROOT, "[1er mot %s, son dès %.2f s]", first, (double) onset / RATE);
        }

        private WakeVerifier.Outcome timed(WakeVerifier verifier, short[] window) {
            long t0 = System.nanoTime();
            WakeVerifier.Outcome outcome = verifier.verifyDetailed(window);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            totalMs += ms;
            maxMs = Math.max(maxMs, ms);
            calls++;
            return outcome;
        }

        private static String yes(WakeVerifier.Outcome outcome) {
            return outcome.accepted ? "oui" : "non";
        }

        private void report() {
            System.out.printf(Locale.ROOT, "banc Hey Jarvis (bruit %d) : positifs acceptés %d/%d, négatifs refusés %d/%d "
                    + "(%d fenêtres), informatifs acceptés %d/%d ; vérification de 2 s : moyenne %d ms, max %d ms%n",
                    NOISE, posOk, posTotal, negOk, negTotal, negWindows, infoOk, infoTotal,
                    totalMs / Math.max(1, calls), maxMs);
            if (phrase) {
                System.out.println("négatifs acceptés par classe (règle formule) : fichiers acceptés / fichiers, fenêtres acceptées");
                for (java.util.Map.Entry<String, int[]> e : negByClass.entrySet()) {
                    System.out.printf("  %-20s %d/%d fichiers, %d fenêtres%n", e.getKey(), e.getValue()[1],
                            e.getValue()[0], e.getValue()[2]);
                }
            }
            expect("banc Hey Jarvis : des positifs et des négatifs", posTotal > 0 && negTotal > 0);
        }
    }

    /** Dernier échantillon audible d'un WAV (fin du mot). */
    private static int speechEnd(java.nio.file.Path path) throws Exception {
        return speechEnd(TranscriberCheck.readWav(path));
    }

    private static int speechEnd(short[] audio) {
        int end = audio.length;
        while (end > 0 && Math.abs(audio[end - 1]) < SILENCE_LEVEL) {
            end--;
        }
        return end;
    }
}
