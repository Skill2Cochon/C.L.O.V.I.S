package app.clovis.pocket;

/**
 * Décision pure de la puce « Claude travaille » (1.34) : aucune dépendance Android, banc {@code WorkDecisionCheck}.
 * Les signaux viennent de Claude par ADB (début / fin) et du système (notification écartée par l'utilisateur) ; le
 * temps est passé en paramètre. {@link WorkNotifier} exécute le résultat.
 * <p>
 * Durée de vie : 10 minutes, rafraîchie à chaque signal de début. Après un écart par l'utilisateur, plus aucune
 * notification jusqu'au prochain signal de fin suivi d'un nouveau début.
 */
final class WorkDecision {
    static final String ACTION_START = "app.clovis.pocket.WORK_START";
    static final String ACTION_END = "app.clovis.pocket.WORK_END";
    /** Interne : posée par le setDeleteIntent de la notification (récepteur non exporté). */
    static final String ACTION_DISMISSED = "app.clovis.pocket.WORK_DISMISSED";

    static final String TITLE = "Travail en cours";
    static final String TEXT = UiText.t("work_title", "Claude travaille…");
    static final String CHIP = "En cours";
    static final long LIFETIME_MS = 10 * 60 * 1000L;

    enum Outcome {
        /** Poster la notification. */
        STARTED,
        /** Déjà affichée : la reposter pour rafraîchir sa durée de vie. */
        REFRESHED,
        /** Retirer la notification. */
        ENDED,
        /** Elle a disparu d'elle-même (durée de vie écoulée) : rien à retirer, seulement le journal. */
        EXPIRED,
        /** L'utilisateur l'a écartée : ne plus rien poster jusqu'à une fin puis un nouveau début. */
        DISMISSED,
        /** Rien à faire. */
        IGNORED
    }

    private boolean active;
    private boolean dismissed;
    private long expiresAt;

    boolean isActive() {
        return active;
    }

    boolean isDismissed() {
        return dismissed;
    }

    long expiresAt() {
        return expiresAt;
    }

    /**
     * Rétablit un état sauvegardé (processus tué entre un début et l'écart). Une échéance plus lointaine que la durée
     * de vie ne peut venir que d'une horloge repartie à zéro (redémarrage) : plus rien n'est alors en cours.
     */
    void restore(boolean wasActive, boolean wasDismissed, long savedExpiresAt, long now) {
        boolean plausible = savedExpiresAt - now <= LIFETIME_MS;
        active = wasActive && plausible;
        expiresAt = active ? savedExpiresAt : 0;
        dismissed = wasDismissed;
    }

    /** À appeler avant tout signal : constate une expiration (une seule fois). */
    Outcome tick(long now) {
        if (active && now >= expiresAt) {
            active = false;
            return Outcome.EXPIRED;
        }
        return Outcome.IGNORED;
    }

    Outcome onSignal(String action, long now) {
        if (ACTION_START.equals(action)) {
            if (dismissed) {
                return Outcome.IGNORED;
            }
            boolean alive = active && now < expiresAt;
            active = true;
            expiresAt = now + LIFETIME_MS;
            return alive ? Outcome.REFRESHED : Outcome.STARTED;
        }
        if (ACTION_END.equals(action)) {
            boolean wasDismissed = dismissed;
            dismissed = false;
            if (wasDismissed || !active) {
                active = false;
                return Outcome.IGNORED;
            }
            active = false;
            return Outcome.ENDED;
        }
        if (ACTION_DISMISSED.equals(action)) {
            if (!active || now >= expiresAt) {
                active = false;
                return Outcome.IGNORED;
            }
            active = false;
            dismissed = true;
            return Outcome.DISMISSED;
        }
        return Outcome.IGNORED;
    }
}
