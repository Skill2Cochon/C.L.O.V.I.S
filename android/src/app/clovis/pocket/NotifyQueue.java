package app.clovis.pocket;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * File locale bornée des notifications non transmises (1.48, L3), en mémoire vive seulement (jamais de texte sur disque).
 * 50 éléments au plus : le plus ancien sort quand la file est pleine. Renvoyée au prochain événement de notification ou
 * quand le canal d'attente répond après une erreur. Pur, sans Android.
 */
final class NotifyQueue<T> {
    static final int CAPACITY = 50;

    private final int capacity;
    private final ArrayDeque<T> items = new ArrayDeque<>();

    NotifyQueue() {
        this(CAPACITY);
    }

    NotifyQueue(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    /** Ajoute ; rend le nombre d'éléments perdus (0 ou 1). */
    synchronized int offer(T item) {
        if (item == null) {
            return 0;
        }
        int dropped = 0;
        while (items.size() >= capacity) {
            items.pollFirst();
            dropped++;
        }
        items.addLast(item);
        return dropped;
    }

    /** Vide la file : les éléments, du plus ancien au plus récent. */
    synchronized List<T> drain() {
        List<T> out = new ArrayList<>(items);
        items.clear();
        return out;
    }

    /**
     * Renvoi de la file (du plus ancien au plus récent). Au premier échec à renvoyer, l'élément en cours ET tous ceux
     * qui le suivent retournent dans la file, dans l'ordre : rien n'est perdu. Rend le nombre d'éléments renvoyés.
     */
    static <T> int resend(NotifyQueue<T> queue, java.util.function.ToIntFunction<T> transmit) {
        List<T> pending = queue.drain();
        int sent = 0;
        for (int i = 0; i < pending.size(); i++) {
            if (retryable(transmit.applyAsInt(pending.get(i)))) {
                for (int j = i; j < pending.size(); j++) {
                    queue.offer(pending.get(j));
                }
                break;
            }
            sent++;
        }
        return sent;
    }

    synchronized int size() {
        return items.size();
    }

    /** Un échec vaut un nouvel essai : réseau (statut <= 0), délai, trop de requêtes, panne passagère du serveur. */
    static boolean retryable(int status) {
        return status <= 0 || status == 408 || status == 429 || status == 500 || status == 502 || status == 504;
    }
}
