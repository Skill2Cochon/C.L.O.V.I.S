package app.jarvis.pocket;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Où est le modèle CAM++ (contrat §L8) : {@code assets/speaker/campplus-cmn.onnx}, sinon
 * {@code <stockage externe de l'app>/speaker/campplus-cmn.onnx}. sherpa-onnx lit un vrai fichier : l'asset est copié une
 * fois dans {@code files/speaker/}. Aucune dépendance à sherpa ici (les réglages s'en servent).
 */
final class SpeakerModelFile {
    static final String ASSET_DIR = "speaker";
    static final String NAME = "campplus-cmn.onnx";
    /** Copie faite par les versions d'avant la 1.80 (sans retrait de la moyenne) : jamais relue, effacée. */
    private static final String OLD_NAME = "campplus.onnx";
    /** Taille exacte du modèle livré : une copie d'une autre taille (coupée, autre modèle) est refaite. */
    static final long SIZE = 29_281_675L;

    private SpeakerModelFile() {
    }

    private static File external(Context context) {
        File base = context.getExternalFilesDir(null);
        return base == null ? null : new File(new File(base, ASSET_DIR), NAME);
    }

    private static boolean assetThere(Context context) {
        try {
            String[] names = context.getAssets().list(ASSET_DIR);
            if (names != null) {
                for (String n : names) {
                    if (NAME.equals(n)) {
                        return true;
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return false;
    }

    /** Peu coûteux : le modèle est-il disponible ? */
    static boolean present(Context context) {
        File ext = external(context);
        return assetThere(context) || (ext != null && ext.isFile() && ext.length() > 0);
    }

    /** Fichier à ouvrir (copie l'asset au premier appel) ; null si le modèle est absent ou la copie échoue. */
    static synchronized File file(Context context) {
        if (assetThere(context)) {
            File dir = new File(context.getFilesDir(), ASSET_DIR);
            new File(dir, OLD_NAME).delete();
            File cached = new File(dir, NAME);
            if (cached.isFile() && cached.length() == SIZE) {
                return cached;
            }
            File tmp = new File(cached.getParentFile(), NAME + ".tmp");
            cached.getParentFile().mkdirs();
            try (InputStream in = context.getAssets().open(ASSET_DIR + "/" + NAME);
                    FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            } catch (IOException | RuntimeException e) {
                tmp.delete();
                return null;
            }
            if (tmp.length() != SIZE) {
                tmp.delete();
                return null;
            }
            cached.delete();
            return tmp.renameTo(cached) ? cached : null;
        }
        File ext = external(context);
        return ext != null && ext.isFile() && ext.length() > 0 ? ext : null;
    }
}
