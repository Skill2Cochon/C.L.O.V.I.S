package app.clovis.pocket;

import java.util.Arrays;

/**
 * Spectre mel en décibels, calculé depuis la définition publique (Java pur, sans Android ni ONNX) :
 * trames de 512 échantillons au pas de 160 (16 kHz, sans centrage), fenêtre de Hann périodique de 400 placée au
 * milieu de la trame (décalage 56), transformée de Fourier réelle, puissance |X|², 32 bandes triangulaires mel
 * (échelle de Slaney, 60 à 3800 Hz, aire normalisée à la manière de Slaney), 10·log10(max(x, 1e-10)), puis coupure
 * à 80 dB sous le maximum de TOUTE la sortie (elle dépend donc de la longueur de l'entrée).
 * Entrée à l'échelle int16 (non normalisée). La sortie est en dB BRUTS : la mise à l'échelle x/10+2 reste au détecteur.
 *
 * <p>Les tables (fenêtre, facteurs de la FFT, filtres) sont calculées une fois au constructeur. Les tampons de calcul
 * sont réutilisés d'un appel à l'autre : une instance n'est PAS thread-safe (une instance par fil, ou un verrou).
 * Les échantillons passés ne sont jamais modifiés.
 */
final class MelSpectrum {
    static final int SAMPLE_RATE = 16000;
    /** Taille de la FFT et longueur d'une trame. */
    static final int FRAME = 512;
    static final int HOP = 160;
    static final int BANDS = 32;
    /** Nombre de bins utiles d'une FFT réelle de 512. */
    static final int BINS = FRAME / 2 + 1;
    static final int WINDOW = 400;
    static final double MIN_HZ = 60.0;
    static final double MAX_HZ = 3800.0;
    /** Plancher de puissance avant le logarithme. */
    static final double FLOOR = 1e-10;
    /** Écart maximal sous le maximum de la sortie, en dB. */
    static final double TOP_DB = 80.0;

    private static final int HALF = FRAME / 2;
    private static final int WINDOW_OFFSET = (FRAME - WINDOW) / 2;
    // échelle de Slaney : linéaire jusqu'à 1000 Hz, puis logarithmique
    private static final double LINEAR_HZ = 200.0 / 3.0;
    private static final double BREAK_HZ = 1000.0;
    private static final double BREAK_MEL = BREAK_HZ / LINEAR_HZ;
    private static final double LOG_STEP = Math.log(6.4) / 27.0;

    /** Fenêtre de Hann sur les 400 échantillons utiles (le reste de la trame vaut zéro). */
    private final double[] window = new double[WINDOW];
    /** Facteurs de la FFT complexe de 256 points et de l'étape qui en tire la FFT réelle de 512. */
    private final double[] cos256 = new double[HALF / 2];
    private final double[] sin256 = new double[HALF / 2];
    private final double[] cos512 = new double[HALF + 1];
    private final double[] sin512 = new double[HALF + 1];
    private final int[] reversed = new int[HALF];
    /** Filtres mel creux : premier bin et poids (aire déjà normalisée) de chaque bande. */
    private final int[] bandStart = new int[BANDS];
    private final double[][] bandWeights = new double[BANDS][];

    // tampons réutilisés (d'où l'absence de thread-safety)
    private final double[] frame = new double[FRAME];
    private final double[] re = new double[BINS];
    private final double[] im = new double[BINS];
    private final double[] power = new double[BINS];
    private final double[] zr = new double[HALF];
    private final double[] zi = new double[HALF];

