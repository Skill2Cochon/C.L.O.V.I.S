package app.jarvis.pocket;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Dictée haute précision du processus (1.48, lot A) : UN Parakeet partagé par la dictée du mot d'éveil et les tranches de
 * l'écoute muette, sur UN fil de calcul (« jarvis-parakeet » : dictée et tranches jamais en même temps). Code déplacé
 * depuis {@code WakeService} (chargement, fermeture, interrupteur, rétrogradation), réglé par des baux
 * ({@link SttLeasePlan}) : le service du mot d'éveil tient le bail WAKE toute sa vie (comportement d'avant), l'écoute
 * d'un appel tient le bail CALL de la sonnerie à la fin de l'appel. Fil principal ; {@link #parakeet()} et
 * {@link #decoder()} se lisent de tout fil. Journal : états et durées seulement.
 */
final class SttHolder {
    private static final String TAG = "JarvisWake";
    private static final String PARAKEET_DIR = "stt-parakeet";
    private static final String DECODER_THREAD = "jarvis-parakeet";

    private static SttHolder shared;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SttLeasePlan plan = new SttLeasePlan();
    // Un seul fil pour Parakeet : le calcul final et la fermeture y passent, donc jamais en même temps.
    private final ExecutorService decoder = Executors.newSingleThreadExecutor(r -> new Thread(r, DECODER_THREAD));
    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> new Thread(r, "jarvis-parakeet-load"));
    private final Runnable closeTask = this::onCloseDue;
    /** Null tant que le modèle n'est pas chargé (Vosk transcrit alors). */
    private volatile ParakeetTranscriber parakeet;
    /** Miroir de {@code plan.loading()} lisible de tout fil (la boucle d'écoute le lit au décroché). */
    private volatile boolean loadingNow;

    private SttHolder(Context context) {
        this.app = context.getApplicationContext();
    }

    /** L'unique instance du processus (fil principal). */
    static SttHolder shared(Context context) {
        if (shared == null) {
            shared = new SttHolder(context);
        }
        return shared;
    }

    // ------------------------------------------------------------------ baux (tout fil : reposté sur le fil principal)

    void acquire(SttLeasePlan.Owner who) {
        onMain(() -> {
            apply(plan.acquire(who));
            if (parakeet != null && WakeBus.isHighPrecision(app)) {
                setDictationState(WakeBus.DICTATION_READY);   // déjà chargé (grâce en cours) : l'état de la page suit
            }
        });
    }

    void release(SttLeasePlan.Owner who) {
        onMain(() -> apply(plan.release(who)));
    }

    private void onMain(Runnable r) {
        Runnable synced = () -> {
            r.run();
            loadingNow = plan.loading();
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            synced.run();
        } else {
            main.post(synced);
        }
    }

    private void apply(SttLeasePlan.Action action) {
        switch (action) {
            case LOAD:
                startLoad();
                break;
            case CANCEL_CLOSE:
                main.removeCallbacks(closeTask);
                break;
            case CLOSE_LATER:
                main.removeCallbacks(closeTask);
                main.postDelayed(closeTask, SttLeasePlan.PARAKEET_GRACE_MS);
                break;
            case CLOSE_NOW:
                main.removeCallbacks(closeTask);
                closeCurrent("délai de grâce écoulé");
                if (SttLeasePlan.clearsDictationState(action, plan.anyLease())) {
                    setDictationState(WakeBus.DICTATION_NONE);   // seul propriétaire de l'état : fermé pour de bon
                }
                break;
            default:
                break;
        }
    }

    private void onCloseDue() {
        onMain(() -> apply(plan.onCloseDue()));
    }

    // ------------------------------------------------------------------ lecture (tout fil)

    /** Modèle chargé (ou null) ; l'appelant vérifie aussi l'interrupteur s'il en a besoin. */
    ParakeetTranscriber parakeet() {
        return parakeet;
    }

    /** Prêt ET interrupteur allumé : la règle de {@code ListenHost.parakeetReady} d'avant. */
    boolean ready() {
        return parakeet != null && WakeBus.isHighPrecision(app);
    }

    ListenTranscriber.Engine engine() {
        ParakeetTranscriber engine = parakeet;
        return engine != null && ready() ? engine::decodeSlice : null;
    }

    ExecutorService decoder() {
        return decoder;
    }

    /** Chargement en cours (tout fil). */
    boolean loading() {
        return loadingNow;
    }

    // ------------------------------------------------------------------ chargement (code de WakeService.startParakeetLoad)

    /**
     * Lance le chargement de Parakeet seulement si la dictée haute précision est activée, si le dernier chargement n'a
     * pas planté et si ses quatre fichiers sont là.
     */
    private void startLoad() {
        if (WakeBus.disableHighPrecisionIfLoadInterrupted(app)) {
            Log.w(TAG, "dictée : le dernier chargement de parakeet n'a pas abouti, haute précision coupée");
            setDictationState(WakeBus.DICTATION_FAILED);
            plan.onLoadSkipped();
            return;
        }
        if (!WakeBus.isHighPrecision(app)) {
            Log.i(TAG, "dictée : haute précision coupée, parakeet non chargé");
            setDictationState(WakeBus.DICTATION_OFF);
            plan.onLoadSkipped();
            return;
        }
        File dir = app.getExternalFilesDir(PARAKEET_DIR);
        String missing = dir == null ? "dossier" : ParakeetTranscriber.missingFile(dir);
        if (missing != null) {
            Log.i(TAG, "dictée : parakeet absent (" + missing + " manquant), Vosk transcrit");
            setDictationState(WakeBus.DICTATION_ABSENT);
            plan.onLoadSkipped();
            return;
        }
        plan.onLoadStarted();
        setDictationState(WakeBus.DICTATION_LOADING);
        try {
            loader.execute(() -> load(dir));
        } catch (RejectedExecutionException e) {
            plan.onLoadFailed();
            setDictationState(WakeBus.DICTATION_FAILED);
        }
    }

    private void load(File dir) {
        long t0 = SystemClock.elapsedRealtime();
        WakeBus.markParakeetLoading(app, true);
        try {
            ParakeetTranscriber loaded = new ParakeetTranscriber(dir, ParakeetTranscriber.PARAKEET_THREADS,
                    line -> Log.i(TAG, line));
            long ms = SystemClock.elapsedRealtime() - t0;
            WakeBus.markParakeetLoading(app, false);
            onMain(() -> onLoaded(loaded, ms));
        } catch (Exception | LinkageError | OutOfMemoryError e) {
            Log.w(TAG, "dictée : parakeet indisponible (" + e.getClass().getSimpleName() + "), Vosk transcrit");
            WakeBus.markParakeetLoading(app, false);
            onMain(() -> {
                plan.onLoadFailed();
                setDictationState(WakeBus.DICTATION_FAILED);
            });
        }
    }

    private void onLoaded(ParakeetTranscriber loaded, long ms) {
        if (!WakeBus.isHighPrecision(app)) {
            // L'interrupteur a été coupé pendant le chargement : on libère aussitôt.
            Log.i(TAG, "dictée : parakeet chargé puis libéré (haute précision coupée)");
            plan.onLoadSkipped();
            close(loaded);
            setDictationState(WakeBus.DICTATION_OFF);
            return;
        }
        parakeet = loaded;
        Log.i(TAG, "dictée : parakeet prêt en " + ms + " ms");
        setDictationState(WakeBus.DICTATION_READY);
        apply(plan.onLoaded());
    }

    /** L'interrupteur a changé (fil principal) : coupé, on libère Parakeet ; rallumé, on le recharge si un bail attend. */
    void onHighPrecisionChanged() {
        onMain(() -> {
            if (WakeBus.isHighPrecision(app)) {
                apply(plan.switchOn());
                return;
            }
            plan.switchOff();
            main.removeCallbacks(closeTask);
            closeCurrent(null);
            Log.i(TAG, "dictée : haute précision coupée");
            setDictationState(WakeBus.DICTATION_OFF);
        });
    }

    /** Parakeet a échoué pendant une dictée (fil principal) : repli sur Vosk et rétrogradation, sans rechargement. */
    void onEngineFailed() {
        onMain(() -> {
            plan.onEngineFailed();
            closeCurrent(null);
            Log.w(TAG, "dictée : parakeet rétrogradé après un échec, Vosk transcrit");
            setDictationState(WakeBus.DICTATION_FAILED);
        });
    }

    private void closeCurrent(String why) {
        ParakeetTranscriber old = parakeet;
        parakeet = null;
        if (old != null && why != null) {
            Log.i(TAG, "dictée : parakeet fermé (" + why + ")");
        }
        close(old);
    }

    /** Ferme Parakeet sur le fil de calcul, après les décodages en cours (jamais pendant l'un d'eux). */
    private void close(ParakeetTranscriber old) {
        if (old == null) {
            return;
        }
        try {
            decoder.execute(() -> {
                try {
                    old.close();
                    Log.i(TAG, "dictée : parakeet libéré");
                } catch (RuntimeException | LinkageError e) {
                    Log.w(TAG, "dictée : fermeture de parakeet en échec (" + e.getClass().getSimpleName() + ")");
                }
            });
        } catch (RejectedExecutionException e) {
            Log.w(TAG, "dictée : parakeet non libéré (fil de calcul arrêté)");
        }
    }

    private void setDictationState(String state) {
        WakeBus.dictationState = state;
        WakeBus.pushToActivity(app);
    }
}
