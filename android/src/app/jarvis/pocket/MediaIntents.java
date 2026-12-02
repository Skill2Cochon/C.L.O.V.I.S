package app.jarvis.pocket;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Textes des intentions de la recherche musicale et du guidage (1.52, java pur : banc MediaIntentsCheck). Les valeurs
 * recopient celles d'Android (MediaStore, SearchManager) pour rester testables sans android.jar ; l'implémentation
 * Android les pose telles quelles. Le texte d'un lieu ou d'une recherche n'est jamais journalisé.
 */
final class MediaIntents {
    /** MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH. */
    static final String ACTION_PLAY_FROM_SEARCH = "android.media.action.MEDIA_PLAY_FROM_SEARCH";
    /** SearchManager.QUERY. */
    static final String EXTRA_QUERY = "query";
    /** MediaStore.EXTRA_MEDIA_FOCUS. */
    static final String EXTRA_MEDIA_FOCUS = "android.intent.extra.focus";
    /** Valeur « n'importe quel type » du focus média (comme MediaStore.Audio.Media.ENTRY_CONTENT_TYPE n'est pas assez large). */
    static final String FOCUS_ANY = "vnd.android.cursor.item/*";

    static final List<String> MODES = Collections.unmodifiableList(Arrays.asList("d", "w", "b", "l"));
    static final String MODE_DEFAULT = "d";

    private MediaIntents() {
    }

    /** Encodage d'URI : UTF-8, espace en %20 (jamais « + »). */
    static String encode(String text) {
        try {
            // Nom du jeu de caractères : la version à Charset n'existe qu'à partir d'Android 13 (minSdk 30).
            return URLEncoder.encode(text == null ? "" : text, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 absent", e);
        }
    }

    static boolean modeOk(String mode) {
        return mode != null && MODES.contains(mode);
    }

    /** `google.navigation:q=<lieu encodé>&mode=<d|w|b|l>`. */
    static String navigationUri(String query, String mode) {
        return "google.navigation:q=" + encode(query) + "&mode=" + (modeOk(mode) ? mode : MODE_DEFAULT);
    }

    /** `geo:0,0?q=<lieu encodé>` : repli sans Maps, le mode est perdu. */
    static String geoUri(String query) {
        return "geo:0,0?q=" + encode(query);
    }
}
