package app.clovis.pocket;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Règles pures de l'app pour le topo du matin (1.51) : plage locale d'appel au serveur (07:00 à 12:00), reprise après une
 * pause, rythme de la sauvegarde de position, report de la décision pendant la voix de Clovis, noms de fichiers, purge à
 * 3 copies, vérification d'une copie. Aucune dépendance Android. Banc : {@code TopoGateCheck}.
 */
final class TopoGate {
    static final int RANGE_START_MIN = 7 * 60;
    static final int RANGE_END_MIN = 12 * 60;
    static final int KEEP = 3;
    static final long MAX_BYTES = 40L * 1024 * 1024;
    static final long MIN_BYTES = 100_000L;
    static final long SAVE_EVERY_MS = 5_000L;
    static final long DEFER_MAX_MS = 30_000L;
    static final long CALL_RESUME_MAX_MS = 10L * 60_000L;
    /** 2.18 : délai de pause au-delà duquel le MediaPlayer est libéré (5 min). */
    static final long PAUSE_RELEASE_MS = 5L * 60_000L;
    static final long CLOVIS_RESUME_DELAY_MS = 1_000L;
    static final int CALL_REWIND_S = 3;
    /** 1.71 : attente au plus de la réponse de Clovis dite juste avant la commande (provisoire, à mesurer). */
    static final long REPLY_WAIT_MAX_MS = 4_000L;

    private static final Pattern DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern SHA = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern NAME = Pattern.compile("^topo-(\\d{4}-\\d{2}-\\d{2})\\.mp3$");

    private TopoGate() {
    }

    /** Vrai de 07:00 (inclus) à 12:00 (exclu), heure locale du téléphone. */
    static boolean inRange(int minuteOfDay) {
        return minuteOfDay >= RANGE_START_MIN && minuteOfDay < RANGE_END_MIN;
    }

