package app.clovis.pocket;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;

/**
 * Routage temporaire du micro Bluetooth (BLE Headset ou SCO HFP) pendant une capture de commande vocale.
 * Aucun nom, adresse ou description de périphérique n'est lu ni journalisé.
 */
final class BluetoothMicRoute {
    private static final String TAG = "ClovisWake";
    private static final long ROUTE_WAIT_MS = 800;
    private static final long ROUTE_POLL_MS = 40;

    private final AudioManager audioManager;
    private final AudioDeviceInfo inputDevice;
    private final int deviceType;
    private boolean released;

    private BluetoothMicRoute(AudioManager audioManager, AudioDeviceInfo inputDevice, int deviceType) {
        this.audioManager = audioManager;
        this.inputDevice = inputDevice;
        this.deviceType = deviceType;
    }

    static boolean hasHeadset(Context context) {
        AudioManager am = context.getSystemService(AudioManager.class);
        if (am == null || !BluetoothAssistPlan.audioModeAllowsBluetoothCapture(am.getMode())) {
            return false;
        }
        return findBluetoothDeviceType(am) != 0;
    }

    private static int findBluetoothDeviceType(AudioManager am) {
        if (Build.VERSION.SDK_INT >= 31) {
            List<AudioDeviceInfo> devices = am.getAvailableCommunicationDevices();
            int[] types = new int[devices.size()];
            for (int i = 0; i < devices.size(); i++) {
                types[i] = devices.get(i).getType();
            }
            return BluetoothAssistPlan.pickBluetoothMicType(types);
        }
        AudioDeviceInfo[] inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS);
        int[] types = new int[inputs.length];
        for (int i = 0; i < inputs.length; i++) {
            types[i] = inputs[i].getType();
        }
        return BluetoothAssistPlan.pickBluetoothMicType(types) == BluetoothAssistPlan.TYPE_BLUETOOTH_SCO
                ? BluetoothAssistPlan.TYPE_BLUETOOTH_SCO : 0;
    }

    private static AudioDeviceInfo findCommunicationDevice(AudioManager am, int preferredType) {
        if (Build.VERSION.SDK_INT < 31 || preferredType == 0) {
            return null;
        }
        for (AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
            if (d.getType() == preferredType) {
                return d;
            }
        }
        return null;
    }

    private static AudioDeviceInfo findInputDevice(AudioManager am, int preferredType) {
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (d.getType() == preferredType) {
                return d;
            }
        }
        if (preferredType != BluetoothAssistPlan.TYPE_BLUETOOTH_SCO) {
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (d.getType() == BluetoothAssistPlan.TYPE_BLUETOOTH_SCO) {
                    return d;
                }
            }
        }
        return null;
    }

    static BluetoothMicRoute tryAcquire(Context context) {
        AudioManager am = context.getSystemService(AudioManager.class);
        if (am == null || !BluetoothAssistPlan.audioModeAllowsBluetoothCapture(am.getMode())) {
            return null;
        }
        int targetType = findBluetoothDeviceType(am);
        if (targetType == 0) {
            return null;
        }
        long start = SystemClock.elapsedRealtime();
        try {
            am.setMode(AudioManager.MODE_IN_COMMUNICATION);
            if (Build.VERSION.SDK_INT >= 31) {
                AudioDeviceInfo chosen = findCommunicationDevice(am, targetType);
                if (chosen == null || !am.setCommunicationDevice(chosen)) {
                    restoreMode(am);
                    return null;
                }
                int chosenId = chosen.getId();
                while (SystemClock.elapsedRealtime() - start < ROUTE_WAIT_MS) {
                    AudioDeviceInfo cur = am.getCommunicationDevice();
                    if (cur != null && cur.getId() == chosenId) {
                        AudioDeviceInfo input = findInputDevice(am, targetType);
                        Log.i(TAG, "micro Bluetooth activé (type " + targetType + " en "
                                + (SystemClock.elapsedRealtime() - start) + " ms)");
                        return new BluetoothMicRoute(am, input, targetType);
                    }
                    Thread.sleep(ROUTE_POLL_MS);
                }
                am.clearCommunicationDevice();
                restoreMode(am);
                return null;
            } else {
                am.startBluetoothSco();
                am.setBluetoothScoOn(true);
                while (SystemClock.elapsedRealtime() - start < ROUTE_WAIT_MS) {
                    if (am.isBluetoothScoOn()) {
                        AudioDeviceInfo input = findInputDevice(am, targetType);
                        Log.i(TAG, "micro Bluetooth activé (type " + targetType + " en "
                                + (SystemClock.elapsedRealtime() - start) + " ms)");
                        return new BluetoothMicRoute(am, input, targetType);
                    }
                    Thread.sleep(ROUTE_POLL_MS);
                }
                am.setBluetoothScoOn(false);
                am.stopBluetoothSco();
                restoreMode(am);
                return null;
            }
        } catch (InterruptedException e) {
            cleanupRoute(am);
            Thread.currentThread().interrupt();
            return null;
        } catch (RuntimeException e) {
            Log.w(TAG, "micro Bluetooth refusé : " + e.getClass().getSimpleName());
            cleanupRoute(am);
            return null;
        }
    }

    private static void cleanupRoute(AudioManager am) {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                am.clearCommunicationDevice();
            } else {
                am.setBluetoothScoOn(false);
                am.stopBluetoothSco();
            }
        } catch (RuntimeException ignored) {
        }
        restoreMode(am);
    }

    private static void restoreMode(AudioManager am) {
        try {
            if (am.getMode() == AudioManager.MODE_IN_COMMUNICATION) {
                am.setMode(AudioManager.MODE_NORMAL);
            }
        } catch (RuntimeException ignored) {
        }
    }

    AudioRecord openRecord(int sampleRate, int bufferBytes) {
        AudioRecord record = null;
        try {
            record = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sampleRate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes);
            if (record.getState() == AudioRecord.STATE_INITIALIZED) {
                if (inputDevice != null) {
                    record.setPreferredDevice(inputDevice);
                }
                record.startRecording();
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    return record;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "AudioRecord Bluetooth : " + e.getClass().getSimpleName());
        }
        releaseRecord(record);
        return null;
    }

    private static void releaseRecord(AudioRecord record) {
        if (record == null) {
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
    }

    static int bufferBytes(int sampleRate, int bufferChunks) {
        int min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        return Math.max(min, HotwordDetector.CHUNK * 2 * bufferChunks);
    }

    static AudioRecord openStandbyRecord(Context context, boolean wakeWord, int sampleRate, int bufferChunks,
            BluetoothMicRoute[] routeSlot) {
        int bytes = bufferBytes(sampleRate, bufferChunks);
        if (!wakeWord) {
            BluetoothMicRoute bt = tryAcquire(context);
            if (bt != null) {
                AudioRecord btRec = bt.openRecord(sampleRate, bytes);
                if (btRec != null) {
                    routeSlot[0] = bt;
                    return btRec;
                }
                bt.release();
            }
        }
        AudioRecord record = null;
        try {
            record = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes);
            if (record.getState() == AudioRecord.STATE_INITIALIZED) {
                record.startRecording();
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    return record;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "AudioRecord : " + e.getClass().getSimpleName());
        }
        releaseRecord(record);
        return null;
    }

    synchronized void release() {
        if (released) {
            return;
        }
        released = true;
        cleanupRoute(audioManager);
        Log.i(TAG, "micro Bluetooth rendu");
    }

    int deviceType() {
        return deviceType;
    }

    static final class ManualSession implements AutoCloseable {
        final BluetoothMicRoute route;
        final AudioRecord record;
        private final AudioRecord pausedStandby;

        private ManualSession(BluetoothMicRoute route, AudioRecord record, AudioRecord pausedStandby) {
            this.route = route;
            this.record = record;
            this.pausedStandby = pausedStandby;
        }

        static ManualSession tryOpen(Context context, AudioRecord pausedStandby, int sampleRate, int bufferChunks) {
            if (!hasHeadset(context)) {
                return null;
            }
            boolean wasRecording = false;
            if (pausedStandby != null) {
                try {
                    if (pausedStandby.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                        pausedStandby.stop();
                        wasRecording = true;
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "pause micro veille pour Bluetooth : " + e.getClass().getSimpleName());
                }
            }
            BluetoothMicRoute route = tryAcquire(context);
            if (route == null) {
                resumeStandby(pausedStandby, wasRecording);
                return null;
            }
            AudioRecord btRec = route.openRecord(sampleRate, bufferBytes(sampleRate, bufferChunks));
            if (btRec == null) {
                route.release();
                resumeStandby(pausedStandby, wasRecording);
                return null;
            }
            return new ManualSession(route, btRec, wasRecording ? pausedStandby : null);
        }

        private static void resumeStandby(AudioRecord standby, boolean resume) {
            if (!resume || standby == null) {
                return;
            }
            try {
                standby.startRecording();
            } catch (RuntimeException e) {
                Log.w(TAG, "reprise micro veille : " + e.getClass().getSimpleName());
            }
        }

        @Override
        public void close() {
            releaseRecord(record);
            route.release();
            resumeStandby(pausedStandby, pausedStandby != null);
        }
    }
}
