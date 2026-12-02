package app.jarvis.pocket;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/**
 * Banc d'essai PC (hors APK) de {@link MelSpectrum}, SANS modèle, sans réseau ni fichier : FFT contre une DFT naïve,
 * Parseval, nombre de trames, silence, sinus, coupure de 80 dB, entrées invalides, déterminisme, entrée non modifiée,
 * linéarité d'échelle et valeurs d'or.
 * usage : MelSpectrumCheck            (banc)
 *         MelSpectrumCheck --or       (imprime les valeurs d'or à recopier, après validation par le banc)
 */
public final class MelSpectrumCheck {
    private static int failures;
    private static int cases;

    /** Valeurs d'or : 2 trames × 32 bandes du signal {@link #goldSignal()}, calculées par MelSpectrum après validation. */
    private static final float[][] GOLD = {
        {53.99115f, 52.10356f, 47.26999f, 68.14239f, 90.10638f, 91.69945f, 76.46316f, 49.18026f,
         52.56178f, 52.87620f, 44.05993f, 40.84806f, 45.19304f, 46.90164f, 47.21221f, 45.46765f,
         44.96083f, 47.54076f, 53.76784f, 49.33242f, 63.78951f, 84.02680f, 80.04408f, 48.86523f,
         46.21717f, 42.12656f, 44.73331f, 48.48286f, 44.51711f, 45.96475f, 48.49625f, 50.69450f},
        {43.73901f, 51.42869f, 49.62862f, 68.04584f, 90.07645f, 91.71301f, 76.57533f, 47.25156f,
         43.67961f, 41.73724f, 47.40218f, 47.94813f, 52.43277f, 54.06868f, 49.68154f, 45.28534f,
         44.67030f, 46.89935f, 49.28356f, 48.20934f, 63.51117f, 83.87567f, 79.83722f, 47.71809f,
         43.77974f, 45.79170f, 47.41745f, 49.29050f, 45.79569f, 47.53810f, 49.22108f, 47.43934f},
    };

