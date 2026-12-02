package app.jarvis.pocket;

import app.jarvis.pocket.RequestTrace.Code;
import app.jarvis.pocket.RequestTrace.Label;
import app.jarvis.pocket.RequestTrace.Num;
import app.jarvis.pocket.RequestTrace.Source;
import app.jarvis.pocket.RequestTrace.Step;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Livre des tentatives de demande vocale (1.39, java pur, banc AttemptBookCheck). L'état est sous verrou ; l'écrivain
 * n'est appelé que par l'exécuteur injecté (le fil « jarvis-trace » sur le téléphone), dans l'ordre des appels.
 * Chaque tentative : un identifiant « processus-numéro », des étapes, au plus un FIN (le premier gagne).
 */
final class AttemptBook {
    /** Horloge injectée : heure murale, temps monotone, décalage horaire. */
    interface Clock {
        long wallMs();

        long monoMs();

        int offsetMinutes(long wallMs);
    }

    /** Écriture d'une ligne (jamais appelée hors de l'exécuteur). */
    interface Writer {
        void write(String line);
    }

    /**
     * Silence minimal (depuis sa dernière étape) d'une tentative encore avant l'envoi pour que {@link #begin} la ferme en
     * « sans_suite » : une demande récente peut être en plein calcul de dictée sur un autre fil.
     */
    static final long STALE_MS = 30_000;
    /** Au-delà, la plus vieille tentative est retirée même ouverte : son FIN est alors perdu (cas très rare). */
    private static final int KEEP = 64;

    private static final class Attempt {
        final long startMono;
        long lastMono;
        boolean sent;
        boolean ended;

        Attempt(long startMono) {
            this.startMono = startMono;
            this.lastMono = startMono;
        }
    }

    private final Clock clock;
    private final Executor executor;
    private final Writer writer;
    private final String process;
    private final Object lock = new Object();
    private final Map<String, Attempt> attempts = new LinkedHashMap<String, Attempt>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Attempt> eldest) {
            return size() > KEEP;
        }
    };
    private int counter;

    AttemptBook(Clock clock, Executor executor, Writer writer) {
        this.clock = clock;
        this.executor = executor;
        this.writer = writer;
        this.process = Long.toString(clock.wallMs() / 1000, 36);
    }

    /** Ligne de démarrage du processus (identifiant « processus-0 »). */
    void init() {
        synchronized (lock) {
            emit(process + "-0", 0, Step.DEBUT, Label.of(Code.PROCESSUS));
        }
    }

    /** Nouvelle tentative ; ferme en « sans_suite » celles restées anciennes avant l'envoi. Rend l'identifiant. */
    String begin(Source source) {
        synchronized (lock) {
            long now = clock.monoMs();
            for (Map.Entry<String, Attempt> entry : new HashMap<>(attempts).entrySet()) {
                Attempt old = entry.getValue();
                if (!old.ended && !old.sent && now - old.lastMono >= STALE_MS) {
                    close(entry.getKey(), old, Code.SANS_SUITE);
                }
            }
            String id = process + "-" + (++counter);
            attempts.put(id, new Attempt(now));
            emit(id, 0, Step.DEBUT, Label.of(source));
            return id;
        }
    }

    /** Tentative close d'une seule ligne ; ne touche à aucune autre. */
    void rejected(Source source, Code code) {
        synchronized (lock) {
            Code safe = RequestTrace.TERMINAL.contains(code) ? code : Code.AUTRE;
            String id = process + "-" + (++counter);
            emit(id, 0, Step.FIN, Label.of(source, safe));
        }
    }

    /** Étape d'une tentative ouverte ; ignorée si l'identifiant est inconnu ou déjà fermé. */
    void step(String id, Step step, Label label, Num... nums) {
        synchronized (lock) {
            Attempt attempt = attempts.get(id);
            if (attempt == null || attempt.ended) {
                return;
            }
            // ENVOI, ROUTE page et ROUTE sans_interface : dès là, la page ou HeadlessRun est propriétaire du FIN.
            if (step == Step.ENVOI || step == Step.ROUTE && (Label.of(Code.PAGE).text().equals(label.text())
                    || Label.of(Code.SANS_INTERFACE).text().equals(label.text()))) {
                attempt.sent = true;
            }
            long now = clock.monoMs();
            attempt.lastMono = now;
            emit(id, now - attempt.startMono, step, label, nums);
        }
    }

    /** Ferme la tentative ; le premier FIN gagne. Un code hors {@link RequestTrace#TERMINAL} devient « autre ». */
    void end(String id, Code code) {
        synchronized (lock) {
            Attempt attempt = attempts.get(id);
            if (attempt != null && !attempt.ended) {
                close(id, attempt, code);
            }
        }
    }

    /** Ligne agrégée de mot d'éveil (observation seule). */
    void eveil(Num... nums) {
        synchronized (lock) {
            emit(process + "-0", 0, Step.EVEIL, Label.of(Code.OK), nums);
        }
    }

    private void close(String id, Attempt attempt, Code code) {
        attempt.ended = true;
        Code safe = RequestTrace.TERMINAL.contains(code) ? code : Code.AUTRE;
        emit(id, clock.monoMs() - attempt.startMono, Step.FIN, Label.of(safe));
    }

    private void emit(String id, long sinceMs, Step step, Label label, Num... nums) {
        long wall = clock.wallMs();
        final String line = RequestTrace.line(wall, clock.offsetMinutes(wall), id, sinceMs, step, label, nums);
        try {
            executor.execute(() -> writer.write(line));
        } catch (RejectedExecutionException e) {
            // exécuteur arrêté : la trace est perdue, jamais la demande
        }
    }
}
