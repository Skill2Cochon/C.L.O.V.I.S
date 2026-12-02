package app.jarvis.pocket;

import java.util.Arrays;

import app.jarvis.pocket.ListenState.CloseReason;
import app.jarvis.pocket.ListenState.Origin;
import app.jarvis.pocket.ListenState.Transition;

/**
 * Socle de {@link ListenLoop} (1.36, lot 3a) : état, entrée dans la séance, armement, découpe en tranches. NON BRANCHÉE.
 */
abstract class ListenBase {
    static final int BUFFER_SAMPLES = ListenTuning.SAMPLE_RATE_HZ * (ListenTuning.MAX_SLICE_MS / 1000)
            + ListenTuning.BLOCK_SAMPLES;

    enum Phase { NONE, LISTENING, FINISHING }

    final ListenPorts.Server server;
    final ListenPorts.Transcriber transcriber;
    final ListenPorts.Env env;
    final ListenPorts.Notifier notes;
    final ListenPorts.Log log;
    final short[] block = new short[ListenTuning.BLOCK_SAMPLES];

    ListenState state = ListenState.idle();
    CallRoute route = CallRoute.initial();
    Phase phase = Phase.NONE;
    SliceCutter cutter;
    SliceQueue<ListenPorts.Slice> queue = SliceQueue.empty();
    ListenSender sender = new ListenSender();
    ListenFinish finish;
    short[] buffer;
    int buffered;
    String session = "";
    boolean wasCall;
    boolean acceptText;
    boolean forcedCounted;
    long startMs;
    long lastSpeechMs;
    long lastPingMs;
    long lastCheckMs;
    long confirmSinceMs;
    final int[] seqs = new int[3];
    int sentMixed;
    int sentSelf;
    int sentTotal;
    int rejected;
    int forcedLost;
    /** Trace durable (1.46) : éteinte tant que le pilote ne la branche pas. Nombres et codes fermés seulement. */
    ListenTrace trace = ListenTrace.OFF;
    CallRoute.Output tracedOutput;
    long txStartMs;
    ListenTrace.Stop stopCause = ListenTrace.Stop.AUTRE;
    long stopSinceMs = -1L;
    int stopHttp = -1;
    boolean stopTraced;

    ListenBase(ListenPorts.Server server, ListenPorts.Transcriber transcriber, ListenPorts.Env env,
            ListenPorts.Notifier notes, ListenPorts.Log log) {
        this.server = new Traced(server);
        this.transcriber = transcriber;
        this.env = env;
        this.notes = notes;
        this.log = log;
    }

    // ------------------------------------------------------------------ état

    ListenState.State state() {
        return state.state();
    }

    String session() {
        return session;
    }

    /** Le pilote doit lire le micro et appeler {@link #step}. */
    boolean wantsAudio() {
        return phase == Phase.LISTENING && state.isListening();
    }

    /** Une séance existe (armement, écoute ou clôture) : le pilote doit continuer d'appeler {@link #tick}. */
    boolean busy() {
        return state.isActive();
    }

    int pendingSlices() {
        return queue.pending();
    }

    /** Tranches jetées (file pleine), en échec ou perdues à la clôture : « N passages non transcrits ». */
    int untranscribed() {
        return queue.untranscribed() + forcedLost;
    }

    /** Tranches refusées par le serveur (400). */
    int rejectedSlices() {
        return rejected;
    }

    int sentSlices() {
        return sentTotal;
    }

    // ------------------------------------------------------------------ entrée

    Transition request(Origin origin, boolean inCall, boolean voiceAllowed) {
        Transition t = state.requestStart(origin, inCall, voiceAllowed, !inCall && env.roomBlocked());
        return entered(t);
    }

    Transition confirmRoom(boolean yes) {
        return entered(state.confirmRoom(yes));
    }

