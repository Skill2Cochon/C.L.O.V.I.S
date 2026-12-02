package app.clovis.pocket;

import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Banc PC (hors build.sh, hors APK) : faux réveils de l'étage 2 AVEC et SANS le gain {@link LevelLift} (1.56).
 * usage : FalseWakeBench &lt;dossier modèle Vosk&gt; &lt;dossier WAV&gt;. WAV : {@code Hortense__<a|b|c>-NN-<débit>.wav}
 * ({@code tools/voiceprint-check/gen-wavs-faux-reveils.ps1}) ; a = phrases sans « Jarvis », b = « Jarvis » sans « Hey »,
 * c = « Hey Jarvis ». Trois niveaux par WAV (normal, 1/5, 1/15) et 5 bruits blancs (pic 150 à 600).
 * <p>
 * « Avec » = la vraie classe {@link WakeVerifier} (qui applique LevelLift). « Sans » = même reconnaissance Vosk (même
 * grammaire) et même règle, mais sur l'audio d'origine : réplique locale, sans toucher à {@code android/src}. La réplique
 * « avec » est comparée à la vraie classe sur un échantillon de fenêtres (désaccords affichés, attendu 0).
 * Fenêtres de 2 s ; positifs : fin de fenêtre 320 ms après la fin de « jarvis » (comme WakeVerifyCheck) ; négatifs :
 * toutes les fins de fenêtre au pas de 80 ms jusqu'à 400 ms après la fin du fichier. Aucun texte entendu dans la sortie.
 */
public final class FalseWakeBench implements AutoCloseable {
    private static final int RATE = CommandTranscriber.SAMPLE_RATE;
    private static final int BLOCK = 1280;
    private static final int WINDOW = RATE * 2;
    private static final int POST_TRIGGER = 4 * BLOCK;
    private static final int TAIL = 5 * BLOCK;
    private static final int PAD = RATE / 2;
    private static final int CHECK_EVERY = 6;
    private static final int[] DIVISORS = {1, 5, 15};
    private static final String[] LEVEL_NAMES = {"normal", "1/5", "1/15"};
    private static final int[] NOISE_PEAKS = {150, 250, 350, 450, 600};
    private static final int NOISE_SECONDS = 6;

    /** Compteurs d'une case du tableau (un mode, une catégorie, un niveau). */
    private static final class Cell {
        int wavs;
        int wavHits;
        int windows;
        int windowHits;
        int nominals;
        int nominalHits;
        double gainSum;
        int gainCount;

        String scan() {
            return String.format(Locale.ROOT, "%d/%d WAV (%d/%d fen.)", wavHits, wavs, windowHits, windows);
        }

        String nominal() {
            return String.format(Locale.ROOT, "%d/%d", nominalHits, nominals);
        }

        String gain() {
            return gainCount == 0 ? "-" : String.format(Locale.ROOT, "%.1f", gainSum / gainCount);
        }
    }

    private final Model model;
    private final WakeVerifier verifier;
    private final String grammar;
    private final boolean phraseRule;
    private int checked;
    private int mismatches;

