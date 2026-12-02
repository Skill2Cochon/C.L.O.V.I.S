package app.clovis.pocket;

/**
 * Micro tenu ouvert pendant que Clovis parle, quand une écoute de suite va suivre (1.27). Classe pure, sans Android : le
 * temps est passé en paramètre.
 *
 * <p>Pendant la parole, le fil du micro lit des tranches de 10 ms et les JETTE (ni mot d'éveil, ni tampon, ni
 * transcription) ; à la fin de la parole il bascule directement en capture, sans rouvrir l'AudioRecord. Deux pièces :
 * <ul>
 *   <li>l'attente annoncée par la page ({@link #arm}) : la page sait, au moment où elle lit une réponse, qu'une question
 *   suit ; l'app demande l'écoute de suite elle-même à la fin naturelle de la parole ({@link #takeAtSpeechEnd}) ;</li>
 *   <li>la décision de tenir le micro ({@link #shouldHold}) : jamais sans attente, jamais si FollowUpGate refuserait,
 *   jamais pendant une carte d'accord, sa fenêtre oui/non ou la fenêtre « parle », jamais juste après un appui long, jamais
 *   si la page tient elle-même le micro.</li>
 * </ul>
 */
final class FollowUpHold {
    /** Une attente de la page sans fin de parole au-delà de ce délai est oubliée (garde de durée de la voix : 120 s). */
    static final long ARM_MAX_MS = 120000;
    /** Tranche lue et jetée pendant la parole : 10 ms à 16 kHz (au plus 10 ms perdues à la bascule). */
    static final int SLICE_SAMPLES = 160;

    private static final long NONE = -1;

    private long armedAt = NONE;

    /** La page lit une réponse qui attend une réponse : écoute de suite à la fin naturelle de cette parole. */
    synchronized void arm(long now) {
        armedAt = now;
    }

    /** STOP, appui long, parole coupée ou en échec, nouveau message de l'utilisateur : plus d'attente. Vrai s'il y en avait une. */
    synchronized boolean disarm() {
        boolean was = armedAt != NONE;
        armedAt = NONE;
        return was;
    }

    /** Une attente est posée et encore valable. */
    synchronized boolean armed(long now) {
        return armedAt != NONE && now - armedAt <= ARM_MAX_MS;
    }

    /** Fin naturelle de la parole de la page : vrai une seule fois si l'écoute de suite doit être demandée maintenant. */
    synchronized boolean takeAtSpeechEnd(long now) {
        boolean ok = armed(now);
        armedAt = NONE;
        return ok;
    }

    /**
     * Faut-il garder le micro ouvert (mode « jeter ») pendant que Clovis parle ?
     *
     * @param speaking   une voix de Clovis parle (page ou service)
     * @param pageMic    la page tient le micro (dictée Google, apprentissage) : le service doit le rendre
     * @param expected   une écoute de suite est attendue (page, service) ou déjà demandée
     * @param gateOpen   FollowUpGate accepterait (demande en attente, ou ni plafond ni chaîne arrêtée)
     * @param busyWindow carte d'accord, fenêtre oui/non ou fenêtre « parle » en cours
     * @param silenced   appui long récent (écoute de suite bloquée 3 s)
     */
    static boolean shouldHold(boolean speaking, boolean pageMic, boolean expected, boolean gateOpen,
                              boolean busyWindow, boolean silenced) {
        return speaking && !pageMic && expected && gateOpen && !busyWindow && !silenced;
    }

    /**
     * Un fil déjà en marche peut-il être gardé pour tenir le micro ? Seulement s'il ne traite rien (il attend un bloc) :
     * un fil en pleine capture ou vérification est arrêté comme avant, la voix de Clovis n'y entre jamais.
     */
    static boolean canKeep(boolean threadLive) {
        return !threadLive;
    }

    /** Le fil jette ce qu'il lit tant que la veille est en pause (Clovis parle ou la page tient le micro). */
    static boolean discards(boolean paused) {
        return paused;
    }

    /** STOP ou appui long juste après l'ouverture d'une écoute de suite : au-delà, la capture n'est plus coupée. */
    static final long STOP_RACE_MS = 300;

    /**
     * Fin d'une pause avec une écoute de suite en attente, ou la fenêtre « parle » due (1.32 : la question du copilote vient
     * d'être dite) : reprise immédiate (sans les 400 ms d'avant) seulement si elle sera servie tout de suite ; sinon (carte,
     * fenêtre oui/non, fenêtre « parle » déjà ouverte) reprise d'avant, fil tenu rendu.
     */
    static boolean resumeAtOnce(boolean modelsReady, boolean pending, boolean presenceDue, boolean busyWindow) {
        return modelsReady && (pending || presenceDue) && !busyWindow;
    }

    /** Un fil tenu repasse en veille normale : l'état affiché « en pause » doit être effacé. */
    static boolean clearsPausedLabel(boolean wasHeld, boolean nowHeld) {
        return wasHeld && !nowHeld;
    }

    /**
     * Le fil sort du mode « jeter » : tampon et moteur du mot d'éveil repartent de zéro (comme un fil neuf en 1.26) ; sauf si
     * rien n'y est entré depuis la dernière remise à zéro (1.32 : fil né pendant la parole, il est déjà à zéro, et la remise
     * rejoue 4 s de préchauffage avant le bip).
     */
    static boolean resetOnLive(boolean wasDiscarding, boolean live, boolean fedSinceReset) {
        return wasDiscarding && live && fedSinceReset;
    }

    /** STOP, appui long : une écoute de suite ouverte depuis {@link #STOP_RACE_MS} au plus est coupée et jetée. */
    static boolean stopCutsCapture(long captureStartedAt, long now) {
        return captureStartedAt > 0 && now - captureStartedAt <= STOP_RACE_MS;
    }

    /** Erreur de lecture d'un morceau de la page : fin de parole seulement si c'est le dernier morceau du lot. */
    static boolean errorEndsSpeech(int index, int lastIndex) {
        return index == lastIndex;
    }
}
