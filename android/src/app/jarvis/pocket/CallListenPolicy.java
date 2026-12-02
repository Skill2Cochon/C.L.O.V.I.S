package app.jarvis.pocket;

/**
 * Écoute des appels déclenchée par événement (1.48, L4), décisions pures. Les déclencheurs sont des événements : avis
 * d'appel vu ou retiré par {@code MessageListener}, changement du mode audio ({@code AudioManager.OnModeChangedListener}),
 * changement d'enregistrement, réglages relus. Au repos (aucun appel), AUCUN minuteur ne tourne : plus de sondage 500 ms
 * ni 2 s. Pendant un appel seulement, un unique coup d'œil de relance (tempo de la pastille) est posté après chaque
 * observation, jamais plus vite que {@link #SETTLE_MS}.
 */
final class CallListenPolicy {
    /** Relance unique pendant un appel : laisse les temporisations de la pastille (fin d'appel, nouvel essai) courir. */
    static final long SETTLE_MS = 1500L;

    enum Service { NONE, START, STOP }

    private CallListenPolicy() {
    }

    /** Un appel (ou sa sonnerie) est-il en cours, d'après les seuls événements reçus ? */
    static boolean callActive(int audioMode, boolean noticePresent, boolean promptBusy) {
        return audioMode != CopilotQuiet.MODE_NORMAL || noticePresent || promptBusy;
    }

    /** Délai avant la prochaine observation ; {@code -1} : aucune, on attend le prochain événement. */
    static long nextCheckMs(boolean callActive) {
        return callActive ? SETTLE_MS : -1L;
    }

    /**
     * Le service est-il « en haut » : démarré ({@code running}) OU demandé et pas encore démarré ({@code requested}).
     * Le démarrage est asynchrone : sans le drapeau « demandé », un appel fini avant {@code onStartCommand} ne recevait
     * jamais d'arrêt (le service restait au premier plan) et chaque coup d'œil pouvait redemander le démarrage.
     */
    static boolean up(boolean running, boolean requested) {
        return running || requested;
    }

    /**
     * Service de premier plan « microphone » : lancé pour la durée d'un appel seulement. Écoute éteinte ou aucun appel :
     * arrêté ; appel en cours et pas encore lancé : démarrage.
     */
    static Service service(boolean enabled, boolean callActive, boolean serviceUp) {
        if (enabled && callActive) {
            return serviceUp ? Service.NONE : Service.START;
        }
        return serviceUp ? Service.STOP : Service.NONE;
    }

    /**
     * 1.48 (lot A) : le transcripteur de l'appel (bail CALL) est pris dès la sonnerie, au même endroit que le service
     * micro, pour un appel qu'on écoute vraiment ; il est rendu à la fin de l'appel. Écoute éteinte : jamais.
     */
    static boolean sttAtRing(boolean enabled, boolean callRelevant) {
        return enabled && callRelevant;
    }

    enum StartWait { START, WAIT, REFUSE }

    /**
     * Attente au plus après le décroché si le transcripteur charge encore (le début de l'appel est alors perdu). Sous les
     * 5 s de nouvel essai de la pastille ({@code ListenTuning.START_RETRY_MAX_MS}) : le refus final passe toujours par la
     * boucle et s'écrit dans la trace (REFUS raison=modele), jamais un abandon muet de la pastille.
     */
    static final long START_WAIT_MAX_MS = 4000L;

    /**
     * Décroché, transcripteur pas prêt : START (prêt), WAIT (chargement en cours, nouvel essai par la pastille), REFUSE
     * (rien ne charge, ou plus de 4 s d'attente : la boucle refuse alors pour la raison « modele », tracée comme avant).
     */
    /** Écart au-delà duquel deux essais au décroché n'appartiennent plus à la même attente (la pastille réessaie à 500 ms). */
    static final long WAIT_GAP_MAX_MS = 1500L;

    /**
     * Durée de l'attente en cours (reprise 2 de la finition) : 0 si aucune attente, ou si le dernier essai date de plus de
     * {@link #WAIT_GAP_MAX_MS} (appel fini ou pastille abandonnée pendant l'attente : l'appel suivant repart de zéro, au
     * lieu d'être refusé tout de suite pour la raison « modele »).
     */
    static long waitedMs(long since, long lastTry, long now) {
        if (since == 0 || lastTry == 0 || now - lastTry > WAIT_GAP_MAX_MS || now < since) {
            return 0;
        }
        return now - since;
    }

    static StartWait startWait(boolean ready, boolean loading, long waitedMs) {
        if (ready) {
            return StartWait.START;
        }
        return loading && waitedMs < START_WAIT_MAX_MS ? StartWait.WAIT : StartWait.REFUSE;
    }
}
