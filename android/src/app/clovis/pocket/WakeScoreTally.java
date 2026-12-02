package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 1.57, lot « apprentissage » (cahier notes internes) : COLLECTE en nombres des scores de
 * l'étage 1, triés par verdict de l'étage 2 et par la suite (commande envoyée, vide, STOP, répétition), plus la voie du
 * « hey ». Rien n'est appris, aucun seuil ne bouge. Java pur : aucune horloge (les instants sont en entrée), aucun texte,
 * aucun son, aucun embedding ; deux entrées en mémoire au plus (dernière acceptation, dernier refus), rien sur disque.
 * Clés fermées : les scores sont des valeurs ABSOLUES en millièmes, par cases de 5 ({@link #scoreKey}).
 */
final class WakeScoreTally {
    static final long STOP_MS = WakeRetry.STOP_MS;
    static final long REPEAT_MS = HeyCue.REPEAT_WINDOW_MS;
    /**
     * Une acceptation ne reçoit plus de « commande envoyée » ni de « commande vide » au-delà de ce délai (borne posée par
     * ce lot : un bouton micro, des heures plus tard, ne doit pas être imputé à un vieux réveil).
     */
    static final long PENDING_MS = 180_000;
    static final String PATH_CALL = "appel";
    static final String PATH_LEAD = "avance";
    static final String PATH_SWALLOWED = "avale";
    static final String PATH_OTHER = "autre";

    static final List<String> PATHS = Collections.unmodifiableList(
            Arrays.asList(PATH_CALL, PATH_LEAD, PATH_SWALLOWED, PATH_OTHER));
    static final String LOW_KEY = "lt850";
    static final String HIGH_KEY = "ge930";
    static final int FIRST_MILLI = 850;
    static final int LAST_MILLI = 925;
    static final int STEP_MILLI = 5;

    /** WakeStats en vrai, un double au banc. */
    interface Counter {
        void count(String id, String key);
    }

    private final Counter counter;
    private boolean hasAccept;
    private long acceptAt;
    private float acceptScore;
    private String acceptPath = PATH_OTHER;
    private boolean sent;
    private boolean empty;
    private boolean stopped;
    private boolean doubtful;
    private boolean hasReject;
    private long rejectAt;
    private float rejectScore;

    WakeScoreTally(Counter counter) {
        if (counter == null) {
            throw new IllegalArgumentException("compteur absent");
        }
        this.counter = counter;
    }

    /** Score hors [0, 1] ou NaN : rien n'est compté. {@code cosine} faux (modèle anglais) : rien n'est compté. */
    void onVerdict(long nowMs, boolean cosine, boolean accepted, boolean heyRefused, float stage1Score, String heyPath) {
        if (!cosine || !validScore(stage1Score)) {
            hasAccept = false; // aucune suite ne doit s'attacher à un réveil non compté
            hasReject = false;
            return;
        }
        String key = scoreKey(stage1Score);
        if (!accepted) {
            counter.count("sc_rej", key);
            if (heyRefused) {
                counter.count("sc_rej_hey", key);
            }
            hasReject = true;
            rejectAt = nowMs;
            rejectScore = stage1Score;
            return;
        }
        counter.count("sc_ok", key);
        String path = PATHS.contains(heyPath) ? heyPath : PATH_OTHER;
        counter.count("voie_ok", path);
        if (hasReject && nowMs - rejectAt <= REPEAT_MS) {
            counter.count("sc_rej_puis_ok", scoreKey(rejectScore));
        }
        hasReject = false;
        hasAccept = true;
        acceptAt = nowMs;
        acceptScore = stage1Score;
        acceptPath = path;
        sent = false;
        empty = false;
        stopped = false;
        doubtful = false;
    }

    /** Compte {@code sc_ok_envoye} si une acceptation est en attente (au plus une fois). */
    void onCommandSent(long nowMs) {
        if (!pending(nowMs) || sent) {
            return;
        }
        sent = true;
        counter.count("sc_ok_envoye", scoreKey(acceptScore));
    }

    /** {@code sc_ok_vide} et {@code voie_douteux} (une fois au plus par réveil). */
    void onEmptyCommand(long nowMs) {
        if (!pending(nowMs) || empty || sent) {
            return;
        }
        empty = true;
        counter.count("sc_ok_vide", scoreKey(acceptScore));
        markDoubtful();
    }

    /** {@code sc_ok_stop} et {@code voie_douteux} si le STOP tombe dans {@link #STOP_MS} (inclus) de la dernière acceptation. */
    void onStop(long nowMs) {
        if (!hasAccept || stopped || nowMs < acceptAt || nowMs - acceptAt > STOP_MS) {
            return;
        }
        stopped = true;
        counter.count("sc_ok_stop", scoreKey(acceptScore));
        markDoubtful();
    }

    private boolean pending(long nowMs) {
        return hasAccept && nowMs >= acceptAt && nowMs - acceptAt <= PENDING_MS;
    }

    private void markDoubtful() {
        if (!doubtful) {
            doubtful = true;
            counter.count("voie_douteux", acceptPath);
        }
    }

    private static boolean validScore(float score) {
        return !Float.isNaN(score) && score >= 0f && score <= 1f;
    }

    /** "lt850" | "k850".."k925" | "ge930" ; cases de 5 millièmes, bornes basses incluses. */
    static String scoreKey(float score) {
        double milli = Math.floor((double) score * 1000.0 + 1e-3); // 1e-3 : absorbe l'erreur d'arrondi de float
        if (milli < FIRST_MILLI) {
            return LOW_KEY;
        }
        if (milli >= LAST_MILLI + STEP_MILLI) {
            return HIGH_KEY;
        }
        return "k" + ((int) milli / STEP_MILLI) * STEP_MILLI;
    }

    /** Toutes les clés d'un id {@code sc_*} dans l'ordre d'écriture (lt850, k850..k925, ge930). */
    static List<String> scoreKeys() {
        List<String> out = new ArrayList<>();
        out.add(LOW_KEY);
        for (int m = FIRST_MILLI; m <= LAST_MILLI; m += STEP_MILLI) {
            out.add("k" + m);
        }
        out.add(HIGH_KEY);
        return Collections.unmodifiableList(out);
    }

    /** Voie du « hey » ; rapport nul : {@code autre}. */
    static String pathOf(PhraseRule.Report report) {
        if (report == null) {
            return PATH_OTHER;
        }
        if (report.nameIndex >= 1) {
            return PATH_CALL;
        }
        if (report.cue != null && HeyCue.heyBeforeName(report.cue)) {
            return PATH_LEAD;
        }
        return report.heyHeard ? PATH_SWALLOWED : PATH_OTHER;
    }
}
