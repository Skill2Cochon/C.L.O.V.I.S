package app.clovis.pocket;

/**
 * Fenêtre « parle » de 8 s après la question du copilote (1.48, L9), décision pure. La fenêtre ne dépend plus du mot
 * d'éveil : si la veille ne tourne pas, elle ouvre son propre micro court ; sans empreinte « parle » apprise, elle accepte
 * la grammaire fermée de Vosk seule (confiance de 0,85 au moins pour le mot). Refusée si un appel est en cours ou si le
 * micro est pris (écoute muette, capture, carte d'accord).
 *
 * <p>Lot B de la finition : branché dans {@link CopilotCoordinator} ({@link #decide}), exécuté par le fil de veille
 * (STANDBY_*) ou par {@code ParleMic} (OWN_MIC_*). Un « parle » accepté passe ensuite par le contrôle de voix
 * ({@link #afterVoice}) : c'est une demande au sens de L8 (il fait lire à voix haute le résumé d'un message privé).
 */
final class ParleWindowPlan {
    /** Confiance minimale du mot « parle » quand aucune empreinte ne l'appuie. */
    static final double GRAMMAR_ONLY_MIN_CONFIDENCE = 0.85;

    enum Mode { STANDBY_PRINT, STANDBY_GRAMMAR, OWN_MIC_PRINT, OWN_MIC_GRAMMAR, NONE }

    static final class Plan {
        final Mode mode;
        final CopilotTrace.Why why;

        Plan(Mode mode, CopilotTrace.Why why) {
            this.mode = mode;
            this.why = why;
        }

        boolean open() {
            return mode != Mode.NONE;
        }

        /** Le micro de veille est tenu pendant la question : le bip part à la fin de la voix, sans rouvrir le micro. */
        boolean viaStandby() {
            return mode == Mode.STANDBY_PRINT || mode == Mode.STANDBY_GRAMMAR;
        }

        /** La fenêtre ouvre son propre micro court. */
        boolean ownMic() {
            return mode == Mode.OWN_MIC_PRINT || mode == Mode.OWN_MIC_GRAMMAR;
        }
    }

    /** Résultat de la fenêtre après la vérification de la voix, et phrase à dire sur un refus (null : rien à dire). */
    static final class After {
        final PresenceWindow.Result result;
        final String refusalPhrase;
        /** Attestation de voix de CE « parle » ({@link VoiceCheck}) : « accepte » seulement si le contrôle l'a vérifié. */
        final String voiceCheck;

        After(PresenceWindow.Result result, String refusalPhrase, String voiceCheck) {
            this.result = result;
            this.refusalPhrase = refusalPhrase;
            this.voiceCheck = voiceCheck;
        }
    }

    private ParleWindowPlan() {
    }

    /**
     * @param standbyRunning la veille du mot d'éveil tient le micro (son fil lit déjà des blocs)
     * @param printLearned   empreinte « parle » apprise
     * @param audioNormal    aucun appel ni sonnerie
     * @param micTaken       écoute muette, capture, carte d'accord ou bouton micro
     */
    static Plan decide(boolean standbyRunning, boolean printLearned, boolean audioNormal, boolean micTaken) {
        if (!audioNormal) {
            return new Plan(Mode.NONE, CopilotTrace.Why.APPEL);
        }
        if (micTaken) {
            return new Plan(Mode.NONE, CopilotTrace.Why.MICRO_PRIS);
        }
        if (standbyRunning) {
            return new Plan(printLearned ? Mode.STANDBY_PRINT : Mode.STANDBY_GRAMMAR,
                    printLearned ? CopilotTrace.Why.AUCUNE : CopilotTrace.Why.EMPREINTE_ABSENTE);
        }
        return new Plan(printLearned ? Mode.OWN_MIC_PRINT : Mode.OWN_MIC_GRAMMAR, CopilotTrace.Why.VEILLE_ARRETEE);
    }

