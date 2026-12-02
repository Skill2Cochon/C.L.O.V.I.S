package app.jarvis.pocket;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Reçoit les signaux de Claude (1.34) : {@code WORK_START} et {@code WORK_END}. Exporté, mais protégé dans le manifeste
 * par {@code android:permission="android.permission.DUMP"} : seuls le shell ADB et le système la détiennent. Ne lit
 * AUCUN extra de l'intention : aucun texte venu de l'extérieur n'est affiché.
 */
public final class WorkSignalReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (WorkDecision.ACTION_START.equals(action) || WorkDecision.ACTION_END.equals(action)) {
            WorkNotifier.handle(context.getApplicationContext(), action);
        }
    }
}
