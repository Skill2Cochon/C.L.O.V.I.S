package app.jarvis.pocket;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import org.json.JSONObject;

/** Envoie au serveur les contenus partagés vers Jarvis (SEND / SEND_MULTIPLE). */
final class ShareUploader {
    private static final String MIME_TEXT = "text/plain";
    private static final String MIME_BINARY = "application/octet-stream";
    private static final String DEFAULT_NAME = "partage";

    private final Context context;
    private final PairingStore pairing;
    private final Consumer<JSONObject> onAttachment;
    private final Consumer<String> onError;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    ShareUploader(Context context, PairingStore pairing, Consumer<JSONObject> onAttachment,
                  Consumer<String> onError) {
        this.context = context;
        this.pairing = pairing;
        this.onAttachment = onAttachment;
        this.onError = onError;
    }

    /** À appeler sur le fil principal ; le travail se fait en arrière-plan. */
    void handle(Intent intent) {
        List<Uri> uris = collectUris(intent);
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        String intentMime = intent.getType();
        if (uris.isEmpty() && (text == null || text.isEmpty())) {
            onError.accept("Rien à envoyer à Jarvis dans ce partage.");
            return;
        }
        executor.execute(() -> {
            if (uris.isEmpty()) {
                sendPrepared(Config.SHARED_TEXT_NAME, MIME_TEXT, text.getBytes(StandardCharsets.UTF_8));
            }
            for (Uri uri : uris) {
                sendUri(uri, intentMime);
            }
        });
    }

    void shutdown() {
        executor.shutdownNow();
    }

    private List<Uri> collectUris(Intent intent) {
        List<Uri> all = new ArrayList<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> list = streamList(intent);
            if (list != null) {
                all.addAll(list);
            }
        } else {
            Uri single = streamSingle(intent);
            if (single != null) {
                all.add(single);
            }
        }
        if (all.size() > Config.MAX_SHARE_FILES) {
            onError.accept("Seuls les " + Config.MAX_SHARE_FILES + " premiers fichiers sont envoyés.");
            return new ArrayList<>(all.subList(0, Config.MAX_SHARE_FILES));
        }
        return all;
    }

    @SuppressWarnings("deprecation")
    private static Uri streamSingle(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        }
        return intent.getParcelableExtra(Intent.EXTRA_STREAM);
    }

    @SuppressWarnings("deprecation")
    private static ArrayList<Uri> streamList(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
        }
        return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
    }

    private void sendUri(Uri uri, String intentMime) {
        ContentResolver resolver = context.getContentResolver();
        String name = displayName(resolver, uri);
        String mime = resolver.getType(uri);
        if (mime == null) {
            mime = intentMime == null || intentMime.endsWith("/*") ? MIME_BINARY : intentMime;
        }
        boolean image = mime.startsWith("image/") && !mime.equals("image/gif");
        try {
            byte[] bytes = readLimited(resolver, uri, image ? Config.MAX_IMAGE_SOURCE_BYTES : Config.MAX_UPLOAD_BYTES);
            if (image) {
                ImageShrinker.Result shrunk = ImageShrinker.shrink(bytes, name);
                if (shrunk != null) {
                    sendPrepared(shrunk.name, shrunk.mime, shrunk.bytes);
                    return;
                }
            }
            sendPrepared(name, mime, bytes);
        } catch (TooLargeException e) {
            onError.accept("« " + name + " » est trop gros (12 Mo maximum).");
        } catch (IOException | SecurityException e) {
            onError.accept("Impossible de lire « " + name + " ».");
        }
    }

    private void sendPrepared(String name, String mime, byte[] bytes) {
        if (bytes.length == 0) {
            onError.accept("« " + name + " » est vide.");
            return;
        }
        if (bytes.length > Config.MAX_UPLOAD_BYTES) {
            onError.accept("« " + name + " » est trop gros (12 Mo maximum).");
            return;
        }
        String key = pairing.key();
        if (key.isEmpty()) {
            onError.accept("Jarvis n'est pas appairé : ouvre-le depuis Termux (python -m jarvis --open).");
            return;
        }
        try {
            onAttachment.accept(JarvisHttp.upload(key, name, mime, bytes));
        } catch (JarvisHttp.UploadException e) {
            if (e.unauthorized) {
                pairing.markRejected();
            }
            onError.accept(e.getMessage());
        }
    }

    private static final class TooLargeException extends IOException {
        TooLargeException() {
            super("trop gros");
        }
    }

    private static byte[] readLimited(ContentResolver resolver, Uri uri, int limit) throws IOException {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) {
                throw new IOException("flux indisponible");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                if (out.size() + read > limit) {
                    throw new TooLargeException();
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static String displayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) {
                    return name;
                }
            }
        } catch (RuntimeException e) {
            // repli sur le dernier segment de l'URI
        }
        String last = uri.getLastPathSegment();
        return last == null || last.isEmpty() ? DEFAULT_NAME : last;
    }
}
