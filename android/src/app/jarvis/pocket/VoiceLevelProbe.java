package app.jarvis.pocket;

import android.content.Context;
import android.media.AudioManager;
import android.media.audiofx.Visualizer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.util.Log;

/**
 * Niveau de la voix de Jarvis pour la Couronne (source « voice »). La synthèse reçoit une session audio à nous ; un
 * Visualizer en mode mesure (crête / RMS, aucun échantillon lu) y est attaché et interrogé toutes les 65 ms. Si le moteur
 * ignore la session (mesure toujours au plancher), repli sur les frontières de mots (onRangeStart) ; sans elles, rien
 * (la page simule). Une ligne de journal dit le mode retenu, jamais de valeur. Fil principal, sauf les entrées marquées.
 */
final class VoiceLevelProbe {
    private static final String TAG = "JarvisWake";
    private static final long POLL_MS = 65;

    private enum Mode {
        MEASURE("mesure"), WORDS("mots"), NONE("aucun");

        final String label;

        Mode(String label) {
            this.label = label;
        }
    }

    /** Dernier mode journalisé (toutes voix confondues) : une ligne par changement, pas par phrase. */
    private static volatile Mode logged;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioLevels.Channel channel = new AudioLevels.Channel(AudioLevels.SOURCE_VOICE);
    private final int sessionId;
    /**
     * 1.45 : une session audio par flux (case {@link VoiceRoute.Pure#sessionSlot}). Une session ne porte jamais deux flux,
     * sinon le mélangeur d'Android peut refuser la piste et la phrase est perdue. Case 0 : {@link #sessionId}, la session
     * de la 1.43 (multimédia) ; les autres sont créées au premier morceau de leur flux (0 : pas encore demandée).
     */
    private final int[] streamSessions = new int[VoiceRoute.Pure.SESSION_SLOTS];
    private final AudioManager audio;
    /** Session du dernier morceau demandé au moteur : celle que le Visualizer mesure. */
    private volatile int activeSession;
    private final Visualizer.MeasurementPeakRms measurement = new Visualizer.MeasurementPeakRms();
    private final Runnable poll = this::poll;

    private Mode mode;
    private Visualizer visualizer;
    private boolean running;
    /** Voix détruite : un begin encore en file n'ouvre plus rien. */
    private boolean released;
    /** Phrases commencées depuis le dernier repli de la mesure (mots ou rien). */
    private int phrasesSinceFallback;
    private long startedMs;
    private int maxMbSeen = Integer.MIN_VALUE;
    private volatile long lastWordMs = -1;
    private volatile boolean anyWord;

    VoiceLevelProbe(Context context) {
        int id = AudioManager.ERROR;
        AudioManager manager = null;
        try {
            manager = context.getApplicationContext().getSystemService(AudioManager.class);
            id = manager == null ? AudioManager.ERROR : manager.generateAudioSessionId();
        } catch (RuntimeException e) {
            id = AudioManager.ERROR;
        }
        audio = manager;
        sessionId = id;
        streamSessions[0] = id;
        activeSession = id;
        mode = id > 0 ? Mode.MEASURE : Mode.WORDS;
    }

    /** Session de cette case, créée au premier usage (fil principal) ; 0 ou négatif : aucune, le moteur prend la sienne. */
    private int sessionOf(int slot) {
        if (streamSessions[slot] == 0 && audio != null) {
            int id;
            try {
                id = audio.generateAudioSessionId();
            } catch (RuntimeException e) {
                id = AudioManager.ERROR;
            }
            streamSessions[slot] = id; // un échec (négatif) est gardé : pas de nouvel essai à chaque morceau
        }
        return streamSessions[slot];
    }

