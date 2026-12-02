package app.clovis.pocket;

import android.media.AudioRecord;
import android.media.audiofx.AcousticEchoCanceler;
import android.util.Log;

/**
 * Annuleur d'écho d'Android sur l'AudioRecord de veille (1.66, cahier 6.2). Rien de propre à un appareil : seul
 * {@link AcousticEchoCanceler#isAvailable()} décide ; indisponible ou en échec, rien n'est attaché et le comportement reste
 * celui d'avant. Aucune permission. Relâché avec l'AudioRecord.
 *
 * <p>1.81 : attaché et éprouvé au démarrage (donc {@link #active()} comme avant), puis COUPÉ tout de suite : il n'est allumé
 * que pendant la parole de Clovis ({@link #want}, porte {@link EchoGate}), jamais pendant la dictée de l'utilisateur.
 */
final class EchoCancel {
    private static final String TAG = "ClovisWake";

    /** Vrai seulement si un annuleur est réellement attaché ET actif sur le micro de veille (revue 1.66). */
    private static volatile boolean attached;

    private final AcousticEchoCanceler effect;
    private final EchoGate gate = new EchoGate(on -> setEffect(on), line -> Log.i(TAG, line));

    private EchoCancel(AcousticEchoCanceler effect) {
        this.effect = effect;
    }

    private void setEffect(boolean on) {
        effect.setEnabled(on);
    }

    /** Allume (parole de Clovis) ou coupe l'annuleur ; sans annuleur, rien. Si le rallumage devient impossible, {@link #active()} tombe. */
    static void want(EchoCancel echo, boolean on) {
        if (echo != null) {
            echo.gate.want(on);
            attached = attached && echo.gate.usable();
        }
    }

    static boolean active() {
        return attached;
    }

    static boolean available() {
        try {
            return AcousticEchoCanceler.isAvailable();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** Attache l'annuleur à la session de {@code record} ; null si absent ou en échec (jamais d'exception). */
    static EchoCancel attach(AudioRecord record) {
        if (record == null || !available()) {
            return null;
        }
        try {
            AcousticEchoCanceler aec = AcousticEchoCanceler.create(record.getAudioSessionId());
            if (aec == null) {
                return null;
            }
            aec.setEnabled(true);
            if (!aec.getEnabled()) {
                aec.release();
                return null;
            }
            attached = true;
            Log.i(TAG, "annuleur d'écho attaché au micro de veille");
            EchoCancel echo = new EchoCancel(aec);
            echo.gate.park();   // 1.81 : coupé tout de suite, allumé seulement pendant la parole de Clovis
            return echo;
        } catch (RuntimeException | LinkageError e) {
            Log.w(TAG, "annuleur d'écho : " + e.getClass().getSimpleName());
            return null;
        }
    }

    void release() {
        attached = false;
        String summary = gate.summary();
        if (summary != null) {
            Log.i(TAG, summary);
        }
        try {
            effect.release();
        } catch (RuntimeException | LinkageError e) {
            Log.w(TAG, "annuleur d'écho : relâche " + e.getClass().getSimpleName());
        }
    }
}
