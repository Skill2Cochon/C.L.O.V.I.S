package app.jarvis.pocket;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Délai glissant d'une exécution sans interface (décision 1) : le suivi s'arrête {@code idleMs} après le DERNIER
 * événement reçu, avec un garde absolu {@code maxMs} depuis le départ. Règle pure ; {@link Activity} garde l'heure du
 * dernier événement de chaque exécution pour que le pont du copilote applique la même règle.
 */
final class RunDeadline {
    private RunDeadline() {
    }

    /** Vrai quand le suivi doit s'arrêter. {@code lastEventMs} avant le départ (ou 0) vaut « aucun événement ». */
    static boolean expired(long startMs, long lastEventMs, long nowMs, long idleMs, long maxMs) {
        long last = Math.max(startMs, lastEventMs);
        return nowMs - startMs >= maxMs || nowMs - last >= idleMs;
    }

    static boolean expired(long startMs, long lastEventMs, long nowMs) {
        return expired(startMs, lastEventMs, nowMs, Config.HEADLESS_RUN_MS, Config.HEADLESS_RUN_MAX_MS);
    }

    /** Événements du serveur qui prouvent que la demande avance (un événement étranger, comme une notification, non). */
    static boolean extendsRun(String eventType) {
        switch (eventType == null ? "" : eventType) {
            case "step":
            case "reply":
            case "confirm":
            case "error":
            case "auto":
                return true;
            default:
                return false;
        }
    }

    /**
     * Fin du suivi après un lot d'événements : un « idle » a été vu (sans activité après lui dans le lot) ET le serveur
     * n'a plus rien en cours ni en file. Le serveur émet « idle » après CHAQUE demande : une commande mise en file
     * derrière une autre ne doit pas s'arrêter sur le « idle » de la demande en cours.
     */
    static boolean finished(boolean idleSeen, boolean busy, int queue) {
        return idleSeen && !busy && queue <= 0;
    }

    /** Une carte de CETTE exécution attend encore une réponse : le délai glissant ne doit pas la retirer. */
    static boolean holdsRun(boolean awaiting, boolean confirmShown) {
        return awaiting && confirmShown;
    }

    /** Heure (elapsedRealtime) du dernier événement utile de chaque exécution, par numéro de run. */
    static final class Activity {
        private static final ConcurrentHashMap<Integer, Long> LAST = new ConcurrentHashMap<>();

        private Activity() {
        }

        static void touch(int run, long nowMs) {
            LAST.put(run, nowMs);
        }

        static long last(int run) {
            Long value = LAST.get(run);
            return value == null ? 0 : value;
        }

        static void forget(int run) {
            LAST.remove(run);
        }
    }
}