    private FalseWakeBench(Model model, boolean phraseRule) throws Exception {
        this.model = model;
        this.phraseRule = phraseRule;
        this.verifier = new WakeVerifier(model, WakeDecision.Mode.HEY, WakeName.DEFAULT, phraseRule);
        this.grammar = WakeDecision.grammarJson(WakeDecision.Mode.HEY, WakeName.DEFAULT);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("usage : FalseWakeBench <dossier modèle Vosk> <dossier WAV>");
            System.exit(2);
        }
        File[] files = new File(args[1]).listFiles((d, n) -> n.endsWith(".wav") && n.contains("__"));
        if (files == null || files.length == 0) {
            System.out.println("aucun WAV dans " + args[1]);
            System.exit(2);
        }
        Arrays.sort(files);
        try (Model model = new Model(args[0])) {
            if (args.length >= 3 && "bas".equals(args[2])) {
                try (FalseWakeBench bench = new FalseWakeBench(model, true)) {
                    bench.lowCalls(files);
                }
                return;
            }
            for (boolean phrase : new boolean[] {true, false}) {
                try (FalseWakeBench bench = new FalseWakeBench(model, phrase)) {
                    bench.run(files);
                }
            }
        }
    }

    private void run(File[] files) throws Exception {
        Cell[][][] cells = new Cell[4][3][2]; // catégorie (a, b, c, bruit) x niveau x (sans, avec)
        for (Cell[][] cat : cells) {
            for (Cell[] level : cat) {
                level[0] = new Cell();
                level[1] = new Cell();
            }
        }
        int missingEnd = 0;
        for (File file : files) {
            String id = file.getName().replace(".wav", "");
            id = id.substring(id.indexOf("__") + 2);
            int cat = id.charAt(0) - 'a';
            short[] audio = TranscriberCheck.readWav(file.toPath());
            int end = cat == 0 ? -1 : wakeEnd(audio);
            missingEnd += cat != 0 && end < 0 ? 1 : 0;
            for (int l = 0; l < DIVISORS.length; l++) {
                measure(cells[cat][l], scale(audio, DIVISORS[l]), cat, end);
            }
        }
        for (int peak : NOISE_PEAKS) {
            measure(cells[3][0], whiteNoise(peak), 3, -1);
        }
        report(cells, missingEnd);
    }

    /** Option « bas » : appels « Hey Jarvis » (catégorie c) à des niveaux de plus en plus bas, fenêtre nominale seule. */
    private void lowCalls(File[] files) throws Exception {
        int[] divisors = {15, 30, 60, 120, 240};
        Cell[][] cells = new Cell[divisors.length][2];
        for (Cell[] pair : cells) {
            pair[0] = new Cell();
            pair[1] = new Cell();
        }
        for (File file : files) {
            String id = file.getName().replace(".wav", "");
            if (id.charAt(id.indexOf("__") + 2) != 'c') {
                continue;
            }
            short[] audio = TranscriberCheck.readWav(file.toPath());
            int end = wakeEnd(audio);
            for (int l = 0; l < divisors.length; l++) {
                boolean[] verdict = end < 0 ? new boolean[2] : decide(window(scale(audio, divisors[l]), end + POST_TRIGGER), cells[l]);
                for (int i = 0; i < 2; i++) {
                    cells[l][i].nominals++;
                    cells[l][i].nominalHits += verdict[i] ? 1 : 0;
                }
            }
        }
        System.out.println("| Niveau (diviseur) | Sans gain | Avec gain | Gain moyen (avec) |");
        System.out.println("|---|---|---|---|");
        for (int l = 0; l < divisors.length; l++) {
            System.out.printf(Locale.ROOT, "| 1/%d | %s | %s | %s |%n", divisors[l], cells[l][0].nominal(), cells[l][1].nominal(),
                    cells[l][1].gain());
        }
    }

    /** Une WAV à un niveau : remplit la case « sans » (index 0) et « avec » (index 1). */
    private void measure(Cell[] pair, short[] audio, int cat, int end) {
        for (Cell cell : pair) {
            cell.wavs++;
        }
        boolean[] hit = new boolean[2];
        for (int e = BLOCK; e <= audio.length + TAIL; e += BLOCK) {
            boolean[] verdict = decide(window(audio, e), pair);
            for (int i = 0; i < 2; i++) {
                pair[i].windows++;
                pair[i].windowHits += verdict[i] ? 1 : 0;
                hit[i] |= verdict[i];
            }
        }
        for (int i = 0; i < 2; i++) {
            pair[i].wavHits += hit[i] ? 1 : 0;
        }
        if (cat == 1 || cat == 2) {
            boolean[] nominal = end < 0 ? new boolean[2] : decide(window(audio, end + POST_TRIGGER), pair);
            for (int i = 0; i < 2; i++) {
                pair[i].nominals++;
                pair[i].nominalHits += nominal[i] ? 1 : 0;
            }
        }
    }

    /** {sans gain, avec gain} pour une fenêtre ; « avec » = vraie classe WakeVerifier. */
    private boolean[] decide(short[] win, Cell[] pair) {
        LevelLift.Result lift = LevelLift.apply(win);
        pair[1].gainSum += lift.gain;
        pair[1].gainCount++;
        boolean without = replica(win, false);
        boolean with = verifier.verifyDetailed(win).accepted;
        if (checked++ % CHECK_EVERY == 0 && replica(win, true) != with) {
            mismatches++;
        }
        return new boolean[] {without, with};
    }

    /** Même chemin que WakeVerifier.verifyHey, avec ou sans mise à niveau de l'audio donné à Vosk. */
    private boolean replica(short[] win, boolean lift) {
        short[] heard = lift ? LevelLift.apply(win).audio : win;
        List<WakeDecision.Word> words = new ArrayList<>();
        try (Recognizer recognizer = new Recognizer(model, RATE, grammar)) {
            recognizer.setWords(true);
            for (int from = 0; from < heard.length; from += BLOCK) {
                int count = Math.min(BLOCK, heard.length - from);
                short[] block = Arrays.copyOfRange(heard, from, from + count);
                if (recognizer.acceptWaveForm(block, count)) {
                    WakeVerifier.parseWords(recognizer.getResult(), words);
                }
            }
            WakeVerifier.parseWords(recognizer.getFinalResult(), words);
        }
        return phraseRule ? PhraseRule.evaluate(words, win, WakeName.DEFAULT).accepted()
                : WakeDecision.judgeHey(words, win, WakeName.DEFAULT).accepted;
    }

    /** Fin de « jarvis » dans le fichier (niveau normal, entouré de silence) ; -1 si absent. */
    private int wakeEnd(short[] audio) {
        short[] padded = new short[audio.length + 2 * PAD];
        System.arraycopy(audio, 0, padded, PAD, audio.length);
        for (WakeDecision.Word word : verifier.recognize(padded)) {
            if (WakeDecision.WAKE_WORD.equals(word.text)) {
                return (int) Math.round(word.end * RATE) - PAD;
            }
        }
        return -1;
    }

    private static short[] scale(short[] audio, int divisor) {
        short[] out = new short[audio.length];
        for (int i = 0; i < audio.length; i++) {
            out[i] = (short) Math.round(audio[i] / (double) divisor);
        }
        return out;
    }

    /** Bruit blanc gaussien (graine fixe) d'écart type pic/3, écrêté à ±pic. */
    private static short[] whiteNoise(int peak) {
        Random random = new Random(peak);
        short[] out = new short[RATE * NOISE_SECONDS];
        for (int i = 0; i < out.length; i++) {
            long v = Math.round(random.nextGaussian() * peak / 3.0);
            out[i] = (short) Math.max(-peak, Math.min(peak, v));
        }
        return out;
    }

    private static short[] window(short[] audio, int end) {
        short[] out = new short[WINDOW];
        int from = end - WINDOW;
        for (int i = 0; i < WINDOW; i++) {
            int src = from + i;
            out[i] = src >= 0 && src < audio.length ? audio[src] : 0;
        }
        return out;
    }

    private void report(Cell[][][] cells, int missingEnd) {
        System.out.printf(Locale.ROOT, "%n## Règle %s%n%n", phraseRule ? "formule (phrase)" : "hey");
        System.out.println("| Catégorie | Niveau | Sans gain | Avec gain | Nominal sans / avec | Gain moyen (avec) |");
        System.out.println("|---|---|---|---|---|---|");
        String[] names = {"a : sans Jarvis (acceptée = faux réveil)", "b : Jarvis sans Hey (acceptée = faux réveil)",
                "c : Hey Jarvis (acceptée = vrai appel)", "bruit blanc pic 150-600 (acceptée = faux réveil)"};
        for (int cat = 0; cat < 4; cat++) {
            for (int l = 0; l < (cat == 3 ? 1 : 3); l++) {
                Cell without = cells[cat][l][0];
                Cell with = cells[cat][l][1];
                String nominal = cat == 1 || cat == 2 ? without.nominal() + " / " + with.nominal() : "-";
                String level = cat == 3 ? "x5 clips" : LEVEL_NAMES[l];
                System.out.printf(Locale.ROOT, "| %s | %s | %s | %s | %s | %s |%n", names[cat], level, without.scan(),
                        with.scan(), nominal, with.gain());
            }
        }
        System.out.printf(Locale.ROOT, "%nContrôle réplique « avec » vs vraie classe : %d désaccord(s) sur %d fenêtres échantillonnées ;"
                + " « jarvis » introuvable (niveau normal) : %d WAV.%n", mismatches, checked / CHECK_EVERY + 1, missingEnd);
    }

    @Override
    public void close() {
        verifier.close();
    }
}
