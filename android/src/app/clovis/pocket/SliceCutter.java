package app.clovis.pocket;

/**
 * Découpe l'audio de l'écoute muette en tranches (pure, immuable : chaque bloc de 80 ms rend un nouveau découpeur).
 * Parole = RMS &ge; max(350, 3 x bloc le plus calme vu). Le plancher de calme part d'une valeur fixe
 * ({@link ListenTuning#INITIAL_QUIET_RMS}) et se reporte d'une tranche à la suivante. Coupure : tranche assez longue ET
 * pause de 700 ms, ou 60 s, ou changement de sortie audio ({@link #withRoute}, raison {@code route}). Une tranche avec
 * moins de 1 s de parole est marquée à jeter ; celles de gros volume (niveau max au-dessus de
 * {@link ListenTuning#LEVEL_THRESHOLD}) sont comptées ({@link #discardedLoud()}).
 * 1.46, en appel seulement ({@link ListenRules#pauseCuts}, {@link ListenRules#keepSlice(int, boolean, String)}) : une
 * pause ne coupe pas une tranche qui a moins de 1 s de parole (elle continue, sauf après 20 s de calme d'affilée : elle
 * est alors coupée et jetée), et la tranche coupée par l'arrêt ou par un changement de sortie est gardée dès 240 ms de
 * parole. Le plafond de 60 s et la pièce ne changent pas.
 */
final class SliceCutter {
    enum Mode { ROOM, CALL }

    static final String REASON_PAUSE = "pause";
    static final String REASON_MAX = "max";
    static final String REASON_ROUTE = "route";
    static final String REASON_FLUSH = "flush";

    /** Une tranche terminée. {@code reason} : "pause", "max", "route" ou "flush". {@code hearing} peut être null. */
    static final class Cut {
        final int durationMs;
        final int speechMs;
        final boolean keep;
        final String reason;
        final String label;
        final CallRoute.Hearing hearing;
        final long maxRms;

        Cut(int durationMs, int speechMs, String reason, String label, CallRoute.Hearing hearing, long maxRms,
                boolean call) {
            this.durationMs = durationMs;
            this.speechMs = speechMs;
            this.keep = ListenRules.keepSlice(speechMs, call, reason);
            this.reason = reason;
            this.label = label;
            this.hearing = hearing;
            this.maxRms = maxRms;
        }

        /** Tranche jetée alors qu'elle était forte : de la voix a pu être perdue (essais C1 à C5). */
        boolean loudDiscard() {
            return !keep && maxRms > ListenTuning.LEVEL_THRESHOLD;
        }
    }

    /** Résultat d'un bloc : découpeur suivant, bloc voisé ou non, tranche terminée (ou null). */
    static final class Step {
        final SliceCutter next;
        final boolean voiced;
        final Cut cut;

        Step(SliceCutter next, boolean voiced, Cut cut) {
            this.next = next;
            this.voiced = voiced;
            this.cut = cut;
        }
    }

    private final Mode mode;
    private final String label;
    private final CallRoute.Hearing hearing;
    private final int blocks;
    private final int speechBlocks;
    private final int pauseBlocks;
    private final long quietest;
    private final long maxRms;
    private final int discardedLoud;

    private SliceCutter(Mode mode, String label, CallRoute.Hearing hearing, int blocks, int speechBlocks,
            int pauseBlocks, long quietest, long maxRms, int discardedLoud) {
        this.mode = mode;
        this.label = label;
        this.hearing = hearing;
        this.blocks = blocks;
        this.speechBlocks = speechBlocks;
        this.pauseBlocks = pauseBlocks;
        this.quietest = quietest;
        this.maxRms = maxRms;
        this.discardedLoud = discardedLoud;
    }

    static SliceCutter start(Mode mode, String label) {
        return start(mode, label, null);
    }

