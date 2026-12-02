package app.jarvis.pocket;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Règles pures de la télécommande média (1.52, java pur : aucune classe Android chargée, banc MediaRulesCheck).
 * Choix de la session, état Android -> chaîne du contrat, actions permises, bornes des champs et classe d'app pour
 * le journal (jamais un titre, un artiste ni une recherche).
 */
final class MediaRules {
    static final String DEFAULT_PACKAGE = "com.google.android.apps.youtube.music";
    static final String MAPS_PACKAGE = "com.google.android.apps.maps";
    private static final String SPOTIFY_PACKAGE = "com.spotify.music";

    static final String PLAYING = "playing";
    static final String PAUSED = "paused";
    static final String STOPPED = "stopped";
    static final String NONE = "none";
    static final List<String> STATES = Collections.unmodifiableList(Arrays.asList(PLAYING, PAUSED, STOPPED, NONE));
    static final List<String> ACTIONS = Collections.unmodifiableList(
            Arrays.asList("play", "pause", "toggle", "next", "previous"));
    static final List<String> VIAS = Collections.unmodifiableList(Arrays.asList("session", "intent", "default"));

    static final int QUERY_MAX = 200;
    static final int LABEL_MAX = 40;

    /** Nom de paquet Android : segments séparés par des points, au moins deux. */
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");

    private MediaRules() {
    }

    /** Une session vue par le choix : son paquet et son état Android (PlaybackState.STATE_*). */
    static final class Candidate {
        final String packageName;
        final int state;

        Candidate(String packageName, int state) {
            this.packageName = packageName == null ? "" : packageName;
            this.state = state;
        }
    }

    /**
     * PlaybackState.STATE_* -> chaîne du contrat. En lecture : PLAYING 3, FAST_FORWARDING 4, REWINDING 5,
     * BUFFERING 6, SKIPPING_TO_PREVIOUS 9, SKIPPING_TO_NEXT 10, SKIPPING_TO_QUEUE_ITEM 11. En pause : PAUSED 2.
     * Tout le reste (NONE 0, STOPPED 1, ERROR 7, CONNECTING 8, inconnu) : arrêté.
     */
    static String stateName(int playbackState) {
        switch (playbackState) {
            case 3: case 4: case 5: case 6: case 9: case 10: case 11:
                return PLAYING;
            case 2:
                return PAUSED;
            default:
                return STOPPED;
        }
    }

    static boolean isPlaying(int playbackState) {
        return PLAYING.equals(stateName(playbackState));
    }

    /**
     * Choix de la session (les candidates arrivent de la plus récente à la plus ancienne, ordre de
     * getActiveSessions) : d'abord une session en lecture (la plus récente), puis le paquet préféré, puis la plus
     * récente. Rend l'indice, ou -1 sans candidate.
     */
    static int pick(List<Candidate> candidates, String preferredPackage) {
        if (candidates == null || candidates.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < candidates.size(); i++) {
            if (isPlaying(candidates.get(i).state)) {
                return i;
            }
        }
        if (preferredPackage != null && !preferredPackage.isEmpty()) {
            for (int i = 0; i < candidates.size(); i++) {
                if (preferredPackage.equals(candidates.get(i).packageName)) {
                    return i;
                }
            }
        }
        return 0;
    }

    /** Première session d'un paquet donné (recherche, voie session), ou -1. */
    static int firstOf(List<Candidate> candidates, String packageName) {
        if (candidates == null || packageName == null || packageName.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < candidates.size(); i++) {
            if (packageName.equals(candidates.get(i).packageName)) {
                return i;
            }
        }
        return -1;
    }

    /** Bit {@code PlaybackState.ACTION_PLAY_FROM_SEARCH} (1 << 11) des actions annoncées par la session. */
    static final long ACTION_PLAY_FROM_SEARCH = 2048L;

