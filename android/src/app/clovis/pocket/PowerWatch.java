package app.clovis.pocket;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Économiseur de batterie d'Android (1.48, L7) : lit {@code PowerManager.isPowerSaveMode()} au démarrage, suit la
 * diffusion {@code ACTION_POWER_SAVE_MODE_CHANGED} (par événement, aucune période) et dit l'état au serveur
 * ({@code POST /api/device/power}) à chaque changement, puis de nouveau quand {@code /api/wait} revoit le serveur (comme le
 * verrou). Les décisions sont dans {@link PowerPolicy} (pure). Aucun seuil propre à Clovis. Journal logcat
 * {@code ClovisCopilot} : état et statut HTTP seulement.
 */
final class PowerWatch {
    private static final String TAG = "ClovisCopilot";
    private static final String PATH = "/api/device/power";

    private static volatile boolean saver;
    private static volatile Runnable onChange;
    private static BroadcastReceiver receiver;
    private static ExecutorService sender;

    private PowerWatch() {
    }

    /** État courant : vrai tant que l'économiseur d'Android est actif. Lu par tous les fils. */
    static boolean saver() {
        return saver;
    }

    /** Pose le récepteur (une seule fois), lit l'état et le dit au serveur. {@code changed} est appelé à chaque changement. */
    static synchronized void start(Context context, Runnable changed) {
        if (receiver != null) {
            return;
        }
        final Context app = context.getApplicationContext();
        onChange = changed;
        sender = Executors.newSingleThreadExecutor(r -> new Thread(r, "clovis-power"));
        saver = read(app);
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                boolean now = read(app);
                if (now == saver) {
                    return;
                }
                saver = now;
                post(app);
                Runnable callback = onChange;
                if (callback != null) {
                    callback.run();
                }
            }
        };
        try {
            IntentFilter filter = new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(receiver, filter);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "énergie : récepteur refusé (" + e.getClass().getSimpleName() + ")");
            receiver = null;
        }
        post(app);
    }

    static synchronized void stop(Context context) {
        if (receiver != null) {
            try {
                context.getApplicationContext().unregisterReceiver(receiver);
            } catch (RuntimeException e) {
                Log.w(TAG, "énergie : retrait du récepteur (" + e.getClass().getSimpleName() + ")");
            }
            receiver = null;
        }
        onChange = null;
        if (sender != null) {
            sender.shutdownNow();
            sender = null;
        }
    }

    private static boolean read(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isPowerSaveMode();
    }

    /** Redit l'état au serveur (démarrage, changement, serveur revu après une coupure). Tout fil. */
    static void post(Context context) {
        final Context app = context.getApplicationContext();
        final boolean value = saver;
        ExecutorService exec = sender;
        if (exec == null) {
            return;
        }
        try {
            exec.execute(() -> send(app, value));
        } catch (RejectedExecutionException e) {
            Log.i(TAG, "énergie : envoi refusé (service arrêté)");
        }
    }

    private static void send(Context app, boolean value) {
        String key = new PairingStore(app).key();
        if (key.isEmpty()) {
            return;
        }
        try {
            ClovisHttp.Response r = ClovisHttp.postJson(PATH, key, new JSONObject(PowerPolicy.body(value)),
                    Config.HTTP_TIMEOUT_MS);
            Log.i(TAG, PowerPolicy.line(value, r.status));
        } catch (IOException | JSONException | RuntimeException e) {
            Log.i(TAG, PowerPolicy.line(value, 0) + " (" + e.getClass().getSimpleName() + ")");
        }
    }
}
