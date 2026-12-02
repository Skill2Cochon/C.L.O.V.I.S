package app.clovis.pocket;

/**
 * Clôture d'une séance d'écoute (java pur, sans fil ni attente, une requête au plus par {@link #tick}) :
 * 1. DRAIN : attendre la fin des transcriptions et des envois en cours, 30 s au plus ;
 * 2. STOP : {@code POST stop} (202 ou 409 acceptés ; réseau ou 5xx : 3 essais en tout, 1 s puis 3 s ; sinon annulation) ;
 * 3. RESULT : sonder {@code GET result} toutes les secondes, 90 s au plus.
 * Une séance déjà close par le serveur (409 sur un texte ou un ping) saute DRAIN et STOP.
 */
final class ListenFinish {
    static final long DRAIN_MS = 30000L;
    static final long RESULT_TIMEOUT_MS = 90000L;
    static final long RESULT_POLL_MS = 1000L;
    static final long[] STOP_RETRY_MS = {1000L, 3000L};

    enum Kind { PENDING, RESULT, CANCEL, TIMEOUT, GONE }

    /** Issue d'une étape. {@code result} n'est rempli que pour {@link Kind#RESULT}. */
    static final class Status {
        final Kind kind;
        final ListenWire.ResultView result;

        Status(Kind kind, ListenWire.ResultView result) {
            this.kind = kind;
            this.result = result;
        }
    }

    private static final Status PENDING = new Status(Kind.PENDING, null);

    private enum Phase { DRAIN, STOP, RESULT }

    private final String session;
    private final long startedMs;
    private Phase phase;
    private long nextMs;
    private long resultStartMs;
    private int stopTries;
    private boolean forced;

    ListenFinish(String session, long nowMs, boolean serverAlreadyClosed) {
        this.session = session;
        this.startedMs = nowMs;
        this.phase = serverAlreadyClosed ? Phase.RESULT : Phase.DRAIN;
        this.resultStartMs = nowMs;
        this.nextMs = nowMs;
    }

    /** Vrai si l'attente de 30 s a été coupée alors que du travail restait (à compter comme non transcrit). */
    boolean forcedDrain() {
        return forced;
    }

    Status tick(ListenPorts.Server server, long now, boolean drained) {
        if (phase == Phase.DRAIN) {
            if (!drained && now - startedMs < DRAIN_MS) {
                return PENDING;
            }
            forced = !drained;
            phase = Phase.STOP;
            nextMs = now;
        }
        if (phase == Phase.STOP) {
            Status stopped = stop(server, now);
            if (stopped != null) {
                return stopped;
            }
        }
        return phase == Phase.RESULT ? result(server, now) : PENDING;
    }

    /** Null : passer au résultat (ou attendre un nouvel essai, phase inchangée). */
    private Status stop(ListenPorts.Server server, long now) {
        if (now < nextMs) {
            return PENDING;
        }
        int status = server.stop(session).status;
        if (status == 200 || status == 202 || status == 409) {
            phase = Phase.RESULT;
            resultStartMs = now;
            nextMs = now;
            return null;
        }
        if (status == 0 || status >= 500) {
            stopTries++;
            if (stopTries <= STOP_RETRY_MS.length) {
                nextMs = now + STOP_RETRY_MS[stopTries - 1];
                return PENDING;
            }
        }
        return new Status(Kind.CANCEL, null);
    }

    private Status result(ListenPorts.Server server, long now) {
        if (now < nextMs) {
            return PENDING;
        }
        if (now - resultStartMs >= RESULT_TIMEOUT_MS) {
            return new Status(Kind.TIMEOUT, null);
        }
        ListenPorts.Reply reply = server.result(session);
        nextMs = now + RESULT_POLL_MS;
        if (reply.status == 200) {
            ListenWire.ResultView view = ListenWire.resultOf(reply.body);
            return view == null ? PENDING : new Status(Kind.RESULT, view);
        }
        if (reply.status == 202 || reply.status == 0 || reply.status >= 500) {
            return PENDING;
        }
        return new Status(Kind.GONE, null);
    }
}
