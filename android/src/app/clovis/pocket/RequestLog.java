package app.clovis.pocket;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import app.clovis.pocket.RequestTrace.Code;
import app.clovis.pocket.RequestTrace.Key;
import app.clovis.pocket.RequestTrace.Label;
import app.clovis.pocket.RequestTrace.Num;
import app.clovis.pocket.RequestTrace.Source;
import app.clovis.pocket.RequestTrace.Step;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Façade statique de la trace durable des demandes vocales (1.39). Mince : toute la logique est dans
 * {@link AttemptBook}, {@link TraceFile}, {@link TraceView} (java pur, bancs sur PC). Fichier
 * {@code files/trace/demandes.log} dans le stockage privé de l'app ; une écriture par ligne sur le fil
 * {@code clovis-trace} (jamais sur le fil du micro) ; erreurs d'entrée-sortie avalées. Structure seule : heures,
 * sources, codes, nombres, jamais un texte. Lisible par {@code dumpsys} (voir {@link BridgeService#dump}).
 */
final class RequestLog {
    private static final String TAG = "ClovisTrace";
    private static final Object LOCK = new Object();
    private static volatile AttemptBook book;
    private static volatile TraceFile file;

    private RequestLog() {
    }

    /** Idempotent ; appelé par chaque entrée qui a un contexte (aucun {@code onCreate} dans les services). */
    static void init(Context context) {
        synchronized (LOCK) {
            if (book != null) {
                return;
            }
            final TraceFile target = new TraceFile(new File(context.getApplicationContext().getFilesDir(), "trace/demandes.log"),
                    System::currentTimeMillis);
            ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "clovis-trace");
                thread.setDaemon(true);
                return thread;
            });
            AttemptBook created = new AttemptBook(new AttemptBook.Clock() {
                @Override
                public long wallMs() {
                    return System.currentTimeMillis();
                }

                @Override
                public long monoMs() {
                    return SystemClock.elapsedRealtime();
                }

                @Override
                public int offsetMinutes(long wallMs) {
                    return TimeZone.getDefault().getOffset(wallMs) / 60_000;
                }
            }, writer, line -> {
                try {
                    target.append(line);
                } catch (IOException | RuntimeException e) {
                    Log.w(TAG, "trace : écriture impossible (" + e.getClass().getSimpleName() + ")");
                }
            });
            file = target;
            book = created;
            created.init();
        }
    }

    /** Nouvelle tentative ; rend son identifiant ("" si la trace est indisponible). */
    static String begin(Context context, Source source) {
        try {
            init(context);
            return book.begin(source);
        } catch (RuntimeException e) {
            Log.w(TAG, "trace : début impossible (" + e.getClass().getSimpleName() + ")");
            return "";
        }
    }

    /** Demande rejetée avant toute capture (une ligne). */
    static void rejected(Context context, Source source, Code code) {
        try {
            init(context);
            book.rejected(source, code);
        } catch (RuntimeException e) {
            Log.w(TAG, "trace : rejet impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Comme {@link #rejected(Context, Source, Code)} sans contexte : sans effet si la trace n'est pas encore ouverte. */
    static void rejectedIfOpen(Source source, Code code) {
        try {
            AttemptBook current = book;
            if (current != null) {
                current.rejected(source, code);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "trace : rejet impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    static void step(String id, Step step, Code code, Num... nums) {
        step(id, step, Label.of(code), nums);
    }

    static void step(String id, Step step, Label label, Num... nums) {
        try {
            AttemptBook current = book;
            if (current != null && id != null && !id.isEmpty()) {
                current.step(id, step, label, nums);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "trace : étape impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Étape ERREUR : la classe de l'exception seulement (jamais son message). */
    static void error(String id, Throwable t) {
        step(id, Step.ERREUR, RequestTrace.classCode(t));
    }

    static void end(String id, Code code) {
        try {
            AttemptBook current = book;
            if (current != null && id != null && !id.isEmpty()) {
                current.end(id, code);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "trace : fin impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Jugement de la garde de langue : raison et nombres (jamais le texte). */
    static void guard(String id, LangGuard.Verdict v) {
        if (v == null) {
            return;
        }
        step(id, Step.GARDE, Label.of(v.reason.code), Num.of(Key.FR, v.prFr), Num.of(Key.EN, v.prEn),
                Num.of(Key.AMB, v.prAmb), Num.of(Key.VFR, v.voskFr), Num.of(Key.VFRS, v.voskFrStrict),
                Num.of(Key.VEN, v.voskEn), Num.of(Key.V2, v.swapV2 ? 1 : 0));
    }

    // ---- lecture (dumpsys)

    /**
     * Sans argument : une ligne de comptage. {@code demandes} : un résumé par tentative ; {@code demandes brut} : en plus les
     * 50 dernières lignes. Lecture bornée à 256 Kio, sans verrou partagé avec l'écrivain. 1.43 : {@code eveil [N]} (ce
     * premier argument exact seulement) sort la mesure de l'éveil ({@link WakeStatsBook#dump}) ; sans argument, avec
     * {@code all} ou toute autre chose : la ligne de comptage, jamais le fichier de mesure. 1.46 : {@code ecoute [N]} sort la
     * trace de l'écoute ({@link ListenTrace#dump}). 1.49 : {@code apprentissage [N]} sort les refus de l'apprentissage de la
     * voix ({@link LearnTrace#dump}).
     */
    static void dump(Context context, PrintWriter out, String[] args) {
        if (args != null && args.length > 0 && "eveil".equals(args[0])) {
            WakeStatsBook.dump(context, out, args);
            return;
        }
        if (args != null && args.length > 0 && "copilote".equals(args[0])) {   // 1.48 : trace du copilote
            CopilotTrace.dump(context.getFilesDir(), out, args);
            return;
        }
        if (args != null && args.length > 0 && "apprentissage".equals(args[0])) {   // 1.49 : refus d'étapes de l'apprentissage de la voix
            LearnTrace.dump(context.getFilesDir(), out, args);
            return;
        }
        if (args != null && args.length > 0 && "ecoute".equals(args[0])) {   // 1.46 : trace de l'écoute (nombres et codes seulement)
            ListenTrace.dump(context.getFilesDir(), out, args);
            return;
        }
        try {
            init(context);
            List<String> lines = file.read();
            if (args == null || args.length == 0 || !"demandes".equals(args[0])) {
                out.println("trace : " + lines.size() + " lignes");
                return;
            }
            boolean raw = args.length > 1 && "brut".equals(args[1]);
            out.println(TraceView.summary(lines, raw));
        } catch (RuntimeException e) {
            out.println("trace : illisible (" + e.getClass().getSimpleName() + ")");
        }
    }
}
