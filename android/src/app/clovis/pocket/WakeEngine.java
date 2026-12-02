package app.clovis.pocket;

import ai.onnxruntime.OrtException;

/**
 * Moteur de détection de la veille : soit l'empreinte vocale de l'utilisateur, soit le modèle « hey jarvis ».
 * Alimenté par blocs de 1280 échantillons ; ignore les premiers blocs après chaque (ré)initialisation.
 * Non thread-safe : utilisé par le seul fil de veille.
 */
final class WakeEngine {
    static final float MODEL_THRESHOLD = 0.5f;
    /** L'étage 2 (vérificateur) filtre les faux positifs : l'étage 1 à empreinte déclenche un peu plus facilement. */
    static final float STAGE1_RELAX = VoiceprintMatcher.STAGE1_RELAX;

    private final HotwordDetector detector;
    private final VoiceprintMatcher.Voiceprint print;
    private final VoiceprintMatcher.Stream stream;
    private int blocks;
    private float threshold;
    private int level;
    private float raise;

    private WakeEngine(HotwordDetector detector, VoiceprintMatcher.Voiceprint print) {
        this.detector = detector;
        this.print = print;
        this.stream = print == null ? null : new VoiceprintMatcher.Stream(print);
        recompute();
    }

    /** Empreinte si elle existe, modèle anglais sinon. */
    static WakeEngine create(HotwordDetector detector, VoiceprintMatcher.Voiceprint print) {
        return new WakeEngine(detector, print);
    }

    boolean usesVoiceprint() {
        return print != null;
    }

    String label() {
        return print != null ? "empreinte" : "modèle";
    }

    void applySensitivity(int level) {
        this.level = level;
        recompute();
    }

    /** Relèvement du seuil (garde-fou de débit) ; ignoré avec le modèle anglais. */
    void setRaise(float raise) {
        this.raise = raise;
        recompute();
    }

    /** Seuil effectif : seuil de l'empreinte moins sensibilité et relâchement, avec plancher, plus relèvement plafonné. */
    private void recompute() {
        if (print == null) {
            threshold = MODEL_THRESHOLD;
            return;
        }
        float base = print.effectiveThreshold(level) - STAGE1_RELAX;
        float floor = WakeGate.cappedFloor(WakeGate.floor(print.negMax, print.posLow), base);
        threshold = WakeGate.effective(base, floor, raise, print.threshold);
    }

    /** Ligne de journal du démarrage : nombres seulement. */
    String describe() {
        if (print == null) {
            return String.format(java.util.Locale.ROOT, "seuils : modèle %.3f", threshold);
        }
        return String.format(java.util.Locale.ROOT,
                "seuils : empreinte %.3f, negMax %.3f, posLow %.3f, plancher %.3f, effectif %.3f",
                print.threshold, print.negMax, print.posLow, WakeGate.floor(print.negMax, print.posLow), threshold);
    }

    float threshold() {
        return threshold;
    }

    /** Remet à zéro tous les tampons : plus aucune trace de l'audio d'avant. */
    void reset() throws OrtException {
        detector.reset();
        if (stream != null) {
            stream.reset();
        }
        blocks = 0;
    }

    /** Score 0..1 du bloc ; 0 pendant les premiers blocs. */
    float score(short[] chunk) throws OrtException {
        return scoreEmbedding(detector.feedEmbedding(chunk));
    }

    /** Embedding du bloc (calculé une fois, partagé entre le mot d'éveil et l'empreinte « parle »). */
    float[] feedEmbedding(short[] chunk) throws OrtException {
        return detector.feedEmbedding(chunk);
    }

    /**
     * Score du bloc dont l'embedding vient d'être calculé par {@code detector.feedEmbedding} (une seule fois par bloc :
     * l'appeler deux fois corromprait l'état du détecteur). Même règle de démarrage que {@link #score}.
     */
    float scoreEmbedding(float[] embedding) throws OrtException {
        float score = print == null ? detector.scoreAfterEmbedding() : stream.push(embedding);
        blocks++;
        return blocks <= VoiceprintMatcher.IGNORED_BLOCKS ? 0f : score;
    }

    boolean triggered(float score) {
        return score >= threshold;
    }
}
