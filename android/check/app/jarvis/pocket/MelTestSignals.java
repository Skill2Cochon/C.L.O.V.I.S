package app.jarvis.pocket;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Signaux synthétiques à graines fixes (échelle int16, en float) et lecture de WAV, pour les bancs du spectre mel.
 * Hors APK, java pur.
 */
final class MelTestSignals {
    /** Un signal nommé, fabriqué à la longueur demandée. */
    interface Maker {
        float[] make(int length);
    }

    record Named(String name, Maker maker) {
    }

    private static final double RATE = 16000.0;

    private MelTestSignals() {
    }

    /**
     * Signaux du critère : l'entrée réelle du détecteur est toujours de l'int16 (short du micro), donc chaque signal est
     * arrondi à l'entier le plus proche et borné à [-32768, 32767].
     */
    static List<Named> all() {
        List<Named> list = new ArrayList<>();
        for (Named n : floats()) {
            list.add(new Named(n.name(), len -> quantize(n.maker().make(len))));
        }
        return list;
    }

    /** Arrondi à l'entier le plus proche et borne int16 (nouveau tableau). */
    static float[] quantize(float[] x) {
        float[] out = new float[x.length];
        for (int i = 0; i < x.length; i++) {
            out[i] = Math.max(-32768, Math.min(32767, Math.round(x[i])));
        }
        return out;
    }

    /** Les mêmes signaux en flottant NON quantifié (information seulement : impossible en entrée réelle). */
    static List<Named> floats() {
        List<Named> list = new ArrayList<>();
        list.add(new Named("silence", n -> new float[n]));
        list.add(new Named("impulsion", n -> {
            float[] x = new float[n];
            x[n / 2] = 30000f;
            return x;
        }));
        for (double hz : new double[] {100, 440, 1000, 3500, 7000}) {
            for (double amp : new double[] {1, 100, 30000}) {
                list.add(new Named("sinus" + (int) hz + "Hz-a" + (int) amp, n -> sine(n, hz, amp)));
            }
        }
        for (int amp : new int[] {1, 100, 1000, 32767}) {
            list.add(new Named("bruit-blanc-pm" + amp, n -> white(n, amp, 40 + amp)));
        }
        list.add(new Named("bruit-rose", n -> pink(n, 77)));
        list.add(new Named("balayage", MelTestSignals::sweep));
        list.add(new Named("continu", n -> constant(n, 5000f)));
        list.add(new Named("sature", MelTestSignals::saturated));
        list.add(new Named("silence-puis-eclat", MelTestSignals::silenceThenBurst));
        list.add(new Named("pseudo-vocal", MelTestSignals::vocal));
        list.add(new Named("prechauffage", n -> white(n, 1000, 1234)));
        return list;
    }

    /** Nombre de graines de chaque cellule de la preuve du sinus 7000 Hz. */
    static final int SEEDS = 5;

    /**
     * Le sinus 7000 Hz d'amplitude {@code amp} arrondi int16 puis additionné d'un bruit entier uniforme de ±{@code lsb}
     * LSB, {@link #SEEDS} graines fixes (1 à 5) : un micro 16 bits réel, dont le bruit propre masque les sinus parfaits
     * sur lesquels le « plancher » de l'ancien modèle apparaît.
     */
    static List<Named> sinesWithLsbNoise(double amp, int lsb) {
        List<Named> list = new ArrayList<>();
        for (int g = 1; g <= SEEDS; g++) {
            long seed = 7000L + 10L * (long) amp + 100L * lsb + g;
            list.add(new Named("sinus7000Hz-a" + (int) amp + "+-" + lsb + "LSB-g" + g,
                    n -> withLsbNoise(sine(n, 7000, amp), seed, lsb)));
        }
        return list;
    }

    /** Arrondi int16 puis bruit entier uniforme dans {-1, 0, 1} (graine fixe). */
    static float[] withLsbNoise(float[] x, long seed) {
        return withLsbNoise(x, seed, 1);
    }

    /** Arrondi int16 puis bruit entier uniforme dans [-lsb, lsb] (graine fixe), borné int16 (nouveau tableau). */
    static float[] withLsbNoise(float[] x, long seed, int lsb) {
        Random random = new Random(seed);
        float[] q = quantize(x);
        for (int i = 0; i < q.length; i++) {
            q[i] = Math.max(-32768, Math.min(32767, q[i] + random.nextInt(2 * lsb + 1) - lsb));
        }
        return q;
    }

    static float[] sine(int n, double hz, double amp) {
        float[] x = new float[n];
        for (int i = 0; i < n; i++) {
            x[i] = (float) (amp * Math.sin(2.0 * Math.PI * hz * i / RATE));
        }
        return x;
    }

    /** Bruit blanc entier dans [-amp, amp], dans l'ordre de tirage du détecteur quand amp = 1000 (nextInt(2·amp) − amp). */
    static float[] white(int n, int amp, long seed) {
        Random random = new Random(seed);
        float[] x = new float[n];
        boolean warmup = seed == 1234L;
        for (int i = 0; i < n; i++) {
            x[i] = warmup ? random.nextInt(2 * amp) - amp : random.nextInt(2 * amp + 1) - amp;
        }
        return x;
    }

    static float[] constant(int n, float value) {
        float[] x = new float[n];
        java.util.Arrays.fill(x, value);
        return x;
    }

