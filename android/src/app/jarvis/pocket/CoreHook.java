package app.jarvis.pocket;

/**
 * Crochet du cœur (1.48, lot A, constat C3) : ce que l'activité, le widget et l'appui long demandent quand le service du
 * mot d'éveil ne tourne pas. Quand il tourne, SON crochet ({@code WakeBus.hook}) sert seul, exactement comme avant
 * ({@link WakeBus#activeHook}) : jamais les deux. Ici, seulement la part sans micro (voix, copilote, arrêt). Fil
 * principal sauf mention.
 */
final class CoreHook implements WakeBus.ServiceHook {
    private final JarvisCore core;

    CoreHook(JarvisCore core) {
        this.core = core;
    }

    @Override
    public void onActivityBusyChanged() {
        core.copilot().reconsider();
    }

    @Override
    public void onManualRequested() {
        // Sans service du mot d'éveil, aucun micro de veille ne sert l'écoute manuelle (la page passe par la dictée Google).
    }

    @Override
    public void onConfirmPendingChanged() {
        if (core.stopped()) {
            return;
        }
        if (!WakeBus.isConfirmPending()) {
            WakeNotifier.cancelConfirm(core.appContext());
        }
        core.copilot().reconsider();
    }

    @Override
    public void onFollowUpRequested() {
        // Jamais atteint sans le service (requestFollowUp s'arrête avant) ; rien à ouvrir.
    }

    @Override
    public void onHighPrecisionChanged() {
        core.stt().onHighPrecisionChanged();
    }

    @Override
    public void onStopServiceVoice() {
        core.main().post(() -> {
            if (core.stopped()) {
                return;
            }
            core.runs().bump();
            core.voice().silence();
            core.copilot().cancelQuestion();
        });
    }

    @Override
    public void onPageForeground() {
        core.copilot().onUserGesture();
        core.copilot().reconsider();
    }

    @Override
    public boolean isServiceSpeaking() {
        return !core.stopped() && core.voice().isServiceSpeaking();
    }

    @Override
    public void onSilenceRequested() {
        if (core.stopped()) {
            return;
        }
        // Même effet que STOP côté voix, sans /api/stop : le travail en cours n'est pas annulé.
        WakeStatsBook.onStop();
        core.copilot().cancelQuestion();
        WakeBus.followUp.cancelPending();
        core.voice().clearQueue();
        core.voice().markIdle();
        core.voice().cancelGuard();
        core.voice().stopEngine();
    }

    @Override
    public void onFollowUpHoldChanged() {
        // Aucun micro tenu sans le service.
    }

    /** Widget : arrêt complet, comme le service le fait (tout fil). */
    @Override
    public void onStopRequested() {
        core.main().post(() -> {
            if (!core.stopped()) {
                core.runs().stopEverything(true);
            }
        });
    }
}
