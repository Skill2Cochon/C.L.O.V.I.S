package app.clovis.pocket;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * Reçoit l'appui long sur le bouton d'alimentation (rôle d'assistant, ACTION_ASSIST). Sans affichage (Theme.NoDisplay),
 * dans sa propre tâche et autorisée sur l'écran verrouillé : si une voix de Clovis parle et que le réglage
 * {@code assist_stops_speech} est actif, elle coupe toutes les voix et se ferme sans ouvrir l'app ni l'écoute ; sinon
 * elle transmet l'appui à {@link MainActivity} (comportement d'avant : app ouverte, écoute). Journal sans contenu.
 */
public final class AssistActivity extends Activity {
    private static final String TAG = "ClovisWake";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean enabled = AppSettings.assistStopsSpeech(this);
        boolean speaking = WakeBus.anyVoiceSpeaking();
        if (SettingValues.assistSilences(enabled, speaking)) {
            Log.i(TAG, "appui long : voix coupée, écoute non ouverte");
            WakeBus.silenceAllVoices();
        } else {
            Log.i(TAG, "appui long : ouverture de l'écoute (" + (speaking ? "réglage coupé" : "rien ne parlait") + ")");
            openMain();
        }
        // Theme.NoDisplay : finish() obligatoire avant onResume.
        finish();
    }

    private void openMain() {
        Intent forward = new Intent(Intent.ACTION_ASSIST).setClass(this, MainActivity.class)
                .putExtra(Config.EXTRA_ASSIST_DECIDED, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(forward);
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "appui long : app non ouverte (" + e.getClass().getSimpleName() + ")");
        }
    }
}
