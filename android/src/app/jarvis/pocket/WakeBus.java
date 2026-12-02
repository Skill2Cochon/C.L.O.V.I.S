package app.jarvis.pocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * État partagé entre l'activité et le service d'éveil. Tout est lu et écrit sur le fil principal,
 * sauf les champs volatils qui servent seulement de drapeaux.
 */
final class WakeBus {
    /** Ce que l'activité offre au service quand elle est au premier plan. */
    interface ActivityLink {
        void deliverCommand(String command);

        void stopSpeech();

        void onWakeState(String json);

        /** État de la capture vocale pour la page : « listening » ou « idle ». */
        void onSpeechState(String state);

        void onSpeechError(String message);
    }

    /** Ce que le service offre à l'activité (reprise de l'écoute quand le micro est libéré). */
    interface ServiceHook {
        void onActivityBusyChanged();

        /** L'utilisateur a demandé une écoute manuelle (bouton micro). */
        void onManualRequested();

        /** Une carte d'accord vient d'apparaître ou de disparaître. */
        void onConfirmPendingChanged();

        /** Jarvis a posé une question : une écoute de suite a été demandée (déjà acceptée par le plafond). */
        void onFollowUpRequested();

        /** L'interrupteur « Dictée haute précision » a changé : charger ou libérer Parakeet. */
        void onHighPrecisionChanged();

        /** Arrêt demandé depuis la page : coupe aussi la voix du service (exécution sans interface). */
        void onStopServiceVoice();

        /** La page vient de passer au premier plan (geste de l'utilisateur pour le copilote). */
        void onPageForeground();

        /** Vrai si la voix du service parle, prépare ou a une phrase en file (fil principal). */
        boolean isServiceSpeaking();

        /**
         * Appui long pendant que Jarvis parle : coupe la voix du service comme STOP (file vidée, exécution périmée,
         * question du copilote annulée) et annule l'écoute de suite en attente. N'appelle pas /api/stop.
         */
        void onSilenceRequested();

        /** L'attente d'une écoute de suite annoncée par la page a changé (1.27) : tenir ou rendre le micro. */
        void onFollowUpHoldChanged();

        /**
         * Arrêt demandé par le widget d'accueil (1.32) : même effet que « Jarvis, stop » dit à voix haute (voix coupées,
         * demande en cours arrêtée, carte oubliée), mais aucune parole en retour. Peut être appelé de n'importe quel fil.
         */
        void onStopRequested();

        /** 1.42 : l'utilisateur a envoyé une demande TAPÉE depuis la page : la chaîne née d'un geste au micro est rompue. */
        default void onTypedRequest() {
        }
    }

    /** 1.42 : dernier appel de la page à {@code listenSettingsChanged} (elapsedRealtime, 0 = jamais) : origine « page ». */
    static volatile long pageSettingsAt;

    private static final String TAG = "JarvisWake";
    private static final String PREFS = "jarvis_wake";
    private static final String PREF_ENABLED = "wake_enabled";

    /** Trace des durées de la voix (1.28) : partagée par la page, le service et dispatch. */
    static final VoiceTrace voiceTrace = new VoiceTrace();

