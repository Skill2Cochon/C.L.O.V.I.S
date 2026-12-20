package app.clovis.pocket;

/**
 * Banc pur JVM pour {@link BluetoothAssistPlan}.
 */
public final class BluetoothAssistPlanCheck {
    private static int count;

    public static void main(String[] args) {
        // isHeadsetAction / isAssistAction
        check(BluetoothAssistPlan.isHeadsetAction(BluetoothAssistPlan.ACTION_VOICE_COMMAND), "VOICE_COMMAND headset");
        check(BluetoothAssistPlan.isHeadsetAction(BluetoothAssistPlan.ACTION_VOICE_ASSIST), "VOICE_ASSIST headset");
        check(BluetoothAssistPlan.isHeadsetAction(BluetoothAssistPlan.ACTION_VOICE_INTERACTION), "VOICE_INTERACTION headset");
        check(!BluetoothAssistPlan.isHeadsetAction(BluetoothAssistPlan.ACTION_ASSIST), "ACTION_ASSIST not headset");
        check(!BluetoothAssistPlan.isHeadsetAction(null), "null not headset");
        check(!BluetoothAssistPlan.isHeadsetAction("android.intent.action.MAIN"), "MAIN not headset");

        check(BluetoothAssistPlan.isAssistAction(BluetoothAssistPlan.ACTION_ASSIST), "ASSIST is assist");
        check(BluetoothAssistPlan.isAssistAction(BluetoothAssistPlan.ACTION_VOICE_COMMAND), "VOICE_COMMAND is assist");
        check(BluetoothAssistPlan.isAssistAction(BluetoothAssistPlan.ACTION_VOICE_ASSIST), "VOICE_ASSIST is assist");
        check(BluetoothAssistPlan.isAssistAction(BluetoothAssistPlan.ACTION_VOICE_INTERACTION), "VOICE_INTERACTION is assist");
        check(!BluetoothAssistPlan.isAssistAction(null), "null not assist");
        check(!BluetoothAssistPlan.isAssistAction("other"), "other not assist");

        // decide
        check(BluetoothAssistPlan.decide(BluetoothAssistPlan.ACTION_VOICE_COMMAND, true, true, true)
                == BluetoothAssistPlan.Mode.SILENCE, "silence wins on headset");
        check(BluetoothAssistPlan.decide(BluetoothAssistPlan.ACTION_ASSIST, true, false, false)
                == BluetoothAssistPlan.Mode.SILENCE, "silence wins on assist");
        check(BluetoothAssistPlan.decide(BluetoothAssistPlan.ACTION_VOICE_COMMAND, false, true, false)
                == BluetoothAssistPlan.Mode.DIRECT_LISTEN, "headset unlocked ready -> direct");
        check(BluetoothAssistPlan.decide(BluetoothAssistPlan.ACTION_VOICE_ASSIST, false, true, false)
                == BluetoothAssistPlan.Mode.DIRECT_LISTEN, "voice assist unlocked ready -> direct");
        check(BluetoothAssistPlan.decide(BluetoothAssistPlan.ACTION_VOICE_INTERACTION, false, true, false)
                == BluetoothAssistPlan.Mode.DIRECT_LISTEN, "voice interaction unlocked ready -> direct");
        check(BluetoothAssistPlan.decide(BluetoothAssistPlan.ACTION_ASSIST, false, true, true)
                == BluetoothAssistPlan.Mode.DIRECT_LISTEN, "assist locked ready -> direct");
        check(BluetoothAssistPlan.decide(BluetoothAssistPlan.ACTION_ASSIST, false, true, false)
                == BluetoothAssistPlan.Mode.OPEN_MAIN, "assist unlocked ready -> open main");
        check(BluetoothAssistPlan.decide(BluetoothAssistPlan.ACTION_VOICE_COMMAND, false, false, true)
                == BluetoothAssistPlan.Mode.OPEN_MAIN, "headset not ready -> open main");
        check(BluetoothAssistPlan.decide(BluetoothAssistPlan.ACTION_ASSIST, false, false, true)
                == BluetoothAssistPlan.Mode.OPEN_MAIN, "assist not ready -> open main");

        // pickBluetoothMicType
        check(BluetoothAssistPlan.pickBluetoothMicType(null) == 0, "null -> 0");
        check(BluetoothAssistPlan.pickBluetoothMicType(new int[0]) == 0, "empty -> 0");
        check(BluetoothAssistPlan.pickBluetoothMicType(new int[]{1, 2, 3, 4}) == 0, "no bt -> 0");
        check(BluetoothAssistPlan.pickBluetoothMicType(new int[]{2, 7, 1}) == 7, "sco -> 7");
        check(BluetoothAssistPlan.pickBluetoothMicType(new int[]{7, 26}) == 26, "ble preferred over sco");
        check(BluetoothAssistPlan.pickBluetoothMicType(new int[]{26}) == 26, "ble only -> 26");

        // audioModeAllowsBluetoothCapture
        check(BluetoothAssistPlan.audioModeAllowsBluetoothCapture(BluetoothAssistPlan.MODE_NORMAL), "normal ok");
        check(BluetoothAssistPlan.audioModeAllowsBluetoothCapture(BluetoothAssistPlan.MODE_IN_COMMUNICATION), "comm ok");
        check(!BluetoothAssistPlan.audioModeAllowsBluetoothCapture(BluetoothAssistPlan.MODE_IN_CALL), "in call blocked");
        check(!BluetoothAssistPlan.audioModeAllowsBluetoothCapture(BluetoothAssistPlan.MODE_RINGTONE), "ringtone blocked");

        // shouldUseBluetoothForStandby
        check(BluetoothAssistPlan.shouldUseBluetoothForStandby(false, true, BluetoothAssistPlan.MODE_NORMAL), "on_demand bt normal");
        check(!BluetoothAssistPlan.shouldUseBluetoothForStandby(true, true, BluetoothAssistPlan.MODE_NORMAL), "continuous preserves A2DP");
        check(!BluetoothAssistPlan.shouldUseBluetoothForStandby(false, false, BluetoothAssistPlan.MODE_NORMAL), "no headset");
        check(!BluetoothAssistPlan.shouldUseBluetoothForStandby(false, true, BluetoothAssistPlan.MODE_IN_CALL), "in call blocks bt standby");
        check(!BluetoothAssistPlan.shouldUseBluetoothForStandby(false, true, BluetoothAssistPlan.MODE_RINGTONE), "ringtone blocks bt standby");

        System.out.println("BluetoothAssistPlanCheck OK (" + count + " cas)");
    }

    private static void check(boolean ok, String label) {
        if (!ok) {
            throw new AssertionError("Echec : " + label);
        }
        count++;
    }
}
