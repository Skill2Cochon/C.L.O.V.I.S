package app.clovis.pocket;

import java.util.concurrent.atomic.AtomicInteger;

/** Banc PC (java pur) de {@link OutboxLedger} : id rejoué refusé, capacité 100, nouveau boot, plusieurs fils. */
public final class OutboxLedgerCheck {
    private static int failures;

    public static void main(String[] args) throws Exception {
        OutboxLedger ledger = new OutboxLedger();
        expect("première prise acceptée", ledger.claim("boot-a", "o1"));
        expect("id rejoué refusé", !ledger.claim("boot-a", "o1"));
        expect("autre id accepté", ledger.claim("boot-a", "o2"));
        expect("id vide ou nul refusé", !ledger.claim("boot-a", "") && !ledger.claim("boot-a", null));

        for (int i = 3; i <= OutboxLedger.CAPACITY + 10; i++) {
            ledger.claim("boot-a", "o" + i);
        }
        expect("capacité bornée à " + OutboxLedger.CAPACITY, ledger.size() == OutboxLedger.CAPACITY);
        expect("le plus récent reste refusé", !ledger.claim("boot-a", "o" + (OutboxLedger.CAPACITY + 10)));
        expect("le plus ancien est oublié", ledger.claim("boot-a", "o1"));

        expect("nouveau boot : o2 repris (ids repartis)", ledger.claim("boot-b", "o2"));
        expect("nouveau boot : registre vidé", ledger.size() == 1);
        expect("nouveau boot : rejeu refusé", !ledger.claim("boot-b", "o2"));

        OutboxLedger shared = new OutboxLedger();
        AtomicInteger wins = new AtomicInteger();
        Thread[] pool = new Thread[8];
        for (int t = 0; t < pool.length; t++) {
            pool[t] = new Thread(() -> {
                for (int i = 0; i < 50; i++) {
                    if (shared.claim("boot-c", "o" + i)) {
                        wins.incrementAndGet();
                    }
                }
            });
            pool[t].start();
        }
        for (Thread t : pool) {
            t.join();
        }
        expect("8 fils x 50 ids : un seul gagnant chacun (" + wins.get() + ")", wins.get() == 50);

        System.out.println(failures == 0 ? "OutboxLedgerCheck OK" : "OutboxLedgerCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
