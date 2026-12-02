package app.jarvis.pocket;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Règles pures de l'écouteur de notifications (cahier 1.15 §5.1 et décision 3) : quelles notifications comptent, et
 * comment reconnaître une ligne écrite par l'utilisateur. Aucune dépendance Android : le même code sert sur le téléphone et au banc.
 * La liste des applis surveillées vient du serveur (champ {@code apps} de {@code /api/copilot/pending}) ; avant la première
 * réponse, ou avec un ancien serveur, la liste intégrée de secours s'applique.
 */
final class MessageRules {
    /** Défaut de {@code copilot_apps} (§2.1), liste de secours. */
    static final List<String> DEFAULT_APPS = List.of("com.whatsapp", "com.whatsapp.w4b",
            "com.google.android.apps.messaging", "org.telegram.messenger", "org.thoughtcrime.securesms",
            "com.facebook.orca", "com.instagram.android", "com.google.android.gm");
    /** Paquets d'appels : seul {@code {"event": "call"}} part, le serveur lit le journal d'appels. */
    static final Set<String> CALL_PACKAGES = Set.of("com.google.android.dialer", "com.android.server.telecom");

    /** Ce qu'il faut faire d'une notification postée. */
    enum Kind { IGNORE, MESSAGE, CALL }

    private static volatile Set<String> watched = NotifLevels.defaults().apps();
    private static volatile NotifLevels levels = NotifLevels.defaults();
    /** Vrai dès que le canal d'attente a donné des niveaux : l'ancienne liste {@code apps} ne les écrase plus. */
    private static volatile boolean levelsFromWait;

    private MessageRules() {
    }

    /** Remplace la liste surveillée (copie immuable) ; liste vide ou nulle : rien ne change. */
    static void setWatched(Collection<String> apps) {
        if (!levelsFromWait && apps != null && !apps.isEmpty()) {
            watched = Set.copyOf(apps);
        }
    }

    /**
     * 1.48 (L1) : niveaux par application reçus du canal d'attente. Un paquet de niveau {@code ignore} n'est jamais envoyé
     * (aucun réseau, aucun réveil) ; l'événement d'appel ne part que si le composeur n'est pas ignoré. Liste vide ou nulle :
     * liste de secours (les 10 paquets par défaut).
     */
    static void setLevels(NotifLevels fresh) {
        NotifLevels next = fresh == null ? NotifLevels.defaults() : fresh;
        levels = next;
        watched = next.apps();
        levelsFromWait = true;
    }

    static NotifLevels levels() {
        return levels;
    }

    static Set<String> watched() {
        return watched;
    }

    static boolean isWatched(String pkg) {
        return pkg != null && watched.contains(pkg);
    }

    /**
     * Ordre (décision 3) : l'app Jarvis et les paquets non surveillés sont écartés AVANT toute lecture des extras ; puis
     * résumé de groupe et notification permanente. L'exception « appel » ne vaut que pour le composeur, hors notification
     * permanente (appel manqué, messagerie vocale) : un appel entrant en cours est ONGOING et se tait.
     */
    static Kind classify(String pkg, boolean fromJarvis, boolean groupSummary, boolean ongoing,
                         Collection<String> watchedApps) {
        if (pkg == null || fromJarvis) {
            return Kind.IGNORE;
        }
        if (CALL_PACKAGES.contains(pkg)) {
            return ongoing ? Kind.IGNORE : Kind.CALL;
        }
        if (!watchedApps.contains(pkg) || groupSummary || ongoing) {
            return Kind.IGNORE;
        }
        return Kind.MESSAGE;
    }

    static Kind classify(String pkg, boolean fromJarvis, boolean groupSummary, boolean ongoing) {
        if (pkg != null && CALL_PACKAGES.contains(pkg) && !levels.callsEnabled()) {
            return Kind.IGNORE;          // 1.48 : composeur ignoré = aucun événement d'appel envoyé
        }
        return classify(pkg, fromJarvis, groupSummary, ongoing, watched);
    }

    /**
     * Une ligne est de l'utilisateur si son Bundle n'a ni {@code sender} ni {@code sender_person}, ou si le nom de
     * {@code sender_person} égale celui de {@code EXTRA_MESSAGING_PERSON}.
     */
    static boolean isSelfLine(boolean hasSender, boolean hasSenderPerson, String senderPersonName, String selfName) {
        if (!hasSender && !hasSenderPerson) {
            return true;
        }
        return hasSenderPerson && senderPersonName != null && selfName != null && senderPersonName.equals(selfName);
    }
}
