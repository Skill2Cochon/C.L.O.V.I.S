package app.jarvis.pocket;

import android.content.Context;
import android.util.Log;

import org.vosk.Model;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;

/**
 * Fenêtre d'écoute du mot « parle » (chemin B du copilote) branchée sur la boucle de veille : la boucle lui passe chaque
 * bloc et l'embedding déjà calculé pour le mot d'éveil (un seul calcul par bloc). Bip dès l'ouverture, une seule
 * vérification d'étage 2 ({@link PresenceVerifier} + {@link PresenceDecision}), résultat remis à {@code onResult}.
 * Fil {@code jarvis-hotword} seulement. Journal : scores, seuils, confiances, classes de mots ; jamais d'audio ni de mot.
 */
final class PresenceTap implements AutoCloseable {
    private static final String TAG = "JarvisWake";
    private static final int SAMPLES_PER_MS = 16;

    /** Accès de la fenêtre à la boucle de veille. */
    interface Loop {
        /** Lit un bloc de plus (tampon et moteur du mot d'éveil compris) ; null si le micro est perdu ou l'arrêt demandé. */
        float[] readMore(short[] chunk) throws Exception;

        /** Les {@code samples} derniers échantillons du tampon. */
        short[] tail(int samples);

        /** Joue le bip ; rend l'instant où il a été lancé (elapsedRealtime), ou -1 s'il n'a pas pu jouer. */
        long beep();
    }

    /** Blocs lus après le bip (et son écho) dont le plus calme donne le bruit de fond. */
    private static final int NOISE_BLOCKS = 4;

    private final PresenceEngine engine;
    private final PresenceVerifier verifier;
    /** Résultat de la fenêtre et phrase à dire sur un refus du contrôle de voix (null : rien à dire). */
    private final Sink onResult;
    private String refusal;
    /** Attestation de voix du « parle » vérifié (1.57) ; « eteint » tant que rien n'a été jugé. */
    private String voiceCheck = VoiceCheck.OFF;
    private PresenceWindow window;
    private long samples;
    private final double[] noiseRms = new double[NOISE_BLOCKS];
    private int noiseCount;
    /** Échantillons reçus au bloc sauté qui a retenu la vérification. */
    private long pendingAt;
    /** Repli (1.50) : audio gardé en mémoire vive pour la durée de la fenêtre, effacé à sa fermeture. */
    private PresenceFallback fallback;
    private float bestScore;
    private int levelMax;
    private boolean acceptedByFallback;

    private PresenceTap(PresenceEngine engine, PresenceVerifier verifier, Sink onResult) {
        this.engine = engine;
        this.verifier = verifier;
        this.onResult = onResult;
    }

    /** null si le chemin B est coupé à la compilation ou si l'empreinte « parle » n'est pas apprise. */
    /** Reçoit le résultat de la fenêtre, la phrase de refus (null : rien) et l'attestation de voix. */
    interface Sink {
        void accept(PresenceWindow.Result r, String say, String voiceCheck);
    }

    static PresenceTap create(Context context, Model model, Sink onResult) {
        if (!Config.PRESENCE_WINDOW_ENABLED) {
            return null;
        }
        VoiceprintMatcher.Voiceprint print = VoiceprintStore.load(context, EnrollTarget.PRESENCE.file);
        if (print == null) {
            return null;
        }
        PresenceTap tap;
        try {
            tap = new PresenceTap(new PresenceEngine(print), new PresenceVerifier(model, AppSettings.assistantName(context)), onResult);
        } catch (IOException | RuntimeException | LinkageError e) {
            // La veille du mot d'éveil ne doit pas tomber pour autant : chemin A seul.
            Log.w(TAG, "copilote : vérificateur « parle » indisponible (" + e.getClass().getSimpleName() + ")");
            return null;
        }
        Log.i(TAG, String.format(Locale.ROOT, "copilote : empreinte « parle » chargée (seuil %.3f)",
                tap.engine.threshold()));
        return tap;
    }

    boolean isOpen() {
        return window != null;
    }

    /**
     * Ouvre la fenêtre et joue le bip TOUT DE SUITE (1.32 : il n'attend plus la chauffe du moteur, dont le score reste à 0
     * pendant les premiers blocs). Rend l'instant du bip ({@link Loop#beep}).
     */
    long open(long now, Loop loop, int beepMs) {
        if (window != null) {
            abandon(); // ancienne fenêtre jamais fermée (voix de Jarvis) : tampon effacé, ligne écrite, aucun résultat posté
        }
        window = new PresenceWindow(PresenceGate.WINDOW_MS);
        engine.reset();
        samples = 0;
        noiseCount = 0;
        fallback = new PresenceFallback((long) beepMs * SAMPLES_PER_MS, (PresenceGate.WINDOW_MS + 1000) * SAMPLES_PER_MS);
        bestScore = 0f;
        levelMax = 0;
        acceptedByFallback = false;
        long beepAt = -1;
        if (window.askBeep()) {
            beepAt = loop.beep();
            window.onBeep(now + beepMs, (long) beepMs * SAMPLES_PER_MS);
        }
        Log.i(TAG, "copilote : fenêtre « parle » ouverte");
        return beepAt;
    }

