package app.clovis.pocket;

/**
 * Conditions de silence du copilote (pur, aucune dépendance Android) : peut-on poser la question « Monsieur ? » ?
 * Les constantes d'Android sont recopiées pour que le même code serve sur le téléphone et sur le banc PC.
 */
final class CopilotQuiet {
    /** {@code AudioManager.MODE_NORMAL} ; toute autre valeur (1 sonnerie, 2 appel, 3 VoIP, 4 filtrage, 5-6 redirection) : « appel ». */
    static final int MODE_NORMAL = 0;
    /** {@code AudioManager.RINGER_MODE_NORMAL} ; 0 (silencieux) et 1 (vibreur) : « sonnerie ». */
    static final int RINGER_MODE_NORMAL = 2;
    /** {@code NotificationManager.INTERRUPTION_FILTER_ALL} ; 2, 3 et 4 : « ne-pas-deranger » ; 0 (inconnu) est ignoré. */
    static final int INTERRUPTION_FILTER_ALL = 1;
    private static final int FILTER_PRIORITY = 2;
    private static final int FILTER_NONE = 3;
    private static final int FILTER_ALARMS = 4;

    private CopilotQuiet() {
    }

    /** État lu au moment de la décision. Immuable. */
    static final class Inputs {
        final boolean copilotEnabled, serviceReady, speaking, capturing, confirmPending, replyArmed, followUpPending,
                executing, serverBusy, serverAwaiting, activityBusy;
        final int audioMode, ringerMode, interruptionFilter;
        /** Réglage {@code quiet_vibrate} : vrai (défaut) = silence en vibreur et en silencieux. */
        final boolean quietVibrate;
        /** Écoute muette en cours (ROOM ou CALL) : le copilote se tait, les dossiers attendent. Faux par défaut. */
        final boolean listening;

        Inputs(boolean copilotEnabled, boolean serviceReady, boolean speaking, boolean capturing,
               boolean confirmPending, boolean replyArmed, boolean followUpPending, boolean executing,
               boolean serverBusy, boolean serverAwaiting, boolean activityBusy,
               int audioMode, int ringerMode, int interruptionFilter) {
            this(copilotEnabled, serviceReady, speaking, capturing, confirmPending, replyArmed, followUpPending,
                    executing, serverBusy, serverAwaiting, activityBusy, audioMode, ringerMode, interruptionFilter,
                    true);
        }

        Inputs(boolean copilotEnabled, boolean serviceReady, boolean speaking, boolean capturing,
               boolean confirmPending, boolean replyArmed, boolean followUpPending, boolean executing,
               boolean serverBusy, boolean serverAwaiting, boolean activityBusy,
               int audioMode, int ringerMode, int interruptionFilter, boolean quietVibrate) {
            this(copilotEnabled, serviceReady, speaking, capturing, confirmPending, replyArmed, followUpPending,
                    executing, serverBusy, serverAwaiting, activityBusy, audioMode, ringerMode, interruptionFilter,
                    quietVibrate, false);
        }

        Inputs(boolean copilotEnabled, boolean serviceReady, boolean speaking, boolean capturing,
               boolean confirmPending, boolean replyArmed, boolean followUpPending, boolean executing,
               boolean serverBusy, boolean serverAwaiting, boolean activityBusy,
               int audioMode, int ringerMode, int interruptionFilter, boolean quietVibrate, boolean listening) {
            this.copilotEnabled = copilotEnabled;
            this.serviceReady = serviceReady;
            this.speaking = speaking;
            this.capturing = capturing;
            this.confirmPending = confirmPending;
            this.replyArmed = replyArmed;
            this.followUpPending = followUpPending;
            this.executing = executing;
            this.serverBusy = serverBusy;
            this.serverAwaiting = serverAwaiting;
            this.activityBusy = activityBusy;
            this.audioMode = audioMode;
            this.ringerMode = ringerMode;
            this.interruptionFilter = interruptionFilter;
            this.quietVibrate = quietVibrate;
            this.listening = listening;
        }
    }

    /**
     * null = peut parler ; sinon cause courte pour le journal : "desactive", "modeles", "appel", "sonnerie",
     * "ne-pas-deranger", "ecoute-muette", "parole", "ecoute", "carte", "execution", "occupe".
     * Ordre : désactivé, modèles, appel, sonnerie, ne pas déranger, écoute muette, Clovis parle, capture en cours (commande, oui/non,
     * suite, apprentissage : {@code capturing} ou {@code activityBusy} : "ecoute"), carte en attente (app ou serveur :
     * "carte"), fenêtre oui/non armée ou écoute de suite en attente ("occupe"), exécution ou serveur occupé ("execution").
     */
    static String silenceReason(Inputs in) {
        if (!in.copilotEnabled) {
            return "desactive";
        }
        if (!in.serviceReady) {
            return "modeles";
        }
        String phone = phoneReason(in.audioMode, in.ringerMode, in.interruptionFilter, in.quietVibrate);
        if (phone != null) {
            return phone;
        }
        if (in.listening) {
            return "ecoute-muette";
        }
        if (in.speaking) {
            return "parole";
        }
        if (in.capturing || in.activityBusy) {
            return "ecoute";
        }
        if (in.confirmPending || in.serverAwaiting) {
            return "carte";
        }
        if (in.replyArmed || in.followUpPending) {
            return "occupe";
        }
        if (in.executing || in.serverBusy) {
            return "execution";
        }
        return null;
    }

    /** Contrôle de dernière seconde, juste avant de lancer la voix : seulement l'état du téléphone (vibreur : silence). */
    static String phoneReason(int audioMode, int ringerMode, int interruptionFilter) {
        return phoneReason(audioMode, ringerMode, interruptionFilter, true);
    }

    /**
     * Idem, avec le réglage {@code quiet_vibrate} : faux = le copilote parle aussi en vibreur et en silencieux. Appel en
     * cours et Ne pas déranger : toujours silence, quel que soit le réglage.
     */
    static String phoneReason(int audioMode, int ringerMode, int interruptionFilter, boolean quietVibrate) {
        if (audioMode != MODE_NORMAL) {
            return "appel";
        }
        if (quietVibrate && ringerMode != RINGER_MODE_NORMAL) {
            return "sonnerie";
        }
        if (interruptionFilter == FILTER_PRIORITY || interruptionFilter == FILTER_NONE
                || interruptionFilter == FILTER_ALARMS) {
            return "ne-pas-deranger";
        }
        return null;
    }
}
