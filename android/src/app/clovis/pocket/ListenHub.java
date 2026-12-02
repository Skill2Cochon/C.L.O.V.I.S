package app.clovis.pocket;

/**
 * Point d'accès statique de l'écoute muette dans le processus de l'app (1.36, lot 3b) : le pilote (créé par
 * {@link WakeService}), le dernier résultat en mémoire vive, les avis d'appel (vus par l'écouteur de notifications :
 * {@link CallNotices}) et le canal vers la page. Tout est volatil ou synchronisé ; rien n'est écrit sur disque.
 */
final class ListenHub {
    /** Rappel vers la page : méthode de {@code window.clovisNative} et son argument JavaScript déjà encodé. */
    interface PageSink {
        void call(String method, String jsArgument);
    }

    static final ListenResults results = new ListenResults();
    /** Actions acceptées (décision confirmée par le serveur), à lancer une seule fois. */
    static final ListenGrants grants = new ListenGrants();
    static volatile ListenDriver driver;
    static volatile PageSink page;
    /** La notification « Clovis écoute en silence » a disparu pendant une écoute (vue par MessageListener). */
    static volatile boolean noticeHidden;
    /** Pastille et sondage d'appel (posé par le pilote) : l'écouteur de notifications le réveille à chaque avis. */
    static volatile ListenCalls calls;
    private static CallNotices notices = CallNotices.none();

    private ListenHub() {
    }

    /** Appelé par {@link MessageListener} : un avis d'appel est apparu ou a changé (métadonnées seulement). */
    static void callNoticePosted(String key, String pkg, long postedMs, boolean ringing) {
        synchronized (ListenHub.class) {
            notices = notices.posted(key, pkg, postedMs, ringing);
        }
        pokeCalls();
    }

    /** Retrait par clé (appelé pour toute notification retirée ou devenue sans appel) : coup d'œil seulement si la table change. */
    static void callNoticeRemoved(String key) {
        boolean changed;
        synchronized (ListenHub.class) {
            CallNotices next = notices.removed(key);
            changed = next != notices;
            notices = next;
        }
        if (changed) {
            pokeCalls();
        }
    }

    /** Écouteur déconnecté : plus rien n'est vu. */
    static void callNoticesCleared() {
        synchronized (ListenHub.class) {
            notices = notices.cleared();
        }
        pokeCalls();
    }

    static synchronized CallNotices callNotices() {
        return notices;
    }

    static synchronized String callPackageName() {
        return notices.callPackage(System.currentTimeMillis(), ListenTuning.CALL_ATTRIB_MS);
    }

    /** Coup d'œil immédiat du sondage d'appel (n'importe quel fil). */
    static void pokeCalls() {
        ListenCalls c = calls;
        if (c != null) {
            c.poke();
        }
    }

    static void toPage(String method, String jsArgument) {
        PageSink sink = page;
        if (sink != null) {
            sink.call(method, jsArgument);
        }
    }
}
