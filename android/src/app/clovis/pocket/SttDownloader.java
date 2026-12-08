package app.clovis.pocket;

import android.content.Context;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Téléchargement in-app du modèle vocal haute précision (NVIDIA Parakeet TDT 0.6b v3 int8, licence CC-BY-4.0)
 * depuis le dépôt officiel k2-fsa / csukuangfj sur HuggingFace vers {@code getExternalFilesDir("stt-parakeet")}.
 * Écriture atomique (.part puis renommage), reprise si un fichier est déjà présent, suivi de progression 0-100 %.
 */
final class SttDownloader {
    private static final String TAG = "ClovisSttDl";
    private static final String BASE_URL =
            "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/";
    private static final String[] FILES = {
            ParakeetTranscriber.FILE_TOKENS,
            ParakeetTranscriber.FILE_JOINER,
            ParakeetTranscriber.FILE_DECODER,
            ParakeetTranscriber.FILE_ENCODER
    };
    private static final long[] EXPECTED_BYTES = {
            93_939L,
            6_355_277L,
            11_845_274L,
            652_282_294L
    };
    private static final long TOTAL_BYTES = 93_939L + 6_355_277L + 11_845_274L + 652_282_294L;
    private static final int CONNECT_TIMEOUT_MS = 20_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int BUFFER_BYTES = 65_536;

    private static final ExecutorService WORKER =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "clovis-stt-dl"));

    private static volatile String state = "idle";
    private static volatile int pct;
    private static volatile String error = "";
    private static volatile boolean running;

    private SttDownloader() {
    }

    /** Démarre le téléchargement s'il n'est pas déjà en cours et si des fichiers manquent. */
    static synchronized void start(Context context) {
        Context app = context.getApplicationContext();
        File dir = app.getExternalFilesDir("stt-parakeet");
        if (dir != null && ParakeetTranscriber.missingFile(dir) == null) {
            state = "done";
            pct = 100;
            error = "";
            SttHolder.shared(app).onHighPrecisionChanged();
            WakeBus.pushToActivity(app);
            return;
        }
        if (running) {
            return;
        }
        running = true;
        state = "downloading";
        pct = 0;
        error = "";
        WORKER.execute(() -> runDownload(app));
    }

    static String stateJson(Context context) {
        File dir = context.getApplicationContext().getExternalFilesDir("stt-parakeet");
        boolean present = dir != null && ParakeetTranscriber.missingFile(dir) == null;
        String current = running ? "downloading" : (present ? "done" : state);
        int p = "done".equals(current) ? 100 : pct;
        try {
            return new JSONObject()
                    .put("state", current)
                    .put("pct", p)
                    .put("error", error)
                    .toString();
        } catch (JSONException e) {
            return "{\"state\":\"idle\",\"pct\":0,\"error\":\"\"}";
        }
    }

    private static void runDownload(Context app) {
        try {
            File dir = app.getExternalFilesDir("stt-parakeet");
            if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) {
                throw new IOException("dossier stt-parakeet indisponible");
            }
            long doneBefore = 0L;
            for (int i = 0; i < FILES.length; i++) {
                String name = FILES[i];
                File target = new File(dir, name);
                if (target.isFile() && target.length() == EXPECTED_BYTES[i]) {
                    doneBefore += EXPECTED_BYTES[i];
                    pct = (int) Math.min(99L, (doneBefore * 100L) / TOTAL_BYTES);
                    continue;
                }
                downloadFile(BASE_URL + name, target, doneBefore);
                doneBefore += Math.max(target.length(), EXPECTED_BYTES[i]);
                pct = (int) Math.min(99L, (doneBefore * 100L) / TOTAL_BYTES);
            }
            if (ParakeetTranscriber.missingFile(dir) != null) {
                throw new IOException("modèle incomplet après téléchargement");
            }
            state = "done";
            pct = 100;
            error = "";
            Log.i(TAG, "parakeet téléchargé et vérifié");
            SttHolder.shared(app).onHighPrecisionChanged();
            WakeBus.pushToActivity(app);
        } catch (Exception e) {
            Log.w(TAG, "échec téléchargement parakeet : " + e.getClass().getSimpleName());
            state = "failed";
            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        } finally {
            running = false;
        }
    }

    private static void downloadFile(String urlStr, File target, long doneBefore) throws IOException {
        File part = new File(target.getParentFile(), target.getName() + ".part");
        HttpURLConnection conn = openFollowingRedirects(urlStr);
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code);
            }
            byte[] buf = new byte[BUFFER_BYTES];
            long written = 0L;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(part)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    written += n;
                    pct = (int) Math.min(99L, ((doneBefore + written) * 100L) / TOTAL_BYTES);
                }
            }
            if (part.length() == 0L) {
                part.delete();
                throw new IOException("fichier vide");
            }
            if (target.exists() && !target.delete()) {
                throw new IOException("remplacement impossible");
            }
            if (!part.renameTo(target)) {
                part.delete();
                throw new IOException("renommage impossible");
            }
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openFollowingRedirects(String urlStr) throws IOException {
        String current = urlStr;
        for (int hops = 0; hops < 6; hops++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "CLOVIS-Android");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_TEMP || code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_SEE_OTHER || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("redirection vide");
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("trop de redirections");
    }
}
