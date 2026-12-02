package app.jarvis.pocket;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MicrophoneInfo;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.util.Log;

import java.io.IOException;
import java.util.List;

/**
 * 1.43 : lit la chaîne du micro de veille, UNE fois par ouverture, sur l'{@code AudioRecord} DÉJÀ ouvert (aucun second
 * micro, aucun effet créé, aucune permission nouvelle). Ne lit que des ENTIERS et des booléens ({@code getAudioSource},
 * {@code getType}, {@code getLocation}, {@code getPosition}, {@code isAvailable}, {@code isClientSilenced}) ; jamais un
 * nom, une adresse ni une description de périphérique (les trois méthodes de texte de {@code AudioDeviceInfo} et de
 * {@code MicrophoneInfo} sont interdites : une recherche de texte du build le contrôle). La conversion en classes fermées est dans
 * {@link WakeChain} (java pur, banc). Toute lecture qui échoue donne la valeur « inconnue » ; rien ne se propage.
 */
final class WakeChainProbe {
    private static final String TAG = "JarvisWake";
    /** Mètres en millimètres. */
    private static final float MM_PER_M = 1000f;

    private WakeChainProbe() {
    }

    static WakeChain.Chain read(Context context, AudioRecord record) {
        int source = -1;
        int deviceType = 0;
        int location = 0;
        int verticalMm = WakeChain.NO_POSITION;
        int active = 0;
        boolean silenced = false;
        try {
            source = record.getAudioSource();
        } catch (RuntimeException e) {
            logFail("source", e);
        }
        try {
            AudioDeviceInfo routed = record.getRoutedDevice();
            deviceType = routed == null ? 0 : routed.getType();
        } catch (RuntimeException e) {
            logFail("périphérique", e);
        }
        try {
            List<MicrophoneInfo> mics = record.getActiveMicrophones();
            if (mics != null && !mics.isEmpty()) {
                MicrophoneInfo mic = mics.get(0);
                location = mic.getLocation();
                MicrophoneInfo.Coordinate3F position = mic.getPosition();
                if (position != null && position != MicrophoneInfo.POSITION_UNKNOWN) {
                    verticalMm = Math.round(position.y * MM_PER_M);
                }
            }
        } catch (IOException | RuntimeException e) {
            logFail("micro", e);
        }
        try {
            AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            int session = record.getAudioSessionId();
            if (audio != null) {
                for (AudioRecordingConfiguration c : audio.getActiveRecordingConfigurations()) {
                    if (c.getClientAudioSessionId() == session) {
                        active = c.getEffects().size();
                        silenced = c.isClientSilenced();
                    }
                }
            }
        } catch (RuntimeException e) {
            logFail("configuration", e);
        }
        WakeChain.Chain chain = WakeChain.of(source, deviceType, location, verticalMm, available(0), available(1),
                available(2), active, silenced);
        Log.i(TAG, "chaîne du micro : source " + chain.src + ", périphérique " + chain.dev + ", position " + chain.pos
                + ", effets existants agc " + chain.fxAgcAvailable + " ns " + chain.fxNsAvailable + " aec "
                + chain.fxAecAvailable + ", effets actifs " + chain.fxActive + ", coupé par Android " + chain.silencedByOs);
        return chain;
    }

    /** 0 = réducteur de gain, 1 = suppression de bruit, 2 = annulation d'écho : l'effet existe-t-il sur ce téléphone ? */
    private static boolean available(int effect) {
        try {
            switch (effect) {
                case 0:
                    return AutomaticGainControl.isAvailable();
                case 1:
                    return NoiseSuppressor.isAvailable();
                default:
                    return AcousticEchoCanceler.isAvailable();
            }
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void logFail(String what, Exception e) {
        Log.w(TAG, "chaîne du micro : " + what + " illisible (" + e.getClass().getSimpleName() + ")");
    }
}
