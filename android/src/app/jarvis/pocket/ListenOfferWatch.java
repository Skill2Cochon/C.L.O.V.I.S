package app.jarvis.pocket;

import android.os.Handler;

/**
 * Coups d'œil sur les appels (1.36, lots 3b et 4, 1.48 L4) : cadence seulement. 1.48 : plus de sondage 500 ms / 2 s.
 * Un coup d'œil part à chaque ÉVÉNEMENT ({@link #poke} : avis d'appel vu ou retiré, mode audio changé, enregistrement
 * changé, réglages relus) ; pendant un appel seulement, une relance unique ({@link CallListenPolicy}). Avant la 1.48 :
 * toutes les 500 ms dès qu'un avis d'appel existait, sinon toutes les 2 s. Tourne SEULEMENT tant que l'écoute est allumée et qu'au moins une appli est
 * choisie. Ne décide rien et ne démarre rien : {@link ListenCalls} lit, {@link CallPrompt} décide. Fil principal.
 */
final class ListenOfferWatch {
    interface Poller {
        /** Un coup d'œil ; vrai si la cadence rapide est voulue (appel ou avis en cours). */
        boolean poll();
    }

    private final Handler main;
    private final Poller poller;
    private final Runnable tick = this::tick;
    private boolean active;

    ListenOfferWatch(Handler main, Poller poller) {
        this.main = main;
        this.poller = poller;
    }

    boolean active() {
        return active;
    }

    void start() {
        if (!active) {
            active = true;
            main.removeCallbacks(tick);
            main.post(tick);
        }
    }

    void stop() {
        active = false;
        main.removeCallbacks(tick);
    }

    /** Coup d'œil immédiat (fil principal ; les autres fils passent par le Handler). */
    void poke() {
        if (active) {
            main.removeCallbacks(tick);
            main.post(tick);
        }
    }

    private void tick() {
        if (!active) {
            return;
        }
        boolean callActive = poller.poll();
        // 1.48 (L4) : par événement. Au repos aucun minuteur ; pendant un appel seulement, une relance unique.
        long next = CallListenPolicy.nextCheckMs(callActive);
        if (active && next > 0) {
            main.postDelayed(tick, next);
        }
    }
}
