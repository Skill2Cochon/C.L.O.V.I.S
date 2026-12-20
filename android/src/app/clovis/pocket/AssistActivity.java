package app.clovis.pocket;

import android.app.Activity;
import android.os.Bundle;

/**
 * Reçoit l'appui long sur le bouton d'alimentation (ACTION_ASSIST) ou sur un casque Bluetooth (ACTION_VOICE_COMMAND /
 * ACTION_VOICE_ASSIST). Sans affichage (Theme.NoDisplay), dans sa propre tâche et autorisée sur l'écran verrouillé.
 * Délègue toute la décision à {@link AssistTrigger}. Journal sans contenu.
 */
public final class AssistActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AssistTrigger.handle(this, getIntent() == null ? null : getIntent().getAction());
        // Theme.NoDisplay : finish() obligatoire avant onResume.
        finish();
    }
}
