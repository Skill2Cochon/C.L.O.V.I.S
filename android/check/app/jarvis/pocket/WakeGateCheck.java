package app.jarvis.pocket;

/**
 * Banc d'essai PC (hors APK) de {@link WakeGate} : plancher du seuil, hystérésis de réarmement, garde-fou de débit.
 * Cas texte, fonctions pures. usage : WakeGateCheck
 */
public final class WakeGateCheck {
    private static int failures;

    public static void main(String[] args) {
        floorCases();
        rearmCases();
        blockReasonCases();
        guardCases();
        System.out.println(failures == 0 ? "WakeGateCheck OK" : "WakeGateCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 1e-4f;
    }

    private static void floorCases() {
        float floor = WakeGate.floor(0.82f, 0.90f); // 0.828
        expect("plancher = negMax + 0,1 x marge (0.828)", near(floor, 0.828f));
        expect("seuil au-dessus du plancher : inchangé", near(WakeGate.effective(0.876f, floor, 0f, 0.906f), 0.876f));
        expect("sensibilité +2 (0.836 < plancher 0.84) -> plancher",
                near(WakeGate.effective(0.836f, 0.84f, 0f, 0.906f), 0.84f));
        // marge 0.04 : negMax 0.882, posLow 0.922, seuil 0.906, plancher brut 0.886 ; base 1.8 = 0.876
        float rawFloor = WakeGate.floor(0.882f, 0.922f);
        float base0 = 0.906f - 0.03f;
        float base2 = 0.906f - 0.04f - 0.03f;
        float t0 = WakeGate.effective(base0, WakeGate.cappedFloor(rawFloor, base0), 0f, 0.906f);
        float t2 = WakeGate.effective(base2, WakeGate.cappedFloor(rawFloor, base2), 0f, 0.906f);
        expect("marge 0.04, sensibilité 0 : seuil 0.876 (pas relevé)", near(t0, 0.876f));
        expect("marge 0.04, sensibilité +2 : seuil baisse (0.836)", near(t2, 0.836f) && t2 < t0);
        expect("relèvement +0.01",near(WakeGate.effective(0.876f, floor, 0.01f, 0.906f), 0.886f));
        expect("relèvement plafonné au seuil d'empreinte", near(WakeGate.effective(0.876f, floor, 0.10f, 0.906f), 0.906f));
        expect("relèvement ne baisse jamais (base > plafond)", near(WakeGate.effective(0.93f, floor, 0.05f, 0.906f), 0.93f));
    }

    private static void rearmCases() {
        WakeGate.Rearm r = new WakeGate.Rearm();
        float thr = 0.876f;
        expect("armé au départ, score au-dessus : déclenche", r.canTrigger(0.88f, thr, 0));
        expect("score sous le seuil : ne déclenche pas", !r.canTrigger(0.87f, thr, 0));
        r.onRejected(0);
        expect("après rejet : désarmé", !r.canTrigger(0.89f, thr, 5000));
        r.onScore(0.88f, thr);
        r.onScore(0.86f, thr);
        r.onScore(0.86f, thr);
        expect("2 blocs sous (seuil-0.01) seulement : toujours désarmé", !r.canTrigger(0.89f, thr, 5000));
        r.onScore(0.87f, thr); // 0.87 >= 0.866 : remet le compteur à zéro
        r.onScore(0.86f, thr);
        r.onScore(0.86f, thr);
        expect("compteur remis à zéro par un score proche du seuil", !r.canTrigger(0.89f, thr, 5000));
        r.onScore(0.86f, thr);
        expect("3 blocs consécutifs sous (seuil-0.01) : réarmé", r.canTrigger(0.89f, thr, 5000));
        r.onRejected(5000);
        for (int i = 0; i < 3; i++) {
            r.onScore(0.80f, thr);
        }
        expect("réarmé mais < 1 s après la vérification : refus", !r.canTrigger(0.89f, thr, 5500));
        expect("réarmé et >= 1 s : déclenche", r.canTrigger(0.89f, thr, 6000));
        r.onRejected(6000);
        r.onAccepted(7000);
        expect("après acceptation : armé", r.canTrigger(0.89f, thr, 8000));
    }

    /** 1.43 : blockReason est pur, dit pourquoi un score au seuil ne déclenche pas, et reste cohérent avec canTrigger. */
    private static void blockReasonCases() {
        WakeGate.Rearm r = new WakeGate.Rearm();
        float thr = 0.876f;
        expect("blockReason : armé, au seuil, hors intervalle -> NONE", r.blockReason(0.88f, thr, 0) == WakeGate.Rearm.Block.NONE);
        expect("blockReason : sous le seuil -> NONE (rien à bloquer)", r.blockReason(0.80f, thr, 0) == WakeGate.Rearm.Block.NONE);
        expect("blockReason : NaN -> NONE", r.blockReason(Float.NaN, thr, 0) == WakeGate.Rearm.Block.NONE);
        r.onRejected(10000);
        expect("blockReason : après rejet -> DISARMED", r.blockReason(0.88f, thr, 20000) == WakeGate.Rearm.Block.DISARMED);
        expect("blockReason : désarmé ET dans l'intervalle -> DISARMED d'abord",
                r.blockReason(0.88f, thr, 10100) == WakeGate.Rearm.Block.DISARMED);
        expect("blockReason : désarmé, sous le seuil -> NONE", r.blockReason(0.80f, thr, 20000) == WakeGate.Rearm.Block.NONE);
        for (int i = 0; i < 3; i++) {
            r.onScore(0.80f, thr);
        }
        expect("blockReason : réarmé mais 500 ms après -> INTERVAL", r.blockReason(0.88f, thr, 10500) == WakeGate.Rearm.Block.INTERVAL);
        expect("blockReason : réarmé, 999 ms -> INTERVAL", r.blockReason(0.88f, thr, 10999) == WakeGate.Rearm.Block.INTERVAL);
        expect("blockReason : réarmé, 1000 ms -> NONE", r.blockReason(0.88f, thr, 11000) == WakeGate.Rearm.Block.NONE);
        // cohérence avec canTrigger sur une grille, avant et après un rejet, désarmé ou non
        boolean same = true;
        for (int armedCase = 0; armedCase < 3; armedCase++) {
            WakeGate.Rearm g = new WakeGate.Rearm();
            if (armedCase >= 1) {
                g.onRejected(5000);
            }
            if (armedCase == 2) {
                for (int i = 0; i < 3; i++) {
                    g.onScore(0.80f, thr);
                }
            }
            for (float score = 0.80f; score <= 0.90f; score += 0.01f) {
                for (long now = 4900; now <= 6100; now += 100) {
                    boolean viaBlock = score >= thr && g.blockReason(score, thr, now) == WakeGate.Rearm.Block.NONE;
                    same &= viaBlock == g.canTrigger(score, thr, now);
                }
            }
        }
        expect("blockReason : NONE <=> canTrigger sur toute la grille", same);
        WakeGate.Rearm probe = new WakeGate.Rearm();
        probe.onRejected(0);
        probe.blockReason(0.9f, thr, 5000);
        expect("blockReason ne change aucun état (toujours désarmé)", !probe.canTrigger(0.9f, thr, 5000));
    }

    private static void guardCases() {
        WakeGate.RejectGuard g = new WakeGate.RejectGuard();
        boolean raised = false;
        for (int i = 0; i < 20; i++) {
            raised |= g.onReject(i * 1000L);
        }
        expect("20 rejets en 20 s : pas de relèvement", !raised && g.steps() == 0);
        expect("21e rejet dans la minute : relèvement de 0.01", g.onReject(21000) && near(g.raise(), 0.01f));
        expect("fenêtre vidée après relèvement", g.recentRejects() == 0);
        WakeGate.RejectGuard slow = new WakeGate.RejectGuard();
        boolean slowRaised = false;
        for (int i = 0; i < 100; i++) {
            slowRaised |= slow.onReject(i * 10000L);
        }
        expect("1 rejet / 10 s sur 1000 s : jamais de relèvement", !slowRaised);
        long t = 21000;
        expect("juste après : pas de retombée", !g.tick(t));
        expect("30 s calmes : pas encore", !g.tick(t + 30000));
        expect("60 s calmes : retombée d'un cran", g.tick(t + 60000) && g.steps() == 0 && near(g.raise(), 0f));
        WakeGate.RejectGuard busy = new WakeGate.RejectGuard();
        for (int i = 0; i < 21; i++) {
            busy.onReject(i * 100L);
        }
        for (int i = 0; i < 11; i++) {
            busy.onReject(100000L + i * 1000L);
        }
        expect("11 rejets/min (> moitié du plafond) : relevé, pas de retombée",
                busy.steps() == 1 && !busy.tick(110500L) && !busy.tick(170000L));
        WakeGate.RejectGuard cap = new WakeGate.RejectGuard();
        long now = 0;
        for (int i = 0; i < 40 * 21; i++) {
            cap.onReject(now);
            now += 100;
        }
        expect("crans plafonnés à " + WakeGate.MAX_RAISE_STEPS, cap.steps() == WakeGate.MAX_RAISE_STEPS);
    }
}
