package app.clovis.pocket;

import java.util.Arrays;
import java.util.Locale;

/**
 * Fenêtre « parle » de 8 s en grammaire fermée seule (1.48, lot B, L9), sans empreinte : une seule vérification Vosk
 * ({@link Verifier}), confiance du mot d'au moins 0,85 ({@link ParleWindowPlan#grammarAccepts}), puis le contrôle de voix
 * ({@link Gate}). Java pur : le temps est compté en échantillons (16 kHz), les blocs viennent de la boucle de veille ou du
 * micro court de {@code ParleMic}. Un fil seulement.
 *
 * <p>Déroulé : tout ce qui précède la fin du bip et son écho (+ 150 ms, comme {@link PresenceWindow}) est ignoré ; les
 * 4 premiers blocs calmes donnent le bruit de fond ; un bloc au-dessus de max(350, 3 x bruit) est de la parole ; le segment
 * va de 400 ms avant ce bloc à 400 ms de calme (ou 1,6 s de parole au plus), puis UNE vérification, jamais deux (règle 1.14,
 * seuil non assoupli). Rien n'a été dit à 8 s après le bip : NOTHING. L'audio vit seulement dans un anneau de 3 s en
 * mémoire : jamais écrit, jamais journalisé (la ligne de journal ne porte que des nombres et des classes).
 */
final class ParleSession {
    /** Vérification d'un segment par Vosk (port : le banc PC donne ses propres mots). */
    interface Verifier {
        PresenceVerifier.Outcome verify(short[] audio);
    }

    /** Contrôle de voix du segment accepté (en production {@code CommandGate.run(null, segment, false)}). */
    interface Gate {
        CommandGate.Verdict check(short[] segment);
    }

    enum Step { LISTENING, DONE }

    static final int SAMPLES_PER_MS = 16;
    /** Blocs calmes dont le plus petit RMS donne le bruit de fond. */
    static final int NOISE_BLOCKS = 4;
    /** 1,6 s de parole au plus dans le segment vérifié. */
    static final int MAX_SPEECH_SAMPLES = 1600 * SAMPLES_PER_MS;
    /** 400 ms avant la parole, et 400 ms de calme pour la finir. */
    static final int LEAD_SAMPLES = PresenceDecision.LEAD_SAMPLES;
    static final int RING_SAMPLES = 3 * 1000 * SAMPLES_PER_MS;

    /** Durée de la fenêtre en échantillons, comptée à partir de la fin du bip. */
    static long windowSamples() {
        return PresenceGate.WINDOW_MS * SAMPLES_PER_MS;
    }

    private final Verifier verifier;
    private final Gate gate;
    private final long beepEndSample;
    private final long ignoreUntil;
    private final long windowEnd;
    private final AudioRing ring = new AudioRing(RING_SAMPLES);
    private final double[] noise = new double[NOISE_BLOCKS];
    private int noiseCount;
    private long pos;
    private boolean speaking;
    private long speechStart;
    private long segmentStart;
    private long calmRun;
    /** Fin (en échantillons) du dernier bloc de parole : la durée de parole jugeable va de speechStart à là (1.57, M1). */
    private long lastVoiceEnd;
    private boolean done;
    private PresenceWindow.Result result;
    private String refusal;
    private String voiceCheck = VoiceCheck.OFF;
    private String line = "";
    private int verifications;

    /**
     * @param windowSamples durée de la fenêtre après la fin du bip ({@link #windowSamples()})
     * @param beepEndSample échantillons lus entre l'ouverture et la fin du bip ; 0 si aucun bip n'a joué
     */
    ParleSession(Verifier verifier, Gate gate, long windowSamples, long beepEndSample) {
        this.verifier = verifier;
        this.gate = gate;
        this.beepEndSample = Math.max(0, beepEndSample);
        this.ignoreUntil = this.beepEndSample + PresenceWindow.IGNORE_AFTER_BEEP_MS * SAMPLES_PER_MS;
        this.windowEnd = this.beepEndSample + windowSamples;
    }