    /**
     * Ancienne fenêtre remplacée par une nouvelle : fermée et effacée comme {@link #interrupt}, mais sans poster de résultat
     * (un INTERRUPTED tardif sortirait la porte du copilote de la phase « fenêtre » de la nouvelle).
     */
    private void abandon() {
        window.interrupt();
        close(false);
    }

    /** Ferme la fenêtre ouverte (INTERRUPTED) ; sans effet si aucune ne l'est. */
    void interrupt() {
        if (window != null) {
            window.interrupt();
            finish();
        }
    }

    /**
     * Bloc suivant de la boucle de veille. Faux seulement si le micro est perdu (ou l'arrêt demandé) pendant les blocs
     * lus après le déclenchement : la boucle doit alors s'arrêter (la fenêtre est fermée par {@link #interrupt}).
     */
    boolean onBlock(float[] embedding, short[] chunk, long now, Loop loop, int verifySamples, int postBlocks)
            throws Exception {
        if (window == null) {
            return true;
        }
        float score = engine.score(embedding);
        samples += chunk.length;
        track(score, chunk, now);
        switch (window.onBlock(score, engine.threshold(), now)) {
            case VERIFY_DUE:
                Log.i(TAG, String.format(Locale.ROOT, "copilote : « parle » détecté (score %.3f, seuil %.3f)", score,
                        engine.threshold()));
                return verify(loop, chunk.length, verifySamples, postBlocks);
            case DONE:
                closeFallback();
                finish();
                return true;
            default:
                addNoise(chunk, score, now);
                return fallbackBlock(chunk);
        }
    }

    /**
     * Bloc lu par la boucle hors {@link #onBlock} (blocs qui suivent un déclenchement du mot d'éveil) : l'empreinte et le
     * compteur d'échantillons le voient ; un « parle » au-dessus du seuil y est retenu, vérifié par {@link #onWakeRejected}.
     * Sans effet si aucune fenêtre n'est ouverte.
     */
    void onSkippedBlock(float[] embedding, short[] chunk, long now) {
        if (window == null) {
            return;
        }
        float score = engine.score(embedding);
        samples += chunk.length;
        track(score, chunk, now);
        feedFallback(chunk);
        if (window.onBlock(score, engine.threshold(), now, true) == PresenceWindow.Step.VERIFY_DUE) {
            pendingAt = samples;
            Log.i(TAG, String.format(Locale.ROOT, "copilote : « parle » détecté pendant le mot d'éveil, en attente "
                    + "(score %.3f, seuil %.3f)", score, engine.threshold()));
        }
    }

    /**
     * « Jarvis » vient d'être rejeté : lance la vérification retenue par un bloc sauté (blocs de suite déjà lus déduits).
     * Faux seulement si le micro est perdu pendant les blocs lus en plus.
     */
    boolean onWakeRejected(Loop loop, int chunkSamples, int verifySamples, int postBlocks) throws Exception {
        if (window == null || !window.takePending()) {
            return true;
        }
        Log.i(TAG, "copilote : « Jarvis » rejeté, vérification de « parle » en attente lancée");
        return verify(loop, chunkSamples, verifySamples,
                PresenceWindow.pendingExtraBlocks(samples, pendingAt, chunkSamples, postBlocks));
    }

