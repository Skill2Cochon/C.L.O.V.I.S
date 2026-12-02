package app.jarvis.pocket;

/**
 * Banc d'essai PC (hors APK) de la décision de la puce « Claude travaille » (1.34) : début, rafraîchi, fin, expiré,
 * écarté par l'utilisateur. Les valeurs attendues sont écrites en dur ici (chaînes, durées).
 * usage : WorkDecisionCheck
 */
public final class WorkDecisionCheck {
    private static int failures;
    private static final String START = "app.jarvis.pocket.WORK_START";
    private static final String END = "app.jarvis.pocket.WORK_END";
    private static final String DISMISS = "app.jarvis.pocket.WORK_DISMISSED";
    private static final long MIN = 60000L;

    public static void main(String[] args) {
        contract();
        lifecycle();
        refresh();
        expiry();
        dismissal();
        restored();
        unknown();
        System.out.println(failures == 0 ? "WorkDecisionCheck OK" : "WorkDecisionCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void contract() {
        expect("actions du contrat", "app.jarvis.pocket.WORK_START".equals(WorkDecision.ACTION_START)
                && "app.jarvis.pocket.WORK_END".equals(WorkDecision.ACTION_END)
                && "app.jarvis.pocket.WORK_DISMISSED".equals(WorkDecision.ACTION_DISMISSED));
        expect("textes neutres", "Travail en cours".equals(WorkDecision.TITLE)
                && "Claude travaille…".equals(WorkDecision.TEXT) && "En cours".equals(WorkDecision.CHIP));
        expect("durée de vie : 10 minutes", WorkDecision.LIFETIME_MS == 600000L);
    }

    private static void lifecycle() {
        WorkDecision d = new WorkDecision();
        expect("état initial : inactif", !d.isActive() && !d.isDismissed());
        expect("début -> STARTED", d.onSignal(START, 1000) == WorkDecision.Outcome.STARTED && d.isActive());
        expect("fin -> ENDED", d.onSignal(END, 2000) == WorkDecision.Outcome.ENDED && !d.isActive());
        expect("fin sans rien en cours -> IGNORED", d.onSignal(END, 3000) == WorkDecision.Outcome.IGNORED);
        expect("nouveau début après fin -> STARTED", d.onSignal(START, 4000) == WorkDecision.Outcome.STARTED);
    }

    private static void refresh() {
        WorkDecision d = new WorkDecision();
        d.onSignal(START, 0);
        expect("deuxième début à 5 min -> REFRESHED", d.onSignal(START, 5 * MIN) == WorkDecision.Outcome.REFRESHED);
        expect("rafraîchi : encore vivant à 14 min 59 s", d.tick(15 * MIN - 1) == WorkDecision.Outcome.IGNORED && d.isActive());
        expect("rafraîchi : fin de vie à 15 min pile (5 + 10)", d.tick(15 * MIN) == WorkDecision.Outcome.EXPIRED);
    }

    private static void expiry() {
        WorkDecision d = new WorkDecision();
        d.onSignal(START, 0);
        expect("vivant à 9 min 59 s", d.tick(10 * MIN - 1) == WorkDecision.Outcome.IGNORED && d.isActive());
        expect("expiré à 10 min pile", d.tick(10 * MIN) == WorkDecision.Outcome.EXPIRED && !d.isActive());
        expect("expiration signalée une seule fois", d.tick(11 * MIN) == WorkDecision.Outcome.IGNORED);
        expect("début après expiration -> STARTED", d.onSignal(START, 12 * MIN) == WorkDecision.Outcome.STARTED);
        WorkDecision e = new WorkDecision();
        e.onSignal(START, 0);
        expect("début après 20 min sans tick -> STARTED (pas REFRESHED)",
                e.onSignal(START, 20 * MIN) == WorkDecision.Outcome.STARTED);
        d.onSignal(END, 12 * MIN + 1);
        expect("écart sans rien en cours après fin -> IGNORED", d.onSignal(DISMISS, 13 * MIN) == WorkDecision.Outcome.IGNORED);
        WorkDecision f = new WorkDecision();
        expect("tick sans rien en cours -> IGNORED", f.tick(99 * MIN) == WorkDecision.Outcome.IGNORED);
    }

    private static void dismissal() {
        WorkDecision d = new WorkDecision();
        d.onSignal(START, 0);
        expect("écart -> DISMISSED", d.onSignal(DISMISS, 1000) == WorkDecision.Outcome.DISMISSED
                && !d.isActive() && d.isDismissed());
        expect("début après écart -> IGNORED (rien reposté)", d.onSignal(START, 2000) == WorkDecision.Outcome.IGNORED);
        expect("encore un début -> IGNORED", d.onSignal(START, 3000 + 20 * MIN) == WorkDecision.Outcome.IGNORED);
        expect("toujours écarté", d.isDismissed() && !d.isActive());
        expect("fin après écart -> IGNORED mais lève l'écart",
                d.onSignal(END, 4000) == WorkDecision.Outcome.IGNORED && !d.isDismissed());
        expect("début après fin -> STARTED", d.onSignal(START, 5000) == WorkDecision.Outcome.STARTED);
        WorkDecision e = new WorkDecision();
        expect("écart sans rien en cours -> IGNORED, pas d'écart retenu",
                e.onSignal(DISMISS, 0) == WorkDecision.Outcome.IGNORED && !e.isDismissed());
        expect("... et un début passe", e.onSignal(START, 1) == WorkDecision.Outcome.STARTED);
    }

    /** Processus tué entre le début et l'écart : l'état est restauré depuis les préférences. */
    private static void restored() {
        WorkDecision d = new WorkDecision();
        d.restore(true, false, 10 * MIN, 0);
        expect("restauré actif : écart -> DISMISSED",
                d.onSignal(DISMISS, 1000) == WorkDecision.Outcome.DISMISSED && d.isDismissed());
        expect("restauré, écarté : début -> IGNORED", d.onSignal(START, 2000) == WorkDecision.Outcome.IGNORED);
        WorkDecision e = new WorkDecision();
        e.restore(false, true, 0, 5000);
        expect("restauré écarté : début -> IGNORED", e.onSignal(START, 5001) == WorkDecision.Outcome.IGNORED);
        expect("restauré écarté : fin lève l'écart", e.onSignal(END, 5002) == WorkDecision.Outcome.IGNORED
                && !e.isDismissed());
        expect("... puis début -> STARTED", e.onSignal(START, 5003) == WorkDecision.Outcome.STARTED);
        WorkDecision f = new WorkDecision();
        f.restore(true, false, 3 * 60 * MIN, 1000);
        expect("échéance impossible (horloge repartie) -> inactif", !f.isActive());
        WorkDecision g = new WorkDecision();
        g.restore(true, false, 10 * MIN, 0);
        expect("restauré actif : expire à 10 min", g.tick(10 * MIN) == WorkDecision.Outcome.EXPIRED);
        WorkDecision h = new WorkDecision();
        h.onSignal(START, 7000);
        expect("expiresAt exposé", h.expiresAt() == 7000 + 600000L);
    }

    private static void unknown() {
        for (String bad : new String[] {null, "", "app.jarvis.pocket.work_start", " app.jarvis.pocket.WORK_START",
                "android.intent.action.BOOT_COMPLETED"}) {
            WorkDecision d = new WorkDecision();
            expect("action inconnue ignorée : « " + bad + " »",
                    d.onSignal(bad, 0) == WorkDecision.Outcome.IGNORED && !d.isActive());
        }
    }
}
