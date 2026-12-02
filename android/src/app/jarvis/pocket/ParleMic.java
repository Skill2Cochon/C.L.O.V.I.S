package app.jarvis.pocket;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;
import android.util.Log;

import org.vosk.Model;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Micro court de la fenêtre « parle » quand la veille du mot d'éveil ne tourne pas (1.48, lot B, L9). Fil
 * {@code jarvis-parle} : demande le micro à {@link MicArbiter} (PARLE, refusé si autre chose le tient), ouvre un
 * AudioRecord à la fin de la question (jamais pendant : pas d'écho de la voix de Jarvis), joue le bip dès que
 * l'enregistrement tourne, nourrit une {@link ParleSession} (grammaire seule) ou un {@link PresenceTap} (empreinte « parle »,
 * embedding de {@link HotwordDetector}), puis ferme tout et poste le résultat sur le fil principal. Le contrôle de voix
 * ({@link CommandGate}) passe avant tout accord. Pendant la question, {@link #prepare} prend le bail Vosk (et précharge le
 * détecteur si l'empreinte est apprise). L'audio ne vit qu'en mémoire ; le journal ne porte que nombres et classes.
 */
final class ParleMic {
    private static final String TAG = "JarvisWake";
    private static final int SAMPLE_RATE = 16000;
    private static final int BLOCK = 1280;
    private static final int BUFFER_CHUNKS = 16;
    private static final int VERIFY_SAMPLES = SAMPLE_RATE * 16 / 10;
    private static final int POST_TRIGGER_BLOCKS = 4;
    private static final long MODEL_WAIT_MS = 2000;
    private static final long DETECTOR_WAIT_S = 2;
    private static final long STOP_WAIT_MS = 2000;
    private static final long LEASE_SAFETY_MS = 40_000;
    private static final String ASSET_DIR = "wake/";

    /** Résultat rempli par le fil du micro court. */
    private static final class Out {
        volatile PresenceWindow.Result result = PresenceWindow.Result.INTERRUPTED;
        volatile String say;
        volatile String check = VoiceCheck.OFF;
    }

    private final JarvisCore core;
    private final Context context;
    private final ExecutorService preloader = Executors.newSingleThreadExecutor(r -> new Thread(r, "jarvis-parle-load"));
    private final Runnable leaseSafety = this::onLeaseSafety;
    private volatile Thread thread;
    private volatile boolean stopFlag;
    /** Fil principal seulement. */
    private boolean leaseHeld;
    private Future<HotwordDetector> preloaded;

    ParleMic(JarvisCore core, Context context) {
        this.core = core;
        this.context = context.getApplicationContext();
    }

    /** Contrôle de voix d'un « parle » : jamais de passage « écran » (pas de bouton), pas d'audio du mot d'éveil. */
    static ParleSession.Gate commandGate() {
        return segment -> CommandGate.run(null, segment, false);
    }

    boolean running() {
        return thread != null;
    }

    // ---- pendant la question (fil principal)

    /** La question du copilote part : le modèle Vosk (et le détecteur de l'empreinte) se chargent pendant qu'elle est dite. */
    void prepare(ParleWindowPlan.Mode mode) {
        if (!leaseHeld) {
            leaseHeld = true;
            core.vosk().acquire(SttLeasePlan.Owner.PARLE);
        }
        if (CoreRoute.ownMicUsesPrint(mode) && preloaded == null) {
            try {
                preloaded = preloader.submit(this::loadDetector);
            } catch (RejectedExecutionException e) {
                preloaded = null;
            }
        }
        core.main().removeCallbacks(leaseSafety);
        core.main().postDelayed(leaseSafety, LEASE_SAFETY_MS);
    }

    /** La question a été retirée ou annulée avant l'ouverture : le bail ne reste pas pris. */
    private void onLeaseSafety() {
        if (thread == null) {
            releaseResources();
        }
    }

    private void releaseResources() {
        core.main().removeCallbacks(leaseSafety);
        if (leaseHeld) {
            leaseHeld = false;
            core.vosk().release(SttLeasePlan.Owner.PARLE);
        }
        Future<HotwordDetector> unused = preloaded;
        preloaded = null;
        if (unused != null) {
            try {
                preloader.execute(() -> closeDetector(awaitDetector(unused)));
            } catch (RejectedExecutionException e) {
                // cœur arrêté : le processus libère de toute façon
            }
        }
    }

    // ---- ouverture de la fenêtre (fil principal)

    void open(ParleWindowPlan.Mode mode) {
        if (core.stopped()) {
            return;
        }
        if (thread != null) {
            fail(CopilotTrace.Why.MICRO_PRIS);
            return;
        }
        MicArbiter.Grant grant = core.mic().request(MicArbiter.Owner.PARLE);
        if (!grant.granted()) {
            Log.i(TAG, "copilote : micro court refusé par l'arbitre (" + grant.preempted + ")");
            fail(CopilotTrace.Why.MICRO_PRIS);
            return;
        }
        CoreMicClient client = core.client();
        if (client != null) {
            client.onListening(WakeBus.listening);   // l'arbitre tient PARLE : la veille se réaligne et rend son micro
        }
        if (!leaseHeld) {
            prepare(mode);   // le plan a changé entre la question et la fin de la voix : même chemin, un peu plus tard
        }
        stopFlag = false;
        final Future<HotwordDetector> detector = preloaded;
        preloaded = null;
        final long token = grant.token;
        Thread t = new Thread(() -> run(mode, token, detector), "jarvis-parle");
        thread = t;
        t.start();
    }

    /** Ferme la fenêtre en cours et attend la mort du fil ; vrai si le micro est rendu. Tout fil (2 s au plus). */
    boolean stopAndWait() {
        stopFlag = true;
        Thread t = thread;
        if (t == null || t == Thread.currentThread()) {
            return true;
        }
        try {
            t.join(STOP_WAIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return !t.isAlive();
    }

    /** Arrêt du cœur. */
    void stop() {
        stopAndWait();
        releaseResources();
        preloader.shutdown();
    }

    private void fail(CopilotTrace.Why why) {
        core.main().post(() -> {
            if (!core.stopped()) {
                core.copilot().onPresenceFailed(why);
            }
        });
    }

    // ---- fil du micro court

    private void run(ParleWindowPlan.Mode mode, long token, Future<HotwordDetector> detectorFuture) {
        final Out out = new Out();
        CopilotTrace.Why failure = null;
        AudioRecord record = null;
        PresenceVerifier verifier = null;
        PresenceTap tap = null;
        HotwordDetector detector = null;
        try {
            Model model = awaitModel();
            if (model == null) {
                failure = CopilotTrace.Why.MODELE_ABSENT;
                return;
            }
            boolean print = CoreRoute.ownMicUsesPrint(mode);
            if (print) {
                detector = awaitDetector(detectorFuture);
                tap = detector == null ? null : PresenceTap.create(context, model, (r, say, check) -> {
                    out.result = r;
                    out.say = say;
                    out.check = check;
                });
                if (tap == null) {
                    failure = CopilotTrace.Why.MODELE_ABSENT;
                    return;
                }
            } else {
                verifier = new PresenceVerifier(model, AppSettings.assistantName(context));
            }
            if (!awaitStandbyGone()) {
                failure = CopilotTrace.Why.MICRO_PRIS;   // le fil de veille tient encore son AudioRecord
                return;
            }
            record = openRecord();
            if (record == null) {
                failure = CopilotTrace.Why.MICRO_PRIS;
                return;
            }
            long openedAt = SystemClock.elapsedRealtime();
            if (print) {
                runPrint(record, tap, detector, token, openedAt);
            } else {
                runGrammar(record, verifier, token, openedAt, out);
            }
        } catch (IOException | RuntimeException | LinkageError e) {
            Log.w(TAG, "copilote : micro court en échec (" + e.getClass().getSimpleName() + ")");
            if (failure == null && record == null) {
                failure = CopilotTrace.Why.MODELE_ABSENT;
            }
        } catch (Exception e) {
            Log.w(TAG, "copilote : micro court en échec (" + e.getClass().getSimpleName() + ")");
        } finally {
            if (tap != null) {
                tap.interrupt();
                tap.close();
            }
            closeQuietly(verifier);
            closeDetector(detector);
            release(record);
            core.mic().release(MicArbiter.Owner.PARLE, token);
            thread = null;
            final CopilotTrace.Why why = failure;
            core.main().post(() -> finishOnMain(out, why));
        }
    }

    private void runGrammar(AudioRecord record, PresenceVerifier verifier, long token, long openedAt, Out out) {
        ParleSession session = new ParleSession(verifier::verify, commandGate(), ParleSession.windowSamples(),
                (long) Beeper.BEEP_MS * ParleSession.SAMPLES_PER_MS);
        long beepAt = core.beeper().beep(true);   // l'enregistrement tourne : le bip suit la fin de la question
        Log.i(TAG, FollowUpTiming.beepLine(beepAt, WakeBus.followUpTiming.speechEndAt(), openedAt));
        short[] chunk = new short[BLOCK];
        while (!session.done()) {
            if (mustStop(token) || !readFully(record, chunk)) {
                session.interrupt();
                break;
            }
            session.onBlock(chunk);
        }
        out.result = session.result();
        out.say = session.refusalPhrase();
        out.check = session.voiceCheck();
        if (!session.logLine().isEmpty()) {
            Log.i(TAG, "copilote : " + session.logLine());
        }
    }

    private void runPrint(AudioRecord record, PresenceTap tap, HotwordDetector detector, long token, long openedAt)
            throws Exception {
        final AudioRing ring = new AudioRing(SAMPLE_RATE * 3);
        PresenceTap.Loop loop = new PresenceTap.Loop() {
            @Override
            public float[] readMore(short[] c) throws Exception {
                if (mustStop(token) || !readFully(record, c)) {
                    return null;
                }
                ring.push(c);
                return detector.feedEmbedding(c);
            }

            @Override
            public short[] tail(int samples) {
                return ring.tail(samples);
            }

            @Override
            public long beep() {
                return core.beeper().beep(true);
            }
        };
        detector.reset();
        long beepAt = tap.open(SystemClock.elapsedRealtime(), loop, Beeper.BEEP_MS);
        Log.i(TAG, FollowUpTiming.beepLine(beepAt, WakeBus.followUpTiming.speechEndAt(), openedAt));
        short[] chunk = new short[BLOCK];
        while (tap.isOpen()) {
            if (mustStop(token) || !readFully(record, chunk)) {
                tap.interrupt();
                break;
            }
            ring.push(chunk);
            float[] embedding = detector.feedEmbedding(chunk);
            if (!tap.onBlock(embedding, chunk, SystemClock.elapsedRealtime(), loop, VERIFY_SAMPLES,
                    POST_TRIGGER_BLOCKS)) {
                break;
            }
        }
    }

    /** Résultat sur le fil principal : bail rendu, veille réalignée, coordinateur prévenu (échec d'ouverture ou résultat). */
    private void finishOnMain(Out out, CopilotTrace.Why failure) {
        releaseResources();
        if (core.stopped()) {
            return;
        }
        if (failure != null) {
            core.copilot().onPresenceFailed(failure);
        } else {
            core.copilot().onPresenceResult(out.result, out.say, out.check);
        }
        CoreMicClient client = core.client();
        if (client != null) {
            client.onListening(WakeBus.listening);   // le micro est rendu : la veille se réaligne
        }
    }

    /** La fenêtre cède la place : bouton micro, carte, appel, arrêt, question annulée, micro repris par l'écoute. */
    private boolean mustStop(long token) {
        return ParleWindowPlan.mustStop(stopFlag, core.stopped(), core.mic().holds(MicArbiter.Owner.PARLE, token),
                WakeBus.hasManualRequest(), WakeBus.isConfirmPending(), WakeBus.captureStopRequested,
                core.copilot().audioModeNormal(), core.copilot().windowPending(), WakeBus.activityMic, PowerWatch.saver());
    }

    /**
     * La veille n'a pas de jeton dans l'arbitre : un fil de veille dont l'arrêt est demandé peut encore tenir son
     * AudioRecord. On attend sa mort (3 s au plus, comme l'écoute) avant d'ouvrir le nôtre ; sinon échec micro_pris.
     */
    private boolean awaitStandbyGone() {
        long start = SystemClock.elapsedRealtime();
        while (true) {
            CoreMicClient client = core.client();
            boolean alive = client != null && client.standbyMicHeld();
            switch (ParleWindowPlan.standbyWait(alive, SystemClock.elapsedRealtime() - start)) {
                case OPEN:
                    return true;
                case FAIL:
                    Log.i(TAG, "copilote : micro court non ouvert (fil de veille encore vivant)");
                    return false;
                default:
                    break;
            }
            if (stopFlag) {
                return false;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private Model awaitModel() {
        long deadline = SystemClock.elapsedRealtime() + MODEL_WAIT_MS;
        while (!stopFlag) {
            Model model = core.vosk().model();
            if (model != null) {
                return model;
            }
            if (SystemClock.elapsedRealtime() >= deadline) {
                break;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Log.i(TAG, "copilote : fenêtre « parle » non ouverte (modèle Vosk pas prêt)");
        return null;
    }

    private HotwordDetector awaitDetector(Future<HotwordDetector> future) {
        if (future == null) {
            return loadDetector();
        }
        try {
            return future.get(DETECTOR_WAIT_S, TimeUnit.SECONDS);
        } catch (Exception e) {
            future.cancel(true);
            return null;
        }
    }

    private HotwordDetector loadDetector() {
        try {
            byte[] embedding = readAsset("embedding_model.onnx");
            byte[] wake = readAsset("hey_jarvis_v0.1.onnx");
            return new HotwordDetector(embedding, wake);
        } catch (Exception | LinkageError e) {
            Log.w(TAG, "copilote : détecteur du micro court indisponible (" + e.getClass().getSimpleName() + ")");
            return null;
        }
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = context.getAssets().open(ASSET_DIR + name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void closeDetector(HotwordDetector detector) {
        if (detector != null) {
            try {
                detector.close();
            } catch (RuntimeException | LinkageError e) {
                Log.w(TAG, "copilote : fermeture du détecteur du micro court : " + e.getClass().getSimpleName());
            }
        }
    }

    private static void closeQuietly(PresenceVerifier verifier) {
        if (verifier != null) {
            try {
                verifier.close();
            } catch (RuntimeException | LinkageError e) {
                Log.w(TAG, "copilote : fermeture du vérificateur du micro court : " + e.getClass().getSimpleName());
            }
        }
    }

    // ---- AudioRecord (même ouverture que le fil de veille : VOICE_RECOGNITION, 16 kHz mono)

    private AudioRecord openRecord() {
        int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int bytes = Math.max(min, BLOCK * 2 * BUFFER_CHUNKS);
        AudioRecord record = null;
        try {
            record = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes);
            if (record.getState() == AudioRecord.STATE_INITIALIZED) {
                record.startRecording();
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    return record;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "copilote : AudioRecord du micro court : " + e.getClass().getSimpleName());
        }
        release(record);
        return null;
    }

    private static boolean readFully(AudioRecord record, short[] buffer) {
        int got = 0;
        while (got < buffer.length) {
            int n = record.read(buffer, got, buffer.length - got);
            if (n <= 0) {
                return false;
            }
            got += n;
        }
        return true;
    }

    private static void release(AudioRecord record) {
        if (record == null) {
            return;
        }
        try {
            record.stop();
        } catch (RuntimeException e) {
            // déjà arrêté
        }
        record.release();
    }
}
