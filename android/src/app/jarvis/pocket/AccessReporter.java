package app.jarvis.pocket;

import android.content.Context;
import android.util.Log;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Prévient le serveur qu'un accès a peut-être changé ({@code POST /api/access/changed {access_version}}, lot 4 §3.4 ;
 * même clé que /api/copilot/notify). Appelé au onResume de MainActivity et d'AccessOpenActivity, et quand
 * l'accessibilité ou l'accès aux notifications se relie ou se coupe. Le serveur relit GET /v1/access. Un seul fil,
 * jamais le fil principal ; journal : version et statut, jamais la clé.
 */
final class AccessReporter {
    private static final String TAG = "JarvisBridge";
    private static final String PATH = "/api/access/changed";
    private static final ExecutorService POSTER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "jarvis-access");
        thread.setDaemon(true);
        return thread;
    });

    private AccessReporter() {
    }

    static void changed(Context context) {
        Context app = context.getApplicationContext();
        try {
            POSTER.execute(() -> post(app));
        } catch (RejectedExecutionException e) {
            Log.i(TAG, "accès : envoi refusé");
        }
    }

    private static void post(Context context) {
        try {
            long version = AndroidAccessActions.version(context);
            String key = new PairingStore(context).key();
            if (key.isEmpty()) {
                return;
            }
            JarvisHttp.Response response = JarvisHttp.postJson(PATH, key,
                    new JSONObject().put("access_version", version), Config.NOTIFY_TIMEOUT_MS);
            Log.i(TAG, "accès : version " + version + " transmise (statut " + response.status + ")");
        } catch (IOException | JSONException | RuntimeException e) {
            Log.i(TAG, "accès : version non transmise (" + e.getClass().getSimpleName() + ")");
        }
    }
}