    static SliceCutter start(Mode mode, String label, CallRoute.Hearing hearing) {
        return fresh(mode, label, hearing, ListenTuning.INITIAL_QUIET_RMS, 0);
    }

    private static SliceCutter fresh(Mode mode, String label, CallRoute.Hearing hearing, long quietest,
            int discardedLoud) {
        return new SliceCutter(mode, label, hearing, 0, 0, 0, quietest, 0, discardedLoud);
    }

    int blocks() {
        return blocks;
    }

    /** Tranches jetées à gros volume depuis le départ (une partie vidée par {@link #flush()} n'y est pas). */
    int discardedLoud() {
        return discardedLoud;
    }

    /** Nouvelle étiquette, sortie inchangée : voir {@link #withRoute}. */
    Step withLabel(String newLabel) {
        return withRoute(newLabel, hearing);
    }

    /**
     * Nouvelle sortie audio. Si l'étiquette ou le {@code hearing} change et que la tranche contient des blocs, elle est
     * COUPÉE (raison {@code route}) : la partie d'avant garde son étiquette et son hearing, la suite prend les nouveaux.
     * Tranche vide : changement immédiat, aucune coupure.
     */
    Step withRoute(String newLabel, CallRoute.Hearing newHearing) {
        boolean same = label.equals(newLabel) && hearing == newHearing;
        if (same) {
            return new Step(this, false, null);
        }
        if (blocks == 0) {
            return new Step(fresh(mode, newLabel, newHearing, quietest, discardedLoud), false, null);
        }
        Cut cut = new Cut(blocks * ListenTuning.BLOCK_MS, speechBlocks * ListenTuning.BLOCK_MS, REASON_ROUTE, label,
                hearing, maxRms, mode == Mode.CALL);
        return new Step(fresh(mode, newLabel, newHearing, quietest, discardedLoud + (cut.loudDiscard() ? 1 : 0)),
                false, cut);
    }

    Step push(int rms) {
        long level = Math.max(0, rms);
        long quiet = Math.min(quietest, level);
        boolean voiced = level >= Math.max(ListenTuning.SPEECH_FLOOR_RMS, ListenTuning.SPEECH_NOISE_FACTOR * quiet);
        int total = blocks + 1;
        int speech = speechBlocks + (voiced ? 1 : 0);
        int pause = voiced ? 0 : pauseBlocks + 1;
        long peak = Math.max(maxRms, level);
        int durationMs = total * ListenTuning.BLOCK_MS;
        int minMs = mode == Mode.CALL ? ListenTuning.CALL_MIN_SLICE_MS : ListenTuning.ROOM_MIN_SLICE_MS;
        String reason = null;
        if (durationMs >= ListenTuning.MAX_SLICE_MS) {
            reason = REASON_MAX;
        } else if (durationMs >= minMs && pause * ListenTuning.BLOCK_MS >= ListenTuning.PAUSE_CUT_MS
                && ListenRules.pauseCuts(mode == Mode.CALL, speech * ListenTuning.BLOCK_MS,
                        pause * ListenTuning.BLOCK_MS)) {
            reason = REASON_PAUSE;
        }
        if (reason != null) {
            Cut cut = new Cut(durationMs, speech * ListenTuning.BLOCK_MS, reason, label, hearing, peak,
                    mode == Mode.CALL);
            return new Step(fresh(mode, label, hearing, quiet, discardedLoud + (cut.loudDiscard() ? 1 : 0)), voiced,
                    cut);
        }
        return new Step(new SliceCutter(mode, label, hearing, total, speech, pause, quiet, peak, discardedLoud),
                voiced, null);
    }

    /** Fin de l'écoute : la tranche partielle (null si aucun bloc). */
    Cut flush() {
        if (blocks == 0) {
            return null;
        }
        return new Cut(blocks * ListenTuning.BLOCK_MS, speechBlocks * ListenTuning.BLOCK_MS, REASON_FLUSH, label, hearing,
                maxRms, mode == Mode.CALL);
    }
}
