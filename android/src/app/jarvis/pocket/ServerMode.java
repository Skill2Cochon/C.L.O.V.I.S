package app.jarvis.pocket;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Mode du serveur lu dans les préférences ({@code jarvis_server}, clé {@code host}), sans rien d'autre : {@link PairingStore} le
 * lit sans tirer {@link ServerLauncher} ni l'écran. Processus principal seulement ; seul {@link ServerLauncher} l'écrit.
 */
final class ServerMode {
    static final String PREFS = "jarvis_server";
    static final String KEY_HOST = "host";
    /** Jour J de la dernière passation réussie, en millisecondes ; absent = aucune passation (cahier passation § 5.5). */
    static final String KEY_HANDOFF_DAY = "handoff_day";

    /** Copie en cours (durable, commit AVANT l'open, effacée à la fin de la surveillance ou de la réussite) : survit à la mort de l'app. */
    static final String KEY_COPY_RUNNING = "handoff_running";
    /** Reprise interdite (copie complète impossible à mettre de côté après un échec de mise en place) : posée par le flux. */
    static final String KEY_NO_RESUME = "handoff_noresume";
    /** Phrase datée du retour FORCÉ, pour la notification du pont ; effacée au prochain changement de mode. */
    static final String KEY_FORCED_NOTICE = "forced_notice";

    private ServerMode() {
    }

    static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String read(Context context) {
        String stored = prefs(context).getString(KEY_HOST, null);
        return stored == null ? ServerLauncherCore.defaultMode(PairingStore.hasTermuxKey(context)) : ServerLauncherCore.parseMode(stored);
    }

    /** Jour J (ms) de la passation réussie, 0 si aucune. */
    static long handoffDay(Context context) {
        return prefs(context).getLong(KEY_HANDOFF_DAY, 0L);
    }

    static boolean copyRunning(Context context) {
        return prefs(context).getBoolean(KEY_COPY_RUNNING, false);
    }

    static boolean resumeBanned(Context context) {
        return prefs(context).getBoolean(KEY_NO_RESUME, false);
    }

    /** Écriture durable par commit ; faux si le système l'a refusée. */
    static boolean putFlag(Context context, String key, boolean on) {
        SharedPreferences.Editor editor = prefs(context).edit();
        return (on ? editor.putBoolean(key, true) : editor.remove(key)).commit();
    }

    static String forcedNotice(Context context) {
        return prefs(context).getString(KEY_FORCED_NOTICE, null);
    }
}
