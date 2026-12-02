package app.clovis.pocket;

/** Banc PC (java pur) de {@link LockPulse} : cadence, saut et arrêt propre du rattrapage rapide du verrou. */
public final class LockPulseCheck {
    private static int failures;

    public static void main(String[] args) {
        expect("cadence normale : 20 s", LockPulse.FAST_MS == 20_000L);
        reschedule();
        // Relecture 1.59 : plus de cadence lente ; écran éteint et « verrouillé » reçu = tour au repos, toujours 20 s.
        expect("repos : écran éteint ET verrouillé reçu", LockPulse.idle(false, true));
        expect("pas de repos : écran allumé", !LockPulse.idle(true, true) && !LockPulse.idle(true, false)
                && !LockPulse.idle(true, null));
        expect("pas de repos : écran éteint, état inconnu ou déverrouillé", !LockPulse.idle(false, null)
                && !LockPulse.idle(false, false));
        // Cas du défaut corrigé : sorti de la poche (éteint + verrouillé reçu), le tour suivant n'attend jamais 60 s.
        expect("repos : prochain tour à 20 s, jamais 60 s",
                LockPulse.delayAfter(LockPulse.decide(100_000L, 50_000L, () -> false, true), 100_000L, 50_000L) == 20_000L);
        expect("rattrapage : prochain tour à 20 s",
                LockPulse.delayAfter(LockPulse.decide(100_000L, 50_000L, () -> true, true), 100_000L, 50_000L) == 20_000L);
        expect("décision : écran allumé = rattrapage",
                LockPulse.decide(100_000L, 50_000L, () -> true, true) == LockPulse.TICK_SYNC);
        expect("décision : éteint, déverrouillé reçu = rattrapage",
                LockPulse.decide(100_000L, 50_000L, () -> false, false) == LockPulse.TICK_SYNC);
        expect("décision : éteint, verrouillé reçu = repos",
                LockPulse.decide(100_000L, 50_000L, () -> false, true) == LockPulse.TICK_IDLE);
        boolean[] read = {false};
        int skipped = LockPulse.decide(12_000L, 10_000L, () -> { read[0] = true; return true; }, null);
        expect("décision : lu il y a 2 s = saut, sans lire l'écran", skipped == LockPulse.TICK_SKIP && !read[0]);
        expect("saut : nouvel essai au reste de l'écart",
                LockPulse.delayAfter(skipped, 12_000L, 10_000L) == 6_000L);

        expect("jamais lu : on ne saute pas", !LockPulse.skip(5_000L, -1L));
        expect("lu il y a 2 s : on saute", LockPulse.skip(12_000L, 10_000L));
        expect("lu il y a 7,9 s : on saute", LockPulse.skip(17_900L, 10_000L));
        expect("lu il y a 8 s pile : on ne saute plus", !LockPulse.skip(18_000L, 10_000L));
        expect("lu il y a 20 s : on ne saute pas", !LockPulse.skip(30_000L, 10_000L));
        expect("horloge qui recule : on ne saute pas", !LockPulse.skip(5_000L, 10_000L));
        expect("nouvel essai après saut : reste de l'écart", LockPulse.skipRetryMs(12_000L, 10_000L) == 6_000L);
        expect("nouvel essai : jamais sous 1 s", LockPulse.skipRetryMs(17_900L, 10_000L) == 1_000L);
        expect("nouvel essai : jamais au-delà de l'écart", LockPulse.skipRetryMs(10_000L, 10_000L) == 8_000L);
        expect("nouvel essai : horloge qui recule plafonnée", LockPulse.skipRetryMs(5_000L, 10_000L) == 8_000L);

        LockPulse p = new LockPulse();
        expect("avant démarrage : inactif", !p.active());
        expect("premier démarrage accepté", p.start());
        expect("actif après démarrage", p.active());
        expect("second démarrage refusé (pas de doublon)", !p.start());
        expect("toujours actif", p.active());
        p.stop();
        expect("arrêté : inactif (un tour déjà planifié ne fait rien)", !p.active());
        expect("un arrêt est définitif : pas de redémarrage", !p.start() && !p.active());
        p.stop();
        expect("arrêt répété sans effet", !p.active());
        LockPulse never = new LockPulse();
        never.stop();
        expect("arrêt avant démarrage : jamais actif", !never.start() && !never.active());

        expect("diffusion SCREEN_OFF", "SCREEN_OFF".equals(LockPulse.broadcastName("android.intent.action.SCREEN_OFF")));
        expect("diffusion SCREEN_ON", "SCREEN_ON".equals(LockPulse.broadcastName("android.intent.action.SCREEN_ON")));
        expect("diffusion USER_PRESENT", "USER_PRESENT".equals(LockPulse.broadcastName("android.intent.action.USER_PRESENT")));
        expect("diffusion inconnue : autre", "autre".equals(LockPulse.broadcastName("com.exemple.X")));
        expect("diffusion absente : autre", "autre".equals(LockPulse.broadcastName(null)));
        expect("sources distinctes", !LockPulse.SRC_BROADCAST.equals(LockPulse.SRC_PULSE)
                && !LockPulse.SRC_POLL.equals(LockPulse.SRC_START) && !LockPulse.SRC_PULSE.equals(LockPulse.SRC_POLL));

        // Au repos, état inchangé : LockSync rend null, donc aucune requête ; seul un changement poste.
        LockSync s = new LockSync();
        s.sent(true, true);
        expect("lastOk expose le dernier état reçu", Boolean.TRUE.equals(s.lastOk()));
        expect("état inchangé : aucune requête", s.atPoll(true) == null);
        expect("état changé : une requête", s.atPoll(false) != null && !s.atPoll(false));
        expect("serveur oublié : lastOk inconnu", fresh(s).lastOk() == null);

        System.out.println(failures == 0 ? "LockPulseCheck OK" : "LockPulseCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** 1.61 (F1) : runThenReschedule rend le délai du tour, ou le repli, et replanifie UNE fois même si le tour échoue. */
    private static void reschedule() {
        long[] delays = new long[4];
        int[] count = {0};
        java.util.function.LongConsumer sink = d -> delays[count[0]++] = d;
        LockPulse.runThenReschedule(() -> 8_000L, sink, LockPulse.FAST_MS);
        expect("F1 tour normal : replanifié au délai rendu, une seule fois", count[0] == 1 && delays[0] == 8_000L);
        count[0] = 0;
        boolean thrown = false;
        try {
            LockPulse.runThenReschedule(() -> { throw new IllegalStateException("x"); }, sink, LockPulse.FAST_MS);
        } catch (IllegalStateException e) {
            thrown = true;
        }
        expect("F1 RuntimeException : replanifié à FAST_MS, exception propagée, une seule fois",
                thrown && count[0] == 1 && delays[0] == LockPulse.FAST_MS);
        count[0] = 0;
        Error boom = new OutOfMemoryError("x");
        Throwable caught = null;
        try {
            LockPulse.runThenReschedule(() -> { throw boom; }, sink, LockPulse.FAST_MS);
        } catch (Error e) {
            caught = e;
        }
        expect("F1 Error : replanifié à FAST_MS, la même Error propagée, une seule fois",
                caught == boom && count[0] == 1 && delays[0] == LockPulse.FAST_MS);
        count[0] = 0;
        LockPulse.runThenReschedule(() -> 1_000L, sink, 5L);
        expect("F1 le délai rendu l'emporte sur le repli", delays[0] == 1_000L);
    }

    private static LockSync fresh(LockSync s) {
        s.forget();
        return s;
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
