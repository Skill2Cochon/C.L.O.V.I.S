package app.clovis.pocket;

import java.util.ArrayList;
import java.util.List;

/**
 * Registre du cœur du processus (1.48, lot A), comme {@link ListenHub} : le cœur courant et une file de rappels joués
 * quand il est prêt. Fil principal seulement.
 */
final class CoreHub {
    static volatile ClovisCore core;
    private static final List<Runnable> waiting = new ArrayList<>();

    private CoreHub() {
    }

    /** Joue {@code r} tout de suite si le cœur est prêt, sinon dès qu'il le sera. */
    static void whenReady(Runnable r) {
        if (core != null) {
            r.run();
            return;
        }
        waiting.add(r);
    }

    /** Retire un rappel encore en attente (service arrêté avant que le cœur soit prêt). */
    static void cancel(Runnable r) {
        waiting.remove(r);
    }

    /** Le cœur est prêt : il est publié, puis les rappels en attente sont joués dans l'ordre. */
    static void publish(ClovisCore ready) {
        core = ready;
        List<Runnable> due = new ArrayList<>(waiting);
        waiting.clear();
        for (Runnable r : due) {
            r.run();
        }
    }

    static void clear(ClovisCore stopping) {
        if (core == stopping) {
            core = null;
        }
    }
}
