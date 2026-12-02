package app.clovis.pocket;

import java.util.ArrayDeque;

/**
 * File bornée de blocs audio entre le fil du micro (qui ne fait que lire et poser) et le fil de la boucle d'écoute (1.36,
 * lot 3b). Java pur. Quand elle est pleine, le bloc le plus ancien est jeté et compté : le fil du micro n'attend jamais.
 * Le bloc posé est copié (le fil du micro réutilise son tampon). Aucun contenu n'est journalisé : seulement des nombres.
 */
final class ListenBlockQueue {
    private final int capacity;
    private final ArrayDeque<short[]> blocks = new ArrayDeque<>();
    private int dropped;

    ListenBlockQueue(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacité");
        }
        this.capacity = capacity;
    }

    /** Pose une copie du bloc ; jamais bloquant. Vrai si rien n'a été jeté. */
    synchronized boolean offer(short[] block) {
        if (block == null) {
            return true;
        }
        boolean full = blocks.size() >= capacity;
        if (full) {
            blocks.pollFirst();
            dropped++;
        }
        blocks.addLast(block.clone());
        notifyAll();
        return !full;
    }

    /** Prend le plus ancien bloc, en attendant au plus {@code timeoutMs} ; null si rien n'est arrivé. */
    synchronized short[] poll(long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (blocks.isEmpty()) {
            long left = (deadline - System.nanoTime()) / 1_000_000L;
            if (left <= 0) {
                return null;
            }
            wait(left);
        }
        return blocks.pollFirst();
    }

    synchronized int size() {
        return blocks.size();
    }

    /** Blocs jetés depuis le début (file pleine). */
    synchronized int dropped() {
        return dropped;
    }

    synchronized void clear() {
        blocks.clear();
    }
}
