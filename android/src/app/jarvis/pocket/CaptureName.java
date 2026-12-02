package app.jarvis.pocket;

import java.util.regex.Pattern;

/**
 * Règles pures des captures d'écran rangées par l'app (spec 1.17 §3) : seul un nom
 * {@code jarvis-capture-AAAAMMJJ-HHMMSS.png} est accepté (aucun chemin, aucun autre fichier touché), taille bornée, et
 * purge des captures de plus de 30 min au démarrage du service. Sans Android (banc {@code CaptureNameCheck}).
 */
final class CaptureName {
    static final String RELATIVE_DIR = "Pictures/Jarvis/";
    static final int MAX_BYTES = 12 * 1024 * 1024;
    static final long PURGE_AFTER_S = 30 * 60;
    private static final Pattern NAME = Pattern.compile("^jarvis-capture-\\d{8}-\\d{6}\\.png$");
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};

    private CaptureName() {
    }

    static boolean valid(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    static boolean validSize(long size) {
        return size > PNG_SIGNATURE.length && size <= MAX_BYTES;
    }

    /** Les 8 premiers octets sont la signature PNG. */
    static boolean isPng(byte[] bytes) {
        if (bytes == null || bytes.length < PNG_SIGNATURE.length) {
            return false;
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (bytes[i] != PNG_SIGNATURE[i]) {
                return false;
            }
        }
        return true;
    }

    /** À effacer au démarrage : nom de capture Jarvis, ajoutée il y a plus de 30 min (secondes, horloge murale). */
    static boolean shouldPurge(String name, long addedS, long nowS) {
        return valid(name) && nowS - addedS > PURGE_AFTER_S;
    }
}
