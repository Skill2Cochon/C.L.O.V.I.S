package app.clovis.pocket;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.util.Log;

import java.util.Collections;

/**
 * Retour à Termux sans notification enfouie (cahier termux2 § D7, R14) : Termux est-il installé, et raccourci dynamique de
 * l'icône (appui long) vers {@link ServerHostActivity}, non exportée. Posé en mode intégré avec Termux installé, retiré sinon.
 * Toute exception (ShortcutManager limité, launcher absent) = une ligne de journal, jamais d'échec visible.
 */
final class TermuxReturn {
    static final String SHORTCUT_ID = "termux_return";
    private static final String TAG = "ClovisRetourTermux";

    private TermuxReturn() {
    }

    /** Vrai si le paquet Termux est installé (déclaré dans {@code <queries>} du manifeste : visible sans permission). */
    static boolean installed(Context context) {
        try {
            context.getPackageManager().getPackageInfo(Config.TERMUX_PACKAGE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (RuntimeException e) {
            Log.w(TAG, "Termux : présence illisible (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    /** Pose le raccourci en mode intégré avec Termux installé, le retire sinon. Fil quelconque. */
    static void sync(Context context, boolean appMode) {
        try {
            Context app = context.getApplicationContext();
            ShortcutManager manager = app.getSystemService(ShortcutManager.class);
            if (manager == null) {
                Log.w(TAG, "raccourci : gestionnaire absent");
                return;
            }
            if (appMode && installed(app)) {
                Intent intent = new Intent(Intent.ACTION_VIEW).setClass(app, ServerHostActivity.class);
                ShortcutInfo info = new ShortcutInfo.Builder(app, SHORTCUT_ID)
                        .setShortLabel(AppLocale.t(R.string.back_to_termux))
                        .setLongLabel(AppLocale.t(R.string.termux_return_long_label))
                        .setIntent(intent)
                        .build();
                manager.enableShortcuts(Collections.singletonList(SHORTCUT_ID));   // un raccourci épinglé désactivé revit
                boolean posted = manager.setDynamicShortcuts(Collections.singletonList(info));
                Log.i(TAG, posted ? "raccourci : posé" : "raccourci : non posé (débit limité)");
            } else {
                manager.removeDynamicShortcuts(Collections.singletonList(SHORTCUT_ID));
                // Un raccourci épinglé par l'utilisateur survit au retrait : il est désactivé (message), jamais un geste sous une étiquette fausse.
                manager.disableShortcuts(Collections.singletonList(SHORTCUT_ID), AppLocale.t(R.string.already_termux));
                Log.i(TAG, "raccourci : retiré");
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "raccourci : impossible (" + e.getClass().getSimpleName() + ")");
        }
    }
}
