package app.clovis.pocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.AssetManager;
import android.graphics.Typeface;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Écran natif « Licences » : liste et affiche en lecture seule les textes embarqués dans `assets/licences/`.
 * Toutes les lectures disque passent hors fil principal. Aucun réseau.
 */
final class LicensesDialog {
    private static final String TAG = "ClovisLicences";
    private static final String DIR = "licences";
    private static final int READ_CAP_BYTES = 256 * 1024;

    private LicensesDialog() {
    }

    static void show(Activity activity) {
        String noticesTitle = AppLocale.t(R.string.licenses_notices);
        background(() -> {
            List<LicenseCatalog.Entry> entries = loadList(activity.getAssets(), noticesTitle);
            activity.runOnUiThread(() -> showList(activity, entries));
        });
    }

    private static void background(Runnable task) {
        Thread thread = new Thread(task, "clovis-licences");
        thread.setDaemon(true);
        thread.start();
    }

    private static List<LicenseCatalog.Entry> loadList(AssetManager assets, String noticesTitle) {
        try {
            String[] names = assets.list(DIR);
            if (names == null || names.length == 0) {
                return Collections.emptyList();
            }
            return LicenseCatalog.order(Arrays.asList(names), noticesTitle);
        } catch (IOException e) {
            Log.w(TAG, "liste des licences illisible (" + e.getClass().getSimpleName() + ")");
            return Collections.emptyList();
        }
    }

    private static void showList(Activity activity, List<LicenseCatalog.Entry> entries) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        if (entries.isEmpty()) {
            new AlertDialog.Builder(activity)
                    .setTitle(AppLocale.t(R.string.licenses_title))
                    .setMessage(AppLocale.t(R.string.licenses_empty))
                    .setPositiveButton(AppLocale.t(R.string.licenses_close), null)
                    .show();
            return;
        }
        CharSequence[] titles = new CharSequence[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            titles[i] = entries.get(i).title;
        }
        new AlertDialog.Builder(activity)
                .setTitle(AppLocale.t(R.string.licenses_title))
                .setItems(titles, (d, which) -> openEntry(activity, entries, entries.get(which)))
                .setNegativeButton(AppLocale.t(R.string.licenses_close), null)
                .show();
    }

    private static void openEntry(Activity activity, List<LicenseCatalog.Entry> entries, LicenseCatalog.Entry entry) {
        String truncatedNote = AppLocale.t(R.string.licenses_truncated);
        String readError = AppLocale.t(R.string.licenses_read_error);
        background(() -> {
            String content = readAsset(activity.getAssets(), entry.file, truncatedNote, readError);
            activity.runOnUiThread(() -> showEntry(activity, entries, entry.title, content));
        });
    }

    private static String readAsset(AssetManager assets, String file, String truncatedNote, String readError) {
        if (!LicenseCatalog.isReadableFile(file)) {
            return readError;
        }
        try (InputStream in = assets.open(DIR + "/" + file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            boolean cut = false;
            int n;
            while ((n = in.read(buf)) > 0) {
                int take = Math.min(n, READ_CAP_BYTES - total);
                if (take > 0) {
                    out.write(buf, 0, take);
                    total += take;
                }
                if (total >= READ_CAP_BYTES) {
                    cut = true;
                    break;
                }
            }
            String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            if (cut && text.length() <= LicenseCatalog.MAX_DISPLAY_CHARS) {
                return text.trim() + "\n\n" + truncatedNote;
            }
            return LicenseCatalog.clip(text, LicenseCatalog.MAX_DISPLAY_CHARS, truncatedNote);
        } catch (IOException e) {
            Log.w(TAG, "lecture licence impossible (" + e.getClass().getSimpleName() + ")");
            return readError;
        }
    }

    private static void showEntry(Activity activity, List<LicenseCatalog.Entry> entries, String title, String content) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        float density = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(16 * density);
        TextView view = new TextView(activity);
        view.setText(content);
        view.setTextSize(12);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextIsSelectable(true);
        view.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(view);
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(scroll)
                .setPositiveButton(AppLocale.t(R.string.licenses_close), null)
                .setNeutralButton(AppLocale.t(R.string.licenses_title), (d, which) -> showList(activity, entries))
                .show();
    }
}
