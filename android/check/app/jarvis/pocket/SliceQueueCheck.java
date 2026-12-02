package app.jarvis.pocket;

/** Banc d'essai PC de {@link SliceQueue} : une tranche en calcul, une en attente, la suivante jetée et comptée. */
public final class SliceQueueCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        basic();
        overflow();
        failure();
        immutability();
        System.out.println(failures == 0 ? "SliceQueueCheck OK (" + cases + " cas)"
                : "SliceQueueCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void basic() {
        SliceQueue<String> q = SliceQueue.empty();
        expect("file vide : pas occupée, 0 en attente", !q.busy() && q.pending() == 0 && q.untranscribed() == 0);
        SliceQueue.Result<String> r1 = q.offer("a");
        expect("1re tranche : calcul tout de suite", "a".equals(r1.start) && r1.dropped == null && r1.queue.busy());
        SliceQueue.Result<String> r2 = r1.queue.offer("b");
        expect("2e tranche : en attente", r2.start == null && r2.dropped == null && r2.queue.pending() == 1);
        SliceQueue.Result<String> d1 = r2.queue.done();
        expect("fin du calcul : la suivante démarre", "b".equals(d1.start) && d1.queue.busy() && d1.queue.pending() == 0);
        SliceQueue.Result<String> d2 = d1.queue.done();
        expect("fin de la dernière : file libre", d2.start == null && !d2.queue.busy());
        expect("done sur file vide : sans effet", SliceQueue.<String>empty().done().start == null);
    }

    private static void overflow() {
        SliceQueue.Result<String> r = SliceQueue.<String>empty().offer("a");
        r = r.queue.offer("b");
        SliceQueue.Result<String> third = r.queue.offer("c");
        expect("3e tranche : jetée (la nouvelle)", "c".equals(third.dropped) && third.start == null);
        expect("jetée : comptée non transcrite", third.queue.untranscribed() == 1 && third.queue.pending() == 1);
        SliceQueue.Result<String> fourth = third.queue.offer("d");
        expect("4e tranche : jetée aussi, compteur 2", "d".equals(fourth.dropped) && fourth.queue.untranscribed() == 2);
        SliceQueue.Result<String> next = fourth.queue.done();
        expect("la tranche en attente est celle gardée (b)", "b".equals(next.start));
        expect("compteur gardé après done", next.queue.untranscribed() == 2);
    }

    private static void failure() {
        SliceQueue.Result<String> r = SliceQueue.<String>empty().offer("a").queue.offer("b");
        SliceQueue.Result<String> f = r.queue.failed();
        expect("échec de Parakeet : comptée non transcrite", f.queue.untranscribed() == 1);
        expect("échec : la suivante démarre quand même", "b".equals(f.start));
        SliceQueue.Result<String> f2 = f.queue.failed();
        expect("échec de la dernière : file libre, compteur 2",
                f2.start == null && !f2.queue.busy() && f2.queue.untranscribed() == 2);
    }

    private static void immutability() {
        SliceQueue<String> q = SliceQueue.empty();
        SliceQueue.Result<String> r = q.offer("a");
        expect("l'ancienne file n'a pas bougé", !q.busy() && r.queue.busy());
        SliceQueue<String> two = r.queue.offer("b").queue;
        two.done();
        expect("done ne modifie pas la file source", two.pending() == 1 && two.busy());
    }
}
