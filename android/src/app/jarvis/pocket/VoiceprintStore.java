package app.jarvis.pocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Stockage privé de l'empreinte vocale (embeddings seulement, jamais d'audio) et du réglage de sensibilité.
 * Le fichier vit dans le répertoire interne de l'application : aucun autre programme n'y accède.
 */
final class VoiceprintStore {
    private static final String TAG = "JarvisWake";
    private static final String PREFS = "jarvis_wake";
    private static final String PREF_SENSITIVITY = "wake_sensitivity";
    private static final String TMP_SUFFIX = ".tmp";
    private static final String BACKUP_SUFFIX = ".bak";

    private static final Map<String, VoiceprintMatcher.Voiceprint> cached = new HashMap<>();
    private static final Map<String, Long> cachedStamp = new HashMap<>();

    private VoiceprintStore() {
    }

    /** Charge l'empreinte « Jarvis », ou null s'il n'y en a pas (ou si elle est illisible). */
    static VoiceprintMatcher.Voiceprint load(Context context) {
        return load(context, EnrollTarget.WAKE.file);
    }

    /** Charge l'empreinte du fichier donné, ou null s'il n'y en a pas (ou si elle est illisible). */
    static synchronized VoiceprintMatcher.Voiceprint load(Context context, String fileName) {
        long stamp = stamp(context, fileName);
        Long known = cachedStamp.get(fileName);
        if (known != null && stamp == known) {
            return cached.get(fileName);
        }
        cachedStamp.put(fileName, stamp);
        cached.remove(fileName);
        if (stamp == 0) {
            return null;
        }
        try {
            String json = new String(Files.readAllBytes(file(context, fileName).toPath()), StandardCharsets.UTF_8);
            cached.put(fileName, VoiceprintMatcher.Voiceprint.fromJson(json));
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "empreinte illisible : " + e.getClass().getSimpleName());
        }
        return cached.get(fileName);
    }

    /** Valeur qui change quand le fichier « Jarvis » change ; 0 s'il n'existe pas. */
    static long stamp(Context context) {
        return stamp(context, EnrollTarget.WAKE.file);
    }

    /** Valeur qui change quand le fichier donné change ; 0 s'il n'existe pas. */
    static long stamp(Context context, String fileName) {
        File f = file(context, fileName);
        return f.isFile() ? f.lastModified() * 31 + f.length() : 0;
    }

    static void save(Context context, VoiceprintMatcher.Voiceprint print) throws IOException {
        save(context, EnrollTarget.WAKE.file, print);
    }

    /**
     * Écrit l'empreinte dans le fichier donné. Avant d'écraser l'empreinte « Jarvis » (dure à régler), l'ancienne est
     * copiée en {@code voiceprint.json.bak}.
     */
    static synchronized void save(Context context, String fileName, VoiceprintMatcher.Voiceprint print)
            throws IOException {
        File target = file(context, fileName);
        File tmp = file(context, fileName + TMP_SUFFIX);
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(print.toJson().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (EnrollTarget.WAKE.file.equals(fileName) && target.isFile()) {
            try {
                Files.copy(target.toPath(), file(context, fileName + BACKUP_SUFFIX).toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                Log.w(TAG, "copie de sécurité de l'empreinte impossible : " + e.getClass().getSimpleName());
            }
        }
        if (!tmp.renameTo(target)) {
            tmp.delete();
            throw new IOException("Impossible d'enregistrer l'empreinte.");
        }
    }

    static void clear(Context context) {
        clear(context, EnrollTarget.WAKE.file);
    }

    /** Oublie l'empreinte du fichier donné (copie de sécurité comprise). */
    static synchronized void clear(Context context, String fileName) {
        file(context, fileName).delete();
        file(context, fileName + TMP_SUFFIX).delete();
        file(context, fileName + BACKUP_SUFFIX).delete();
        cached.remove(fileName);
        cachedStamp.remove(fileName);
    }

    static int sensitivity(Context context) {
        int level = prefs(context).getInt(PREF_SENSITIVITY, 0);
        return Math.max(-VoiceprintMatcher.SENSITIVITY_MAX, Math.min(VoiceprintMatcher.SENSITIVITY_MAX, level));
    }

    static void setSensitivity(Context context, int level) {
        int clamped = Math.max(-VoiceprintMatcher.SENSITIVITY_MAX, Math.min(VoiceprintMatcher.SENSITIVITY_MAX, level));
        prefs(context).edit().putInt(PREF_SENSITIVITY, clamped).apply();
    }

    /** JSON pour la page : {enrolled, samples, quality, sensitivity} (empreinte « Jarvis »). */
    static String summaryJson(Context context) {
        return summaryJson(context, EnrollTarget.WAKE.file);
    }

    /** JSON pour la page : {enrolled, samples, quality, sensitivity} du fichier donné. */
    static String summaryJson(Context context, String fileName) {
        VoiceprintMatcher.Voiceprint print = load(context, fileName);
        try {
            JSONObject json = new JSONObject().put("enrolled", print != null)
                    .put("samples", print == null ? 0 : print.clips)
                    .put("quality", print == null ? "" : print.quality().label)
                    .put("sensitivity", sensitivity(context));
            return json.toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    private static File file(Context context, String name) {
        return new File(context.getApplicationContext().getFilesDir(), name);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
