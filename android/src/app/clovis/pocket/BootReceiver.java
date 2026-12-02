package app.clovis.pocket;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Au démarrage du téléphone, lance le pont local et demande à Termux de lancer le serveur. */
public final class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "ClovisBoot";

    @Override
    public void onReceive(Context context, Intent intent) {
        // 1.69 (C14) : une mise à jour de l'APK tue le serveur intégré ; MY_PACKAGE_REPLACED le relance (aucune permission).
        String action = intent == null ? null : intent.getAction();
        if (!ServerLauncherCore.bootActionApplies(action, ServerLauncher.mode(context))) {
            return;   // V2 : MY_PACKAGE_REPLACED sans effet en mode termux
        }
        try {
            BridgeService.start(context);
        } catch (RuntimeException e) {
            Log.w(TAG, "Pont non lancé au démarrage : " + e.getClass().getSimpleName());
        }
        try {
            String error = ServerLauncher.ensure(context);
            if (error != null) {
                Log.w(TAG, "Serveur non lancé au démarrage : " + error);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Échec au démarrage : " + e.getClass().getSimpleName());
        }
    }
}