    private static ZonedDateTime local(long epochMs, int offsetMin) {
        return Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.ofTotalSeconds(offsetMin * 60));
    }

    /** 1.71 : décalage local du téléphone à cet instant, en minutes (sorti de TopoCoordinator). */
    static int localOffsetMin(long epochMs) {
        return TimeZone.getDefault().getOffset(epochMs) / 60_000;
    }

    static int minuteOfDay(long epochMs, int offsetMin) {
        ZonedDateTime t = local(epochMs, offsetMin);
        return t.getHour() * 60 + t.getMinute();
    }

    /** Date locale AAAA-MM-JJ. */
    static String dateOf(long epochMs, int offsetMin) {
        return local(epochMs, offsetMin).toLocalDate().toString();
    }

    /** Reprise reculée de 3 s après un appel de moins de 10 minutes, sinon à la position gardée. */
    static int resumePosition(int positionS, String cause, long pausedMs) {
        int p = Math.max(0, positionS);
        if (TopoPlayState.CAUSE_CALL.equals(cause) && pausedMs < CALL_RESUME_MAX_MS) {
            return Math.max(0, p - CALL_REWIND_S);
        }
        return p;
    }

    /** Causes de pause qui reprennent seules : appel (moins de 10 min), focus rendu, fin d'une voix de Clovis. */
    static boolean autoResumes(String cause, long pausedMs) {
        if (TopoPlayState.CAUSE_CALL.equals(cause)) {
            return pausedMs < CALL_RESUME_MAX_MS;
        }
        return TopoPlayState.CAUSE_FOCUS.equals(cause) || TopoPlayState.CAUSE_CLOVIS.equals(cause);
    }

    static boolean shouldSave(long lastSavedMs, long nowMs) {
        return nowMs - lastSavedMs >= SAVE_EVERY_MS;
    }

    /**
     * La décision attend la fin de la voix de Clovis ET que le micro ne serve plus l'utilisateur (capture de commande ou
     * d'écoute de suite, carte d'accord, fenêtre « parle », micro de la page), 30 s au plus.
     */
    static boolean defer(boolean clovisSpeaking, boolean micBusy, long waitedMs) {
        return (clovisSpeaking || micBusy) && waitedMs < DEFER_MAX_MS;
    }

    /**
     * Une reprise seule (appel fini, focus rendu, fin d'une voix de Clovis) n'a lieu que si le contexte est resté propre :
     * sonnerie normale, pas de Ne pas déranger, volume média non nul, téléphone déverrouillé, pas d'écoute muette, et pour
     * la reprise après Clovis, micro libre.
     */
    static boolean mayAutoResume(String ringer, boolean dnd, boolean volumeZero, boolean locked, boolean listening,
            boolean micBusy) {
        return "normal".equals(ringer) && !dnd && !volumeZero && !locked && !listening && !micBusy;
    }

    /**
     * 1.61 (M2) : reprise seule d'une pause de cause {@code focus} (notification, son bref) ou {@code clovis} (phrase de
     * Clovis) : la lecture tournait déjà dans ce contexte, donc le verrou n'est pas rejugé, et la sonnerie et Ne pas
     * déranger ne comptent que s'ils ont CHANGÉ depuis le départ de la lecture ({@code startRinger}, {@code startDnd}).
     * Toute autre cause (dont {@code appel}) : règle d'avant, {@link #mayAutoResume}.
     */
    static boolean mayAutoResumeAfter(String cause, String startRinger, boolean startDnd, String ringer, boolean dnd,
            boolean volumeZero, boolean locked, boolean listening, boolean micBusy) {
        if (TopoPlayState.CAUSE_FOCUS.equals(cause) || TopoPlayState.CAUSE_CLOVIS.equals(cause)) {
            return ringer != null && ringer.equals(startRinger) && dnd == startDnd && !volumeZero && !listening
                    && !micBusy;
        }
        return mayAutoResume(ringer, dnd, volumeZero, locked, listening, micBusy);
    }

    /** 1.61 (D3) : un départ demandé pendant la voix de Clovis attend sa fin, 30 s au plus ({@link #DEFER_MAX_MS}). */
    static boolean startNow(boolean speaking, long waitedMs) {
        return !defer(speaking, false, waitedMs);
    }

    /**
     * 1.71 : le départ attend que la réponse de Clovis dite juste avant la commande ({@code afterEvent} > 0) soit prise par
     * une voix. Plus d'attente si elle est vue, si la voix parle déjà (la garde {@link #startNow} prend le relais) ou si
     * {@link #REPLY_WAIT_MAX_MS} est atteint (réponse non lue : voix coupée, page fermée).
     */
    static boolean waitForReply(int afterEvent, boolean replySeen, boolean speaking, long waitedMs) {
        return afterEvent > 0 && !replySeen && !speaking && waitedMs < REPLY_WAIT_MAX_MS;
    }

    /**
     * 1.71 : suivi d'un départ qui attend la réponse {@code afterEvent}. {@link #step} rend le délai du prochain essai :
     * {@code tickMs} (réponse pas encore prise), SETTLE = 0 (réponse vue : un seul passage par la file du fil principal,
     * pour que la parole que la voix y a déjà postée soit comptée par {@code isTtsSpeaking}) ou GO = -1 (la garde de voix
     * existante prend le relais). {@link #note} : ligne de journal à écrire après l'appel (numéros et durées, jamais de
     * texte), sinon null.
     */
    static final class ReplyWait {
        static final long SETTLE = 0L, GO = -1L;
        final int afterEvent;
        String note;
        private boolean waitNoted, settled, outcomeNoted;

        ReplyWait(int afterEvent) {
            this.afterEvent = afterEvent;
        }

        long step(boolean replySeen, boolean speaking, long waitedMs, long tickMs) {
            note = null;
            if (waitForReply(afterEvent, replySeen, speaking, waitedMs)) {
                if (!waitNoted) {
                    waitNoted = true;
                    note = "topo : départ attend la réponse " + afterEvent;
                }
                return tickMs;
            }
            if (replySeen && !settled) {
                settled = true;
                return SETTLE;
            }
            if (!outcomeNoted && (replySeen || waitedMs >= REPLY_WAIT_MAX_MS)) {
                outcomeNoted = true;
                note = replySeen ? "topo : départ après la réponse (" + waitedMs + " ms)"
                        : "topo : départ sans réponse vue (" + waitedMs + " ms, plafond)";
            }
            return GO;
        }
    }

    /** 1.61 (D3) : une pause de ces causes devient définitive (cause « voix ») quand la page ou la voix redemande pause. */
    static boolean pauseBecomesFinal(String cause) {
        return TopoPlayState.CAUSE_CLOVIS.equals(cause) || TopoPlayState.CAUSE_FOCUS.equals(cause)
                || TopoPlayState.CAUSE_CALL.equals(cause);
    }

    /** 1.61 (D5) : délais avant le nouvel essai d'un {@code end} ou d'un {@code stop} perdu (essais 1, 2, 3). */
    private static final long[] RETRY_DELAYS_MS = {5_000L, 15_000L, 45_000L};

    /**
     * 1.61 (D5) : délai avant le nouvel essai numéro {@code attempt} (1, 2, 3), ou -1 pour s'arrêter. Nouvel essai
     * seulement si le statut est 0 (exception réseau) ou 5xx ; 2xx, 400, 401, 404 : -1.
     */
    static long retryDelayMs(int attempt, int status) {
        boolean retryable = status == 0 || (status >= 500 && status <= 599);
        if (!retryable || attempt < 1 || attempt > RETRY_DELAYS_MS.length) {
            return -1L;
        }
        return RETRY_DELAYS_MS[attempt - 1];
    }

    /**
     * 1.61 (D5) : « Reprendre » de la page sur un topo fini localement ne rejoue pas : il renvoie {@code end}. Vrai si la
     * commande vient de la page, que l'état local est {@code END} et que c'est le même topo (date et empreinte).
     */
    static boolean pageResumeEnds(String cmdCause, boolean localEnded, boolean sameTopo) {
        return "page".equals(cmdCause) && localEnded && sameTopo;
    }

    static String fileName(String date) {
        return "topo-" + date + ".mp3";
    }

    static boolean validDate(String date) {
        return date != null && DATE.matcher(date).matches();
    }

    static boolean validSha(String sha) {
        return sha != null && SHA.matcher(sha).matches();
    }

    /** Date d'un nom {@code topo-AAAA-MM-JJ.mp3}, sinon null. */
    static String dateOfName(String name) {
        if (name == null) {
            return null;
        }
        Matcher m = NAME.matcher(name);
        return m.matches() ? m.group(1) : null;
    }

    /**
     * Un « none » du serveur qui ne changera plus pour CETTE empreinte : seul « deja_joue ». Tout le reste (déjà proposé,
     * trop tôt, veille, hors délai, réglage coupé) peut changer dans la matinée : sonnerie remise, nouveau topo, réglage
     * rallumé. Le drapeau est en plus attaché à l'empreinte (voir {@code TopoStore}), jamais à la date.
     */
    static boolean finalNone(String reason) {
        return "deja_joue".equals(reason);
    }

    /** Noms à effacer : tout ce qui n'est pas une copie valide, puis les copies au-delà des {@code keep} plus récentes. */
    static List<String> toPurge(List<String> names, int keep) {
        List<String> out = new ArrayList<>();
        List<String> valid = new ArrayList<>();
        for (String name : names) {
            if (dateOfName(name) == null) {
                out.add(name);
            } else {
                valid.add(name);
            }
        }
        Collections.sort(valid, Collections.reverseOrder());
        for (int i = Math.max(0, keep); i < valid.size(); i++) {
            out.add(valid.get(i));
        }
        return out;
    }

    /** Copie reçue : octets et empreinte égaux à ce qui est attendu, taille dans les bornes. */
    static boolean verified(long readBytes, String readSha, long expectedBytes, String expectedSha) {
        return validSha(expectedSha) && expectedSha.equals(readSha) && readBytes == expectedBytes
                && expectedBytes >= MIN_BYTES && expectedBytes <= MAX_BYTES;
    }

    /** 2.18 : libère le MediaPlayer en pause prolongée (>= 5 min) pour ne pas garder de session audio figée. */
    static boolean shouldReleasePaused(long pausedMs) {
        return pausedMs >= PAUSE_RELEASE_MS;
    }
}
