package app.jarvis.pocket;

/**
 * Banc d'essai PC (hors APK) du chemin « parle » retenu sur un bloc sauté : blocs lus après le déclenchement du mot d'éveil
 * (comme readPostTrigger -> PresenceTap.onSkippedBlock), puis « Jarvis » rejeté (PresenceTap.onWakeRejected) et blocs lus
 * en plus avant l'étage 2 ({@link PresenceWindow#pendingExtraBlocks}). PresenceTap dépend d'Android et de Vosk : sa
 * comptabilité d'échantillons est rejouée ici à l'identique, avec une fausse boucle qui compte les lectures.
 * usage : PresenceTapCheck
 */
public final class PresenceTapCheck {
    private static final float THR = 0.9f;
    private static final long WINDOW = 8000;
    private static final int CHUNK = 1280;
    private static final int POST_BLOCKS = 4;
    private static int failures;

    public static void main(String[] args) {
        retainedOnSkippedBlock();
        nothingRetained();
        pureCalculation();
        beepAtOpen();
        noiseBlocks();
        System.out.println(failures == 0 ? "PresenceTapCheck OK" : "PresenceTapCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    /** Fausse boucle de veille : compte les blocs lus en plus. */
    private static final class FakeLoop {
        int reads;

        void readMore() {
            reads++;
        }
    }

    /** Rejoue PresenceTap : fenêtre à l'écoute, blocs sautés (pic sur le bloc {@code peakAt}, 0 = aucun), « Jarvis » rejeté. */
    private static int extraReads(int peakAt, boolean[] launched) {
        PresenceWindow window = new PresenceWindow(WINDOW);
        long samples = 0;
        // PresenceTap.open : bip demandé et joué à l'ouverture (1.32), échantillons à 0.
        window.askBeep();
        window.onBeep(1300, 0);
        window.onBlock(0f, THR, 800);
        samples += CHUNK;
        // Bloc du déclenchement du mot d'éveil (vu par onBlock, score bas).
        samples += CHUNK;
        window.onBlock(0.1f, THR, 2000);
        long pendingAt = -1;
        for (int i = 1; i <= POST_BLOCKS; i++) {
            samples += CHUNK;
            float score = i == peakAt ? 0.95f : 0.1f;
            if (window.onBlock(score, THR, 2000 + 80L * i, true) == PresenceWindow.Step.VERIFY_DUE) {
                pendingAt = samples;
            }
        }
        FakeLoop loop = new FakeLoop();
        launched[0] = window.takePending();
        if (launched[0]) {
            int extra = PresenceWindow.pendingExtraBlocks(samples, pendingAt, CHUNK, POST_BLOCKS);
            for (int i = 0; i < extra; i++) {
                loop.readMore();
                samples += CHUNK;
            }
            expect("pic au bloc sauté " + peakAt + " : " + POST_BLOCKS + " blocs après lui avant l'étage 2",
                    (samples - pendingAt) / CHUNK == POST_BLOCKS);
        }
        return loop.reads;
    }

    private static void retainedOnSkippedBlock() {
        for (int k = 1; k <= POST_BLOCKS; k++) {
            boolean[] launched = new boolean[1];
            int reads = extraReads(k, launched);
            expect("retenue au bloc sauté " + k + "/4 : vérification lancée", launched[0]);
            expect("retenue au bloc sauté " + k + "/4 : exactement " + k + " lecture(s) en plus", reads == k);
        }
    }

    private static void nothingRetained() {
        boolean[] launched = new boolean[1];
        int reads = extraReads(0, launched);
        expect("aucun pic sur les blocs sautés : rien lancé", !launched[0]);
        expect("... aucune lecture en plus", reads == 0);
    }

    /** PresenceTap.open : le bip part avant tout bloc ; la zone ignorée est comptée en échantillons depuis l'ouverture. */
    private static void beepAtOpen() {
        PresenceWindow window = new PresenceWindow(WINDOW);
        expect("ouverture : bip demandé", window.askBeep());
        window.onBeep(1000 + 120, 120L * 16);
        expect("quietUntilSample = (bip 120 ms + 150 ms) x 16 = 4320", window.quietUntilSample() == 4320);
        expect("beepEndAt = ouverture + bip", window.beepEndAt() == 1120);
        expect("tout de suite après l'ouverture : pas de BEEP_DUE, pas de vérification",
                window.onBlock(0f, THR, 1080) == PresenceWindow.Step.LISTENING);
    }

    /** Rejoue PresenceTap.addNoise : 4 premiers blocs calmes après le bip + 150 ms, le plus petit RMS compte. */
    private static void noiseBlocks() {
        PresenceWindow window = new PresenceWindow(WINDOW);
        window.askBeep();
        window.onBeep(120, 120L * 16);
        double[] kept = new double[4];
        int count = 0;
        long[] times = {80, 160, 240, 320, 400, 480, 560, 640};
        float[] scores = {0f, 0f, 0f, 0f, 0.95f, 0f, 0f, 0f};
        double[] rms = {900, 700, 120, 300, 90, 200, 400, 500};
        for (int i = 0; i < times.length; i++) {
            if (count < kept.length && scores[i] < THR && window.pastIgnore(times[i])) {
                kept[count++] = rms[i];
            }
        }
        expect("blocs avant beepEnd + 150 (270 ms) : pas comptés, 4 gardés ensuite", count == 4);
        expect("bloc au-dessus du seuil (400 ms) : jamais compté, le plus petit des 4 gardés (200, 400, 500, 300)",
                PresenceDecision.noiseFloor(kept) == 200.0);
    }

    private static void pureCalculation() {
        expect("aucun bloc lu depuis la retenue : postBlocks", PresenceWindow.pendingExtraBlocks(5120, 5120, CHUNK, 4) == 4);
        expect("3 blocs déjà lus : 1", PresenceWindow.pendingExtraBlocks(5120 + 3 * CHUNK, 5120, CHUNK, 4) == 1);
        expect("plus de blocs lus que postBlocks : 0", PresenceWindow.pendingExtraBlocks(5120 + 6 * CHUNK, 5120, CHUNK, 4) == 0);
        expect("bloc partiel non compté", PresenceWindow.pendingExtraBlocks(5120 + 2 * CHUNK + 100, 5120, CHUNK, 4) == 2);
    }
}
