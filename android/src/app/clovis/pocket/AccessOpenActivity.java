package app.clovis.pocket;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * Ouverture de la page d'un accès (lot 4, A1 ; notes internes §2.2). Activité transparente, NON
 * exportée (manifeste) : seuls le service d'accessibilité de Clovis et la notification « Ouvrir la page » (PendingIntent
 * immuable et explicite) la lancent ; aucune autre app ne peut faire surgir une demande. Elle n'est pas affichée sur
 * l'écran de verrouillage : Android demande d'abord le déverrouillage (le verrou n'est jamais contourné).
 * Elle appelle {@link PhoneAccess#perform} au premier plan, comme MainActivity, puis se ferme. L'utilisateur accorde
 * lui-même ; rien n'est coché ici. Journal : id d'accès seulement.
 */
public final class AccessOpenActivity extends Activity {
    private static final String TAG = "ClovisBridge";
    private static final String EXTRA_ID = "app.clovis.pocket.access.ID";
    private static final String EXTRA_TOKEN = "app.clovis.pocket.access.TOKEN";

    private boolean waitingForAnswer;

    /** Intention explicite vers cette activité (jamais d'action publique). */
    static Intent intent(Context context, String id, long token) {
        return new Intent(context, AccessOpenActivity.class)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_TOKEN, token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        String id = intent == null ? null : intent.getStringExtra(EXTRA_ID);
        long token = intent == null ? 0L : intent.getLongExtra(EXTRA_TOKEN, 0L);
        AndroidAccessActions.started(token);
        if (savedInstanceState != null || !PhoneAccessState.known(id)) {
            finish();
            return;
        }
        AndroidAccessActions.cancelNotification(this, id);
        ScreenRules.PROCESS_WINDOW.opened();
        PhoneAccessState.Action done = PhoneAccess.perform(this, id, true);
        Log.i(TAG, "accès : ouverture de " + id + " -> " + (done == null ? "rien" : done));
        waitingForAnswer = done == PhoneAccessState.Action.ASK
                || done == PhoneAccessState.Action.OPEN_ACCESSIBILITY_SETTINGS;
        if (!waitingForAnswer) {
            finish();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AccessReporter.changed(this);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == PhoneAccess.REQUEST_CODE) {
            AccessReporter.changed(this);
            finish();
        }
    }
}
