package app.clovis.pocket;

import android.content.Context;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * Bip court (non bloquant) sur le flux final de la voix (1.48, lot A) : extrait à l'identique de {@code WakeService.beep}
 * et partagé par le service du mot d'éveil et le cœur (bip de l'écoute muette). Tout fil.
 */
final class Beeper {
    private static final String TAG = "ClovisWake";
    static final int BEEP_VOLUME = 70;
    static final int BEEP_MS = 120;
    private static final long BEEP_RELEASE_MS = 400;

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());

    Beeper(Context context) {
        this.context = context;
    }

    /** Rend l'instant où le bip a été lancé (elapsedRealtime), ou -1. */
    long beep(boolean spontaneous) {
        try {
            ToneGenerator tone = new ToneGenerator(VoiceRoute.beepStream(context, spontaneous), BEEP_VOLUME);
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, BEEP_MS);
            long startedAt = SystemClock.elapsedRealtime();
            main.postDelayed(tone::release, BEEP_RELEASE_MS);
            return startedAt;
        } catch (RuntimeException e) {
            Log.w(TAG, "bip impossible : " + e.getClass().getSimpleName());
            return -1;
        }
    }
}
