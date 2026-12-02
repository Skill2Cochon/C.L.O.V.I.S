package app.clovis.pocket;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Le mot d'éveil écouté pendant la parole de Clovis (1.66, cahier 6.2). Classe pure (sans Android) : les décisions et le
 * petit état partagé entre le fil de la voix et le fil du micro.
 *
 * <p>Gardes contre l'auto-réveil par la voix de Clovis : (1) pas d'écoute pendant une phrase qui contient le nom choisi
 * ({@link WakePhrase#match}) ; (2) pas d'écoute sans annuleur d'écho NI empreinte de voix. Une coupure suivie d'une commande
 * vide est comptée « douteuse ». Journal : classes fixes seulement, jamais de texte entendu ni dit.
 */
final class BargeIn {
    static final String WHY_NAME = "nom dans la phrase";
    static final String WHY_NO_ECHO = "ni écho ni empreinte";
    /** Topo : le texte lu (Drive, mails : texte de tiers) est inconnu de l'app, seule l'empreinte de voix suffit. */
    static final String WHY_TOPO = "topo sans empreinte";
    static final String CUT_LINE = "parole coupée par le mot d'éveil";
    static final String DOUBT_LINE = "parole coupée : commande vide (douteux)";
    /** Au-delà, la parole n'a pas cessé après la coupure : la capture est abandonnée (le fil reste à l'écoute). */
    static final long CUT_WAIT_MS = 1500;

    /** Issue de l'attente de la coupure. */
    enum Cut { DONE, TIMEOUT, LOST }

    /** Une phrase dite (service ou page) contient le nom : tant que la parole dure, aucune écoute. */
    private static volatile boolean nameInSpeech;
    /** Une coupure vient d'avoir lieu et sa commande n'est pas encore arrivée. */
    private static volatile boolean cutPending;
    /** Le topo joue : son texte est inconnu de l'app (pas de comparaison au nom possible). */
    private static volatile boolean topoPlaying;

    private BargeIn() {
    }

    /** Le nom choisi est dans la phrase (même comparaison que le mot d'éveil : suite exacte, ou une lettre près). */
    static boolean phraseHasName(String text, WakeName name) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        String display = name == null || name.isDefault ? null : name.display;
        return WakePhrase.match(text, display) != null;
    }

    /** Raison du refus d'écouter pendant la parole, ou null si l'écoute est permise. Le nom prime. */
    static String denial(boolean nameInPhrase, boolean echoCanceler, boolean voiceprint) {
        return denial(nameInPhrase, echoCanceler, voiceprint, false);
    }

    /** Comme ci-dessus ; pendant le topo (texte inconnu, possiblement de tiers) l'annuleur d'écho seul ne suffit pas. */
    static String denial(boolean nameInPhrase, boolean echoCanceler, boolean voiceprint, boolean topo) {
        if (nameInPhrase) {
            return WHY_NAME;
        }
        if (topo && !voiceprint) {
            return WHY_TOPO;
        }
        return echoCanceler || voiceprint ? null : WHY_NO_ECHO;
    }

    static boolean guard(boolean nameInPhrase, boolean echoCanceler, boolean voiceprint) {
        return denial(nameInPhrase, echoCanceler, voiceprint) == null;
    }

    // ---- drapeau « la parole en cours contient le nom » (posé avant say, levé quand toute parole est finie)

    static void noteSpeech(String text, WakeName name) {
        if (phraseHasName(text, name)) {
            nameInSpeech = true;
        }
    }

    static boolean nameInSpeech() {
        return nameInSpeech;
    }

    static void noteTopo(boolean playing) {
        topoPlaying = playing;
    }

    static boolean topoPlaying() {
        return topoPlaying;
    }

    /** Le détecteur peut recevoir les blocs lus pendant la parole : pas si une phrase en cours (même en file) contient le nom. */
    static boolean feedAllowed() {
        return !nameInSpeech;
    }

    /**
     * Préambule de la commande captée : après une coupure il est VIDE (les blocs lus pendant la parole contiennent la voix
     * de Clovis, jamais une commande) ; sans coupure, les blocs lus après le mot d'éveil.
     */
    static <T> java.util.List<T> preamble(boolean cut, java.util.List<T> tail) {
        return cut ? new java.util.ArrayList<T>() : tail;
    }

    static void speechOver() {
        nameInSpeech = false;
    }

    // ---- coupure

    /**
     * Mot d'éveil vérifié pendant la parole : demande la coupure une fois, puis lit (et garde, via {@code readBlock}) les
     * blocs jusqu'à ce que la parole ait cessé. {@code readBlock} rend faux si le micro est perdu.
     */
    static Cut cutAndWait(BooleanSupplier paused, BooleanSupplier readBlock, Runnable cut, LongSupplier clock, long maxMs) {
        long start = clock.getAsLong();
        cut.run();
        while (paused.getAsBoolean()) {
            if (clock.getAsLong() - start >= maxMs) {
                return Cut.TIMEOUT;
            }
            if (!readBlock.getAsBoolean()) {
                return Cut.LOST;
            }
        }
        return Cut.DONE;
    }

    /** Une coupure a eu lieu : la prochaine commande dira si elle était douteuse. */
    static void noteCut() {
        cutPending = true;
    }

    /** Commande décodée : la ligne de journal si la coupure était douteuse (commande vide), sinon null. Consomme la coupure. */
    static String afterCommand(boolean emptyCommand) {
        boolean was = cutPending;
        cutPending = false;
        return was && emptyCommand ? DOUBT_LINE : null;
    }
}
