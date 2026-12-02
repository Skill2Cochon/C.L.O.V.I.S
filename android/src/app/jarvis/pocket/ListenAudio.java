package app.jarvis.pocket;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;

import java.util.Locale;

/**
 * Branchée au lot 3b (par {@link ListenMic}).
 * Source audio de l'écoute muette (implémente {@link ListenPorts.AudioSource}) avec {@link AudioRecord}, 16 kHz mono.
 * La source est choisie par son NOM dans {@link ListenTuning} (pièce ou appel) ; sortie = écouteur en appel : micro du
 * haut préféré par {@code setPreferredDevice}. AUCUNE annulation d'écho n'est créée ni attachée (on veut le son du
 * haut-parleur). Libération sûre et répétable. Journal : classes d'erreur seulement.
 */
final class ListenAudio implements ListenPorts.AudioSource {
    private static final String TAG = "JarvisListen";
    private static final int BUFFER_BLOCKS = 16;

    private volatile AudioRecord record;

    /** Ouvre le micro. Faux si l'ouverture échoue (micro pris, permission) ; l'objet reste alors inerte. */
    boolean open(Context context, boolean inCall, CallRoute.Output output) {
        String name = inCall ? ListenTuning.CALL_AUDIO_SOURCE : ListenTuning.ROOM_AUDIO_SOURCE;
        AudioDeviceInfo device = null;
        if (inCall && ListenTuning.CALL_PREFER_TOP_MIC_ON_EARPIECE && output == CallRoute.Output.EARPIECE) {
            device = topMic(context);
        }
        return openWith(name, device);
    }

    /**
     * Sonde des essais C1 à C5 : source et micro choisis par leur nom ({@code haut}, {@code bas}, {@code defaut}). Faux si
     * le micro demandé n'existe pas sur l'appareil.
     */
    boolean openProbe(Context context, String sourceName, String micName) {
        AudioDeviceInfo device = micByName(context, micName);
        if (device == null && ("haut".equals(micName) || "bas".equals(micName))) {
            return false;
        }
        return openWith(sourceName, device);
    }

    private boolean openWith(String name, AudioDeviceInfo device) {
        close();
        int min = AudioRecord.getMinBufferSize(ListenTuning.SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        int bytes = Math.max(min, ListenTuning.BLOCK_SAMPLES * 2 * BUFFER_BLOCKS);
        AudioRecord created = null;
        try {
            created = new AudioRecord(sourceOf(name), ListenTuning.SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, bytes);
            if (created.getState() != AudioRecord.STATE_INITIALIZED) {
                release(created);
                return false;
            }
            if (device != null) {
                created.setPreferredDevice(device);
            }
            created.startRecording();
            if (created.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                release(created);
                return false;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "AudioRecord : " + e.getClass().getSimpleName());
            release(created);
            return false;
        }
        record = created;
        return true;
    }

    /** Micro intégré dont l'adresse contient « top » (haut) ou « bottom » (bas), STRICTEMENT ; null sinon ou « defaut ». */
    private static AudioDeviceInfo micByName(Context context, String micName) {
        String word = "haut".equals(micName) ? "top" : "bas".equals(micName) ? "bottom" : null;
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (word == null || am == null) {
            return null;
        }
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            String address = d.getAddress();
            if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC && address != null
                    && address.toLowerCase(Locale.ROOT).contains(word)) {
                return d;
            }
        }
        return null;
    }

    /** Session audio du micro ouvert (pour reconnaître notre enregistrement), ou -1. */
    int sessionId() {
        AudioRecord r = record;
        return r == null ? -1 : r.getAudioSessionId();
    }

    @Override
    public boolean read(short[] block) {
        AudioRecord r = record;
        if (r == null) {
            return false;
        }
        int got = 0;
        try {
            while (got < block.length) {
                int n = r.read(block, got, block.length - got);
                if (n <= 0) {
                    return false;
                }
                got += n;
            }
        } catch (RuntimeException e) {
            return false;
        }
        return true;
    }

    @Override
    public void close() {
        AudioRecord r = record;
        record = null;
        release(r);
    }

    /** Micro intégré dont l'adresse dit « top » ; sinon le premier micro intégré ; sinon null. */
    private static AudioDeviceInfo topMic(Context context) {
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return null;
        }
        AudioDeviceInfo first = null;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (d.getType() != AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                continue;
            }
            String address = d.getAddress();
            if (address != null && address.toLowerCase(Locale.ROOT).contains("top")) {
                return d;
            }
            if (first == null) {
                first = d;
            }
        }
        return first;
    }

    static int sourceOf(String name) {
        switch (name) {
            case "UNPROCESSED":
                return MediaRecorder.AudioSource.UNPROCESSED;
            case "MIC":
                return MediaRecorder.AudioSource.MIC;
            case "VOICE_COMMUNICATION":
                return MediaRecorder.AudioSource.VOICE_COMMUNICATION;
            case "CAMCORDER":
                return MediaRecorder.AudioSource.CAMCORDER;
            default:
                return MediaRecorder.AudioSource.VOICE_RECOGNITION;
        }
    }

    private static void release(AudioRecord r) {
        if (r == null) {
            return;
        }
        try {
            if (r.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                r.stop();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "arrêt : " + e.getClass().getSimpleName());
        }
        try {
            r.release();
        } catch (RuntimeException e) {
            Log.w(TAG, "libération : " + e.getClass().getSimpleName());
        }
    }
}
