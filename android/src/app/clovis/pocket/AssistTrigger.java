package app.clovis.pocket;

import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Point d'entrée unique des déclenchements assistant (bouton power, casque Bluetooth VOICE_COMMAND / VOICE_ASSIST,
 * VoiceInteractionSession) : coupe la voix si le réglage le demande, ouvre l'écoute directe en mains libres si le
 * service est prêt, ou ouvre {@link MainActivity}.
 */
final class AssistTrigger {
    private static final String TAG = "ClovisWake";

    private AssistTrigger() {
    }

    static void handle(Context context, String action) {
        boolean enabled = AppSettings.assistStopsSpeech(context);
        boolean speaking = WakeBus.anyVoiceSpeaking();
        boolean silenceNow = SettingValues.assistSilences(enabled, speaking);
        boolean serviceReady = WakeBus.serviceRunning && WakeBus.modelsReady;
        KeyguardManager km = context.getSystemService(KeyguardManager.class);
        boolean locked = km != null && km.isKeyguardLocked();
        BluetoothAssistPlan.Mode mode = BluetoothAssistPlan.decide(action, silenceNow, serviceReady, locked);
        switch (mode) {
            case SILENCE:
                Log.i(TAG, "appui assistant : voix coupée, écoute non ouverte");
                WakeBus.silenceAllVoices();
                break;
            case DIRECT_LISTEN:
                Log.i(TAG, "appui assistant mains libres : écoute directe");
                WakeBus.requestManualListen(context, RequestTrace.Source.ASSISTANT);
                break;
            case OPEN_MAIN:
            default:
                Log.i(TAG, "appui long : ouverture de l'écoute ("
                        + (speaking ? "réglage coupé" : "rien ne parlait") + ")");
                openMain(context);
                break;
        }
    }

    private static void openMain(Context context) {
        Intent forward = new Intent(Intent.ACTION_ASSIST).setClass(context, MainActivity.class)
                .putExtra(Config.EXTRA_ASSIST_DECIDED, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(forward);
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "appui long : app non ouverte (" + e.getClass().getSimpleName() + ")");
        }
    }
}
