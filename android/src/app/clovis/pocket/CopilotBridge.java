package app.clovis.pocket;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Lien entre {@link WakeService} et le copilote : implémente {@link CopilotCoordinator.Host} à partir d'une interface
 * étroite du service, tient le registre des exécutions sans interface en cours et fait le contrôle de dernière seconde
 * quand la voix du service sort la question de sa file. Fil principal seulement.
 */
final class CopilotBridge implements CopilotCoordinator.Host {
    /** Ce que le service offre au copilote (fil principal). */
    interface Service {
        boolean isDefaultNameSpeaking();

        boolean capturing();

        boolean replyArmed();

        boolean followUpPending(long now);

        boolean modelsReady();

        void say(String text);

        void stopServiceVoice();

        /** La veille du mot d'éveil tient le micro avec le mot d'éveil actif (lot B : plan de la fenêtre « parle »). */
        boolean standbyRunning();

        /** Le micro est pris par autre chose que la veille (écoute, capture, carte, bouton micro, séance sans mot d'éveil). */
        boolean micTaken();

        /** La question part : charger ce que la fenêtre « parle » demandera (modèle Vosk, détecteur de l'empreinte). */
        void preparePresence(ParleWindowPlan.Mode mode);

        /** Ouvre la fenêtre « parle » : fil de veille ou micro court selon le mode (et relance la veille si besoin). */
        void requestPresence(ParleWindowPlan.Mode mode);

        /** Exécution sans interface de la livraison (nouvelle génération, file vidée, exécution protégée). */
        void runDelivery(String id, boolean locked, String via, String voiceCheck);
    }

    private static final String TAG = "ClovisWake";

    private final Service service;
    private final Context context;
    private final CopilotCoordinator coordinator;
    /** Exécutions sans interface en cours : numéro de run -> heure d'ajout. */
    private final Map<Integer, Long> executions = new HashMap<>();
    /** Dernier état « serveur occupé » vu par le copilote (lu par l'écoute muette avant d'armer). */
    private volatile boolean lastServerBusy;

    CopilotBridge(Context context, Handler main, Service service) {
        this.service = service;
        this.context = context.getApplicationContext();
        this.coordinator = new CopilotCoordinator(context, main, this);
    }

    CopilotCoordinator coordinator() {
        return coordinator;
    }

    /** Vrai si le serveur travaillait déjà sur une demande au dernier contrôle du copilote. */
    boolean serverBusy() {
        return lastServerBusy;
    }

    void executionStarted(int run) {
        executions.put(run, SystemClock.elapsedRealtime());
    }

    void executionEnded(int run) {
        executions.remove(run);
        RunDeadline.Activity.forget(run);
    }

    /**
     * Exécutions en cours, sans celles que la règle du délai glissant déclare périmées (RunDeadline : HEADLESS_RUN_MS après
     * le dernier événement, garde absolu HEADLESS_RUN_MAX_MS) : filet si leur fin n'arrive jamais.
     */
    private int activeExecutions(long now) {
        Iterator<Map.Entry<Integer, Long>> it = executions.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Long> entry = it.next();
            if (RunDeadline.expired(entry.getValue(), RunDeadline.Activity.last(entry.getKey()), now)) {
                it.remove();
            }
        }
        return executions.size();
    }

    @Override
    public CopilotQuiet.Inputs internalState(CopilotWatcher.Snapshot last) {
        long now = SystemClock.elapsedRealtime();
        lastServerBusy = last.busy;
        return new CopilotQuiet.Inputs(last.enabled, service.modelsReady(), service.isDefaultNameSpeaking(),
                service.capturing(), WakeBus.isConfirmPending(), service.replyArmed(), service.followUpPending(now),
                activeExecutions(now) > 0, last.busy, last.awaiting, WakeBus.isActivityBusy(),
                coordinator.audioMode(), coordinator.ringerMode(), coordinator.interruptionFilter(),
                coordinator.quietVibrate(), WakeBus.listening);
    }

    @Override
    public boolean sayQuestion(String text) {
        String reason = coordinator.phoneReasonNow();
        if (reason != null) {
            Log.i(TAG, "copilote : question retirée (" + reason + ")");
            return false;
        }
        service.say(text);
        return true;
    }

    /**
     * Appelé par la voix du service juste avant de dire une phrase de sa file. Pour la question du copilote : contrôle de
     * dernière seconde (appel, sonnerie, ne pas déranger) et question toujours d'actualité ; faux = phrase retirée.
     */
    boolean mayStartSpeech(String text) {
        if (!PresenceGate.isQuestion(text)) {
            return true;
        }
        if (coordinator.phase() != PresenceGate.Phase.ASKING) {
            Log.i(TAG, "copilote : question retirée (annulée)");
            return false;
        }
        if (service.capturing()) {
            // « Clovis » en cours de vérification ou commande en cours de capture : la question couperait la veille.
            coordinator.onQuestionWithdrawn("ecoute");
            return false;
        }
        String reason = coordinator.phoneReasonNow();
        if (reason != null) {
            coordinator.onQuestionWithdrawn(reason);
            return false;
        }
        coordinator.onQuestionStarted();
        OwnLine.post(context, OwnLine.COPILOT_QUESTION, text);   // 1.69 : la phrase dite s'écrit aussi dans le fil
        return true;
    }

    @Override
    public boolean standbyRunning() {
        return service.standbyRunning();
    }

    @Override
    public boolean micTaken() {
        return service.micTaken();
    }

    @Override
    public void preparePresence(ParleWindowPlan.Mode mode) {
        service.preparePresence(mode);
    }

    @Override
    public void openPresenceWindow(ParleWindowPlan.Mode mode) {
        service.requestPresence(mode);
    }

    @Override
    public void deliver(String id, String via, String voiceCheck) {
        service.runDelivery(id, coordinator.deviceLocked(), via, voiceCheck);
    }

    @Override
    public void say(String text) {
        service.say(text);
    }

    @Override
    public void stopQuestionVoice() {
        service.stopServiceVoice();
    }
}
