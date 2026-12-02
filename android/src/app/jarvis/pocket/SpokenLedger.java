package app.jarvis.pocket;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Registre des réponses serveur déjà prises en charge par une voix (page ou service d'éveil, même processus).
 * La première voix qui réclame un identifiant d'événement le lit ; l'autre se tait. Mémoire bornée.
 * Un identifiant null ou vide n'est pas dédoublonnable : claim renvoie true à chaque fois.
 */
final class SpokenLedger {
    static final int MAX_IDS = 200;

    private static final Set<String> seen = new HashSet<>();
    private static final ArrayDeque<String> order = new ArrayDeque<>();
    private static int maxServerLastId = -1;

    private SpokenLedger() {
    }

    static synchronized boolean claim(String eventId) {
        if (eventId == null || eventId.isEmpty()) {
            return true;
        }
        if (!seen.add(eventId)) {
            return false;
        }
        order.addLast(eventId);
        while (order.size() > MAX_IDS) {
            seen.remove(order.removeFirst());
        }
        return true;
    }

    /**
     * 1.71 : vrai si cette réponse a déjà été prise par une voix (page ou service). Lecture seule : ne réclame rien. Même
     * format que {@link #claim} : numéro décimal de l'événement du serveur. Null ou vide : jamais vu.
     */
    static synchronized boolean seen(String eventId) {
        return eventId != null && !eventId.isEmpty() && seen.contains(eventId);
    }

    /**
     * Rapport d'un lecteur (page ou service) qui ne vide JAMAIS le registre. Deux lecteurs indépendants (la page par le pont
     * JS, le service par ses fils) rapportent le dernier identifiant : une valeur plus petite que le maximum peut être une
     * réponse en retard (page ralentie en arrière-plan qui reprend à l'appui long), pas un redémarrage. La vider ici
     * laissait la page relire, « en direct », une réponse déjà dite. Renvoie vrai quand la valeur baisse : l'appelant
     * relit alors {@code last_id} directement au serveur et passe la valeur fraîche à {@link #noteServerLastId}.
     */
    static synchronized boolean reportServerLastId(int lastId) {
        if (lastId < maxServerLastId) {
            return true;
        }
        maxServerLastId = lastId;
        return false;
    }

    /**
     * Dernier identifiant lu À L'INSTANT au serveur (lecture fraîche). Les identifiants repartent à 1 quand le serveur
     * redémarre : si cette valeur est inférieure au plus grand déjà vu, le registre est périmé et on le vide.
     */
    static synchronized void noteServerLastId(int lastId) {
        if (lastId < maxServerLastId) {
            seen.clear();
            order.clear();
        }
        maxServerLastId = lastId;
    }

    /** Pour les bancs d'essai. */
    static synchronized void clear() {
        seen.clear();
        order.clear();
        maxServerLastId = -1;
    }

    static synchronized int size() {
        return seen.size();
    }
}
