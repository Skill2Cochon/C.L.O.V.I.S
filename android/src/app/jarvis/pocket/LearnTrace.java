package app.jarvis.pocket;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Trace durable des refus de l'apprentissage de la voix (1.49, java pur, banc LearnTraceCheck). Un fichier à part,
 * {@code files/trace/apprentissage.log}, écrit par {@link TraceFile} (256 Kio, 7 jours), lu par
 * {@code dumpsys activity service app.jarvis.pocket/.BridgeService apprentissage [N]} ({@link RequestLog#dump}). Une ligne :
 * {@code heure #processus-séance +Nms REFUS étape raison=… parles=N utiles=N ref=N max=N}.
 * VIE PRIVÉE : aucune chaîne ne peut y entrer, seulement des noms de constantes d'enum et des nombres ; jamais d'audio.
 */
final class LearnTrace {
    static final String FILE = "trace/apprentissage.log";
    static final int DUMP_LINES = 200;
    static final int DUMP_MAX = 2000;
    static final LearnTrace OFF = new LearnTrace(null, null);

    interface Clock {
        long wallMs();

        int offsetMinutes(long wallMs);
    }

    interface Sink {
        void line(String line);
    }

    /** Étape refusée : la lecture de 20 s, le mot (ou la formule), le nom dit seul. */
    enum Step { LECTURE, MOT, SEUL }

    /** Raison en un mot. */
    enum Reason { FAIBLE, PAS_ASSEZ, LONG, COUPE, TOT, COURT, AUTRE }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx");
    private static final Pattern LINE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}[+-]\\d{2}:\\d{2}"
            + " #[0-9a-z]{1,13}-\\d{1,9} \\+\\d+ms REFUS (lecture|mot|seul) raison=(faible|pas_assez|long|coupe|tot|court|autre)"
            + " parles=\\d+ utiles=\\d+ ref=\\d+ max=\\d+$");
    private static final AtomicInteger WRITE_FAILURES = new AtomicInteger();
    private static volatile LearnTrace shared = OFF;

    private final Clock clock;
    private final Sink sink;
    private final String process;
    private int session;
    private long openedMs;

    LearnTrace(Clock clock, Sink sink) {
        this.clock = clock;
        this.sink = sink;
        this.process = clock == null ? "0" : Long.toString(Math.max(0L, clock.wallMs()) / 1000, 36);
    }

    /** Ouvre la trace partagée dans {@code <filesDir>/trace/apprentissage.log}. Idempotent ; écriture sur un fil à part. */
    static void init(File filesDir) {
        synchronized (LearnTrace.class) {
            if (shared != OFF || filesDir == null) {
                return;
            }
            final TraceFile target = new TraceFile(new File(filesDir, FILE), System::currentTimeMillis);
            final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "jarvis-trace-apprentissage");
                thread.setDaemon(true);
                return thread;
            });
            Clock system = new Clock() {
                @Override
                public long wallMs() {
                    return System.currentTimeMillis();
                }

                @Override
                public int offsetMinutes(long wallMs) {
                    return TimeZone.getDefault().getOffset(wallMs) / 60_000;
                }
            };
            shared = new LearnTrace(system, line -> writer.execute(() -> {
                try {
                    target.append(line);
                } catch (IOException | RuntimeException e) {
                    WRITE_FAILURES.incrementAndGet();
                }
            }));
        }
    }

    static LearnTrace shared() {
        return shared;
    }

    static int writeFailures() {
        return WRITE_FAILURES.get();
    }

    /** Lecture pour {@code dumpsys} : une ligne de comptage, puis les N dernières lignes (200 par défaut, 2 000 au plus). */
    static void dump(File filesDir, PrintWriter out, String[] args) {
        List<String> lines = new ArrayList<>();
        if (filesDir != null) {
            for (String line : new TraceFile(new File(filesDir, FILE), System::currentTimeMillis).read()) {
                if (wellFormed(line)) {
                    lines.add(line);
                }
            }
        }
        int want = DUMP_LINES;
        if (args != null && args.length > 1) {
            try {
                want = Math.max(1, Math.min(DUMP_MAX, Integer.parseInt(args[1])));
            } catch (NumberFormatException e) {
                want = DUMP_LINES;
            }
        }
        out.println("apprentissage : " + lines.size() + " lignes, " + writeFailures() + " écritures en échec");
        for (int i = Math.max(0, lines.size() - want); i < lines.size(); i++) {
            out.println(lines.get(i));
        }
    }

    static boolean wellFormed(String line) {
        return line != null && LINE.matcher(line).matches();
    }

    /** Nouvelle séance : numéro suivant, délais comptés depuis maintenant. N'écrit rien. */
    synchronized void seance() {
        session++;
        openedMs = clock == null ? 0L : clock.wallMs();
    }

    /**
     * Un refus d'étape. Écrit la ligne durable (si la trace est ouverte) et rend sa partie de fin, que l'appelant met aussi
     * dans le journal {@code JarvisWake} : « étape raison=… parles=N utiles=N ref=N max=N » (toujours rendue, même éteinte).
     */
    String refus(Step step, Reason reason, int spoken, int useful, float reference, float max) {
        String tail = codeOf(step) + " raison=" + codeOf(reason) + " parles=" + Math.max(0, spoken) + " utiles="
                + Math.max(0, useful) + " ref=" + Math.round(Math.max(0f, reference)) + " max=" + Math.round(Math.max(0f, max));
        emit(tail);
        return tail;
    }

    private synchronized void emit(String tail) {
        if (sink == null || clock == null) {
            return;
        }
        try {
            long wall = clock.wallMs();
            String time = OffsetDateTime.ofInstant(Instant.ofEpochMilli(wall),
                    ZoneOffset.ofTotalSeconds(clock.offsetMinutes(wall) * 60)).format(TIME);
            long since = session == 0 ? 0L : Math.max(0L, wall - openedMs);
            sink.line(time + " #" + process + "-" + session + " +" + since + "ms REFUS " + tail);
        } catch (RuntimeException e) {
            WRITE_FAILURES.incrementAndGet();
        }
    }

    private static String codeOf(Enum<?> value) {
        return value == null ? "autre" : value.name().toLowerCase(Locale.ROOT);
    }
}
