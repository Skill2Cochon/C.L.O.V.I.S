package app.clovis.pocket;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Fichier privé {@code files/speaker-print.json} (écriture atomique). Méthodes sur {@link File} pour le banc PC. */
final class SpeakerPrintStore {
    static final String FILE_NAME = "speaker-print.json";

    private SpeakerPrintStore() {
    }

    static File file(Context context) {
        return new File(context.getFilesDir(), FILE_NAME);
    }

    static SpeakerPrint load(Context context) {
        return loadFile(file(context));
    }

    static boolean save(Context context, SpeakerPrint print) {
        return saveFile(file(context), print);
    }

    static void clear(Context context) {
        clearFile(file(context));
    }

    static boolean exists(Context context) {
        return load(context) != null;
    }

    /** Un fichier d'empreinte existe mais n'est plus lisible (modèle changé en 1.80, fichier abîmé) : à réapprendre. */
    static boolean stale(Context context) {
        return staleFile(file(context));
    }

    static boolean staleFile(File f) {
        return f.isFile() && loadFile(f) == null;
    }

    /** Règle pure du contrôle : allumé, modèle présent, et voix apprise OU apprise avec un ancien modèle (contrôle fermé). */
    static boolean controlOn(boolean stored, boolean model, boolean exists, boolean stale) {
        return stored && model && (exists || stale);
    }

    static SpeakerPrint loadFile(File f) {
        try {
            if (!f.isFile() || f.length() > 1_000_000) {
                return null;
            }
            return SpeakerPrint.parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static boolean saveFile(File f, SpeakerPrint print) {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            Files.write(tmp.toPath(), print.toJson().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException | RuntimeException e) {
            tmp.delete();
            return false;
        }
    }

    static void clearFile(File f) {
        f.delete();
        new File(f.getParentFile(), f.getName() + ".tmp").delete();
    }
}
