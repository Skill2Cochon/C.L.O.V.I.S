package app.jarvis.pocket;

/**
 * Ce que le service du mot d'éveil offre au cœur quand il est attaché (1.48, lot A). Le cœur ({@link JarvisCore}) garde
 * la voix, les exécutions et le copilote ; tout ce qui touche au micro de veille (écoute de suite, fenêtre oui/non,
 * micro tenu pendant la parole, fenêtre « parle » par la veille) reste chez le client. Fil principal sauf mention.
 */
interface CoreMicClient {
    // ---- état lu par le copilote
    /** Mot d'éveil en vérification ou commande en capture (tout fil). */
    boolean capturing();

    boolean replyArmed();

    /** Écoute de suite attendue (après la parole) ou en attente d'être servie. */
    boolean followUpPending(long now);

    /** Détecteur et transcription du mot d'éveil chargés (règle C2 d'avant). */
    boolean modelsReady();

    // ---- micro
    /** Arrête la veille ; vrai si son fil est mort (micro rendu). Fil principal. */
    boolean stopStandbyChecked();

    /** Une écoute muette commence ou finit (ou le micro est rendu par l'arbitre) : la veille se réaligne. */
    void onListening(boolean listening);

    /** Un fil de veille vit (mot d'éveil ou séance) : il tient déjà le micro. */
    boolean standbyRunning();

    /**
     * Un fil de veille est encore vivant, arrêt demandé ou non : il peut tenir son AudioRecord. Tout fil (le micro court le
     * lit avant d'ouvrir le sien).
     */
    boolean standbyMicHeld();

    /** Le fil de veille vivant écoute le mot d'éveil (pas une séance sans mot d'éveil). */
    boolean standbyWakeWord();

    /**
     * Fenêtre « parle » demandée par le copilote : le fil de veille l'ouvre, avec l'empreinte (STANDBY_PRINT, chemin
     * d'avant) ou en grammaire fermée seule (STANDBY_GRAMMAR, lot B).
     */
    void requestPresence(ParleWindowPlan.Mode mode);

    // ---- voix du cœur
    /** Une phrase du cœur commence : la veille se met en pause. */
    void onSpeechStart();

    /**
     * La file de la voix est vide, AVANT que la parole soit marquée finie : une écoute de suite attendue est demandée ici
     * (le fil qui tient le micro bascule droit en capture). {@code cutByCall} : phrase coupée par un appel, pas d'écoute.
     */
    void onSpeechEnding(boolean cutByCall);

    /** La parole est marquée finie : reprise de la veille, fenêtre oui/non, écoute de suite en attente. */
    void onSpeechIdle();

    /** Une réponse attend une réponse de l'utilisateur (événement {@code expects_answer} d'une exécution sans interface). */
    void expectAnswer();

    /** L'écoute de suite attendue après la parole est abandonnée (voix coupée). */
    void dropSpeechFollowUp();

    /** Voix coupée par une nouvelle exécution ou un arrêt : micro tenu rendu, veille relancée après le délai de reprise. */
    void onVoiceCut();

    /** La chaîne née d'un geste au micro est rompue. Tout fil. */
    void breakGestureChain();

    // ---- événements répartis par le cœur
    void onPowerChanged();

    void onScreenChanged();

    /** Mode d'écoute du micro lu sur /api/settings (null : valeur inconnue). */
    void onServerMicMode(MicMode seen);

    /** Le cœur s'arrête (le pont du téléphone s'arrête) : le client se rattachera au prochain cœur. */
    void onCoreStopped();
}
