package app.jarvis.pocket;

import java.nio.file.Path;

/**
 * Balayage « appli tuée à CHAQUE étape » du banc {@link HandoffImportCheck} : la mort simulée tombe au k-ième geste de la
 * copie (puis, pour un échantillon, une seconde fois pendant la reprise) ; le nouveau départ rejoue ce que fait le démarrage du
 * pont ({@code ensure}) avec les mêmes préférences et le même disque ; l'état final doit être A ou B (voir HandoffImportCheck).
 */
final class HandoffSweep {
    private HandoffSweep() {
    }

    // ------------------------------------------------------------------ l'appli tuée à CHAQUE étape

    private interface Setup {
        void apply(HandoffWorld w);
    }

    /** Tue à chaque geste k (puis, pour un échantillon, une seconde fois pendant la reprise) ; compte les états finaux. */
    private static void sweep(Path dir, String label, Setup setup, boolean twice) throws Exception {
        int a = 0;
        int b = 0;
        int bad = 0;
        int total = 0;
        String firstBad = "";
        int[] seconds = twice ? new int[] {0, 1, 2, 3, 5, 8, 13} : new int[] {0};
        for (int k = 1; k < 600; k++) {
            boolean diedFirst = false;
            for (int second : seconds) {
                HandoffWorld w = HandoffImportCheck.world(dir);
                w.smallMp3 = 100_000;
                setup.apply(w);
                w.newProcess(k);
                boolean died = false;
                try {
                    HandoffImportCheck.copy(w);
                } catch (HandoffWorld.Death d) {
                    died = true;
                }
                diedFirst = died;
                if (died) {
                    w.restart();
                    w.dieAt = second;
                    try {
                        restartedStart(w);
                    } catch (HandoffWorld.Death d) {
                        w.restart();   // la reprise elle-même est tuée : nouveau départ, sans autre mort
                        restartedStart(w);
                    }
                    w.dieAt = 0;
                }
                String st = HandoffImportCheck.state(w);
                total++;
                a += "A".equals(st) ? 1 : 0;
                b += "B".equals(st) ? 1 : 0;
                if (!"A".equals(st) && !"B".equals(st)) {
                    bad++;
                    firstBad = firstBad.isEmpty() ? "k=" + k + " seconde=" + second + " " + st : firstBad;
                }
                if (!died) {
                    break;
                }
            }
            if (!diedFirst) {
                break;
            }
        }
        HandoffImportCheck.expect("tuée à chaque étape (" + label + ", " + total + " scénarios) : toujours A ou B, jamais muet ni mixte" + (bad == 0 ? "" : " : " + firstBad),
                bad == 0 && total > 20);
        HandoffImportCheck.expect("tuée à chaque étape (" + label + ") : A=" + a + " B=" + b, a + b == total && b > 0);
    }

    /** Le démarrage du pont : `ensure` (reprise ou surveillance si quelque chose attend), sinon la suite normale. */
    private static void restartedStart(HandoffWorld w) {
        boolean handled = w.wanted() && new HandoffFlow(w).recover(true);
        if (!handled && "app".equals(w.prefs.get("mode"))) {
            w.started = true;   // ensure en mode intégré : startApp
            w.serverAlive = true;
        }
    }

    static void kills(Path dir) throws Exception {
        sweep(dir, "succès, port libre après 3 s", w -> { }, true);
        sweep(dir, "session coupée après l'open", w -> {
            w.sessionFault = "chunk:io";
            w.sessionFaultAt = 1;
        }, false);
        sweep(dir, "port tenu 60 s", w -> w.freezeMs = 60_000, false);
        sweep(dir, "mise en place coupée une fois", w -> {
            int[] left = {1};
            w.fsFault = op -> op.equals("rename .jarvis.passation .jarvis") && left[0]-- > 0;
        }, false);
        sweep(dir, "mise en place impossible", w -> w.fsFault = op -> op.equals("rename .jarvis.passation .jarvis"), false);
    }
}
