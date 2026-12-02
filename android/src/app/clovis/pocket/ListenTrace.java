package app.clovis.pocket;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Trace durable de l'écoute muette (1.46, java pur, banc ListenTraceCheck). Un fichier À PART,
 * {@code files/trace/ecoute.log}, écrit par {@link TraceFile} (borné à 256 Kio) : jamais {@code demandes.log}, qu'une
 * journée d'écoute viderait. Une ligne : {@code heure #processus-séance +Nms ETAPE étiquette clé=valeur …}, le format
 * exigé par TraceFile (une ligne qui s'en écarte est jetée en silence).
 * VIE PRIVÉE : aucune étape ne prend de chaîne. Il n'entre dans une ligne que des nombres et des noms de constantes
 * d'enum ; un mot entendu, un résumé ou une citation ne peut donc pas s'y trouver. Les traductions depuis une chaîne
 * ({@code of}) rendent une constante, jamais la chaîne.
 */
final class ListenTrace {
    static final String FILE = "trace/ecoute.log";
    static final int DUMP_LINES = 200;
    static final int DUMP_MAX = 2000;
    /** Trace éteinte : rien n'est écrit (valeur par défaut de la boucle et de {@link #shared} avant {@link #init}). */
    static final ListenTrace OFF = new ListenTrace(null, null);

    /** Heure murale et décalage horaire (injectés : mêmes entrées, mêmes lignes). */
    interface Clock {
        long wallMs();

        int offsetMinutes(long wallMs);
    }

    /** Où va une ligne finie. */
    interface Sink {
        void line(String line);
    }

    enum Step { OUVERTURE, ROUTE, TRANCHE, TEXTE, ENVOI, MUET, ARRET, RESULTAT, AFFICHE, DECISION, LANCE, APPEL, REFUS }

    private enum Key {
        SORTIE, MICRO, ENTENDU, SOURCE, N, DUREE, PAROLE, NIVEAU, SORT, MS, CAR, HTTP, ATTENTE, PROPOSITIONS, RANG, TYPE,
        SECONDES, ACTE, MODE, AVIS, COCHE, SONNE, ACCES, VERROU, AUTO, FENETRE, DEPART
    }

    /**
     * 1.47 : pourquoi une écoute n'a pas démarré. Les causes de {@link ListenState} (tirets devenus soulignés), plus
     * ADMISSION (origine non admise ou case décochée) et SONDE (micro tenu par une mesure). Inconnue : AUTRE.
     */
    enum Refus {
        DESACTIVE, PAQUET, APPEL_NOTIFICATION, APPEL_EN_COURS, DEJA, VOIX_COUPEE, SANS_PROPOSITION, PARAKEET, SERVEUR,
        OCCUPE, MODE_AUDIO, ACCESSIBILITE, NOTIFICATION, SESSION, SANS_OBJET, ADMISSION, SONDE, SERVICE, AUTRE;

        static Refus of(String cause) {
            String wanted = cause == null ? "" : cause.trim().replace('-', '_').toUpperCase(Locale.ROOT);
            for (Refus r : values()) {
                if (r.name().equals(wanted)) {
                    return r;
                }
            }
            return AUTRE;
        }
    }

    enum Place { APPEL, PIECE }

    /** Micro DEMANDÉ à l'ouverture (même règle que {@code ListenAudio.open}) ; ECHEC : le micro ne s'est pas ouvert. */
    enum Mic {
        HAUT, DEFAUT, ECHEC;

        static Mic of(boolean call, CallRoute.Output output) {
            return call && ListenTuning.CALL_PREFER_TOP_MIC_ON_EARPIECE && output == CallRoute.Output.EARPIECE ? HAUT
                    : DEFAUT;
        }
    }

    enum Source {
        PIECE, APPEL_MIXTE, APPEL_VOUS;

        /** Étiquette de tranche ; toute autre chaîne compte comme la pièce (même règle que le numéro de tranche). */
        static Source of(String label) {
            return CallRoute.LABEL_MIXED.equals(label) ? APPEL_MIXTE : CallRoute.LABEL_SELF.equals(label) ? APPEL_VOUS
                    : PIECE;
        }
    }

    enum Cut {
        PAUSE, MAX, ROUTE, ARRET, AUTRE;

        /** Raison de {@link SliceCutter.Cut} ; « flush » (l'arrêt de l'écoute) s'écrit « arret ». */
        static Cut of(String reason) {
            if (SliceCutter.REASON_PAUSE.equals(reason)) {
                return PAUSE;
            }
            if (SliceCutter.REASON_MAX.equals(reason)) {
                return MAX;
            }
            if (SliceCutter.REASON_ROUTE.equals(reason)) {
                return ROUTE;
            }
            return SliceCutter.REASON_FLUSH.equals(reason) ? ARRET : AUTRE;
        }
    }

    /** Sort d'une tranche : partie au calcul, jetée faute de parole, ou perdue parce que la file de calcul est pleine. */
    enum Fate { GARDEE, JETEE, FILE_PLEINE }

    enum Text { OK, VIDE, ECHEC, PHRASE_ARRET }

    private enum Muted { OUI, NON }

    enum Stop {
        UTILISATEUR, SILENCE, DUREE_MAX, BATTERIE, CHALEUR, MODE_AUDIO, MICRO_PRIS, AVIS_MASQUE, SERVEUR, PERDUE, ABANDON,
        AUTRE;

        static Stop of(ListenState.CloseReason reason) {
            if (reason == null) {
                return AUTRE;
            }
            switch (reason) {
                case USER:
                    return UTILISATEUR;
                case SILENCE:
                    return SILENCE;
                case MAX_DURATION:
                    return DUREE_MAX;
                case BATTERY:
                    return BATTERIE;
                case HEAT:
                    return CHALEUR;
                case AUDIO_MODE:
                    return MODE_AUDIO;
                case MIC_TAKEN:
                    return MICRO_PRIS;
                case NOTIFICATION_HIDDEN:
                    return AVIS_MASQUE;
                default:
                    return AUTRE;
            }
        }
    }

    /** Code du message du résultat, quand il n'y a rien à proposer. */
    enum Message {
        AUCUN, TROP_COURT, RIEN, ECHEC, SANS_CLE, AUTRE;

        /** Phrase du serveur vers un code fixe, par ses mots-clés ; la phrase elle-même n'est jamais écrite. */
        static Message of(String serverMessage) {
            String m = serverMessage == null ? "" : serverMessage.trim().toLowerCase(Locale.ROOT);
            if (m.isEmpty()) {
                return AUCUN;
            }
            if (m.contains("trop court")) {
                return TROP_COURT;
            }
            if (m.contains("aucune clé")) {
                return SANS_CLE;
            }
            if (m.contains("échec") || m.contains("échoué")) {
                return ECHEC;
            }
            return m.contains("rien à proposer") ? RIEN : AUTRE;
        }
    }

    /** Où le résultat est montré : le canal du bandeau, le canal muet, ou nulle part. */
    enum Channel { RESULTAT, MUET, AUCUN }

    enum Choice { ACCEPTE, REFUSE }

    /** Ce que rend une décision : une action à lancer, un avis sans action (délai passé), rien, ou un échec. */
    enum Action { MINUTEUR, ALARME, COURRIEL, AGENDA, AVIS, AUCUNE, ECHEC }

    /** TROP_TARD : minuteur lancé après la fin de son délai (accord ancien, bouton de la page), rien n'est parti. */
    enum Launch { PARTI, REFUSE, SANS_APPLI, TROP_TARD }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx");
    private static final Pattern LINE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}[+-]\\d{2}:\\d{2}"
            + " #[0-9a-z]{1,13}-\\d{1,9} \\+\\d+ms [A-Z]+ [a-z_]+( [a-z]+=(-?\\d+|[a-z_]+))*$");
    private static final Set<String> STEPS = names(Step.values());
    private static final Set<String> KEYS = names(Key.values());
    private static final Set<String> CODES = names(Place.values(), Mic.values(), Source.values(), Cut.values(),
            Fate.values(), Text.values(), Muted.values(), Stop.values(), Message.values(), Channel.values(),
            Choice.values(), Action.values(), Launch.values(), CallRoute.Output.values(), CallRoute.Hearing.values(),
            Refus.values(), CallPrompt.St.values(), CallPrompt.Act.values(), CallPrompt.Start.values());
    private static final AtomicInteger WRITE_FAILURES = new AtomicInteger();
    private static volatile ListenTrace shared = OFF;

    private final Clock clock;
    private final Sink sink;
    private final String process;
    private int session;
    private long openedMs;
    private boolean resultDone;

    ListenTrace(Clock clock, Sink sink) {
        this.clock = clock;
        this.sink = sink;
        this.process = clock == null ? "0" : Long.toString(Math.max(0L, clock.wallMs()) / 1000, 36);
    }

    // ------------------------------------------------------------------ trace partagée (le téléphone)

    /**
     * Ouvre la trace partagée dans {@code <filesDir>/trace/ecoute.log}. Idempotent, sans dépendance Android : tout
     * composant qui a un contexte peut l'appeler avec {@code context.getFilesDir()}. Les lignes sont écrites par un fil à
     * part ({@code clovis-trace-ecoute}), jamais par le fil du micro ni par celui de la boucle.
     */
    static void init(File filesDir) {
        synchronized (ListenTrace.class) {
            if (shared != OFF || filesDir == null) {
                return;
            }
            final TraceFile target = new TraceFile(new File(filesDir, FILE), System::currentTimeMillis);
            final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "clovis-trace-ecoute");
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
            shared = new ListenTrace(system, line -> writer.execute(() -> {
                try {
                    target.append(line);
                } catch (IOException | RuntimeException e) {
                    WRITE_FAILURES.incrementAndGet();     // comptée, montrée par dump ; l'écoute ne s'arrête pas pour elle
                }
            }));
        }
    }

    /** La trace partagée ; {@link #OFF} tant que {@link #init} n'a pas été appelée. */
    static ListenTrace shared() {
        return shared;
    }

    /** Écritures en échec depuis le démarrage du processus. */
    static int writeFailures() {
        return WRITE_FAILURES.get();
    }

    /**
     * Lecture pour {@code dumpsys} : une ligne de comptage, puis les N dernières lignes ({@code args[1]}, 200 par défaut,
     * 2 000 au plus). Seules les lignes au vocabulaire fermé sont montrées.
     */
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
        out.println("ecoute : " + lines.size() + " lignes, " + writeFailures() + " écritures en échec");
        for (int i = Math.max(0, lines.size() - want); i < lines.size(); i++) {
            out.println(lines.get(i));
        }
    }

    /** Vrai si la ligne tient le format et n'est faite que d'étapes, de clés et de codes connus, et de nombres. */
    static boolean wellFormed(String line) {
        if (line == null || !LINE.matcher(line).matches()) {
            return false;
        }
        String[] parts = line.split(" ");
        if (!STEPS.contains(parts[3]) || !CODES.contains(parts[4])) {
            return false;
        }
        for (int i = 5; i < parts.length; i++) {
            int eq = parts[i].indexOf('=');
            String value = parts[i].substring(eq + 1);
            if (!KEYS.contains(parts[i].substring(0, eq)) || !(value.matches("-?\\d+") || CODES.contains(value))) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ étapes

    /** Nouvelle séance : identifiant suivant, délais comptés depuis maintenant. N'écrit aucune ligne. */
    synchronized void seance() {
        session++;
        openedMs = clock == null ? 0L : clock.wallMs();
        resultDone = false;
    }

    /** Le micro vient d'être demandé : appel ou pièce, sortie audio lue à ce moment (elle choisit le micro), micro. */
    void ouverture(boolean call, CallRoute.Output output, Mic mic) {
        new Line(Step.OUVERTURE, call ? Place.APPEL : Place.PIECE).code(Key.SORTIE, output).code(Key.MICRO, mic).write();
    }

    /** La sortie audio a changé pendant un appel. */
    void route(CallRoute.Output output, CallRoute.Hearing hearing) {
        new Line(Step.ROUTE, output).code(Key.ENTENDU, hearing).write();
    }

    /** Une tranche coupée. {@code seq} : son numéro dans sa source, -1 si elle est jetée. */
    void tranche(Cut cut, Source source, int durationMs, int speechMs, long maxRms, Fate fate, int seq) {
        new Line(Step.TRANCHE, cut).code(Key.SOURCE, source).num(Key.N, seq).num(Key.DUREE, durationMs)
                .num(Key.PAROLE, speechMs).num(Key.NIVEAU, maxRms).code(Key.SORT, fate).write();
    }

    /** Une transcription finie : son temps de calcul et le NOMBRE de caractères (0 compris), jamais le texte. */
    void texte(Text text, Source source, int seq, long computeMs, int chars) {
        new Line(Step.TEXTE, text).code(Key.SOURCE, source).num(Key.N, seq).num(Key.MS, computeMs).num(Key.CAR, chars)
                .write();
    }

    /** Un essai d'envoi au serveur. {@code http} : 0 = réseau coupé, -1 = jamais parti (file d'envoi pleine). */
    void envoi(Source source, int seq, int http) {
        new Line(Step.ENVOI, source).num(Key.N, seq).num(Key.HTTP, http).write();
    }

    /** Pendant un appel, Android rend le micro muet (ou le rend). */
    void muet(boolean muted) {
        new Line(Step.MUET, muted ? Muted.OUI : Muted.NON).write();
    }

    /**
     * Fin de l'écoute. {@code waitMs} : temps entre la décision d'arrêt et le stop (calcul et envoi de la queue) ;
     * {@code http} : code du stop, -1 si aucun stop n'est parti.
     */
    void arret(Stop cause, long waitMs, int http) {
        new Line(Step.ARRET, cause).num(Key.ATTENTE, waitMs).num(Key.HTTP, http).write();
    }

    /** Le résultat de l'analyse est arrivé. Une seule ligne par séance : un second appel est ignoré. */
    void resultat(int proposals, Message message) {
        synchronized (this) {
            if (resultDone) {
                return;
            }
            resultDone = true;
        }
        new Line(Step.RESULTAT, message).num(Key.PROPOSITIONS, proposals).write();
    }

    /** Le résultat est montré à l'utilisateur, sur ce canal. */
    void affiche(Channel channel) {
        new Line(Step.AFFICHE, channel).write();
    }

    /** Une proposition décidée : son rang, le choix, ce que le serveur rend, et les secondes d'un minuteur (0 sinon). */
    void decision(int rank, Choice choice, Action type, int seconds) {
        new Line(Step.DECISION, choice).num(Key.RANG, rank).code(Key.TYPE, type).num(Key.SECONDES, seconds).write();
    }

    /** L'action acceptée a été remise à Android : partie, refusée, ou sans application pour la prendre. */
    void lance(Action type, Launch result) {
        new Line(Step.LANCE, result).code(Key.TYPE, type).write();
    }

    /**
     * 1.47 : la machine d'appel change d'état, ou le mode audio change (sonnerie, décroché, fin). Écrite hors séance
     * aussi : c'est elle qui dit pourquoi un appel n'a lancé aucune écoute. Des codes et des nombres : jamais le nom
     * d'une appli ni un numéro. {@code coche} : l'avis d'appel vient d'une appli cochée ; {@code fenetre} : refusée.
     */
    void appel(CallPrompt.St state, CallPrompt.Act act, int mode, int notices, boolean listed, boolean ringFresh,
               boolean a11y, boolean locked, boolean auto, boolean windowRefused, CallPrompt.Start start) {
        new Line(Step.APPEL, state).code(Key.ACTE, act).num(Key.MODE, mode).num(Key.AVIS, notices)
                .num(Key.COCHE, bit(listed)).num(Key.SONNE, bit(ringFresh)).num(Key.ACCES, bit(a11y))
                .num(Key.VERROU, bit(locked)).num(Key.AUTO, bit(auto)).num(Key.FENETRE, bit(windowRefused))
                .code(Key.DEPART, start).write();
    }

    /** 1.47 : un démarrage d'écoute refusé, et le mode audio à ce moment. */
    void refus(Refus cause, int mode) {
        new Line(Step.REFUS, cause).num(Key.MODE, mode).write();
    }

    private static int bit(boolean value) {
        return value ? 1 : 0;
    }

    // ------------------------------------------------------------------ écriture

    /** Une ligne en construction : rien d'autre que des noms de constantes et des nombres ne peut y entrer. */
    private final class Line {
        private final Step step;
        private final StringBuilder tail = new StringBuilder();

        Line(Step step, Enum<?> label) {
            this.step = step;
            tail.append(codeOf(label));
        }

        Line num(Key key, long value) {
            tail.append(' ').append(codeOf(key)).append('=').append(value);
            return this;
        }

        Line code(Key key, Enum<?> value) {
            tail.append(' ').append(codeOf(key)).append('=').append(codeOf(value));
            return this;
        }

        void write() {
            emit(step, tail.toString());
        }
    }

    private synchronized void emit(Step step, String tail) {
        if (sink == null || clock == null) {
            return;
        }
        try {
            long wall = clock.wallMs();
            String time = OffsetDateTime.ofInstant(Instant.ofEpochMilli(wall),
                    ZoneOffset.ofTotalSeconds(clock.offsetMinutes(wall) * 60)).format(TIME);
            long since = session == 0 ? 0L : Math.max(0L, wall - openedMs);
            sink.line(time + " #" + process + "-" + session + " +" + since + "ms " + step.name() + ' ' + tail);
        } catch (RuntimeException e) {
            WRITE_FAILURES.incrementAndGet();     // une trace en panne ne doit jamais arrêter l'écoute
        }
    }

    private static String codeOf(Enum<?> value) {
        return value == null ? "autre" : value.name().toLowerCase(Locale.ROOT);
    }

    private static Set<String> names(Enum<?>[]... groups) {
        Set<String> out = new HashSet<>();
        for (Enum<?>[] group : groups) {
            for (Enum<?> value : group) {
                out.add(group instanceof Step[] ? value.name() : codeOf(value));
            }
        }
        return Collections.unmodifiableSet(out);
    }
}
