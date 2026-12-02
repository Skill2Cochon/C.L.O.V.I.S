package app.jarvis.pocket;

import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Banc PC (hors build.sh, hors APK) 1.57, lot 2 : essaie de PROUVER trois défauts reportés de la relecture 1.56 avec la
 * vraie classe {@link WakeVerifier} (donc {@link LevelLift}) et le Vosk de bureau, sur les WAV de
 * {@code tools/voiceprint-check/gen-wavs-faux-reveils.ps1} :
 * <ul>
 * <li>D1 : parole lointaine (1/15, 1/60, 1/150 de la voix de synthèse, bruit de pièce) en mode NOM (confiance seule) et en
 * mode formule : combien de phrases ordinaires (catégorie a, sans « Jarvis ») acceptées, avec et sans gain ;</li>
 * <li>D3 : un souffle amplifié devant « Jarvis » seul : un mot d'appel {@code [unk]} accepté alors que la mesure du « hey »
 * (condition f) aurait refusé ;</li>
 * <li>D5 : l'avance du son voisé sur le début du nom (« av ») d'un « Jarvis » seul, avec et sans gain : le gain pousse-t-il
 * l'avance dans la zone 80 à 450 ms (règle (i), seuil de confiance 0,80) ?</li>
 * </ul>
 * usage : FalseWakeProof &lt;dossier modèle Vosk&gt; &lt;dossier WAV&gt; [d1|d3|d5]. Aucun texte entendu dans la sortie.
 */
public final class FalseWakeProof {
    private static final int RATE = CommandTranscriber.SAMPLE_RATE;
    private static final int BLOCK = 1280;
    private static final int STEP = 4 * BLOCK;
    private static final int POST_TRIGGER = 4 * BLOCK;
    private static final int PAD = RATE / 2;

    private final Model model;
    private final WakeVerifier hey;
    private final WakeVerifier name;
    private final String heyGrammar = WakeDecision.grammarJson(WakeDecision.Mode.HEY, WakeName.DEFAULT);
    private final String nameGrammar = WakeDecision.grammarJson(WakeDecision.Mode.NAME, WakeName.DEFAULT);

