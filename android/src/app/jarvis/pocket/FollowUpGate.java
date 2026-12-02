package app.jarvis.pocket;

/**
 * Anti-boucle de l'écoute de suite (quand Jarvis termine par une question). Classe pure, sans Android : le temps est
 * passé en paramètre. Au plus {@link #MAX_FOLLOW_UPS} écoutes de suite consécutives ; le compteur repart de zéro
 * seulement quand l'utilisateur relance lui-même ({@link #onUserStart()}). Une écoute de suite qui n'a rien capté
 * arrête la chaîne ({@link #onEmpty(long)}). Une demande périme après {@link #VALID_MS}.
 */
final class FollowUpGate {
    static final int MAX_FOLLOW_UPS = 6;
    static final long VALID_MS = 10000;

    private static final long NONE = -1;

    private int used;
    private boolean halted;
    private long pendingAt = NONE;

    /** L'utilisateur relance lui-même (mot d'éveil confirmé ou bouton micro) : nouvelle chaîne. */
    synchronized void onUserStart() {
        used = 0;
        halted = false;
        pendingAt = NONE;
    }

    /** Une réponse de Jarvis attend une réponse. Faux (refusée par le plafond) si la chaîne est épuisée ou arrêtée. */
    synchronized boolean request(long now) {
        // Jamais de remise à zéro ici : une demande en bout de chaîne vient d'une réponse à une écoute de suite.
        if (halted || used >= MAX_FOLLOW_UPS) {
            return false;
        }
        pendingAt = now;
        return true;
    }

    /** Lecture seule (1.27) : une demande serait acceptée maintenant (ni chaîne arrêtée, ni plafond atteint). */
    synchronized boolean canRequest() {
        return !halted && used < MAX_FOLLOW_UPS;
    }

    /** Une demande est en attente et encore valable. */
    synchronized boolean hasPending(long now) {
        return pendingAt != NONE && now - pendingAt <= VALID_MS;
    }

    /** Consomme la demande valable (compte une écoute de suite) ; faux s'il n'y en a pas ou si elle a périmé. */
    synchronized boolean take(long now) {
        boolean valid = hasPending(now);
        pendingAt = NONE;
        if (valid) {
            used++;
        }
        return valid;
    }

    /** Abandonne une demande périmée ; vrai si c'était le cas. */
    synchronized boolean dropExpired(long now) {
        if (pendingAt != NONE && now - pendingAt > VALID_MS) {
            pendingAt = NONE;
            return true;
        }
        return false;
    }

    /** L'écoute de suite n'a rien capté : la chaîne s'arrête jusqu'à la prochaine relance de l'utilisateur. */
    synchronized void onEmpty(long now) {
        halted = true;
        pendingAt = NONE;
    }

    /** Abandonne la demande en attente sans toucher au compteur (ordre « stop »). */
    synchronized void cancelPending() {
        pendingAt = NONE;
    }

    /**
     * 1.27 bis : l'écoute de suite prise vient d'être coupée et jetée parce que Jarvis reparle (rien n'a été écouté) ;
     * elle ne compte pas. Le plafond et la validité ne changent pas.
     */
    synchronized void refund() {
        if (used > 0) {
            used--;
        }
    }

    synchronized int used() {
        return used;
    }
}
