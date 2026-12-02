package app.clovis.pocket;

import java.util.ArrayList;
import java.util.List;

/**
 * 1.57 : liste des abonnés au déverrouillage ({@code USER_PRESENT}). Remplace le rappel unique de
 * {@link DeviceLockReporter} : le topo du matin et les signaux des routines l'écoutent tous deux. Pur : aucun Android.
 * Une exception d'un abonné est attrapée et n'empêche pas les suivants.
 */
final class UnlockFanout {
    private final List<Runnable> subscribers = new ArrayList<>();

    synchronized void add(Runnable r) {
        if (r != null) {
            subscribers.add(r);
        }
    }

    synchronized void clear() {
        subscribers.clear();
    }

    synchronized int size() {
        return subscribers.size();
    }

    /** Appelle chaque abonné dans l'ordre d'ajout (copie de la liste : aucune modification pendant l'itération). */
    int fire() {
        List<Runnable> copy;
        synchronized (this) {
            copy = new ArrayList<>(subscribers);
        }
        int failures = 0;
        for (Runnable r : copy) {
            try {
                r.run();
            } catch (RuntimeException e) {
                failures++;
            }
        }
        return failures;
    }
}
