package app.jarvis.pocket;

/**
 * Canal d'attente unique (1.48, L3), partie pure : {@code GET /api/wait?copilot=&outbox=&levels=&wait=}. Suit les trois
 * {@code rev} et le {@code boot} du serveur (un redémarrage remet tout à zéro), décide de la requête suivante et de la
 * pause après un statut. Immuable : chaque réponse donne un nouveau plan. Premier tour sans attente (le serveur apprend
 * tout de suite l'état du verrou et de l'économiseur), ensuite 300 s d'attente : une requête toutes les 5 minutes au repos.
 */
final class WaitPlan {
    static final int WAIT_S = 300;
    static final int READ_MARGIN_S = 15;
    static final long BACKOFF_MIN_MS = 3_000L;
    static final long BACKOFF_MAX_MS = 60_000L;
    static final long UNAVAILABLE_MS = 60_000L;

    enum Verdict { OK, UNPAIRED, UNAVAILABLE, LEGACY, RETRY }

    final String boot;
    final int copilot, outbox, levels;
    final boolean first;

    private WaitPlan(String boot, int copilot, int outbox, int levels, boolean first) {
        this.boot = boot;
        this.copilot = copilot;
        this.outbox = outbox;
        this.levels = levels;
        this.first = first;
    }

    static WaitPlan start() {
        return new WaitPlan(null, 0, 0, 0, true);
    }

    String query() {
        return "copilot=" + copilot + "&outbox=" + outbox + "&levels=" + levels + "&wait=" + (first ? 0 : WAIT_S);
    }

    /** Délai de lecture de la requête : l'attente demandée plus une marge. */
    int readTimeoutMs() {
        return ((first ? 0 : WAIT_S) + READ_MARGIN_S) * 1000;
    }

    /** Vrai si cette réponse vient d'un serveur vu pour la première fois ou redémarré. */
    boolean newServer(String replyBoot) {
        return boot == null || !boot.equals(replyBoot == null ? "" : replyBoot);
    }

    /** Plan suivant après une réponse 200 : revs adoptés ; serveur redémarré : repartis de zéro. */
    WaitPlan after(String replyBoot, int copilotRev, int outboxRev, int levelsRev) {
        String b = replyBoot == null ? "" : replyBoot;
        if (newServer(b) && boot != null) {
            return new WaitPlan(b, 0, 0, 0, true);
        }
        return new WaitPlan(b, Math.max(0, copilotRev), Math.max(0, outboxRev), Math.max(0, levelsRev), false);
    }

    static Verdict verdict(int status) {
        if (status == 200) {
            return Verdict.OK;
        }
        if (status == 401) {
            return Verdict.UNPAIRED;
        }
        if (status == 503) {
            return Verdict.UNAVAILABLE;
        }
        return status == 404 ? Verdict.LEGACY : Verdict.RETRY;
    }

    /**
     * Pause avant le nouvel essai : 60 s (503), sinon l'attente d'erreur courante (3 s doublé jusqu'à 60 s), « non relié »
     * (401) compris. 1.71 : il dormait 10 minutes fixes ; après un changement de serveur (essai du serveur intégré puis
     * retour) l'app restait sourde jusqu'à 10 minutes et manquait des commandes. Reste lente : plafond de 60 s.
     */
    static long pauseMs(Verdict v, long backoffMs) {
        switch (v) {
            case UNAVAILABLE:
                return UNAVAILABLE_MS;
            default:
                return Math.max(BACKOFF_MIN_MS, Math.min(BACKOFF_MAX_MS, backoffMs));
        }
    }

    /** Erreur : 3 s doublé jusqu'à 60 s. */
    static long nextBackoff(long backoffMs) {
        return Math.min(BACKOFF_MAX_MS, Math.max(BACKOFF_MIN_MS, backoffMs) * 2);
    }
}