    public static void main(String[] args) {
        Locale.setDefault(Locale.ROOT);
        if (args.length == 1 && args[0].equals("--or")) {
            printGold();
            return;
        }
        fftAgainstDft();
        parseval();
        frameCounts();
        silence();
        sines();
        scaling();
        topDb();
        invalidInputs();
        determinism();
        inputUntouched();
        gold();
        if (failures == 0) {
            System.out.println("MelSpectrumCheck : " + cases + " cas OK");
        } else {
            System.out.println("MelSpectrumCheck : " + failures + " échec(s) sur " + cases + " cas");
        }
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-76s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean throwsIllegal(Runnable action) {
        try {
            action.run();
            return false;
        } catch (IllegalArgumentException expected) {
            return expected.getMessage() != null && !expected.getMessage().isEmpty();
        }
    }

    // ---- signaux

    private static float[] noise(int n, int amplitude, long seed) {
        Random random = new Random(seed);
        float[] x = new float[n];
        for (int i = 0; i < n; i++) {
            x[i] = random.nextInt(2 * amplitude + 1) - amplitude;
        }
        return x;
    }

    private static float[] sine(int n, double hz, double amplitude) {
        float[] x = new float[n];
        for (int i = 0; i < n; i++) {
            x[i] = (float) (amplitude * Math.sin(2.0 * Math.PI * hz * i / 16000.0));
        }
        return x;
    }

    /** 672 échantillons (2 trames) : deux sinus plus un peu de bruit entier. */
    private static float[] goldSignal() {
        float[] x = sine(672, 440, 3000);
        float[] y = sine(672, 1800, 1500);
        float[] n = noise(672, 200, 31);
        for (int i = 0; i < x.length; i++) {
            x[i] += y[i] + n[i];
        }
        return x;
    }

    // ---- FFT

    private static void naiveDft(double[] x, double[] re, double[] im) {
        for (int k = 0; k <= 256; k++) {
            double sr = 0;
            double si = 0;
            for (int j = 0; j < 512; j++) {
                double angle = 2.0 * Math.PI * ((long) k * j % 512) / 512.0;
                sr += x[j] * Math.cos(angle);
                si -= x[j] * Math.sin(angle);
            }
            re[k] = sr;
            im[k] = si;
        }
    }

    private static double[] randomFrame(long seed) {
        Random random = new Random(seed);
        double[] x = new double[512];
        for (int i = 0; i < 512; i++) {
            x[i] = (random.nextDouble() * 2 - 1) * 30000;
        }
        return x;
    }

    private static void fftAgainstDft() {
        MelSpectrum mel = new MelSpectrum();
        String[] labels = {"aléatoire 1", "aléatoire 2", "impulsion en 0", "continu", "alterné (Nyquist)", "impulsion en 300"};
        double[][] inputs = {randomFrame(1), randomFrame(2), new double[512], new double[512], new double[512],
            new double[512]};
        inputs[2][0] = 1000;
        Arrays.fill(inputs[3], 7000);
        for (int i = 0; i < 512; i++) {
            inputs[4][i] = (i & 1) == 0 ? 5000 : -5000;
        }
        inputs[5][300] = -25000;
        for (int c = 0; c < inputs.length; c++) {
            double[] copy = inputs[c].clone();
            double[] re = new double[257];
            double[] im = new double[257];
            double[] wantRe = new double[257];
            double[] wantIm = new double[257];
            mel.transform(copy, re, im);
            naiveDft(inputs[c], wantRe, wantIm);
            double worst = 0;
            double scale = 1;
            for (int k = 0; k <= 256; k++) {
                worst = Math.max(worst, Math.max(Math.abs(re[k] - wantRe[k]), Math.abs(im[k] - wantIm[k])));
                scale = Math.max(scale, Math.abs(wantRe[k]) + Math.abs(wantIm[k]));
            }
            expect("FFT = DFT naïve (" + labels[c] + ") : écart relatif " + String.format("%.1e", worst / scale),
                    worst / scale < 1e-12);
            expect("FFT (" + labels[c] + ") : entrée non modifiée", Arrays.equals(copy, inputs[c]));
            expect("FFT (" + labels[c] + ") : bins 0 et 256 réels", Math.abs(im[0]) < 1e-9 * scale
                    && Math.abs(im[256]) < 1e-9 * scale);
        }
    }

    private static void parseval() {
        MelSpectrum mel = new MelSpectrum();
        for (long seed = 10; seed < 13; seed++) {
            double[] x = randomFrame(seed);
            double[] re = new double[257];
            double[] im = new double[257];
            mel.transform(x, re, im);
            double energy = 0;
            for (double v : x) {
                energy += v * v;
            }
            // somme sur les 512 bins : bins 0 et 256 une fois, bins 1 à 255 deux fois (symétrie hermitienne)
            double spectral = re[0] * re[0] + re[256] * re[256];
            for (int k = 1; k < 256; k++) {
                spectral += 2 * (re[k] * re[k] + im[k] * im[k]);
            }
            double relative = Math.abs(spectral - 512.0 * energy) / (512.0 * energy);
            expect("Parseval (graine " + seed + ") : écart relatif " + String.format("%.1e", relative), relative < 1e-12);
        }
    }

    // ---- trames

    private static void frameCounts() {
        MelSpectrum mel = new MelSpectrum();
        int[][] wanted = {{512, 1}, {671, 1}, {672, 2}, {1760, 8}, {64000, 397}};
        for (int[] pair : wanted) {
            float[][] out = mel.frames(noise(pair[0], 1000, 5), pair[0]);
            expect("longueur " + pair[0] + " : " + pair[1] + " trames de 32 bandes",
                    out.length == pair[1] && out[0].length == 32 && out[out.length - 1].length == 32);
            expect("longueur " + pair[0] + " : frameCount = (n-512)/160+1", MelSpectrum.frameCount(pair[0]) == pair[1]);
        }
        float[] x = noise(2000, 1000, 6);
        expect("seuls les count premiers échantillons comptent (2000 → 1000)",
                Arrays.deepEquals(mel.frames(x, 1000), mel.frames(Arrays.copyOf(x, 1000), 1000)));
    }

    private static void silence() {
        MelSpectrum mel = new MelSpectrum();
        float expected = (float) (10.0 * Math.log10(1e-10));
        expect("plancher : 10·log10(1e-10) vaut -100 à 1e-6", Math.abs(expected + 100f) < 1e-6);
        for (int n : new int[] {512, 1760, 16000}) {
            float[][] out = mel.frames(new float[n], n);
            boolean exact = true;
            for (float[] row : out) {
                for (float v : row) {
                    exact &= v == expected;
                }
            }
            expect("silence de " + n + " : toutes les valeurs valent exactement " + expected, exact);
        }
    }

    private static void sines() {
        MelSpectrum mel = new MelSpectrum();
        double[] edges = edgesHz();
        for (double hz : new double[] {150, 440, 1000, 2000, 3000, 3600}) {
            float[][] out = mel.frames(sine(1760, hz, 10000), 1760);
            boolean steady = true;
            int best = 0;
            for (int b = 1; b < 32; b++) {
                best = out[3][b] > out[3][best] ? b : best;
            }
            for (float[] row : out) {
                int top = 0;
                for (int b = 1; b < 32; b++) {
                    top = row[b] > row[top] ? b : top;
                }
                steady &= top == best;
            }
            // la bande dominante doit contenir la fréquence (support du triangle), avec les bords mel calculés ici à part
            boolean inside = edges[best] <= hz && hz <= edges[best + 2];
            expect("sinus " + (int) hz + " Hz : bande dominante " + best + " contient la fréquence", inside);
            expect("sinus " + (int) hz + " Hz : même bande dominante sur toutes les trames", steady);
        }
        float[][] high = mel.frames(sine(1760, 7000, 10000), 1760);
        float[][] mid = mel.frames(sine(1760, 1000, 10000), 1760);
        float maxHigh = Float.NEGATIVE_INFINITY;
        float maxMid = Float.NEGATIVE_INFINITY;
        for (int b = 0; b < 32; b++) {
            maxHigh = Math.max(maxHigh, high[2][b]);
            maxMid = Math.max(maxMid, mid[2][b]);
        }
        expect("sinus 7000 Hz (hors du banc) : au moins 60 dB sous un sinus 1000 Hz", maxHigh < maxMid - 60f);
    }

    /** Bords des 34 points mel (échelle de Slaney, 60 à 3800 Hz), calculés ici indépendamment de la classe. */
    private static double[] edgesHz() {
        double step = Math.log(6.4) / 27.0;
        double low = melOf(60, step);
        double high = melOf(3800, step);
        double[] edges = new double[34];
        for (int i = 0; i < 34; i++) {
            double m = low + (high - low) * i / 33.0;
            edges[i] = m < 15 ? m * 200.0 / 3.0 : 1000.0 * Math.exp(step * (m - 15));
        }
        return edges;
    }

    private static double melOf(double hz, double step) {
        return hz < 1000 ? hz * 3.0 / 200.0 : 15 + Math.log(hz / 1000.0) / step;
    }

    private static void scaling() {
        MelSpectrum mel = new MelSpectrum();
        float[] low = noise(1760, 1000, 8);
        float[] high = new float[low.length];
        for (int i = 0; i < low.length; i++) {
            high[i] = low[i] * 2f;
        }
        float[][] a = mel.frames(low, low.length);
        float[][] b = mel.frames(high, high.length);
        double worst = 0;
        for (int r = 0; r < a.length; r++) {
            for (int k = 0; k < 32; k++) {
                worst = Math.max(worst, Math.abs(b[r][k] - a[r][k] - 20.0 * Math.log10(2.0)));
            }
        }
        expect("amplitude ×2 : +6,0206 dB partout (écart " + String.format("%.1e", worst) + ")", worst < 1e-3);
    }

    private static void topDb() {
        MelSpectrum mel = new MelSpectrum();
        float[] x = new float[1760];
        float[] quiet = noise(1760, 1, 21);
        float[] burst = noise(1760, 20000, 22);
        for (int i = 0; i < x.length; i++) {
            x[i] = i < 900 ? quiet[i] * 0.001f : burst[i];
        }
        float[][] out = mel.frames(x, x.length);
        float peak = Float.NEGATIVE_INFINITY;
        float lowest = Float.POSITIVE_INFINITY;
        for (float[] row : out) {
            for (float v : row) {
                peak = Math.max(peak, v);
                lowest = Math.min(lowest, v);
            }
        }
        float limit = (float) (peak - 80.0);
        int clamped = 0;
        for (float[] row : out) {
            for (float v : row) {
                clamped += Math.abs(v - limit) < 1e-4 ? 1 : 0;
            }
        }
        expect("coupure : aucune valeur sous max − 80 dB (min " + lowest + ", limite " + limit + ")", lowest >= limit - 1e-4);
        expect("coupure : des cellules sont ramenées à la limite (1e-4 près) (" + clamped + ")", clamped > 0);
        // sans l'éclat, le même début de signal n'est pas coupé : la coupure dépend de la longueur de l'entrée
        float[][] alone = mel.frames(x, 700);
        float aloneMin = Float.POSITIVE_INFINITY;
        for (float v : alone[0]) {
            aloneMin = Math.min(aloneMin, v);
        }
        boolean lifted = false;
        boolean same = true;
        for (int b = 0; b < 32; b++) {
            lifted |= out[0][b] > alone[0][b];
            same &= out[0][b] == alone[0][b] || Math.abs(out[0][b] - limit) < 1e-4;
        }
        expect("coupure : la 1re trame seule (700 échantillons) est plus basse que dans la sortie complète", lifted);
        expect("coupure : ailleurs, la 1re trame est identique ou ramenée à la limite", same);
        expect("coupure : trame seule non coupée (min " + aloneMin + ")", aloneMin < limit);
    }

    private static void invalidInputs() {
        MelSpectrum mel = new MelSpectrum();
        float[] ok = noise(1000, 100, 3);
        expect("entrée nulle refusée", throwsIllegal(() -> mel.frames(null, 512)));
        expect("count 0 refusé", throwsIllegal(() -> mel.frames(ok, 0)));
        expect("count 511 refusé", throwsIllegal(() -> mel.frames(ok, 511)));
        expect("count négatif refusé", throwsIllegal(() -> mel.frames(ok, -5)));
        expect("count au-delà du tableau refusé", throwsIllegal(() -> mel.frames(ok, 1001)));
        expect("tableau trop court refusé", throwsIllegal(() -> mel.frames(new float[100], 100)));
        float[] withNan = ok.clone();
        withNan[700] = Float.NaN;
        expect("échantillon NaN refusé", throwsIllegal(() -> mel.frames(withNan, 1000)));
        float[] withInf = ok.clone();
        withInf[10] = Float.POSITIVE_INFINITY;
        expect("échantillon infini refusé", throwsIllegal(() -> mel.frames(withInf, 1000)));
        expect("NaN au-delà de count ignoré", mel.frames(withNan, 600).length == 1);
        expect("frameCount(511) refusé", throwsIllegal(() -> MelSpectrum.frameCount(511)));        String message = "";
        try {
            mel.frames(ok, 100);
        } catch (IllegalArgumentException e) {
            message = e.getMessage();
        }
        expect("message clair (512 et la valeur reçue)", message.contains("512") && message.contains("100"));
        expect("l'instance reste utilisable après une erreur", mel.frames(ok, 1000).length == 4);
    }

    private static void determinism() {
        float[] x = noise(4000, 5000, 77);
        float[][] first = new MelSpectrum().frames(x, x.length);
        MelSpectrum shared = new MelSpectrum();
        float[][] second = shared.frames(x, x.length);
        shared.frames(noise(1760, 30000, 78), 1760);
        float[][] third = shared.frames(x, x.length);
        expect("deux instances : résultats identiques bit à bit", Arrays.deepEquals(first, second));
        expect("tampons réutilisés : même résultat après un autre calcul", Arrays.deepEquals(second, third));
        expect("lignes de sortie indépendantes (pas de tampon partagé)", first[0] != second[0] && second[0] != third[0]);
    }

    private static void inputUntouched() {
        MelSpectrum mel = new MelSpectrum();
        float[] x = noise(3000, 9000, 4);
        float[] copy = x.clone();
        mel.frames(x, 2500);
        expect("échantillons non modifiés par frames()", Arrays.equals(x, copy));
    }

    // ---- valeurs d'or

    private static void gold() {
        float[][] out = new MelSpectrum().frames(goldSignal(), 672);
        boolean same = out.length == GOLD.length;
        double worst = 0;
        for (int r = 0; same && r < GOLD.length; r++) {
            for (int b = 0; b < 32; b++) {
                worst = Math.max(worst, Math.abs(out[r][b] - GOLD[r][b]));
            }
        }
        expect("valeurs d'or : 2 trames × 32 bandes à 1e-4 (écart " + String.format("%.1e", worst) + ")",
                same && worst < 1e-4);
    }

    private static void printGold() {
        float[][] out = new MelSpectrum().frames(goldSignal(), 672);
        for (float[] row : out) {
            StringBuilder sb = new StringBuilder("        {");
            for (int b = 0; b < 32; b++) {
                sb.append(String.format("%.5ff", row[b])).append(b == 31 ? "}," : ", ");
                if (b % 8 == 7 && b < 31) {
                    sb.append("\n         ");
                }
            }
            System.out.println(sb);
        }
    }
}
