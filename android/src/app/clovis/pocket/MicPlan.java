package app.clovis.pocket;

/**
 * Décision pure (sans Android) du micro de veille selon {@link MicMode} (1.42). Toute la logique neuve de
 * {@code applyStandby} passe ici ; la branche CONTINUOUS reproduit EXACTEMENT la 1.41 (prouvée par MicPlanCheck).
 */
final class MicPlan {
    /**
     * Ce que le fil de veille doit faire : écouter le mot d'éveil, servir une séance sans mot d'éveil, ou rien. WAKE_ONLY
     * (1.66) : pendant que Clovis parle, le détecteur et le vérificateur reçoivent les tranches, aucune capture ; seul
     * {@link #bargeIn} le rend.
     */
    enum Standby { WAKE, SESSION, CLOSED, WAKE_ONLY }

    /** Écoute d'une chaîne née d'un geste au micro depuis moins de cette durée (décision 7). */
    static final long GESTURE_CHAIN_MS = 120000;

    static final String REASON_BUTTON = "bouton";
    static final String REASON_WIDGET = "widget";
    static final String REASON_ASSIST = "assistant";
    static final String REASON_FOLLOW = "suite";
    static final String REASON_CARD = "carte";
    static final String REASON_HELD = "tenu";
    static final String REASON_NONE = "aucune";

    private MicPlan() {
    }

    /** État de l'écran : veille « conditional » seulement allumé ET sans écran de verrouillage affiché. */
    static final class Screen {
        final boolean unlockedOn;

        Screen(boolean unlockedOn) {
            this.unlockedOn = unlockedOn;
        }

        /** isInteractive vrai ET isKeyguardLocked faux (pas isDeviceLocked : faux avec Smart Lock). */
        static Screen of(boolean interactive, boolean keyguardLocked) {
            return new Screen(interactive && !keyguardLocked);
        }
    }

    /** Les termes de l'ancien {@code shouldStandby} (WakeService.java:581-583). */
    static final class Base {
        final boolean destroyed;
        final boolean modelsReady;
        final boolean paused;
        final boolean mutedListening;
        /** 1.48 (L7) : économiseur de batterie d'Android actif : micro du mot d'éveil fermé. */
        final boolean powerSaver;

        Base(boolean destroyed, boolean modelsReady, boolean paused, boolean mutedListening) {
            this(destroyed, modelsReady, paused, mutedListening, false);
        }

        Base(boolean destroyed, boolean modelsReady, boolean paused, boolean mutedListening, boolean powerSaver) {
            this.destroyed = destroyed;
            this.modelsReady = modelsReady;
            this.paused = paused;
            this.mutedListening = mutedListening;
            this.powerSaver = powerSaver;
        }

        boolean allows() {
            return !destroyed && modelsReady && !paused && !mutedListening;   // l'économiseur ne ferme que le mot d'éveil (standby)
        }
    }

    /** Ce qui réclame le micro hors mot d'éveil. Les deux écoutes de suite sont déjà brutes ; la légitimité est à part. */
    static final class Demand {
        final boolean manual;
        final String manualSource;
        final boolean followUpPending;
        final boolean followUpAfterSpeech;
        final boolean followUpLegit;
        final boolean replyArmed;
        final boolean pageHold;

        Demand(boolean manual, String manualSource, boolean followUpPending, boolean followUpAfterSpeech,
               boolean followUpLegit, boolean replyArmed, boolean pageHold) {
            this.manual = manual;
            this.manualSource = manualSource;
            this.followUpPending = followUpPending;
            this.followUpAfterSpeech = followUpAfterSpeech;
            this.followUpLegit = followUpLegit;
            this.replyArmed = replyArmed;
            this.pageHold = pageHold;
        }

        static Demand none() {
            return new Demand(false, REASON_BUTTON, false, false, false, false, false);
        }

        boolean legitFollowUp() {
            return followUpLegit && (followUpPending || followUpAfterSpeech);
        }

