package app.clovis.pocket;

import android.content.Context;
import android.os.Handler;
import android.util.Log;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Exécutions sans interface, livraisons du copilote et arrêt complet, déplacés à l'identique depuis {@code WakeService}
 * (1.48, lot A) : ils vivent dans le cœur et marchent mot d'éveil coupé. Ce qui touche au micro est confié au client
 * attaché, au même endroit qu'avant ({@link CoreMicClient#onVoiceCut}, {@link CoreMicClient#expectAnswer}). Sans client,
 * une réponse qui attend une réponse ne rouvre aucun micro (une ligne de journal). Fil principal.
 */
final class CoreRuns {
    private static final String TAG = "ClovisWake";

    private final ClovisCore core;
    private final Context app;
    private final Handler main;
    private final AtomicInteger runGeneration = new AtomicInteger();
    /** 1.61 (G2) : générations des suivis de routine, décrémentées (-1, -2…) : jamais la clé d'une exécution normale. */
    private final AtomicInteger signalRuns = new AtomicInteger();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private volatile boolean stopped;

    CoreRuns(ClovisCore core, Context context, Handler main) {
        this.core = core;
        this.app = context.getApplicationContext();
        this.main = main;
    }

    /** Les exécutions plus anciennes ne lisent plus rien (sans toucher à la voix). */
    int bump() {
        signalRuns.decrementAndGet();       // 1.61 (relecture) : la page prend la main, le suivi d'une routine aussi s'arrête
        return runGeneration.incrementAndGet();
    }

    void shutdownNow() {
        stopped = true;
        pool.shutdownNow();
    }

    /** Une commande du mot d'éveil exécutée sans interface. */
    void runHeadless(String command, String traceId, String voiceCheck) {
        final int run = beginRun();
        core.copilot().cancelQuestion();
        HeadlessRun.Sink sink = newSink(runGeneration, run, "");
        execute(run, () -> new HeadlessRun(app, sink, runGeneration, run).run(command, traceId, voiceCheck), traceId);
    }

    /**
     * 1.61 (G2) : une routine lancée par un signal ({@code pris: true}) parle même si la page ne vit pas : suit les
     * événements depuis {@code sinceId} et lit la phrase. NE passe PAS par {@code beginRun} (aucune voix coupée, aucune
     * exécution annulée) ni par {@code execute} (pas d'{@code executionStarted}). Un nouveau suivi annule l'ancien ;
     * une vraie commande ({@code beginRun}, {@code stopEverything}) coupe le suivi.
     */
    void followSignal(int sinceId) {
        final int run = signalRuns.decrementAndGet();
        HeadlessRun.Sink sink = newSink(signalRuns, run, "");
        try {
            pool.execute(() -> new HeadlessRun(app, sink, signalRuns, run).follow(sinceId));
        } catch (RejectedExecutionException e) {
            Log.i(TAG, "suivi de routine ignoré : cœur arrêté");
        }
    }

    /** Livraison d'un dossier du copilote (nouvelle génération, file vidée, exécution protégée). */
    void runDelivery(String id, boolean locked, String via, String voiceCheck) {
        final int run = beginRun();
        HeadlessRun.Sink sink = newSink(runGeneration, run, via);
        execute(run, () -> new HeadlessRun(app, sink, runGeneration, run).deliver(id, locked, via, voiceCheck), "");
    }

    /** Nouvelle exécution sans interface : les plus anciennes ne lisent plus rien, la voix du service se tait. */
    private int beginRun() {
        final int run = runGeneration.incrementAndGet();
        signalRuns.decrementAndGet();       // 1.61 : une vraie commande coupe le suivi d'une routine
        core.voice().clearQueue();
        core.voice().markIdle();
        CoreMicClient client = core.client();
        if (client != null) {
            client.dropSpeechFollowUp();
        }
        core.voice().stopEngine();
        if (client != null) {
            client.onVoiceCut();
        }
        return run;
    }

