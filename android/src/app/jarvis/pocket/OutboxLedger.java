package app.jarvis.pocket;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Registre des tâches de la boîte d'envoi déjà traitées (spec 1.17 §1, anti-double envoi) : 100 identifiants au plus,
 * les plus anciens oubliés ; un nouveau {@code boot} du serveur (ids repartis de 1) vide le registre. Pur, sans Android
 * (banc {@code OutboxLedgerCheck}). Instance : une par {@link OutboxWatcher}.
 */
final class OutboxLedger {
    static final int CAPACITY = 100;

    private final ArrayDeque<String> order = new ArrayDeque<>();
    private final Set<String> seen = new HashSet<>();
    private String boot = "";

    /** Vrai une seule fois par (boot, id) : l'appelant peut traiter la tâche. Id vide ou nul : refusé. */
    synchronized boolean claim(String serverBoot, String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        String b = serverBoot == null ? "" : serverBoot;
        if (!b.equals(boot)) {
            boot = b;
            order.clear();
            seen.clear();
        }
        if (seen.contains(id)) {
            return false;
        }
        seen.add(id);
        order.addLast(id);
        while (order.size() > CAPACITY) {
            seen.remove(order.removeFirst());
        }
        return true;
    }

    synchronized int size() {
        return order.size();
    }
}
