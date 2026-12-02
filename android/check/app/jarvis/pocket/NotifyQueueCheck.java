package app.jarvis.pocket;

import java.util.List;

/** Banc PC de {@link NotifyQueue} (1.48, L3) : borne de 50, ordre, vidage, statuts à renvoyer. */
public final class NotifyQueueCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        NotifyQueue<Integer> q = new NotifyQueue<>();
        expect("capacité 50", NotifyQueue.CAPACITY == 50);
        for (int i = 0; i < 50; i++) {
            q.offer(i);
        }
        expect("50 gardés", q.size() == 50);
        expect("le 51e fait sortir le plus vieux", q.offer(50) == 1 && q.size() == 50);
        List<Integer> all = q.drain();
        expect("ordre du plus ancien au plus récent", all.get(0) == 1 && all.get(49) == 50);
        expect("vidée après drain", q.size() == 0 && q.drain().isEmpty());
        expect("null ignoré", q.offer(null) == 0 && q.size() == 0);
        NotifyQueue<String> small = new NotifyQueue<>(2);
        small.offer("a");
        small.offer("b");
        small.offer("c");
        expect("borne choisie", small.drain().equals(java.util.Arrays.asList("b", "c")));
        // renvoi : l'échec du 2e ne perd ni le 2e ni les suivants, ordre gardé
        NotifyQueue<Integer> r = new NotifyQueue<>();
        for (int i = 1; i <= 5; i++) {
            r.offer(i);
        }
        int[] calls = {0};
        int sent = NotifyQueue.resend(r, v -> ++calls[0] == 2 ? -1 : 202);
        expect("renvoi : 1 envoyé, arrêt au 1er échec", sent == 1 && calls[0] == 2);
        expect("renvoi : 2 à 5 restent, dans l'ordre", r.drain().equals(java.util.Arrays.asList(2, 3, 4, 5)));
        r.offer(7);
        expect("renvoi : tout part si tout passe", NotifyQueue.resend(r, v -> 202) == 1 && r.size() == 0);
        expect("réseau et pannes : renvoi", NotifyQueue.retryable(-1) && NotifyQueue.retryable(0)
                && NotifyQueue.retryable(500) && NotifyQueue.retryable(502) && NotifyQueue.retryable(504)
                && NotifyQueue.retryable(408) && NotifyQueue.retryable(429));
        expect("refus définitifs : pas de renvoi", !NotifyQueue.retryable(202) && !NotifyQueue.retryable(400)
                && !NotifyQueue.retryable(401) && !NotifyQueue.retryable(403) && !NotifyQueue.retryable(503));
        System.out.println(failures == 0 ? "NotifyQueueCheck OK (" + cases + " cas)"
                : "NotifyQueueCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