        /**
         * Attente de la page, légitime seulement si la chaîne est née d'un geste au micro : une demande tapée dont la
         * réponse finit par une question ne tient ni n'ouvre le micro sans mot d'éveil (décision 7).
         */
        boolean pageLegit() {
            return pageHold && followUpLegit;
        }

        /** Vrai si quelque chose de légitime réclame le micro sans mot d'éveil. */
        boolean any() {
            return manual || replyArmed || pageLegit() || legitFollowUp();
        }
    }

    /** Une chaîne d'écoute de suite est légitime seulement née d'un geste au micro, il y a moins de 2 min. */
    static boolean followUpLegit(boolean bornFromMicGesture, long ageMs) {
        return bornFromMicGesture && ageMs >= 0 && ageMs < GESTURE_CHAIN_MS;
    }

    /** Le fil écoute-t-il « Hey Jarvis » ? */
    static boolean wakeWord(MicMode mode, Screen screen) {
        MicMode m = mode == null ? MicMode.CONTINUOUS : mode;
        switch (m) {
            case ON_DEMAND:
                return false;
            case CONDITIONAL:
                return screen != null && screen.unlockedOn;
            default:
                return true;
        }
    }

    static Standby standby(MicMode mode, Screen screen, Base base, Demand demand) {
        if (!base.allows()) {
            return Standby.CLOSED;
        }
        if (base.powerSaver) {   // économiseur : micro du mot d'éveil fermé ; seul un geste explicite (bouton, widget) ouvre une séance
            return demand != null && demand.manual ? Standby.SESSION : Standby.CLOSED;
        }
        if (wakeWord(mode, screen)) {
            return Standby.WAKE;
        }
        return demand != null && demand.any() ? Standby.SESSION : Standby.CLOSED;
    }

    /**
     * 1.66 (cahier 6.2) : le mot d'éveil est écouté PENDANT la parole de Clovis (service, page ou topo) pour la couper.
     * WAKE_ONLY seulement si Clovis parle, si le mot d'éveil est actif, si la garde (nom absent de la phrase, écho annulé
     * ou empreinte, voir {@link BargeIn#guard}) est vraie et si le micro est libre : jamais pendant une carte d'accord, une
     * fenêtre oui/non ou « parle » ({@code cardOrWindow}), l'écoute muette, l'économiseur, ni quand la page tient le micro.
     */
    static Standby bargeIn(MicMode mode, Screen screen, Base base, boolean speaking, boolean pageMic,
                           boolean cardOrWindow, boolean guard) {
        if (base.destroyed || !base.modelsReady || base.mutedListening || base.powerSaver || !speaking || pageMic
                || cardOrWindow || !guard) {
            return Standby.CLOSED;
        }
        return wakeWord(mode, screen) ? Standby.WAKE_ONLY : Standby.CLOSED;
    }

    /**
     * Valeur « suite attendue » donnée à FollowUpHold (WakeService.java:602). Avec mot d'éveil : exactement l'entrée
     * d'avant. Sans mot d'éveil : {@code presenceDue} ne compte jamais ; seuls une écoute de suite légitime et
     * l'attente de la page tiennent le micro.
     */
    static boolean holdAllowed(MicMode mode, Screen screen, Demand demand, boolean presenceDue) {
        if (wakeWord(mode, screen)) {
            return demand.followUpAfterSpeech || demand.pageHold || demand.followUpPending || presenceDue;
        }
        return demand.pageLegit() || demand.legitFollowUp();
    }

    /** Classe fixe de la raison d'une séance (jamais un texte). */
    static String reasonOf(Demand demand) {
        if (demand == null) {
            return REASON_NONE;
        }
        if (demand.manual) {
            return manualClass(demand.manualSource);
        }
        if (demand.replyArmed) {
            return REASON_CARD;
        }
        if (demand.legitFollowUp()) {
            return REASON_FOLLOW;
        }
        return demand.pageHold ? REASON_HELD : REASON_NONE;
    }

    private static String manualClass(String source) {
        if (REASON_WIDGET.equals(source) || REASON_ASSIST.equals(source)) {
            return source;
        }
        return REASON_BUTTON;
    }
}