    /** Bloc suivant (n'importe quelle taille, 80 ms en pratique). DONE : lire {@link #result()}. */
    Step onBlock(short[] chunk) {
        if (done) {
            return Step.DONE;
        }
        long blockStart = pos;
        pos += chunk.length;
        ring.push(chunk);
        if (blockStart >= ignoreUntil) {
            double rms = PresenceDecision.rms(chunk);
            double limit = speechLimit();
            if (!speaking) {
                if (rms > limit) {
                    speaking = true;
                    speechStart = blockStart;
                    lastVoiceEnd = pos;
                    segmentStart = Math.max(Math.max(blockStart - LEAD_SAMPLES, ignoreUntil), pos - RING_SAMPLES);
                    calmRun = 0;
                } else if (rms < PresenceDecision.LEAD_MIN_RMS && noiseCount < NOISE_BLOCKS) {
                    noise[noiseCount++] = rms;
                }
            } else if (rms > limit) {
                calmRun = 0;
                lastVoiceEnd = pos;
            } else {
                calmRun += chunk.length;
            }
        }
        if (speaking) {
            if (calmRun >= LEAD_SAMPLES || pos - speechStart >= MAX_SPEECH_SAMPLES || pos >= windowEnd) {
                return verifyOnce();
            }
            return Step.LISTENING;
        }
        if (pos >= windowEnd) {
            return finish(PresenceWindow.Result.NOTHING, null, VoiceCheck.OFF);
        }
        return Step.LISTENING;
    }

    /** Bouton micro, carte, appel, arrêt, préemption : la fenêtre se ferme sans rien décider. */
    void interrupt() {
        if (!done) {
            finish(PresenceWindow.Result.INTERRUPTED, null, VoiceCheck.OFF);
        }
    }

    boolean done() {
        return done;
    }

    PresenceWindow.Result result() {
        return result;
    }

    /** Phrase de refus à dire (contrôle de voix) ; null sinon. */
    String refusalPhrase() {
        return refusal;
    }

    /** Attestation de voix du « parle » (1.57) : « accepte », « refuse » ou « eteint » (rien jugé, interrompu). */
    String voiceCheck() {
        return voiceCheck;
    }

    /** Nombre de vérifications Vosk faites : 0 ou 1, jamais plus. */
    int verifications() {
        return verifications;
    }

    /** Ligne de journal de la vérification (classes et nombres seulement) ; vide si aucune n'a eu lieu. */
    String logLine() {
        return line;
    }

    private double speechLimit() {
        double floor = PresenceDecision.noiseFloor(Arrays.copyOf(noise, noiseCount));
        return Math.max(PresenceDecision.LEAD_MIN_RMS, PresenceDecision.LEAD_NOISE_FACTOR * floor);
    }

    private Step verifyOnce() {
        int length = (int) Math.max(0, Math.min(RING_SAMPLES, pos - segmentStart));
        short[] segment = ring.tail(length);
        long audioStart = pos - segment.length;
        double floor = PresenceDecision.noiseFloor(Arrays.copyOf(noise, noiseCount));
        verifications++;
        PresenceVerifier.Outcome outcome;
        try {
            outcome = verifier.verify(segment);
        } catch (RuntimeException | LinkageError e) {
            // Jamais d'acceptation par défaut.
            line = "« parle » rejeté (vérification en échec : " + e.getClass().getSimpleName() + ")";
            return finish(PresenceWindow.Result.REJECTED, null, VoiceCheck.OFF);
        }
        PresenceTap.Verdict verdict = PresenceTap.judge(outcome, segment, audioStart, ignoreUntil, beepEndSample, floor);
        boolean accepted = ParleWindowPlan.grammarAccepts(verdict.accepted, outcome.parleConfidence());
        // 1.57 (M1) : le seuil « trop court » porte sur la parole, pas sur le segment (qui garde 400 ms de calme de chaque côté).
        long speechMs = Math.max(0, lastVoiceEnd - speechStart) / SAMPLES_PER_MS;
        CommandGate.Verdict gateVerdict = accepted ? ParleWindowPlan.judgeIfLongEnough(speechMs, () -> gate.check(segment))
                : null;
        ParleWindowPlan.After after = ParleWindowPlan.afterVoice(accepted, gateVerdict);
        line = String.format(Locale.ROOT, "« parle » %s (grammaire seule, confiance %.2f, début %s (%s), %s, segment %d ms%s)",
                accepted ? "accepté" : "rejeté", outcome.parleConfidence(), verdict.lead.passed ? "ok" : "non",
                verdict.lead.describe(), outcome.describe(), segment.length / SAMPLES_PER_MS,
                accepted ? ", voix " + (after.result == PresenceWindow.Result.ACCEPTED ? "reconnue" : "refusée") : "");
        return finish(after.result, after.refusalPhrase, after.voiceCheck);
    }

    private Step finish(PresenceWindow.Result r, String phrase, String check) {
        done = true;
        result = r;
        refusal = phrase;
        voiceCheck = VoiceCheck.clean(check);
        ring.clear();
        return Step.DONE;
    }
}
