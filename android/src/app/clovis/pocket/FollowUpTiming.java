package app.clovis.pocket;

import java.util.Locale;

/**
 * Chronologie d'une écoute de suite (1.27). Classe pure, sans Android : les instants sont des {@code elapsedRealtime}
 * passés en paramètre. Sert au journal (« micro prêt N ms après la fin de la parole ») et à la fenêtre du bip : les blocs
 * où le bip peut s'entendre ne comptent jamais comme de la parole (même règle que PresenceWindow.IGNORE_AFTER_BEEP_MS).
 */
final class FollowUpTiming {
    static final String PATH_PAGE = "page";
    static final String PATH_SERVICE = "service";
    /** Au-delà, la dernière fin de parole connue ne concerne plus cette écoute : délai « inconnu ». */
    static final long STALE_MS = 60000;
    /** Valeur rendue par {@link #beepGraceMs} quand le bip n'a pas joué : la capture garde son délai habituel. */
    static final long DEFAULT_GRACE = -1;

    private static final long NONE = -1;

    private long speechEndAt = NONE;
    private String path = "";

    /** Fin de la parole de Clovis (rappel de fin du moteur de synthèse), et voix qui parlait. */
    synchronized void onSpeechEnd(long at, String voicePath) {
        speechEndAt = at;
        path = voicePath == null ? "" : voicePath;
    }

    synchronized long speechEndAt() {
        return speechEndAt;
    }

    synchronized String path() {
        return path;
    }

    /** Ligne de journal de l'instant présent (nombres et étiquettes seulement). */
    synchronized String line(long keptFrom, long micOpenedAt) {
        return line(speechEndAt, path, keptFrom, micOpenedAt);
    }

    /**
     * Premier échantillon gardé : la fin de la dernière lecture (tout ce qui a été lu avant est jeté ou a servi au mot
     * d'éveil), ou l'ouverture du micro si rien n'a encore été lu.
     */
    static long keptFrom(long micOpenedAt, long lastReadEndAt) {
        return lastReadEndAt > 0 ? Math.max(micOpenedAt, lastReadEndAt) : micOpenedAt;
    }

    /** « écoute de suite : micro prêt N ms après la fin de la parole (chemin page, micro déjà ouvert oui) ». */
    static String line(long speechEndAt, String path, long keptFrom, long micOpenedAt) {
        String where = path == null || path.isEmpty() ? "?" : path;
        if (speechEndAt < 0 || keptFrom - speechEndAt > STALE_MS) {
            return "écoute de suite : micro prêt (fin de la parole inconnue, chemin " + where + ")";
        }
        boolean open = micOpenedAt > 0 && micOpenedAt <= speechEndAt;
        return String.format(Locale.ROOT, "écoute de suite : micro prêt %d ms après la fin de la parole (chemin %s, micro déjà ouvert %s)",
                keptFrom - speechEndAt, where, open ? "oui" : "non");
    }

    /**
     * Délai entre la fin de la parole de Clovis et le bip de la fenêtre « parle » (1.32), en ms ; -1 si la fin de la parole
     * est inconnue, postérieure au bip ou plus vieille que {@link #STALE_MS}.
     */
    static long beepDelayMs(long beepAt, long speechEndAt) {
        if (beepAt < 0 || speechEndAt < 0 || beepAt < speechEndAt || beepAt - speechEndAt > STALE_MS) {
            return -1;
        }
        return beepAt - speechEndAt;
    }

    /** « fenêtre « parle » : bip N ms après la fin de la parole (micro déjà ouvert oui) » : nombres et étiquettes seulement. */
    static String beepLine(long beepAt, long speechEndAt, long micOpenedAt) {
        long delay = beepDelayMs(beepAt, speechEndAt);
        if (delay < 0) {
            return "fenêtre « parle » : bip joué (fin de la parole inconnue)";
        }
        boolean open = micOpenedAt > 0 && micOpenedAt <= speechEndAt;
        return String.format(Locale.ROOT, "fenêtre « parle » : bip %d ms après la fin de la parole (micro déjà ouvert %s)",
                delay, open ? "oui" : "non");
    }

    /**
     * Audio jeté au début de l'écoute de suite (1.27 bis) : tout ce qui précède « fin de la parole + {@link #TAIL_SKIP_MS} »
     * (la voix sort du haut-parleur un peu après le rappel de fin du moteur, et l'écho suit). Rend le nombre de ms à lire
     * et jeter à partir de {@code keptFrom} ; 0 si la fin de la parole est inconnue ou trop ancienne.
     */
    static long skipMs(long keptFrom, long speechEndAt) {
        if (speechEndAt < 0 || keptFrom - speechEndAt > STALE_MS) {
            return 0;
        }
        return Math.max(0, speechEndAt + TAIL_SKIP_MS - keptFrom);
    }

    /** Fin de la voix de Clovis encore audible après le rappel de fin (haut-parleur + écho) ; reste sous les 150 ms visés. */
    static final long TAIL_SKIP_MS = 120;
    /** Fenêtre du bip, au moins aussi longue que le délai fixe des autres captures (400 ms après son début). */
    static final long BEEP_MIN_GRACE_MS = 400;

    /**
     * Durée, comptée dans le flux capturé à partir de {@code keptFrom}, pendant laquelle aucun bloc ne compte comme de la
     * parole : jusqu'à « début du bip + max(400, bip + 150 ms d'écho) ». {@code beepAt} < 0 (bip impossible) :
     * {@link #DEFAULT_GRACE}.
     */
    static long beepGraceMs(long beepAt, long keptFrom, long beepMs) {
        if (beepAt < 0) {
            return DEFAULT_GRACE;
        }
        long window = Math.max(BEEP_MIN_GRACE_MS, beepMs + PresenceWindow.IGNORE_AFTER_BEEP_MS);
        return Math.max(0, beepAt + window - keptFrom);
    }

    /**
     * Écoute de suite (graceMs ≥ 0) : un « oui » très court dit pendant la fenêtre du bip n'est jamais vu au niveau
     * sonore ; s'il a déjà donné des mots (fin d'énoncé de Vosk), il compte comme de la parole, une seule fois.
     */
    static boolean wordsCountAsSpeech(long graceMs, boolean speechSoFar, boolean wordsHeard) {
        return graceMs >= 0 && !speechSoFar && wordsHeard;
    }

    /** Le bloc qui finit à {@code elapsedMs} commence-t-il après la fenêtre du bip (aucun échantillon du bip dedans) ? */
    static boolean pastBeep(long elapsedMs, long chunkMs, long graceMs) {
        return elapsedMs - chunkMs >= graceMs;
    }
}
