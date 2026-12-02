package app.clovis.pocket;

import android.os.SystemClock;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

/**
 * Décisions sur les propositions d'une écoute (1.36, lot 3b) : Accepter ou Ignorer, par le fil d'E/S (jamais le fil du
 * micro). Le serveur confirme d'abord ; seule une acceptation confirmée accorde l'action ({@link ListenGrants}). Aucun
 * texte entendu dans un message : phrases fixes seulement.
 *
 * <p>1.46 : un rappel accepté trop tard revient avec {@code notice} (« Délai déjà passé. ») et SANS action : la phrase
 * est montrée sur le canal muet à la place de « fait », rien n'est accordé ni lancé. Chaque décision envoyée écrit
 * l'étape DECISION de {@link ListenTrace} (rang, choix, type, secondes : jamais un titre ni la phrase).
 */
final class ListenDecider {
    static final String MSG_STALE = ListenAction.Decided.MSG_STALE;
    static final String MSG_RETRY = ListenAction.Decided.MSG_RETRY;
    static final String MSG_BAD_ACTION = ListenAction.Decided.MSG_BAD_ACTION;

    static final class Outcome {
        final boolean ok;
        final ListenAction action;
        final String error;
        final Map<String, Object> raw;
        /** Phrase du serveur à montrer à la place de « fait » (délai déjà passé) ; alors {@link #action} est nulle. */
        final String notice;

        Outcome(boolean ok, ListenAction action, String error) {
            this(ok, action, error, java.util.Collections.<String, Object>emptyMap());
        }

        Outcome(boolean ok, ListenAction action, String error, Map<String, Object> raw) {
            this(ok, action, error, raw, "");
        }

        /** Ce que {@link ListenAction.Decided} (pur, testé sur PC) a lu de la réponse du serveur. */
        Outcome(ListenAction.Decided decided) {
            this(decided.ok, decided.action, decided.error, decided.raw, decided.notice);
        }

        private Outcome(boolean ok, ListenAction action, String error, Map<String, Object> raw, String notice) {
            this.ok = ok;
            this.action = action;
            this.error = error == null ? "" : error;
            this.raw = raw;
            this.notice = notice == null ? "" : notice;
        }
    }

    interface Callback {
        void done(Outcome outcome);
    }

    private final ListenHttp http;
    private final ListenNotifier notifier;
    private final ExecutorService io;

    ListenDecider(ListenHttp http, ListenNotifier notifier, ExecutorService io) {
        this.http = http;
        this.notifier = notifier;
        this.io = io;
    }

    /** Décide une proposition. Réseau sur le fil d'E/S ; le rappel dit quoi lancer. */
    void decide(String session, int index, boolean accepted, Callback cb) {
        decide(session, index, accepted, false, cb);
    }

    /** 1.48 (L5) : {@code auto} vrai pour une action d'office (jamais le bouton de l'utilisateur). */
    void decide(String session, int index, boolean accepted, boolean auto, Callback cb) {
        try {
            io.execute(() -> cb.done(decideNow(session, index, accepted, auto)));
        } catch (RejectedExecutionException e) {
            cb.done(new Outcome(false, null, MSG_RETRY));
        }
    }

    private Outcome decideNow(String session, int index, boolean accepted, boolean auto) {
        if (!ListenHub.results.claim(session, index)) {
            return new Outcome(false, null, MSG_STALE);
        }
        ListenPorts.Reply r = http.decide(session, index, accepted, auto);
        Outcome outcome = new Outcome(ListenAction.Decided.settle(r, session, index, accepted, ListenHub.grants,
                ListenTrace.shared(), SystemClock.elapsedRealtime()));
        if (r.status != 200) {
            ListenHub.results.release(index);
            return outcome;
        }
        if (ListenHub.results.allDecided()) {
            ListenHub.results.clear();
            notifier.cancel(ListenNotifier.ID_RESULT);
        }
        if (!outcome.notice.isEmpty()) {
            notifier.message(outcome.notice);      // « Délai déjà passé. » : dit à la place de « fait », rien n'est lancé
        }
        return outcome;
    }

    void ignore(String session, int index) {
        decide(session == null ? "" : session, index, false, o -> { });
    }
    void ignoreAll(String session) {
        String s = session == null ? "" : session;
        for (int i = 0; i < ListenHub.results.proposals(); i++) {
            decide(s, i, false, o -> { });
        }
    }
}