    static volatile boolean serviceRunning;
    static volatile boolean activityMic;
    static volatile boolean activitySpeaking;
    /** 1.66 : le fil de veille écoute le mot d'éveil pendant la parole de Jarvis (écrit par le service seul). */
    static volatile boolean bargeListening;
    static volatile String message = "";
    static volatile ActivityLink link;
    static volatile ServiceHook hook;
    /**
     * 1.48 (lot A, constat C3) : crochet du cœur ({@link JarvisCore}), posé par lui. Il ne sert que si le service du mot
     * d'éveil ne tourne pas ({@link #activeHook}) : avec lui, rien ne change.
     */
    static volatile ServiceHook coreHook;
    /** Coupe la voix de la page même quand l'activité est en arrière-plan (link nul). Fil principal. */
    static volatile Runnable pageVoiceStop;
    /** Vrai quand le détecteur et la transcription locale sont chargés. */
    static volatile boolean modelsReady;
    /**
     * Écoute muette en cours (1.36, lot 3b) : le micro appartient à {@link ListenDriver}, Jarvis se tait, la veille est
     * arrêtée, aucune écoute de suite ni manuelle n'est servie. Faux (défaut) = comportement d'avant, inchangé.
     */
    static volatile boolean listening;
    static volatile boolean captureActive;
    /**
     * Mode d'écoute du micro de veille (1.42). Écrit par le service seul (fil principal). Défaut continuous : la 1.41.
     */
    static volatile MicMode micMode = MicMode.CONTINUOUS;
    /**
     * Le fil de veille écoute-t-il le mot d'éveil (1.42, {@link MicPlan#wakeWord}) ? Écrit par le service seul.
     * Toujours vrai en continuous.
     */
    static volatile boolean wakeWordActive = true;
    /** Vrai seulement pendant une capture de COMMANDE (pas la fenêtre de réponse oui/non) : c'est l'état « J'écoute… » de la page. */
    static volatile boolean commandCaptureActive;
    static volatile boolean captureStopRequested;

    // Dictée libre : état du moteur haute précision (Parakeet), écrit sur le fil principal.
    static final String DICTATION_NONE = "none";
    static final String DICTATION_LOADING = "loading";
    static final String DICTATION_READY = "ready";
    static final String DICTATION_ABSENT = "absent";
    static final String DICTATION_FAILED = "failed";
    static final String DICTATION_OFF = "off";
    private static final String PREF_HIGH_PRECISION = "dictation_high_precision";
    // Posé avant le chargement de Parakeet, effacé après : s'il reste au démarrage, le processus est mort pendant le chargement.
    private static final String PREF_PARAKEET_LOADING = "parakeet_loading";
    static volatile String dictationState = DICTATION_NONE;

    static final long MANUAL_VALID_MS = 3000;
    private static final long CONFIRM_VALID_MS = 120000;
    private static volatile long manualRequestedAt;
    /** 1.39 : source de la demande manuelle en attente (trace des demandes), gardée avec {@link #manualRequestedAt}. */
    private static volatile RequestTrace.Source manualSource = RequestTrace.Source.BOUTON;
    /** 1.39 : heure du dernier appui long sur l'assistant reçu par l'écran principal (0 = aucun). */
    private static volatile long assistNotedAt;
    private static final long ASSIST_SOURCE_VALID_MS = 3_000;
    private static volatile String confirmId = "";
    /** Nonce de la carte en attente (événement confirm du serveur) : sert à la preuve du « oui » vocal ; "" = inconnu. */
    private static volatile String confirmNonce = "";
    private static volatile long confirmDeadline;

    private WakeBus() {
    }

    /** Le crochet du service du mot d'éveil s'il tourne (comportement d'avant), sinon celui du cœur (null s'il n'y a rien). */
    static ServiceHook activeHook() {
        return CoreRoute.hookFor(hook, coreHook);
    }

    static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(PREF_ENABLED, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(PREF_ENABLED, enabled).apply();
    }

    /** Dictée haute précision : activée par défaut ; coupée, Vosk transcrit même si Parakeet est prêt. */
    static boolean isHighPrecision(Context context) {
        return prefs(context).getBoolean(PREF_HIGH_PRECISION, true);
    }

    static void setHighPrecision(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(PREF_HIGH_PRECISION, enabled).apply();
        ServiceHook current = activeHook();
        if (current != null) {
            current.onHighPrecisionChanged();
        }
        pushToActivity(context);
    }

    /** Note qu'un chargement de Parakeet commence ou s'est terminé (écriture synchrone : un plantage natif peut suivre). */
    static void markParakeetLoading(Context context, boolean loading) {
        prefs(context).edit().putBoolean(PREF_PARAKEET_LOADING, loading).commit();
    }