    /**
     * Arrêt complet (« Jarvis, stop », ordre de silence, widget), MUET depuis la 1.66 : le serveur ne dit rien
     * ({@code /api/stop {"silence": true}}), l'écoute de suite est annulée et bloquée 3 s, la file du serveur est gardée.
     */
    void stopEverything(boolean measured) {
        if (measured) WakeStatsBook.onStop();
        ControlSession.onUserStopped(app);
        CoreMicClient client = core.client();
        if (client != null) {
            client.breakGestureChain();
        }
        WakeBus.voiceTrace.forgetCommand();
        core.copilot().cancelQuestion();
        WakeBus.clearConfirmPending();
        WakeBus.followUp.cancelPending();
        WakeBus.pageHold.disarm();          // 1.66 : la page ne tient plus le micro pour une réponse
        WakeBus.blockFollowUp();
        runGeneration.incrementAndGet();
        signalRuns.decrementAndGet();       // 1.61 : « stop » coupe aussi le suivi d'une routine
        core.voice().clearQueue();
        core.voice().markIdle();
        client = core.client();
        if (client != null) {
            client.dropSpeechFollowUp();
        }
        core.voice().stopEngine();
        if (client != null) {
            client.onVoiceCut();
        }
        Runnable pageStop = WakeBus.pageVoiceStop;
        if (pageStop != null) {
            pageStop.run();
        }
        final String key = new PairingStore(app).key();
        try {
            pool.execute(() -> {
                try {
                    // 1.66 : arrêt muet, quelle que soit la source (voix, widget) ; le serveur n'annonce plus rien.
                    ClovisHttp.postJson("/api/stop", key, new JSONObject().put("silence", true), Config.HTTP_TIMEOUT_MS);
                } catch (IOException | JSONException e) {
                    Log.w(TAG, "arrêt non transmis : " + e.getClass().getSimpleName());
                }
            });
        } catch (RejectedExecutionException e) {
            Log.w(TAG, "arrêt non transmis : cœur arrêté");
        }
    }

    /** Comme avant : si l'exécuteur refuse, la tentative de trace se ferme en « rejete ». */
    private void execute(int run, Runnable work, String traceId) {
        CopilotBridge bridge = core.bridge();
        bridge.executionStarted(run);
        try {
            pool.execute(() -> {
                try {
                    work.run();
                } finally {
                    main.post(() -> {
                        bridge.executionEnded(run);
                        core.copilot().reconsider();
                    });
                }
            });
        } catch (RejectedExecutionException e) {
            RequestLog.end(traceId, RequestTrace.Code.REJETE);
            bridge.executionEnded(run);
        }
    }

    private HeadlessRun.Sink newSink(AtomicInteger gen, int run, String via) {
        return new HeadlessRun.Sink() {
            @Override
            public boolean say(String eventId, String text) {
                // Exécution périmée : ne pas réclamer la réponse, la page doit pouvoir la lire.
                if (stopped || gen.get() != run || !SpokenLedger.claim(eventId)) {
                    return false;
                }
                main.post(() -> {
                    if (!stopped && gen.get() == run) {
                        core.voice().say(text);
                    }
                });
                return true;
            }

            @Override
            public void expectAnswer() {
                main.post(() -> {
                    if (!stopped && gen.get() == run) {
                        CoreMicClient client = core.client();
                        if (client != null) {   // écoute de suite : seulement par le micro du client
                            client.expectAnswer();
                        } else {
                            Log.i(TAG, "écoute de suite impossible : veille arrêtée");
                        }
                    }
                });
            }

            @Override
            public void askConfirm(String idText, boolean numericId, String summary) {
                WakeNotifier.showConfirm(app, idText, numericId, summary);
            }

            @Override
            public void confirmPending(String id, String nonce) {
                main.post(() -> {
                    if (!stopped) {
                        WakeBus.setConfirmPending(id, nonce);
                    }
                });
            }

            @Override
            public void deliveryStatus(int status, String state) {
                main.post(() -> core.copilot().onDeliveryStatus(via, status, state));
            }
        };
    }
}
