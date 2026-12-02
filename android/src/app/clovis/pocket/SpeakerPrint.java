package app.clovis.pocket;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Empreinte de voix de l'utilisateur (contrat §L8) : moyenne des 8 embeddings, seuil, plus petit accord interne. Jamais
 * d'audio. JSON écrit et lu à la main (pas d'org.json : le banc tourne sans Android).
 */
final class SpeakerPrint {
    static final int VERSION = 2;
    /** 1.80 : moyenne des trames retirée ; une empreinte d'avant (autre espace de cosinus) n'est plus lisible. */
    static final String MODEL = "wespeaker_en_voxceleb_CAM++_cmn";

    final int dim;
    final float[] mean;
    final int n;
    final double threshold;
    final double intraMin;
    final long createdMs;

    SpeakerPrint(float[] mean, int n, double threshold, double intraMin, long createdMs) {
        this.dim = mean.length;
        this.mean = mean;
        this.n = n;
        this.threshold = threshold;
        this.intraMin = intraMin;
        this.createdMs = createdMs;
    }

    String toJson() {
        StringBuilder sb = new StringBuilder(dim * 12 + 200);
        sb.append("{\"version\":").append(VERSION).append(",\"model\":\"").append(MODEL).append("\",\"dim\":").append(dim)
                .append(",\"mean\":[");
        for (int i = 0; i < dim; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(Float.toString(mean[i]));
        }
        sb.append("],\"n\":").append(n).append(",\"threshold\":").append(num(threshold)).append(",\"intra_min\":")
                .append(num(intraMin)).append(",\"created_ms\":").append(createdMs).append('}');
        return sb.toString();
    }

    private static String num(double v) {
        return String.format(Locale.ROOT, "%.6f", v);
    }

    private static final Pattern MEAN = Pattern.compile("\"mean\"\\s*:\\s*\\[([^\\]]*)\\]");

    private static String scalar(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(\"[^\"]*\"|-?[0-9.eE+-]+)").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    /** Lit un JSON écrit par {@link #toJson} ; null si une règle du contrat n'est pas respectée (jamais d'exception). */
    static SpeakerPrint parse(String json) {
        if (json == null) {
            return null;
        }
        try {
            if (!("" + VERSION).equals(scalar(json, "version"))
                    || !("\"" + MODEL + "\"").equals(scalar(json, "model"))) {
                return null;
            }
            int dim = Integer.parseInt(scalar(json, "dim"));
            Matcher m = MEAN.matcher(json);
            if (dim <= 0 || !m.find()) {
                return null;
            }
            String[] parts = m.group(1).split(",");
            if (parts.length != dim) {
                return null;
            }
            float[] mean = new float[dim];
            for (int i = 0; i < dim; i++) {
                mean[i] = Float.parseFloat(parts[i].trim());
                if (Float.isNaN(mean[i]) || Float.isInfinite(mean[i])) {
                    return null;
                }
            }
            int n = Integer.parseInt(scalar(json, "n"));
            double threshold = Double.parseDouble(scalar(json, "threshold"));
            double intra = Double.parseDouble(scalar(json, "intra_min"));
            long created = Long.parseLong(scalar(json, "created_ms"));
            if (n < 1 || !(threshold >= SpeakerDecision.THRESHOLD_MIN - 1e-6)
                    || !(threshold <= SpeakerDecision.THRESHOLD_MAX + 1e-6)) {
                return null;
            }
            return new SpeakerPrint(mean, n, threshold, intra, created);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