    /**
     * Vrai si le dernier chargement de Parakeet n'a pas abouti (processus mort). Dans ce cas la dictée haute précision est
     * coupée d'office, pour ne pas replanter à chaque démarrage ; l'utilisateur peut la rallumer.
     */
    static boolean disableHighPrecisionIfLoadInterrupted(Context context) {
        SharedPreferences p = prefs(context);
        if (!p.getBoolean(PREF_PARAKEET_LOADING, false)) {
            return false;
        }
        p.edit().putBoolean(PREF_PARAKEET_LOADING, false).putBoolean(PREF_HIGH_PRECISION, false).commit();
        return true;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean isActivityBusy() {
        return activityMic || activitySpeaking;
    }

    static void setActivityMic(boolean value) {
        if (activityMic != value) {
            activityMic = value;
            notifyHook();
        }
    }

    static void setActivitySpeaking(boolean value) {
        if (value) {
            noteJarvisSpeaking();
        }
        if (activitySpeaking != value) {
            activitySpeaking = value;
            notifyHook();
        }
    }

    // ---- écoute manuelle (bouton micro de l'app)

    /** Demande une écoute manuelle, valable quelques secondes : le fil de veille la consomme dès qu'il lit le micro. */
    static void requestManualListen(Context context, RequestTrace.Source source) {
        if (listening) {
            Log.i(TAG, "écoute manuelle ignorée (écoute muette en cours)");
            RequestLog.rejected(context, source, RequestTrace.Code.ECOUTE_MUETTE);
            return;
        }
        WakeStatsBook.onMicGesture(); // 1.43 : geste au micro (bouton, widget, appui long), compté en nombre seulement
        synchronized (WakeBus.class) {
            manualRequestedAt = SystemClock.elapsedRealtime();
            manualSource = source;
        }
        ServiceHook current = activeHook();
        if (current != null) {
            current.onManualRequested();
        }
    }

    /** Consomme la demande d'écoute manuelle si elle est encore valable (appelé par le fil de veille). */
    static synchronized boolean takeManualRequest() {
        long at = manualRequestedAt;
        manualRequestedAt = 0;
        boolean valid = at != 0 && SystemClock.elapsedRealtime() - at <= MANUAL_VALID_MS;
        if (at != 0 && !valid) {
            RequestLog.rejectedIfOpen(manualSource, RequestTrace.Code.DEMANDE_EXPIREE);
        }
        return valid;
    }

    /** Comme {@link #takeManualRequest}, mais rend la source prise sous le même verrou (null : rien à servir). */
    static synchronized RequestTrace.Source takeManualSource() {
        RequestTrace.Source source = manualSource;
        return takeManualRequest() ? source : null;
    }

    /** L'écran principal reçoit un appui long sur l'assistant (fil principal) : la demande d'écoute qui suit vient de lui. */
    static void noteAssist() {
        assistNotedAt = SystemClock.elapsedRealtime();
    }

    /** Source de l'écoute demandée par la page : ASSISTANT si l'appui long date de moins de 3 s (une seule fois), sinon BOUTON. */
    static RequestTrace.Source consumeAssistSource() {
        long at = assistNotedAt;
        assistNotedAt = 0;
        boolean fresh = at != 0 && SystemClock.elapsedRealtime() - at <= ASSIST_SOURCE_VALID_MS;
        return fresh ? RequestTrace.Source.ASSISTANT : RequestTrace.Source.BOUTON;
    }

    /** Une demande d'écoute manuelle attend d'être servie (lecture seule, fil de veille). */
    static synchronized boolean hasManualRequest() {
        return manualRequestedAt != 0;
    }

    /** La page passe au premier plan (fil principal) : prévient le service s'il tourne. */
    static void pageForeground() {
        ServiceHook current = activeHook();
        if (current != null) {
            current.onPageForeground();
        }
    }

    /** Abandonne une demande d'écoute manuelle restée sans réponse au-delà de sa validité ; vrai si c'était le cas. */
    static synchronized boolean dropExpiredManualRequest() {
        long at = manualRequestedAt;
        if (at != 0 && SystemClock.elapsedRealtime() - at >= MANUAL_VALID_MS) {
            manualRequestedAt = 0;
            RequestLog.rejectedIfOpen(manualSource, RequestTrace.Code.DEMANDE_EXPIREE);
            return true;
        }
        return false;
    }

    /** Second appui : termine la capture en cours (et annule une demande pas encore servie). */
    static void requestStopCapture() {
        synchronized (WakeBus.class) {
            if (manualRequestedAt != 0) {
                RequestLog.rejectedIfOpen(manualSource, RequestTrace.Code.ANNULEE);
            }
            manualRequestedAt = 0;
            assistNotedAt = 0;
        }
        if (captureActive) {
            captureStopRequested = true;
        }
    }

    // ---- appui long sur le bouton d'alimentation (rôle d'assistant)

    /**
     * Après un « faire taire » par appui long, la page reçoit « idle » et peut redemander une écoute de suite (environ
     * 400 ms plus tard) : toute demande d'écoute de suite est ignorée pendant ce délai.
     */
    static final long SILENCE_FOLLOW_UP_BLOCK_MS = 3000;
    private static volatile long followUpBlockedUntil;

    /**
     * Une voix de Jarvis démarre (page : {@link #setActivitySpeaking}, service : {@code ServiceVoice.speak}) : l'échantillon
     * d'écoute du topo (version 0, {@link TopoSynth}) se tait, les deux voix ne se superposent jamais. Tout fil.
     */
    static void noteJarvisSpeaking() {
        if (!TopoSynth.busy()) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            TopoSynth.stop();
        } else {
            new Handler(Looper.getMainLooper()).post(TopoSynth::stop);
        }
    }

