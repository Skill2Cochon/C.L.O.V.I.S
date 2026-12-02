package app.jarvis.pocket;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Captures d'écran rangées dans {@code Pictures/Jarvis/} par MediaStore (spec 1.17 §3) : l'app n'y voit et n'y efface que
 * SES fichiers (aucune permission de stockage demandée). Seuls les noms admis par {@link CaptureName} sont touchés.
 * Journal : statut et nombre ; jamais le contenu.
 */
final class CaptureStore {
    private static final String TAG = "JarvisWake";
    private static final String MIME = "image/png";

    private CaptureStore() {
    }

    private static Uri collection() {
        return MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }

    /** Écrit l'image ; une ancienne capture de même nom est effacée d'abord. Vrai si l'image est publiée. */
    static boolean save(Context context, String name, byte[] png) {
        if (!CaptureName.valid(name) || !CaptureName.isPng(png) || png.length > CaptureName.MAX_BYTES) {
            return false;
        }
        ContentResolver resolver = context.getContentResolver();
        delete(context, name);
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, MIME);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, CaptureName.RELATIVE_DIR);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = null;
        try {
            uri = resolver.insert(collection(), values);
            if (uri == null) {
                return false;
            }
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) {
                    throw new IOException("flux nul");
                }
                out.write(png);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            return true;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "capture : écriture en échec (" + e.getClass().getSimpleName() + ")");
            if (uri != null) {
                try {
                    resolver.delete(uri, null, null);
                } catch (RuntimeException ignored) {
                    Log.w(TAG, "capture : nettoyage en échec");
                }
            }
            return false;
        }
    }

    /** Efface la capture de ce nom ; nombre de fichiers effacés (0 si absente), -1 si erreur ou nom refusé. */
    static int delete(Context context, String name) {
        if (!CaptureName.valid(name)) {
            return -1;
        }
        int count = 0;
        try {
            for (Row row : ownRows(context)) {
                if (row.name.equals(name)) {
                    count += context.getContentResolver().delete(row.uri, null, null);
                }
            }
            return count;
        } catch (RuntimeException e) {
            Log.w(TAG, "capture : effacement en échec (" + e.getClass().getSimpleName() + ")");
            return -1;
        }
    }

    /** Au démarrage du service : efface les captures Jarvis de plus de 30 min. */
    static void purgeOld(Context context) {
        long nowS = System.currentTimeMillis() / 1000;
        int count = 0;
        try {
            for (Row row : ownRows(context)) {
                if (CaptureName.shouldPurge(row.name, row.addedS, nowS)) {
                    count += context.getContentResolver().delete(row.uri, null, null);
                }
            }
            if (count > 0) {
                Log.i(TAG, "capture : " + count + " ancienne(s) capture(s) effacée(s)");
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "capture : purge en échec (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static final class Row {
        final Uri uri;
        final String name;
        final long addedS;

        Row(Uri uri, String name, long addedS) {
            this.uri = uri;
            this.name = name;
            this.addedS = addedS;
        }
    }

    /** Fichiers de {@code Pictures/Jarvis/} visibles par l'app (sans permission de lecture : les siens seulement). */
    private static List<Row> ownRows(Context context) {
        List<Row> rows = new ArrayList<>();
        String[] projection = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATE_ADDED};
        try (Cursor c = context.getContentResolver().query(collection(), projection,
                MediaStore.MediaColumns.RELATIVE_PATH + "=?", new String[]{CaptureName.RELATIVE_DIR}, null)) {
            while (c != null && c.moveToNext()) {
                String name = c.getString(1);
                if (CaptureName.valid(name)) {
                    rows.add(new Row(ContentUris.withAppendedId(collection(), c.getLong(0)), name, c.getLong(2)));
                }
            }
        }
        return rows;
    }
}
