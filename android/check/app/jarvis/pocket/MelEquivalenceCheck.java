package app.jarvis.pocket;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Banc d'essai PC AVEC modèles (hors APK) : compare l'ancien modèle melspectrogram.onnx (boîte noire, exécuté seulement,
 * via {@link MelModel}, lu dans tools/spectre-reference ; les deux autres modèles dans android/assets/wake) et
 * {@link MelSpectrum}, après la mise à l'échelle x/10+2, puis mesure le temps par bloc de 1760, puis lance {@link MelDetectorCheck}.
 * L'entrée réelle du détecteur est toujours de l'int16 : le critère (écart absolu max ≤ 0,001 sur chaque trame et chaque
 * bande) porte sur des signaux arrondis et bornés int16, avec la décision ci-dessous. Les mêmes signaux en flottant non
 * quantifié sont affichés à titre d'information, sans effet sur le code de sortie. Code 1 si un critère n'est pas tenu.
 *
 * <p>DÉCISION DE L'ORCHESTRATEUR (critère des signaux synthétiques) : le seuil 0,001 s'applique à toute cellule située à
 * MOINS de {@link #DEEP_DB} dB sous la puissance totale de sa trame (cellule lue dans la sortie de l'ANCIEN modèle).
 * Au-delà (profondeur ≥ 130 dB) c'est le bruit d'arrondi float32 de l'ancien modèle lui-même : borne
 * {@link #DEEP_LIMIT}, comptée et affichée à part. RAISON : un vrai micro 16 bits a un bruit propre qui dépasse
 * ±10 LSB à pleine échelle (rapport signal/bruit d'environ 65 dB) ; seuls des sinus mathématiquement parfaits et
 * périodiques descendent sous ce plancher. ±1 LSB, lui, NE suffit PAS à pleine échelle (mesuré : 2,9e-3 vers 140 dB
 * pour le sinus 7000 Hz d'amplitude 30000). PREUVE (assertions, 0,001 sur TOUTES les cellules, toute profondeur, 5
 * graines chacune) : sinus 7000 Hz amplitude 100 avec ±1 LSB, amplitude 10000 avec ±1 LSB, amplitude 30000 avec ±10
 * LSB ; il en va de même pour les WAV donnés en argument. Information : amplitude 30000 avec ±1 LSB (borne large
 * {@link #WIDE_LIMIT}). RÉFÉRENCE EXACTE ({@link MelExactReference}, DFT naïve en double) sur le sinus 7000 Hz
 * d'amplitude 30000 : MelSpectrum à moins de {@link #EXACT_LIMIT} de l'exact (échelle x/10+2) ; l'écart de l'ancien
 * modèle à l'exact est affiché, pour prouver que c'est lui qui porte le bruit d'arrondi.
 *
 * <p>Mutation : avec -Dmel.shift=0.002 (échelle x/10+2), la sortie Java est décalée de cette valeur (sur UNE seule bande
 * avec -Dmel.band=N) et seul un petit jeu de signaux est comparé ; le banc doit alors rendre 1 (tests/test_spectre_java.py).
 * usage : MelEquivalenceCheck <dossier modèles> [fichier.wav]...
 */
public final class MelEquivalenceCheck {
    private static final double LIMIT = 0.001;
    /** Profondeur (dB sous la puissance totale de la trame) à partir de laquelle la borne passe à {@link #DEEP_LIMIT}. */
    private static final double DEEP_DB = 130.0;
    private static final double DEEP_LIMIT = 0.05;
    /** Borne large de la cellule d'information (30000 avec ±1 LSB). */
    private static final double WIDE_LIMIT = 0.05;
    /** Borne de MelSpectrum contre la référence exacte (échelle x/10+2). */
    private static final double EXACT_LIMIT = 1e-4;
    /** SPLIT : 0,001 sous 130 dB, 0,05 au-delà (à part) ; FLAT : 0,001 partout ; WIDE : 0,05 partout ; INFO : affichage seul. */
    private enum Rule { SPLIT, FLAT, WIDE, INFO }

    /** Cellules de la preuve : amplitude, bruit en LSB, règle (assertion 0,001 ou borne large 0,05 affichée). */
    private static final Object[][] PROOF = {{100.0, 1, Rule.FLAT}, {10000.0, 1, Rule.FLAT}, {30000.0, 10, Rule.FLAT},
            {30000.0, 1, Rule.WIDE}};

    private static final String[] MUTATION_SIGNALS = {"pseudo-vocal", "bruit-blanc-pm1000", "sinus1000Hz-a30000"};
    private static final int[] LENGTHS = {1760, 1280, 16000, 64000};
    private static final int WORST_SHOWN = 12;

    /** Résultat d'une comparaison signal × longueur. */
    private record Result(String name, int length, int cells, double max, double p999, double mean, int frame, int band,
                          float oldValue, float newValue, double maxRaw, int over, double depth, int deepCells,
                          double deepMax, int deepOver) {
    }

    private MelModel model;
    /** Décalage de mutation de la sortie Java (0 hors mode mutation) et sa bande (-1 : toutes). */
    private double shift;
    private int shiftBand = -1;
    private final MelSpectrum spectrum = new MelSpectrum();
    /** Par tranche de 10 dB de « niveau de la trame − niveau de la cellule » : cellules, hors critère, écart max. */
    private static final int DYN_BINS = 30;
    private final long[] dynCount = new long[DYN_BINS];
    private final long[] dynOver = new long[DYN_BINS];
    private final double[] dynMax = new double[DYN_BINS];
    private final double[] hann = new double[400];

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage : MelEquivalenceCheck <dossier référence> <dossier modèles> [fichier.wav]...");
            System.exit(2);
        }
        Locale.setDefault(Locale.ROOT);
        System.exit(new MelEquivalenceCheck().run(Paths.get(args[0]), Paths.get(args[1]), Arrays.copyOfRange(args, 2, args.length)));
    }

    private int run(Path reference, Path models, String[] wavs) throws Exception {
        for (int i = 0; i < hann.length; i++) {
            hann[i] = 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / hann.length);
        }
        String mutation = System.getProperty("mel.shift");
        shift = mutation == null ? 0 : Double.parseDouble(mutation);
        shiftBand = Integer.getInteger("mel.band", -1);
        model = new MelModel(Files.readAllBytes(reference.resolve("melspectrogram.onnx")));
        try {
            if (mutation != null) {
                return mutation();
            }
            List<float[]> speeches = new ArrayList<>();
            List<String> speechNames = new ArrayList<>();
            for (String wav : wavs) {
                float[] speech = readOrNull(wav);
                if (speech != null) {
                    speeches.add(MelTestSignals.quantize(speech));
                    speechNames.add("wav:" + new File(wav).getName());
                }
            }
            List<Result> results = new ArrayList<>();
            for (MelTestSignals.Named signal : MelTestSignals.all()) {
                for (int length : LENGTHS) {
                    results.add(compare(signal.name(), signal.maker().make(length), Rule.SPLIT));
                }
            }
            int status = report("== Trames (x/10+2), signaux int16 : ancien modèle contre MelSpectrum (CRITÈRE : 0,001 sous 130 dB, 0,05 au-delà) ==",
                    results, Rule.SPLIT);
            for (Object[] cell : PROOF) {
                double amp = (double) cell[0];
                int lsb = (int) cell[1];
                Rule rule = (Rule) cell[2];
                List<Result> proof = new ArrayList<>();
                for (MelTestSignals.Named signal : MelTestSignals.sinesWithLsbNoise(amp, lsb)) {
                    for (int length : LENGTHS) {
                        proof.add(compare(signal.name(), signal.maker().make(length), rule));
                    }
                }
                String title = rule == Rule.WIDE
                        ? "== INFORMATION : sinus 7000 Hz amplitude " + (int) amp + " + bruit ±" + lsb + " LSB, " + MelTestSignals.SEEDS
                        + " graines : 0,001 NON exigé (raison ci-dessus), seule la borne large " + WIDE_LIMIT + " est vérifiée =="
                        : "== PREUVE : sinus 7000 Hz amplitude " + (int) amp + " + bruit ±" + lsb + " LSB, " + MelTestSignals.SEEDS
                        + " graines : 0,001 sur TOUTES les cellules, sans exception de profondeur ==";
                status |= report(title,
                        proof, rule);
            }
            status |= exactReference();
            List<Result> speech = new ArrayList<>();
            for (int i = 0; i < speeches.size(); i++) {
                speech.add(compare(speechNames.get(i), speeches.get(i), Rule.FLAT));
            }
            status |= report("== WAV donnés en argument : 0,001 sur TOUTES les cellules, sans exception de profondeur ==", speech, Rule.FLAT);
            printDepthTable();
            List<Result> info = new ArrayList<>();
            for (MelTestSignals.Named signal : MelTestSignals.floats()) {
                for (int length : LENGTHS) {
                    info.add(compare(signal.name(), signal.maker().make(length), Rule.INFO));
                }
            }
            report("== Information : mêmes signaux en flottant NON quantifié (impossible en entrée réelle ; sans effet sur le code de sortie) ==",
                    info, Rule.INFO);
            timing();
            int chain = MelDetectorCheck.run(reference, models, wavs);
            System.out.println("MelEquivalenceCheck : trames " + (status == 0 ? "critère tenu" : "CRITÈRE NON TENU")
                    + ", détecteur " + (chain == 0 ? "critères tenus" : "CRITÈRES NON TENUS"));
            return status | chain;
        } finally {
            model.close();
        }
    }

    /** Mode mutation : sortie Java décalée de {@link #shift}, petit jeu de signaux, rend 1 si le critère le voit. */
    private int mutation() throws Exception {
        System.out.println("== MUTATION : sortie Java décalée de " + shift + " (échelle x/10+2) ==");
        List<Result> results = new ArrayList<>();
        for (MelTestSignals.Named signal : MelTestSignals.all()) {
            if (Arrays.asList(MUTATION_SIGNALS).contains(signal.name())) {
                results.add(compare(signal.name(), signal.maker().make(LENGTHS[0]), Rule.SPLIT));
            }
        }
        int status = report("== Trames : ancien modèle contre MelSpectrum décalé ==", results, Rule.SPLIT);
        System.out.println("MelEquivalenceCheck (mutation) : " + (status == 0 ? "NON REFUSÉ" : "refusé (code 1)"));
        return status;
    }

    /** WAV lisible (mono 16 bits, ramené à 16 kHz) et d'au moins 512 échantillons, sinon message et null (jamais en silence). */
    private static float[] readOrNull(String wav) {
        try {
            float[] x = MelTestSignals.readWav(Paths.get(wav));
            if (x.length >= MelSpectrum.FRAME) {
                return x;
            }
            System.out.println("WAV ignoré (trop court) : " + wav);
        } catch (java.io.IOException e) {
            System.out.println("WAV ignoré : " + e.getMessage());
        }
        return null;
    }

    // ---- ancien modèle

    /** dB bruts de l'ancien modèle. */
    private float[][] oldRaw(float[] x) throws Exception {
        return model.frames(x.clone());
    }

    private static float[][] scale(float[][] raw) {
        float[][] out = new float[raw.length][];
        for (int r = 0; r < raw.length; r++) {
            out[r] = new float[raw[r].length];
            for (int b = 0; b < raw[r].length; b++) {
                out[r][b] = raw[r][b] / 10f + 2f;
            }
        }
        return out;
    }

    // ---- comparaison des trames

    private Result compare(String name, float[] x, Rule rule) throws Exception {
        float[][] oldRaw = oldRaw(x);
        float[][] newRaw = spectrum.frames(x, x.length);
        if (oldRaw.length != newRaw.length) {
            throw new IllegalStateException(name + " : " + oldRaw.length + " trames (modèle) contre " + newRaw.length);
        }
        float[][] oldScaled = scale(oldRaw);
        float[][] newScaled = scale(newRaw);
        double[] diffs = new double[oldRaw.length * MelSpectrum.BANDS];
        int n = 0;
        double max = 0;
        double sum = 0;
        double maxRaw = 0;
        int over = 0;
        int worstFrame = 0;
        int worstBand = 0;
        double worstDepth = 0;
        int deepCells = 0;
        int deepOver = 0;
        double deepMax = 0;
        for (int r = 0; r < oldRaw.length; r++) {
            // niveau total de la trame (Parseval : 512 · Σ (fenêtre · x)²), pour situer chaque cellule sous le pic
            double energy = 0;
            for (int i = 0; i < hann.length; i++) {
                double v = hann[i] * x[r * MelSpectrum.HOP + 56 + i];
                energy += v * v;
            }
            double frameDb = 10.0 * Math.log10(Math.max(512.0 * energy, 1e-10));
            for (int b = 0; b < MelSpectrum.BANDS; b++) {
                newScaled[r][b] += shiftBand < 0 || shiftBand == b ? shift : 0; // mutation (0 hors mode mutation)
                double d = Math.abs((double) oldScaled[r][b] - newScaled[r][b]);
                double depth = frameDb - oldRaw[r][b]; // lue dans la sortie de l'ANCIEN modèle (décision orchestrateur)
                maxRaw = Math.max(maxRaw, Math.abs((double) oldRaw[r][b] - newRaw[r][b]));
                if (rule != Rule.INFO && rule != Rule.WIDE) {
                    int bin = (int) Math.max(0, Math.min(DYN_BINS - 1, Math.floor(depth / 10.0)));
                    dynCount[bin]++;
                    dynOver[bin] += d > LIMIT ? 1 : 0;
                    dynMax[bin] = Math.max(dynMax[bin], d);
                }
                if (rule == Rule.SPLIT && depth >= DEEP_DB) {
                    deepCells++;
                    deepOver += d > DEEP_LIMIT ? 1 : 0;
                    deepMax = Math.max(deepMax, d);
                    continue;
                }
                diffs[n++] = d;
                sum += d;
                over += d > LIMIT ? 1 : 0;
                if (d >= max) {
                    max = d;
                    worstFrame = r;
                    worstBand = b;
                    worstDepth = depth;
                }
            }
        }
        double p999 = 0;
        if (n > 0) {
            Arrays.sort(diffs, 0, n);
            p999 = diffs[Math.max(0, (int) Math.ceil(0.999 * n) - 1)];
        }
        return new Result(name, x.length, n, max, p999, n == 0 ? 0 : sum / n, worstFrame, worstBand,
                oldScaled[worstFrame][worstBand], newScaled[worstFrame][worstBand], maxRaw, over, worstDepth,
                deepCells, deepMax, deepOver);
    }

    /** Affiche un tableau de résultats ; code 1 si la règle n'est pas tenue (0 pour INFO : jamais d'effet sur le code). */
    private int report(String title, List<Result> results, Rule rule) {
        if (results.isEmpty()) {
            return 0;
        }
        System.out.println(title);
        double limit = rule == Rule.WIDE ? WIDE_LIMIT : LIMIT;
        System.out.printf("%-30s %6s %10s %10s %10s %10s%n", "signal", "n", "max", "p99.9", "moyen", "max dB brut");
        double globalMax = 0;
        long cells = 0;
        double sumOfMeans = 0;
        long deepCells = 0;
        long deepOver = 0;
        double deepMax = 0;
        for (Result r : results) {
            String mark = r.max() > limit ? (rule == Rule.INFO ? "  (hors 0,001, information)" : "  <-- HORS CRITÈRE") : "";
            String deep = r.deepCells() == 0 ? "" : String.format("  [≥ %.0f dB : %d cellules, max %.2e%s]", DEEP_DB,
                    r.deepCells(), r.deepMax(), r.deepOver() > 0 ? " <-- HORS BORNE" : "");
            System.out.printf("%-30s %6d %10.2e %10.2e %10.2e %10.2e%s%s%n", r.name(), r.length(), r.max(), r.p999(),
                    r.mean(), r.maxRaw(), mark, deep);
            globalMax = Math.max(globalMax, r.max());
            cells += r.cells();
            sumOfMeans += r.mean() * r.cells();
            deepCells += r.deepCells();
            deepOver += r.deepOver();
            deepMax = Math.max(deepMax, r.deepMax());
        }
        System.out.printf("Cas : %d, cellules%s : %d, écart max global : %.3e, moyen global : %.3e%n", results.size(),
                rule == Rule.SPLIT ? String.format(" sous %.0f dB", DEEP_DB) : "", cells, globalMax,
                cells == 0 ? 0 : sumOfMeans / cells);
        List<Result> sorted = new ArrayList<>(results);
        sorted.sort((a, b) -> Double.compare(b.max(), a.max()));
        System.out.println("Pires cas :");
        for (int i = 0; i < Math.min(WORST_SHOWN, sorted.size()); i++) {
            Result r = sorted.get(i);
            System.out.printf("  %-28s n=%-6d trame %d bande %d : ancien %.7f, neuf %.7f, écart %.3e, cellules > %.3f : %d, profondeur %.0f dB sous la trame%n",
                    r.name(), r.length(), r.frame(), r.band(), r.oldValue(), r.newValue(), r.max(), limit, r.over(), r.depth());
        }
        if (rule == Rule.INFO) {
            System.out.println("Information : " + (globalMax <= LIMIT ? "tout tient aussi en flottant."
                    : "écart max " + globalMax + " (fuite sous la quantification int16, hors entrée réelle)."));
            return 0;
        }
        boolean ok = globalMax <= limit && deepOver == 0;
        if (rule == Rule.SPLIT) {
            System.out.printf("Cellules ≥ %.0f dB sous leur trame (bruit d'arrondi float32 de l'ancien modèle), à part : %d, écart max %.3e, au-dessus de %.2f : %d%n",
                    DEEP_DB, deepCells, deepMax, DEEP_LIMIT, deepOver);
        }
        System.out.println(ok ? "CRITÈRE TENU : écart max ≤ " + limit + (rule == Rule.SPLIT ? " sous " + DEEP_DB + " dB, ≤ " + DEEP_LIMIT + " au-delà" : " sur TOUTES les cellules, sans exception de profondeur")
                : "CRITÈRE NON TENU : écart max " + globalMax + " > " + limit + " ou " + deepOver + " cellule(s) profonde(s) > " + DEEP_LIMIT);
        return ok ? 0 : 1;
    }

    /**
     * Référence exacte (DFT naïve en double) sur le sinus 7000 Hz d'amplitude 30000 (arrondi int16, mêmes longueurs) :
     * ASSERTION MelSpectrum à moins de {@link #EXACT_LIMIT} de l'exact (échelle x/10+2, après coupure à 80 dB) ;
     * l'écart de l'ancien modèle à l'exact est AFFICHÉ (sans effet sur le code de sortie). Code 1 si non tenu.
     */
    private int exactReference() throws Exception {
        MelExactReference exactBench = new MelExactReference(spectrum);
        System.out.println("== RÉFÉRENCE EXACTE : sinus7000Hz-a30000 (int16), DFT naïve en double, même banc de filtres, même coupure ==");
        System.out.printf("%6s %8s %12s %12s %10s %12s %12s%n", "n", "cellules", "MelSpectrum", "ancien", "ancien>1e-4", "ancien ≥130", "ancien prof.");
        double worstNew = 0;
        double worstOld = 0;
        for (int length : LENGTHS) {
            float[] x = MelTestSignals.quantize(MelTestSignals.sine(length, 7000, 30000));
            MelExactReference.Frames exact = exactBench.frames(x);
            MelExactReference.Gap java = MelExactReference.gap(scale(spectrum.frames(x, x.length)), exact, EXACT_LIMIT, DEEP_DB);
            MelExactReference.Gap old = MelExactReference.gap(scale(oldRaw(x)), exact, EXACT_LIMIT, DEEP_DB);
            System.out.printf("%6d %8d %12.3e %12.3e %10d %12.3e %9.0f dB%n", length, java.cells(), java.max(), old.max(),
                    old.over(), old.deepMax(), old.depth());
            worstNew = Math.max(worstNew, java.max());
            worstOld = Math.max(worstOld, old.max());
        }
        boolean ok = worstNew <= EXACT_LIMIT;
        System.out.printf("MelSpectrum à l'exact : écart max %.3e (borne %.0e) ; ancien modèle à l'exact : écart max %.3e (%s)%n",
                worstNew, EXACT_LIMIT, worstOld, worstOld > worstNew
                        ? "x" + String.format("%.0f", worstOld / Math.max(worstNew, 1e-30)) + " : l'ancien modèle porte le bruit d'arrondi"
                        : "NON : l'ancien modèle n'est pas plus loin de l'exact que MelSpectrum");
        System.out.println(ok ? "CRITÈRE TENU : MelSpectrum à moins de " + EXACT_LIMIT + " de l'exact"
                : "CRITÈRE NON TENU : MelSpectrum à " + worstNew + " de l'exact (> " + EXACT_LIMIT + ")");
        return ok ? 0 : 1;
    }

    private void printDepthTable() {
        System.out.println("Écart selon la profondeur de la cellule (ancien modèle) sous le niveau total de sa trame (dB) :");
        for (int i = 0; i < DYN_BINS; i++) {
            if (dynCount[i] > 0) {
                System.out.printf("  %3d à %3d dB : %7d cellules, %6d au-dessus de %.3f, écart max %.3e%n", i * 10, i * 10 + 10,
                        dynCount[i], dynOver[i], LIMIT, dynMax[i]);
            }
        }
    }

    // ---- temps

    private void timing() throws Exception {
        float[] block = MelTestSignals.white(1760, 1000, 5);
        int warm = 300;
        int runs = 2000;
        long[] oldNs = new long[runs];
        long[] newNs = new long[runs];
        double sink = 0;
        for (int i = 0; i < warm + runs; i++) {
            long t0 = System.nanoTime();
            float[][] a = scale(oldRaw(block));
            long t1 = System.nanoTime();
            float[][] b = scale(spectrum.frames(block, block.length));
            long t2 = System.nanoTime();
            sink += a[0][0] + b[0][0];
            if (i >= warm) {
                oldNs[i - warm] = t1 - t0;
                newNs[i - warm] = t2 - t1;
            }
        }
        System.out.println("== Temps par bloc de 1760 (après " + warm + " tours d'échauffement, " + runs
                + " mesures, 1 fil ONNX) ==");
        System.out.printf("ancien modèle : médiane %.1f µs, p95 %.1f µs%n", percentile(oldNs, 0.5), percentile(oldNs, 0.95));
        System.out.printf("MelSpectrum   : médiane %.1f µs, p95 %.1f µs%n", percentile(newNs, 0.5), percentile(newNs, 0.95));
        if (sink == 0.123456) {
            System.out.println();
        }
    }

    private static double percentile(long[] ns, double p) {
        long[] sorted = ns.clone();
        Arrays.sort(sorted);
        return sorted[Math.min(sorted.length - 1, (int) Math.ceil(p * sorted.length) - 1)] / 1000.0;
    }
}
