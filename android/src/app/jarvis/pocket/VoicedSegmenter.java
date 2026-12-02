package app.jarvis.pocket;

/**
 * Découpe de la parole en segments (1.50, repli de la fenêtre « parle »), partie pure : on lui dit, bloc par bloc, s'il est
 * voisé. Un segment commence au premier bloc voisé et finit après {@link #END_QUIET_MS} de blocs calmes de suite ; il ne
 * compte que s'il a au moins {@link #MIN_VOICED_MS} de blocs voisés et si son étendue voisée ne dépasse pas
 * {@link #MAX_SEGMENT_MS} (sinon : trop long, ni rendu par {@link #onBlock} ni par {@link #current}). Aucun audio ici : seulement des indices d'échantillons.
 */
final class VoicedSegmenter {
    static final int SAMPLES_PER_MS = 16;
    static final int MIN_VOICED_MS = 240;
    static final int END_QUIET_MS = 500;
    /** Durée voisée maximale d'un segment (comme ParleSession.MAX_SPEECH_SAMPLES) : au-delà il n'est jamais rendu. */
    static final int MAX_SEGMENT_MS = 1600;

    /** Un segment fini : indices d'échantillons (même repère que les blocs donnés), fin = fin du dernier bloc lu. */
    static final class Segment {
        final long start;
        final long end;
        final int voicedMs;

        Segment(long start, long end, int voicedMs) {
            this.start = start;
            this.end = end;
            this.voicedMs = voicedMs;
        }
    }

    private boolean open;
    private long segStart;
    private long lastEnd;
    private long voicedSamples;
    private long lastVoicedEnd;
    private boolean tooLong;
    private long quietSamples;
    private long totalVoicedSamples;

    /** Bloc suivant ; rend le segment qu'il vient de finir (assez voisé), sinon null. */
    Segment onBlock(long start, int length, boolean voiced) {
        lastEnd = start + length;
        if (voiced) {
            if (!open) {
                open = true;
                segStart = start;
                voicedSamples = 0;
                tooLong = false;
            }
            lastVoicedEnd = start + length;
            if (lastVoicedEnd - segStart > (long) MAX_SEGMENT_MS * SAMPLES_PER_MS) {
                tooLong = true;
            }
            voicedSamples += length;
            totalVoicedSamples += length;
            quietSamples = 0;
            return null;
        }
        if (!open) {
            return null;
        }
        quietSamples += length;
        if (quietSamples < (long) END_QUIET_MS * SAMPLES_PER_MS) {
            return null;
        }
        Segment done = current();
        open = false;
        tooLong = false;
        quietSamples = 0;
        voicedSamples = 0;
        return done;
    }

    /** Segment en cours s'il a déjà assez de parole voisée et n'est pas trop long, sinon null (la fenêtre se ferme, rien n'est fini). */
    Segment current() {
        if (!open || tooLong || voicedSamples < (long) MIN_VOICED_MS * SAMPLES_PER_MS) {
            return null;
        }
        return new Segment(segStart, lastEnd, (int) (voicedSamples / SAMPLES_PER_MS));
    }

    /** Durée voisée totale vue depuis le début. */
    long totalVoicedMs() {
        return totalVoicedSamples / SAMPLES_PER_MS;
    }
}
