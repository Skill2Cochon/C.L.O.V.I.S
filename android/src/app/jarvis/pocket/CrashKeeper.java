package app.jarvis.pocket;

import android.app.ActivityManager;
import android.app.Application;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Garde, dans les fichiers privés de l'application, la pile du dernier plantage (sans message, voir {@link CrashText}), et lit
 * les arrêts récents connus d'Android. Aucun réseau ici : le rapport ne sort que par {@link BugReportDialog}.
 */
final class CrashKeeper {
    private static final String TAG = "JarvisPlantage";
    /** Un fichier par processus : le serveur et l'application ne s'écrasent jamais. */
    private static final String FILE_MAIN = "last-crash-app.txt";
    private static final String FILE_OTHER = "last-crash-serveur.txt";
    private static final String PREFS = "jarvis_crash";
    private static final String KEY_SEEN = "seen_exit_ms";
    private static final int MAX_EXITS = 8;

    private CrashKeeper() {
    }

    /** Pose le gardien puis laisse Android traiter le plantage comme d'habitude. */
    static void install(Context context) {
        File target = new File(context.getFilesDir(), Application.getProcessName().indexOf(':') < 0 ? FILE_MAIN : FILE_OTHER);
        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                write(target, stamp(System.currentTimeMillis()) + "\n" + CrashText.of(error));
            } catch (Throwable ignored) {
                // Jamais de second plantage par-dessus le premier : la pile n'est pas gardée, Android traite la suite.
                Log.w(TAG, "pile non gardée (" + ignored.getClass().getSimpleName() + ")");
            }
            if (before != null) {
                before.uncaughtException(thread, error);
            }
        });
    }

    private static void write(File target, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(target, false)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }

    /** Dernière pile de chaque processus, l'application d'abord. Lecture disque : hors du fil principal. */
    static String lastCrash(Context context) {
        String app = read(context, FILE_MAIN);
        String server = read(context, FILE_OTHER);
        return (app.isEmpty() ? "" : "application\n" + app) + (server.isEmpty() ? "" : "serveur\n" + server);
    }

    private static String read(Context context, String name) {
        File file = new File(context.getFilesDir(), name);
        try {
            return file.isFile() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "pile illisible (" + e.getClass().getSimpleName() + ")";
        }
    }

    /** Une ligne par arrêt : date, processus, raison. La description d'Android n'est jamais lue (elle peut citer un message). */
    static String exits(Context context) {
        StringBuilder out = new StringBuilder();
        for (ApplicationExitInfo info : history(context)) {
            String name = info.getProcessName() == null ? "" : info.getProcessName();
            int colon = name.indexOf(':');
            out.append(stamp(info.getTimestamp())).append(" · ").append(colon < 0 ? AppLocale.t(R.string.crash_main_process) : name.substring(colon + 1))
                    .append(" · ").append(reason(info.getReason())).append(" (").append(info.getStatus()).append(")\n");
        }
        return out.toString();
    }

    /** Vrai une seule fois par plantage nouveau. Le premier appel d'une installation neuve ne signale rien. */
    static boolean takeNewCrash(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long seen = prefs.getLong(KEY_SEEN, -1L);
        long newest = 0L;
        for (ApplicationExitInfo info : history(context)) {
            if (isCrash(info.getReason())) {
                newest = Math.max(newest, info.getTimestamp());
            }
        }
        if (seen >= 0 && newest <= seen) {
            return false;
        }
        boolean kept = prefs.edit().putLong(KEY_SEEN, newest).commit();
        return kept && newest > 0 && seen >= 0;
    }

    private static List<ApplicationExitInfo> history(Context context) {
        try {
            ActivityManager manager = context.getSystemService(ActivityManager.class);
            return manager.getHistoricalProcessExitReasons(null, 0, MAX_EXITS);
        } catch (RuntimeException e) {
            Log.w(TAG, "arrêts illisibles (" + e.getClass().getSimpleName() + ")");
            return java.util.Collections.emptyList();
        }
    }

    private static boolean isCrash(int reason) {
        return reason == ApplicationExitInfo.REASON_CRASH || reason == ApplicationExitInfo.REASON_CRASH_NATIVE
                || reason == ApplicationExitInfo.REASON_ANR || reason == ApplicationExitInfo.REASON_INITIALIZATION_FAILURE;
    }

    private static String reason(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_CRASH: return AppLocale.t(R.string.exit_crash);
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return AppLocale.t(R.string.exit_crash_native);
            case ApplicationExitInfo.REASON_ANR: return AppLocale.t(R.string.exit_anr);
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return AppLocale.t(R.string.exit_init_failure);
            case ApplicationExitInfo.REASON_LOW_MEMORY: return AppLocale.t(R.string.exit_low_memory);
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return AppLocale.t(R.string.exit_excessive_resources);
            case ApplicationExitInfo.REASON_SIGNALED: return AppLocale.t(R.string.exit_signaled);
            case ApplicationExitInfo.REASON_USER_REQUESTED: return AppLocale.t(R.string.exit_user_requested);
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE: return AppLocale.t(R.string.exit_permission_change);
            case ApplicationExitInfo.REASON_EXIT_SELF: return AppLocale.t(R.string.exit_self);
            default: return "raison " + reason;
        }
    }

    private static String stamp(long when) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date(when));
    }
}
