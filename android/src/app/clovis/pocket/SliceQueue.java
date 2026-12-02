package app.clovis.pocket;

/**
 * File des tranches à transcrire (pure, immuable) : une en calcul, au plus une en attente ; la suivante est jetée et
 * comptée (« N passages non transcrits »). Une tranche en échec compte aussi comme non transcrite.
 */
final class SliceQueue<T> {
    /** Résultat d'une opération : nouvelle file, tranche à lancer (ou null), tranche jetée (ou null). */
    static final class Result<T> {
        final SliceQueue<T> queue;
        final T start;
        final T dropped;

        Result(SliceQueue<T> queue, T start, T dropped) {
            this.queue = queue;
            this.start = start;
            this.dropped = dropped;
        }
    }

    private final T computing;
    private final T waiting;
    private final int lost;

    private SliceQueue(T computing, T waiting, int lost) {
        this.computing = computing;
        this.waiting = waiting;
        this.lost = lost;
    }

    static <T> SliceQueue<T> empty() {
        return new SliceQueue<>(null, null, 0);
    }

    boolean busy() {
        return computing != null;
    }

    int pending() {
        return waiting == null ? 0 : 1;
    }

    /** Tranches jetées ou en échec, à annoncer en fin d'écoute. */
    int untranscribed() {
        return lost;
    }

    Result<T> offer(T slice) {
        if (computing == null) {
            return new Result<>(new SliceQueue<>(slice, null, lost), slice, null);
        }
        if (waiting == null) {
            return new Result<>(new SliceQueue<>(computing, slice, lost), null, null);
        }
        return new Result<>(new SliceQueue<>(computing, waiting, lost + 1), null, slice);
    }

    /** Le calcul de la tranche courante est fini ; la tranche en attente (s'il y en a une) démarre. */
    Result<T> done() {
        return new Result<>(new SliceQueue<>(waiting, null, lost), waiting, null);
    }

    /** Le calcul a échoué : comptée non transcrite, la suivante démarre (aucun secours Vosk). */
    Result<T> failed() {
        return new Result<>(new SliceQueue<>(waiting, null, lost + 1), waiting, null);
    }
}
