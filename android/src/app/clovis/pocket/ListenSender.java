package app.clovis.pocket;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * File d'envoi des textes d'écoute vers le serveur (java pur, SANS fil ni attente : un nouvel essai est une échéance
 * relue à chaque étape, jamais un sommeil). Une requête au plus par {@link #pump}. Réseau coupé ou erreur 5xx : jusqu'à
 * 3 essais en tout (attentes de 1 s puis 3 s), puis {@link Kind#ABANDON}. Non thread-safe : utilisée par le seul pilote.
 * Le texte vit ici le temps de l'envoi ; il n'est jamais journalisé.
 */
final class ListenSender {
    static final int MAX_QUEUE = 8;
    static final long[] RETRY_DELAYS_MS = {1000L, 3000L};

    /** Ce qui s'est passé à cette étape. */
    enum Kind { IDLE, SENT, DROPPED, LOST, CLOSED, ABANDON }

    /** Un texte à envoyer. */
    static final class Out {
        final String source;
        final int seq;
        final long tMs;
        final String hearing;
        final String text;
        int tries;
        long dueMs;

        Out(String source, int seq, long tMs, String hearing, String text) {
            this.source = source;
            this.seq = seq;
            this.tMs = tMs;
            this.hearing = hearing;
            this.text = text;
        }
    }

    private final Deque<Out> queue = new ArrayDeque<>();
    private Out last;
    private int overflow;

    /** Faux (et compté) si la file est pleine : le texte est perdu. */
    boolean offer(Out out) {
        if (queue.size() >= MAX_QUEUE) {
            overflow++;
            return false;
        }
        queue.add(out);
        return true;
    }

    boolean isEmpty() {
        return queue.isEmpty();
    }

    int size() {
        return queue.size();
    }

    int overflow() {
        return overflow;
    }

    /** Le texte traité par le dernier {@link #pump} qui n'a pas rendu IDLE. */
    Out last() {
        return last;
    }

    void clear() {
        queue.clear();
    }

    Kind pump(ListenPorts.Server server, String session, long now) {
        Out head = queue.peek();
        if (head == null || now < head.dueMs) {
            return Kind.IDLE;
        }
        ListenPorts.Reply reply = server.text(session, head.seq, head.tMs, head.source, head.hearing, head.text);
        int status = reply.status;
        if (status == 200) {
            return done(head, Kind.SENT);
        }
        if (status == 400) {
            return done(head, Kind.DROPPED);
        }
        if (status == 403 || status == 404) {
            return done(head, Kind.LOST);
        }
        if (status == 409) {
            return done(head, Kind.CLOSED);
        }
        if (status == 0 || status >= 500) {
            head.tries++;
            if (head.tries > RETRY_DELAYS_MS.length) {
                return done(head, Kind.ABANDON);
            }
            head.dueMs = now + RETRY_DELAYS_MS[head.tries - 1];
            return Kind.IDLE;
        }
        return done(head, Kind.ABANDON);
    }

    private Kind done(Out head, Kind kind) {
        queue.poll();
        last = head;
        return kind;
    }
}
