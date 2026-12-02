package app.jarvis.pocket;

import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * Règle PURE (sans Android) du rattrapage rapide du verrou (1.59) : un minuteur léger appelle
 * {@code DeviceLockReporter.syncNow} toutes les 20 s, indépendamment du récepteur de diffusions et du canal d'attente.
 * Cette classe dit seulement QUAND lancer, QUAND sauter et comment s'ARRÊTER ; l'exécution (fil, minuteur) est dans
 * {@link DeviceLockReporter}. Écran éteint ET dernier état reçu « verrouillé » : tour au repos (une seule lecture,
 * {@code isInteractive}, aucun envoi possible), toujours toutes les 20 s. Relecture 1.59 : la cadence lente de 60 s est
 * retirée ; le minuteur ne compte pas le temps de sommeil du processeur, donc un tour lent armé écran éteint pouvait
 * encore attendre jusqu'à 60 s APRÈS le rallumage et le déverrouillage (cas typique : téléphone sorti de la poche).
 * Banc : {@code LockPulseCheck}.
 */
final class LockPulse {
    /** Cadence, la même dans tous les états (relecture 1.59 : plus de cadence lente). */
    static final long FAST_MS = 20_000L;
    /** Une lecture de l'état faite il y a moins de ce délai (diffusion, sondage) dispense ce tour. */
    static final long MIN_GAP_MS = 8_000L;
    /** Plancher du nouvel essai après un tour sauté. */
    static final long RETRY_FLOOR_MS = 1_000L;

    /** Sources journalisées d'un envoi. */
    static final String SRC_BROADCAST = "diffusion";
    static final String SRC_PULSE = "rattrapage";
    static final String SRC_POLL = "sondage";
    static final String SRC_START = "démarrage";

    private boolean running;
    private boolean stopped;

    /** Démarre une fois. Faux si déjà démarré ou déjà arrêté (un arrêt est définitif). */
    synchronized boolean start() {
        if (running || stopped) {
            return false;
        }
        running = true;
        return true;
    }

    /** Arrêt propre et définitif : plus aucun tour ne doit s'exécuter ni se replanifier. */
    synchronized void stop() {
        running = false;
        stopped = true;
    }

    /** Vrai tant que le minuteur doit tourner. Un tour déjà planifié qui trouve faux ne fait rien. */
    synchronized boolean active() {
        return running;
    }

    /** Décisions d'un tour. */
    static final int TICK_SYNC = 0;
    static final int TICK_SKIP = 1;
    static final int TICK_IDLE = 2;

    /**
     * Tour au repos : écran éteint ET serveur ayant déjà reçu « verrouillé ». Écran éteint, l'état réel est forcément
     * « verrouillé » ({@code LockSync.lockedNow}), donc {@code syncNow} ne posterait rien : on s'épargne sa lecture.
     */
    static boolean idle(boolean interactive, Boolean lastSentLocked) {
        return !interactive && Boolean.TRUE.equals(lastSentLocked);
    }

    /**
     * Décision d'un tour, appelée telle quelle par {@link DeviceLockReporter} : sauter (lu il y a moins de 8 s), repos,
     * ou rattrapage ({@code syncNow}). {@code interactive} n'est lu que si le tour n'est pas sauté (fournisseur).
     */
    static int decide(long nowMs, long lastCheckMs, java.util.function.BooleanSupplier interactive,
            Boolean lastSentLocked) {
        if (skip(nowMs, lastCheckMs)) {
            return TICK_SKIP;
        }
        return idle(interactive.getAsBoolean(), lastSentLocked) ? TICK_IDLE : TICK_SYNC;
    }

    /** Délai avant le tour suivant : reste de l'écart après un saut, sinon la cadence de 20 s. */
    static long delayAfter(int decision, long nowMs, long lastCheckMs) {
        return decision == TICK_SKIP ? skipRetryMs(nowMs, lastCheckMs) : FAST_MS;
    }

    /** Sauter ce tour : l'état a été lu il y a moins de {@link #MIN_GAP_MS}. {@code lastCheckMs < 0} = jamais lu. */
    static boolean skip(long nowMs, long lastCheckMs) {
        return lastCheckMs >= 0 && nowMs >= lastCheckMs && nowMs - lastCheckMs < MIN_GAP_MS;
    }

    /** Nouvel essai après un tour sauté : quand l'écart minimal sera atteint (au moins {@link #RETRY_FLOOR_MS}). */
    static long skipRetryMs(long nowMs, long lastCheckMs) {
        long left = MIN_GAP_MS - (nowMs - lastCheckMs);
        return Math.max(RETRY_FLOOR_MS, Math.min(left, MIN_GAP_MS));
    }

    /**
     * 1.61 (F1) : un tour se replanifie TOUJOURS, même si son corps lève une exception ou une {@code Error} (qui se perdait
     * dans le {@code Future} du minuteur et l'arrêtait pour de bon). Le délai rendu par le tour sert ; sinon
     * {@code fallbackMs}. L'exception est ensuite propagée telle quelle. Une seule replanification par tour.
     */
    static void runThenReschedule(LongSupplier tick, LongConsumer reschedule, long fallbackMs) {
        long delay = fallbackMs;
        try {
            delay = tick.getAsLong();
        } finally {
            reschedule.accept(delay);
        }
    }

    /** Nom journalisé d'une diffusion d'écran ; tout le reste = « autre » (jamais le texte reçu). */
    static String broadcastName(String action) {
        if ("android.intent.action.SCREEN_OFF".equals(action)) {
            return "SCREEN_OFF";
        }
        if ("android.intent.action.SCREEN_ON".equals(action)) {
            return "SCREEN_ON";
        }
        if ("android.intent.action.USER_PRESENT".equals(action)) {
            return "USER_PRESENT";
        }
        return "autre";
    }
}