    private boolean verify(Loop loop, int chunkSamples, int verifySamples, int postBlocks) throws Exception {
        short[] extra = new short[chunkSamples];
        for (int i = 0; i < postBlocks; i++) {
            float[] embedding = loop.readMore(extra);
            if (embedding == null) {
                interrupt();
                return false;
            }
            engine.score(embedding);
            samples += chunkSamples;
        }
        short[] audio = loop.tail(verifySamples);
        long t0 = System.nanoTime();
        boolean accepted = false;
        long speechMs = 0;
        try {
            long audioStart = samples - audio.length;
            int liftFrom = (int) Math.max(0, Math.min(audio.length, window.beepEndSample() - audioStart));
            PresenceVerifier.Outcome outcome = verifier.verify(audio, liftFrom);
            Verdict verdict = judge(outcome, audio, samples - audio.length, window.quietUntilSample(),
                    window.beepEndSample(), noiseFloor());
            accepted = verdict.accepted;
            if (accepted) {
                // Lot B (L8/L9) : « parle » fait lire un message privé : le contrôle de voix passe avant l'accord. Jamais de
                // passage « écran » (pas de bouton), pas d'audio du mot d'éveil. Contrôle éteint : accepté, comme avant.
                // 1.57 (M2) : l'audio jugé commence APRÈS le bip et son écho ; (M1) le seuil « trop court » compte la parole.
                int judgeFrom = (int) Math.max(0, Math.min(audio.length, window.quietUntilSample() - audioStart));
                short[] judged = ParleAudio.afterBeep(audio, judgeFrom);
                speechMs = ParleAudio.speechMs(audio, judgeFrom, noiseFloor());
                ParleWindowPlan.After after = ParleWindowPlan.afterVoice(true,
                        ParleWindowPlan.judgeIfLongEnough(speechMs, () -> CommandGate.run(null, judged, false)));
                accepted = after.result == PresenceWindow.Result.ACCEPTED;
                refusal = after.refusalPhrase;
                voiceCheck = after.voiceCheck;
            }
            Log.i(TAG, String.format(Locale.ROOT, "copilote : « parle » %s (étage 2, confiance %.2f, début %s (%s), %s, %s, parole %d ms, %d ms%s)",
                    accepted ? "accepté" : "rejeté", outcome.parleConfidence(), verdict.lead.passed ? "ok" : "non",
                    verdict.lead.describe(), outcome.describe(), LevelLift.field(outcome.gain), speechMs,
                    (System.nanoTime() - t0) / 1000000, refusal != null ? ", voix refusée" : ""));
        } catch (RuntimeException | LinkageError e) {
            // Jamais d'acceptation par défaut.
            Log.w(TAG, "copilote : vérification de « parle » en échec (" + e.getClass().getSimpleName() + "), rejet");
        }
        window.onVerified(accepted);
        finish();
        return true;
    }

    /** Meilleur score (après l'écho du bip) et niveau max (après la fin du bip), pour la ligne de fermeture. */
    private void track(float score, short[] chunk, long now) {
        if (window.pastIgnore(now)) {
            bestScore = Math.max(bestScore, score);
        }
        if (fallback != null && window.pastIgnore(now)) {
            for (short s : chunk) {
                levelMax = Math.max(levelMax, Math.abs((int) s));
            }
        }
    }

    private void feedFallback(short[] chunk) {
        if (fallback != null) {
            fallback.feed(samples - chunk.length, chunk);
        }
    }

    /**
     * Repli (1.50) : l'étage 1 n'a pas déclenché sur ce bloc ; il passe au tampon et, si un segment de parole vient de finir,
     * à la même vérification à grammaire fermée. Rend toujours vrai (le micro n'est jamais perdu ici).
     */
    private boolean fallbackBlock(short[] chunk) {
        feedFallback(chunk);
        PresenceFallback.Request request = fallback == null ? null : fallback.takeDue();
        if (request != null) {
            boolean ok = fallbackVerify(request);
            PresenceFallback.Step step = PresenceFallback.apply(window, ok, refusal != null, false);
            if (step.resolve) {
                acceptedByFallback = ok;
            }
            if (step.finish) {
                finish();
            }
        }
        return true;
    }

    /** La fenêtre vient de finir sur le délai : dernière vérification d'un segment en cours ou fini non vérifié. */
    private void closeFallback() {
        if (fallback == null || window.result() != PresenceWindow.Result.NOTHING) {
            return;
        }
        PresenceFallback.Request request = fallback.closeRequest();
        if (request != null) {
            boolean ok = fallbackVerify(request);
            if (PresenceFallback.apply(window, ok, refusal != null, true).resolve) {
                acceptedByFallback = ok;
            }
        }
    }

