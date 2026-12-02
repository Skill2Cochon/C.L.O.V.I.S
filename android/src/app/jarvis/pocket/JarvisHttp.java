package app.jarvis.pocket;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import org.json.JSONException;
import org.json.JSONObject;

/** Client HTTP minimal vers le serveur Jarvis local. */
final class JarvisHttp {
    private static final int HTTP_OK = 200;
    private static final int HTTP_UNAUTHORIZED = 401;
    private static final int HTTP_TOO_LARGE = 413;
    private static final String PROBE_PATH = "/api/events?since=2147483647";

    /** Échec d'envoi, avec message français prêt à afficher. */
    static final class UploadException extends Exception {
        final boolean unauthorized;

        UploadException(String message, boolean unauthorized) {
            super(message);
            this.unauthorized = unauthorized;
        }
    }

    private JarvisHttp() {
    }

    static boolean isServerUp() {
        HttpURLConnection connection = null;
        try {
            connection = open("/", Config.PING_TIMEOUT_MS);
            return connection.getResponseCode() == HTTP_OK;
        } catch (IOException e) {
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * Sonde une route authentifiée en long-poll : un 401 arrive tout de suite,
     * avec une clé valide le serveur fait attendre et la lecture expire (SocketTimeoutException, soit false).
     */
    static boolean isKeyRejected(String key) {
        HttpURLConnection connection = null;
        try {
            connection = open(PROBE_PATH, Config.PROBE_TIMEOUT_MS);
            connection.setRequestProperty(Config.HEADER_KEY, key);
            return connection.getResponseCode() == HTTP_UNAUTHORIZED;
        } catch (IOException e) {
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    static JSONObject upload(String key, String name, String mime, byte[] body) throws UploadException {
        HttpURLConnection connection = null;
        try {
            connection = open("/api/upload?name=" + URLEncoder.encode(name, "UTF-8"), Config.UPLOAD_TIMEOUT_MS);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            connection.setRequestProperty(Config.HEADER_KEY, key);
            connection.setRequestProperty("Content-Type", mime);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            return readUploadResponse(connection, name);
        } catch (IOException e) {
            throw new UploadException(UiText.t("up_no_answer", "Jarvis ne répond pas : « %1$s » n'a pas été envoyé.", name), false);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static JSONObject readUploadResponse(HttpURLConnection connection, String name)
            throws IOException, UploadException {
        int status = connection.getResponseCode();
        if (status == HTTP_UNAUTHORIZED) {
            throw new UploadException(UiText.t("up_key_refused", "Clé d'appairage refusée : « %1$s » n'a pas été envoyé.", name), true);
        }
        if (status == HTTP_TOO_LARGE) {
            throw new UploadException(UiText.t("up_too_big", "« %1$s » est trop gros (12 Mo maximum).", name), false);
        }
        InputStream stream = status == HTTP_OK ? connection.getInputStream() : connection.getErrorStream();
        String text = stream == null ? "" : readLimited(stream);
        JSONObject json;
        try {
            json = new JSONObject(text);
        } catch (JSONException e) {
            throw new UploadException(UiText.t("up_unexpected", "Réponse inattendue de Jarvis pour « %1$s ».", name), false);
        }
        if (status != HTTP_OK) {
            throw new UploadException(json.optString("error", UiText.t("up_refused", "Envoi refusé (%1$d).", status)), false);
        }
        return json;
    }

    /** Réponse HTTP brute : code et corps texte. */
    static final class Response {
        final int status;
        final String body;

        Response(int status, String body) {
            this.status = status;
            this.body = body;
        }

        JSONObject json() {
            try {
                return new JSONObject(body);
            } catch (JSONException e) {
                return new JSONObject();
            }
        }
    }

    /** GET authentifié. */
    static Response get(String path, String key, int timeoutMs) throws IOException {
        return request("GET", path, key, null, timeoutMs);
    }

    /** POST JSON authentifié. */
    static Response postJson(String path, String key, JSONObject body, int timeoutMs) throws IOException {
        return request("POST", path, key, body.toString(), timeoutMs);
    }

    /**
     * GET authentifié d'un corps binaire (capture de la boîte d'envoi). Null si le statut n'est pas 200 ; IOException si
     * le corps dépasse {@code maxBytes}.
     */
    static byte[] getBytes(String path, String key, int timeoutMs, int maxBytes) throws IOException {
        HttpURLConnection connection = null;
        try {
            connection = open(path, timeoutMs);
            connection.setRequestProperty(Config.HEADER_KEY, key);
            if (connection.getResponseCode() != HTTP_OK) {
                return null;
            }
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[16384];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    if (out.size() + read > maxBytes) {
                        throw new IOException("corps trop gros");
                    }
                    out.write(buffer, 0, read);
                }
                return out.toByteArray();
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static Response request(String method, String path, String key, String jsonBody, int timeoutMs)
            throws IOException {
        HttpURLConnection connection = null;
        try {
            connection = open(path, timeoutMs);
            connection.setRequestMethod(method);
            connection.setRequestProperty(Config.HEADER_KEY, key);
            if (jsonBody != null) {
                byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                connection.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            InputStream stream = status < 400 ? connection.getInputStream() : connection.getErrorStream();
            return new Response(status, stream == null ? "" : readLimited(stream));
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static HttpURLConnection open(String path, int timeoutMs) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(Config.SERVER_URL + path).openConnection();
        connection.setConnectTimeout(timeoutMs);
        connection.setReadTimeout(timeoutMs);
        connection.setUseCaches(false);
        return connection;
    }

    private static String readLimited(InputStream stream) throws IOException {
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) > 0 && out.size() < Config.MAX_RESPONSE_BYTES) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
