package app.jarvis.pocket;

import app.jarvis.pocket.WaitPlan.Verdict;

/** Banc PC de {@link WaitPlan} (1.48, L3) : requête, revs, redémarrage du serveur, pauses, délai de lecture. */
public final class WaitPlanCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        WaitPlan p = WaitPlan.start();
        expect("premier tour sans attente", p.query().equals("copilot=0&outbox=0&levels=0&wait=0"));
        expect("lecture du premier tour : 15 s", p.readTimeoutMs() == 15_000);
        expect("serveur inconnu au départ", p.newServer("b1"));
        WaitPlan q = p.after("b1", 4, 2, 7);
        expect("revs adoptés, attente de 300 s", q.query().equals("copilot=4&outbox=2&levels=7&wait=300"));
        expect("délai de lecture : attente + 15 s", q.readTimeoutMs() == 315_000);
        expect("même serveur : pas nouveau", !q.newServer("b1"));
        WaitPlan r = q.after("b2", 9, 9, 9);
        expect("serveur redémarré : tout à zéro, tour sans attente", r.query().equals("copilot=0&outbox=0&levels=0&wait=0")
                && r.boot.equals("b2"));
        expect("revs négatifs ramenés à 0", q.after("b1", -3, -1, -9).query().startsWith("copilot=0&outbox=0&levels=0"));
        expect("boot absent traité comme vide", q.after(null, 1, 1, 1).first);
        expect("statuts", WaitPlan.verdict(200) == Verdict.OK && WaitPlan.verdict(401) == Verdict.UNPAIRED
                && WaitPlan.verdict(503) == Verdict.UNAVAILABLE && WaitPlan.verdict(404) == Verdict.LEGACY
                && WaitPlan.verdict(400) == Verdict.RETRY && WaitPlan.verdict(500) == Verdict.RETRY);
        expect("pause 503 : 60 s", WaitPlan.pauseMs(Verdict.UNAVAILABLE, 3000) == 60_000);
        // 1.71 : « non relié » suit le recul des erreurs (plus 10 minutes fixes : l'app restait sourde après un changement de serveur)
        expect("non relié, recul 3 s : 3 s", WaitPlan.pauseMs(Verdict.UNPAIRED, 3_000) == 3_000);
        expect("non relié, recul 12 s : 12 s", WaitPlan.pauseMs(Verdict.UNPAIRED, 12_000) == 12_000);
        expect("non relié, recul 60 s : 60 s", WaitPlan.pauseMs(Verdict.UNPAIRED, 60_000) == 60_000);
        expect("non relié : jamais plus de 60 s", WaitPlan.pauseMs(Verdict.UNPAIRED, 600_000) == 60_000
                && WaitPlan.pauseMs(Verdict.UNPAIRED, Long.MAX_VALUE) == 60_000);
        expect("non relié : jamais moins de 3 s", WaitPlan.pauseMs(Verdict.UNPAIRED, 0) == 3_000);
        expect("erreur : 3 s", WaitPlan.pauseMs(Verdict.RETRY, 0) == 3_000);
        long b = 3_000;
        StringBuilder seq = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            seq.append(b / 1000).append(' ');
            b = WaitPlan.nextBackoff(b);
        }
        expect("3 s doublé jusqu'à 60 s", seq.toString().equals("3 6 12 24 48 60 60 "));
        expect("aucun réveil périodique : l'attente est de 5 minutes", WaitPlan.WAIT_S == 300);
        System.out.println(failures == 0 ? "WaitPlanCheck OK (" + cases + " cas)"
                : "WaitPlanCheck : " + failures + " échec(s)");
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
