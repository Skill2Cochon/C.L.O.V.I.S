package app.clovis.pocket;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Apprentissage de la voix en 8 phrases libres (contrat §L8). La page appelle {@link #start}, puis {@link #record}
 * (une prise de 8 s au plus) autant de fois qu'il faut, puis {@link #finish} ou {@link #cancel}. Le micro n'est ouvert
 * que pendant une prise ; l'audio est jeté dès que l'embedding est calculé. Journal : numéro, durée, état.
 */
final class SpeakerEnroller {
    private static final String TAG = "ClovisWake";
    /** Arrêt anticipé d'une prise : 3 s de parole comptée puis 0,8 s sans voix, ou 5 s de parole comptée. */
    private static final int TAIL_FRAMES = 40;
    private static final double VOICE_GATE = 150;
    private static final int VOICED_ENOUGH_MS = 5000;

    private final Context context;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicInteger generation = new AtomicInteger();
    private volatile boolean active;
    private volatile boolean recording;
    private SpeakerSession session;

    SpeakerEnroller(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Faux : modèle absent, micro pris (veille d'écoute, autre séance) ou permission refusée. Rien ne démarre alors. */
    synchronized boolean start() {
        if (active || WakeBus.listening || WakeBus.isActivityBusy()) {
            return false;
        }
        if (!SpeakerModelFile.present(context)) {
            Log.i(TAG, "locuteur : modèle absent");
            return false;
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        generation.incrementAndGet();
        session = new SpeakerSession(SpeakerModel.get(context));
        active = true;
        WakeBus.setActivityMic(true);
        return true;
    }

    /** Une prise de 8 s au plus ; résultat par {@code onSpeakerEnrollStep}. Ignoré hors séance ou pendant une prise. */
    synchronized void record() {
        if (!active || recording) {
            return;
        }
        recording = true;
        final int gen = generation.get();
        worker.execute(() -> {
            try {
                takeOne(gen);
            } finally {
                recording = false;
            }
        });
    }

    /** Termine : écrit l'empreinte si les 8 phrases sont là ; sinon {@code onSpeakerEnrollDone} avec la raison. */
    synchronized void finish() {
        if (!active) {
            return;
        }
        final int gen = generation.get();
        final SpeakerSession current = session;
        worker.execute(() -> {
            if (generation.get() != gen) {
                return;
            }
            SpeakerSession.Outcome out = current.finish(System.currentTimeMillis());
            SpeakerPrint merged = SpeakerPrintMerge.merge(SpeakerPrintStore.load(context), out.print);
            if (merged != null && SpeakerPrintStore.save(context, merged)) {
                Log.i(TAG, "locuteur : empreinte enregistrée (" + merged.n + " phrases, seuil "
                        + SpeakerDecision.fmt(merged.threshold) + ", intra min "
                        + SpeakerDecision.fmt(merged.intraMin) + ")");
                end(true, "", merged.threshold);
            } else {
                end(false, merged != null ? "modele_absent" : out.reason, 0);
            }
        });
    }

    synchronized void cancel() {
        if (!active) {
            return;
        }
        generation.incrementAndGet();
        end(false, "annule", 0);
    }

    void release() {
        cancel();
        worker.shutdown();
    }

    private synchronized void end(boolean ok, String reason, double threshold) {
        active = false;
        session = null;
        WakeBus.setActivityMic(false);
        page("onSpeakerEnrollDone", "{\"ok\":" + ok + ",\"reason\":\"" + reason + "\",\"threshold\":"
                + String.format(Locale.ROOT, "%.4f", threshold) + "}");
    }

    private void takeOne(int gen) {
        SpeakerSession current;
        synchronized (this) {
            current = session;
        }
        if (current == null) {
            return;
        }
        long t0 = System.currentTimeMillis();
        short[] pcm = capture(gen);
        if (generation.get() != gen) {
            return;
        }
        if (pcm == null) {
            synchronized (this) {
                if (generation.get() == gen) {
                    end(false, "annule", 0);
                }
            }
            return;
        }
        SpeakerSession.Step step = current.add(pcm);
        Log.i(TAG, "locuteur : apprentissage " + step.count + "/" + SpeakerDecision.PHRASES + " ("
                + (System.currentTimeMillis() - t0) + " ms, voix " + step.voicedMs + " ms, " + step.state + ")");
        page("onSpeakerEnrollStep", step.count + "," + SpeakerDecision.PHRASES + ",\"" + step.state + "\"");
    }

    /** Capture 16 kHz mono, 8 s au plus ; null si le micro est inutilisable. */
    private short[] capture(int gen) {
        int total = (int) (SpeakerAudio.CAPTURE_MAX_MS * SpeakerDecision.SAMPLE_RATE / 1000);
        int min = AudioRecord.getMinBufferSize(SpeakerDecision.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord record = null;
        try {
            record = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SpeakerDecision.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, SpeakerAudio.FRAME * 8));
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                return null;
            }
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                return null;
            }
            short[] pcm = new short[total];
            int got = 0;
            int voiced = 0;
            int quiet = 0;
            while (got + SpeakerAudio.FRAME <= total && generation.get() == gen) {
                int n = record.read(pcm, got, SpeakerAudio.FRAME);
                if (n <= 0) {
                    return null;
                }
                double s = 0;
                for (int i = 0; i < n; i++) {
                    s += (double) pcm[got + i] * pcm[got + i];
                }
                got += n;
                if (Math.sqrt(s / n) > VOICE_GATE) {
                    voiced++;
                    quiet = 0;
                } else {
                    quiet++;
                }
                if (voiced * 20 >= VOICED_ENOUGH_MS
                        || (voiced * 20 >= SpeakerAudio.SPEECH_MIN_MS && quiet >= TAIL_FRAMES)) {
                    break;
                }
            }
            return java.util.Arrays.copyOf(pcm, got);
        } catch (RuntimeException e) {
            Log.w(TAG, "AudioRecord (locuteur) : " + e.getClass().getSimpleName());
            return null;
        } finally {
            if (record != null) {
                try {
                    if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                        record.stop();
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "stop AudioRecord (locuteur) : " + e.getClass().getSimpleName());
                }
                record.release();
            }
        }
    }

    private static void page(String method, String jsArguments) {
        ListenHub.PageSink sink = ListenHub.page;
        if (sink != null) {
            sink.call(method, jsArguments);
        }
    }
}
