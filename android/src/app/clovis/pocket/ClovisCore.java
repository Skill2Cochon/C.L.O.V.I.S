package app.clovis.pocket;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * Hôte toujours présent de Clovis (1.48, lot A), possédé par {@link BridgeService} (premier plan {@code specialUse},
 * START_STICKY, même processus que le service du mot d'éveil). Il possède la voix, les exécutions sans interface, le
 * copilote, la boîte d'envoi, le canal d'attente, l'économiseur, le verrou, l'écoute muette et le crochet du contrôle de
 * voix : tout marche mot d'éveil coupé. {@code WakeService} ne garde que le mot d'éveil et la dictée ; il s'attache comme
 * client du micro ({@link CoreMicClient}). Fil principal seulement. Journal : états et classes, jamais de contenu.
 */
final class ClovisCore {
    private static final String TAG = "ClovisCore";

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MicArbiter mic = new MicArbiter();
    private SttHolder stt;
    private VoskHolder vosk;
    private ParleMic parle;
    private Beeper beeper;
    private CoreVoice voice;
    private CoreRuns runs;
    private CopilotBridge bridge;
    private CopilotCoordinator copilot;
    private OutboxWatcher outbox;
    private TopoCoordinator topo;
    private WaitWatcher waiter;
    private DeviceLockReporter lockReporter;
    private RoutineSignals routineSignals;
    private ListenDriver listenDriver;
    private boolean lockWatchOk = true;
    private volatile CoreMicClient client;
    private volatile boolean stopped;

    private ClovisCore(Context context) {
        this.context = context;
    }

    /** Crée et démarre le cœur (ordre A.7 du plan), puis le publie : les clients en attente s'attachent. */
    static ClovisCore start(Context service) {
        ClovisCore core = new ClovisCore(service);
        try {
            core.begin();
        } catch (RuntimeException e) {
            // Reprise 2 : démarrage atomique. Ce qui a déjà démarré (attente, copilote, boîte d'envoi, économiseur…) est
            // arrêté ici, sinon un second cœur doublerait le canal d'attente au prochain essai.
            try {
                core.stop();
            } catch (RuntimeException cleanup) {
                Log.w(TAG, "cœur : nettoyage après échec (" + cleanup.getClass().getSimpleName() + ")");
            }
            throw e;
        }
        CoreHub.publish(core);
        return core;
    }

    private void begin() {
        // 1. Traces et contrôle du locuteur au niveau du processus (constat C1 : sans le service du mot d'éveil aussi).
        CopilotTrace.init(context.getFilesDir());     // 1.48 (L9) : trace durable files/trace/copilote.log
        WakeStatsBook.init(context);
        CommandGate.install(SpeakerGateFactory.forContext(context));   // 1.48 : contrôle du locuteur (éteint tant que speaker_check = off)
        // 2. Transcripteur (rien n'est chargé sans bail), bip, voix.
        stt = SttHolder.shared(context);
        beeper = new Beeper(context);
        vosk = new VoskHolder(context);   // modèle du micro court de la fenêtre « parle » (lot B), chargé sur bail
        parle = new ParleMic(this, context);
        voice = new CoreVoice(this, context, main);
        runs = new CoreRuns(this, context, main);
        // 3. Copilote, boîte d'envoi, UN seul canal d'attente (1.48, L3).
        bridge = new CopilotBridge(context, main, new CoreCopilotSide(this));
        copilot = bridge.coordinator();
        outbox = new OutboxWatcher(context);
        topo = new TopoCoordinator(this, context, main);   // 1.51 : topo audio du matin
        topo.start();
        waiter = new WaitWatcher(context, copilot.watcher(), outbox);
        waiter.setTopo(topo);
        waiter.start();
        copilot.start();
        outbox.start();
        // 4. Économiseur de batterie d'Android (L7), réparti par le cœur.
        PowerWatch.start(context, () -> main.post(this::onPowerChanged));
        // 5. Verrou du téléphone ; le rappel d'écran est réparti vers le client (il ne s'en sert qu'en conditional).
        lockReporter = new DeviceLockReporter(context);
        try {
            lockReporter.start();
        } catch (RuntimeException e) {
            Log.w(TAG, "verrou : récepteur refusé (" + e.getClass().getSimpleName() + ")");
            lockWatchOk = false;
        }
        lockReporter.setScreenCallback(this::onScreenChanged);
        routineSignals = new RoutineSignals(context, main);   // 1.57 : chargeur, casque, premier déverrouillage
        routineSignals.start();
        routineSignals.setTopoBusy(topo::unlockBusy);   // 1.57 (M5) : la routine du matin attend la fin du topo
        routineSignals.setFollow(id -> runs().followSignal(id));   // 1.61 (G2) : la phrase d'une routine est lue sans la page
        lockReporter.addUnlockCallback(topo::onUnlock);   // 1.51 : USER_PRESENT seul
        lockReporter.addUnlockCallback(routineSignals::onUnlock);
        // 6. Écoute muette (inactive tant que mute_listen est éteint).
        listenDriver = new ListenDriver(new CoreListenHost(this, context, main));
        ListenHub.driver = listenDriver;
        listenDriver.start();
        // 7. Crochet du cœur : STOP, Silence, appui long atteignent la voix même sans le mot d'éveil (constat C3).
        WakeBus.coreHook = new CoreHook(this);
        Log.i(TAG, "cœur démarré");
    }

    /** Arrêt (ordre A.8 du plan), appelé par BridgeService.onDestroy avant le démontage du pont. */
    void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        CoreMicClient attached = client;
        client = null;
        if (attached != null) {
            attached.onCoreStopped();
        }
        if (listenDriver != null) {
            listenDriver.shutdown();   // le micro d'abord
        }
        if (parle != null) {
            parle.stop();   // micro court de la fenêtre « parle »
        }
        CallListenService.end(context);
        if (copilot != null) {
            copilot.stop();
        }
        if (waiter != null) {
            waiter.stop();
        }
        if (topo != null) {
            topo.stop();
        }
        if (outbox != null) {
            outbox.stop();
        }
        PowerWatch.stop(context);
        if (routineSignals != null) {
            routineSignals.stop();
        }
        if (lockReporter != null) {
            lockReporter.stop();
        }
        if (voice != null) {
            voice.release();
        }
        if (runs != null) {
            runs.shutdownNow();
        }
        if (vosk != null) {
            vosk.closeNow();
        }
        ControlSession.resetAll(context);
        main.removeCallbacksAndMessages(null);
        if (WakeBus.coreHook instanceof CoreHook) {
            WakeBus.coreHook = null;
        }
        CoreHub.clear(this);
        Log.i(TAG, "cœur arrêté");
    }

    // ---- client du micro (le service du mot d'éveil)

    void attachMic(CoreMicClient attaching) {
        if (stopped) {
            return;
        }
        client = attaching;
        Log.i(TAG, "client du micro attaché");
    }

    /** Le cœur cesse de router vers lui ; la veille n'a pas de jeton dans l'arbitre (son fil est déjà arrêté). */
    void detachMic(CoreMicClient leaving) {
        if (client == leaving) {
            client = null;
            Log.i(TAG, "client du micro détaché");
        }
    }

    // ---- répartition des événements

    /** 1.48 (L7) : l'économiseur a changé. Client : son code d'avant ; sans lui : file vidée et écoute de suite annulée. */
    private void onPowerChanged() {
        if (stopped) {
            return;
        }
        CoreMicClient attached = client;
        if (attached != null) {
            attached.onPowerChanged();
        } else if (PowerWatch.saver()) {
            WakeBus.followUp.cancelPending();
            voice.clearQueue();
        }
        copilot.powerChanged();
    }

    private void onScreenChanged() {
        CoreMicClient attached = client;
        if (!stopped && attached != null) {
            attached.onScreenChanged();
        }
    }

    // ---- accès

    CoreMicClient client() {
        return client;
    }

    boolean stopped() {
        return stopped;
    }

    Handler main() {
        return main;
    }

    Context appContext() {
        return context.getApplicationContext();
    }

    MicArbiter mic() {
        return mic;
    }

    SttHolder stt() {
        return stt;
    }

    VoskHolder vosk() {
        return vosk;
    }

    ParleMic parle() {
        return parle;
    }

    Beeper beeper() {
        return beeper;
    }

    CoreVoice voice() {
        return voice;
    }

    CoreRuns runs() {
        return runs;
    }

    TopoCoordinator topo() {
        return topo;
    }

    CopilotBridge bridge() {
        return bridge;
    }

    CopilotCoordinator copilot() {
        return copilot;
    }

    /** Faux si le récepteur d'écran a été refusé : conditional se tient alors comme on_demand (règle d'avant). */
    boolean lockWatchOk() {
        return lockWatchOk;
    }
}
