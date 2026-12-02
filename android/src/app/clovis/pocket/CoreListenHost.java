package app.clovis.pocket;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Ce que le cœur offre à l'écoute muette (1.48, lot A ; remplace {@code WakeService.ListenHost}). Le transcripteur est
 * celui du processus ({@link SttHolder}), le micro passe par {@link MicArbiter} : la veille du client attaché est arrêtée
 * avant que l'écoute ne le prenne, et ne reprend qu'au rendu du micro. Sans client, rien à arrêter.
 */
final class CoreListenHost implements ListenDriver.Host {
    private static final String TAG = "ClovisListen";
    private static final long STANDBY_STOP_WAIT_S = 3;

    private final ClovisCore core;
    private final Context context;
    private final Handler main;
    /** Jeton LISTEN de l'arbitre (0 : aucun). Tout fil, sous le verrou de l'arbitre pour la décision. */
    private volatile long listenToken;

    CoreListenHost(ClovisCore core, Context context, Handler main) {
        this.core = core;
        this.context = context;
        this.main = main;
    }

    @Override
    public Context context() {
        return context;
    }

    @Override
    public Handler main() {
        return main;
    }

    @Override
    public boolean parakeetReady() {
        return core.stt().ready();
    }

    @Override
    public ListenTranscriber.Engine parakeetEngine() {
        return core.stt().engine();
    }

    @Override
    public Executor decoder() {
        return core.stt().decoder();
    }

    @Override
    public boolean serverBusy() {
        CopilotBridge bridge = core.bridge();
        return bridge != null && bridge.serverBusy();
    }

    /** Début : Clovis se tait et la veille rend le micro. Fin : le micro est rendu, la veille reprend. Fil principal. */
    @Override
    public void listeningChanged(boolean listening) {
        main.post(() -> {
            if (core.stopped()) {
                return;
            }
            if (listening) {
                core.runs().bump();
                core.voice().clearQueue();
                core.voice().markIdle();
                CoreMicClient client = core.client();
                if (client != null) {
                    client.dropSpeechFollowUp();
                }
                WakeBus.followUp.cancelPending();
                core.voice().stopEngine();
                core.copilot().cancelQuestion();
            } else {
                releaseListen();
            }
            CoreMicClient client = core.client();
            if (client != null) {
                client.onListening(listening);
            }
        });
    }

    /** 1.48 (L5) : phrase fixe après une action d'office (l'écoute est finie : la voix du cœur peut parler). */
    @Override
    public void sayAuto(String text) {
        main.post(() -> {
            if (!core.stopped() && PowerPolicy.reminderAllowed(PowerWatch.saver())) {
                core.voice().say(text);
            }
        });
    }

    /**
     * Vrai seulement si l'arbitre accorde le micro à l'écoute ET, client attaché, si le fil de la veille est bien mort
     * (micro rendu, 3 s au plus) ; sinon le micro est rendu à l'arbitre et l'écoute ne le prend pas.
     */
    @Override
    public boolean awaitStandbyStopped() {
        MicArbiter.Grant grant = core.mic().request(MicArbiter.Owner.LISTEN);
        if (!grant.granted()) {
            Log.i(TAG, "écoute : micro refusé par l'arbitre (" + grant.preempted + ")");
            return false;
        }
        listenToken = grant.token;
        boolean dead = stopStandby();
        if (!dead) {
            releaseListen();
        }
        return dead;
    }

    private boolean stopStandby() {
        // Lot B : la fenêtre « parle » du micro court perd le micro au profit de l'écoute (l'arbitre l'a préemptée).
        if (!core.parle().stopAndWait()) {
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            CoreMicClient client = core.client();
            return client == null || client.stopStandbyChecked();
        }
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicBoolean dead = new AtomicBoolean();
        main.post(() -> {
            try {
                CoreMicClient client = core.client();
                dead.set(client == null || client.stopStandbyChecked());
            } finally {
                done.countDown();
            }
        });
        try {
            if (!done.await(STANDBY_STOP_WAIT_S, TimeUnit.SECONDS)) {
                Log.w(TAG, "écoute : la veille n'a pas rendu le micro en 3 s");
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return dead.get();
    }

    /** Micro de l'écoute rendu (fermeture, échec d'ouverture) : l'arbitre le libère, la veille se réaligne. Tout fil. */
    @Override
    public void micReleased() {
        if (releaseListen()) {
            main.post(() -> {
                CoreMicClient client = core.client();
                if (!core.stopped() && client != null) {
                    client.onListening(WakeBus.listening);
                }
            });
        }
    }

    private boolean releaseListen() {
        long token = listenToken;
        if (token == 0) {
            return false;
        }
        boolean freed = core.mic().release(MicArbiter.Owner.LISTEN, token);
        if (freed) {
            listenToken = 0;
        }
        return freed;
    }

    /** 1.42 : corps de /api/settings (fil d'E/S) ; l'état n'est touché que sur le fil principal. */
    @Override
    public void serverSettingsSeen(Map<String, Object> body) {
        final MicMode seen = MicMode.fromSettings(body);
        main.post(() -> {
            if (core.stopped()) {
                return;
            }
            CoreMicClient client = core.client();
            if (client != null) {
                client.onServerMicMode(seen);   // chemin d'avant : le service garde son cache et son mode
            } else if (seen != null) {
                AppSettings.rememberListenMode(context, seen);   // sans service : le cache est tenu pour son démarrage
            }
        });
    }

    @Override
    public boolean needsFirstRead() {
        return AppSettings.listenModeSeen(context).isEmpty();
    }

    @Override
    public void beep() {
        main.post(() -> core.beeper().beep(false));
    }

    @Override
    public void wantStt(SttLeasePlan.Owner owner) {
        core.stt().acquire(owner);
    }

    @Override
    public void releaseStt(SttLeasePlan.Owner owner) {
        core.stt().release(owner);
    }

    @Override
    public boolean sttLoading() {
        return core.stt().loading();
    }
}
