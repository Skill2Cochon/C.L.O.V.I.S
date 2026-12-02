package app.clovis.pocket;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Trace durable du copilote (1.48, L9), java pur. Un fichier à part, {@code files/trace/copilote.log}, écrit par
 * {@link TraceFile} (256 Kio, 7 jours) : dossier vu prêt, raison de silence, question posée, fenêtre « parle » ouverte ou
 * non (et pourquoi), résultat de la fenêtre, livraison et son code HTTP, sourdine. Lecture : {@code dumpsys activity
 * service app.clovis.pocket/.BridgeService copilote [N]}.
 * VIE PRIVÉE : aucune étape ne prend de chaîne libre. Il n'entre dans une ligne que des nombres (la partie numérique de
 * l'identifiant de dossier) et des noms de constantes d'enum. Format : {@code heure #proc-n +Nms ETAPE dossier clé=valeur}.
 */
final class CopilotTrace {
    static final String FILE = "trace/copilote.log";
    static final int DUMP_LINES = 200;
    static final int DUMP_MAX = 2000;
    static final CopilotTrace OFF = new CopilotTrace(null, null);

    enum Step { PRET, SILENCE, QUESTION, FENETRE, RESULTAT, LIVRAISON, SOURDINE }

    /** Raison de silence (mots fixes du contrat). */
    enum Silence {
        APPEL, NPD, VIBREUR, PARLE, CARTE, ECOUTE, ECONOMIE, OCCUPE, AUTRE;

        /** Raison de {@link CopilotQuiet} (ou « economie ») vers un code fermé. */
        static Silence of(String reason) {
            if (reason == null) {
                return AUTRE;
            }
            switch (reason) {
                case "appel":
                    return APPEL;
                case "ne-pas-deranger":
                    return NPD;
                case "sonnerie":
                    return VIBREUR;
                case "parole":
                    return PARLE;
                case "carte":
                    return CARTE;
                case "ecoute":
                case "ecoute-muette":
                    return ECOUTE;
                case "economie":
                    return ECONOMIE;
                case "occupe":
                case "execution":
                    return OCCUPE;
                default:
                    return AUTRE;
            }
        }
    }

    /** Pourquoi la fenêtre « parle » s'ouvre ou non. */
    enum Why { AUCUNE, EMPREINTE_ABSENTE, VEILLE_ARRETEE, MICRO_PRIS, APPEL, MODELE_ABSENT, MODE_MICRO }

    enum Res { ACCEPTED, NOTHING, REJECTED, INTERRUPTED }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx");
    private static final Pattern LINE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}[+-]\\d{2}:\\d{2}"
            + " #[0-9a-z]{1,13}-\\d{1,9} \\+\\d+ms [A-Z]+ dossier( [a-z]+=(-?\\d+|[a-z_]+))*$");
    private static final AtomicInteger WRITE_FAILURES = new AtomicInteger();
    private static final int MAX_DOSSIERS = 64;
    private static volatile CopilotTrace shared = OFF;

    private final ListenTrace.Clock clock;
    private final ListenTrace.Sink sink;
    private final String process;
    private final Map<Integer, Long> firstSeenMs = new HashMap<>();

    CopilotTrace(ListenTrace.Clock clock, ListenTrace.Sink sink) {
        this.clock = clock;
        this.sink = sink;
        this.process = clock == null ? "0" : Long.toString(Math.max(0L, clock.wallMs()) / 1000, 36);
    }

    /** Ouvre la trace partagée dans {@code <filesDir>/trace/copilote.log}. Idempotent. */
    static void init(File filesDir) {
        synchronized (CopilotTrace.class) {
            if (shared != OFF || filesDir == null) {
                return;
            }
            final TraceFile target = new TraceFile(new File(filesDir, FILE), System::currentTimeMillis);
            final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "clovis-trace-copilote");
                thread.setDaemon(true);
                return thread;
            });
            ListenTrace.Clock system = new ListenTrace.Clock() {
                @Override
                public long wallMs() {
                    return System.currentTimeMillis();
                }

                @Override
                public int offsetMinutes(long wallMs) {
                    return TimeZone.getDefault().getOffset(wallMs) / 60_000;
                }
            };
            shared = new CopilotTrace(system, line -> writer.execute(() -> {
                try {
                    target.append(line);
                } catch (IOException | RuntimeException e) {
                    WRITE_FAILURES.incrementAndGet();
                }
            }));
        }
    }

    static CopilotTrace shared() {
        return shared;
    }

    static int writeFailures() {
        return WRITE_FAILURES.get();
    }

    /** Partie numérique de l'identifiant de dossier (« b12 » donne 12) ; illisible : 0. Jamais le texte brut. */
    static int numberOf(String id) {
        if (id == null) {
            return 0;
        }
        long n = 0;
        int digits = 0;
        for (int i = 0; i < id.length() && digits < 9; i++) {
            char c = id.charAt(i);
            if (c >= '0' && c <= '9') {
                n = n * 10 + (c - '0');
                digits++;
            }
        }
        return (int) n;
    }

    // ------------------------------------------------------------------ étapes

    void pret(String id, int rev, long ageS) {
        line(Step.PRET, id, "id=" + numberOf(id) + " rev=" + Math.max(0, rev) + " age=" + Math.max(0L, ageS));
    }

    void silence(String id, Silence reason) {
        line(Step.SILENCE, id, "raison=" + lower(reason == null ? Silence.AUTRE : reason));
    }

    void question(String id) {
        line(Step.QUESTION, id, "id=" + numberOf(id));
    }

    void fenetre(String id, boolean open, Why why) {
        line(Step.FENETRE, id, "ouverte=" + (open ? "oui" : "non") + " raison=" + lower(why == null ? Why.AUCUNE : why));
    }

    void resultat(String id, Res res) {
        line(Step.RESULTAT, id, "res=" + lower(res == null ? Res.INTERRUPTED : res));
    }

    void livraison(String id, int http) {
        line(Step.LIVRAISON, id, "id=" + numberOf(id) + " http=" + Math.max(0, http));
    }

    void sourdine(String id, int n) {
        line(Step.SOURDINE, id, "n=" + Math.max(0, n));
    }

    private static String lower(Enum<?> e) {
        return e.name().toLowerCase(Locale.ROOT);
    }

    private synchronized void line(Step step, String id, String fields) {
        if (clock == null || sink == null) {
            return;
        }
        int number = numberOf(id);
        long wall = clock.wallMs();
        Long first = firstSeenMs.get(number);
        if (first == null) {
            if (firstSeenMs.size() >= MAX_DOSSIERS) {
                firstSeenMs.clear();
            }
            firstSeenMs.put(number, wall);
            first = wall;
        }
        String time = OffsetDateTime.ofInstant(Instant.ofEpochMilli(wall),
                ZoneOffset.ofTotalSeconds(clock.offsetMinutes(wall) * 60)).format(TIME);
        sink.line(time + " #" + process + "-" + number + " +" + Math.max(0L, wall - first) + "ms " + step.name()
                + " dossier " + fields);
    }

    // ------------------------------------------------------------------ lecture (dumpsys)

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
        out.println("copilote : " + lines.size() + " lignes, " + writeFailures() + " écritures en échec");
        for (int i = Math.max(0, lines.size() - want); i < lines.size(); i++) {
            out.println(lines.get(i));
        }
    }

    /** Vrai si la ligne tient le format et n'est faite que d'étapes connues, de clés et de codes fermés. */
    static boolean wellFormed(String line) {
        if (line == null || !LINE.matcher(line).matches()) {
            return false;
        }
        String[] parts = line.split(" ");
        try {
            Step.valueOf(parts[3]);
        } catch (IllegalArgumentException e) {
            return false;
        }
        for (int i = 5; i < parts.length; i++) {
            int eq = parts[i].indexOf('=');
            String key = parts[i].substring(0, eq);
            String value = parts[i].substring(eq + 1);
            if (!(key.equals("id") || key.equals("rev") || key.equals("age") || key.equals("http") || key.equals("n")
                    || key.equals("raison") || key.equals("ouverte") || key.equals("res"))) {
                return false;
            }
            if (!value.matches("-?\\d+") && !closed(key, value)) {
                return false;
            }
        }
        return true;
    }

    private static boolean closed(String key, String value) {
        String upper = value.toUpperCase(Locale.ROOT);
        try {
            switch (key) {
                case "ouverte":
                    return value.equals("oui") || value.equals("non");
                case "res":
                    Res.valueOf(upper);
                    return true;
                case "raison":
                    try {
                        Silence.valueOf(upper);
                    } catch (IllegalArgumentException e) {
                        Why.valueOf(upper);
                    }
                    return true;
                default:
                    return false;
            }
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
