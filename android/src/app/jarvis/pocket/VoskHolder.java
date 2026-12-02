package app.jarvis.pocket;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.vosk.Model;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Modèle Vosk du processus pour la fenêtre « parle » (1.48, lot B) quand le service du mot d'éveil, qui charge le sien,
 * ne tourne pas. Un bail PARLE ({@link SttLeasePlan}) charge le modèle (environ 900 ms) ; il se ferme 60 s après le bail
 * rendu, et un nouveau bail annule la fermeture. Le modèle n'est jamais fermé tant qu'un bail est pris : le micro court
 * ouvre son reconnaisseur pendant le bail et le ferme avant de le rendre. {@link #acquire}, {@link #release} et
 * {@link #closeNow} : fil principal (ou reposté dessus) ; {@link #model()} se lit de tout fil. Journal : états seulement.
 */
final class VoskHolder {
    private static final String TAG = "JarvisWake";

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SttLeasePlan plan = new SttLeasePlan();
    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> new Thread(r, "jarvis-vosk-load"));
    private final Runnable closeTask = this::onCloseDue;
    private volatile Model model;

    VoskHolder(Context context) {
        this.app = context.getApplicationContext();
    }

    void acquire(SttLeasePlan.Owner who) {
        onMain(() -> apply(plan.acquire(who)));
    }

    void release(SttLeasePlan.Owner who) {
        onMain(() -> apply(plan.release(who)));
    }

    /** Modèle chargé, ou null (pas encore, ou échec). */
    Model model() {
        return model;
    }

    /** Arrêt du cœur : ferme tout de suite (le fil de calcul ne sert qu'au chargement). */
    void closeNow() {
        onMain(() -> {
            main.removeCallbacks(closeTask);
            plan.switchOff();
            closeCurrent();
        });
        loader.shutdown();
    }

    private void onMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            main.post(r);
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
                main.postDelayed(closeTask, SttLeasePlan.VOSK_GRACE_MS);
                break;
            case CLOSE_NOW:
                main.removeCallbacks(closeTask);
                closeCurrent();
                break;
            default:
                break;
        }
    }

    private void onCloseDue() {
        apply(plan.onCloseDue());
    }

    private void startLoad() {
        if (model != null) {
            plan.onLoadStarted();
            apply(plan.onLoaded());   // déjà en mémoire (grâce en cours) : rien à recharger
            return;
        }
        plan.onLoadStarted();
        try {
            loader.execute(this::load);
        } catch (RejectedExecutionException e) {
            plan.onLoadFailed();
        }
    }

    private void load() {
        long t0 = SystemClock.elapsedRealtime();
        try {
            File dir = SttModelStore.ensure(app);
            Model loaded = new Model(dir.getPath());
            long ms = SystemClock.elapsedRealtime() - t0;
            onMain(() -> {
                model = loaded;
                Log.i(TAG, "copilote : modèle Vosk du micro court prêt en " + ms + " ms");
                apply(plan.onLoaded());
            });
        } catch (Exception | LinkageError | OutOfMemoryError e) {
            Log.w(TAG, "copilote : modèle Vosk du micro court indisponible (" + e.getClass().getSimpleName() + ")");
            onMain(plan::onLoadFailed);
        }
    }

    private void closeCurrent() {
        Model old = model;
        model = null;
        if (old != null) {
            try {
                old.close();
                Log.i(TAG, "copilote : modèle Vosk du micro court libéré");
            } catch (RuntimeException | LinkageError e) {
                Log.w(TAG, "copilote : fermeture du modèle Vosk : " + e.getClass().getSimpleName());
            }
        }
    }
}