    /**
     * Voie « session » de la recherche musicale (1.57, audit média D4) : vraie si la session annonce la lecture par
     * recherche. Sinon, téléphone déverrouillé : on passe à la voie par intention (l'app l'ouvre et lance la recherche).
     * Verrouillé, la seule voie permise reste la session (comme avant : jamais une régression sous verrou).
     */
    static boolean useSessionSearch(long sessionActions, boolean locked) {
        return (sessionActions & ACTION_PLAY_FROM_SEARCH) != 0 || locked;
    }

    /** 1.61 (D3) : la route {@code POST /v1/media/key} n'accepte que « play » (jamais pause, suivant ni précédent). */
    static boolean keyAllowed(String action) {
        return "play".equals(action);
    }

    static boolean actionAllowed(String action) {
        return action != null && ACTIONS.contains(action);
    }

    /** État rendu par POST /v1/media : ce que l'action vise ; suivant et précédent gardent l'état lu avant. */
    static String stateAfter(String action, String before) {
        switch (action) {
            case "play":
                return PLAYING;
            case "pause":
                return PAUSED;
            case "toggle":
                return PLAYING.equals(before) ? PAUSED : PLAYING;
            default:
                return before;
        }
    }

    /**
     * Session restée à l'arrêt (STOPPED, NONE, ERROR : lecteur fermé) : seule une lecture a un sens. Pause, suivant
     * et précédent y seraient annoncés faits alors que rien ne jouait (contrat § 1 : aucune session -> `no_media`).
     */
    static boolean refusesOnStopped(String action, String before) {
        return STOPPED.equals(before) && ("pause".equals(action) || "next".equals(action) || "previous".equals(action));
    }

    /** `toggle` : pause si ça joue, sinon lecture. */
    static boolean toggleMeansPause(String before) {
        return PLAYING.equals(before);
    }

    /** Millisecondes -> secondes entières ; inconnu (négatif) -> 0 ; borné à l'entier. */
    static long seconds(long millis) {
        if (millis <= 0) {
            return 0;
        }
        return Math.min(millis / 1000, Integer.MAX_VALUE);
    }

    /** Position lue + temps écoulé depuis sa mise à jour, à la vitesse de lecture, seulement en lecture. */
    static long extrapolate(long positionMs, long updatedAtMs, long nowMs, float speed, boolean playing) {
        if (positionMs < 0) {
            return -1;
        }
        if (!playing || updatedAtMs <= 0 || nowMs <= updatedAtMs) {
            return positionMs;
        }
        return positionMs + (long) ((nowMs - updatedAtMs) * speed);
    }

    /** Classe d'app du journal : `ytmusic`, `spotify`, `autre`, `aucune`. Jamais le nom du paquet. */
    static String appClass(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return "aucune";
        }
        if (DEFAULT_PACKAGE.equals(packageName)) {
            return "ytmusic";
        }
        if (SPOTIFY_PACKAGE.equals(packageName)) {
            return "spotify";
        }
        return "autre";
    }

    /** Texte libre (recherche, lieu) : 1 à 200 caractères, non vide, aucun caractère de contrôle. */
    static boolean queryOk(String query) {
        return textOk(query, QUERY_MAX, 1) && !query.trim().isEmpty();
    }

    /** Étiquette de minuteur : 0 à 40 caractères, aucun caractère de contrôle. */
    static boolean labelOk(String label) {
        return textOk(label, LABEL_MAX, 0);
    }

    private static boolean textOk(String text, int max, int min) {
        if (text == null) {
            return false;
        }
        int count = text.codePointCount(0, text.length());
        if (count < min || count > max) {
            return false;
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (Character.isISOControl(cp)) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    /** Paquet visé par une recherche : vide (= défaut) ou un nom de paquet bien formé. */
    static boolean packageOk(String packageName) {
        return packageName != null && (packageName.isEmpty()
                || (packageName.length() <= 255 && PACKAGE.matcher(packageName).matches()));
    }

    /** Paquet effectivement visé : le défaut quand la requête n'en dit pas. */
    static String targetPackage(String requested) {
        return requested == null || requested.isEmpty() ? DEFAULT_PACKAGE : requested;
    }
}
