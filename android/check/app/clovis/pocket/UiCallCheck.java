package app.clovis.pocket;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Banc Java pur (lancé par build.sh) de {@link UiCall} : le pont de la page rend le vrai résultat d'une tâche du fil
 * principal (cas de {@code startEnroll} quand une séance est déjà active), une tâche abandonnée au délai ne
 * s'exécute jamais après coup, une tâche commencée est attendue. Code de sortie 1 si un cas échoue.
 */
public final class UiCallCheck {
    private static int failures;
    private static int total;

    private UiCallCheck() {
    }

    public static void main(String[] args) throws Exception {
        Executor inline = Runnable::run;
        expect("tâche immédiate : vrai rendu", Boolean.TRUE.equals(UiCall.call(inline, () -> true, 100, false)));
        // Défaut de la relecture : séance déjà active -> startWithName rend faux ; la page doit recevoir faux.
        expect("séance déjà active : faux rendu (et non vrai)",
                Boolean.FALSE.equals(UiCall.call(inline, () -> false, 100, true)));
        expect("exception de la tâche : repli", Boolean.FALSE.equals(UiCall.call(inline, () -> {
            throw new IllegalStateException("x");
        }, 100, false)));
        Executor refusing = r -> {
            throw new java.util.concurrent.RejectedExecutionException("fermé");
        };
        expect("poste refusé : repli", Boolean.FALSE.equals(UiCall.call(refusing, () -> true, 100, false)));

        // Fil principal occupé : la tâche n'a pas commencé au délai -> faux, et elle ne tournera jamais ensuite.
        List<Runnable> parked = new ArrayList<>();
        AtomicInteger runs = new AtomicInteger();
        long t0 = System.nanoTime();
        Boolean late = UiCall.call(parked::add, () -> {
            runs.incrementAndGet();
            return true;
        }, 60, false);
        long waited = (System.nanoTime() - t0) / 1_000_000;
        expect("fil occupé : repli au délai", Boolean.FALSE.equals(late) && waited >= 50 && waited < 1500);
        for (Runnable r : parked) {
            r.run();
        }
        expect("tâche abandonnée : jamais exécutée après coup", runs.get() == 0 && parked.size() == 1);

        // Tâche commencée avant le délai mais plus longue que lui : on attend sa fin et on rend son résultat.
        Executor thread = r -> new Thread(r, "faux-fil-principal").start();
        Boolean slow = UiCall.call(thread, () -> {
            Thread.sleep(150);
            return true;
        }, 30, false);
        expect("tâche commencée et lente : vrai résultat attendu", Boolean.TRUE.equals(slow));

        // Fil à part rapide : résultat normal.
        expect("fil à part rapide : résultat rendu", Boolean.TRUE.equals(UiCall.call(thread, () -> true, 1000, false)));

        // Interruption pendant l'attente d'une tâche non commencée : repli, drapeau d'interruption rendu.
        List<Runnable> parked2 = new ArrayList<>();
        Thread.currentThread().interrupt();
        Boolean interrupted = UiCall.call(parked2::add, () -> true, 1000, false);
        boolean flag = Thread.interrupted();
        expect("interruption : repli et drapeau conservé", Boolean.FALSE.equals(interrupted) && flag);
        for (Runnable r : parked2) {
            r.run();
        }

        if (failures > 0) {
            System.out.println("UiCallCheck : " + failures + " échec(s) sur " + total);
            System.exit(1);
        }
        System.out.println("UiCallCheck : " + total + "/" + total + " OK");
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }
}