    /** Une voix de Jarvis parle-t-elle (voix de la page ou du service) ? Fil principal. */
    static boolean anyVoiceSpeaking() {
        ServiceHook current = activeHook();
        return activitySpeaking || (current != null && current.isServiceSpeaking());
    }

    /** 1.66 : bloque 3 s les demandes d'écoute de suite (ordre de silence : le micro ne se rouvre pas). Fil principal. */
    static void blockFollowUp() {
        followUpBlockedUntil = SystemClock.elapsedRealtime() + SILENCE_FOLLOW_UP_BLOCK_MS;
    }

    /** Coupe TOUTES les voix (page et service), sans ouvrir l'écoute ni arrêter le travail du serveur. Fil principal. */
    static void silenceAllVoices() {
        followUpBlockedUntil = SystemClock.elapsedRealtime() + SILENCE_FOLLOW_UP_BLOCK_MS;
        followUp.cancelPending();
        pageHold.disarm();
        Runnable pageStop = pageVoiceStop;
        if (pageStop != null) {
            pageStop.run();
        }
        ServiceHook current = activeHook();
        if (current != null) {
            current.onSilenceRequested();
        }
    }

    // ---- écoute de suite (après une question de Jarvis)

    /** Plafond et péremption des écoutes de suite (voir {@link FollowUpGate}). */
    static final FollowUpGate followUp = new FollowUpGate();

    /**
     * Demande une écoute de suite (fil principal). Sans effet si le service ne tourne pas ou si ses modèles ne sont pas
     * prêts (pas de repli sur la dictée Google). Journal : jamais de texte entendu.
     */
    static void requestFollowUp() {
        if (listening) {
            Log.i(TAG, "écoute de suite ignorée (écoute muette en cours)");
            return;
        }
        if (!serviceRunning) {
            Log.i(TAG, "écoute de suite ignorée (service arrêté)");
            return;
        }
        if (SystemClock.elapsedRealtime() < followUpBlockedUntil) {
            Log.i(TAG, "écoute de suite ignorée (Jarvis vient d'être fait taire)");
            return;
        }
        if (!PowerPolicy.followUpAllowed(PowerWatch.saver())) {
            Log.i(TAG, "écoute de suite ignorée (économiseur de batterie)");
            return;
        }
        // Modèles pas encore chargés (service qui redémarre) : la demande reste valable 10 s et sera servie dès qu'ils le sont.
        if (!followUp.request(SystemClock.elapsedRealtime())) {
            Log.i(TAG, "écoute de suite refusée (plafond)");
            return;
        }
        Log.i(TAG, "écoute de suite demandée" + (modelsReady ? "" : " (modèles en chargement)"));
        ServiceHook current = activeHook();
        if (current != null) {
            current.onFollowUpRequested();
        }
    }