    private FalseWakeProof(Model model) throws Exception {
        this.model = model;
        this.hey = new WakeVerifier(model, WakeDecision.Mode.HEY, WakeName.DEFAULT, true);
        this.name = new WakeVerifier(model, WakeDecision.Mode.NAME, WakeName.DEFAULT);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("usage : FalseWakeProof <dossier modèle Vosk> <dossier WAV> [d1|d3|d5]");
            System.exit(2);
        }
        File[] files = new File(args[1]).listFiles((d, n) -> n.endsWith(".wav") && n.contains("__"));
        if (files == null || files.length == 0) {
            System.out.println("aucun WAV dans " + args[1]);
            System.exit(2);
        }
        Arrays.sort(files);
        String which = args.length >= 3 ? args[2] : "all";
        try (Model model = new Model(args[0])) {
            FalseWakeProof proof = new FalseWakeProof(model);
            if (!"d3".equals(which) && !"d5".equals(which)) {
                proof.d1(files);
            }
            if (!"d1".equals(which) && !"d5".equals(which)) {
                proof.d3(files);
            }
            if (!"d1".equals(which) && !"d3".equals(which)) {
                proof.d5(files);
            }
            proof.hey.close();
            proof.name.close();
        }
    }

    // ---------------------------------------------------------------- D1
    private void d1(File[] files) throws Exception {
        int[] divisors = {15, 60, 150};
        System.out.println("## D1 : parole lointaine + bruit de pièce (sigma 10), phrases SANS Jarvis (catégorie a)");
        System.out.println("| Niveau | Mode | WAV | acceptés sans gain | acceptés avec gain | gain moyen |");
        System.out.println("|---|---|---|---|---|---|");
        for (int divisor : divisors) {
            int wavs = 0;
            int[][] hits = new int[2][2];   // [mode nom, mode formule][sans, avec]
            double gainSum = 0;
            int gainCount = 0;
            for (File file : files) {
                if (category(file) != 'a') {
                    continue;
                }
                short[] audio = addNoise(scale(TranscriberCheck.readWav(file.toPath()), divisor), 10, divisor);
                wavs++;
                boolean[][] hit = new boolean[2][2];
                int window = WakeDecision.Mode.NAME.verifySamples;
                for (int e = window; e <= audio.length + 2 * BLOCK; e += STEP) {
                    short[] w = window(audio, e, window);
                    gainSum += LevelLift.apply(w).gain;
                    gainCount++;
                    hit[0][0] |= nameAccepts(w, false);
                    hit[0][1] |= name.verifyDetailed(w).accepted;
                }
                for (int e = 2 * RATE; e <= audio.length + 2 * BLOCK; e += STEP) {
                    short[] w = window(audio, e, 2 * RATE);
                    hit[1][0] |= PhraseRule.evaluate(words(w, false), w, WakeName.DEFAULT).accepted();
                    hit[1][1] |= hey.verifyDetailed(w).accepted;
                }
                for (int m = 0; m < 2; m++) {
                    for (int s = 0; s < 2; s++) {
                        hits[m][s] += hit[m][s] ? 1 : 0;
                    }
                }
            }
            String[] modes = {"nom (confiance 0,70 seule)", "formule (production)"};
            for (int m = 0; m < 2; m++) {
                System.out.printf(Locale.ROOT, "| 1/%d | %s | %d | %d | %d | %.1f |%n", divisor, modes[m], wavs, hits[m][0],
                        hits[m][1], gainCount == 0 ? 0.0 : gainSum / gainCount);
            }
        }
    }

    // ---------------------------------------------------------------- D3
    private void d3(File[] files) throws Exception {
        System.out.println("%n## D3 : souffle / clic de bouche devant « Jarvis » seul (WAV b-01 et b-02, 2 débits)".replace("%n", "\n"));
        System.out.println("| Souffle (pic) | Voix | fenêtres | acceptées sans gain | acceptées avec gain | dont mot d'appel [unk] avec gain | dont f aurait refusé |");
        System.out.println("|---|---|---|---|---|---|---|");
        for (int breath : new int[] {0, 1500, 4000}) {
            for (int divisor : new int[] {1, 15}) {
                int windows = 0;
                int without = 0;
                int with = 0;
                int unk = 0;
                int bypass = 0;
                for (File file : files) {
                    String id = file.getName();
                    if (category(file) != 'b' || !(id.contains("b-01-") || id.contains("b-02-"))) {
                        continue;
                    }
                    short[] voice = scale(TranscriberCheck.readWav(file.toPath()), divisor);
                    short[] clip = withBreath(voice, breath, divisor);
                    for (int e = 2 * RATE; e <= clip.length + 2 * BLOCK; e += BLOCK) {
                        short[] w = window(clip, e, 2 * RATE);
                        windows++;
                        List<WakeDecision.Word> wordsWith = hey.recognize(w);
                        PhraseRule.Report rw = PhraseRule.evaluate(wordsWith, w, WakeName.DEFAULT);
                        PhraseRule.Report ro = PhraseRule.evaluate(words(w, false), w, WakeName.DEFAULT);
                        without += ro.accepted() ? 1 : 0;
                        with += rw.accepted() ? 1 : 0;
                        if (rw.accepted() && rw.nameIndex >= 1) {
                            List<WakeDecision.Word> heard = WakeDecision.heardWords(wordsWith);
                            boolean isUnk = "[unk]".equals(heard.get(rw.nameIndex - 1).text);
                            unk += isUnk ? 1 : 0;
                            HeyCue.Measure cue = HeyCue.measure(w, rw.nameStart, heard.get(rw.nameIndex).end,
                                    WakeDecision.floorRms(w));
                            bypass += isUnk && !HeyCue.heyHeard(cue, WakeName.DEFAULT) ? 1 : 0;
                        }
                    }
                }
                System.out.printf(Locale.ROOT, "| %d | 1/%d | %d | %d | %d | %d | %d |%n", breath, divisor, windows, without,
                        with, unk, bypass);
            }
        }
    }

    // ---------------------------------------------------------------- D5
    private void d5(File[] files) throws Exception {
        System.out.println("\n## D5 : avance du son voisé (av, ms) d'un « Jarvis » seul, fenêtre nominale, avec et sans gain");
        System.out.println("| Voix | WAV | av sans gain (min / médiane / max) | av avec gain (min / médiane / max) | av dans 80-450 ms sans / avec |"
                + " acceptés sans / avec |");
        System.out.println("|---|---|---|---|---|---|");
        for (char cat : new char[] {'b', 'c'}) {
            for (int divisor : new int[] {1, 5, 15, 60}) {
                List<Integer> without = new ArrayList<>();
                List<Integer> with = new ArrayList<>();
                int zoneWithout = 0;
                int zoneWith = 0;
                int accWithout = 0;
                int accWith = 0;
                int wavs = 0;
                for (File file : files) {
                    String id = file.getName();
                    boolean alone = cat == 'c' || id.contains("b-01-") || id.contains("b-02-") || id.contains("b-03-")
                            || id.contains("b-10-");   // c = « Hey Jarvis » (référence) ; b : « Jarvis » en tête de phrase
                    if (category(file) != cat || !alone || (cat == 'c' && !id.matches(".*c-0[1-4]-.*"))) {
                        continue;
                    }
                    short[] audio = scale(TranscriberCheck.readWav(file.toPath()), divisor);
                    int end = wakeEnd(scale(TranscriberCheck.readWav(file.toPath()), 1));
                    if (end < 0) {
                        continue;
                    }
                    wavs++;
                    short[] w = window(audio, end + POST_TRIGGER, 2 * RATE);
                    PhraseRule.Report ro = PhraseRule.evaluate(words(w, false), w, WakeName.DEFAULT);
                    PhraseRule.Report rw = PhraseRule.evaluate(hey.recognize(w), w, WakeName.DEFAULT);
                    int[] a = lead(ro);
                    int[] b = lead(rw);
                    if (a != null) {
                        without.add(a[0]);
                        zoneWithout += HeyCue.heyBeforeName(ro.cue) ? 1 : 0;
                    }
                    if (b != null) {
                        with.add(b[0]);
                        zoneWith += HeyCue.heyBeforeName(rw.cue) ? 1 : 0;
                    }
                    accWithout += ro.accepted() ? 1 : 0;
                    accWith += rw.accepted() ? 1 : 0;
                }
                System.out.printf(Locale.ROOT, "| %s 1/%d | %d | %s | %s | %d / %d | %d / %d |%n",
                        cat == 'b' ? "Jarvis seul" : "Hey Jarvis", divisor, wavs, spread(without), spread(with), zoneWithout,
                        zoneWith, accWithout, accWith);
            }
        }
    }

    private static int[] lead(PhraseRule.Report report) {
        return report.cue == null || !report.cue.measurable ? null : new int[] {report.cue.leadMs};
    }

    private static String spread(List<Integer> values) {
        if (values.isEmpty()) {
            return "-";
        }
        List<Integer> sorted = new ArrayList<>(values);
        sorted.sort(null);
        return sorted.get(0) + " / " + sorted.get(sorted.size() / 2) + " / " + sorted.get(sorted.size() - 1);
    }

    // ---------------------------------------------------------------- outils
    /** Mots de Vosk (même grammaire) sur l'audio tel quel (« sans gain ») ou mis à niveau par {@link LevelLift}. */
    private List<WakeDecision.Word> words(short[] win, boolean lift) {
        short[] heard = lift ? LevelLift.apply(win).audio : win;
        List<WakeDecision.Word> out = new ArrayList<>();
        try (Recognizer recognizer = new Recognizer(model, RATE, heyGrammar)) {
            recognizer.setWords(true);
            for (int from = 0; from < heard.length; from += BLOCK) {
                int count = Math.min(BLOCK, heard.length - from);
                if (recognizer.acceptWaveForm(Arrays.copyOfRange(heard, from, from + count), count)) {
                    WakeVerifier.parseWords(recognizer.getResult(), out);
                }
            }
            WakeVerifier.parseWords(recognizer.getFinalResult(), out);
        }
        return out;
    }

    /** Mode nom sans gain : même grammaire, même seuil, audio d'origine. */
    private boolean nameAccepts(short[] win, boolean lift) {
        short[] heard = lift ? LevelLift.apply(win).audio : win;
        List<String> words = new ArrayList<>();
        List<Double> confidences = new ArrayList<>();
        try (Recognizer recognizer = new Recognizer(model, RATE, nameGrammar)) {
            recognizer.setWords(true);
            for (int from = 0; from < heard.length; from += BLOCK) {
                int count = Math.min(BLOCK, heard.length - from);
                if (recognizer.acceptWaveForm(Arrays.copyOfRange(heard, from, from + count), count)) {
                    CommandTranscriber.wordConfidences(recognizer.getResult(), words, confidences);
                }
            }
            CommandTranscriber.wordConfidences(recognizer.getFinalResult(), words, confidences);
        }
        return WakeDecision.accepts(WakeDecision.wakeConfidence(words, confidences, WakeName.DEFAULT));
    }

    private int wakeEnd(short[] audio) {
        short[] padded = new short[audio.length + 2 * PAD];
        System.arraycopy(audio, 0, padded, PAD, audio.length);
        for (WakeDecision.Word word : words(padded, false)) {
            if (WakeDecision.WAKE_WORD.equals(word.text)) {
                return (int) Math.round(word.end * RATE) - PAD;
            }
        }
        return -1;
    }

    private static char category(File file) {
        String n = file.getName();
        return n.charAt(n.indexOf("__") + 2);
    }

    private static short[] scale(short[] audio, int divisor) {
        short[] out = new short[audio.length];
        for (int i = 0; i < audio.length; i++) {
            out[i] = (short) Math.round(audio[i] / (double) divisor);
        }
        return out;
    }

    private static short[] addNoise(short[] audio, double sigma, long seed) {
        Random random = new Random(seed);
        short[] out = new short[audio.length];
        for (int i = 0; i < audio.length; i++) {
            long v = Math.round(audio[i] + random.nextGaussian() * sigma);
            out[i] = (short) Math.max(-32768, Math.min(32767, v));
        }
        return out;
    }

    /** 0,7 s de calme, un souffle de 250 ms (bruit blanc passe-bas, pic {@code peak}/diviseur), 120 ms de calme, puis la voix. */
    private static short[] withBreath(short[] voice, int peak, int divisor) {
        int lead = RATE * 7 / 10;
        int breath = peak == 0 ? 0 : RATE / 4;
        int gap = peak == 0 ? RATE * 12 / 100 : RATE * 12 / 100;
        short[] out = new short[lead + breath + gap + voice.length];
        Random random = new Random(peak + 11L);
        double low = 0;
        for (int i = 0; i < breath; i++) {
            low = 0.6 * low + 0.4 * random.nextGaussian();
            double env = Math.sin(Math.PI * i / breath);
            out[lead + i] = (short) Math.round(low * env * peak / divisor / 2.5);
        }
        System.arraycopy(voice, 0, out, lead + breath + gap, voice.length);
        return out;
    }

    private static short[] window(short[] audio, int end, int size) {
        short[] out = new short[size];
        int from = end - size;
        for (int i = 0; i < size; i++) {
            int src = from + i;
            out[i] = src >= 0 && src < audio.length ? audio[src] : 0;
        }
        return out;
    }
}
