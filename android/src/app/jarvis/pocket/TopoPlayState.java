package app.jarvis.pocket;

/**
 * État de lecture du topo (1.51), pur et immuable : repos, lecture, pause (avec sa cause), fin, arrêt. Chaque transition
 * rend un nouvel état ; une transition interdite rend l'état tel quel. Le temps écouté ne compte que la lecture. Banc :
 * {@code TopoPlayStateCheck}.
 */
final class TopoPlayState {
    enum Mode { REST, PLAY, PAUSE, END, STOP }

    static final String CAUSE_VOICE = "voix";
    static final String CAUSE_PRESS = "appui";
    static final String CAUSE_CALL = "appel";
    static final String CAUSE_FOCUS = "focus";
    static final String CAUSE_JARVIS = "jarvis";
    static final String CAUSE_NOISY = "bruit";
    static final String CAUSE_NOTIFICATION = "notification";

    final Mode mode;
    final String cause;
    final int positionS;
    final long listenedMs;
    /** Début de la lecture en cours, ou début de la pause. */
    final long sinceMs;

    private TopoPlayState(Mode mode, String cause, int positionS, long listenedMs, long sinceMs) {
        this.mode = mode;
        this.cause = cause;
        this.positionS = positionS;
        this.listenedMs = listenedMs;
        this.sinceMs = sinceMs;
    }

    static TopoPlayState rest(int positionS) {
        return new TopoPlayState(Mode.REST, "", Math.max(0, positionS), 0, 0);
    }

    static boolean known(String cause) {
        return CAUSE_VOICE.equals(cause) || CAUSE_PRESS.equals(cause) || CAUSE_CALL.equals(cause)
                || CAUSE_FOCUS.equals(cause) || CAUSE_JARVIS.equals(cause) || CAUSE_NOISY.equals(cause)
                || CAUSE_NOTIFICATION.equals(cause);
    }

    boolean playing() {
        return mode == Mode.PLAY;
    }

    boolean paused() {
        return mode == Mode.PAUSE;
    }

    boolean active() {
        return mode == Mode.PLAY || mode == Mode.PAUSE;
    }

    int listenedS() {
        return (int) (listenedMs / 1000L);
    }

    /** Durée de la pause en cours (0 hors pause). */
    long pausedMs(long nowMs) {
        return mode == Mode.PAUSE ? Math.max(0, nowMs - sinceMs) : 0;
    }

    /** Démarre une lecture (depuis le repos, la fin, l'arrêt ou la pause). Le temps écouté repart à zéro hors pause. */
    TopoPlayState start(int fromS, long nowMs) {
        if (mode == Mode.PLAY) {
            return this;
        }
        long listened = mode == Mode.PAUSE ? listenedMs : 0;
        return new TopoPlayState(Mode.PLAY, "", Math.max(0, fromS), listened, nowMs);
    }

    /** Avance la position pendant la lecture. */
    TopoPlayState tick(int posS, long nowMs) {
        if (mode != Mode.PLAY) {
            return this;
        }
        long add = Math.max(0, nowMs - sinceMs);
        return new TopoPlayState(Mode.PLAY, "", Math.max(0, posS), listenedMs + add, nowMs);
    }

    TopoPlayState pause(String why, int posS, long nowMs) {
        if (mode != Mode.PLAY) {
            return this;
        }
        long add = Math.max(0, nowMs - sinceMs);
        return new TopoPlayState(Mode.PAUSE, known(why) ? why : CAUSE_PRESS, Math.max(0, posS), listenedMs + add, nowMs);
    }

    /**
     * 1.61 : depuis une PAUSE, la même pause avec une autre cause (même position, même temps écouté, {@code sinceMs}
     * inchangé). Hors pause : l'état tel quel. Sert à rendre définitive une pause posée par Jarvis, un focus ou un appel.
     */
    TopoPlayState hold(String why, long nowMs) {
        if (mode != Mode.PAUSE) {
            return this;
        }
        return new TopoPlayState(Mode.PAUSE, known(why) ? why : CAUSE_PRESS, positionS, listenedMs, sinceMs);
    }

    TopoPlayState resume(long nowMs) {
        if (mode != Mode.PAUSE) {
            return this;
        }
        return new TopoPlayState(Mode.PLAY, "", positionS, listenedMs, nowMs);
    }

    TopoPlayState end(long nowMs) {
        if (mode != Mode.PLAY) {
            return this;
        }
        long add = Math.max(0, nowMs - sinceMs);
        return new TopoPlayState(Mode.END, "", 0, listenedMs + add, nowMs);
    }

    TopoPlayState stop(int posS, long nowMs) {
        if (mode == Mode.PLAY) {
            long add = Math.max(0, nowMs - sinceMs);
            return new TopoPlayState(Mode.STOP, "", Math.max(0, posS), listenedMs + add, nowMs);
        }
        if (mode == Mode.PAUSE) {
            return new TopoPlayState(Mode.STOP, "", Math.max(0, posS), listenedMs, nowMs);
        }
        return this;
    }
}
