package app.clovis.pocket;

/**
 * Un seul détenteur du micro (1.48, lot A), Java pur. Propriétaires : la veille du mot d'éveil (STANDBY, implicite : elle
 * n'y prend pas de jeton, son fil est arrêté par le client quand on la préempte), la séance d'écoute ou la mesure adb
 * (LISTEN), le micro court de la fenêtre « parle » (PARLE, lot B) et les apprentissages (ENROLL, non branchés au lot A).
 * Un jeton par génération : rendre un jeton périmé est sans effet. Toutes les méthodes sont synchronisées (tout fil).
 */
final class MicArbiter {
    enum Owner { FREE, STANDBY, LISTEN, PROBE, PARLE, ENROLL }

    enum Kind { GRANTED, PREEMPT, REFUSED }

    /** Réponse à une demande : accordée, accordée en prenant la place de {@code preempted}, ou refusée. */
    static final class Grant {
        final Kind kind;
        final Owner preempted;
        final long token;

        Grant(Kind kind, Owner preempted, long token) {
            this.kind = kind;
            this.preempted = preempted;
            this.token = token;
        }

        boolean granted() {
            return kind != Kind.REFUSED;
        }
    }

    private Owner holder = Owner.FREE;
    private long token;
    private long nextToken = 1;

    /**
     * Demande du micro. LISTEN prend la place de STANDBY et de PARLE, et d'un LISTEN précédent (rentrant : un jeton
     * oublié ne bloque jamais l'écoute) ; il est refusé si PROBE ou ENROLL tient le micro. PARLE n'est accordé que micro
     * libre. PROBE et ENROLL prennent la place de STANDBY seulement. STANDBY n'est accordé que micro libre ou à lui-même.
     */
    synchronized Grant request(Owner who) {
        if (who == null || who == Owner.FREE) {
            return new Grant(Kind.REFUSED, Owner.FREE, 0);
        }
        Owner current = holder;
        if (!admits(who, current)) {
            return new Grant(Kind.REFUSED, current, 0);
        }
        holder = who;
        token = nextToken++;
        boolean preempts = current != Owner.FREE && current != who;
        return new Grant(preempts ? Kind.PREEMPT : Kind.GRANTED, preempts ? current : Owner.FREE, token);
    }

    private static boolean admits(Owner who, Owner current) {
        switch (who) {
            case LISTEN:
                return current != Owner.PROBE && current != Owner.ENROLL;
            case PARLE:
                return current == Owner.FREE;
            case PROBE:
            case ENROLL:
                return current == Owner.FREE || current == Owner.STANDBY;
            case STANDBY:
                return current == Owner.FREE || current == Owner.STANDBY;
            default:
                return false;
        }
    }

    /** Rend le micro ; vrai seulement si ce jeton était le jeton courant de {@code who} (le micro redevient libre). */
    synchronized boolean release(Owner who, long given) {
        if (who == null || holder != who || given != token || given == 0) {
            return false;
        }
        holder = Owner.FREE;
        token = 0;
        return true;
    }

    /** Ce jeton est-il toujours le jeton courant de {@code who} (pas préempté, pas rendu) ? Le micro court le relit à chaque bloc. */
    synchronized boolean holds(Owner who, long given) {
        return who != null && holder == who && given == token && given != 0;
    }

    synchronized Owner holder() {
        return holder;
    }

    /** La veille ne doit pas reprendre : un autre que STANDBY tient le micro. */
    synchronized boolean blocksStandby() {
        return holder != Owner.FREE && holder != Owner.STANDBY;
    }
}