    /**
     * Vérification du repli : même reconnaisseur neuf, mêmes seuils et mêmes refus que l'étage 2 ({@link PresenceFallback#decide}),
     * mais « parle » doit être le seul mot ; même contrôle de voix ensuite. Journal : classes et nombres seulement.
     */
    private boolean fallbackVerify(PresenceFallback.Request request) {
        long t0 = System.nanoTime();
        boolean accepted = false;
        long speechMs = 0;
        try {
            PresenceVerifier.Outcome outcome = verifier.verify(request.audio);
            PresenceFallback.Decision decision = PresenceFallback.decide(outcome.words, outcome.confidences,
                    outcome.parleStart(), outcome.name, request);
            accepted = decision.accepted;
            if (accepted) {
                // 1.57 (M1) : le repli a déjà écarté le bip ; le seuil « trop court » compte la parole, pas le tampon.
                speechMs = ParleAudio.speechMs(request.audio, 0, noiseFloor());
                ParleWindowPlan.After after = ParleWindowPlan.afterVoice(true,
                        ParleWindowPlan.judgeIfLongEnough(speechMs, () -> CommandGate.run(null, request.audio, false)));
                accepted = after.result == PresenceWindow.Result.ACCEPTED;
                refusal = after.refusalPhrase;
                voiceCheck = after.voiceCheck;
            }
            Log.i(TAG, String.format(Locale.ROOT, "copilote : repli « parle » n° %d %s (confiance %.2f, %s, %s, %s, audio %d ms, "
                    + "parole %d ms, calcul %d ms%s)", request.attempt, accepted ? "accepté" : "rejeté", outcome.parleConfidence(),
                    outcome.describe(), LevelLift.field(outcome.gain), decision.describe(), request.audio.length / SAMPLES_PER_MS,
                    speechMs, (System.nanoTime() - t0) / 1000000, refusal != null ? ", voix refusée" : ""));
        } catch (RuntimeException | LinkageError e) {
            // Jamais d'acceptation par défaut.
            Log.w(TAG, "copilote : repli « parle » en échec (" + e.getClass().getSimpleName() + "), rejet");
        } finally {
            Arrays.fill(request.audio, (short) 0); // la copie de la parole ne survit pas à la vérification
        }
        return accepted;
    }

    /** Verdict de l'étage 2 et règle du début de fenêtre qui l'a motivé. */
    static final class Verdict {
        final boolean accepted;
        final PresenceDecision.Lead lead;

        Verdict(boolean accepted, PresenceDecision.Lead lead) {
            this.accepted = accepted;
            this.lead = lead;
        }
    }

    /**
     * Décision pure de l'étage 2 (testée sans Android ni Vosk) : {@code audioStart} est l'indice, dans le compteur
     * d'échantillons de la fenêtre, du premier échantillon de {@code audio} ; {@code quietUntil} et {@code beepEnd} sont
     * des indices du même compteur, ramenés dans l'audio. Le début du mot vient de Vosk ({@link PresenceVerifier.Outcome#parleStart}).
     */
    static Verdict judge(PresenceVerifier.Outcome outcome, short[] audio, long audioStart, long quietUntil, long beepEnd,
            double noiseRms) {
        int quietIndex = (int) Math.max(0, Math.min(audio.length, quietUntil - audioStart));
        int beepEndIndex = (int) Math.max(0, Math.min(audio.length, beepEnd - audioStart));
        PresenceDecision.Lead lead = PresenceDecision.lead(audio, quietIndex, beepEndIndex, noiseRms, outcome.parleStart());
        return new Verdict(PresenceDecision.accepts(outcome.words, outcome.confidences, lead.passed, outcome.name), lead);
    }

    /** Les {@link #NOISE_BLOCKS} premiers blocs calmes (sous le seuil) lus après le bip et son écho. */
    private void addNoise(short[] chunk, float score, long now) {
        if (noiseCount < NOISE_BLOCKS && score < engine.threshold() && window.pastIgnore(now)) {
            noiseRms[noiseCount++] = PresenceDecision.rms(chunk);
        }
    }

    private double noiseFloor() {
        return PresenceDecision.noiseFloor(Arrays.copyOf(noiseRms, noiseCount));
    }

    private void finish() {
        close(true);
    }

    private void close(boolean notify) {
        PresenceWindow.Result result = window.result();
        if (fallback != null) {
            Log.i(TAG, "copilote : " + PresenceFallback.closeLine(bestScore, engine.threshold(), levelMax,
                    fallback.speechMs(), fallback.attempts(), (result == null ? "INTERRUPTED" : result.name())
                            + (acceptedByFallback ? " par le repli" : "")));
            fallback.clear();
            fallback = null;
        }
        window = null;
        Log.i(TAG, "copilote : fenêtre « parle » fermée (" + result + ")");
        String say = refusal;
        String check = voiceCheck;
        refusal = null;
        voiceCheck = VoiceCheck.OFF;
        if (!notify) {
            return;
        }
        onResult.accept(result == null ? PresenceWindow.Result.INTERRUPTED : result, say, check);
    }

    @Override
    public void close() {
        try {
            verifier.close();
        } catch (RuntimeException | LinkageError e) {
            Log.w(TAG, "copilote : fermeture du vérificateur « parle » : " + e.getClass().getSimpleName());
        }
    }
}
