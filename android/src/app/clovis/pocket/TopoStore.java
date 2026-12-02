package app.clovis.pocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * Copies privées du topo sur le téléphone (1.51) : {@code files/topo/topo-AAAA-MM-JJ.mp3}, 3 au plus. La copie vient du
 * serveur local ({@code GET /api/topo/file}), s'écrit dans un {@code .part} et n'est renommée qu'une fois les octets ET
 * l'empreinte SHA-256 conformes à la fiche. Préférences privées : empreinte copiée, position, dernier numéro de commande,
 * décision définitive du jour. L'audio ne va jamais ailleurs. Journal : dates, nombres, raisons courtes. Tout fil sauf
 * le fil principal pour {@link #download}.
 */
final class TopoStore {
    private static final String TAG = "ClovisTopo";
    private static final String PREFS = "clovis_topo";
    private static final int BLOCK = 64 * 1024;
    private static final int CONNECT_MS = 5_000;
    private static final int READ_MS = 30_000;

    private final File dir;
    private final SharedPreferences prefs;

    TopoStore(Context context) {
        this.dir = new File(context.getFilesDir(), "topo");
        this.prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.w(TAG, "topo : dossier privé non créé");
        }
        dir.setReadable(false, false);
        dir.setReadable(true, true);
        dir.setWritable(false, false);
        dir.setWritable(true, true);
        dir.setExecutable(false, false);
        dir.setExecutable(true, true);
    }

    /** Fichier de la copie du jour, ou null s'il manque ou si son empreinte n'est pas celle qui a été vérifiée. */
    File fileFor(String date, String sha) {
        if (!TopoGate.validDate(date) || !TopoGate.validSha(sha) || !sha.equals(prefs.getString("sha." + date, ""))) {
            return null;
        }
        File f = new File(dir, TopoGate.fileName(date));
        return f.isFile() ? f : null;
    }

    /** Empreinte de la copie vérifiée de ce jour, ou "". */
    String shaOf(String date) {
        if (!TopoGate.validDate(date)) {
            return "";
        }
        String sha = prefs.getString("sha." + date, "");
        return new File(dir, TopoGate.fileName(date)).isFile() ? sha : "";
    }

    boolean has(String date, String sha) {
        return fileFor(date, sha) != null;
    }

    int position(String date, String sha) {
        return TopoGate.validSha(sha) && sha.equals(prefs.getString("possha." + date, "")) ? prefs.getInt("pos." + date, -1) : -1;
    }

    void savePosition(String date, String sha, int positionS) {
        if (TopoGate.validDate(date) && TopoGate.validSha(sha)) {
            prefs.edit().putString("possha." + date, sha).putInt("pos." + date, Math.max(0, positionS)).apply();
        }
    }

    long lastSeq() {
        return prefs.getLong("seq", 0L);
    }

    void saveSeq(long seq) {
        prefs.edit().putLong("seq", seq).apply();
    }

    /** Décision « none » définitive pour la copie ACTUELLE du jour (clé liée à l'empreinte : une nouvelle copie la rend caduque). */
    boolean noneIsFinal(String date) {
        String sha = shaOf(date);
        return !sha.isEmpty() && sha.equals(prefs.getString("nonesha." + date, ""));
    }

    void setNoneFinal(String date, boolean value) {
        String sha = shaOf(date);
        if (!value || sha.isEmpty()) {
            prefs.edit().remove("nonesha." + date).apply();
            return;
        }
        prefs.edit().putString("nonesha." + date, sha).apply();
    }

    /** Copie le fichier du serveur. Rend null si la copie est vérifiée et en place, sinon une raison courte. */
    String download(String key, String date, long octets, String sha) {
        if (!TopoGate.validDate(date) || !TopoGate.validSha(sha) || octets < TopoGate.MIN_BYTES || octets > TopoGate.MAX_BYTES) {
            return "fiche";
        }
        File part = new File(dir, TopoGate.fileName(date) + ".part");
        HttpURLConnection c = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            c = (HttpURLConnection) new URL(Config.SERVER_URL + "/api/topo/file?date=" + date).openConnection();
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty(Config.HEADER_KEY, key);
            int status = c.getResponseCode();
            if (status != 200) {
                return "statut " + status;
            }
            long total = 0;
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[BLOCK];
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > octets) {
                        part.delete();
                        return "trop gros";
                    }
                    md.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
                out.getFD().sync();
            }
            if (!TopoGate.verified(total, hex(md.digest()), octets, sha)) {
                part.delete();
                return total != octets ? "octets" : "empreinte";
            }
            File target = new File(dir, TopoGate.fileName(date));
            if (!part.renameTo(target)) {
                part.delete();
                return "renommage";
            }
            target.setReadable(false, false);
            target.setReadable(true, true);
            prefs.edit().putString("sha." + date, sha).remove("nonesha." + date).apply();
            return null;
        } catch (IOException | NoSuchAlgorithmException | RuntimeException e) {
            part.delete();
            return e.getClass().getSimpleName();
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /** Efface les restes et garde 3 copies au plus ; rend le nombre de fichiers effacés. */
    int purge() {
        String[] names = dir.list();
        if (names == null) {
            return 0;
        }
        List<String> all = new ArrayList<>();
        for (String name : names) {
            all.add(name);
        }
        int removed = 0;
        for (String name : TopoGate.toPurge(all, TopoGate.KEEP)) {
            if (new File(dir, name).delete()) {
                removed++;
                String date = name.startsWith("topo-") && name.length() >= 15 ? name.substring(5, 15) : "";
                if (TopoGate.validDate(date)) {
                    prefs.edit().remove("sha." + date).remove("pos." + date).remove("possha." + date)
                            .remove("none." + date).remove("nonesha." + date).apply();
                }
            }
        }
        return removed;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