    /**
     * Décision complète du coordinateur : fenêtre coupée à la compilation ({@code Config.PRESENCE_WINDOW_ENABLED}) ou
     * économiseur de batterie actif (règle de L7 : pas de fenêtre) = fermée, sans autre raison que « aucune ».
     */
    static Plan decide(boolean windowEnabled, boolean saver, boolean standbyRunning, boolean printLearned,
            boolean audioNormal, boolean micTaken) {
        if (!windowEnabled || saver) {
            return new Plan(Mode.NONE, CopilotTrace.Why.AUCUNE);
        }
        return decide(standbyRunning, printLearned, audioNormal, micTaken);
    }

    /**
     * Décision complète avec le mode du micro choisi par l'utilisateur (reprise 2 de la finition) : « à la demande », ou
     * « déverrouillé seulement » téléphone verrouillé, interdisent toute écoute sans geste. La fenêtre reste alors fermée
     * (raison {@code mode_micro}), jamais de micro court ouvert en silence. L'économiseur et l'interrupteur de compilation
     * gardent la priorité (raison « aucune », comme avant).
     */
    static Plan decide(boolean windowEnabled, boolean saver, boolean micModeAllows, boolean standbyRunning,
            boolean printLearned, boolean audioNormal, boolean micTaken) {
        if (!windowEnabled || saver) {
            return new Plan(Mode.NONE, CopilotTrace.Why.AUCUNE);
        }
        if (!micModeAllows) {
            return new Plan(Mode.NONE, CopilotTrace.Why.MODE_MICRO);
        }
        return decide(standbyRunning, printLearned, audioNormal, micTaken);
    }

    /**
     * Mode du micro réellement en vigueur : celui du service du mot d'éveil quand il tourne (il le tient à jour), sinon
     * le dernier mode vu du serveur, gardé en cache ({@code AppSettings.listenModeSeen}) ; sans cache : continuous.
     */
    static MicMode effectiveMicMode(boolean serviceRunning, MicMode serviceMode, String cached) {
        if (serviceRunning) {
            return serviceMode == null ? MicMode.CONTINUOUS : serviceMode;
        }
        return MicMode.atStart(cached);
    }

    /** Le mode du micro permet-il d'écouter maintenant, sans geste ? Même règle que le mot d'éveil ({@link MicPlan#wakeWord}). */
    static boolean micModeAllows(MicMode mode, boolean screenUnlockedOn) {
        return MicPlan.wakeWord(mode, new MicPlan.Screen(screenUnlockedOn));
    }

    /**
     * Le micro est-il pris par autre chose que la veille du mot d'éveil ? Écoute muette ou autre détenteur de l'arbitre,
     * capture en cours, carte d'accord, bouton micro demandé, fil de veille d'une séance sans mot d'éveil (il tient déjà
     * le micro : un second AudioRecord n'a pas lieu d'être), ou micro de la page / apprentissage de la voix
     * ({@code WakeBus.activityMic} : dictée de la page, {@code SpeakerEnroller}, {@code VoiceEnroller}, hors arbitre).
     */
    static boolean micTaken(boolean listening, boolean arbiterBlocksStandby, boolean capturing, boolean confirmPending,
            boolean manualRequest, boolean sessionThreadRunning, boolean activityMic) {
        return listening || arbiterBlocksStandby || capturing || confirmPending || manualRequest || sessionThreadRunning
                || activityMic;
    }

    /**
     * Le micro court doit-il céder la place (lu à chaque bloc) ? Arrêt demandé, cœur arrêté, jeton de l'arbitre perdu,
     * bouton micro, carte d'accord, capture arrêtée, appel, question annulée, micro de la page ou apprentissage
     * ({@code activityMic}), économiseur de batterie allumé pendant la fenêtre (L7 : micro fermé).
     */
    static boolean mustStop(boolean stopFlag, boolean coreStopped, boolean holdsToken, boolean manualRequest,
            boolean confirmPending, boolean captureStopRequested, boolean audioNormal, boolean windowPending,
            boolean activityMic, boolean saver) {
        return stopFlag || coreStopped || !holdsToken || manualRequest || confirmPending || captureStopRequested
                || !audioNormal || !windowPending || activityMic || saver;
    }

    /** Attente de la mort du fil de veille avant d'ouvrir le micro court (3 s au plus, comme l'écoute). */
    static final long STANDBY_WAIT_MAX_MS = 3000L;

