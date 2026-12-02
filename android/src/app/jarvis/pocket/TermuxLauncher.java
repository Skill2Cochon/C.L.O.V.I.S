package app.jarvis.pocket;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Demande à Termux de lancer le serveur Jarvis (intent RUN_COMMAND). */
final class TermuxLauncher {
    private static final String TAG = "JarvisTermux";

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
                return fail("Termux est introuvable. Est-il installé ?", "service absent");
            }
            return null;
        } catch (SecurityException e) {
            return fail("Autorisation Termux refusée : accorde « Exécuter des commandes » à Jarvis "
                    + "et active allow-external-apps dans Termux.", e.getClass().getSimpleName());
        } catch (IllegalStateException e) {
            return fail("Android a bloqué le démarrage de Termux depuis l'arrière-plan.",
                    e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            return fail("Impossible de contacter Termux.", e.getClass().getSimpleName());
        }
    }

    private static String fail(String message, String reason) {
        Log.w(TAG, "Lancement de Termux impossible : " + reason);
        return message;
    }
}
