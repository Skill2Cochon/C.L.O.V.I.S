package app.jarvis.pocket;

import java.util.Locale;

/**
 * Mise à niveau (1.56) de l'audio donné à Vosk : un « Hey Jarvis » dit bas la nuit arrive à -30 dB pleine échelle et le
 * petit modèle n'entend rien. Pure (sans Android). Travaille TOUJOURS sur une copie : l'audio d'origine (mesures de bruit,
 * {@link HeyCue}, règles) n'est jamais modifié. Gain = cible / pic robuste (99,5e centile de la valeur absolue, pour
 * ignorer un clic), borné à [1, 16] ; 1 si le pic robuste est sous le plancher (silence : on n'amplifie pas le bruit) ou si le pic n'est pas
 * au moins 4 fois le bloc le plus calme (bruit seul, 1.57). Écrêtage propre à [-32 768, 32 767]. Même longueur : les horodatages de Vosk ne changent pas.
 */
final class LevelLift {
    static final int TARGET = 12000;
    static final double MAX_GAIN = 16.0;
    static final int SILENCE_PEAK = 150;
    static final double PERCENTILE = 0.995;

    private static final ThreadLocal<int[]> HISTOGRAM = ThreadLocal.withInitial(() -> new int[32769]);

    private LevelLift() {
    }

    /** Copie amplifiée et gain appliqué (1,0 : copie identique). */
    static final class Result {
        final short[] audio;
        final double gain;

        Result(short[] audio, double gain) {
            this.audio = audio;
            this.gain = gain;
        }
    }

    /** 1.57 (D8) : sous cette longueur (100 ms) le centile n'a pas de sens : gain 1. */
    static final int MIN_SAMPLES = 1600;
    /** 1.57 (D2) : bloc de 20 ms pour le plancher de bruit. */
    static final int BLOCK = 320;
    /** 1.57 (D2) : pas d'amplification sans parole : pic robuste >= 4 x plancher (un bruit gaussien seul donne environ 2,8). */
    static final double MIN_SPEECH_RATIO = 4.0;

    static Result apply(short[] original) {
        return apply(original, 0);
    }

    /**
     * 1.57 (D4) : le pic et le plancher sont mesurés à partir de {@code fromSample} (fin du bip du copilote : un bip fort
     * ne doit pas écraser le gain d'une parole basse) ; le gain s'applique à tout le tampon. Gain 1 : copie identique
     * (D7). Un plancher trop proche du pic (bruit seul, D2) ou moins de {@link #MIN_SAMPLES} mesurés (D8) : gain 1.
     */
    static Result apply(short[] original, int fromSample) {
        if (original == null || original.length == 0) {
            return new Result(new short[0], 1.0);
        }
        int from = Math.max(0, Math.min(original.length, fromSample));
        double gain = original.length - from < MIN_SAMPLES ? 1.0 : gainFor(original, from);
        if (gain <= 1.0) {
            return new Result(original.clone(), 1.0);
        }
        short[] copy = new short[original.length];
        for (int i = 0; i < original.length; i++) {
            long v = Math.round(original[i] * gain);
            copy[i] = (short) Math.max(-32768, Math.min(32767, v));
        }
        return new Result(copy, gain);
    }

    private static double gainFor(short[] original, int from) {
        int[] histogram = HISTOGRAM.get(); // 1.57 (D10) : réutilisé (un par fil), remis à zéro avant et après
        java.util.Arrays.fill(histogram, 0);
        for (int i = from; i < original.length; i++) {
            histogram[Math.abs((int) original[i])]++;
        }
        long need = (long) Math.ceil(PERCENTILE * (original.length - from));
        long seen = 0;
        int peak = 0;
        for (int v = 0; v < histogram.length; v++) {
            seen += histogram[v];
            if (seen >= need) {
                peak = v;
                break;
            }
        }
        if (peak < SILENCE_PEAK || peak < MIN_SPEECH_RATIO * floorRms(original, from)) {
            return 1.0;
        }
        return Math.max(1.0, Math.min(MAX_GAIN, (double) TARGET / peak));
    }

    /** RMS du bloc de 20 ms le plus calme à partir de {@code from} (au moins 1 : un zéro numérique n'est pas du bruit). */
    private static double floorRms(short[] audio, int from) {
        double min = Double.MAX_VALUE;
        for (int b = from; b + BLOCK <= audio.length; b += BLOCK) {
            double sum = 0;
            for (int i = b; i < b + BLOCK; i++) {
                sum += (double) audio[i] * audio[i];
            }
            min = Math.min(min, sum / BLOCK);
        }
        return Math.max(1.0, Math.sqrt(min == Double.MAX_VALUE ? 0.0 : min));
    }

    /** Champ du journal : {@code gain=N.N} (un nombre, jamais de texte entendu). */
    static String field(double gain) {
        return String.format(Locale.ROOT, "gain=%.1f", gain);
    }
}
