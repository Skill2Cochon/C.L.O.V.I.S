package app.clovis.pocket;

import android.Manifest;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Veille du mot d'éveil : empreinte vocale apprise de l'utilisateur si elle existe, sinon modèle « hey jarvis »
 * (openWakeWord, ONNX), alimentés par notre propre AudioRecord, donc silencieux. Après détection, le MÊME AudioRecord
 * (jamais coupé) alimente la transcription locale Vosk : la commande dite d'une traite après le mot d'éveil est captée.
 * La logique du service tourne sur le fil principal ; la lecture du micro (veille puis commande) et le chargement
 * des modèles ont leur propre fil. Journal : uniquement des scores et des états, jamais d'audio ni de texte.
 */
public final class WakeService extends Service {
    static final String ACTION_STOP = "app.clovis.pocket.WAKE_STOP";

    private static final String TAG = "ClovisWake";
    private static final int WINDOW_CHUNKS = 60;
    private static final int SETTINGS_REFRESH_CHUNKS = 12;
    private static final long REFRACTORY_MS = 2000;
    private static final long MIC_RETRY_MS = 3000;
    private static final long REPLY_VALID_MS = 5000;
    private static final long ARM_SETTLE_MS = 700;
    private static final int MAX_FAILURES_IN_WINDOW = 3;
    private static final long FAILURE_WINDOW_MS = 120000;
    private static final long MANUAL_EXPIRY_MARGIN_MS = 100;
    private static final long FOLLOW_UP_EXPIRY_MARGIN_MS = 100;
    private static final String STATE_LISTENING = "listening";
    private static final String STATE_IDLE = "idle";
    private static final String MSG_NOTHING_HEARD = AppLocale.t(R.string.speech_nothing_heard);
    private static final long RESUME_DELAY_MS = 400;
    /** 1.42 : une lecture de réglages faite moins de 20 s après l'appel de la page lui est attribuée (origine « page »). */
    private static final long PAGE_ORIGIN_MS = 20000;
    private static final long THREAD_JOIN_MS = 1000;
    private static final int SAMPLE_RATE = 16000;
    // Tampon interne de l'AudioRecord : 16 blocs de 80 ms (1,28 s), pour ne rien perdre pendant l'étage 2.
    private static final int BUFFER_CHUNKS = 16;
    private static final int RING_SAMPLES = SAMPLE_RATE * 2;
    private static final int VERIFY_SAMPLES = SAMPLE_RATE * 16 / 10;
    // Blocs lus après le déclenchement de l'étage 1 (4 × 80 ms = 320 ms) pour que le vérificateur entende la fin du mot.
    private static final int POST_TRIGGER_BLOCKS = 4;
    private static final int BEEP_MS = Beeper.BEEP_MS;
    private static final String ASSET_DIR = "wake/";
    private static final String MODEL_EMBEDDING = "embedding_model.onnx";
    private static final String MODEL_WAKE = "hey_jarvis_v0.1.onnx";
    private static final String MSG_MIC_DENIED = AppLocale.t(R.string.mic_denied);
    private static final String MSG_START_BLOCKED = AppLocale.t(R.string.wake_start_blocked);
    private static final String MSG_PAUSED = AppLocale.t(R.string.wake_paused);
    private static final String MSG_MIC_BUSY = AppLocale.t(R.string.wake_mic_busy_retry);
    private static final String MSG_DETECTOR_FAILED = AppLocale.t(R.string.wake_detector_failed);
    private static final String MSG_LISTEN_RETRY = AppLocale.t(R.string.wake_listen_retry);
    private static final String MSG_LISTEN_FAILED = AppLocale.t(R.string.wake_listen_failed);
    private static final String MSG_MANUAL_BUSY = AppLocale.t(R.string.wake_manual_busy);
    private static final String MSG_STT_PREPARING = AppLocale.t(R.string.wake_stt_preparing);
    private static final String MSG_PARAKEET_FAILED = AppLocale.t(R.string.wake_parakeet_failed);
    private static final String MSG_DICTATION_LIMIT = AppLocale.t(R.string.wake_dictation_limit);
    private static final long NOTICE_MS = 8000;
    private static final String MSG_STT_FAILED = AppLocale.t(R.string.wake_stt_failed);
    private static final String MSG_NO_CORE = AppLocale.t(R.string.wake_no_core);
    /** 1.48 (lot A) : attente du cœur au démarrage (BridgeService lancé au besoin) avant d'abandonner. */
    private static final long CORE_WAIT_MS = 5000;

    private final Handler main = new Handler(Looper.getMainLooper());
    // 1.48 (lot A) : la voix, les exécutions sans interface, le copilote, la boîte d'envoi, le canal d'attente,
    // l'économiseur, le verrou et l'écoute muette appartiennent au cœur (ClovisCore, possédé par BridgeService) ; ce
    // service ne garde que le mot d'éveil et la dictée, et s'y attache comme client du micro.
    private volatile ClovisCore core;
    private final CoreMicClient client = new WakeClient();
    private final Runnable attachTask = this::attach;
    private final Runnable coreWaitTask = this::onCoreWaitExpired;
    private boolean attachedOnce;
    // Pool du service : chargement des modèles, verdicts, purge des captures (les exécutions sont au cœur).
    private final ExecutorService pool = Executors.newCachedThreadPool();
    /** 1.48 (lot A) : Parakeet et son fil de calcul appartiennent au processus ({@link SttHolder}, bail WAKE). */
    private SttHolder stt;
    private Beeper beeper;

    // Lus aussi par le fil du micro (baseNow) : volatiles.
    private volatile HotwordDetector detector;
    private volatile CommandTranscriber transcriber;
    /** Avis passager affiché dans l'état de la page ; effacé après NOTICE_MS (fil principal). */
    private String notice = "";
    private StandbyThread standby;
    private boolean started;
    private volatile boolean destroyed;
    /** Question en attente de la fin de la parole : l'écoute de suite n'est demandée qu'alors (fil principal). */
    // Lu aussi par le fil du micro (MicPlan.Demand) : volatile.
    private volatile boolean followUpAfterSpeech;
    // 1.42 : mode d'écoute du micro de veille (fil principal ; miroir volatile dans WakeBus.micMode).
    private MicMode micMode = MicMode.CONTINUOUS;
    // 1.42 : état d'écran, relu seulement en conditional (null sinon : MicPlan l'ignore).
    private MicPlan.Screen screen;
    // 1.42 : dernier geste au micro (bouton, widget, appui long) ; une écoute de suite n'est légitime que dans les 2 min.
    private volatile long gestureChainAt;
    // 1.42 : le récepteur d'écran est enregistré ; sinon conditional se comporte comme on_demand (l'écran ne se relit pas).
    private boolean screenWatchOk = true;
    // 1.42 : instant de la demande qui a fait naître la séance (0 = déjà journalisée) : « micro ouvert à la demande en N ms ».
    private volatile long demandAt;
    private boolean micModeUnknownLogged;
    private volatile long lastTriggerMs;
    // Fenêtre de réponse « oui / non » : une seule fois par carte, consommée par le fil de veille.
    private final AtomicReference<String> replyRequest = new AtomicReference<>();
    // Copilote proactif : la logique est dans CopilotBridge / CopilotCoordinator / PresenceTap. 1.48 (lot A) : simples
    // références vers ceux du cœur, posées à l'attache (lues aussi par le fil du micro : volatiles).
    private volatile CopilotBridge bridge;
    private volatile CopilotCoordinator copilot;
    private final AtomicBoolean presenceRequest = new AtomicBoolean();
    private volatile long presenceRequestedAt;
    /** Lot B : la fenêtre demandée se fait en grammaire seule (aucune empreinte « parle ») par le fil de veille. */
    private volatile boolean presenceGrammar;
    private volatile long replyArmedAt;
    private String replyOfferedId = "";
    // Carte d'accord pour laquelle la capture en cours a été ouverte ; la capture est jetée si elle disparaît.
    private volatile String captureCardId = "";
    private volatile boolean captureCardLost;
    private volatile StandbyThread lastThread;   // lu aussi par le fil du micro court (standbyMicHeld)
    private final ArrayDeque<Long> recentFailures = new ArrayDeque<>();
    // 1.98 : garde micro muet (AUDIO_DEVICE_NONE après appel : PCM strictement à 0) — survit aux relances pour le backoff.
    private final DeadMicGuard deadMic = new DeadMicGuard();

    private final Runnable standbyTask = this::applyStandby;
    private final Runnable armTask = this::maybeArmReply;
    private final Runnable manualExpiryTask = this::onManualExpired;
    private final Runnable followUpExpiryTask = this::onFollowUpExpired;
    private final Runnable clearNoticeTask = this::clearNotice;
    /** 1.27 bis : borne d'un micro tenu (fin de parole jamais signalée) : l'attente périmée, la règle le rend. */
    private final Runnable holdExpiryTask = this::reconsiderHold;

    // ---- démarrage / arrêt

    static void start(Context context) {
        context.startForegroundService(new Intent(context, WakeService.class));
    }

