package app.jarvis.pocket;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Actions ACCEPTÉES de l'écoute muette (1.36, lot 3b) : le pilote en pose une quand le serveur a confirmé « Accepter »
 * pour (séance, index) ; la page la lance une seule fois par {@code runListenAction(séance, index)}. Sans décision
 * confirmée, rien ne se lance : un script de la page ne peut pas fabriquer une action. Java pur, en mémoire vive,
 * bornée (les plus anciennes sont jetées), effacée par « Tout effacer ».
 */
final class ListenGrants {
    static final int MAX = 16;

    private final Map<String, ListenAction> granted = new LinkedHashMap<>();

    private static String key(String session, int index) {
        return (session == null ? "" : session) + "#" + index;
    }

    synchronized void grant(String session, int index, ListenAction action) {
        if (action == null || session == null || session.isEmpty() || index < 0) {
            return;
        }
        String k = key(session, index);
        granted.remove(k);
        granted.put(k, action);
        while (granted.size() > MAX) {
            granted.remove(granted.keySet().iterator().next());
        }
    }

    /** Rend l'action accordée et la retire (usage unique) ; null si aucune décision confirmée. */
    synchronized ListenAction take(String session, int index) {
        return granted.remove(key(session, index));
    }

    synchronized void clear() {
        granted.clear();
    }

    synchronized int size() {
        return granted.size();
    }
}
