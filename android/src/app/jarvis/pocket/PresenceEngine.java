package app.jarvis.pocket;

/**
 * Détection de l'empreinte « parle » seule (porte vocale du copilote). Alimentée par les embeddings de 80 ms que calcule déjà
 * la boucle de veille (un calcul par bloc, partagé avec {@link WakeEngine}). Non thread-safe : fil de veille seulement.
 */
final class PresenceEngine {
    private final VoiceprintMatcher.Voiceprint print;
    private final VoiceprintMatcher.Stream stream;
    private final float threshold;
    private int blocks;

    PresenceEngine(VoiceprintMatcher.Voiceprint print) {
        this.print = print;
        this.stream = new VoiceprintMatcher.Stream(print);
        // Seuil étalonné SANS relâchement de l'étage 1 (l'étage 2 de « parle » ne vérifie que le mot) ni curseur de
        // sensibilité ; plancher inchangé (plafonné à la base, donc inopérant comme pour « Jarvis »).
        float floor = WakeGate.cappedFloor(WakeGate.floor(print.negMax, print.posLow), print.threshold);
        this.threshold = WakeGate.effective(print.threshold, floor, 0f, print.threshold);
    }

    /** Score 0..1 du bloc ; 0 pendant les premiers blocs après chaque {@link #reset()}. */
    float score(float[] embedding) {
        float score = stream.push(embedding.clone());
        blocks++;
        return blocks <= VoiceprintMatcher.IGNORED_BLOCKS ? 0f : score;
    }

    /** Au moins {@code IGNORED_BLOCKS + 1} blocs reçus depuis le dernier {@link #reset()}. */
    boolean warm() {
        return blocks >= VoiceprintMatcher.IGNORED_BLOCKS + 1;
    }

    float threshold() {
        return threshold;
    }

    VoiceprintMatcher.Voiceprint print() {
        return print;
    }

    void reset() {
        stream.reset();
        blocks = 0;
    }
}
