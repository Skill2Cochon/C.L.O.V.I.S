package app.clovis.pocket;

/**
 * Table pure du « bon serveur » au démarrage de la page (cahier termux2 § D5, R2, R3) : aucune requête ici, l'appelant
 * ne la fait que si {@link #shouldQuery} le permet puis passe le statut HTTP. Aucun import android.*.
 */
final class HostCheck {
    /** Statut à passer quand rien n'a répondu (ou qu'aucune requête n'a été faite). */
    static final int NO_ANSWER = 0;
    /** Valeur du champ « host » de /api/settings pour le serveur intégré. */
    static final String HOST_APP = "app";

    enum Decision {
        /** Continuer d'attendre (rien de prêt, ou 401 d'un autre serveur que le nôtre). */
        WAIT,
        /** Le serveur intégré répond avec notre clé : ouvrir la page. */
        PAGE,
        /** « Un autre serveur tient la place » : bouton de retour à Termux. */
        OTHER_SERVER,
        /** 401 avec notre processus vivant : refaire le dépôt puis relancer (une fois par génération de boot). */
        RESTART,
        /** 401 encore après la relance : « Le serveur intégré ne reconnaît pas encore la clé », Réessayer / Termux. */
        KEY_REFUSED,
        /** Mode termux, processus :serveur encore vivant : en demander l'arrêt (une fois par génération), aucun serveur accepté. */
        STOP_STRAY,
        /** Mode termux, processus absent : le code existant décide, rien de changé. */
        LEGACY
    }

    private HostCheck() {
    }

    private static boolean isApp(String mode) {
        return ServerLauncherCore.MODE_APP.equals(mode);
    }

    /** La requête avec clé n'est faite que si le processus :serveur vit et que le port n'est pas tenu par un autre. */
    static boolean shouldQuery(String mode, boolean processAlive, boolean portHeld) {
        return isApp(mode) && processAlive && !portHeld;
    }

    /**
     * Décision du tour de boucle. Mode termux : tant que :serveur vit, aucun serveur n'est accepté et son arrêt est demandé
     * (STOP_STRAY, relecture 02 constat 4) ; sinon le code d'aujourd'hui décide. Mode app : port tenu = autre serveur ; sans
     * requête possible = attente ; 200 + host « app » = page ; 200 autre hôte = autre serveur ; 401 avec host « app » =
     * relance une fois, puis clé non reconnue ; un 401 sans host « app » (Termux, ancienne version) = attente (constat 1) ;
     * le reste = attente.
     */
    static Decision decide(String mode, boolean processAlive, boolean portHeld, int status, String host, boolean restartDone) {
        if (!isApp(mode)) {
            return processAlive ? Decision.STOP_STRAY : Decision.LEGACY;
        }
        if (portHeld) {
            return Decision.OTHER_SERVER;
        }
        if (!processAlive) {
            return Decision.WAIT;
        }
        if (status == 200) {
            return HOST_APP.equals(host) ? Decision.PAGE : Decision.OTHER_SERVER;
        }
        if (status == 401) {
            if (!HOST_APP.equals(host)) {
                return Decision.WAIT;   // le 401 est celui de Termux (ou d'un serveur sans « host ») : jamais de relance ni de message « clé »
            }
            return restartDone ? Decision.KEY_REFUSED : Decision.RESTART;
        }
        return Decision.WAIT;
    }

    /**
     * Pré-décision sans requête de {@code HeadlessRun.ensureServer} : en mode app, port tenu ou processus absent = pas
     * encore prêt (il continue d'attendre et de demander {@code ensure}) ; en mode termux, inchangé (toujours vrai ici).
     */
    static boolean headlessReady(String mode, boolean processAlive, boolean portHeld) {
        return !isApp(mode) || (processAlive && !portHeld);
    }

    /** L'arrêt du :serveur errant n'est demandé qu'une fois par génération de boot. */
    static boolean mustStopStray(Decision decision, boolean alreadyAsked) {
        return decision == Decision.STOP_STRAY && !alreadyAsked;
    }

    // ---- HeadlessRun (relecture 02, constat 2)

    /** Mode app et port tenu par un autre serveur : la commande échoue net, sans relancer CPython ni attendre. */
    static boolean headlessBlocked(String mode, boolean portHeld) {
        return isApp(mode) && portHeld;
    }

    /** {@code ensure} n'est redemandé qu'en mode app, processus absent et port non tenu (jamais en boucle sur un port tenu). */
    static boolean headlessShouldEnsure(String mode, boolean processAlive, boolean portHeld) {
        return isApp(mode) && !processAlive && !portHeld;
    }

    /** La requête de contrôle (celle de ServerGate) est due : mode app et pas encore confirmée pour cette commande. */
    static boolean headlessNeedsQuery(String mode, boolean confirmed) {
        return isApp(mode) && !confirmed;
    }

    /** Réponse de contrôle bonne = celle qui ouvre la page : 200 avec host « app » (même décision que {@link #decide}). */
    static boolean headlessAnswerGood(String mode, boolean processAlive, boolean portHeld, int status, String host) {
        return decide(mode, processAlive, portHeld, status, host, false) == Decision.PAGE;
    }
}
