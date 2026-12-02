package app.clovis.pocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * « Signaler un problème » : le texte ENTIER est montré et modifiable, puis l'utilisateur ouvre GitHub (ticket prérempli) ou
 * copie. L'application n'envoie jamais rien elle-même. Fil principal.
 */
final class BugReportDialog {
    private static final String TAG = "ClovisRapport";
    private static final int TAIL_BYTES = 64 * 1024;
    private static final int LINES = 12;
    /** Une seule vérification par vie du processus principal. */
    private static final AtomicBoolean CHECKED = new AtomicBoolean();

    private BugReportDialog() {
    }

    /** Après un plantage : proposé une fois, jamais imposé. */
    static void offerAfterCrash(Activity activity) {
        if (!CHECKED.compareAndSet(false, true)) {
            return;
        }
        background(() -> {
            if (CrashKeeper.takeNewCrash(activity)) {
                activity.runOnUiThread(() -> askAfterCrash(activity));
            }
        });
    }

    private static void background(Runnable task) {
        Thread thread = new Thread(task, "clovis-rapport");
        thread.setDaemon(true);
        thread.start();
    }

    private static void askAfterCrash(Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle(AppLocale.t(R.string.bug_dialog_crash_title))
                .setMessage(AppLocale.t(R.string.bug_dialog_crash_message))
                .setPositiveButton(AppLocale.t(R.string.bug_view_report), (d, which) -> show(activity))
                .setNegativeButton("Non", null)
                .show();
    }

    static void show(Activity activity) {
        background(() -> {
            String report = BugReport.text(facts(activity));
            activity.runOnUiThread(() -> showText(activity, report));
        });
    }

    private static void showText(Activity activity, String report) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        EditText field = new EditText(activity);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setGravity(Gravity.TOP | Gravity.START);
        field.setMinLines(LINES);
        field.setTextSize(13);
        field.setText(report);
        new AlertDialog.Builder(activity)
                .setTitle(AppLocale.t(R.string.bug_dialog_title))
                .setMessage(AppLocale.t(R.string.bug_review_message))
                .setView(field)
                .setPositiveButton(AppLocale.t(R.string.bug_open_github), (d, which) -> openIssue(activity, field.getText().toString()))
                .setNeutralButton(AppLocale.t(R.string.copy), (d, which) -> {
                    copy(activity, field.getText().toString());
                    Toast.makeText(activity, AppLocale.t(R.string.bug_copied), Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(AppLocale.t(R.string.cancel), null)
                .show();
    }

    private static BugReport.Facts facts(Activity activity) {
        BugReport.Facts facts = new BugReport.Facts();
        facts.app = version(activity);
        facts.android = Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")";
        facts.brand = Build.MANUFACTURER;
        facts.model = Build.MODEL;
        facts.abi = Build.SUPPORTED_ABIS.length == 0 ? "" : Build.SUPPORTED_ABIS[0];
        facts.server = ServerLauncherCore.label(ServerLauncher.mode(activity));
        facts.exits = CrashKeeper.exits(activity);
        facts.crash = CrashKeeper.lastCrash(activity);
        facts.serverErrors = CrashText.server(tail(new File(activity.getFilesDir(), "home/.clovis/server.log")));
        return facts;
    }

    private static String version(Activity activity) {
        try {
            android.content.pm.PackageInfo info = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            return info.versionName + " (" + info.getLongVersionCode() + ")";
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    private static List<String> tail(File log) {
        if (!log.isFile()) {
            return Collections.emptyList();
        }
        try (RandomAccessFile file = new RandomAccessFile(log, "r")) {
            long start = Math.max(0, file.length() - TAIL_BYTES);
            file.seek(start);
            byte[] bytes = new byte[(int) (file.length() - start)];
            file.readFully(bytes);
            return Arrays.asList(new String(bytes, StandardCharsets.UTF_8).split("\n"));
        } catch (IOException e) {
            Log.w(TAG, "journal du serveur illisible (" + e.getClass().getSimpleName() + ")");
            return Collections.emptyList();
        }
    }

    private static void openIssue(Activity activity, String body) {
        if (BugReport.isCut(Config.ISSUES_URL, body)) {
            copy(activity, body);
            Toast.makeText(activity, AppLocale.t(R.string.bug_copied_long), Toast.LENGTH_LONG).show();
        }
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(BugReport.issueUrl(Config.ISSUES_URL, body))));
        } catch (ActivityNotFoundException e) {
            copy(activity, body);
            Toast.makeText(activity, AppLocale.t(R.string.bug_no_browser), Toast.LENGTH_LONG).show();
        }
    }

    private static void copy(Activity activity, String text) {
        ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("Rapport Clovis", text));
        }
    }
}
