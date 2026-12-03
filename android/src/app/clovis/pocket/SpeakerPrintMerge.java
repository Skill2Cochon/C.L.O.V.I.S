package app.clovis.pocket;

/**
 * Apprentissage vocal incrémental multi-sessions (1.98), Java pur sans Android.
 *
 * <p>Quand l'utilisateur refait une séance d'apprentissage de sa voix alors qu'une empreinte compatible existe déjà,
 * fusionne l'ancien centroïde et le nouveau (moyenne pondérée des vecteurs normalisés, plafonnée à
 * {@link #MAX_SAMPLES} phrases) au lieu d'écraser l'ancienne empreinte. Si la similarité cosinus entre l'ancienne et
 * la nouvelle séance est inférieure à {@link #MERGE_MIN_COSINE} (autre voix ou changement complet de micro), la
 * nouvelle empreinte remplace proprement l'ancienne.
 */
final class SpeakerPrintMerge {
    /** Plafond d'échantillons cumulés : garde une adaptation fluide si la voix évolue. */
    static final int MAX_SAMPLES = 40;
    /** Poids maximal de l'historique : une nouvelle séance pèse toujours au moins 20 % (8 / 40). */
    static final int MAX_PREV_WEIGHT = 32;
    /** Cosinus minimal entre l'ancienne et la nouvelle empreinte pour les fusionner (même locuteur). */
    static final double MERGE_MIN_COSINE = 0.55;

    private SpeakerPrintMerge() {
    }

    static SpeakerPrint merge(SpeakerPrint previous, SpeakerPrint fresh) {
        if (fresh == null) {
            return null;
        }
        if (previous == null || previous.dim != fresh.dim || previous.n < 1 || fresh.n < 1) {
            return fresh;
        }
        double sim = SpeakerDecision.cosine(previous.mean, fresh.mean);
        if (sim < MERGE_MIN_COSINE) {
            return fresh;
        }
        double[] uPrev = unit(previous.mean);
        double[] uFresh = unit(fresh.mean);
        if (uPrev == null || uFresh == null) {
            return fresh;
        }
        int w1 = Math.min(previous.n, MAX_PREV_WEIGHT);
        int w2 = fresh.n;
        double total = w1 + w2;
        float[] merged = new float[fresh.dim];
        for (int i = 0; i < fresh.dim; i++) {
            merged[i] = (float) ((uPrev[i] * w1 + uFresh[i] * w2) / total);
        }
        int newN = Math.min(MAX_SAMPLES, previous.n + fresh.n);
        double newIntra = (previous.intraMin * w1 + fresh.intraMin * w2) / total;
        double blended = (previous.threshold * w1 + fresh.threshold * w2) / total;
        double newThreshold = Math.max(SpeakerDecision.THRESHOLD_MIN, Math.min(SpeakerDecision.THRESHOLD_MAX, blended));
        return new SpeakerPrint(merged, newN, newThreshold, newIntra, fresh.createdMs);
    }

    private static double[] unit(float[] v) {
        double norm = 0;
        for (float x : v) {
            norm += (double) x * x;
        }
        norm = Math.sqrt(norm);
        if (!(norm > 0) || Double.isInfinite(norm) || Double.isNaN(norm)) {
            return null;
        }
        double[] out = new double[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = v[i] / norm;
        }
        return out;
    }
}
