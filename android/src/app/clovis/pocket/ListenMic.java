package app.clovis.pocket;

import android.content.Context;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.List;

/**
 * Micro de l'écoute muette (1.36, lot 3b) : un fil qui ne fait QUE lire des blocs de 80 ms et les poser dans la file
 * ({@link ListenBlockQueue}) ; ni requête, ni calcul, ni journal de contenu. Avant d'ouvrir l'{@link ListenAudio}, la
 * veille « Hey Jarvis » rend le micro ({@link Standby#acquire}) ; elle le reprend à {@link #close}, quelle que soit la
 * fin. Un seul fil de lecture à la fois. Micro « pris » = lecture en échec, ou (dans la pièce seulement) enregistrement
 * rendu silencieux par le système.
 */
final class ListenMic implements ListenWorker.Mic {
    private static final String TAG = "ClovisListen";
    private static final long JOIN_MS = 1500L;

    /** Passage du micro entre la veille et l'écoute (appelé depuis le fil de la boucle, bloquant jusqu'à 3 s). */
    interface Standby {
        /** Vrai si la veille a bien rendu le micro ; faux : l'écoute n'ouvre PAS le sien. */
        boolean acquire();

        void release();
    }

    private final Context context;
    private final Standby standby;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean stopRequested;
    private volatile boolean failed;
    private volatile boolean silenced;
    private volatile boolean inCall;
    private final Object swap = new Object();
    private volatile ListenAudio audio;
    private Thread reader;
    private AudioManager.AudioRecordingCallback callback;

    /** Session audio du micro de l'écoute (-1 si fermé) : sert à reconnaître notre enregistrement (anneau). */
    int sessionId() {
        ListenAudio current = audio;
        return current == null ? -1 : current.sessionId();
    }

    ListenMic(Context context, Standby standby) {
        this.context = context.getApplicationContext();
        this.standby = standby;
    }

    @Override
    public boolean open(boolean call, CallRoute.Output output, ListenBlockQueue sink) {
        close();
        if (!standby.acquire()) {
            Log.w(TAG, "micro : la veille ne l'a pas rendu, écoute refusée");
            return false;
        }
        ListenAudio opened = new ListenAudio();
        if (!opened.open(context, call, output)) {
            standby.release();
            return false;
        }
        inCall = call;
        failed = false;
        silenced = false;
        stopRequested = false;
        watchSilencing();
        Thread thread = new Thread(() -> readLoop(opened, sink), "clovis-listen-mic");
        thread.setDaemon(true);
        synchronized (swap) {
            audio = opened;
            reader = thread;
        }
        thread.start();
        return true;
    }

    private void readLoop(ListenAudio source, ListenBlockQueue sink) {
        short[] block = new short[ListenTuning.BLOCK_SAMPLES];
        while (!stopRequested) {
            if (!source.read(block)) {
                failed = !stopRequested;
                return;
            }
            sink.offer(block);
        }
    }

    @Override
    public void close() {
        stopRequested = true;
        unwatchSilencing();
        ListenAudio closing;
        Thread thread;
        synchronized (swap) {   // close() peut venir du fil principal (service détruit) en même temps que du fil de la boucle
            closing = audio;
            thread = reader;
            audio = null;
            reader = null;
        }
        if (closing == null) {
            return;
        }
        closing.close();
        if (thread != null) {
            try {
                thread.join(JOIN_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        standby.release();
    }

    /** Lecture en échec, ou micro rendu silencieux par le système pendant une écoute dans la pièce. */
    boolean taken() {
        return failed || (!inCall && silenced);
    }

    private void watchSilencing() {
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return;
        }
        callback = new AudioManager.AudioRecordingCallback() {
            @Override
            public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                ListenAudio current = audio;
                int session = current == null ? -1 : current.sessionId();
                for (AudioRecordingConfiguration c : configs) {
                    if (c.getClientAudioSessionId() == session) {
                        noteSilenced(c.isClientSilenced());
                    }
                }
            }
        };
        try {
            am.registerAudioRecordingCallback(callback, main);
        } catch (RuntimeException e) {
            Log.w(TAG, "surveillance du micro refusée : " + e.getClass().getSimpleName());
            callback = null;
        }
    }

    /**
     * 1.46 : en appel, un micro rendu muet par le système n'arrête rien (voir {@link #taken}) ; chaque changement est
     * écrit dans la trace de l'écoute (étape MUET), pour qu'une queue d'appel sans parole ait une cause lisible.
     */
    private void noteSilenced(boolean now) {
        boolean changed = now != silenced;
        silenced = now;
        if (changed && inCall) {
            ListenTrace.shared().muet(now);
        }
    }

    private void unwatchSilencing() {
        AudioManager.AudioRecordingCallback old = callback;
        callback = null;
        if (old == null) {
            return;
        }
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        try {
            if (am != null) {
                am.unregisterAudioRecordingCallback(old);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "retrait de la surveillance du micro : " + e.getClass().getSimpleName());
        }
    }
}
