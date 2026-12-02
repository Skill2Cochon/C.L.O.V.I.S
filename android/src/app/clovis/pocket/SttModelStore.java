package app.clovis.pocket;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Modèle Vosk embarqué (un seul zip dans les assets) : décompressé une fois dans le stockage privé de l'app,
 * avec un marqueur de fin pour ne jamais réutiliser une extraction interrompue. À appeler hors du fil principal.
 */
final class SttModelStore {
    private static final String ASSET_ZIP = "stt/vosk-model-small-fr.zip";
    private static final String VERSION_DIR = "vosk-small-fr-0.22";
    private static final String MODEL_ROOT = "vosk-model-small-fr-0.22";
    private static final String DONE_MARKER = ".complete";
    private static final int BUFFER_BYTES = 65536;

    private SttModelStore() {
    }

    /** Dossier du modèle prêt à charger ; l'extrait au premier besoin. */
    static File ensure(Context context) throws IOException {
        File base = new File(new File(context.getFilesDir(), "stt"), VERSION_DIR);
        File marker = new File(base, DONE_MARKER);
        if (!marker.isFile()) {
            deleteTree(base);
            extract(context, base);
            if (!marker.createNewFile()) {
                throw new IOException("marqueur de fin non écrit");
            }
        }
        File model = new File(base, MODEL_ROOT);
        if (!new File(model, "am").isDirectory()) {
            throw new IOException("modèle incomplet");
        }
        return model;
    }

    private static void extract(Context context, File target) throws IOException {
        if (!target.mkdirs() && !target.isDirectory()) {
            throw new IOException("dossier non créé");
        }
        String root = target.getCanonicalPath() + File.separator;
        try (InputStream raw = context.getAssets().open(ASSET_ZIP);
             ZipInputStream zip = new ZipInputStream(new BufferedInputStream(raw, BUFFER_BYTES))) {
            byte[] buf = new byte[BUFFER_BYTES];
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                File out = new File(target, entry.getName());
                if (!out.getCanonicalPath().startsWith(root)) {
                    throw new IOException("entrée de zip refusée (chemin hors du dossier)");
                }
                writeEntry(zip, entry, out, buf);
            }
        }
    }

    private static void writeEntry(ZipInputStream zip, ZipEntry entry, File out, byte[] buf) throws IOException {
        if (entry.isDirectory()) {
            if (!out.mkdirs() && !out.isDirectory()) {
                throw new IOException("dossier non créé");
            }
            return;
        }
        File parent = out.getParentFile();
        if (parent != null && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("dossier non créé");
        }
        try (OutputStream os = new FileOutputStream(out)) {
            int n;
            while ((n = zip.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
        }
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }
}
