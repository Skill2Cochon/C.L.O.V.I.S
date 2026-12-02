package app.clovis.pocket;

/**
 * Machine d'états de l'écoute muette (pure, immuable : chaque transition rend un nouvel état). Les règles d'entrée sont
 * écrites ICI, pas chez l'appelant :
 * - pendant un appel, seuls « J'ai prévenu, écouter » (notification de repli), « Transcrire » (pastille) et la case
 *   « Activer par défaut » (CALL_AUTO, vérifiée par le pilote) d'une proposition (OFFERED) mènent à ARMING ;
 * - la pièce est fermée tant qu'un appel sonne ou qu'un avis d'appel est présent ;
 * - dans la pièce, le bouton passe par CONFIRM, la phrase vocale (si permise) mène à ARMING.
 * L'entrée en CALL ne dépend d'aucun sous-titre. Une transition refusée rend le même état, une cause courte et un
 * message pour l'utilisateur.
 */
final class ListenState {
    enum State { OFF, IDLE, OFFERED, CONFIRM, ARMING, ROOM, CALL, CLOSING, CANCELLED }

    enum Origin { BUTTON, VOICE, OFFER_CONFIRM, CALL_PROMPT, CALL_AUTO }

    enum CloseReason { USER, SILENCE, MAX_DURATION, BATTERY, HEAT, AUDIO_MODE, MIC_TAKEN, NOTIFICATION_HIDDEN }

    static final String MSG_CALL_VIA_NOTIFICATION = UiText.t("listen_call_via_notification", "Pendant un appel, j'écoute seulement si tu as touché « Transcrire » au début de l'appel.");
    static final String MSG_CALL_PACKAGE = UiText.t("listen_call_package", "L'écoute pendant un appel n'est permise que dans les applications choisies (Réglages → Écoute).");
    static final String MSG_NOTIFICATION_HIDDEN = UiText.t("listen_notification_hidden", "L'écoute muette exige que sa notification reste visible : réactive les notifications de Clovis.");
    static final String MSG_ROOM_CALL = UiText.t("listen_room_call", "Un appel sonne ou est en cours : l'écoute de la pièce est fermée.");
    static final String MSG_ACCESSIBILITY = UiText.t("listen_accessibility", "L'accessibilité de Clovis n'est pas reliée : sans elle, les appels ne sont pas transcrits.");

    /** Résultat d'une transition. {@code cause} et {@code message} sont null quand elle est acceptée. */
    static final class Transition {
        final ListenState state;
        final String cause;
        final String message;

        Transition(ListenState state, String cause, String message) {
            this.state = state;
            this.cause = cause;
            this.message = message;
        }

        boolean accepted() {
            return cause == null;
        }
    }

    /** Contrôles de l'étape ARMING (relevés par l'appelant). */
    static final class Arming {
        final boolean parakeetReady;
        final boolean serverReachable;
        final boolean serverBusy;
        final int audioMode;
        final boolean callPackageSafe;
        final boolean notificationsVisible;
        final boolean sessionOpened;
        /** Pièce : un avis d'appel est présent ou une autre appli enregistre en mode communication. */
        final boolean roomBlocked;
        /** Le service d'accessibilité de Clovis est relié (sans lui, le micro rend du silence pendant un appel). */
        final boolean accessibility;

        Arming(boolean parakeetReady, boolean serverReachable, boolean serverBusy, int audioMode,
                boolean callPackageSafe, boolean notificationsVisible, boolean sessionOpened) {
            this(parakeetReady, serverReachable, serverBusy, audioMode, callPackageSafe, notificationsVisible,
                    sessionOpened, false, true);
        }

        Arming(boolean parakeetReady, boolean serverReachable, boolean serverBusy, int audioMode,
                boolean callPackageSafe, boolean notificationsVisible, boolean sessionOpened, boolean roomBlocked,
                boolean accessibility) {
            this.parakeetReady = parakeetReady;
            this.serverReachable = serverReachable;
            this.serverBusy = serverBusy;
            this.audioMode = audioMode;
            this.callPackageSafe = callPackageSafe;
            this.notificationsVisible = notificationsVisible;
            this.sessionOpened = sessionOpened;
            this.roomBlocked = roomBlocked;
            this.accessibility = accessibility;
        }
    }

    private final State state;
    private final boolean call;
    /** Réglage coupé pendant une clôture : la fin de la séance mène à OFF, jamais à IDLE. */
    private final boolean disabled;