    /** Bruit rose par somme de 8 générateurs aléatoires renouvelés à des cadences en puissances de 2. */
    static float[] pink(int n, long seed) {
        Random random = new Random(seed);
        double[] rows = new double[8];
        for (int r = 0; r < rows.length; r++) {
            rows[r] = random.nextDouble() * 2 - 1;
        }
        float[] x = new float[n];
        for (int i = 0; i < n; i++) {
            for (int r = 0; r < rows.length; r++) {
                if (i % (1 << r) == 0) {
                    rows[r] = random.nextDouble() * 2 - 1;
                }
            }
            double sum = 0;
            for (double v : rows) {
                sum += v;
            }
            x[i] = Math.round(sum * 1500);
        }
        return x;
    }

    /** Balayage logarithmique de 50 à 7900 Hz sur toute la durée. */
    static float[] sweep(int n) {
        double f0 = 50;
        double f1 = 7900;
        double duration = n / RATE;
        double k = Math.pow(f1 / f0, 1.0 / duration);
        float[] x = new float[n];
        for (int i = 0; i < n; i++) {
            double t = i / RATE;
            double phase = 2.0 * Math.PI * f0 * (Math.pow(k, t) - 1.0) / Math.log(k);
            x[i] = (float) (10000 * Math.sin(phase));
        }
        return x;
    }

    /** Sinus de 440 Hz très au-dessus de la pleine échelle, écrêté à ±32767. */
    static float[] saturated(int n) {
        float[] x = sine(n, 440, 100000);
        for (int i = 0; i < n; i++) {
            x[i] = Math.max(-32767f, Math.min(32767f, x[i]));
        }
        return x;
    }

    /** Silence sur les trois quarts, puis un éclat fort de 800 échantillons au plus (la coupure de 80 dB s'y joue). */
    static float[] silenceThenBurst(int n) {
        float[] x = new float[n];
        Random random = new Random(99);
        int start = n * 3 / 4;
        int end = Math.min(n, start + Math.max(400, Math.min(800, n / 8)));
        for (int i = start; i < end; i++) {
            x[i] = random.nextInt(40001) - 20000;
        }
        return x;
    }

    /**
     * Pseudo-vocal : fondamentale vibrante (120 Hz ± 15), harmoniques jusqu'à 7 kHz pondérées par trois formants
     * mobiles (modulés à 3 Hz), enveloppe syllabique à 4 Hz, un peu de bruit de souffle, valeurs entières.
     */
    static float[] vocal(int n) {
        Random random = new Random(2024);
        float[] x = new float[n];
        double phase = 0;
        for (int i = 0; i < n; i++) {
            double t = i / RATE;
            double f0 = 120 + 15 * Math.sin(2 * Math.PI * 0.7 * t);
            phase += 2 * Math.PI * f0 / RATE;
            double mod = Math.sin(2 * Math.PI * 3 * t);
            double[] formants = {600 + 200 * mod, 1400 - 300 * mod, 2600 + 150 * mod};
            double sum = 0;
            for (int h = 1; h * f0 < 7000; h++) {
                double gain = 0;
                for (int f = 0; f < formants.length; f++) {
                    double d = (h * f0 - formants[f]) / (120 + 60 * f);
                    gain += Math.exp(-d * d) / (1 + f);
                }
                sum += gain * Math.sin(h * phase) / Math.sqrt(h);
            }
            double envelope = 0.5 + 0.5 * Math.sin(2 * Math.PI * 4 * t);
            x[i] = Math.round(6000 * envelope * sum + 30 * (random.nextDouble() * 2 - 1));
        }
        return x;
    }

    /**
     * WAV mono 16 bits en float à l'échelle int16. Une autre fréquence que 16 kHz est ramenée à 16 kHz par
     * interpolation linéaire (sans filtre : le banc compare deux calculs sur la MÊME entrée, la qualité n'y change rien).
     */
    static float[] readWav(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int rate = 0;
        int pos = 12;
        while (pos + 8 <= bytes.length) {
            String id = new String(bytes, pos, 4, java.nio.charset.StandardCharsets.US_ASCII);
            int size = buf.getInt(pos + 4);
            if (id.equals("fmt ")) {
                if (buf.getShort(pos + 8) != 1 || buf.getShort(pos + 10) != 1 || buf.getShort(pos + 22) != 16) {
                    throw new IOException("WAV attendu : PCM mono 16 bits : " + path);
                }
                rate = buf.getInt(pos + 12);
            } else if (id.equals("data")) {
                if (rate <= 0) {
                    throw new IOException("Bloc data avant fmt : " + path);
                }
                int n = Math.min(size, bytes.length - pos - 8) / 2;
                float[] out = new float[n];
                for (int i = 0; i < n; i++) {
                    out[i] = buf.getShort(pos + 8 + 2 * i);
                }
                return rate == 16000 ? out : resample(out, rate);
            }
            pos += 8 + size + (size & 1);
        }
        throw new IOException("Pas de bloc data : " + path);
    }

    private static float[] resample(float[] in, int rate) {
        int n = (int) ((long) in.length * 16000 / rate);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            double at = (double) i * rate / 16000.0;
            int k = (int) at;
            double frac = at - k;
            out[i] = (float) Math.round(in[k] * (1 - frac) + in[Math.min(k + 1, in.length - 1)] * frac);
        }
        return out;
    }
}
