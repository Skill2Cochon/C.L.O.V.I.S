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
 * Écrit dans le fil de la page une phrase que Jarvis a dite de lui-même ({@code POST /api/said {source, text}}, 1.69 ;
 * même clé que /api/access/changed). Sources : la question du copilote, et la phrase d'un minuteur ou d'une alarme que
 * l'app vient de lancer (le serveur n'écrit que ce qu'il fait lui-même). Un seul fil, jamais le fil principal, un
 * seul essai (serveur injoignable : la ligne est perdue). Journal : source et statut, jamais le texte ni la clé.
 */
final class OwnLine {
    static final String COPILOT_QUESTION = "copilot_question";
    static final String LISTEN_AUTO = "listen_auto";

    private static final String TAG = "JarvisBridge";
    private static final String PATH = "/api/said";
    private static final int MAX_CHARS = 200;
    private static final ExecutorService POSTER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "jarvis-own-line");
        thread.setDaemon(true);
        return thread;
    });

    private OwnLine() {
    }

    static void post(Context context, String source, String text) {
        if (context == null || text == null) {
            return;
        }
        String line = text.replace('\n', ' ').replace('\r', ' ').trim();
        if (line.isEmpty()) {
            return;
        }
        if (line.length() > MAX_CHARS) {
            line = line.substring(0, MAX_CHARS);
        }
        Context app = context.getApplicationContext();
        String sent = line;
        try {
            POSTER.execute(() -> send(app, source, sent));
        } catch (RejectedExecutionException e) {
            Log.i(TAG, "fil : envoi refusé");
        }
    }

    private static void send(Context context, String source, String text) {
        try {
            String key = new PairingStore(context).key();
            if (key.isEmpty()) {
                return;
            }
            JarvisHttp.Response response = JarvisHttp.postJson(PATH, key,
                    new JSONObject().put("source", source).put("text", text), Config.NOTIFY_TIMEOUT_MS);
            Log.i(TAG, "fil : ligne " + source + " transmise (statut " + response.status + ")");
        } catch (IOException | JSONException | RuntimeException e) {
            Log.i(TAG, "fil : ligne " + source + " non transmise (" + e.getClass().getSimpleName() + ")");
        }
    }
}
