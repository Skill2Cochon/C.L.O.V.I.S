package app.clovis.pocket;

/**
 * Décision pure (sans Android) : « faut-il dire au serveur si le téléphone est verrouillé, et quoi ? ».
 * Le dernier état ENVOYÉ AVEC SUCCÈS est retenu ; un envoi en échec n'y touche pas, donc il est retenté au tour
 * suivant. Banc : {@code LockSyncCheck}. Une instance partagée par {@link DeviceLockReporter}.
 */
final class LockSync {
    private Boolean lastOk;

    /** Écran rallumé : toujours l'état réel du moment. */
    Boolean atScreenOn(boolean actualLocked) {
        return actualLocked;
    }

    /** Tour de sondage : l'état réel s'il diffère du dernier état reçu par le serveur, sinon rien (null). */
    synchronized Boolean atPoll(boolean actualLocked) {
        return lastOk != null && lastOk == actualLocked ? null : actualLocked;
    }

    /** Résultat d'un envoi : seul un succès change le dernier état connu du serveur. */
    synchronized void sent(boolean state, boolean success) {
        if (success) {
            lastOk = state;
        }
    }

    /** 1.59 : dernier état reçu avec succès par le serveur ({@code null} = inconnu), pour la cadence du rattrapage. */
    synchronized Boolean lastOk() {
        return lastOk;
    }

    /** Serveur redémarré ou vu pour la première fois : il ne sait plus rien. */
    synchronized void forget() {
        lastOk = null;
    }

    /**
     * 1.41 : état du verrou pour toute livraison vocale. Gardien d'écran absent (inconnu) = verrouillé, jamais
     * déverrouillé par défaut. Un {@code false} réel du gardien reste « déverrouillé ».
     */
    static boolean assumedLocked(boolean keyguardKnown, boolean deviceLocked) {
        return !keyguardKnown || deviceLocked;
    }

    /**
     * 1.41 : état annoncé au serveur par {@link DeviceLockReporter} : verrou affiché OU écran éteint. Un service système
     * absent (gardien ou alimentation) = état inconnu = verrouillé, jamais un « déverrouillé » CONNU.
     */
    static boolean lockedNow(boolean keyguardKnown, boolean keyguardLocked, boolean powerKnown, boolean interactive) {
        return !keyguardKnown || keyguardLocked || !powerKnown || !interactive;
    }

    /** Succès = statut HTTP 2xx. 0 = pas de réponse. */
    static boolean ok(int status) {
        return status >= 200 && status < 300;
    }
}