    MelSpectrum() {
        for (int i = 0; i < WINDOW; i++) {
            window[i] = 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / WINDOW);
        }
        for (int k = 0; k < cos256.length; k++) {
            double angle = 2.0 * Math.PI * k / HALF;
            cos256[k] = Math.cos(angle);
            sin256[k] = Math.sin(angle);
        }
        for (int k = 0; k <= HALF; k++) {
            double angle = 2.0 * Math.PI * k / FRAME;
            cos512[k] = Math.cos(angle);
            sin512[k] = Math.sin(angle);
        }
        int bits = Integer.numberOfTrailingZeros(HALF);
        for (int i = 0; i < HALF; i++) {
            reversed[i] = Integer.reverse(i) >>> (32 - bits);
        }
        buildFilters();
    }

    /** Nombre de trames pour {@code count} échantillons : (count − 512) / 160 + 1. */
    static int frameCount(int count) {
        if (count < FRAME) {
            throw new IllegalArgumentException("Il faut au moins " + FRAME + " échantillons (reçu " + count + ").");
        }
        return (count - FRAME) / HOP + 1;
    }

    /**
     * Trames en dB bruts (une ligne de 32 bandes par trame) pour les {@code count} premiers échantillons.
     *
     * @throws IllegalArgumentException si {@code samples} est nul, si {@code count} est sous 512 ou au-delà de la
     *                                  taille du tableau, ou si un échantillon n'est pas un nombre fini
     */
    float[][] frames(float[] samples, int count) {
        if (samples == null) {
            throw new IllegalArgumentException("Échantillons absents.");
        }
        if (count > samples.length) {
            throw new IllegalArgumentException("count (" + count + ") dépasse la taille du tableau (" + samples.length + ").");
        }
        int rows = frameCount(count);
        for (int i = 0; i < count; i++) {
            if (!Float.isFinite(samples[i])) {
                throw new IllegalArgumentException("Échantillon non fini à l'indice " + i + ".");
            }
        }
        float[][] out = new float[rows][BANDS];
        double peak = Double.NEGATIVE_INFINITY;
        for (int r = 0; r < rows; r++) {
            int start = r * HOP;
            for (int i = 0; i < WINDOW; i++) {
                frame[WINDOW_OFFSET + i] = samples[start + WINDOW_OFFSET + i] * window[i];
            }
            transform(frame, re, im);
            for (int k = 0; k < BINS; k++) {
                power[k] = re[k] * re[k] + im[k] * im[k];
            }
            float[] row = out[r];
            for (int b = 0; b < BANDS; b++) {
                double[] weights = bandWeights[b];
                int first = bandStart[b];
                double sum = 0.0;
                for (int j = 0; j < weights.length; j++) {
                    sum += weights[j] * power[first + j];
                }
                double db = 10.0 * Math.log10(Math.max(sum, FLOOR));
                row[b] = (float) db;
                peak = Math.max(peak, db);
            }
        }
        // coupure : jamais plus de 80 dB sous le maximum de toute la sortie
        float limit = (float) (peak - TOP_DB);
        for (float[] row : out) {
            for (int b = 0; b < BANDS; b++) {
                if (row[b] < limit) {
                    row[b] = limit;
                }
            }
        }
        return out;
    }

    /**
     * FFT réelle de 512 points en double : {@code input} (512 réels, non modifié) donne les bins 0 à 256 dans
     * {@code outRe} et {@code outIm} (au moins 257 cases). Une FFT complexe de 256 points sur les paires
     * (pair, impair) puis une étape de séparation. Utilise des tampons internes : pas thread-safe.
     */
    void transform(double[] input, double[] outRe, double[] outIm) {
        for (int n = 0; n < HALF; n++) {
            int target = reversed[n];
            zr[target] = input[2 * n];
            zi[target] = input[2 * n + 1];
        }
        for (int size = 2; size <= HALF; size <<= 1) {
            int half = size >> 1;
            int step = HALF / size;
            for (int base = 0; base < HALF; base += size) {
                for (int j = 0; j < half; j++) {
                    double wr = cos256[j * step];
                    double wi = -sin256[j * step];
                    int a = base + j;
                    int b = a + half;
                    double tr = zr[b] * wr - zi[b] * wi;
                    double ti = zr[b] * wi + zi[b] * wr;
                    zr[b] = zr[a] - tr;
                    zi[b] = zi[a] - ti;
                    zr[a] += tr;
                    zi[a] += ti;
                }
            }
        }
        for (int k = 0; k <= HALF; k++) {
            int p = k & (HALF - 1);
            int q = (HALF - k) & (HALF - 1);
            // partie paire : (Z[k] + conj Z[N/2-k]) / 2 ; partie impaire : (Z[k] - conj Z[N/2-k]) / 2i
            double er = 0.5 * (zr[p] + zr[q]);
            double ei = 0.5 * (zi[p] - zi[q]);
            double or = 0.5 * (zi[p] + zi[q]);
            double oi = -0.5 * (zr[p] - zr[q]);
            double wr = cos512[k];
            double wi = -sin512[k];
            outRe[k] = er + or * wr - oi * wi;
            outIm[k] = ei + or * wi + oi * wr;
        }
    }

    // ---- filtres mel

    private void buildFilters() {
        double low = hzToMel(MIN_HZ);
        double high = hzToMel(MAX_HZ);
        double[] edges = new double[BANDS + 2];
        for (int i = 0; i < edges.length; i++) {
            edges[i] = melToHz(low + (high - low) * i / (BANDS + 1));
        }
        for (int b = 0; b < BANDS; b++) {
            double left = edges[b];
            double center = edges[b + 1];
            double right = edges[b + 2];
            double area = 2.0 / (right - left);
            double[] dense = new double[BINS];
            int first = -1;
            int last = -1;
            for (int k = 0; k < BINS; k++) {
                double hz = (double) k * SAMPLE_RATE / FRAME;
                double rise = (hz - left) / (center - left);
                double fall = (right - hz) / (right - center);
                double w = Math.max(0.0, Math.min(rise, fall)) * area;
                dense[k] = w;
                if (w > 0.0) {
                    last = k;
                    if (first < 0) {
                        first = k;
                    }
                }
            }
            if (first < 0) {
                throw new IllegalStateException("Bande mel vide : " + b);
            }
            bandStart[b] = first;
            bandWeights[b] = Arrays.copyOfRange(dense, first, last + 1);
        }
    }

    private static double hzToMel(double hz) {
        return hz < BREAK_HZ ? hz / LINEAR_HZ : BREAK_MEL + Math.log(hz / BREAK_HZ) / LOG_STEP;
    }

    private static double melToHz(double mel) {
        return mel < BREAK_MEL ? mel * LINEAR_HZ : BREAK_HZ * Math.exp(LOG_STEP * (mel - BREAK_MEL));
    }
}
