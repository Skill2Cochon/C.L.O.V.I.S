package app.clovis.pocket;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Demande à Termux de lancer le serveur Clovis (intent RUN_COMMAND). */
final class TermuxLauncher {
    private static final String TAG = "ClovisTermux";

    private TermuxLauncher() {
    }

    /** Renvoie null si la demande est partie, sinon un message d'erreur français. */
    static String start(Context context) {
        Intent intent = new Intent(Config.TERMUX_ACTION_RUN);
        intent.setClassName(Config.TERMUX_PACKAGE, Config.TERMUX_SERVICE);
        intent.putExtra(Config.TERMUX_EXTRA_PATH, Config.TERMUX_SERVER_PATH);
        intent.putExtra(Config.TERMUX_EXTRA_BACKGROUND, true);
        try {
            if (context.startForegroundService(intent) == null) {
                return fail(AppLocale.t(R.string.termux_not_found), "service absent");
            }
            return null;
        } catch (SecurityException e) {
            return fail(AppLocale.t(R.string.termux_permission_denied_full), e.getClass().getSimpleName());
        } catch (IllegalStateException e) {
            return fail(AppLocale.t(R.string.termux_background_blocked),
                    e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            return fail(AppLocale.t(R.string.handoff_termux_silent), e.getClass().getSimpleName());
        }
    }

    private static String fail(String message, String reason) {
        Log.w(TAG, "Lancement de Termux impossible : " + reason);
        return message;
    }
}