    private ListenState(State state, boolean call, boolean disabled) {
        this.state = state;
        this.call = call;
        this.disabled = disabled;
    }

    static ListenState off() {
        return new ListenState(State.OFF, false, false);
    }

    static ListenState idle() {
        return new ListenState(State.IDLE, false, false);
    }

    State state() {
        return state;
    }

    /** Vrai pour la séance en préparation ou en cours si c'est un appel. */
    boolean call() {
        return call;
    }

    /** Écoute effective (le micro est tenu, Clovis se tait) : ROOM ou CALL. */
    boolean isListening() {
        return state == State.ROOM || state == State.CALL;
    }

    /** Une séance existe, de l'armement à la clôture. */
    boolean isActive() {
        return state == State.ARMING || isListening() || state == State.CLOSING;
    }

    /** Transition qui garde le drapeau « coupé » (il ne tombe que par {@code setEnabled(true)} ou à la fin en OFF). */
    private Transition go(State to, boolean toCall) {
        return new Transition(new ListenState(to, toCall, disabled), null, null);
    }

    private Transition goDisabled(State to, boolean toCall) {
        return new Transition(new ListenState(to, toCall, true), null, null);
    }

    /** Fin de séance : OFF si le réglage a été coupé entre-temps, sinon IDLE. */
    private Transition end() {
        return new Transition(disabled ? off() : idle(), null, null);
    }

    private Transition refuse(String cause, String message) {
        return new Transition(this, cause, message);
    }

    private Transition noop() {
        return refuse("sans-objet", UiText.t("listen_nothing_to_do", "Rien à faire dans cet état."));
    }

    /** Réglage {@code mute_listen}. Coupé en pleine écoute : on clôt (analyse de ce qui précède). */
    Transition setEnabled(boolean enabled) {
        if (enabled) {
            if (state == State.OFF) {
                return go(State.IDLE, false);
            }
            boolean closingOut = state == State.CLOSING || state == State.CANCELLED;
            return closingOut && disabled ? new Transition(new ListenState(state, call, false), null, null) : noop();
        }
        switch (state) {
            case OFF:
                return noop();
            case CLOSING:
            case CANCELLED:
                return disabled ? noop() : goDisabled(state, call);
            case ARMING:
                return goDisabled(State.CANCELLED, call);
            case ROOM:
            case CALL:
                return goDisabled(State.CLOSING, call);
            default:
                return go(State.OFF, false);
        }
    }

    /** Un appel d'une appli listée (paquet sûr) démarre : proposer « Écouter cet appel ? ». */
    Transition offer(boolean listedAndSafe) {
        if (state != State.IDLE) {
            return noop();
        }
        return listedAndSafe ? go(State.OFFERED, true)
                : refuse("paquet", MSG_CALL_PACKAGE);
    }

    Transition declineOffer() {
        return state == State.OFFERED ? go(State.IDLE, false) : noop();
    }

    Transition requestStart(Origin origin, boolean inCall, boolean voiceAllowed) {
        return requestStart(origin, inCall, voiceAllowed, false);
    }

    /** {@code roomBlocked} : un avis d'appel est présent (ou une autre appli enregistre en mode communication). */
    Transition requestStart(Origin origin, boolean inCall, boolean voiceAllowed, boolean roomBlocked) {
        if (state == State.OFF) {
            return refuse("desactive", UiText.t("listen_disabled", "L'écoute muette est désactivée (Réglages → Écoute)."));
        }
        if (inCall) {
            boolean callOrigin = origin == Origin.OFFER_CONFIRM || origin == Origin.CALL_PROMPT
                    || origin == Origin.CALL_AUTO;
            if (callOrigin && state == State.OFFERED) {
                return go(State.ARMING, true);
            }
            if (state == State.IDLE) {
                return refuse("paquet", MSG_CALL_PACKAGE);
            }
            return refuse("appel-notification", MSG_CALL_VIA_NOTIFICATION);
        }
        if (roomBlocked) {
            return refuse("appel-en-cours", MSG_ROOM_CALL);
        }
        if (state != State.IDLE && state != State.OFFERED) {
            return refuse("deja", UiText.t("listen_already", "Une écoute est déjà en cours ou en préparation."));
        }
        switch (origin) {
            case BUTTON:
                return go(State.CONFIRM, false);
            case VOICE:
                return voiceAllowed ? go(State.ARMING, false)
                        : refuse("voix-coupee", UiText.t("listen_voice_start_off", "Le démarrage à la voix est coupé : utilise le bouton."));
            default:
                return refuse("sans-proposition", UiText.t("listen_no_offer", "Il n'y a pas de proposition d'écoute à confirmer."));
        }
    }

