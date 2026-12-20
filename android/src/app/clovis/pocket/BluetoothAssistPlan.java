package app.clovis.pocket;

/**
 * Décisions pures pour le déclenchement assistant depuis un casque / écouteurs Bluetooth et le routage micro
 * SCO / BLE. Aucune dépendance Android : testable sur JVM.
 */
final class BluetoothAssistPlan {
    static final String ACTION_ASSIST = "android.intent.action.ASSIST";
    static final String ACTION_VOICE_COMMAND = "android.intent.action.VOICE_COMMAND";
    static final String ACTION_VOICE_ASSIST = "android.intent.action.VOICE_ASSIST";
    static final String ACTION_VOICE_INTERACTION = "app.clovis.pocket.VOICE_INTERACTION";

    static final int TYPE_BLUETOOTH_SCO = 7;
    static final int TYPE_BLE_HEADSET = 26;

    static final int MODE_NORMAL = 0;
    static final int MODE_RINGTONE = 1;
    static final int MODE_IN_CALL = 2;
    static final int MODE_IN_COMMUNICATION = 3;

    enum Mode { SILENCE, DIRECT_LISTEN, OPEN_MAIN }

    private BluetoothAssistPlan() {
    }

    static boolean isHeadsetAction(String action) {
        return ACTION_VOICE_COMMAND.equals(action)
                || ACTION_VOICE_ASSIST.equals(action)
                || ACTION_VOICE_INTERACTION.equals(action);
    }

    static boolean isAssistAction(String action) {
        return ACTION_ASSIST.equals(action) || isHeadsetAction(action);
    }

    static Mode decide(String action, boolean silenceNow, boolean serviceReady, boolean screenLocked) {
        if (silenceNow) {
            return Mode.SILENCE;
        }
        if (serviceReady && (isHeadsetAction(action) || screenLocked)) {
            return Mode.DIRECT_LISTEN;
        }
        return Mode.OPEN_MAIN;
    }

    static int pickBluetoothMicType(int[] availableTypes) {
        if (availableTypes == null) {
            return 0;
        }
        boolean hasSco = false;
        for (int type : availableTypes) {
            if (type == TYPE_BLE_HEADSET) {
                return TYPE_BLE_HEADSET;
            }
            if (type == TYPE_BLUETOOTH_SCO) {
                hasSco = true;
            }
        }
        return hasSco ? TYPE_BLUETOOTH_SCO : 0;
    }

    static boolean audioModeAllowsBluetoothCapture(int audioMode) {
        return audioMode != MODE_IN_CALL && audioMode != MODE_RINGTONE;
    }

    static boolean shouldUseBluetoothForStandby(boolean wakeWordActive, boolean hasBluetoothHeadset, int audioMode) {
        return !wakeWordActive && hasBluetoothHeadset && audioModeAllowsBluetoothCapture(audioMode);
    }
}
