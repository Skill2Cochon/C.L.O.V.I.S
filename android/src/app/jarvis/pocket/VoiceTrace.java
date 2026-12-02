package app.jarvis.pocket;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Trace légère des durées de la voix (1.28), toujours active : délai entre la commande transmise et la demande de parole,
 * délai jusqu'au premier son, durée de la parole. Classe pure (aucune dépendance Android), testée par
 * {@code VoiceTraceCheck}. Les lignes ne portent que des nombres et des mots fixes, jamais de texte dit ou entendu.
 */
final class VoiceTrace {
    static final String TAG = "JarvisWake";
    static final String VOICE_PAGE = "page", VOICE_SERVICE = "service";
    /** Une demande de parole plus de 120 s après la commande n'y est plus rattachée. */
    static final long LINK_MS = 120000;
    private static final String NO_NUMBER = "-";

    /** État d'une voix : demande en cours. */
    private static final class Pending {
        final String number;
        final long requestedAt;
        final boolean engineReady;
        long startedAt = -1;

        Pending(String number, long requestedAt, boolean engineReady) {
            this.number = number;
            this.requestedAt = requestedAt;
            this.engineReady = engineReady;
        }
    }

    private final Map<String, Pending> voices = new HashMap<>();
    private int n;
    private long commandAt;
    private boolean commandPending;
    private boolean commandLinked;

    /** Commande transmise (page ou exécution sans interface). */
    synchronized void onCommandSent(long at) {
        n++;
        commandAt = at;
        commandPending = true;
        commandLinked = true;
    }

    /**
     * La dernière commande n'attend plus de parole (arrêt, nouvelle capture) : une parole suivante n'y est plus
     * rattachée, ni par la ligne 1 ni par son numéro. Les paroles déjà demandées gardent leur numéro.
     */
    synchronized void forgetCommand() {
        commandPending = false;
        commandLinked = false;
    }

    /** Demande de parole ; rend la ligne 1 (une fois par commande) ou null. */
    synchronized String onSpeakRequested(String voice, long at, boolean engineReady) {
        if (!known(voice)) {
            return null;
        }
        boolean linked = n > 0 && commandLinked && at - commandAt <= LINK_MS;
        String line = null;
        String number = linked ? String.valueOf(n) : NO_NUMBER;
        if (linked && commandPending) {
            commandPending = false;
            line = String.format(Locale.ROOT, "trace n° %s : parole demandée %d ms après la commande (voix %s)", number,
                    positive(at - commandAt), voice);
        }
        voices.put(voice, new Pending(number, at, engineReady));
        return line;
    }

    /** Premier son de la demande en cours ; rend la ligne 2 (une fois par demande) ou null. */
    synchronized String onFirstSound(String voice, long at) {
        Pending p = known(voice) ? voices.get(voice) : null;
        if (p == null || p.startedAt >= 0) {
            return null;
        }
        p.startedAt = at;
        return String.format(Locale.ROOT, "trace n° %s : premier son %d ms après la demande de parole (voix %s, moteur prêt %s)",
                p.number, positive(at - p.requestedAt), voice, p.engineReady ? "oui" : "non");
    }

    /** Fin naturelle de la parole ; rend la ligne 3 (si un premier son a été vu) ou null. */
    synchronized String onSpeechDone(String voice, long at, int pieces) {
        Pending p = known(voice) ? voices.get(voice) : null;
        if (p == null || p.startedAt < 0) {
            return null;
        }
        voices.remove(voice);
        return String.format(Locale.ROOT, "trace n° %s : parole %d ms (voix %s, %d %s)", p.number,
                positive(at - p.startedAt), voice, pieces, pieces == 1 ? "morceau" : "morceaux");
    }

    /** Parole coupée ou en échec : la demande est oubliée, aucune ligne. */
    synchronized void onSpeechCut(String voice) {
        if (known(voice)) {
            voices.remove(voice);
        }
    }

    private static boolean known(String voice) {
        return VOICE_PAGE.equals(voice) || VOICE_SERVICE.equals(voice);
    }

    private static long positive(long ms) {
        return Math.max(0, ms);
    }
}