    /** « As-tu prévenu les personnes présentes ? » : oui mène à ARMING, annuler à IDLE. */
    Transition confirmRoom(boolean yes) {
        if (state != State.CONFIRM) {
            return noop();
        }
        return yes ? go(State.ARMING, false) : go(State.IDLE, false);
    }

    /** Délais : CONFIRM expire après 60 s, ARMING après 2 s (retour à IDLE). */
    Transition expire(long waitedMs) {
        if (state == State.CONFIRM && waitedMs >= ListenTuning.CONFIRM_TIMEOUT_MS) {
            return go(State.IDLE, false);
        }
        if (state == State.ARMING && waitedMs >= ListenTuning.ARMING_TIMEOUT_MS) {
            return go(State.IDLE, false);
        }
        return noop();
    }

    /** Fin de l'armement : tout est vrai -> ROOM ou CALL ; sinon IDLE avec la première cause. */
    Transition arm(Arming a) {
        if (state != State.ARMING) {
            return noop();
        }
        Transition bad = firstFailure(a);
        if (bad != null) {
            return new Transition(idle(), bad.cause, bad.message);
        }
        return go(call ? State.CALL : State.ROOM, call);
    }

    private Transition firstFailure(Arming a) {
        if (!a.parakeetReady) {
            return refuse("parakeet", UiText.t("listen_needs_parakeet", "L'écoute muette demande la dictée haute précision (Réglages → Voix)."));
        }
        if (!a.serverReachable) {
            return refuse("serveur", UiText.t("listen_server_down", "Le serveur de Clovis ne répond pas : rien n'a été écouté."));
        }
        if (a.serverBusy) {
            return refuse("occupe", UiText.t("listen_busy", "Clovis travaille déjà sur une demande : réessaie dans un instant."));
        }
        boolean modeOk = call ? ListenRules.isCallMode(a.audioMode) : a.audioMode == CopilotQuiet.MODE_NORMAL;
        if (!modeOk) {
            return refuse("mode-audio", UiText.t("listen_call_state_changed", "L'état de l'appel a changé : rien n'a été écouté."));
        }
        if (!call && a.roomBlocked) {
            return refuse("appel-en-cours", MSG_ROOM_CALL);
        }
        if (call && !a.callPackageSafe) {
            return a.accessibility ? refuse("paquet", MSG_CALL_PACKAGE) : refuse("accessibilite", MSG_ACCESSIBILITY);
        }
        if (!a.notificationsVisible) {
            return refuse("notification", MSG_NOTIFICATION_HIDDEN);
        }
        if (!a.sessionOpened) {
            return refuse("session", UiText.t("listen_server_refused", "Le serveur a refusé l'écoute : rien n'a été écouté."));
        }
        return null;
    }

    /** Le mode audio a changé : un appel qui arrive clôt la pièce, la fin de l'appel clôt CALL, les attentes tombent. */
    Transition audioModeChanged(int mode) {
        switch (state) {
            case ROOM:
                return mode != CopilotQuiet.MODE_NORMAL ? go(State.CLOSING, false) : noop();
            case CALL:
                return mode == CopilotQuiet.MODE_NORMAL ? go(State.CLOSING, true) : noop();
            case OFFERED:
                return mode == CopilotQuiet.MODE_NORMAL ? go(State.IDLE, false) : noop();
            case CONFIRM:
                return mode != CopilotQuiet.MODE_NORMAL ? go(State.IDLE, false) : noop();
            default:
                return noop();
        }
    }

    /** Toute fin normale (jamais CANCELLED) : le serveur reçoit l'arrêt et analyse. */
    Transition close(CloseReason reason) {
        return isListening() ? go(State.CLOSING, call) : noop();
    }

    /** {@code POST /api/listen/stop} rendu 202 : CLOSING -> IDLE. */
    Transition closed() {
        return state == State.CLOSING ? end() : noop();
    }

    /** « Tout effacer », séance inconnue du serveur, service relancé : rien n'est analysé. */
    Transition cancel() {
        return isActive() ? go(State.CANCELLED, call) : noop();
    }

    Transition finish() {
        return state == State.CANCELLED ? end() : noop();
    }
}
