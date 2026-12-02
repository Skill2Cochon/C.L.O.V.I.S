package app.clovis.pocket;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Appel synchrone d'une tâche postée sur un autre fil (le fil principal, depuis un appel {@code JavascriptInterface}),
 * pour que la page reçoive le VRAI résultat (relecture 1.25 : {@code startEnroll} rendait vrai avant que
 * {@code startWithName} ait tourné, et un refus n'était que journalisé). Java pur, sans Android : banc
 * {@code UiCallCheck}.
 * <p>
 * Si la tâche n'a pas commencé dans le délai, elle est abandonnée de façon sûre : elle ne s'exécutera JAMAIS (on ne
 * peut pas dire « non » à la page puis démarrer quand même). Si elle a commencé, on attend sa fin et on rend son
 * résultat. Exception de la tâche, refus du poste ou abandon : {@code fallback}.
 */
final class UiCall {
    /** Délai d'attente du fil principal par défaut. */
    static final long WAIT_MS = 2000;

    private static final int PENDING = 0;
    private static final int RUNNING = 1;
    private static final int ABANDONED = 2;

    private UiCall() {
    }

    static <T> T call(Executor poster, Callable<T> task, long waitMs, T fallback) {
        AtomicInteger state = new AtomicInteger(PENDING);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<T> result = new AtomicReference<>(fallback);
        Runnable run = () -> {
            if (!state.compareAndSet(PENDING, RUNNING)) {
                return;
            }
            try {
                result.set(task.call());
            } catch (Exception e) {
                result.set(fallback);
            } finally {
                done.countDown();
            }
        };
        try {
            poster.execute(run);
        } catch (RuntimeException e) {
            return fallback;
        }
        boolean interrupted = false;
        try {
            if (done.await(Math.max(0, waitMs), TimeUnit.MILLISECONDS)) {
                return result.get();
            }
        } catch (InterruptedException e) {
            interrupted = true;
        }
        try {
            if (state.compareAndSet(PENDING, ABANDONED)) {
                return fallback;
            }
            // Commencée : on attend sa fin (fil principal, courte), sans se laisser interrompre.
            while (true) {
                try {
                    done.await();
                    return result.get();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