    Transition offer(boolean listedAndSafe) {
        Transition t = state.offer(listedAndSafe);
        state = t.state;
        if (!t.accepted() && !"sans-objet".equals(t.cause)) {
            notes.message(t.message);
        }
        return t;
    }

    void declineOffer() {
        state = state.declineOffer().state;
    }

    Transition entered(Transition t) {
        state = t.state;
        if (!t.accepted()) {
            log.line("écoute : refus (" + t.cause + ")");
            trace.refus(ListenTrace.Refus.of(t.cause), env.audioMode());   // 1.47 : durable (le journal Android s'efface)
            notes.message(t.message);
            return t;
        }
        if (state.state() == ListenState.State.CONFIRM) {
            confirmSinceMs = env.nowMs();
        }
        if (state.state() == ListenState.State.ARMING) {
            arm();
        }
        return t;
    }

    /** Armement : contrôles sans appel serveur, puis ouverture de la séance, puis les mêmes contrôles avec ses faits. */
    void arm() {
        ListenState.Arming probe = new ListenState.Arming(env.parakeetReady(), true, env.serverBusy(), env.audioMode(),
                env.callPackageSafe(), env.notificationVisible(), true, env.roomBlocked(), env.accessibilityOn());
        Transition checked = state.arm(probe);
        if (!checked.accepted()) {
            refuseArming(checked);
            return;
        }
        ListenPorts.Reply opened = server.start();
        String id = opened.status == 200 ? ListenWire.sessionOf(opened.body) : "";
        ListenState.Arming real = new ListenState.Arming(env.parakeetReady(), opened.status != 0, env.serverBusy(),
                env.audioMode(), env.callPackageSafe(), env.notificationVisible(), !id.isEmpty(), env.roomBlocked(),
                env.accessibilityOn());
        Transition t = state.arm(real);
        if (!t.accepted()) {
            if (!id.isEmpty()) {
                server.abort();
            }
            log.line("écoute : start statut " + opened.status);
            refuseArming(t);
            return;
        }
        state = t.state;
        begin(id);
    }

    void refuseArming(Transition t) {
        state = t.state;
        log.line("écoute : armement refusé (" + t.cause + ")");
        notes.message(t.message);
    }

    void begin(String id) {
        long now = env.nowMs();
        session = id;
        wasCall = state.call();
        startMs = now;
        lastSpeechMs = now;
        lastPingMs = now;
        lastCheckMs = now;
        Arrays.fill(seqs, 0);
        sentMixed = 0;
        sentSelf = 0;
        sentTotal = 0;
        rejected = 0;
        forcedLost = 0;
        forcedCounted = false;
        acceptText = true;
        queue = SliceQueue.empty();
        sender = new ListenSender();
        finish = null;
        buffer = new short[BUFFER_SAMPLES];
        buffered = 0;
        stopCause = ListenTrace.Stop.AUTRE;
        stopSinceMs = -1L;
        stopHttp = -1;
        stopTraced = false;
        tracedOutput = env.output();
        trace.seance();
        CallRoute.Decision d = route.decide(tracedOutput, wasCall);
        route = d.next;
        if (d.showHint) {
            notes.hint(CallRoute.HINT_TEXT);
        }
        cutter = SliceCutter.start(wasCall ? SliceCutter.Mode.CALL : SliceCutter.Mode.ROOM, d.label,
                wasCall ? d.hearing : null);
        phase = Phase.LISTENING;
        log.line("écoute : séance ouverte (" + (wasCall ? "appel" : "pièce") + ")");
    }

    void append(short[] audio) {
        int n = Math.min(audio.length, buffer.length - buffered);
        System.arraycopy(audio, 0, buffer, buffered, n);
        buffered += n;
    }

    static int rmsOf(short[] audio) {
        if (audio.length == 0) {
            return 0;
        }
        long sum = 0;
        for (short v : audio) {
            sum += (long) v * v;
        }
        return (int) Math.round(Math.sqrt((double) sum / audio.length));
    }
    static int labelIndex(String label) {
        return CallRoute.LABEL_MIXED.equals(label) ? 1 : CallRoute.LABEL_SELF.equals(label) ? 2 : 0;
    }

