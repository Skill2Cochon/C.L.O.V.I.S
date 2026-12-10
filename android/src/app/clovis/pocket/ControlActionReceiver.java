package app.clovis.pocket;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/**
 * Récepteur NON exporté du bouton direct Stop dans la notification active (2.15).
 * Coupe immédiatement l'aura et l'action en cours sans passer par le fil du serveur s'il est occupé.
 */
public final class ControlActionReceiver extends BroadcastReceiver {
    static final String ACTION_STOP = "app.clovis.pocket.control.STOP";
    private static final String TAG = "ClovisControl";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_STOP.equals(intent.getAction())) {
            return;
        }
        Context app = context.getApplicationContext();
        ControlSession.onUserStopped(app);
        Log.i(TAG, "arrêt direct demandé depuis la notification");
        WakeBus.ServiceHook hook = WakeBus.activeHook();
        if (hook != null) {
            hook.onStopRequested();
            return;
        }
        WakeBus.silenceAllVoices();
        final String key = new PairingStore(app).key();
        if (key.isEmpty()) {
            return;
        }
        final PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                ClovisHttp.postJson("/api/stop", key, new JSONObject().put("silence", true), Config.HTTP_TIMEOUT_MS);
            } catch (IOException | JSONException e) {
                Log.w(TAG, "arrêt notification non transmis : " + e.getClass().getSimpleName());
            } finally {
                pending.finish();
            }
        }, "clovis-ctrl-stop").start();
    }
}
