package app.jarvis.pocket;

import java.util.Arrays;

/**
 * Audio jugé pour l'attestation de voix d'un « parle » (1.57, reprise de la relecture du lot 2). Java pur.
 *
 * <p>Deux défauts corrigés : (M1) le seuil « moins de 400 ms jugeables » portait sur la longueur du tampon, jamais sur la
 * parole : un « parle » de 80 ms dans 880 ms de calme était jugé ; il porte maintenant sur la durée de PAROLE
 * ({@link #speechMs}, même règle de parole que {@link ParleSession} : bloc de 80 ms au-dessus de max(350, 3 x bruit)). (M2)
 * l'audio de l'étage 2 commençait par le bip : {@link #afterBeep} le retire (fin du bip + écho) avant le contrôle de voix.
 * Rien n'est écrit ni journalisé ici.
 */
final class ParleAudio {
    /** Bloc de mesure : 80 ms à 16 kHz, comme les blocs de la boucle de veille. */
    static final int BLOCK_SAMPLES = 1280;

    private ParleAudio() {
    }

    /**
     * Durée en ms entre le début du premier bloc de parole et la fin du dernier, à partir de l'indice {@code from} ; 0 s'il
     * n'y a aucune parole. {@code noiseRms} NaN ou négatif : seul le plancher de 350 compte.
     */
    static long speechMs(short[] audio, int from, double noiseRms) {
        if (audio == null) {
            return 0;
        }
        double floor = Double.isNaN(noiseRms) || noiseRms < 0 ? 0.0 : noiseRms;
        double limit = Math.max(PresenceDecision.LEAD_MIN_RMS, PresenceDecision.LEAD_NOISE_FACTOR * floor);
        int start = Math.max(0, from);
        int first = -1;
        int last = -1;
        for (int at = start; at < audio.length; at += BLOCK_SAMPLES) {
            int end = Math.min(audio.length, at + BLOCK_SAMPLES);
            if (PresenceDecision.rms(Arrays.copyOfRange(audio, at, end)) > limit) {
                if (first < 0) {
                    first = at;
                }
                last = end;
            }
        }
        return first < 0 ? 0 : (long) (last - first) / PresenceDecision.SAMPLES_PER_MS;
    }

    /** Copie de {@code audio} sans ses {@code from} premiers échantillons (le bip et son écho) ; l'original n'est pas touché. */
    static short[] afterBeep(short[] audio, int from) {
        if (audio == null) {
            return new short[0];
        }
        return Arrays.copyOfRange(audio, Math.max(0, Math.min(audio.length, from)), audio.length);
    }
}
