package app.jarvis.pocket;

/**
 * Décision pure du widget d'accueil (1.32) : quoi faire quand un des deux boutons est touché. Aucune dépendance Android :
 * banc {@code WidgetDecisionCheck}. Le récepteur {@link WidgetActionReceiver} exécute le résultat.
 * <p>
 * « Silence » passe par le même chemin que « Jarvis, stop » quand le service tourne ; sinon il coupe seulement ce qui parle
 * dans ce processus et arrête la demande en cours côté serveur. « Parler » ne fait qu'une demande d'écoute manuelle au
 * service qui tient déjà le micro (comme le bouton micro de la page) : jamais un micro ouvert d'ici.
 */
final class WidgetDecision {
    static final String ACTION_SILENCE = "app.jarvis.pocket.WIDGET_SILENCE";
    static final String ACTION_LISTEN = "app.jarvis.pocket.WIDGET_LISTEN";

    enum Outcome {
        /** Service en marche : arrêt complet comme « Jarvis, stop », sans la formule brève du « stop » vocal. */
        STOP_SERVICE,
        /**
         * Service arrêté, cœur présent (1.48) : arrêt complet par le cœur ({@code CoreHook.onStopRequested} :
         * génération périmée, carte d'accord effacée, voix coupée, un seul /api/stop muet).
         */
        STOP_CORE,
        /** Service et cœur arrêtés : voix coupées dans ce processus et arrêt de la demande côté serveur. */
        STOP_LOCAL,
        /** Écoute manuelle demandée au service (micro déjà tenu par lui). */
        LISTEN,
        /** Rien à faire : action inconnue, service arrêté, modèles pas prêts ou capture déjà ouverte. */
        IGNORE
    }

    private WidgetDecision() {
    }

    static Outcome decide(String action, boolean serviceRunning, boolean modelsReady, boolean captureActive) {
        return decide(action, serviceRunning, modelsReady, captureActive, false);
    }

    /**
     * Avec le cœur (1.48) : « Silence », service arrêté mais cœur présent, fait l'arrêt complet du cœur ; STOP_LOCAL
     * seulement quand il n'y a ni l'un ni l'autre.
     */
    static Outcome decide(String action, boolean serviceRunning, boolean modelsReady, boolean captureActive,
            boolean coreHookPresent) {
        if (ACTION_SILENCE.equals(action)) {
            if (serviceRunning) {
                return Outcome.STOP_SERVICE;
            }
            return coreHookPresent ? Outcome.STOP_CORE : Outcome.STOP_LOCAL;
        }
        if (ACTION_LISTEN.equals(action)) {
            return serviceRunning && modelsReady && !captureActive ? Outcome.LISTEN : Outcome.IGNORE;
        }
        return Outcome.IGNORE;
    }
}
