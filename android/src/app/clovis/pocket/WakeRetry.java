package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 1.43 : ce qui suit un refus ou une acceptation de l'étage 2 (lignes S, A et P du fichier de mesure). L'horloge est
 * EN ENTRÉE (chaque méthode reçoit {@code nowMs}) ; les instants restent en mémoire, jamais sur disque ni dans un
 * compteur. Rien ne lit le micro, rien n'est écrit : seules des clés fermées partent vers {@link Counter}.
 * <ul>
 * <li>Un refus suivi d'un autre déclenchement en {@link #FOLLOW_MS} est classé « isolé » (aucun refus dans les
 * {@link #BURST_MS} d'avant) ou « en rafale » ; si ce déclenchement est une acceptation : {@code rej_puis_ok}.</li>
 * <li>{@code rej_geste} : refus suivi d'un geste au micro en {@link #GESTURE_MS}.</li>
 * <li>{@code ok_stop} : acceptation suivie d'un STOP en {@link #STOP_MS} ; {@code ok_fort} / {@code ok_vide}.</li>
 * <li>Épisode « presque » : score dans [seuil - {@link #NEAR_MARGIN}, seuil[ avec un niveau d'au moins
 * {@link #MIN_LEVEL}, compté à sa fin.</li>
 * </ul>
 * Toutes les durées sont inclusives (6000 ms exactement compte).
 */
final class WakeRetry {
    static final long FOLLOW_MS = 6000;
    static final long BURST_MS = 30000;
    static final long GESTURE_MS = 30000;
    static final long STOP_MS = 10000;
    static final long NEAR_RETRY_MS = 10000;
    static final float NEAR_MARGIN = 0.02f;
    static final int MIN_LEVEL = 300;
    private static final int MAX_ENTRIES = 64;

    /** Où partent les comptes : {@code WakeStats} sur le téléphone, un double dans le banc. */
    interface Counter {
        void count(char line, String key);
    }

    private static final class Reject {
        final long at;
        final String levelClass;
        final WakeReject reason;
        boolean resolved;
        boolean gestured;

        Reject(long at, String levelClass, WakeReject reason) {
            this.at = at;
            this.levelClass = levelClass;
            this.reason = reason;
        }
    }

    private static final class Accept {
        final long at;
        boolean stopped;

        Accept(long at) {
            this.at = at;
        }
    }

    private static final class Episode {
        final long end;
        boolean followed;
        boolean gestured;

        Episode(long end) {
            this.end = end;
        }
    }

    private final Counter counter;
    private final List<Reject> rejects = new ArrayList<>();
    private final List<Accept> accepts = new ArrayList<>();
    private final List<Episode> episodes = new ArrayList<>();
    private boolean inEpisode;
    private long episodeStart;
    private long episodeLast;
    private boolean hasPreviousEpisode;
    private long previousEpisodeEnd;

    WakeRetry(Counter counter) {
        this.counter = counter;
    }

    /** Oublie tout (micro fermé, changement de mode) : rien ne se compte à moitié. */
    void reset() {
        rejects.clear();
        accepts.clear();
        episodes.clear();
        inEpisode = false;
        hasPreviousEpisode = false;
    }

    /** À appeler pour chaque bloc de l'étage 1 : suit les épisodes « presque ». */
    void onBlock(long nowMs, float score, float threshold, int level) {
        purge(nowMs);
        boolean near = score >= threshold - NEAR_MARGIN && score < threshold;
        if (inEpisode) {
            if (near) {
                episodeLast = nowMs;
            } else if (score >= threshold) {
                inEpisode = false;
            } else {
                closeEpisode();
            }
        } else if (near && level >= MIN_LEVEL) {
            inEpisode = true;
            episodeStart = nowMs;
            episodeLast = nowMs;
        }
    }

    /** Refus de l'étage 2 à {@code nowMs}, avec le pic de niveau de la fenêtre. */
    void onRejected(long nowMs, WakeReject reason, int level) {
        purge(nowMs);
        onTrigger(nowMs, false);
        add(rejects, new Reject(nowMs, WakeStats.levelClass(level), reason == null ? WakeReject.other() : reason));
    }

    /** Acceptation à {@code nowMs}, avec le pic de niveau de la fenêtre. */
    void onAccepted(long nowMs, int level) {
        purge(nowMs);
        onTrigger(nowMs, true);
        if (WakeStats.levelClass(level).equals("fort")) {
            counter.count('A', "ok_fort");
        }
        add(accepts, new Accept(nowMs));
    }

    /** La commande qui suit l'acceptation est vide. */
    void onEmptyCommand() {
        counter.count('A', "ok_vide");
    }

    /** Geste au micro : bouton micro, widget ou appui long. */
    void onMicGesture(long nowMs) {
        purge(nowMs);
        for (Reject r : rejects) {
            if (!r.gestured && within(r.at, nowMs, GESTURE_MS)) {
                r.gestured = true;
                counter.count('S', "rej_geste");
            }
        }
        for (Episode e : episodes) {
            if (!e.gestured && within(e.end, nowMs, GESTURE_MS)) {
                e.gestured = true;
                counter.count('P', "presque_geste");
            }
        }
    }

    /** STOP, « annule » ou appui long. */
    void onStopGesture(long nowMs) {
        purge(nowMs);
        for (Accept a : accepts) {
            if (!a.stopped && within(a.at, nowMs, STOP_MS)) {
                a.stopped = true;
                counter.count('A', "ok_stop");
            }
        }
    }

    // ---- interne

    /** Un déclenchement de l'étage 1 (refusé ou accepté) : résout les refus en attente et les épisodes récents. */
    private void onTrigger(long nowMs, boolean accepted) {
        for (Episode e : episodes) {
            if (!e.followed && within(e.end, nowMs, NEAR_RETRY_MS)) {
                e.followed = true;
                counter.count('P', "presque_puis_e1");
            }
        }
        for (Reject r : rejects) {
            if (r.resolved) {
                continue;
            }
            r.resolved = true;
            if (!within(r.at, nowMs, FOLLOW_MS)) {
                continue;
            }
            if (accepted) {
                counter.count('S', "rej_puis_ok");
            }
            if (burstBefore(r)) {
                counter.count('S', "rej_rafale");
            } else {
                counter.count('S', "rej_iso");
                counter.count('S', "rej_iso_" + r.levelClass);
                counter.count('S', "iso_" + r.reason.key);
            }
        }
    }

    private boolean burstBefore(Reject target) {
        for (Reject other : rejects) {
            if (other != target && other.at < target.at && target.at - other.at <= BURST_MS) {
                return true;
            }
        }
        return false;
    }

    private void closeEpisode() {
        inEpisode = false;
        counter.count('P', "presque");
        if (hasPreviousEpisode && within(previousEpisodeEnd, episodeStart, NEAR_RETRY_MS)) {
            counter.count('P', "presque_reprise");
        }
        hasPreviousEpisode = true;
        previousEpisodeEnd = episodeLast;
        add(episodes, new Episode(episodeLast));
    }

    private static boolean within(long earlier, long later, long limitMs) {
        return later >= earlier && later - earlier <= limitMs;
    }

    private static <T> void add(List<T> list, T item) {
        list.add(item);
        while (list.size() > MAX_ENTRIES) {
            list.remove(0);
        }
    }

    /** Retire ce qui est trop vieux pour compter encore (ou postérieur à l'horloge : elle a reculé). */
    private void purge(long nowMs) {
        for (Iterator<Reject> it = rejects.iterator(); it.hasNext(); ) {
            long at = it.next().at;
            // 36 s : un refus classé à 6 s de son suivant doit encore voir ses 30 s d'avant
            if (nowMs < at || nowMs - at > BURST_MS + FOLLOW_MS) {
                it.remove();
            }
        }
        for (Iterator<Accept> it = accepts.iterator(); it.hasNext(); ) {
            long at = it.next().at;
            if (nowMs < at || nowMs - at > STOP_MS) {
                it.remove();
            }
        }
        for (Iterator<Episode> it = episodes.iterator(); it.hasNext(); ) {
            long at = it.next().end;
            if (nowMs < at || nowMs - at > GESTURE_MS) {
                it.remove();
            }
        }
    }
}