    /** Appui long récent : aucune écoute de suite ne s'ouvre, le micro n'est pas tenu (lecture, tout fil). */
    static boolean followUpSilenced(long now) {
        return now < followUpBlockedUntil;
    }

    // ---- micro prêt dès la fin de la question (1.27)

    /** Attente annoncée par la page (voir {@link FollowUpHold}). */
    static final FollowUpHold pageHold = new FollowUpHold();
    /** Dernière fin de parole de Jarvis, pour la ligne de journal de l'écoute de suite. */
    static final FollowUpTiming followUpTiming = new FollowUpTiming();

    /**
     * La page lit une réponse qui finit par une question (fil principal) : l'app demandera l'écoute de suite elle-même à la
     * fin naturelle de cette parole, micro déjà ouvert. Parole déjà finie (ou jamais partie) : demandée tout de suite.
     */
    static void armPageFollowUp() {
        if (!activitySpeaking) {
            Log.i(TAG, "écoute de suite : parole de la page déjà finie, demandée tout de suite");
            requestFollowUp();
            return;
        }
        pageHold.arm(SystemClock.elapsedRealtime());
        Log.i(TAG, "écoute de suite attendue à la fin de la parole (page)");
        notifyHoldChanged();
    }

    /** Plus d'attente de la page (STOP, message envoyé, bouton micro, parole coupée). Fil principal. */
    static void disarmPageFollowUp() {
        if (pageHold.disarm()) {
            Log.i(TAG, "écoute de suite attendue : annulée (page)");
            notifyHoldChanged();
        }
    }

    /**
     * Fin naturelle de la parole de la page (fil principal ; {@code endedAt} = rappel de fin du moteur). L'écoute de suite
     * est demandée AVANT que la parole soit marquée finie : le fil qui tient le micro bascule alors droit en capture.
     */
    static void onPageSpeechDone(long endedAt) {
        followUpTiming.onSpeechEnd(endedAt, FollowUpTiming.PATH_PAGE);
        if (pageHold.takeAtSpeechEnd(SystemClock.elapsedRealtime())) {
            requestFollowUp();
        }
        setActivitySpeaking(false);
    }

    private static void notifyHoldChanged() {
        ServiceHook current = activeHook();
        if (current != null) {
            current.onFollowUpHoldChanged();
        }
    }

    /** L'utilisateur relance lui-même depuis la page (message tapé ou envoyé) : nouvelle chaîne d'écoutes de suite. */
    static void userStartedFromPage() {
        followUp.onUserStart();
        ServiceHook current = activeHook();
        if (current != null) {
            current.onTypedRequest();
        }
        Log.i(TAG, "écoute de suite : chaîne remise à zéro (message envoyé depuis la page)");
    }

    // ---- carte d'accord en attente

    static void setConfirmPending(String id) {
        setConfirmPending(id, "");
    }

    /** Carte en attente et son nonce ; un nonce vide ne remplace jamais celui déjà connu de la MÊME carte. */
    static void setConfirmPending(String id, String nonce) {
        if (id == null || id.isEmpty()) {
            clearConfirmPending();
            return;
        }
        String known = id.equals(confirmId) ? confirmNonce : "";
        confirmNonce = nonce == null || nonce.isEmpty() ? known : nonce;
        confirmId = id;
        confirmDeadline = SystemClock.elapsedRealtime() + CONFIRM_VALID_MS;
        notifyConfirmChanged();
    }

