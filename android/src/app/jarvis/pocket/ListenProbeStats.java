package app.jarvis.pocket;

import java.util.Arrays;

/**
 * Statistiques de la sonde des essais C1 à C5 (pur) : à partir des blocs audio, niveau (RMS) maximal de chaque seconde,
 * médiane, part des secondes au-dessus de {@link ListenTuning#LEVEL_THRESHOLD}, et UNE ligne de journal par essai.
 * Que des nombres et des étiquettes d'une liste fermée : jamais de son gardé, jamais de texte. Non thread-safe.
 */
final class ListenProbeStats {
    private static final int MAX_LISTED_SECONDS = 120;
    private static final java.util.List<String> SOURCES = Arrays.asList("VOICE_RECOGNITION", "UNPROCESSED", "MIC",
            "VOICE_COMMUNICATION", "CAMCORDER", "DEFAULT");
    private static final java.util.List<String> MICS = Arrays.asList("haut", "bas", "defaut");

    private int[] perSecond = new int[16];
    private int seconds;
    private long samples;
    private int peak;

    /** Ajoute {@code length} échantillons du bloc ; la seconde est celle du premier échantillon du bloc. */
    void add(short[] block, int length) {
        int n = Math.min(length, block == null ? 0 : block.length);
        if (n <= 0) {
            return;
        }
        long sum = 0;
        for (int i = 0; i < n; i++) {
            sum += (long) block[i] * block[i];
        }
        int rms = (int) Math.round(Math.sqrt((double) sum / n));
        int second = (int) (samples / ListenTuning.SAMPLE_RATE_HZ);
        samples += n;
        if (second >= perSecond.length) {
            perSecond = Arrays.copyOf(perSecond, Math.max(second + 1, perSecond.length * 2));
        }
        seconds = Math.max(seconds, second + 1);
        perSecond[second] = Math.max(perSecond[second], rms);
        peak = Math.max(peak, rms);
    }

    int secondsSeen() {
        return seconds;
    }

    int[] maxPerSecond() {
        return Arrays.copyOf(perSecond, seconds);
    }

    int peak() {
        return peak;
    }

    /** Médiane des maxima par seconde ; pour un nombre pair, la moyenne entière des deux du milieu. */
    int median() {
        if (seconds == 0) {
            return 0;
        }
        int[] sorted = maxPerSecond();
        Arrays.sort(sorted);
        int mid = seconds / 2;
        return seconds % 2 == 1 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
    }

    /** Pourcentage entier (arrondi vers le bas) de secondes dont le niveau dépasse strictement le seuil. */
    int shareAbove() {
        if (seconds == 0) {
            return 0;
        }
        int above = 0;
        for (int i = 0; i < seconds; i++) {
            above += perSecond[i] > ListenTuning.LEVEL_THRESHOLD ? 1 : 0;
        }
        return above * 100 / seconds;
    }

    /** Étiquette d'une liste fermée, sinon « autre » : un texte libre n'entre jamais dans la ligne. */
    private static String closed(String value, java.util.List<String> allowed) {
        return value != null && allowed.contains(value) ? value : "autre";
    }

    private static String output(String value) {
        for (CallRoute.Output o : CallRoute.Output.values()) {
            if (o.name().equals(value)) {
                return value;
            }
        }
        return "autre";
    }

    /** Une ligne par essai : source, micro, sortie, mode audio, durée, niveaux. */
    String line(String source, String mic, String output, int audioMode, long durationMs) {
        StringBuilder levels = new StringBuilder("[");
        int shown = Math.min(seconds, MAX_LISTED_SECONDS);
        for (int i = 0; i < shown; i++) {
            levels.append(i == 0 ? "" : ",").append(perSecond[i]);
        }
        levels.append(seconds > shown ? ",...]" : "]");
        return "sonde : source=" + closed(source, SOURCES) + " micro=" + closed(mic, MICS) + " sortie="
                + output(output) + " mode=" + audioMode + " duree_ms=" + durationMs + " secondes=" + seconds
                + " max=" + peak + " mediane=" + median() + " au_dessus_" + ListenTuning.LEVEL_THRESHOLD + "="
                + shareAbove() + "% niveaux=" + levels;
    }
}
