package app.clovis.pocket;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Repli de la fenêtre « parle » (1.50, lot 2), partie pure (aucune dépendance Android ni Vosk). Quand l'étage 1 (empreinte
 * vocale) ne déclenche pas, un segment de parole fini est repassé dans la même vérification à grammaire fermée que l'étage 2.
 * Cette classe garde l'audio lu après la fin du bip EN MÉMOIRE VIVE seulement (borné à la durée de la fenêtre, jamais écrit,
 * effacé par {@link #clear}), découpe les segments voisés, compte les replis (au plus {@link #MAX_ATTEMPTS} par fenêtre) et
 * porte la règle d'acceptation : « parle » doit être le SEUL mot reconnu, avec les seuils et le calcul du début de l'étage 2.
 * Fil de veille seul.
 */
final class PresenceFallback {
    static final int MAX_ATTEMPTS = 2;
    static final int SAMPLES_PER_MS = 16;
    /** Marge gardée avant le début de la parole dans l'audio vérifié. */
    static final int MARGIN_MS = 300;
    /** Plancher du niveau efficace d'un bloc voisé (celui de la fenêtre grammaire-seule) et facteur sur le bruit de fond. */
    static final double MIN_RMS = PresenceDecision.LEAD_MIN_RMS;
    static final double NOISE_FACTOR = PresenceDecision.LEAD_NOISE_FACTOR;
    /** Le bruit de fond est le plus petit des premiers blocs CALMES vus (comme ParleSession). */
    static final int NOISE_BLOCKS = 4;
    /** Le mot « parle » doit commencer au début du segment voisé, à un bloc près (rien de voisé avant lui). */
    static final int START_TOLERANCE_SAMPLES = 80 * SAMPLES_PER_MS;

    /** Audio à vérifier : {@code audioStart} = indice du premier échantillon dans le repère de la fenêtre. */
    static final class Request {
        final short[] audio;
        final long audioStart;
        /** Numéro du repli, de 1 à {@link #MAX_ATTEMPTS}. */
        final int attempt;
        /** Indice, dans {@link #audio}, du premier bloc voisé du segment (le reste en amont est la marge). */
        final int speechIndex;

        Request(short[] audio, long audioStart, int attempt, int speechIndex) {
            this.audio = audio;
            this.audioStart = audioStart;
            this.attempt = attempt;
            this.speechIndex = speechIndex;
        }
    }

    /** Ce que la suite d'une vérification fait de la fenêtre : la résoudre, la fermer. */
    static final class Step {
        final boolean resolve;
        final boolean finish;

        Step(boolean resolve, boolean finish) {
            this.resolve = resolve;
            this.finish = finish;
        }
    }

    /** Décision du repli et ses motifs (classes et nombres seulement, pour le journal). */
    static final class Decision {
        final boolean accepted;
        final boolean onlyParle;
        final boolean startOk;
        /** Début du mot moins début de la parole voisée, en ms ; {@link PresenceDecision#NO_WORD} si non horodaté. */
        final int startOffsetMs;

        Decision(boolean accepted, boolean onlyParle, boolean startOk, int startOffsetMs) {
            this.accepted = accepted;
            this.onlyParle = onlyParle;
            this.startOk = startOk;
            this.startOffsetMs = startOffsetMs;
        }

        String describe() {
            String start = startOffsetMs == PresenceDecision.NO_WORD ? "non horodaté"
                    : String.format(Locale.ROOT, "mot à %+d ms du début de la parole", startOffsetMs);
            return "mot seul " + (onlyParle ? "oui" : "non") + ", début " + (startOk ? "ok" : "non") + " (" + start + ")";
        }
    }

    private final long beepEndSample;
    private final long ignoreUntil;
    private final VoicedSegmenter segmenter = new VoicedSegmenter();
    private final ArrayDeque<VoicedSegmenter.Segment> due = new ArrayDeque<>();
    private short[] buffer;
    private long filled;
    private double noise = Double.NaN;
    private int noiseBlocks;
    /** Niveau du dernier bloc de l'écho du bip (NaN : aucun lu). */
    private double echoTail = Double.NaN;
    private boolean firstAfterEcho = true;
    /** Début du segment né dans la parole qui couvrait déjà l'écho du bip : jamais vérifié (voir {@link #feed}). */
    private long echoBornStart = -1;
    private int attempts;
    private boolean closed;

    /**
     * @param beepEndSample indice (repère de la fenêtre) où le bip finit : rien avant n'est gardé ni écouté
     * @param capacitySamples taille maximale du tampon (durée de la fenêtre + marge) ; au-delà, l'audio est ignoré
     */
    PresenceFallback(long beepEndSample, long capacitySamples) {
        this.beepEndSample = beepEndSample;
        this.ignoreUntil = beepEndSample + PresenceWindow.IGNORE_AFTER_BEEP_MS * SAMPLES_PER_MS;
        this.buffer = new short[(int) Math.max(0, capacitySamples)];
    }

    /** Bloc lu ({@code blockStart} = indice de son premier échantillon). Avant la fin du bip, ou après effacement : ignoré. */
    void feed(long blockStart, short[] chunk) {
        if (buffer == null || chunk == null || chunk.length == 0 || blockStart < beepEndSample) {
            return;
        }
        long offset = blockStart - beepEndSample;
        if (offset + chunk.length > buffer.length) {
            return;
        }
        System.arraycopy(chunk, 0, buffer, (int) offset, chunk.length);
        filled = Math.max(filled, offset + chunk.length);
        double rms = PresenceDecision.rms(chunk);
        if (blockStart < ignoreUntil) {
            echoTail = rms; // écho du bip : gardé pour la marge, jamais pris pour de la parole ni pour le bruit de fond
            return;
        }
        // Voisé d'après le bruit connu AVANT ce bloc ; le bruit n'apprend que des blocs calmes (une parole dès le premier
        // bloc après l'écho ne gonfle donc jamais le seuil).
        double limit = Math.max(MIN_RMS, NOISE_FACTOR * (Double.isNaN(noise) ? 0.0 : noise));
        boolean voiced = rms >= limit;
        if (!voiced && rms < MIN_RMS && noiseBlocks < NOISE_BLOCKS) {
            noise = Double.isNaN(noise) ? rms : Math.min(noise, rms);
            noiseBlocks++;
        }
        if (firstAfterEcho) {
            firstAfterEcho = false;
            // Parole déjà là pendant l'écho et qui continue : un « parle » commencé pendant le bip est refusé comme à l'étage 2.
            if (voiced && !Double.isNaN(echoTail) && echoTail >= MIN_RMS) {
                echoBornStart = blockStart;
            }
        }
        VoicedSegmenter.Segment done = segmenter.onBlock(blockStart, chunk.length, voiced);
        if (done != null && !isEchoBorn(done)) {
            due.addLast(done);
        }
    }

    private boolean isEchoBorn(VoicedSegmenter.Segment seg) {
        return seg.start == echoBornStart;
    }

    /** Segment fini à vérifier maintenant (compte un repli), ou null : rien de fini, ou les replis sont épuisés. */
    Request takeDue() {
        if (due.isEmpty() || attempts >= MAX_ATTEMPTS) {
            due.clear();
            return null;
        }
        return request(due.pollFirst());
    }

    /**
     * Dernière vérification à la fermeture de la fenêtre (comptée dans les {@link #MAX_ATTEMPTS}) : un segment fini non
     * vérifié, sinon le segment voisé en cours. Null si rien à vérifier ou replis épuisés.
     */
    Request closeRequest() {
        if (closed || attempts >= MAX_ATTEMPTS) {
            closed = true;
            due.clear();
            return null;
        }
        closed = true;
        VoicedSegmenter.Segment seg = due.isEmpty() ? segmenter.current() : due.pollFirst();
        due.clear();
        return seg == null || isEchoBorn(seg) ? null : request(seg);
    }

    private Request request(VoicedSegmenter.Segment seg) {
        if (buffer == null) {
            return null;
        }
        long from = Math.max(beepEndSample, seg.start - (long) MARGIN_MS * SAMPLES_PER_MS);
        long to = Math.min(beepEndSample + filled, seg.end);
        if (to <= from) {
            return null;
        }
        short[] audio = Arrays.copyOfRange(buffer, (int) (from - beepEndSample), (int) (to - beepEndSample));
        attempts++;
        return new Request(audio, from, attempts, (int) Math.max(0, Math.min(audio.length, seg.start - from)));
    }

    int attempts() {
        return attempts;
    }

    /** Parole voisée totale vue (ms), pour le journal. */
    long speechMs() {
        return segmenter.totalVoicedMs();
    }

    /** Efface le tampon (rien n'est gardé ensuite). */
    void clear() {
        if (buffer != null) {
            Arrays.fill(buffer, (short) 0);
        }
        buffer = null;
        filled = 0;
        due.clear();
    }

    boolean cleared() {
        return buffer == null;
    }

    /**
     * Décision du repli : « parle » est le SEUL mot reconnu (aucun mot de tête toléré, [unk] et leurres refusés), confiance
     * comme à l'étage 2 ({@link PresenceDecision#accepts}). La règle du début de l'étage 2 ({@link PresenceDecision#lead}) ne
     * joue pas ici : l'audio vérifié ne contient pas le bip et la grammaire fermée avale un mot de tête (« tu parles », « on
     * parle »). Elle est remplacée par : le mot est horodaté et commence au début de la parole voisée, à un bloc (80 ms) près,
     * donc rien de voisé avant lui dans le segment. Un début inconnu refuse.
     */
    static Decision decide(List<String> words, List<Double> confs, double parleStartSeconds, WakeName name, Request request) {
        if (words == null || confs == null || request == null || request.audio == null) {
            return new Decision(false, false, false, PresenceDecision.NO_WORD);
        }
        boolean only = onlyParle(words);
        boolean timed = !Double.isNaN(parleStartSeconds) && parleStartSeconds >= 0;
        int offsetMs = PresenceDecision.NO_WORD;
        boolean startOk = false;
        if (timed) {
            long offset = Math.round(parleStartSeconds * SAMPLES_PER_MS * 1000) - request.speechIndex;
            offsetMs = (int) (offset / SAMPLES_PER_MS);
            startOk = Math.abs(offset) <= START_TOLERANCE_SAMPLES;
        }
        boolean accepted = only && startOk && PresenceDecision.accepts(words, confs, true, name);
        return new Decision(accepted, only, startOk, offsetMs);
    }

    /**
     * Suite d'une vérification du repli (fonction pure, testée sur une fenêtre réelle) : un verdict accepté ou un refus du
     * contrôle de voix résout la fenêtre ({@link PresenceWindow#resolveByFallback}) ; en cours de fenêtre elle se ferme
     * aussitôt, à la fermeture (délai) la fermeture suit d'elle-même. Un refus sans phrase laisse la fenêtre ouverte.
     */
    static Step apply(PresenceWindow window, boolean accepted, boolean voiceRefused, boolean atClose) {
        boolean resolve = accepted || voiceRefused;
        if (resolve) {
            window.resolveByFallback(accepted);
        }
        return new Step(resolve, resolve && !atClose);
    }

    private static boolean onlyParle(List<String> words) {
        List<String> heard = new ArrayList<>();
        for (String word : words) {
            String w = word == null ? "" : word.trim().toLowerCase(Locale.ROOT);
            if (!w.isEmpty()) {
                heard.add(w);
            }
        }
        return heard.size() == 1 && PresenceDecision.WORD.equals(heard.get(0));
    }

    /** Ligne de fermeture de la fenêtre : nombres et classes seulement, jamais d'audio ni de mot. */
    static String closeLine(double bestScore, double threshold, int levelMax, long speechMs, int attempts, String verdict) {
        String fallback = attempts <= 0 ? "non" : "tenté " + attempts + " fois";
        return String.format(Locale.ROOT, "fenêtre « parle » : meilleur score %.3f (seuil %.3f), niveau max %d, parole %d ms, "
                + "repli %s, verdict %s", bestScore, threshold, levelMax, speechMs, fallback, verdict);
    }
}