    static void stop(Context context) {
        context.stopService(new Intent(context, WakeService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            WakeBus.setEnabled(this, false);
            WakeBus.publish(this, "");
            stopSelf();
            return START_NOT_STICKY;
        }
        WakeStatsBook.init(this);
        if (!started) {
            begin();
        }
        return START_NOT_STICKY;
    }

    private void begin() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            giveUp(MSG_MIC_DENIED, CoreRoute.giveUpClearsSetting(false));
            return;
        }
        // 1.42 : le mode vu en dernier est lu DANS le service, synchrone, AVANT startForeground : un redémarrage n'ouvre
        // jamais la veille en « à la demande » le temps d'attendre le serveur. Cache absent : continuous (comme la 1.41).
        stt = SttHolder.shared(this);
        beeper = new Beeper(this);
        micMode = MicMode.atStart(AppSettings.listenModeSeen(this));
        WakeBus.micMode = micMode;
        refreshWakeWord();
        try {
            startForeground(WakeNotifier.ID_FOREGROUND, WakeNotifier.foreground(this, micMode),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (RuntimeException e) {
            Log.w(TAG, "startForeground refusé : " + e.getClass().getSimpleName());
            giveUp(MSG_START_BLOCKED, CoreRoute.giveUpClearsSetting(false));
            return;
        }
        String startLine = MicMode.startLine(micMode, MicMode.ORIGIN_CACHE);
        if (startLine != null) {
            Log.i(TAG, startLine);
        }
        started = true;
        // 1.48 (lot A) : le cœur (BridgeService) porte la voix, le copilote, la boîte d'envoi, le canal d'attente,
        // l'économiseur, le verrou et l'écoute muette ; ce service s'y attache comme client du micro.
        CoreHub.whenReady(attachTask);
        if (!attachedOnce) {
            try {
                BridgeService.start(this);
            } catch (RuntimeException e) {
                Log.w(TAG, "pont non lancé : " + e.getClass().getSimpleName());
            }
            main.postDelayed(coreWaitTask, CORE_WAIT_MS);
        }
    }

    /** Sans cœur 5 s après le démarrage : le service s'arrête avec un message d'état (aucun redémarrage automatique). */
    private void onCoreWaitExpired() {
        if (!destroyed && !attachedOnce) {
            CoreHub.cancel(attachTask);
            Log.w(TAG, "cœur absent : veille arrêtée");
            giveUp(MSG_NO_CORE, CoreRoute.giveUpClearsSetting(true));   // le réglage de l'utilisateur reste allumé
        }
    }

    /** S'attache au cœur (premier passage : suite de l'ancien begin ; après un arrêt du cœur : nouvelles références). */
    private void attach() {
        ClovisCore ready = CoreHub.core;
        if (destroyed || ready == null) {
            return;
        }
        main.removeCallbacks(coreWaitTask);
        core = ready;
        bridge = ready.bridge();
        copilot = ready.copilot();
        ready.attachMic(client);
        if (attachedOnce) {
            Log.i(TAG, "rattaché au nouveau cœur");
            applyStandby();
            return;
        }
        attachedOnce = true;
        WakeBus.serviceRunning = true;
        WakeBus.hook = new Hook();
        if (!ready.lockWatchOk()) {
            // Sans récepteur d'écran, conditional ne peut pas suivre le verrouillage : il se tient comme on_demand.
            screenWatchOk = false;
            refreshWakeWord();
        }
        final Context appContext = getApplicationContext();
        pool.execute(() -> CaptureStore.purgeOld(appContext));
        WakeBus.publish(this, MSG_STT_PREPARING);
        WakeBus.pushToActivity(this);
        pool.execute(this::loadDetector);
        pool.execute(this::loadTranscriber);
        syncSttLease();   // 2.18 : Parakeet (~1 Go) chargé seulement si le mot d'éveil est actif ou une séance micro s'ouvre
    }

    /**
     * 1.48 (L7) : l'économiseur de batterie d'Android vient de changer (fil principal). Actif : micro du mot d'éveil
     * fermé et aucune écoute de suite ; retour à la normale : la veille reprend. Aucun seuil propre à Clovis.
     */
    private void onPowerChanged() {
        if (destroyed) {
            return;
        }
        if (PowerWatch.saver()) {
            WakeBus.followUp.cancelPending();
            core.voice().clearQueue();
        }
        applyStandby();   // le copilote est prévenu ensuite par le cœur (même ordre qu'avant)
    }

    /** Arrête le service avec un message d'état ; le désactive sauf si {@code clearSetting} est faux (cœur absent). */
    private void giveUp(String message, boolean clearSetting) {
        if (clearSetting) WakeBus.setEnabled(this, false);
        WakeBus.publish(this, message);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        // 1.48 (lot A) : d'abord se détacher du cœur (il cesse de router vers ce service), puis le démontage du micro.
        CoreHub.cancel(attachTask);
        ClovisCore attached = core;
        if (attached != null) {
            attached.detachMic(client);
        }
        main.removeCallbacksAndMessages(null);
        stopStandby();
        WakeStatsBook.flush();
        StandbyThread running = lastThread;
        if (running != null) {
            running.stopRequested = true;
        }
        HotwordDetector oldDetector = detector;
        CommandTranscriber oldTranscriber = transcriber;
        detector = null;
        transcriber = null;
        if (stt != null) {
            stt.release(SttLeasePlan.Owner.WAKE);   // fermé après 30 s si personne d'autre (appel) ne le tient
        }
        releaseWhenIdle(running, oldDetector, oldTranscriber);
        pool.shutdownNow();
        wakeClip.clear();
        WakeBus.hook = null;
        WakeBus.modelsReady = false;
        WakeBus.serviceRunning = false;
        WakeBus.micMode = MicMode.CONTINUOUS;
        WakeBus.wakeWordActive = true;
        WakeBus.pushToActivity(this);
        super.onDestroy();
    }

    /** Ferme les ressources natives seulement quand le fil audio est réellement terminé (jamais pendant qu'il s'en sert). */
    private void releaseWhenIdle(StandbyThread running, HotwordDetector oldDetector, CommandTranscriber oldTranscriber) {
        if (oldDetector == null && oldTranscriber == null) {
            return;
        }
        new Thread(() -> {
            try {
                if (running != null) {
                    running.join();
                }
            } catch (InterruptedException e) {
                Log.w(TAG, "fermeture différée interrompue");
                return;
            }
            if (oldDetector != null) {
                oldDetector.close();
            }
            if (oldTranscriber != null) {
                oldTranscriber.close();
            }
            Log.i(TAG, "ressources natives fermées");
        }, "clovis-release").start();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---- chargement du détecteur (fil du pool)

    private void loadDetector() {
        try {
            HotwordDetector loaded = new HotwordDetector(readAsset(MODEL_EMBEDDING), readAsset(MODEL_WAKE));
            Log.i("ClovisSpectre", "spectre : calcul Java");
            main.post(() -> onDetectorLoaded(loaded));
        } catch (Exception | LinkageError e) {
            Log.w(TAG, "détecteur : " + e.getClass().getSimpleName());
            main.post(() -> giveUp(MSG_DETECTOR_FAILED, CoreRoute.giveUpClearsSetting(false)));
        }
    }

    private void loadTranscriber() {
        long t0 = SystemClock.elapsedRealtime();
        try {
            File dir = SttModelStore.ensure(this);
            CommandTranscriber loaded = new CommandTranscriber(dir.getAbsolutePath());
            long ms = SystemClock.elapsedRealtime() - t0;
            main.post(() -> onTranscriberLoaded(loaded, ms));
        } catch (Exception | LinkageError e) {
            Log.w(TAG, "transcription : " + e.getClass().getSimpleName());
            main.post(() -> giveUp(MSG_STT_FAILED, CoreRoute.giveUpClearsSetting(false)));
        }
    }

    private void onTranscriberLoaded(CommandTranscriber loaded, long ms) {
        if (destroyed) {
            loaded.close();
            return;
        }
        transcriber = loaded;
        Log.i(TAG, "transcription prête en " + ms + " ms");
        updateModelsReady();
        applyStandby();
    }

    /** L'interrupteur a changé (fil principal) : coupé, on libère Parakeet ; rallumé, on le recharge. */
    private void onHighPrecisionChanged() {
        if (destroyed) {
            return;
        }
        stt.onHighPrecisionChanged();
    }

    /** Parakeet a échoué pendant une dictée (fil principal) : repli sur Vosk, rétrogradation et avis. */
    private void onParakeetFailed() {
        stt.onEngineFailed();
        showNotice(MSG_PARAKEET_FAILED);
    }

    /** Avis passager dans l'état de la page. */
    private void showNotice(String text) {
        notice = text;
        WakeBus.publish(this, text);
        main.removeCallbacks(clearNoticeTask);
        main.postDelayed(clearNoticeTask, NOTICE_MS);
    }

    private void clearNotice() {
        if (!destroyed && !notice.isEmpty() && notice.equals(WakeBus.message)) {
            WakeBus.publish(this, "");
        }
        notice = "";
    }

    /** Moteur de dictée d'une capture (fil audio) : Parakeet s'il est prêt et activé, sinon Vosk. */
    private FreeTranscriber freeEngine(CommandTranscriber vosk) {
        ParakeetTranscriber ready = stt.parakeet();
        if (ready != null && WakeBus.isHighPrecision(this)) {
            return ready;
        }
        return new VoskFreeTranscriber(vosk.model());
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = getAssets().open(ASSET_DIR + name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private void onDetectorLoaded(HotwordDetector loaded) {
        if (destroyed) {
            loaded.close();
            return;
        }
        detector = loaded;
        Log.i(TAG, "détecteur prêt");
        updateModelsReady();
        applyStandby();
    }

    // ---- calcul final de Parakeet, hors du fil audio

    enum CaptureKind { COMMAND, MANUAL, FOLLOW_UP }

    /** 1.48 / lot C : mot d'éveil de la dernière tentative, pour le contrôle du locuteur d'une commande courte. */
    private final WakeClip wakeClip = new WakeClip();

    /** Appelé depuis le fil audio : met le calcul en file sur le fil dédié, qui rend le texte au fil principal. */
    private void submitDecoding(CommandCapture.Result pending, String cardId, CaptureKind kind) {
        final String traceId = pending.traceId;
        try {
            stt.decoder().execute(() -> {
                boolean failed = false;
                String engineText = "";
                try {
                    engineText = pending.decoding.run();
                } catch (RuntimeException | LinkageError e) {
                    failed = true;
                    Log.w(TAG, "dictée : calcul de parakeet en échec (" + e.getClass().getSimpleName() + ")");
                    RequestLog.error(traceId, e);
                }
                final CommandCapture.Result resolved = pending.resolved(engineText, failed,
                        AppSettings.dictationLangGuard(WakeService.this));
                logGuard(resolved);
                final boolean engineFailed = failed;
                main.post(() -> onDecoded(resolved, cardId, kind, engineFailed));
            });
        } catch (RejectedExecutionException e) {
            Log.w(TAG, "dictée : calcul abandonné (service arrêté)");
            RequestLog.end(traceId, RequestTrace.Code.REJETE);
        }
    }

    /** Ligne logcat de la garde de langue, écrite depuis le jugement (nombres et raison seulement, jamais le texte). */
    private static void logGuard(CommandCapture.Result result) {
        LangGuard.Verdict v = result.guard;
        if (v != null) {
            Log.i(TAG, "dictée : garde de langue, parakeet fr " + v.prFr + " en " + v.prEn + ", vosk fr " + v.voskFr
                    + " conf " + String.format(Locale.ROOT, "%.2f", v.voskConf) + ", raison " + v.reason.code.text + ", "
                    + (v.swap ? "texte vosk choisi" : "texte parakeet gardé"));
        }
    }

    /** Fin du calcul (fil principal) : même suite qu'une transcription immédiate. */
    private void onDecoded(CommandCapture.Result result, String cardId, CaptureKind kind, boolean engineFailed) {
        if (destroyed) {
            wakeClip.clear();
            RequestLog.end(result.traceId, RequestTrace.Code.ARRET);
            return;
        }
        if (engineFailed) {
            onParakeetFailed();
        }
        if (result.fellBack) {
            Log.i(TAG, "dictée : texte de secours Vosk utilisé, " + result.text.length() + " caractères");
        }
        if (result.limitReached) {
            showNotice(MSG_DICTATION_LIMIT);
        }
        if (!cardId.isEmpty() && !cardStillPending(cardId)) {
            Log.i(TAG, "commande jetée : la carte a disparu pendant le calcul");
            wakeClip.clear();
            RequestLog.end(result.traceId, RequestTrace.Code.CARTE_DISPARUE);
            return;
        }
        if (result.isEmpty()) {
            wakeClip.clear();
            RequestLog.end(result.traceId, RequestTrace.Code.RIEN_ENTENDU);
            if (kind == CaptureKind.FOLLOW_UP) {
                Log.i(TAG, "écoute de suite : rien entendu");
                breakGestureChain();
                WakeBus.followUp.onEmpty(SystemClock.elapsedRealtime());
            } else if (kind == CaptureKind.MANUAL) {
                onNothingHeard();
            }
            return;
        }
        onCommandText(cardId, result, kind);
    }

    // ---- veille : fil de lecture du micro

    private boolean isPaused() {
        return sayingNow() || WakeBus.isActivityBusy();
    }

    /** Les quatre termes de l'ancienne formule (détruit, modèles prêts, en pause, écoute muette), pour {@link MicPlan}. */
    private MicPlan.Base baseNow() {
        // 1.48 (lot A) : un autre détenteur du micro (écoute muette, dès que l'arbitre la lui donne) tient la veille fermée.
        ClovisCore c = core;
        boolean micTaken = WakeBus.listening || (c != null && c.mic().blocksStandby());
        return new MicPlan.Base(destroyed, detector != null && transcriber != null, isPaused(), micTaken,
                !PowerPolicy.wakeMicAllowed(PowerWatch.saver()));
    }

    /** Ce qui réclame le micro hors mot d'éveil, lu sur l'état courant (tout fil : champs volatils et verrous seulement). */
    private MicPlan.Demand currentDemand(long now) {
        long chainAt = gestureChainAt;
        boolean legit = MicPlan.followUpLegit(chainAt != 0, now - chainAt);
        return new MicPlan.Demand(WakeBus.hasManualRequest(), MicPlan.REASON_BUTTON, WakeBus.followUp.hasPending(now),
                followUpAfterSpeech, legit, replyRequest.get() != null, WakeBus.pageHold.armed(now));
    }

    /** Veille voulue (1.42) : en continuous, exactement l'ancien shouldStandby (WAKE ou CLOSED) ; la demande n'est lue qu'ailleurs. */
    private MicPlan.Standby planStandby(MicPlan.Base base) {
        if (!base.allows()) {
            return MicPlan.Standby.CLOSED;
        }
        MicPlan.Demand demand = WakeBus.wakeWordActive && !base.powerSaver ? MicPlan.Demand.none()
                : currentDemand(SystemClock.elapsedRealtime());   // économiseur : le geste explicite reste lu
        return MicPlan.standby(micMode, screen, base, demand);
    }

    private boolean shouldStandby() {
        return planStandby(baseNow()) != MicPlan.Standby.CLOSED;
    }

    /** Relit l'écran (conditional seulement) puis pose {@link WakeBus#wakeWordActive}. Fil principal. */
    private void refreshWakeWord() {
        screen = micMode != MicMode.CONDITIONAL ? null
                : (screenWatchOk ? DeviceLockReporter.screenNow(this) : new MicPlan.Screen(false));
        WakeBus.wakeWordActive = MicPlan.wakeWord(micMode, screen);
    }

    /**
     * Rappel d'écran réparti par le cœur (1.48, lot A : toujours armé). Il ne sert qu'en conditional : en continuous il
     * ne fait rien, donc aucun applyStandby de plus qu'en 1.41 (même effet que l'ancien armScreenCallback).
     */
    private void onScreenChanged() {
        if (destroyed || micMode != MicMode.CONDITIONAL) {
            return;
        }
        applyStandby();
    }

    /** Mode lu sur /api/settings (fil d'E/S), reposté sur le fil principal avant de toucher à l'état. */
    private void onServerMicMode(MicMode seen) {
        if (destroyed) {
            return;
        }
        if (seen == null) {
            if (!micModeUnknownLogged) {
                micModeUnknownLogged = true;
                Log.i(TAG, MicMode.LINE_UNKNOWN_VALUE);
            }
            return;
        }
        micModeUnknownLogged = false;
        AppSettings.rememberListenMode(this, seen);
        if (seen != micMode) {
            // « page » seulement si la page vient d'appeler listenSettingsChanged (< 20 s) ; sinon c'est le sondage (retour
            // silencieux du serveur à continuous possible, qui doit alors se voir).
            long pageAt = WakeBus.pageSettingsAt;
            boolean fromPage = pageAt != 0 && SystemClock.elapsedRealtime() - pageAt < PAGE_ORIGIN_MS;
            onMicModeChanged(micMode, seen, fromPage ? MicMode.ORIGIN_PAGE : MicMode.ORIGIN_POLL);
        }
    }

    /** Changement de mode à chaud (fil principal) : une ligne, notification, mot d'éveil relu, veille réalignée. */
    private void onMicModeChanged(MicMode from, MicMode to, String origin) {
        Log.i(TAG, MicMode.changeLine(from, to, origin));
        micMode = to;
        WakeBus.micMode = to;
        refreshWakeWord();
        try {
            WakeNotifier.updateForeground(this, to);
            if (MicMode.silentReturnToContinuous(from, to, origin)) {
                WakeNotifier.showMicReturned(this);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "notification du mode : " + e.getClass().getSimpleName());
        }
        WakeBus.pushToActivity(this);
        if (copilot != null) {
            copilot.reconsider();
        }
        applyStandby();
    }

    /**
     * 1.42 : la chaîne née d'un geste au micro est rompue (demande tapée, STOP, faire taire, écoute vide) : une écoute de
     * suite ou l'attente de la page ne rouvrent plus rien sans nouveau geste. Sans effet en continuous. Tout fil.
     */
    private void breakGestureChain() {
        gestureChainAt = 0;
    }

    /** Fin de séance : le fil a rendu le micro ; une demande arrivée pendant la sortie relance un fil neuf. */
    private void onSessionEnded(StandbyThread thread) {
        if (standby != thread) {
            return;
        }
        standby = null;
        if (!destroyed) {
            applyStandby();
        }
    }

    private void scheduleStandby(long delayMs) {
        main.removeCallbacks(standbyTask);
        main.postDelayed(standbyTask, delayMs);
    }

    /**
     * 1.27 : micro tenu ouvert (mode « jeter ») pendant que Clovis parle, parce qu'une écoute de suite va suivre. Les
     * règles sont dans {@link FollowUpHold#shouldHold} ; l'ouverture reste celle d'avant (serveRequests, FollowUpGate).
     */
    private boolean holdWanted() {
        if (PowerWatch.saver() || WakeBus.listening || destroyed || detector == null || transcriber == null || !WakeBus.modelsReady || copilot == null) {
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        boolean pending = WakeBus.followUp.hasPending(now);
        // 1.32 : la question du copilote est suivie de la fenêtre « parle » (bip) ; FollowUpGate ne la concerne pas.
        boolean presenceDue = copilot.presenceDue();
        // 1.42 : en continuous, MicPlan rend exactement l'entrée d'avant ; sans mot d'éveil, presenceDue ne compte jamais.
        boolean expected = MicPlan.holdAllowed(micMode, screen, currentDemand(now), presenceDue);
        boolean gateOpen = pending || presenceDue || WakeBus.followUp.canRequest();
        boolean busyWindow = WakeBus.isConfirmPending() || replyRequest.get() != null || copilot.windowPending();
        return FollowUpHold.shouldHold(sayingNow() || WakeBus.activitySpeaking, WakeBus.activityMic, expected, gateOpen,
                busyWindow, WakeBus.followUpSilenced(now));
    }

    /** Pendant une pause, relit s'il faut tenir le micro ou le rendre (attente posée ou levée, carte apparue). */
    private void reconsiderHold() {
        if (!destroyed && isPaused()) {
            applyStandby();
        }
    }

    /** STOP, appui long, « Jarvis, stop », nouvelle exécution : l'attente tombe et un micro tenu pour elle est rendu. */
    private void releaseHold() {
        WakeBus.pageHold.disarm();
        main.removeCallbacks(holdExpiryTask);
        StandbyThread thread = standby;
        if (thread != null && (thread.held
                || FollowUpHold.stopCutsCapture(thread.followUpStartedAt, SystemClock.elapsedRealtime()))) {
            // 1.27 bis : une écoute de suite ouverte à l'instant (STOP pile à la fin de la parole) est coupée et jetée.
            stopStandby();
        }
    }

    /** Carte d'accord, fenêtre oui/non ou fenêtre « parle » en cours : l'écoute de suite ne serait pas servie. */
    private boolean busyWindow() {
        return WakeBus.isConfirmPending() || replyRequest.get() != null || (copilot != null && copilot.windowPending());
    }

    /** Le fil tenu repasse en veille normale : plus tenu, et l'état « en pause » est effacé. */
    private void unhold(StandbyThread thread) {
        boolean was = thread.held;
        thread.held = false;
        main.removeCallbacks(holdExpiryTask);
        if (FollowUpHold.clearsPausedLabel(was, thread.held)) {
            WakeBus.publish(this, "");
        }
    }

    /**
     * Fin d'une pause (parole finie, micro rendu par la page). Écoute de suite en attente ET servie tout de suite : la
     * veille repart TOUT DE SUITE (fil tenu : il bascule déjà en capture ; sinon fil neuf, sans les 400 ms). Sinon,
     * reprise d'avant après RESUME_DELAY_MS, et un fil tenu pour rien est rendu (tampon et moteur repartent de zéro).
     */
    private void resumeAfterSpeech() {
        if (isPaused()) {
            applyStandby();
            return;
        }
        StandbyThread thread = standby;
        boolean pending = WakeBus.followUp.hasPending(SystemClock.elapsedRealtime());
        // presenceDue est encore vrai ici : onSpeechIdle (appelé après) fait passer la phase à WINDOW.
        if (FollowUpHold.resumeAtOnce(WakeBus.modelsReady, pending, copilot != null && copilot.presenceDue(), busyWindow())) {
            if (thread != null) {
                unhold(thread);
            }
            main.removeCallbacks(standbyTask);
            applyStandby();
            return;
        }
        if (thread != null && thread.held) {
            stopStandby();
        }
        scheduleStandby(RESUME_DELAY_MS);
    }

    /** Aligne la veille sur l'état voulu : démarre ou arrête le fil de lecture. */
    private void applyStandby() {
        if (micMode == MicMode.CONDITIONAL) {
            refreshWakeWord(); // l'écran ne se relit qu'en conditional : en continuous, rien de plus qu'en 1.41
        }
        MicPlan.Base base = baseNow(); // lue UNE fois : le même cliché pour le plan et pour sessionBusy
        MicPlan.Standby plan = planStandby(base);
        boolean normal = plan != MicPlan.Standby.CLOSED;
        boolean barge = !normal && BargePlan.wanted(this, micMode, screen, base, sayingNow() || WakeBus.activitySpeaking,
                busyWindow());   // 1.66 : mot d'éveil écouté pendant la parole (WAKE_ONLY), sans capture
        WakeBus.bargeListening = barge;
        boolean hold = !normal && holdWanted();
        if (normal && standby != null && standby.wakeWord != WakeBus.wakeWordActive && !standby.live) {
            // 1.42 : le fil écoute l'autre mode (mot d'éveil / séance) : il est rendu, un fil du bon mode repart.
            stopStandby();
        }
        if (hold && standby != null && !FollowUpHold.canKeep(standby.live)) {
            // Le fil traite un bloc ou une capture : arrêté comme avant (la voix de Clovis n'y entre jamais) ; un fil
            // neuf tiendra le micro.
            stopStandby();
        }
        if (normal || hold || barge) {
            if (stt != null) stt.acquire(SttLeasePlan.Owner.WAKE);
            if (hold) {
                main.removeCallbacks(holdExpiryTask);
                main.postDelayed(holdExpiryTask, FollowUpHold.ARM_MAX_MS + FOLLOW_UP_EXPIRY_MARGIN_MS);
            }
            if (standby != null && hold && !standby.held) {
                standby.held = true;
                Log.i(TAG, "micro tenu ouvert pendant la parole (écoute de suite attendue)");
            }
            if (standby == null) {
                if (lastThread != null && lastThread.isAlive()) {
                    // L'ancien fil audio n'a pas fini de rendre le micro et les reconnaisseurs : on attend.
                    scheduleStandby(RESUME_DELAY_MS);
                    return;
                }
                // Empreinte apprise pour un autre nom que le nom actuel : elle ne sert pas (repli sur le modèle anglais).
                VoiceprintMatcher.Voiceprint print = AppSettings.voiceprintMatchesName(this) ? VoiceprintStore.load(this)
                        : null;
                WakeEngine engine = WakeEngine.create(detector, print);
                WakeDecision.Mode mode = AppSettings.wakeMode(this);
                WakeName name = AppSettings.assistantName(this);
                boolean wakeWord = WakeBus.wakeWordActive;
                if (!wakeWord && !hold && demandAt == 0) {
                    demandAt = SystemClock.elapsedRealtime(); // séance née d'une demande : N ms comptés dès maintenant
                }
                standby = new StandbyThread(engine, VoiceprintStore.stamp(this), mode, name, print, wakeWord);
                standby.held = hold;
                lastThread = standby;
                standby.start();
                // Micro tenu pendant la parole : le mot d'éveil n'est pas écouté, l'état affiché reste « en pause ».
                WakeBus.publish(this, hold ? MSG_PAUSED : "");
                Log.i(TAG, "veille démarrée (" + engine.label() + ", mot d'éveil " + mode.setting + ")"
                        + (wakeWord ? "" : ", séance sans mot d'éveil")
                        + (hold ? ", micro tenu pendant la parole (écoute de suite attendue)" : ""));
            } else if (normal) {
                unhold(standby);
            }
        } else {
            if (!sessionBusy(base)) {
                stopStandby();
            }
            if (!destroyed && detector != null && transcriber != null && isPaused()) WakeBus.publish(this, MSG_PAUSED);
        syncSttLease();
        }
    }

    /**
     * 1.42 : le plan ferme la veille (mode sans mot d'éveil, rien ne la réclame) mais le fil sert une capture : il la finit
     * puis sort seul. Jamais vrai en continuous (le plan n'y est fermé que par la base, qui arrête le fil comme en 1.41).
     */
    private boolean sessionBusy(MicPlan.Base base) {
        StandbyThread thread = standby;
        if (thread == null || !base.allows()) {
            return false;
        }
        // Un fil de mot d'éveil dont le mode vient de se fermer ne survit que pour une capture réelle : « live » est vrai
        // à presque chaque bloc et laissait le mot d'éveil actif environ 1 s de plus. Un fil de séance garde « live ».
        return thread.wakeWord ? thread.capturing() : thread.live;
    }

    /** Arrête le fil et attend la libération de l'AudioRecord (bloc de 80 ms au plus). */
    private void stopStandby() {
        StandbyThread thread = standby;
        standby = null;
        if (thread == null) {
            return;
        }
        thread.stopRequested = true;
        if (Thread.currentThread() != thread) {
            try {
                thread.join(THREAD_JOIN_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Log.i(TAG, "veille arrêtée");
    }

    private void syncSttLease() {
        if (stt == null) return;
        if (!destroyed && SttLeasePlan.wakeWantsLease(WakeBus.wakeWordActive, standby != null, PowerWatch.saver())) stt.acquire(SttLeasePlan.Owner.WAKE);
        else stt.release(SttLeasePlan.Owner.WAKE);
    }

    private void updateModelsReady() {
        WakeBus.modelsReady = detector != null && transcriber != null;
        // Une écoute de suite demandée pendant le chargement des modèles est servie dès qu'ils sont prêts.
        maybeOpenFollowUp();
    }

    private void onActivityBusyChanged() {
        if (destroyed) {
            return;
        }
        if (isPaused()) {
            applyStandby();
        } else {
            resumeAfterSpeech();
            maybeArmReply();
            maybeOpenFollowUp();
        }
    }

    /** Ce que l'activité demande au service (fil principal). */
    private final class Hook implements WakeBus.ServiceHook {
        @Override
        public void onActivityBusyChanged() {
            WakeService.this.onActivityBusyChanged();
            copilot.reconsider();
        }

        @Override
        public void onManualRequested() {
            main.removeCallbacks(manualExpiryTask);
            main.postDelayed(manualExpiryTask, WakeBus.MANUAL_VALID_MS + MANUAL_EXPIRY_MARGIN_MS);
            // 1.42 : un geste au micro ouvre la chaîne d'écoute de suite légitime (2 min) et date la demande.
            long now = SystemClock.elapsedRealtime();
            gestureChainAt = now;
            if (demandAt == 0) {
                demandAt = now;
            }
            // La veille est peut-être en pause ou en redémarrage : on la relance sans attendre le délai de reprise.
            if (!destroyed && stt != null) stt.acquire(SttLeasePlan.Owner.WAKE);
            if (!destroyed && standby == null && shouldStandby()) {
                applyStandby();
            }
        }

        @Override
        public void onConfirmPendingChanged() {
            main.removeCallbacks(armTask);
            String armed = captureCardId;
            if (!armed.isEmpty() && !cardStillPending(armed)) {
                // La carte de la capture en cours a disparu (écran, notification, expiration, fin d'exécution).
                captureCardLost = true;
                WakeBus.captureStopRequested = true;
            }
            if (destroyed) {
                return;
            }
            if (WakeBus.isConfirmPending()) {
                main.postDelayed(armTask, ARM_SETTLE_MS);
            } else {
                WakeNotifier.cancelConfirm(getApplicationContext());
                maybeOpenFollowUp();
            }
            // Carte apparue pendant la parole : un micro tenu pour l'écoute de suite est rendu (rien n'est écouté).
            reconsiderHold();
            copilot.reconsider();
        }

        @Override
        public void onFollowUpHoldChanged() {
            reconsiderHold();
        }

        @Override
        public void onFollowUpRequested() {
            main.removeCallbacks(followUpExpiryTask);
            main.postDelayed(followUpExpiryTask, FollowUpGate.VALID_MS + FOLLOW_UP_EXPIRY_MARGIN_MS);
            maybeOpenFollowUp();
        }

        @Override
        public void onHighPrecisionChanged() {
            main.post(WakeService.this::onHighPrecisionChanged);
        }

        @Override
        public void onTypedRequest() {
            breakGestureChain();
        }

        @Override
        public void onStopServiceVoice() {
            breakGestureChain();
            main.post(() -> {
                core.runs().bump();
                core.voice().clearQueue();
                core.voice().markIdle();
                followUpAfterSpeech = false;
                core.voice().stopEngine();
                copilot.cancelQuestion();
                if (!destroyed) {
                    // STOP de la page : un micro tenu pour l'écoute de suite est rendu, la veille reprend comme après une parole.
                    releaseHold();
                    if (!isPaused()) {
                        scheduleStandby(RESUME_DELAY_MS);
                    }
                }
            });
        }

        @Override
        public void onPageForeground() {
            copilot.onUserGesture();
            copilot.reconsider();
        }

        @Override
        public boolean isServiceSpeaking() {
            ClovisCore c = core;
            return !destroyed && c != null && c.voice().isServiceSpeaking();
        }

        @Override
        public void onStopRequested() {
            main.post(() -> {
                if (!destroyed) {
                    core.runs().stopEverything(true);
                }
            });
        }

        @Override
        public void onSilenceRequested() {
            if (destroyed) {
                return;
            }
            // Même effet que STOP côté voix (stopEverything), sans /api/stop : le travail en cours n'est pas annulé.
            // runGeneration reste inchangé : l'exécution sans interface continue de suivre ses cartes et ses réponses.
            WakeStatsBook.onStop();
            breakGestureChain();
            copilot.cancelQuestion();
            WakeBus.followUp.cancelPending();
            core.voice().clearQueue();
            core.voice().markIdle();
            followUpAfterSpeech = false;
            core.voice().cancelGuard();
            core.voice().stopEngine();
            releaseHold();
            scheduleStandby(RESUME_DELAY_MS);
        }
    }

    /** Arrête la veille ; vrai si son fil est mort (micro rendu). Fil principal (code de l'ancien ListenHost). */
    private boolean stopStandbyChecked() {
        StandbyThread thread = standby;
        stopStandby();
        return thread == null || !thread.isAlive();
    }

    // ---- écoute de suite (Clovis a posé une question)

    /**
     * Relance la veille pour que le fil audio serve la demande d'écoute de suite, sauf si Clovis parle ou si une carte
     * d'accord attend (la demande reste valable 10 s et sera reprise à la fin de la parole).
     */
    private void maybeOpenFollowUp() {
        if (destroyed || !WakeBus.modelsReady || !WakeBus.followUp.hasPending(SystemClock.elapsedRealtime())) {
            return;
        }
        if (isDefaultNameSpeaking() || WakeBus.isConfirmPending()) {
            Log.i(TAG, isDefaultNameSpeaking() ? "écoute de suite reportée (parole en cours)"
                    : "écoute de suite reportée (carte d'accord en attente)");
            // 1.27 : pendant la parole, le micro peut déjà être tenu ouvert pour la suite.
            reconsiderHold();
            return;
        }
        if (standby == null) {
            // 1.27 : plus de RESUME_DELAY_MS ici (il s'ajoutait à celui de la fin de parole) : la veille part tout de suite.
            main.removeCallbacks(standbyTask);
            applyStandby();
        }
    }

    /** Demande restée sans suite pendant 10 s (parole trop longue, carte, micro occupé) : abandonnée. */
    private void onFollowUpExpired() {
        if (!destroyed && WakeBus.followUp.dropExpired(SystemClock.elapsedRealtime())) {
            Log.i(TAG, "écoute de suite périmée sans s'ouvrir");
        }
    }

    // ---- fenêtre de réponse à une carte d'accord

    private boolean isDefaultNameSpeaking() {
        ClovisCore c = core;
        return (c != null && c.voice().isDefaultNameSpeaking()) || WakeBus.activitySpeaking;
    }

    /** La voix du cœur parle (lu aussi par le fil du micro). */
    private boolean sayingNow() {
        ClovisCore c = core;
        return c != null && c.voice().sayingNow();
    }

    /** Ouvre, une seule fois par carte, la fenêtre d'écoute « oui / non » dès que plus personne ne parle. */
    private void maybeArmReply() {
        if (destroyed || !WakeBus.modelsReady || !WakeBus.isConfirmPending()) {
            return;
        }
        String id = WakeBus.confirmId();
        if (id.equals(replyOfferedId) || isDefaultNameSpeaking()) {
            return;
        }
        replyOfferedId = id;
        replyArmedAt = SystemClock.elapsedRealtime();
        replyRequest.set(id);
        Log.i(TAG, "fenêtre de réponse ouverte");
        if (standby == null) {
            scheduleStandby(RESUME_DELAY_MS);
        }
    }

    /** Identifiant de la carte à servir si la demande de fenêtre est encore valable ; sinon null (et la fenêtre se réarme). */
    private String takeReplyRequest() {
        String id = replyRequest.getAndSet(null);
        if (id == null) {
            return null;
        }
        boolean fresh = SystemClock.elapsedRealtime() - replyArmedAt <= REPLY_VALID_MS;
        if (fresh && cardStillPending(id)) {
            return id;
        }
        main.post(() -> onReplyNotUsed(id));
        return null;
    }

    private static boolean cardStillPending(String id) {
        return WakeBus.isConfirmPending() && id.equals(WakeBus.confirmId());
    }

    /** La fenêtre n'a pas servi (capture interrompue ou demande périmée) : elle peut se rouvrir pour cette carte. */
    private void onReplyNotUsed(String id) {
        if (destroyed || !id.equals(replyOfferedId)) {
            return;
        }
        replyOfferedId = "";
        Log.i(TAG, "fenêtre de réponse non utilisée : réarmement possible");
        maybeArmReply();
    }

    /** « Oui » / « non » vocaux d'une carte (réponse de la fenêtre dédiée, « Hey Clovis, oui ») : voir {@link VerdictVoice}. */
    private final VerdictVoice verdictVoice = new VerdictVoice(this, pool, main, new VerdictVoice.Host() {
        @Override public boolean destroyed() { return destroyed; }
        @Override public boolean cardPending(String id) { return cardStillPending(id); }
        @Override public void reopen(String id) {   // « oui » trop court : la fenêtre se rouvre une fois, après la phrase du serveur
            replyOfferedId = "";
            main.postDelayed(armTask, VerdictVoice.REOPEN_DELAY_MS);
        }
    });

    private void onReplyText(String cardId, CommandCapture.Result result) {
        verdictVoice.onReplyText(cardId, result, AppSettings.assistantName(this), () -> SilenceRoute.obeyInReply(core));
    }

    // ---- état visible dans la page (fil principal)

    private void notifySpeechState(String state) {
        WakeBus.ActivityLink link = WakeBus.link;
        if (link == null) {
            return;
        }
        // « idle » est toujours délivré (la page ne doit pas rester sur « J'écoute… ») ; « listening » seulement au premier plan.
        if (STATE_IDLE.equals(state) || (!destroyed && MainActivity.foreground)) {
            link.onSpeechState(state);
        }
    }

    private void onNothingHeard() {
        WakeBus.ActivityLink link = WakeBus.link;
        if (!destroyed && MainActivity.foreground && link != null) {
            link.onSpeechError(MSG_NOTHING_HEARD);
        }
    }

    private void onStandbyMicBusy(StandbyThread thread) {
        if (standby != thread) {
            return;
        }
        standby = null;
        WakeBus.publish(this, MSG_MIC_BUSY);
        scheduleStandby(MIC_RETRY_MS);
    }

    /**
     * Le fil audio a échoué : on relance la veille ; à 3 échecs en moins de 2 minutes, le service s'arrête avec un message
     * d'état, sans désactiver le réglage (l'écoute repart à la prochaine ouverture de l'app).
     */
    private void onStandbyFailed(StandbyThread thread) {
        if (standby != thread) {
            return;
        }
        standby = null;
        if (destroyed) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        recentFailures.addLast(now);
        while (now - recentFailures.peekFirst() > FAILURE_WINDOW_MS) {
            recentFailures.removeFirst();
        }
        Log.w(TAG, "veille en échec (" + recentFailures.size() + " sur " + FAILURE_WINDOW_MS + " ms)");
        if (recentFailures.size() >= MAX_FAILURES_IN_WINDOW) {
            WakeBus.publish(this, MSG_LISTEN_FAILED);
            stopSelf();
            return;
        }
        WakeBus.publish(this, MSG_LISTEN_RETRY);
        scheduleStandby(MIC_RETRY_MS);
    }

    /** Demande d'écoute manuelle restée sans réponse (micro occupé, parole en cours) : la page est prévenue. */
    private void onManualExpired() {
        if (destroyed || !WakeBus.dropExpiredManualRequest()) {
            return;
        }
        Log.i(TAG, "écoute manuelle expirée sans être servie");
        demandAt = 0;
        WakeBus.ActivityLink link = WakeBus.link;
        if (link != null) {
            link.onSpeechState(STATE_IDLE);
            link.onSpeechError(MSG_MANUAL_BUSY);
        }
    }

    /**
     * L'empreinte a changé (apprise, oubliée) ou le réglage {@code wake_phrase} (hey / nom) : la veille redémarre avec le
     * bon moteur et un vérificateur reconstruit pour le nouveau mode.
     */
    private void onEngineChanged(StandbyThread thread) {
        if (standby != thread) {
            return;
        }
        standby = null;
        scheduleStandby(RESUME_DELAY_MS);
    }

    /** Texte de la commande transcrite (fil principal) ; vide : retour en veille sans rien dire. */
    private void onCommandText(String cardId, CommandCapture.Result result, CaptureKind kind) {
        // Pas de test sur le fil audio : une commande déjà dite n'est jetée que si le service s'arrête (ou si sa carte disparaît).
        final String traceId = result.traceId;
        if (destroyed) {
            wakeClip.clear();
            RequestLog.end(traceId, RequestTrace.Code.ARRET);
            return;
        }
        // Ce qui suit « Clovis » (sinon tout le texte), sans « hey » / « hé » / « eh » en tête.
        String command = WakePhrase.commandOf(result.text, AppSettings.assistantName(this).display);
        RequestLog.step(traceId, RequestTrace.Step.TEXTE, CommandCapture.engineCode(result.engine),
                RequestTrace.Num.of(RequestTrace.Key.N, command.length()));
        RequestLog.guard(traceId, result.guard);
        String doubt = BargeIn.afterCommand(WakePhrase.normalize(command).isEmpty());   // 1.66 : coupure sans commande
        if (doubt != null) { Log.i(TAG, doubt); WakeStatsBook.onBargeDoubt(); }
        if (SilenceOrder.matches(command, AppSettings.assistantName(this))) {   // 1.66 : avant le contrôle de voix, muet
            wakeClip.clear();
            SilenceRoute.obey(core, traceId, kind, !cardId.isEmpty() && cardStillPending(cardId));
            return;
        }
        // Sécurité 1.73 : le verdict d'une carte passe AVANT le contrôle de voix des commandes. Un « non » n'y est jamais
        // soumis ; un « oui » porte sa propre classe de voix (VerdictVoice) et le serveur ne le prend que prouvé.
        if (!WakePhrase.isStopCommand(command) && VerdictTry.tryVerdict(WakeService::cardStillPending, verdictVoice::send,
                AppSettings.assistantName(this), command, cardId, result)) {
            wakeClip.clear();
            RequestLog.end(traceId, RequestTrace.Code.VERDICT);
            return;
        }
        if (!WakePhrase.isStopCommand(command) && !cardId.isEmpty() && cardStillPending(cardId)
                && MainActivity.foreground && !DeviceLockReporter.lockedNow(this)
                && VerdictTry.wordCount(command) <= VerdictTry.VERDICT_MAX_FREE_WORDS) {
            Boolean fgVerdict = VerdictVoice.verdictFromText(command, AppSettings.assistantName(this));
            if (fgVerdict != null) {
                verdictVoice.send(fgVerdict, cardId, result.gateAudio);
                wakeClip.clear();
                RequestLog.end(traceId, RequestTrace.Code.VERDICT);
                return;
            }
        }
        if (WakePhrase.normalize(command).isEmpty()) {
            wakeClip.clear();   // pas de contrôle pour une commande vide : l'audio du mot d'éveil n'est plus utile
        }
        if (!WakePhrase.normalize(command).isEmpty() && !gateAllows(result, kind)) {
            RequestLog.end(traceId, RequestTrace.Code.ARRET);
            return;
        }
        if (kind != CaptureKind.FOLLOW_UP && copilot.onWakeCommand(command, result.voiceCheck)) {
            RequestLog.end(traceId, RequestTrace.Code.COPILOTE);
            return;
        }
        if (WakePhrase.normalize(command).isEmpty()) {
            Log.i(TAG, "commande vide");
            if (kind == CaptureKind.COMMAND) WakeStatsBook.onEmptyCommand();
            RequestLog.end(traceId, RequestTrace.Code.VIDE);
            return;
        }
        Log.i(TAG, "commande de " + command.length() + " caractères");
        if (kind == CaptureKind.COMMAND) WakeStatsBook.onCommandSent();
        dispatch(command, traceId, kind == CaptureKind.COMMAND, result.voiceCheck);
    }

    /** 1.48 : contrôle de voix avant tout envoi d'une commande ({@link GateTry}, code déplacé à l'identique en 1.66). */
    private boolean gateAllows(CommandCapture.Result result, CaptureKind kind) {
        return GateTry.allows(this, wakeClip, core, result, kind);
    }

    /** Lit le micro par blocs de 1280 échantillons : détection du mot d'éveil, puis transcription de la commande. */
    private final class StandbyThread extends Thread {
        volatile boolean stopRequested;
        /** 1.39 : tentative de la trace des demandes dont la capture est en cours sur ce fil ("" = aucune). */
        volatile String traceId = "";
        /** Étage 1 déclenché, vérification ou capture pas encore finie : la question du copilote ne doit pas partir. */
        volatile boolean wakePending;
        /**
         * 1.27 : vrai dès que le fil TRAITE ce qu'il lit (mot d'éveil, demande, capture) ; faux pendant la lecture bloquante
         * d'un bloc et en mode « jeter ». Écrit AVANT de relire la pause : un fil vu « vivant » au début d'une parole est
         * arrêté, un fil vu au repos verra la pause et jettera (jamais de voix de Clovis traitée).
         */
        volatile boolean live;
        /** Fil tenu ouvert pour une écoute de suite pendant une parole (fil principal). */
        volatile boolean held;
        /** Ouverture de l'AudioRecord, puis fin de la dernière lecture (elapsedRealtime) : premier échantillon gardé. */
        private volatile long micOpenedAt;
        private volatile long lastReadEndAt;
        /** Début de l'écoute de suite en cours (0 hors capture) : STOP pile à la fin de la parole la coupe (releaseHold). */
        volatile long followUpStartedAt;

        /** 1.42 : une capture ou une vérification de mot d'éveil est en cours sur ce fil (le fil ne doit pas être coupé). */
        boolean capturing() {
            return WakeBus.captureActive || WakeBus.commandCaptureActive || wakePending || followUpStartedAt != 0;
        }
        /** AudioRecord ouvert par ce fil (lu sur ce fil seulement). */
        private AudioRecord mic;
        private final BluetoothMicRoute[] btSlot = new BluetoothMicRoute[1];
        private final WakeEngine engine;
        private final long printStamp;
        /** Réglage wake_phrase lu au démarrage du fil ; s'il change, le fil s'arrête et la veille repart (refreshSettings). */
        private final WakeDecision.Mode mode;
        /** Nom d'assistant lu au démarrage du fil ; s'il change, la veille repart (refreshSettings). */
        private final WakeName name;
        /** Forme de l'empreinte de l'étage 1 (« name », « hey_name ») ; vide sans empreinte (modèle anglais). */
        private final String printForm;
        /** Span de l'empreinte ; 0 sans empreinte. */
        private final int printSpan;
        /** Empreinte de l'étage 1 (null : modèle anglais) ; sert à recalculer l'étiquette de séparation au curseur. */
        private final VoiceprintMatcher.Voiceprint print;
        /**
         * Séparation de l'empreinte contre le nom seul (1.26 bis), au curseur de sensibilité actuel : étiquette seulement,
         * pour le journal ; recalculée quand le curseur est relu (refreshSettings).
         */
        private volatile String printSeparation;
        /** Mode hey + empreinte « formule entière » : étage 2 par {@link PhraseRule} (1.26) ; sinon règle de la 1.25. */
        private final boolean phraseRule;
        private final AudioRing ring = new AudioRing(RING_SAMPLES);
        /** Audio entré dans le tampon et le moteur depuis leur dernière remise à zéro (fil de lecture seulement). */
        private boolean fedSinceReset;
        private WakeVerifier verifier;
        private PresenceTap tap;
        /** Lot B : fenêtre « parle » en grammaire seule (sans empreinte), nourrie par les blocs de cette boucle. */
        private ParleSession parle;
        /** 1.33 : vérificateur « parle » de la commande captée après le mot d'éveil (indépendant de l'empreinte « parle »). */
        private PresenceVerifier commandVerifier;
        private final WakeGate.Rearm rearm = new WakeGate.Rearm();
        private final WakeGate.RejectGuard guard = new WakeGate.RejectGuard();
        private final WakeWindow window = new WakeWindow(WINDOW_CHUNKS);
        private int sinceRefresh;
        private EchoCancel echo;   // 1.66
        /** Niveau du micro pour la Couronne de la page (premier plan seulement) : un nombre par bloc, jamais d'audio. */
        private final AudioLevels.Channel micLevel = new AudioLevels.Channel(AudioLevels.SOURCE_MIC);

        /**
         * 1.42 : ce fil écoute-t-il le mot d'éveil ? Faux = séance : il sert les demandes (geste, carte, écoute de suite) puis
         * sort. Fixé à la création (MicPlan) ; toujours vrai en continuous. Préparation du fil COMPLÈTE dans les deux cas.
         */
        final boolean wakeWord;
        /** 1.42 : le fil sort parce que la séance est finie (et non sur échec ou arrêt) : le service est prévenu. */
        private boolean sessionFinished;

        StandbyThread(WakeEngine engine, long printStamp, WakeDecision.Mode mode, WakeName name,
                      VoiceprintMatcher.Voiceprint print, boolean wakeWord) {
            super("clovis-hotword");
            this.wakeWord = wakeWord;
            this.engine = engine;
            this.printStamp = printStamp;
            this.mode = mode;
            this.name = name == null ? WakeName.DEFAULT : name;
            this.printForm = print == null ? "" : print.form;
            this.printSpan = print == null ? 0 : print.span;
            this.print = print;
            this.printSeparation = AppSettings.separationOf(print, VoiceprintStore.sensitivity(WakeService.this));
            this.phraseRule = mode == WakeDecision.Mode.HEY && print != null && print.isPhrase();
        }

        @Override
        public void run() {
            AudioRecord record = null;
            try {
                // 1.27 bis : micro ouvert APRÈS la préparation, comme en 1.26. Ouvert avant, l'AudioRecord gardait la
                // voix de Clovis (et décalait le bip des autres captures) pendant toute la préparation.
                verifier = new WakeVerifier(transcriber.model(), mode, name, phraseRule);
                transcriber.setGrammar(VerdictGrammar.json(name));
                tap = PresenceTap.create(WakeService.this, transcriber.model(),
                        (r, say, check) -> main.post(() -> copilot.onPresenceResult(r, say, check)));
                commandVerifier = openCommandVerifier();
                engine.reset();
                applySensitivity();
                Log.i(TAG, engine.describe());
                Log.i(TAG, "étage 2 : mot d'éveil " + mode.setting + (name.isDefault ? "" : ", nom libre")
                        + ", règle " + verifier.rule() + ", empreinte " + (printForm.isEmpty() ? "absente" : printForm
                        + " span " + printSpan + " séparation " + printSeparation) + ", leurres : " + WakeDecision.decoyCount(mode, name)
                        + ", fenêtre " + verifier.windowSamples() * 1000 / SAMPLE_RATE + " ms" + (verifier.phraseRule() ? ", " + HeyCue.describe() : ""));
                record = openRecord();
                if (record == null) {
                    if (!stopRequested) {
                        main.post(() -> onStandbyMicBusy(this));
                    }
                    return;
                }
                echo = EchoCancel.attach(record);   // 1.66 : annuleur d'écho si l'appareil en a un (sinon rien)
                micOpenedAt = SystemClock.elapsedRealtime();
                mic = record;
                WakeStatsBook.onMicOpened(WakeService.this, record, engine, print, printSeparation);
                listenLoop(record);
            } catch (Exception | LinkageError | OutOfMemoryError e) {
                Log.w(TAG, "lecture : " + e.getClass().getSimpleName());
                RequestLog.error(traceId, e);
                RequestLog.end(traceId, RequestTrace.Code.FIL_AUDIO);
                abortTranscription();
                if (!stopRequested) {
                    main.post(() -> onStandbyFailed(this));
                }
            } finally {
                release(record);
                closeVerifier();
                if (tap != null) {
                    tap.interrupt();
                    tap.close();
                    tap = null;
                }
                endParle(true);
                closeCommandVerifier();
                if (sessionFinished) {
                    // Micro rendu (release ci-dessus) : le service relit la veille (une demande arrivée pendant la sortie
                    // relance un fil neuf).
                    Log.i(TAG, "micro rendu (séance finie)");
                    main.post(() -> onSessionEnded(this));
                }
            }
        }

        private PresenceVerifier openCommandVerifier() {
            try {
                return new PresenceVerifier(transcriber.model(), name);
            } catch (IOException | RuntimeException | LinkageError e) {
                Log.w(TAG, "vérificateur de commande : " + e.getClass().getSimpleName());
                return null;
            }
        }

        private void closeCommandVerifier() {
            if (commandVerifier != null) {
                try {
                    commandVerifier.close();
                } catch (RuntimeException | LinkageError e) {
                    Log.w(TAG, "fermeture du vérificateur de commande : " + e.getClass().getSimpleName());
                }
                commandVerifier = null;
            }
        }

        /**
         * 1.33 : commande du mot d'éveil, un dossier du copilote attend et sa question est récente : la grammaire fermée
         * entend-elle « parle » seul dans l'audio ? Alors le texte devient « parle » si la dictée libre n'a rendu qu'un mot
         * (ou rien) : elle rend parfois un mot proche à voix basse ; une phrase de deux mots ou plus est gardée. Journal :
         * durée, confiance et classes seulement, jamais de texte ; une ligne aussi quand la vérification est sautée.
         */
        private CommandCapture.Result checkParle(CommandCapture.Result result, boolean manual) {
            // 1.42 : sans mot d'éveil, le geste au micro est le chemin normal : une capture manuelle ne saute plus. Avec le
            // mot d'éveil : exactement la décision de la 1.41 (« manuel » saute d'abord, « attendu » = question posée).
            // Sans mot d'éveil le copilote se tait : « attendu » = un dossier prêt existe (plan 3.4), pas une question posée.
            String skipped = CommandParle.skipReason(manual, wakeWord, result.audio, commandVerifier != null,
                    wakeWord ? copilot.parleExpected() : copilot.dossierReady());
            if (skipped != null) {
                if (!manual) {
                    Log.i(TAG, "commande : vérification « parle » sautée (" + skipped + ")");
                }
                return result;
            }
            try {
                PresenceVerifier.Outcome outcome = commandVerifier.verify(result.audio);
                boolean heard = CommandParle.accepts(outcome.words, outcome.confidences, name);
                Log.i(TAG, "commande : vérification « parle » sur " + result.audio.length * 1000 / SAMPLE_RATE
                        + " ms, confiance " + String.format(Locale.ROOT, "%.2f", outcome.parleConfidence()) + ", "
                        + outcome.describe() + ", " + LevelLift.field(outcome.gain) + (heard ? ", entendu" : ", pas entendu"));
                return heard ? result.withParleHeard() : result;
            } catch (RuntimeException | LinkageError e) {
                Log.w(TAG, "commande : vérification « parle » en échec (" + e.getClass().getSimpleName() + ")");
                return result;
            }
        }

        /** 1.81 : un rappel a déjà rouvert une capture dans cette demande (au plus un de suite) ; remis à faux en fin de demande. */
        private boolean recallReopened;

        /**
         * 1.81 : « Hey Clovis » redit dans un micro ouvert n'est pas une phrase ({@link WakeRecall#decide}, étage 2 rejoué sur
         * l'audio d'une capture courte, fil audio). Vrai = phrase NON envoyée : l'appelant rouvre une capture neuve.
         */
        private boolean recalled(CommandCapture.Result r, boolean manual) {
            boolean again = wakeWord && !stopRequested && verifier != null && WakeRecall.decide(r.audio, r.voicedMs, manual,
                    WakeBus.isConfirmPending(), recallReopened, WakeRecall.mentionsName(r.backupText, name), audio -> {
                        WakeVerifier.Outcome o = verifier.verifyDetailed(audio);
                        return WakeRecall.reopen(o.accepted, o.nameOnly);
                    }, line -> Log.i(TAG, line));
            recallReopened |= again;
            return again;
        }

        private void closeVerifier() {
            if (verifier != null) {
                try {
                    verifier.close();
                } catch (RuntimeException | LinkageError e) {
                    Log.w(TAG, "fermeture du vérificateur : " + e.getClass().getSimpleName());
                }
                verifier = null;
            }
        }

        /**
         * Étage 2 : repasse la fin du tampon au vérificateur (1,6 s en mode nom, tout le tampon de 2 s en mode hey) ; vrai
         * seulement si la règle du mode passe (voir {@link WakeDecision}). Toute exception rejette (jamais d'acceptation
         * par défaut) et remonte au compteur d'échecs. Journal : classes et nombres, jamais de mot entendu. 1.81 : rend tout
         * le verdict (l'écart de fin du nom sert à nettoyer la queue rejouée, {@link WakeTail}).
         */
        private WakeVerifier.Outcome verifyWake(float stage1Score) {
            long t0 = SystemClock.elapsedRealtime();
            WakeVerifier.Outcome outcome;
            try {
                outcome = verifier.verifyDetailed(ring.tail(verifier.windowSamples()));
            } catch (RuntimeException | LinkageError e) {
                Log.w(TAG, "vérificateur en échec : " + e.getClass().getSimpleName() + " (mot d'éveil rejeté)");
                WakeStatsBook.onException();
                throw e;
            }
            long elapsed = SystemClock.elapsedRealtime() - t0;
            WakeStatsBook.onVerdict(outcome, stage1Score, engine.threshold(), elapsed, engine.usesVoiceprint());
            WakeVerdictLog.emit(line -> Log.i(TAG, line), outcome.accepted, mode.setting, outcome.wakeConfidence, elapsed,
                    mode == WakeDecision.Mode.HEY, outcome.other, stage1Score, engine.threshold(), printForm, printSpan,
                    printSeparation, outcome.diag, verifier.rule());
            return outcome;
        }

        private void abortTranscription() {
            try {
                transcriber.abort();
            } catch (RuntimeException | LinkageError e) {
                Log.w(TAG, "abandon de la transcription : " + e.getClass().getSimpleName());
            }
        }

        private AudioRecord openRecord() {
            return BluetoothMicRoute.openStandbyRecord(WakeService.this, wakeWord, SAMPLE_RATE, BUFFER_CHUNKS, btSlot);
        }

        private void listenLoop(AudioRecord record) throws Exception {
            short[] chunk = new short[HotwordDetector.CHUNK];
            final CommandTranscriber vosk = transcriber;
            CommandCapture capture = new CommandCapture(vosk, c -> readChunk(record, c), () -> stopRequested,
                    () -> freeEngine(vosk), () -> AppSettings.phraseEndPatience(WakeService.this));
            PresenceTap.Loop tapLoop = new PresenceTap.Loop() {
                @Override
                public float[] readMore(short[] c) throws Exception {
                    return readScored(record, c);
                }

                @Override
                public short[] tail(int samples) {
                    return ring.tail(samples);
                }

                @Override
                public long beep() {
                    return WakeService.this.beep(true); // bip de la question du copilote : spontané, comme elle
                }
            };
            short[] slice = new short[FollowUpHold.SLICE_SAMPLES];
            boolean discarding = false;
            while (!stopRequested) {
                boolean liveNow = enterLive();
                if (FollowUpHold.resetOnLive(discarding, liveNow, fedSinceReset)) {
                    // 1.27 bis : sortie du mode « jeter » : rien d'avant la parole ne reste pour le mot d'éveil.
                    // 1.32 : sauf si rien n'y est entré depuis la dernière remise à zéro (fil neuf tenu pendant la parole).
                    // 1.32 bis : le bip de la fenêtre « parle » passe AVANT la remise à zéro (préchauffage de plusieurs
                    // centaines de ms) : il doit suivre la fin de la question de 150 ms au plus.
                    takePresenceRequest(tapLoop);
                    long resetAt = SystemClock.elapsedRealtime();
                    ring.clear();
                    engine.reset();
                    fedSinceReset = false;
                    Log.i(TAG, "moteur remis à zéro en " + (SystemClock.elapsedRealtime() - resetAt) + " ms (sortie du mode « jeter »)");
                }
                discarding = !liveNow;
                EchoCancel.want(echo, !liveNow && WakeBus.bargeListening);   // 1.81 : allumé seulement pendant la parole
                if (!liveNow) {
                    if (WakeBus.bargeListening) {   // 1.66 : mot d'éveil écouté pendant la parole, aucune capture
                        if (!bargeBlock(record, chunk, capture, tapLoop)) {
                            return;
                        }
                        continue;
                    }
                    // Clovis parle (micro tenu pour l'écoute de suite) : tranche de 10 ms lue et jetée, rien d'autre.
                    if (!discardSlice(record, slice)) {
                        if (!stopRequested) {
                            main.post(() -> onStandbyMicBusy(this));
                        }
                        return;
                    }
                    continue;
                }
                if (tap != null && tap.isOpen() && presenceMustStop()) {
                    tap.interrupt();
                }
                if (parle != null && presenceMustStop()) {
                    endParle(true);
                }
                if (serveRequests(capture)) {
                    continue;
                }
                takePresenceRequest(tapLoop);
                live = false;
                if (!wakeWord) {
                    // 1.42 : séance sans mot d'éveil : ni tampon, ni étage 1, ni handleTrigger ; le fil attend une demande.
                    if (!idleSession(record, chunk)) {
                        return;
                    }
                    continue;
                }
                if (!readChunk(record, chunk)) {
                    main.post(() -> onStandbyMicBusy(this));
                    return;
                }
                if (!enterLive()) {
                    continue; // bloc lu au moment où Clovis s'est mis à parler : jeté
                }
                pushRing(chunk);
                feedParle(chunk);
                float[] embedding = engine.feedEmbedding(chunk);
                float score = engine.scoreEmbedding(embedding);
                int level = LevelMeter.peakOf(chunk, chunk.length);
                trackWindow(score, level);
                long now = SystemClock.elapsedRealtime();
                if (deadMic.onBlock(level, now)) {
                    Log.w(TAG, "micro muet (niveau 0 continu) : réouverture AudioRecord");
                    main.post(() -> onStandbyMicBusy(this));
                    return;
                }
                if (tap != null && !tap.onBlock(embedding, chunk, now, tapLoop, VERIFY_SAMPLES, POST_TRIGGER_BLOCKS)) {
                    if (!stopRequested) {
                        main.post(() -> onStandbyMicBusy(this));
                    }
                    return;
                }
                rearm.onScore(score, engine.threshold());
                if (guard.tick(now)) {
                    applyGuard("débit calmé");
                }
                boolean cooled = now - lastTriggerMs >= REFRACTORY_MS;
                WakeStatsBook.onBlock(now, score, engine.threshold(), level, rearm, cooled, WakeBus.wakeWordActive && !stopRequested);
                // 1.42 : le mode vient de fermer le mot d'éveil (réglage, écran) : aucun déclenchement ; le fil sort au prochain
                // refreshSettings. Toujours vrai en continuous.
                if (rearm.canTrigger(score, engine.threshold(), now) && cooled && !stopRequested
                        && WakeBus.wakeWordActive) {
                    Log.i(TAG, String.format(java.util.Locale.ROOT, "mot d'éveil détecté (%s, score %.3f)",
                            engine.label(), score));
                    wakePending = true;
                    try {
                        if (!handleTrigger(record, chunk, capture, tapLoop, score)) {
                            return;
                        }
                    } finally {
                        wakePending = false;
                    }
                    continue;
                }
                if (++sinceRefresh >= SETTINGS_REFRESH_CHUNKS) {
                    sinceRefresh = 0;
                    if (refreshSettings()) {
                        return;
                    }
                }
            }
        }

        /** 1.66 : un bloc lu pendant la parole : détecteur seul (jamais de capture) ; faux si le fil doit sortir. */
        private boolean bargeBlock(AudioRecord record, short[] chunk, CommandCapture capture, PresenceTap.Loop tapLoop)
                throws Exception {
            if (!readChunk(record, chunk)) {
                main.post(() -> onStandbyMicBusy(this));
                return false;
            }
            if (!BargeIn.feedAllowed()) { return true; }   // le nom est dans une phrase (même en file) : bloc lu, non donné au détecteur
            pushRing(chunk);
            float score = engine.scoreEmbedding(engine.feedEmbedding(chunk));
            long now = SystemClock.elapsedRealtime();
            rearm.onScore(score, engine.threshold());
            if (!rearm.canTrigger(score, engine.threshold(), now) || now - lastTriggerMs < REFRACTORY_MS || stopRequested
                    || !WakeBus.wakeWordActive) {
                return true;
            }
            Log.i(TAG, "mot d'éveil détecté pendant la parole (" + engine.label() + ")");
            wakePending = true;
            try {
                return handleTrigger(record, chunk, capture, tapLoop, score);
            } finally {
                wakePending = false;
            }
        }

        /**
         * 1.42 : un tour de séance sans demande à servir. Faux si le fil doit sortir : séance finie (rien ne la réclame),
         * micro perdu, ou réglage changé (refreshSettings). Un bloc lu est jeté. Journal : classes fixes seulement.
         */
        private boolean idleSession(AudioRecord record, short[] chunk) {
            if (sessionOver()) {
                sessionFinished = true;
                return false;
            }
            if (!readChunk(record, chunk)) {
                main.post(() -> onStandbyMicBusy(this));
                return false;
            }
            if (++sinceRefresh >= SETTINGS_REFRESH_CHUNKS) {
                sinceRefresh = 0;
                return !refreshSettings();
            }
            return true;
        }

        /** 1.42 : la séance est finie si MicPlan ne la réclame plus (le mot d'éveil revenu compte : un fil de veille repart). */
        private boolean sessionOver() {
            if (held || stopRequested) {
                return false;
            }
            if (WakeBus.wakeWordActive) {
                return true;
            }
            MicPlan.Base base = baseNow();
            long now = SystemClock.elapsedRealtime();
            return MicPlan.standby(WakeBus.micMode, new MicPlan.Screen(false), base, currentDemand(now))
                    != MicPlan.Standby.SESSION;
        }

        /** 1.42 : première demande servie par ce fil de séance : « micro ouvert à la demande en N ms (raison X) ». */
        private void logSessionServed(String reason) {
            long at = demandAt;
            demandAt = 0;
            if (!wakeWord && at != 0) {
                Log.i(TAG, "micro ouvert à la demande en " + (SystemClock.elapsedRealtime() - at) + " ms (raison "
                        + reason + ")");
            }
        }

        /**
         * 1.27 : se déclare « vivant » puis relit la pause (cet ordre ferme la course avec le fil principal, voir
         * {@link #live}). Faux en pause : le fil jette ce qu'il lit.
         */
        private boolean enterLive() {
            live = true;
            if (FollowUpHold.discards(isPaused())) {
                live = false;
                return false;
            }
            return true;
        }

        private void pushRing(short[] chunk) {
            ring.push(chunk);
            fedSinceReset = true;
        }

        /** Mode « jeter » : une tranche de 10 ms lue puis écrasée à la suivante ; faux si le micro est perdu. */
        private boolean discardSlice(AudioRecord record, short[] slice) {
            int n = record.read(slice, 0, slice.length);
            if (n <= 0) {
                return stopRequested;
            }
            lastReadEndAt = SystemClock.elapsedRealtime();
            return true;
        }

        /**
         * Déclenchement de l'étage 1 : blocs suivants, étage 2, puis capture de la commande si « Clovis » est confirmé.
         * Faux si la boucle doit s'arrêter (micro perdu ou arrêt demandé).
         */
        private boolean handleTrigger(AudioRecord record, short[] chunk, CommandCapture capture, PresenceTap.Loop tapLoop,
                                      float stage1Score) throws Exception {
            List<short[]> tail = readPostTrigger(record, chunk);
            if (tail == null) {
                WakeStatsBook.onNoVerdict();
                main.post(() -> onStandbyMicBusy(this));
                return false;
            }
            if (stopRequested) {
                WakeStatsBook.onNoVerdict();
                return false;
            }
            final WakeVerifier.Outcome verdict = verifyWake(stage1Score);
            if (!verdict.accepted) {
                // Pas de reset du moteur : l'étage 1 se réarme par hystérésis (voir WakeGate.Rearm).
                long rejectedAt = SystemClock.elapsedRealtime();
                rearm.onRejected(rejectedAt);
                if (guard.onReject(rejectedAt)) {
                    applyGuard("trop de rejets");
                }
                // « parle » retenu pendant les blocs sautés : vérifié maintenant (l'audio est dans le tampon),
                // sauf si la fenêtre doit céder la place (appel, carte, question annulée...).
                if (tap != null && tap.isOpen() && presenceMustStop()) {
                    tap.interrupt();
                    return true;
                }
                if (tap != null && !tap.onWakeRejected(tapLoop, chunk.length, VERIFY_SAMPLES, POST_TRIGGER_BLOCKS)) {
                    if (!stopRequested) {
                        main.post(() -> onStandbyMicBusy(this));
                    }
                    return false;
                }
                return true;
            }
            if (stopRequested) {
                return false;
            }
            boolean barged = WakeBus.bargeListening && isPaused();
            if (barged) {   // 1.66 : vérifié pendant la parole : coupure, puis capture normale (blocs de la parole jetés)
                BargeIn.Cut cut = BargeIn.cutAndWait(WakeService.this::isPaused, () -> readChunk(record, chunk),
                        () -> main.post(WakeBus::silenceAllVoices), SystemClock::elapsedRealtime, BargeIn.CUT_WAIT_MS);
                if (cut != BargeIn.Cut.DONE) {
                    if (cut == BargeIn.Cut.LOST) {
                        main.post(() -> onStandbyMicBusy(this));
                    }
                    return cut == BargeIn.Cut.TIMEOUT;
                }
                BargeIn.noteCut();
                WakeStatsBook.onBargeCut();
                Log.i(TAG, BargeIn.CUT_LINE);
            }
            EchoCancel.want(echo, false);   // 1.81 : la parole de Clovis est finie, l'annuleur ne rabote pas la dictée
            if (tap != null) {
                tap.interrupt();
            }
            endParle(true);   // « Clovis » confirmé : la fenêtre « parle » cède la place à la commande
            WakeBus.followUp.onUserStart();
            String attemptId = RequestLog.begin(WakeService.this, RequestTrace.Source.MOT_EVEIL);
            keepWakeClip(attemptId, tail);
            // 1.81 : la fin du nom est effacée de la queue rejouée (copie) ; le clip du locuteur garde l'original
            captureCommand(capture, false, BargeIn.preamble(barged, WakeTail.clean(tail, verdict.endGapCs)), attemptId);
            afterCapture();
            return true;
        }

        /**
         * 1.48 / lot C : garde l'audio du mot d'éveil pour le contrôle du locuteur d'une commande courte. Le tampon finit
         * par les blocs de {@code tail}, qui sont aussi le préambule de la commande : le clip s'arrête avant eux.
         */
        private void keepWakeClip(String attemptId, List<short[]> tail) {
            if (!SpeakerSettings.enabled(WakeService.this)) {
                wakeClip.clear();   // contrôle du locuteur éteint : l'audio du mot d'éveil ne sert à rien, on ne le garde pas
                return;
            }
            wakeClip.put(attemptId, WakeClip.fromRing(ring.tail(RING_SAMPLES), tail));
        }

        /** Lit les blocs qui suivent le déclenchement, les pousse dans le tampon et en rend une copie ; null si le micro est perdu. */
        private List<short[]> readPostTrigger(AudioRecord record, short[] chunk) {
            List<short[]> tail = new ArrayList<>();
            for (int i = 0; i < POST_TRIGGER_BLOCKS; i++) {
                if (!readChunk(record, chunk)) {
                    return null;
                }
                if (stopRequested) {
                    return tail; // bloc possiblement partiel : ni tampon ni queue
                }
                pushRing(chunk);
                feedParle(chunk);
                tail.add(chunk.clone());
                try {
                    float[] embedding = engine.feedEmbedding(chunk);
                    float score = engine.scoreEmbedding(embedding);
                    trackWindow(score, LevelMeter.peakOf(chunk, chunk.length));
                    rearm.onScore(score, engine.threshold());
                    if (tap != null) {
                        // Fenêtre « parle » ouverte : ces blocs comptent pour son empreinte et sa position dans le flux.
                        tap.onSkippedBlock(embedding, chunk, SystemClock.elapsedRealtime());
                    }
                } catch (Exception e) {
                    Log.w(TAG, "moteur : " + e.getClass().getSimpleName());
                }
            }
            return tail;
        }

        /** Un bloc de plus pour la vérification de « parle » : tampon et mot d'éveil comme un bloc normal ; null si perdu. */
        private float[] readScored(AudioRecord record, short[] chunk) throws Exception {
            if (!readChunk(record, chunk) || stopRequested) {
                return null;
            }
            pushRing(chunk);
            feedParle(chunk);
            float[] embedding = engine.feedEmbedding(chunk);
            float score = engine.scoreEmbedding(embedding);
            trackWindow(score, LevelMeter.peakOf(chunk, chunk.length));
            rearm.onScore(score, engine.threshold());
            return embedding;
        }

        /** La fenêtre « parle » cède la place : bouton micro, carte, fenêtre oui/non, arrêt, appel, question annulée. */
        private boolean presenceMustStop() {
            return WakeBus.hasManualRequest() || WakeBus.isConfirmPending() || replyRequest.get() != null
                    || WakeBus.captureStopRequested || !copilot.audioModeNormal() || !copilot.windowPending()
                    || PowerWatch.saver();   // L7 : économiseur allumé pendant la fenêtre, elle se ferme
        }

        /** Ouvre la fenêtre « parle » demandée (valable REPLY_VALID_MS) ; périmée ou impossible : INTERRUPTED. */
        private void takePresenceRequest(PresenceTap.Loop tapLoop) {
            if (!presenceRequest.getAndSet(false)) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            boolean grammar = presenceGrammar;
            boolean fresh = now - presenceRequestedAt <= REPLY_VALID_MS && copilot.windowPending() && !presenceMustStop();
            if (fresh && grammar && commandVerifier != null) {
                beginParle();
                return;
            }
            if (fresh && !grammar && tap != null) {
                long beepAt = tap.open(now, tapLoop, BEEP_MS);
                Log.i(TAG, FollowUpTiming.beepLine(beepAt, WakeBus.followUpTiming.speechEndAt(), micOpenedAt));
                return;
            }
            String why = !fresh ? "périmée" : grammar ? "modèle absent" : "empreinte absente";
            Log.i(TAG, "copilote : fenêtre « parle » non ouverte (" + why + ")");
            main.post(() -> copilot.onPresenceResult(PresenceWindow.Result.INTERRUPTED));
        }

        /** Lot B : fenêtre « parle » en grammaire seule, sur les blocs de cette boucle ; le bip part tout de suite. */
        private void beginParle() {
            parle = new ParleSession(commandVerifier::verify, ParleMic.commandGate(), ParleSession.windowSamples(),
                    (long) BEEP_MS * ParleSession.SAMPLES_PER_MS);
            long beepAt = WakeService.this.beep(true);   // bip de la question du copilote : spontané, comme elle
            Log.i(TAG, FollowUpTiming.beepLine(beepAt, WakeBus.followUpTiming.speechEndAt(), micOpenedAt));
            Log.i(TAG, "copilote : fenêtre « parle » ouverte (grammaire seule)");
        }

        /** Bloc lu par la boucle : la fenêtre en grammaire seule le compte ; fermée, son résultat part au coordinateur. */
        private void feedParle(short[] chunk) {
            ParleSession session = parle;
            if (session != null && session.onBlock(chunk) == ParleSession.Step.DONE) {
                endParle(false);
            }
        }

        /** Ferme la fenêtre en grammaire seule ; {@code interrupted} : rien décidé (cède la place, sortie du fil). */
        private void endParle(boolean interrupted) {
            ParleSession session = parle;
            if (session == null) {
                return;
            }
            parle = null;
            if (interrupted) {
                session.interrupt();
            }
            if (!session.logLine().isEmpty()) {
                Log.i(TAG, "copilote : " + session.logLine());
            }
            final PresenceWindow.Result result = session.result();
            final String say = session.refusalPhrase();
            final String check = session.voiceCheck();
            Log.i(TAG, "copilote : fenêtre « parle » fermée (" + result + ")");
            main.post(() -> copilot.onPresenceResult(result, say, check));
        }

        /** Répercute le relèvement du garde-fou sur le seuil de l'étage 1 et le journalise (nombres seulement). */
        private void applyGuard(String cause) {
            engine.setRaise(guard.raise());
            WakeStatsBook.onGuard(guard.steps());
            Log.i(TAG, String.format(java.util.Locale.ROOT, "seuil étage 1 : %s, relèvement %.2f, effectif %.3f",
                    cause, guard.raise(), engine.threshold()));
        }

        /** Diagnostic sans contenu : meilleur score et niveau sonore maximal des 5 dernières secondes. */
        private void trackWindow(float score, int level) {
            WakeWindow.Result r = window.onBlock(score, level, engine.label(), engine.threshold());
            if (r != null) {
                Log.i(TAG, r.line);
                WakeStatsBook.onWindow(WakeBus.micMode.key(), r.level, r.score, WakeBus.wakeWordActive && !stopRequested);
            }
        }

        /** Demandes venues de l'app : écoute manuelle (bouton micro), puis fenêtre de réponse. Vrai si servie. */
        private boolean serveRequests(CommandCapture capture) throws Exception {
            final RequestTrace.Source manualSource = WakeBus.takeManualSource();
            if (manualSource != null) {
                Log.i(TAG, "écoute manuelle demandée");
                logSessionServed(MicPlan.reasonOf(new MicPlan.Demand(true, manualSource.text, false, false, false, false,
                        false)));
                WakeBus.followUp.onUserStart();
                String traceId = RequestLog.begin(WakeService.this, manualSource);
                BluetoothMicRoute.ManualSession bt = wakeWord ? BluetoothMicRoute.ManualSession.tryOpen(
                        WakeService.this, mic, SAMPLE_RATE, BUFFER_CHUNKS) : null;
                if (bt != null) {
                    try {
                        CommandCapture btCap = new CommandCapture(transcriber, c -> readChunk(bt.record, c),
                                () -> stopRequested, () -> freeEngine(transcriber),
                                () -> AppSettings.phraseEndPatience(WakeService.this));
                        captureCommand(btCap, true, Collections.<short[]>emptyList(), traceId);
                    } finally {
                        bt.close();
                    }
                } else {
                    captureCommand(capture, true, Collections.<short[]>emptyList(), traceId);
                }
                afterCapture();
                return true;
            }
            String replyId = takeReplyRequest();
            if (replyId != null) {
                logSessionServed(MicPlan.REASON_CARD);
                serveReply(capture, replyId);
                afterCapture();
                return true;
            }
            if (refuseIllegitFollowUp()) {
                return false;
            }
            if (followUpAllowed() && WakeBus.followUp.take(SystemClock.elapsedRealtime())) {
                logSessionServed(MicPlan.REASON_FOLLOW);
                captureFollowUp(capture);
                afterCapture();
                return true;
            }
            return false;
        }

        /**
         * 1.42 : sans mot d'éveil, une écoute de suite n'est servie que si la chaîne est née d'un geste au micro depuis moins
         * de 2 min ; sinon elle est annulée (jamais de micro ouvert pour une demande tapée). Avec le mot d'éveil : jamais.
         */
        private boolean refuseIllegitFollowUp() {
            if (wakeWord || WakeBus.wakeWordActive) {
                return false;
            }
            long now = SystemClock.elapsedRealtime();
            if (!WakeBus.followUp.hasPending(now)) {
                return false;
            }
            long chainAt = gestureChainAt;
            if (MicPlan.followUpLegit(chainAt != 0, now - chainAt)) {
                return false;
            }
            WakeBus.followUp.cancelPending();
            Log.i(TAG, "écoute de suite refusée (pas de geste au micro récent)");
            return true;
        }

        /** Jamais pendant que le téléphone parle, ni tant qu'une carte d'accord ou sa fenêtre oui/non attend. */
        private boolean followUpAllowed() {
            return !sayingNow() && !WakeBus.activitySpeaking && !WakeBus.isConfirmPending() && replyRequest.get() == null
                    && !copilot.windowPending();
        }

        /**
         * Écoute de suite : bip, même capture que l'écoute manuelle, mais fin silencieuse si personne ne parle ; le texte
         * part comme une commande normale. Rien entendu : la chaîne s'arrête.
         */
        private void captureFollowUp(CommandCapture capture) throws Exception {
            final String id = RequestLog.begin(WakeService.this, RequestTrace.Source.SUITE);
            traceId = id;
            try {
                captureFollowUpBody(capture, id);
            } catch (Exception | LinkageError | OutOfMemoryError e) {
                // 1.39 : le finally remet traceId à zéro avant le catch de run() : on écrit le FIN ici.
                RequestLog.error(id, e);
                RequestLog.end(id, RequestTrace.Code.FIL_AUDIO);
                throw e;
            } finally {
                traceId = "";
                recallReopened = false;
            }
        }

        private void captureFollowUpBody(CommandCapture capture, String id) throws Exception {
            // 1.27 : tout ce qui a été lu avant est jeté ; la capture repart de la fin de la dernière lecture.
            followUpStartedAt = SystemClock.elapsedRealtime();
            Log.i(TAG, "écoute de suite ouverte");
            // Bip d'abord : il joue pendant le saut ci-dessous, rien n'attend après lui.
            long beepAt = beep(false);
            // 1.27 bis : rien d'antérieur à « fin de la parole + 120 ms » n'est gardé (voix de Clovis, écho, audio
            // accumulé dans le micro) : lu et jeté ici, jamais transcrit.
            long keptFrom = FollowUpTiming.keptFrom(micOpenedAt, lastReadEndAt);
            long skip = FollowUpTiming.skipMs(keptFrom, WakeBus.followUpTiming.speechEndAt());
            if (!discardSamples(skip * SAMPLE_RATE / 1000)) {
                followUpStartedAt = 0;
                RequestLog.end(id, RequestTrace.Code.ARRET);
                onFollowUpCut();
                return;
            }
            keptFrom += skip;
            Log.i(TAG, WakeBus.followUpTiming.line(keptFrom, micOpenedAt));
            // Les blocs où le bip (et son écho) peut s'entendre ne comptent jamais comme de la parole ; ils restent transcrits.
            long graceMs = FollowUpTiming.beepGraceMs(beepAt, keptFrom, BEEP_MS);
            main.post(() -> notifySpeechState(STATE_LISTENING));
            WakeBus.commandCaptureActive = true;
            WakeBus.voiceTrace.forgetCommand(); // nouvelle parole de l'utilisateur : la commande d'avant ne parlera plus
            CommandCapture.Result result;
            try {
                result = capture.run(CommandCapture.FOLLOW_UP, Collections.<short[]>emptyList(), graceMs);
            } finally {
                followUpStartedAt = 0;
                WakeBus.commandCaptureActive = false;
                main.post(() -> notifySpeechState(STATE_IDLE));
            }
            RequestLog.step(id, RequestTrace.Step.CAPTURE, CommandCapture.causeCode(result.cause),
                    RequestTrace.Num.of(RequestTrace.Key.N, result.speech ? 1 : 0));
            if (recalled(result, false)) {
                RequestLog.step(id, RequestTrace.Step.CAPTURE, RequestTrace.Code.RAPPEL);
                captureCommandBody(capture, false, Collections.<short[]>emptyList(), id);   // 1.81 : une capture neuve
                return;
            }
            final CommandCapture.Result tagged = result.withTraceId(id);
            if (tagged.decoding != null) {
                submitDecoding(tagged, "", CaptureKind.FOLLOW_UP);
                return;
            }
            if (stopRequested) {
                RequestLog.end(id, RequestTrace.Code.ARRET);
                onFollowUpCut();
                return;
            }
            if (tagged.isEmpty()) {
                Log.i(TAG, "écoute de suite : rien entendu");
                RequestLog.end(id, RequestTrace.Code.RIEN_ENTENDU);
                breakGestureChain();
                WakeBus.followUp.onEmpty(SystemClock.elapsedRealtime());
                return;
            }
            main.post(() -> onCommandText("", tagged, CaptureKind.FOLLOW_UP));
        }

        /** Écoute de suite coupée avant la fin (fil arrêté) : rien n'est envoyé. */
        private void onFollowUpCut() {
            if (sayingNow() || WakeBus.activitySpeaking) {
                // Clovis a repris la parole (phrase suivante) : capture jetée ; l'écoute est redemandée pour après,
                // comme la page le faisait avant (une écoute après la dernière phrase). 1.27 bis : l'écoute jetée est
                // rendue au plafond de FollowUpGate (une seule question ne consomme qu'une place).
                WakeBus.followUp.refund();
                Log.i(TAG, "écoute de suite coupée : Clovis reparle, redemandée pour la fin de sa phrase");
                main.post(() -> {
                    if (!destroyed && (sayingNow() || WakeBus.activitySpeaking)) {
                        WakeBus.requestFollowUp();
                    }
                });
            }
        }

        /** Lit et jette {@code samples} échantillons (début de l'écoute de suite) ; faux si le micro est perdu ou l'arrêt demandé. */
        private boolean discardSamples(long samples) {
            AudioRecord record = mic;
            short[] slice = new short[FollowUpHold.SLICE_SAMPLES];
            long left = samples;
            while (left > 0) {
                if (stopRequested || record == null) {
                    return false;
                }
                int n = record.read(slice, 0, (int) Math.min(slice.length, left));
                if (n <= 0) {
                    return false;
                }
                left -= n;
            }
            lastReadEndAt = SystemClock.elapsedRealtime();
            return !stopRequested;
        }

        /** Fenêtre « oui / non » liée à sa carte ; marquée utilisée seulement si la capture est allée au bout. */
        private void serveReply(CommandCapture capture, String cardId) throws Exception {
            beep(false);
            beginCardCapture(cardId);
            CommandCapture.Result result;
            boolean lost = false;
            try {
                result = capture.run(CommandCapture.REPLY);
            } finally {
                lost = endCardCapture();
            }
            if (stopRequested || CommandCapture.CAUSE_INTERRUPTED.equals(result.cause)) {
                main.post(() -> onReplyNotUsed(cardId));
            } else if (lost) {
                Log.i(TAG, "réponse jetée : la carte a disparu pendant la capture");
            } else {
                main.post(() -> onReplyText(cardId, result));
            }
        }

        /** Bip, capture de la commande, puis texte (ou « rien entendu » en manuel) renvoyé au fil principal. */
        private void captureCommand(CommandCapture capture, boolean manual, List<short[]> preroll, String id)
                throws Exception {
            traceId = id;
            try {
                captureCommandBody(capture, manual, preroll, id);
            } catch (Exception | LinkageError | OutOfMemoryError e) {
                RequestLog.error(id, e);
                RequestLog.end(id, RequestTrace.Code.FIL_AUDIO);
                throw e;
            } finally {
                traceId = "";
                recallReopened = false;
            }
        }

        private void captureCommandBody(CommandCapture capture, boolean manual, List<short[]> preroll, String id)
                throws Exception {
            final String cardId = WakeBus.isConfirmPending() ? WakeBus.confirmId() : "";
            main.post(() -> {
                copilot.cancelQuestion();
                copilot.onUserGesture();
            });
            beep(false);
            main.post(() -> notifySpeechState(STATE_LISTENING));
            beginCardCapture(cardId);
            WakeBus.commandCaptureActive = true;
            WakeBus.voiceTrace.forgetCommand(); // nouvelle parole de l'utilisateur : la commande d'avant ne parlera plus
            CommandCapture.Result captured;
            boolean lost = false;
            try {
                captured = capture.run(cardId.isEmpty() ? CommandCapture.COMMAND : CommandCapture.COMMAND_WITH_VERDICT,
                        preroll);
            } finally {
                WakeBus.commandCaptureActive = false;
                lost = endCardCapture();
                main.post(() -> notifySpeechState(STATE_IDLE));
            }
            RequestLog.step(id, RequestTrace.Step.CAPTURE, CommandCapture.causeCode(captured.cause),
                    RequestTrace.Num.of(RequestTrace.Key.N, captured.speech ? 1 : 0));
            if (cardId.isEmpty() && !lost && recalled(captured, manual)) {
                RequestLog.step(id, RequestTrace.Step.CAPTURE, RequestTrace.Code.RAPPEL);
                captureCommandBody(capture, false, Collections.<short[]>emptyList(), id);   // 1.81 : une capture neuve
                return;
            }
            final CommandCapture.Result result = checkParle(captured, manual).withTraceId(id);
            // Calcul de Parakeet à faire : la veille repart tout de suite, même si elle s'arrête entre-temps.
            if (stopRequested && result.decoding == null) {
                RequestLog.end(id, RequestTrace.Code.ARRET);
                return;
            }
            if (lost) {
                Log.i(TAG, "commande jetée : la carte a disparu pendant la capture");
                RequestLog.end(id, RequestTrace.Code.CARTE_DISPARUE);
                return;
            }
            if (result.decoding != null) {
                submitDecoding(result, cardId, manual ? CaptureKind.MANUAL : CaptureKind.COMMAND);
                return;
            }
            if (result.isEmpty()) {
                RequestLog.end(id, CommandCapture.CAUSE_INTERRUPTED.equals(result.cause)
                        ? RequestTrace.Code.JETEE : RequestTrace.Code.RIEN_ENTENDU);
                if (manual) {
                    main.post(() -> onNothingHeard());
                }
                return;
            }
            main.post(() -> onCommandText(cardId, result, manual ? CaptureKind.MANUAL : CaptureKind.COMMAND));
        }

        /** Mémorise la carte de la capture qui commence (vide : aucune carte). */
        private void beginCardCapture(String cardId) {
            captureCardLost = false;
            captureCardId = cardId;
            if (!cardId.isEmpty() && !cardStillPending(cardId)) {
                captureCardLost = true;
            }
        }

        /** Termine le suivi de la carte ; vrai si elle a disparu pendant la capture. */
        private boolean endCardCapture() {
            boolean lost = !captureCardId.isEmpty() && (captureCardLost || !cardStillPending(captureCardId));
            captureCardId = "";
            captureCardLost = false;
            return lost;
        }

        private void afterCapture() throws Exception {
            ring.clear();
            engine.reset();
            fedSinceReset = false;
            lastTriggerMs = SystemClock.elapsedRealtime();
            rearm.onAccepted(lastTriggerMs);
        }

        /**
         * Applique la sensibilité ; renvoie vrai si l'empreinte ou le réglage wake_phrase a changé (la veille doit
         * redémarrer : reconnaisseur de l'étage 2 reconstruit pour le nouveau mode). Relu environ chaque seconde.
         */
        private boolean refreshSettings() {
            if (wakeWord != WakeBus.wakeWordActive) {
                // 1.42 : le mode d'écoute (ou l'écran, en conditional) ne veut plus ce fil : capture finie, il sort ici et
                // ne revient jamais au mot d'éveil ; le service relit le plan et lance, au besoin, un fil du bon mode.
                main.post(() -> onEngineChanged(this));
                return true;
            }
            WakeDecision.Mode wanted = AppSettings.wakeMode(WakeService.this);
            if (wanted != mode) {
                Log.i(TAG, "mot d'éveil : passage en mode " + wanted.setting + ", veille relancée");
                main.post(() -> onEngineChanged(this));
                return true;
            }
            WakeName wantedName = AppSettings.assistantName(WakeService.this);
            if (!WakeName.plain(wantedName.display).equals(WakeName.plain(name.display))) {
                Log.i(TAG, "mot d'éveil : nom changé, veille relancée");
                main.post(() -> onEngineChanged(this));
                return true;
            }
            if (VoiceprintStore.stamp(WakeService.this) != printStamp) {
                main.post(() -> onEngineChanged(this));
                return true;
            }
            applySensitivity();
            return false;
        }

        /** Curseur relu : seuil de l'étage 1 ET étiquette de séparation (journal), qui en dépend. */
        private void applySensitivity() {
            int level = VoiceprintStore.sensitivity(WakeService.this);
            engine.applySensitivity(level);
            String label = AppSettings.separationOf(print, level);
            if (!label.equals(printSeparation)) {
                Log.i(TAG, "séparation au curseur " + level + " : " + (label.isEmpty() ? "-" : label));
                printSeparation = label;
            }
        }

        private boolean readChunk(AudioRecord record, short[] chunk) {
            int got = 0;
            while (got < chunk.length && !stopRequested) {
                int n = record.read(chunk, got, chunk.length - got);
                if (n <= 0) {
                    return stopRequested;
                }
                got += n;
            }
            lastReadEndAt = SystemClock.elapsedRealtime();
            micLevel.report(chunk, SystemClock.elapsedRealtime());   // veille, commande, dictée : un seul point de mesure
            return true;
        }

        private void release(AudioRecord record) {
            micLevel.finish();
            if (echo != null) {
                echo.release();
                echo = null;
            }
            if (record == null) {
                if (btSlot[0] != null) { btSlot[0].release(); btSlot[0] = null; }
                return;
            }
            try {
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop();
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "stop AudioRecord : " + e.getClass().getSimpleName());
            }
            record.release();
            if (btSlot[0] != null) { btSlot[0].release(); btSlot[0] = null; }
        }
    }

    /** Bip court (non bloquant), sur le flux final de la voix. Rend l'instant où il a été lancé (elapsedRealtime), ou -1. */
    private long beep(boolean spontaneous) {
        return beeper.beep(spontaneous);   // 1.48 (lot A) : code déplacé à l'identique dans Beeper
    }

    // ---- exécution de la commande

    private void dispatch(String command, String traceId, boolean ownCommand, String voiceCheck) {
        if (WakePhrase.isStopCommand(command)) {
            RequestLog.end(traceId, RequestTrace.Code.STOP);
            core.runs().stopEverything(!ownCommand); // « Hey Clovis, stop » : le STOP est la commande du réveil, pas un geste suspect
            return;
        }
        ListenDriver listenDriver = ListenHub.driver;   // 1.48 (lot A) : créé par le cœur
        if (listenDriver != null && listenDriver.tryStartPhrase(command)) {
            Log.i(TAG, "phrase de démarrage de l'écoute muette reconnue");
            RequestLog.end(traceId, RequestTrace.Code.ECOUTE);
            return;
        }
        WakeBus.ActivityLink link = WakeBus.link;
        if (MainActivity.foreground && link != null) {
            WakeBus.voiceTrace.onCommandSent(SystemClock.elapsedRealtime());
            Log.i(TAG, "commande transmise à la page");
            // La page prend la main : une exécution sans interface plus ancienne ne doit plus rien lire.
            core.runs().bump();
            core.voice().clearQueue();
            copilot.cancelQuestion();
            core.voice().markIdle();
            followUpAfterSpeech = false;
            core.voice().stopEngine();
            RequestLog.step(traceId, RequestTrace.Step.ROUTE, RequestTrace.Code.PAGE);
            link.deliverCommand(command);
            RequestLog.end(traceId, RequestTrace.Code.PAGE);
            return;
        }
        WakeBus.voiceTrace.onCommandSent(SystemClock.elapsedRealtime());
        Log.i(TAG, "commande exécutée sans interface");
        RequestLog.step(traceId, RequestTrace.Step.ROUTE, RequestTrace.Code.SANS_INTERFACE);
        core.runs().runHeadless(command, traceId, voiceCheck);
    }

    /** Ce que le service offre au cœur quand il est attaché (1.48, lot A) : tout ce qui touche au micro de veille. */
    private final class WakeClient implements CoreMicClient {
        @Override
        public boolean capturing() {
            StandbyThread thread = standby;
            return WakeBus.captureActive || WakeBus.commandCaptureActive || (thread != null && thread.wakePending);
        }

        @Override
        public boolean replyArmed() {
            return replyRequest.get() != null;
        }

        @Override
        public boolean followUpPending(long now) {
            return followUpAfterSpeech || WakeBus.followUp.hasPending(now);
        }

        @Override
        public boolean modelsReady() {
            return !destroyed && WakeBus.modelsReady;
        }

        @Override
        public boolean stopStandbyChecked() {
            return WakeService.this.stopStandbyChecked();
        }

        /** Début d'une écoute muette : la veille rend le micro. Fin (micro rendu) : la veille reprend. */
        @Override
        public void onListening(boolean listening) {
            if (!destroyed) {
                applyStandby();
            }
        }

        @Override
        public boolean standbyRunning() {
            StandbyThread thread = standby;
            return thread != null && thread.isAlive() && !thread.stopRequested;
        }

        @Override
        public boolean standbyMicHeld() {
            StandbyThread thread = lastThread;
            return thread != null && thread.isAlive();   // arrêt demandé ou non : son AudioRecord peut être encore ouvert
        }

        @Override
        public boolean standbyWakeWord() {
            StandbyThread thread = standby;
            return thread != null && thread.wakeWord && thread.isAlive() && !thread.stopRequested;
        }

        @Override
        public void requestPresence(ParleWindowPlan.Mode mode) {
            presenceGrammar = mode == ParleWindowPlan.Mode.STANDBY_GRAMMAR;
            presenceRequestedAt = SystemClock.elapsedRealtime();
            presenceRequest.set(true);
            if (standby == null) {
                scheduleStandby(RESUME_DELAY_MS);
            }
        }

        @Override
        public void onSpeechStart() {
            applyStandby();
        }

        @Override
        public void onSpeechEnding(boolean cutByCall) {
            if (followUpAfterSpeech) {
                followUpAfterSpeech = false;
                // Demandée AVANT de marquer la parole finie : le fil qui tient le micro bascule droit en capture.
                if (!cutByCall) WakeBus.requestFollowUp(); // 1.45 : coupée par un appel = STOP, pas d'écoute
            }
        }

        @Override
        public void onSpeechIdle() {
            resumeAfterSpeech();
            maybeArmReply();
            maybeOpenFollowUp();
        }

        @Override
        public void expectAnswer() {
            if (destroyed) {
                return;
            }
            if (isDefaultNameSpeaking()) {
                // Le délai de 10 s ne part qu'à la fin de la parole (voir CoreVoice.sayNext).
                followUpAfterSpeech = true;
                // 1.27 : le micro reste ouvert (jeté) pendant la parole, prêt à la fin de la question.
                reconsiderHold();
            } else {
                WakeBus.requestFollowUp();
            }
        }

        @Override public void dropSpeechFollowUp() { followUpAfterSpeech = false; }
        @Override public void onVoiceCut() { releaseHold(); scheduleStandby(RESUME_DELAY_MS); }
        @Override public void breakGestureChain() { WakeService.this.breakGestureChain(); }
        @Override public void onPowerChanged() { WakeService.this.onPowerChanged(); }
        @Override public void onScreenChanged() { WakeService.this.onScreenChanged(); }
        @Override public void onServerMicMode(MicMode seen) { WakeService.this.onServerMicMode(seen); }

        /** Le cœur s'arrête : le service garde la veille et se rattachera au prochain cœur (aucun redémarrage lancé). */
        @Override
        public void onCoreStopped() {
            main.post(() -> {
                if (!destroyed) {
                    Log.i(TAG, "cœur arrêté : en attente du suivant");
                    CoreHub.whenReady(attachTask);
                }
            });
        }
    }
}
