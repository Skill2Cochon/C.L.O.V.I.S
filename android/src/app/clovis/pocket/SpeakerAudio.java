package app.clovis.pocket;

import java.util.Arrays;

/**
 * Qualité d'une prise d'apprentissage (pur) : parole comptée par trames de 20 ms au-dessus d'un plancher de bruit.
 * États rendus à la page : {@code ok}, {@code court} (moins de 3 s de parole), {@code long} (plus de 5 s), {@code bruit}.
 */
final class SpeakerAudio {
    static final int FRAME = 320;
    static final long SPEECH_MIN_MS = 3000;
    static final long SPEECH_MAX_MS = 8000;
    /** Durée maximale d'une prise. */
    static final long CAPTURE_MAX_MS = 8000;
    /** Plancher de bruit (RMS sur 16 bits) au-delà duquel la pièce est jugée trop bruyante. */
    static final double NOISE_LIMIT = 700;
    /** Une trame est de la parole au-dessus de ce niveau absolu ET de 2,5 fois le plancher. */
    static final double VOICED_ABS = 120;
    static final double VOICED_FACTOR = 2.5;
    /** Parole trop peu au-dessus du bruit : rapport du 90e centile au plancher. */
    static final double SNR_MIN = 3.0;

    static final class Quality {
        final String state;
        final long voicedMs;
        final double floor;

        Quality(String state, long voicedMs, double floor) {
            this.state = state;
            this.voicedMs = voicedMs;
            this.floor = floor;
        }
    }

    private SpeakerAudio() {
    }

    static Quality analyze(short[] pcm) {
        int frames = pcm == null ? 0 : pcm.length / FRAME;
        if (frames == 0) {
            return new Quality("court", 0, 0);
        }
        double[] rms = new double[frames];
        for (int f = 0; f < frames; f++) {
            double s = 0;
            for (int i = 0; i < FRAME; i++) {
                double v = pcm[f * FRAME + i];
                s += v * v;
            }
            rms[f] = Math.sqrt(s / FRAME);
        }
        double[] sorted = rms.clone();
        Arrays.sort(sorted);
        double floor = Math.max(1, sorted[(int) (frames * 0.05)]);
        double p90 = sorted[Math.min(frames - 1, (int) (frames * 0.9))];
        double gate = Math.max(VOICED_ABS, floor * VOICED_FACTOR);
        int voiced = 0;
        for (double r : rms) {
            if (r > gate) {
                voiced++;
            }
        }
        long voicedMs = voiced * 1000L * FRAME / SpeakerDecision.SAMPLE_RATE;
        String state;
        if (floor > NOISE_LIMIT || (p90 >= VOICED_ABS && p90 < floor * SNR_MIN)) {
            state = "bruit";
        } else if (voicedMs < SPEECH_MIN_MS) {
            state = "court";
        } else if (voicedMs > SPEECH_MAX_MS) {
            state = "long";
        } else {
            state = "ok";
        }
        return new Quality(state, voicedMs, floor);
    }
}