    /** Paramètres à passer à TextToSpeech.speak (session audio à nous, si elle existe). Tout fil. */
    Bundle params() {
        Bundle bundle = new Bundle();
        if (sessionId > 0) {
            bundle.putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, sessionId);
        }
        return bundle;
    }

    /**
     * 1.45 : paramètres d'un morceau sur le flux décidé par {@link VoiceRoute}. Bundle neuf à chaque appel : rien ne
     * reste d'un morceau à l'autre. La clé de flux n'y entre que pour la sonnerie (2), les alarmes (4) et les
     * notifications (5) ; multimédia : aucune clé, le Bundle est exactement celui de {@link #params()} (la 1.43). Un
     * morceau hors multimédia part sur la session de son flux, jamais sur celle du multimédia. Fil principal.
     */
    Bundle params(VoiceStream.Decision stream) {
        Integer type = VoiceRoute.Pure.streamKey(stream);
        if (type == null) {
            activeSession = sessionId;
            return params();
        }
        Bundle bundle = new Bundle();
        int session = sessionOf(VoiceRoute.Pure.sessionSlot(type));
        if (session > 0) {
            bundle.putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, session);
        }
        bundle.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, type);
        activeSession = session;
        return bundle;
    }

    /** Début d'un segment de parole (rappel du moteur, tout fil). */
    void onSpeechStart() {
        main.post(this::begin);
    }

    /** Frontière de mot (onRangeStart, tout fil). */
    void onWord() {
        lastWordMs = SystemClock.elapsedRealtime();
        anyWord = true;
    }

    /** Fin, erreur ou arrêt de la parole (tout fil) : Visualizer libéré, dernier 0 envoyé. */
    void onSpeechEnd() {
        main.post(this::end);
    }

    /** Le moteur de voix a changé (fil principal) : la mesure a de nouveau sa chance. */
    void engineChanged() {
        end();
        mode = sessionId > 0 ? Mode.MEASURE : Mode.WORDS;
        phrasesSinceFallback = 0;
    }

    /** Destruction de la voix (fil principal). */
    void release() {
        released = true;
        end();
    }

    private void begin() {
        if (running || released) {
            return;
        }
        if (mode != Mode.MEASURE && sessionId > 0 && LevelMeter.retryMeasure(++phrasesSinceFallback)) {
            mode = Mode.MEASURE; // un échec passager ne condamne pas la mesure pour toute la vie de la voix
            phrasesSinceFallback = 0;
        }
        if (!AudioLevels.pageListening() || mode == Mode.NONE) {
            return; // page absente : aucun Visualizer créé
        }
        running = true;
        startedMs = SystemClock.elapsedRealtime();
        maxMbSeen = Integer.MIN_VALUE;
        lastWordMs = -1;
        anyWord = false;
        if (mode == Mode.MEASURE && !openVisualizer()) {
            setMode(Mode.WORDS);
        }
        if (mode == Mode.MEASURE) {
            logMode(Mode.MEASURE);
        }
        main.postDelayed(poll, POLL_MS);
    }

    private boolean openVisualizer() {
        int session = activeSession;
        if (session <= 0) {
            return false; // pas de session à nous pour ce morceau : jamais le Visualizer de la sortie générale (session 0)
        }
        Visualizer v = null;
        try {
            v = new Visualizer(session);
            v.setMeasurementMode(Visualizer.MEASUREMENT_MODE_PEAK_RMS);
            if (v.setEnabled(true) != Visualizer.SUCCESS) {
                v.release();
                return false;
            }
            visualizer = v;
            return true;
        } catch (RuntimeException e) {
            Log.i(TAG, "niveau de voix : Visualizer refusé (" + e.getClass().getSimpleName() + ")");
            if (v != null) {
                try {
                    v.release(); // l'effet natif local, jamais rangé dans le champ : sinon il fuit à chaque phrase
                } catch (RuntimeException ignored) {
                    // rien d'autre à libérer
                }
            }
            return false;
        }
    }

    private void poll() {
        if (!running) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        long speakingMs = now - startedMs;
        double target = Double.NaN;
        if (mode == Mode.MEASURE) {
            target = measure();
            if (mode == Mode.MEASURE && LevelMeter.measurementLooksDead(maxMbSeen, speakingMs)) {
                closeVisualizer();
                setMode(Mode.WORDS);
                startedMs = now; // le moteur a sa chance de signaler des mots à partir d'ici
                speakingMs = 0;
            }
        }
        if (mode == Mode.WORDS) {
            if (anyWord) {
                target = LevelMeter.wordEnvelope(now - lastWordMs);
            } else if (speakingMs >= LevelMeter.DEAD_AFTER_MS) {
                setMode(Mode.NONE);
            }
        }
        if (mode == Mode.NONE) {
            end();
            return;
        }
        if (!Double.isNaN(target)) {
            channel.offer(target, now);
        }
        main.postDelayed(poll, POLL_MS);
    }

    /** Une mesure RMS en millibels convertie en 0..1 ; NaN si elle échoue (le Visualizer est alors abandonné). */
    private double measure() {
        Visualizer v = visualizer;
        if (v == null) {
            setMode(Mode.WORDS);
            return Double.NaN;
        }
        try {
            if (v.getMeasurementPeakRms(measurement) != Visualizer.SUCCESS) {
                return Double.NaN;
            }
        } catch (RuntimeException e) {
            closeVisualizer();
            setMode(Mode.WORDS);
            return Double.NaN;
        }
        maxMbSeen = Math.max(maxMbSeen, measurement.mRms);
        return LevelMeter.fromMillibels(measurement.mRms);
    }

    private void end() {
        main.removeCallbacks(poll);
        closeVisualizer();
        if (running) {
            running = false;
            channel.finish();
        }
    }

    private void closeVisualizer() {
        Visualizer v = visualizer;
        visualizer = null;
        if (v == null) {
            return;
        }
        try {
            v.setEnabled(false);
        } catch (RuntimeException e) {
            // libéré juste après
        }
        try {
            v.release();
        } catch (RuntimeException e) {
            Log.w(TAG, "niveau de voix : libération du Visualizer (" + e.getClass().getSimpleName() + ")");
        }
    }

    private void setMode(Mode next) {
        if (next != Mode.MEASURE) {
            phrasesSinceFallback = 0;
        }
        mode = next;
        logMode(next);
    }

    private static void logMode(Mode m) {
        if (logged != m) {
            logged = m;
            Log.i(TAG, "niveau de voix : " + m.label);
        }
    }
}
