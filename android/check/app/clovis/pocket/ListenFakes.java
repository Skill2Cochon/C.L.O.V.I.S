package app.clovis.pocket;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Doubles de test de {@link ListenLoop} : horloge, serveur scripté, transcripteur, notifications, journal. */
final class ListenFakes {
    static final String SECRET = "secret-mot";

    private ListenFakes() {
    }

    static ListenPorts.Reply reply(int status, Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return new ListenPorts.Reply(status, m);
    }

    static ListenPorts.Reply done(String summary, String callNote) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("session", "s1");
        m.put("state", "done");
        m.put("summary", summary);
        m.put("message", "");
        m.put("proposals", Collections.emptyList());
        m.put("call_note", callNote);
        return new ListenPorts.Reply(200, m);
    }

    static final class Env implements ListenPorts.Env {
        long now = 1_000_000L;
        int mode;
        CallRoute.Output out = CallRoute.Output.SPEAKER;
        boolean micTaken;
        int battery = 80;
        boolean charging;
        int thermal;
        boolean notification = true;
        boolean parakeet = true;
        boolean busy;
        boolean packageSafe = true;
        boolean roomBlocked;
        boolean accessibility = true;
        int maxMin = 90;
        int silenceMin = 5;

        public long nowMs() { return now; }
        public int audioMode() { return mode; }
        public CallRoute.Output output() { return out; }
        public boolean micTaken() { return micTaken; }
        public int batteryPct() { return battery; }
        public boolean charging() { return charging; }
        public int thermalStatus() { return thermal; }
        public boolean notificationVisible() { return notification; }
        public boolean parakeetReady() { return parakeet; }
        public boolean serverBusy() { return busy; }
        public boolean callPackageSafe() { return packageSafe; }
        public boolean roomBlocked() { return roomBlocked; }
        public boolean accessibilityOn() { return accessibility; }
        public int maxMin() { return maxMin; }
        public int silenceMin() { return silenceMin; }
    }

    /** Une tranche reçue par le serveur. */
    static final class Sent {
        final int seq;
        final String source;
        final String hearing;
        final String text;

        Sent(int seq, String source, String hearing, String text) {
            this.seq = seq;
            this.source = source;
            this.hearing = hearing;
            this.text = text;
        }
    }

    static final class Server implements ListenPorts.Server {
        final List<String> calls = new ArrayList<>();
        final List<Sent> texts = new ArrayList<>();
        ListenPorts.Reply startReply = reply(200, "session", "s1");
        final Deque<ListenPorts.Reply> textReplies = new ArrayDeque<>();
        final Deque<ListenPorts.Reply> pingReplies = new ArrayDeque<>();
        final Deque<ListenPorts.Reply> stopReplies = new ArrayDeque<>();
        final Deque<ListenPorts.Reply> resultReplies = new ArrayDeque<>();
        ListenPorts.Reply textDefault = reply(200, "ok", true);
        ListenPorts.Reply stopDefault = reply(202, "state", "closing");
        ListenPorts.Reply resultDefault = done("Résumé", "");

        private static ListenPorts.Reply next(Deque<ListenPorts.Reply> queue, ListenPorts.Reply fallback) {
            return queue.isEmpty() ? fallback : queue.poll();
        }

        int count(String name) {
            int n = 0;
            for (String c : calls) {
                n += c.equals(name) ? 1 : 0;
            }
            return n;
        }

        Runnable onStart;

        public ListenPorts.Reply start() {
            calls.add("start");
            if (onStart != null) {
                onStart.run();
            }
            return startReply;
        }

        public ListenPorts.Reply text(String session, int seq, long tMs, String source, String hearing, String text) {
            calls.add("text");
            ListenPorts.Reply r = next(textReplies, textDefault);
            if (r.status == 200) {
                texts.add(new Sent(seq, source, hearing, text));
            }
            return r;
        }

        public ListenPorts.Reply ping(String session) { calls.add("ping"); return next(pingReplies, reply(200, "ok", true)); }
        public ListenPorts.Reply stop(String session) { calls.add("stop"); return next(stopReplies, stopDefault); }
        public ListenPorts.Reply abort() { calls.add("abort"); return reply(200, "aborted", 1L); }
        public ListenPorts.Reply result(String session) { calls.add("result"); return next(resultReplies, resultDefault); }
    }

    /** Transcripteur : rend le texte tout de suite, sauf en mode manuel (un seul calcul à la fois). */
    static final class Tx implements ListenPorts.Transcriber {
        final List<ListenPorts.Slice> started = new ArrayList<>();
        boolean manual;
        boolean fail;
        String fixed;
        /** Un seul créneau, comme le vrai transcripteur : un start pendant un calcul est ignoré. */
        boolean strict;
        int ignored;
        int cancelled;
        private ListenPorts.Slice computing;

        public void start(ListenPorts.Slice slice) {
            if (strict && computing != null) {
                ignored++;
                return;
            }
            started.add(slice);
            computing = slice;
        }

        public void cancel() {
            cancelled++;
            computing = null;
        }

        boolean idle() {
            return computing == null;
        }

        public ListenPorts.Done poll() {
            if (manual || computing == null) {
                return null;
            }
            ListenPorts.Slice s = computing;
            computing = null;
            return new ListenPorts.Done(s, fail ? "" : fixed != null ? fixed : SECRET + " tranche " + s.seq, !fail);
        }

        void release() {
            manual = false;
        }
    }

    static final class Notes implements ListenPorts.Notifier {
        final List<String> hints = new ArrayList<>();
        final List<String> messages = new ArrayList<>();
        final List<ListenWire.ResultView> results = new ArrayList<>();
        final List<String> callNotes = new ArrayList<>();

        public void hint(String text) { hints.add(text); }
        public void message(String text) { messages.add(text); }
        public void result(ListenWire.ResultView result, String callNote) {
            results.add(result);
            callNotes.add(callNote);
        }
    }

    static final class Log implements ListenPorts.Log {
        final List<String> lines = new ArrayList<>();

        public void line(String line) { lines.add(line); }

        boolean contains(String needle) {
            for (String l : lines) {
                if (l.contains(needle)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Trace captée en mémoire (1.46). Heure murale = une base fixe + l'horloge du montage, décalage +01:00 : mêmes
     * entrées, mêmes lignes, à l'octet près.
     */
    static final class TraceLog implements ListenTrace.Sink, ListenTrace.Clock {
        static final long BASE_WALL_MS = 1795428000000L;
        final List<String> lines = new ArrayList<>();
        private final Env env;

        TraceLog(Env env) {
            this.env = env;
        }

        public void line(String line) { lines.add(line); }
        public long wallMs() { return BASE_WALL_MS + env.now; }
        public int offsetMinutes(long wallMs) { return 60; }

        /** Les lignes d'une étape, sans l'heure, l'identifiant ni le délai : « ETAPE étiquette clé=valeur … ». */
        List<String> of(String step) {
            List<String> out = new ArrayList<>();
            for (String l : lines) {
                String body = body(l);
                if (body.startsWith(step + " ")) {
                    out.add(body);
                }
            }
            return out;
        }

        /** Toutes les lignes, sans l'heure, l'identifiant ni le délai. */
        List<String> bodies() {
            List<String> out = new ArrayList<>();
            for (String l : lines) {
                out.add(body(l));
            }
            return out;
        }

        static String body(String line) {
            String[] parts = line.split(" ", 4);
            return parts.length == 4 ? parts[3] : line;
        }
    }

    /** Montage complet : une boucle, ses doubles, et des aides pour nourrir l'audio. */
    static final class Rig {
        final Env env = new Env();
        final Server server = new Server();
        final Tx tx = new Tx();
        final Notes notes = new Notes();
        final Log log = new Log();
        final ListenLoop loop = new ListenLoop(server, tx, env, notes, log);
        final TraceLog trace = new TraceLog(env);

        {
            loop.trace = new ListenTrace(trace, trace);   // 1.46 : tous les cas tournent avec la trace allumée
        }

        void feed(int level, int blocks) {
            short[] b = new short[ListenTuning.BLOCK_SAMPLES];
            Arrays.fill(b, (short) level);
            for (int i = 0; i < blocks; i++) {
                env.now += ListenTuning.BLOCK_MS;
                loop.step(b);
            }
        }

        void speak(int seconds) {
            feed(2000, seconds * 1000 / ListenTuning.BLOCK_MS);
        }

        void quiet(int seconds) {
            feed(10, seconds * 1000 / ListenTuning.BLOCK_MS);
        }

        /** Parole puis la pause qui coupe la tranche. */
        void sentence(int seconds) {
            speak(seconds);
            feed(10, 12);
        }

        void tick(long ms) {
            env.now += ms;
            loop.tick();
        }

        /** Laisse la clôture se terminer : ticks de 200 ms au plus {@code max} fois. */
        void settle(int max) {
            for (int i = 0; i < max && loop.busy(); i++) {
                tick(200);
            }
        }

        void startRoom() {
            loop.request(ListenState.Origin.BUTTON, false, true);
            loop.confirmRoom(true);
        }

        void startCall() {
            env.mode = 3;
            loop.offer(true);
            loop.request(ListenState.Origin.OFFER_CONFIRM, true, true);
        }

        boolean logHasNoSecret() {
            for (String l : log.lines) {
                if (l.contains(SECRET)) {
                    return false;
                }
            }
            for (String m : notes.messages) {
                if (m.contains(SECRET)) {
                    return false;
                }
            }
            for (String t : trace.lines) {
                if (t.contains(SECRET) || !ListenTrace.wellFormed(t)) {
                    return false;
                }
            }
            return true;
        }
    }
}
