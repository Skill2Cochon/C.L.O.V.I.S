package app.clovis.pocket;

import android.util.Log;

/**
 * Ce que le cœur offre au copilote (1.48, lot A ; remplace {@code WakeService.ServiceSide}, interface
 * {@link CopilotBridge.Service} inchangée). Les états du micro sont lus chez le client attaché (faux sans lui) ; la voix et
 * les livraisons sont celles du cœur. Fil principal.
 */
final class CoreCopilotSide implements CopilotBridge.Service {
    private static final String TAG = "ClovisWake";

    private final ClovisCore core;

    CoreCopilotSide(ClovisCore core) {
        this.core = core;
    }

    @Override
    public boolean isDefaultNameSpeaking() {
        return core.voice().isDefaultNameSpeaking();
    }

    @Override
    public boolean capturing() {
        CoreMicClient client = core.client();
        return client != null ? client.capturing() : WakeBus.captureActive || WakeBus.commandCaptureActive;
    }

    @Override
    public boolean replyArmed() {
        CoreMicClient client = core.client();
        return client != null && client.replyArmed();
    }

    @Override
    public boolean followUpPending(long now) {
        CoreMicClient client = core.client();
        return client != null ? client.followUpPending(now) : WakeBus.followUp.hasPending(now);
    }

    /** Constat C2 : sans client, la voix prête suffit ; avec lui, la règle d'avant (ses modèles chargés). */
    @Override
    public boolean modelsReady() {
        CoreMicClient client = core.client();
        return CoreRoute.serviceReady(core.voice().ready(), client != null, client != null && client.modelsReady());
    }

    @Override
    public void say(String text) {
        core.voice().say(text);
    }

    @Override
    public void stopServiceVoice() {
        core.voice().stopQuestionVoice();
    }

    /** La veille tient le micro avec le mot d'éveil : le fil de veille peut porter la fenêtre « parle ». */
    @Override
    public boolean standbyRunning() {
        CoreMicClient client = core.client();
        return client != null && client.standbyWakeWord() && WakeBus.wakeWordActive;
    }

    @Override
    public boolean micTaken() {
        CoreMicClient client = core.client();
        return ParleWindowPlan.micTaken(WakeBus.listening, core.mic().blocksStandby(),
                WakeBus.captureActive || WakeBus.commandCaptureActive, WakeBus.isConfirmPending(),
                WakeBus.hasManualRequest(), client != null && client.standbyRunning() && !client.standbyWakeWord(),
                WakeBus.activityMic);
    }

    /** Micro court : le bail Vosk (et le détecteur de l'empreinte) se prennent pendant que la question est dite. */
    @Override
    public void preparePresence(ParleWindowPlan.Mode mode) {
        if (CoreRoute.presenceTarget(mode, core.client() != null) == CoreRoute.Presence.OWN_MIC) {
            core.parle().prepare(mode);
        }
    }

    /** Fil de veille du client (empreinte ou grammaire seule) ou micro court du cœur (lot B). */
    @Override
    public void requestPresence(ParleWindowPlan.Mode mode) {
        CoreMicClient client = core.client();
        switch (CoreRoute.presenceTarget(mode, client != null)) {
            case CLIENT:
                client.requestPresence(mode);
                return;
            case OWN_MIC:
                core.parle().open(mode);
                return;
            default:
                Log.i(TAG, "copilote : fenêtre « parle » non ouverte (aucun mode)");
                core.main().post(() -> core.copilot().onPresenceResult(PresenceWindow.Result.INTERRUPTED));
        }
    }

    @Override
    public void runDelivery(String id, boolean locked, String via, String voiceCheck) {
        core.runs().runDelivery(id, locked, via, voiceCheck);
    }
}
