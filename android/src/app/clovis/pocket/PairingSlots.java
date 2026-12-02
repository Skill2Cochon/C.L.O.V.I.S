package app.clovis.pocket;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Choix pur du créneau de clé d'appairage (cahier termux2 § D1, R7) : jamais d'import android.*. Deux clés distinctes :
 * « key » (Termux, inchangée) et « key_app » (mode intégré). En mode app, l'intention PAIR (activité exportée) est ignorée.
 */
final class PairingSlots {
    static final String SLOT_TERMUX = "key";
    static final String SLOT_APP = "key_app";
    static final int KEY_BYTES = 32;
    private static final Pattern FORM = Pattern.compile("[A-Za-z0-9_-]{43}");

    private PairingSlots() {
    }

    private static boolean isApp(String mode) {
        return ServerLauncherCore.MODE_APP.equals(mode);
    }

    /** Clé du mode courant : jamais celle de l'autre ; vide si absente. */
    static String pick(String mode, String termuxKey, String appKey) {
        String key = isApp(mode) ? appKey : termuxKey;
        return key == null ? "" : key;
    }

    /** PAIR est ignoré en mode app : {@code offer} rend faux. */
    static boolean pairAllowed(String mode) {
        return !isApp(mode);
    }

    /** En mode app, {@code markRejected} n'écrit rien. */
    static boolean rejectAllowed(String mode) {
        return !isApp(mode);
    }

    /** 43 caractères base64 url, sans « = » : 32 octets encodés. */
    static boolean wellFormed(String key) {
        return key != null && FORM.matcher(key).matches();
    }

    /** Vrai si la clé stockée manque ou est mal formée : il faut en créer une. */
    static boolean needsCreation(String stored) {
        return !wellFormed(stored);
    }

    /** Nouvelle clé : 32 octets du générateur donné (SecureRandom sur le téléphone). */
    static String create(SecureRandom random) {
        byte[] raw = new byte[KEY_BYTES];
        random.nextBytes(raw);
        return fromBytes(raw);
    }

    /** Encodage de 32 octets exactement : base64 url sans remplissage. */
    static String fromBytes(byte[] raw) {
        if (raw == null || raw.length != KEY_BYTES) {
            throw new IllegalArgumentException("clé : 32 octets attendus");
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }
}