    enum StandbyWait { OPEN, WAIT, FAIL }

    /**
     * Un fil de veille peut encore tenir son AudioRecord après son arrêt demandé : deux AudioRecord ouverts à la fois, et
     * Android ne donne le son qu'à l'un des deux. OPEN : aucun fil vivant ; WAIT : il meurt, on attend ; FAIL : plus de
     * 3 s, échec {@code micro_pris}.
     */
    static StandbyWait standbyWait(boolean standbyThreadAlive, long waitedMs) {
        if (!standbyThreadAlive) {
            return StandbyWait.OPEN;
        }
        return waitedMs < STANDBY_WAIT_MAX_MS ? StandbyWait.WAIT : StandbyWait.FAIL;
    }

    /** Le mot « parle » est-il accepté sans empreinte ? Un seul mot, bien reconnu. */
    static boolean grammarOnlyAccepts(String word, double confidence) {
        return "parle".equals(word == null ? "" : word.trim().toLowerCase(java.util.Locale.ROOT))
                && confidence >= GRAMMAR_ONLY_MIN_CONFIDENCE;
    }

    /**
     * Grammaire fermée seule (aucune empreinte) : le verdict de l'étage 2 ({@code PresenceTap.judge(...).accepted} : mots,
     * début de fenêtre) ET la confiance du mot « parle » d'au moins 0,85. La règle des mots est celle de
     * {@link PresenceDecision#accepts} (un « parle » seul, ou « <nom> parle »). Booléen en entrée : cette classe reste
     * compilable sans le jar Vosk.
     */
    static boolean grammarAccepts(boolean verdictAccepted, double parleConfidence) {
        return verdictAccepted && !Double.isNaN(parleConfidence) && parleConfidence >= GRAMMAR_ONLY_MIN_CONFIDENCE;
    }

    /**
     * Après la vérification du mot : le contrôle de voix ({@link CommandGate}) a le dernier mot. REJECT : REJECTED et la
     * phrase de refus. Le passage « écran » (BYPASS) n'existe pas pour « parle » (jamais le bouton) : un BYPASS rendu
     * quand même est refusé, comme un REJECT. Mot non accepté : REJECTED sans phrase (rien n'a été reconnu comme une
     * demande). {@code gate} null : contrôle absent, accepté.
     */
    static After afterVoice(boolean wordAccepted, CommandGate.Verdict gate) {
        if (!wordAccepted) {
            return new After(PresenceWindow.Result.REJECTED, null, VoiceCheck.OFF);
        }
        if (gate == CommandGate.Verdict.REJECT) {
            return new After(PresenceWindow.Result.REJECTED, CommandGate.REFUSAL_PHRASE, VoiceCheck.REFUSED);
        }
        if (gate == CommandGate.Verdict.BYPASS) {
            return new After(PresenceWindow.Result.REJECTED, CommandGate.REFUSAL_PHRASE, VoiceCheck.OFF);
        }
        return new After(PresenceWindow.Result.ACCEPTED, null, VoiceCheck.of(gate));
    }

    /**
     * Contrôle de voix d'un « parle » (M1) : moins de {@link SpeakerDecision#JUDGE_MIN_MS} de PAROLE (pas de tampon) : pas
     * de jugement, {@code ACCEPT} (donc « eteint », donc retenu en « voix reconnue »), le contrôle n'est même pas appelé.
     */
    static CommandGate.Verdict judgeIfLongEnough(long speechMs, java.util.function.Supplier<CommandGate.Verdict> gate) {
        return speechMs < SpeakerDecision.JUDGE_MIN_MS ? CommandGate.Verdict.ACCEPT : gate.get();
    }

    /**
     * Attestation à envoyer avec la livraison déclenchée par la fenêtre : celle du « parle » seulement si la fenêtre a
     * abouti (ACCEPTED), sinon « eteint ». Une chaîne inconnue ou absente devient « eteint » ({@link VoiceCheck#clean}).
     */
    static String deliveryCheck(PresenceWindow.Result r, String voiceCheck) {
        return r == PresenceWindow.Result.ACCEPTED ? VoiceCheck.clean(voiceCheck) : VoiceCheck.OFF;
    }
}
