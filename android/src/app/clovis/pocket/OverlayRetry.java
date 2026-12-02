package app.clovis.pocket;

import app.clovis.pocket.CallPrompt.Show;
import app.clovis.pocket.CallPrompt.St;

/**
 * Refus d'ajout d'une fenêtre d'appel (1.36, lot 4, reprise après relecture) : pur. Une forme refusée n'est pas
 * redemandée tant que la machine demande la même (sinon : ajout refusé, coup d'œil, ajout refusé... sans pause sur le fil
 * principal pendant toute la sonnerie), et le coup d'œil immédiat n'a de sens que là où la machine lit le refus.
 */
final class OverlayRetry {
    private OverlayRetry() {
    }

    /** Vrai si l'ajout de {@code requested} peut être tenté (pas déjà refusé tel quel). */
    static boolean retry(Show requested, Show refused) {
        return requested != refused;
    }

    /** Vrai si la machine lit le refus de fenêtre dans cet état (pastille ou rond automatique). */
    static boolean pokeAfterRefusal(St state) {
        return state == St.ASKING || state == St.AUTO_WAIT;
    }
}
