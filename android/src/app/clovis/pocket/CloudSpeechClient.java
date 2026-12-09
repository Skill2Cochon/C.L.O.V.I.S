package app.clovis.pocket;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 2.8 : client léger pour la voix studio Google Cloud TTS Chirp 3: HD via le serveur local (`/api/voice/synthesize`).
 *
 * <p>Repli instantané sur le TextToSpeech local si l'option est éteinte (204), s'il n'y a pas de clé/réseau ou en cas de
 * dépassement du délai. Le flux audio passe exclusivement par {@link MediaPlayer#setAudioStreamType(int)} (fourni par
 * {@link VoiceRoute#next()}) afin de respecter strictement les gardes de flux du projet.
 */
final class CloudSpeechClient {
    interface Callback {
        void onReady(File mp3File);

        void onFallback();
    }

    private static final String TAG = "ClovisVoice";
    private static final String SYNTH_URL = Config.SERVER_URL + "/api/voice/synthesize";
    private static final int CONNECT_TIMEOUT_MS = 1500;
    private static final int READ_TIMEOUT_MS = 4500;
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    private final Context context;
    private final PairingStore pairing;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private MediaPlayer player;
    private File currentFile;

    CloudSpeechClient(Context context) {
        this.context = context.getApplicationContext();
        this.pairing = new PairingStore(this.context);
    }

    void fetch(String text, float rate, String lang, int ticket, Callback callback) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) {
            main.post(callback::onFallback);
            return;
        }
        executor.execute(() -> {
            File file = fetchSync(clean, rate, lang, ticket);
            if (file != null) {
                main.post(() -> callback.onReady(file));
            } else {
                main.post(callback::onFallback);
            }
        });
    }

    private File fetchSync(String text, float rate, String lang, int ticket) {
        String key = pairing.key();
        if (key == null || key.isEmpty()) {
            return null;
        }
        HttpURLConnection conn = null;
        try {
            JSONObject payload = new JSONObject();
            payload.put("text", text);
            payload.put("rate", rate);
            payload.put("lang", lang == null ? "fr" : lang);
            byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);

            conn = (HttpURLConnection) new URL(SYNTH_URL).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length);
            conn.setRequestProperty(Config.HEADER_KEY, key);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            if (conn.getResponseCode() != 200) {
                return null;
            }
            byte[] mp3 = readBytes(conn.getInputStream());
            if (mp3 == null || mp3.length == 0) {
                return null;
            }
            File out = new File(context.getCacheDir(), "clovis_cloud_tts_" + ticket + ".mp3");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(mp3);
            }
            return out;
        } catch (IOException | JSONException | RuntimeException e) {
            Log.d(TAG, "cloud tts fallback (" + e.getClass().getSimpleName() + ")");
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static byte[] readBytes(InputStream in) throws IOException {
        if (in == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > MAX_BYTES) {
                return null;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    @SuppressWarnings("deprecation")
    boolean play(File file, VoiceStream.Decision decision, Runnable onStart, Runnable onDone, Runnable onError) {
        stop();
        Integer key = VoiceRoute.Pure.streamKey(decision);
        int stream = key != null ? key : AudioManager.STREAM_MUSIC;
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioStreamType(stream);
            mp.setDataSource(file.getPath());
            mp.setOnCompletionListener(m -> {
                releasePlayerOnly();
                deleteFile(file);
                if (onDone != null) {
                    onDone.run();
                }
            });
            mp.setOnErrorListener((m, what, extra) -> {
                releasePlayerOnly();
                deleteFile(file);
                if (onError != null) {
                    onError.run();
                }
                return true;
            });
            mp.prepare();
            player = mp;
            currentFile = file;
            mp.start();
            if (onStart != null) {
                onStart.run();
            }
            return true;
        } catch (IOException | IllegalStateException | SecurityException e) {
            Log.w(TAG, "cloud tts play error (" + e.getClass().getSimpleName() + ")");
            try {
                mp.release();
            } catch (RuntimeException ignored) {
                // déjà libéré
            }
            deleteFile(file);
            return false;
        }
    }

    void stop() {
        releasePlayerOnly();
        if (currentFile != null) {
            deleteFile(currentFile);
            currentFile = null;
        }
    }

    void release() {
        stop();
        executor.shutdownNow();
    }

    private void releasePlayerOnly() {
        MediaPlayer mp = player;
        player = null;
        if (mp != null) {
            try {
                if (mp.isPlaying()) {
                    mp.stop();
                }
            } catch (RuntimeException ignored) {
                // déjà arrêté
            }
            try {
                mp.release();
            } catch (RuntimeException ignored) {
                // déjà libéré
            }
        }
        if (currentFile != null) {
            deleteFile(currentFile);
            currentFile = null;
        }
    }

    static void deleteFile(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }
}