    void cutOut(SliceCutter.Cut cut) {
        short[] pcm = Arrays.copyOf(buffer, buffered);
        buffered = 0;
        ListenTrace.Cut why = ListenTrace.Cut.of(cut.reason);
        ListenTrace.Source source = ListenTrace.Source.of(cut.label);
        if (!cut.keep) {
            trace.tranche(why, source, cut.durationMs, cut.speechMs, cut.maxRms, ListenTrace.Fate.JETEE, -1);
            log.line("écoute : tranche jetée (" + cut.reason + ", parole " + cut.speechMs + " ms)");
            return;
        }
        int seq = seqs[labelIndex(cut.label)]++;
        long tMs = Math.max(0L, env.nowMs() - startMs - cut.durationMs);
        ListenPorts.Slice slice = new ListenPorts.Slice(pcm, cut.label, cut.hearing == null ? null : cut.hearing.wire,
                seq, tMs, cut.durationMs);
        SliceQueue.Result<ListenPorts.Slice> r = queue.offer(slice);
        queue = r.queue;
        trace.tranche(why, source, cut.durationMs, cut.speechMs, cut.maxRms,
                r.dropped != null ? ListenTrace.Fate.FILE_PLEINE : ListenTrace.Fate.GARDEE, seq);
        if (r.start != null) {
            startTranscription(r.start);
        }
        if (r.dropped != null) {
            log.line("écoute : tranche non transcrite (file pleine)");
        }
    }

    /** Lance un calcul et note son heure de départ (une seule tranche en calcul : {@link SliceQueue}). */
    void startTranscription(ListenPorts.Slice slice) {
        txStartMs = env.nowMs();
        transcriber.start(slice);
    }

    /**
     * Ligne ARRET de la trace : une par séance, la première cause gagne. Attente = temps écoulé depuis la décision
     * d'arrêt (0 si la séance finit sans elle) ; code du stop, -1 si aucun stop n'est parti.
     */
    void traceStop(ListenTrace.Stop cause) {
        if (stopTraced) {
            return;
        }
        stopTraced = true;
        trace.arret(cause, stopSinceMs < 0 ? 0L : Math.max(0L, env.nowMs() - stopSinceMs), stopHttp);
    }

    /**
     * Le serveur vu par la trace (1.46) : le code HTTP de chaque essai d'envoi d'une tranche, et celui du stop. Le
     * texte envoyé traverse sans être lu : la trace ne reçoit que la source, le numéro et le code.
     */
    private final class Traced implements ListenPorts.Server {
        private final ListenPorts.Server to;

        Traced(ListenPorts.Server to) {
            this.to = to;
        }

        @Override
        public ListenPorts.Reply start() {
            return to.start();
        }

        @Override
        public ListenPorts.Reply text(String session, int seq, long tMs, String source, String hearing, String text) {
            ListenPorts.Reply reply = to.text(session, seq, tMs, source, hearing, text);
            trace.envoi(ListenTrace.Source.of(source), seq, reply.status);
            return reply;
        }

        @Override
        public ListenPorts.Reply ping(String session) {
            return to.ping(session);
        }

        @Override
        public ListenPorts.Reply stop(String session) {
            ListenPorts.Reply reply = to.stop(session);
            stopHttp = reply.status;
            if (reply.status == 200 || reply.status == 202 || reply.status == 409) {
                traceStop(stopCause);      // stop accepté (mêmes codes que ListenFinish) : la séance s'arrête ici
            }
            return reply;
        }

        @Override
        public ListenPorts.Reply abort() {
            return to.abort();
        }

        @Override
        public ListenPorts.Reply result(String session) {
            return to.result(session);
        }
    }
}
