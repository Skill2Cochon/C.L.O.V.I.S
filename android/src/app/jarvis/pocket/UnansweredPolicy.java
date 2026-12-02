package app.jarvis.pocket;

/**
 * Deux questions du copilote sans réponse (1.48, L9) : au lieu de la sourdine muette, une notification SILENCIEUSE
 * « N messages en attente », une seule par entrée en sourdine. Pur.
 */
final class UnansweredPolicy {
    /** Questions sans réponse avant la notification (même seuil que {@code PresenceGate.MAX_UNANSWERED}). */
    static final int THRESHOLD = 2;

    private UnansweredPolicy() {
    }

    /**
     * @param wasMuted la sourdine était déjà signalée
     * @param muted    la porte vient d'entrer (ou reste) en sourdine
     * @param waiting  dossiers prêts non livrés
     */
    static boolean shouldNotify(boolean wasMuted, boolean muted, int waiting) {
        return muted && !wasMuted && waiting > 0;
    }

    /** Texte de la notification : un nombre, jamais un contenu. */
    static String text(int waiting) {
        int n = Math.max(1, waiting);
        return n + (n > 1 ? " messages en attente" : " message en attente");
    }
}