    static void clearConfirmPending() {
        boolean was = !confirmId.isEmpty();
        confirmId = "";
        confirmNonce = "";
        confirmDeadline = 0;
        if (was) {
            notifyConfirmChanged();
        }
    }

    static boolean isConfirmPending() {
        return !confirmId.isEmpty() && SystemClock.elapsedRealtime() < confirmDeadline;
    }

    static String confirmId() {
        return confirmId;
    }

    /** Nonce de la carte en attente ("" si inconnu ou plus de carte). */
    static String confirmNonce() {
        return confirmNonce;
    }

    private static void notifyConfirmChanged() {
        ServiceHook current = activeHook();
        if (current != null) {
            current.onConfirmPendingChanged();
        }
    }

    private static void notifyHook() {
        ServiceHook current = activeHook();
        if (current != null) {
            current.onActivityBusyChanged();
        }
    }

    /** Publie un nouveau message d'état (fil principal) et prévient la page si elle est là. */
    static void publish(Context context, String newMessage) {
        String next = newMessage == null ? "" : newMessage;
        if (!next.equals(message)) {
            message = next;
            pushToActivity(context);
        }
    }

    static void pushToActivity(Context context) {
        ActivityLink current = link;
        if (current != null) {
            current.onWakeState(stateJson(context));
        }
    }

    /** État pour la page ; {@code wakePhrase} (« hey » / « nom ») sert aux textes qui citent le mot d'éveil. */
    static String stateJson(Context context) {
        boolean enabled = isEnabled(context);
        WakeDecision.Mode mode = AppSettings.wakeMode(context);
        try {
            return new JSONObject().put("enabled", enabled).put("running", serviceRunning)
                    .put("message", describe(enabled, mode, AppSettings.assistantName(context))).put("highPrecision", isHighPrecision(context))
                    .put("dictation", describeDictation(isHighPrecision(context)))
                    .put("wakePhrase", mode.setting).put("assistantName", AppSettings.assistantName(context).display)
                    .put("wakeCall", mode.callFor(AppSettings.assistantName(context))).toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    private static String describeDictation(boolean highPrecision) {
        switch (dictationState) {
            case DICTATION_READY:
                return highPrecision ? AppLocale.t(R.string.dict_parakeet) : AppLocale.t(R.string.dict_vosk_off);
            case DICTATION_LOADING:
                return highPrecision ? AppLocale.t(R.string.dict_parakeet_loading)
                        : AppLocale.t(R.string.dict_vosk_off);
            case DICTATION_ABSENT:
                return AppLocale.t(R.string.dict_vosk_no_model);
            case DICTATION_FAILED:
                return AppLocale.t(R.string.dict_vosk_after_failure);
            case DICTATION_OFF:
                return AppLocale.t(R.string.dict_vosk_off);
            default:
                return AppLocale.t(R.string.dict_when_listening_starts);
        }
    }

    private static String describe(boolean enabled, WakeDecision.Mode mode, WakeName name) {
        if (!message.isEmpty()) {
            return message;
        }
        if (!enabled) {
            return AppLocale.t(R.string.wake_state_off);
        }
        if (!serviceRunning) {
            return AppLocale.t(R.string.wake_state_waiting);
        }
        String modeText = micMode.stateText();   // vide en continuous : phrase 1.41 inchangée
        if (!modeText.isEmpty()) {
            return modeText;
        }
        if (name != null && !name.isDefault) {
            return mode == WakeDecision.Mode.HEY ? AppLocale.t(R.string.wake_state_hey_call, mode.callFor(name))
                    : AppLocale.t(R.string.wake_state_name, name.display);
        }
        return mode == WakeDecision.Mode.HEY ? AppLocale.t(R.string.wake_state_hey_jarvis) : AppLocale.t(R.string.wake_state_jarvis);
    }
}
