package app.clovis.pocket;

/**
 * État d'UNE fenêtre d'écoute du mot « parle » (pur : le temps et les échantillons sont passés en paramètre). Nourrie bloc
 * par bloc par la boucle de veille. Déroulé : bip joué dès l'ouverture ({@link #askBeep}, 1.32 : plus d'attente de la chauffe
 * du moteur) -> LISTENING (scores ignorés jusqu'à la fin du bip + 150 ms ; le moteur rend 0 tant qu'il n'est pas chaud) ->
 * VERIFY_DUE (au premier dépassement du seuil, UNE seule vérification) -> DONE.
 * Les blocs lus après un déclenchement du mot d'éveil (« sautés ») passent par les mêmes règles : un dépassement y est
 * retenu ({@link #takePending}) au lieu d'être vérifié tout de suite.
 */
final class PresenceWindow {
    enum Result { ACCEPTED, NOTHING, REJECTED, INTERRUPTED }

    enum Step { LISTENING, VERIFY_DUE, DONE }

    /** Les scores des 150 ms qui suivent la fin du bip sont ignorés (écho du bip dans le micro). */
    static final long IGNORE_AFTER_BEEP_MS = 150;
    static final int SAMPLES_PER_MS = 16;

    private final long windowMs;
    private final WakeGate.Rearm rearm = new WakeGate.Rearm();
    private Step step = Step.LISTENING;
    private Result result;
    private boolean beepAsked;
    private boolean beepDone;
    private boolean verifying;
    private boolean pending;
    private long beepEndAt;
    private long quietUntilSample;
    private long beepEndSample;

    PresenceWindow(long windowMs) {
        this.windowMs = windowMs;
    }

    /** Vrai UNE seule fois : l'appelant joue le bip tout de suite puis {@link #onBeep} ; faux si la fenêtre est finie. */
    boolean askBeep() {
        if (step == Step.DONE || beepAsked) {
            return false;
        }
        beepAsked = true;
        return true;
    }

    /**
     * À appeler pour chaque bloc de la boucle de veille. Rend l'étape que l'appelant doit exécuter : VERIFY_DUE (lancer
     * l'étage 2 puis {@link #onVerified}), DONE (lire {@link #result}) ; LISTENING : rien à faire.
     */
    Step onBlock(float presenceScore, float threshold, long now) {
        return onBlock(presenceScore, threshold, now, false);
    }

    /**
     * Même règle pour un bloc sauté ({@code skipped}, lu après un déclenchement du mot d'éveil) : pas de fin de fenêtre ;
     * un dépassement du seuil rend VERIFY_DUE une fois mais la vérification est RETENUE, à lancer par {@link #takePending}
     * (« Jarvis » rejeté) ; « Jarvis » accepté ferme la fenêtre ({@link #interrupt}) et l'abandonne.
     */
    Step onBlock(float presenceScore, float threshold, long now, boolean skipped) {
        if (step == Step.DONE) {
            return Step.DONE;
        }
        if (!beepDone || verifying) {
            return Step.LISTENING;
        }
        if (pending) {
            return skipped ? Step.LISTENING : startVerify();
        }
        if (now >= beepEndAt + windowMs) {
            return skipped ? Step.LISTENING : finish(Result.NOTHING);
        }
        if (now < beepEndAt + IGNORE_AFTER_BEEP_MS) {
            return Step.LISTENING;
        }
        boolean trigger = rearm.canTrigger(presenceScore, threshold, now);
        rearm.onScore(presenceScore, threshold);
        if (trigger) {
            if (skipped) {
                pending = true;
                return Step.VERIFY_DUE;
            }
            return startVerify();
        }
        return Step.LISTENING;
    }

    /** Vrai (une seule fois) si un bloc sauté a retenu une vérification : l'appelant la lance puis {@link #onVerified}. */
    boolean takePending() {
        if (!pending || step == Step.DONE) {
            return false;
        }
        startVerify();
        return true;
    }

    private Step startVerify() {
        pending = false;
        verifying = true;
        step = Step.VERIFY_DUE;
        return Step.VERIFY_DUE;
    }

    /** Le bip vient de finir à {@code beepEndAt} ; {@code samplesSinceOpen} = échantillons reçus depuis l'ouverture. */
    void onBeep(long beepEndAt, long samplesSinceOpen) {
        if (step == Step.DONE || beepDone) {
            return;
        }
        this.beepEndAt = beepEndAt;
        this.beepEndSample = samplesSinceOpen;
        this.quietUntilSample = samplesSinceOpen + IGNORE_AFTER_BEEP_MS * SAMPLES_PER_MS;
        this.beepDone = true;
    }

    /** Le bip et son écho (150 ms) sont finis à {@code now} : les blocs lus à partir de là peuvent servir d'échantillon de bruit. */
    boolean pastIgnore(long now) {
        return beepDone && now >= beepEndAt + IGNORE_AFTER_BEEP_MS;
    }

    /** Résultat de l'unique vérification : accepté -> ACCEPTED, rejeté -> REJECTED ; la fenêtre se ferme dans les deux cas. */
    void onVerified(boolean accepted) {
        if (!verifying || step == Step.DONE) {
            return;
        }
        verifying = false;
        finish(accepted ? Result.ACCEPTED : Result.REJECTED);
    }

    /**
     * Repli (1.50) : résultat de la vérification d'un segment gardé en mémoire. Accepté : ACCEPTED ; refusé par le contrôle
     * de voix : REJECTED. Ferme la fenêtre, ou, si elle vient de finir sur NOTHING (délai), change ce résultat. Sans effet
     * sur tout autre résultat (INTERRUPTED reste INTERRUPTED), ni pendant une vérification de l'étage 2.
     */
    void resolveByFallback(boolean accepted) {
        Result outcome = accepted ? Result.ACCEPTED : Result.REJECTED;
        if (step == Step.DONE) {
            if (result == Result.NOTHING) {
                result = outcome;
            }
        } else if (!verifying) {
            finish(outcome);
        }
    }

    void interrupt() {
        if (step != Step.DONE) {
            finish(Result.INTERRUPTED);
        }
    }

    /** null tant que la fenêtre n'est pas terminée. */
    Result result() {
        return result;
    }

    boolean done() {
        return step == Step.DONE;
    }

    /** Indice (en échantillons depuis l'ouverture) avant lequel l'audio compte comme calme pour {@code leadQuiet}. */
    long quietUntilSample() {
        return quietUntilSample;
    }

    /** Indice (en échantillons depuis l'ouverture) de la fin du bip, sans l'écho : 0 tant que le bip n'est pas fini. */
    long beepEndSample() {
        return beepEndSample;
    }

    /** Instant de fin du bip, 0 tant qu'il n'est pas fini. */
    long beepEndAt() {
        return beepEndAt;
    }

    /**
     * Vérification retenue par un bloc sauté : blocs à lire en plus avant l'étage 2, pour en avoir {@code postBlocks} après
     * le bloc qui l'a retenue ({@code pendingAt} = échantillons reçus à ce bloc, {@code samples} = reçus à présent).
     */
    static int pendingExtraBlocks(long samples, long pendingAt, int chunkSamples, int postBlocks) {
        int already = (int) ((samples - pendingAt) / chunkSamples);
        return Math.max(0, postBlocks - already);
    }

    private Step finish(Result r) {
        step = Step.DONE;
        result = r;
        return Step.DONE;
    }
}
