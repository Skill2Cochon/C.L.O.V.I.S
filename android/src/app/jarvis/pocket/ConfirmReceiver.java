package app.jarvis.pocket;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

/** Reçoit « Oui » / « Non » de la notification d'accord et les transmet à /api/confirm. Non exporté. */
public final class ConfirmReceiver extends BroadcastReceiver {
    private static final String TAG = "JarvisWake";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        final String idText = intent.getStringExtra(WakeNotifier.EXTRA_ID_TEXT);
        final boolean numeric = intent.getBooleanExtra(WakeNotifier.EXTRA_ID_NUMERIC, false);
        final boolean accepted = intent.getBooleanExtra(WakeNotifier.EXTRA_ACCEPTED, false);
        WakeNotifier.cancelConfirm(app);
        if (idText == null) {
            return;
        }
        if (idText.equals(WakeBus.confirmId())) {
            WakeBus.clearConfirmPending();
        }
        final PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                send(app, idText, numeric, accepted);
            } finally {
                pending.finish();
            }
        }, "jarvis-confirm").start();
    }

    private static void send(Context context, String idText, boolean numeric, boolean accepted) {
        try {
            JSONObject body = new JSONObject();
            body.put("id", numeric ? (Object) Long.valueOf(idText) : idText);
            body.put("accepted", accepted);
            JarvisHttp.postJson("/api/confirm", new PairingStore(context).key(), body, Config.HTTP_TIMEOUT_MS);
        } catch (java.io.IOException | JSONException | NumberFormatException e) {
            Log.w(TAG, "réponse d'accord non envoyée : " + e.getClass().getSimpleName());
        }
    }
}
