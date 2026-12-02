package app.jarvis.pocket;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Transport de la passation (cahier passation § 4.2, § 4.5) : POST vers 127.0.0.1:8765 SEULEMENT, sans proxy ni
 * redirection, corps de longueur fixe (même vide), réponses bornées. Il n'ajoute JAMAIS les en-têtes communs de
 * {@link JarvisHttp} : ni la clé d'appairage, ni {@code Origin}, ni {@code Referer} (et il refuse d'envoyer un en-tête
 * de ce nom si un appelant le lui passait). Ne relance rien. Aucun message d'erreur ne porte un chemin ni une valeur.
 */
final class HandoffClient implements HandoffSession.Transport {
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final Pattern PATH = Pattern.compile("/api/handoff/[a-z]{1,16}");
    private final String baseUrl;

    /** L'app : toujours 127.0.0.1:8765. */
    HandoffClient() {
        this(Config.SERVER_URL);
    }

    /**
     * Banc de bout en bout seulement (tests/test_handoff_e2e.py) : un autre PORT de 127.0.0.1, jamais une autre machine. La classe
     * est du java pur (HttpURLConnection) : le banc exerce donc le vrai client, ses en-têtes compris.
     */
    HandoffClient(int port) {
        this("http://" + Config.SERVER_HOST + ":" + port);
    }

    private HandoffClient(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    @Override
    public HandoffSession.Reply post(String path, Map<String, String> headers, byte[] body, int timeoutMs) throws IOException {
        if (path == null || !PATH.matcher(path).matches() || body == null || timeoutMs <= 0) {
            throw new IOException("requête refusée");
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(baseUrl + path).openConnection(Proxy.NO_PROXY);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(Math.min(timeoutMs, CONNECT_TIMEOUT_MS));
            connection.setReadTimeout(timeoutMs);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);   // longueur fixe, y compris 0
            connection.setRequestProperty("Content-Type", "application/json");
            for (Map.Entry<String, String> header : headers.entrySet()) {
                if (!allowed(header.getKey())) {
                    throw new IOException("en-tête refusé");
                }
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            int status = connection.getResponseCode();
            InputStream stream = status < 400 ? connection.getInputStream() : connection.getErrorStream();
            byte[] reply = stream == null ? new byte[0] : readBounded(stream);
            return new HandoffSession.Reply(status, connection.getHeaderField(HandoffWire.H_SIG), reply);
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Seuls les en-têtes {@code X-Handoff-*} de la passation partent : ni la clé d'appairage (la clé de Termux circule déjà
     * en clair ailleurs, § 4.1), ni {@code Origin}, ni {@code Referer}, quoi qu'un appelant passe.
     */
    static boolean allowed(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).startsWith("x-handoff-");
    }

    /** Lecture bornée à {@link HandoffSession#MAX_REPLY} octets : au-delà, échec (jamais une réponse tronquée acceptée). */
    private static byte[] readBounded(InputStream stream) throws IOException {
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] block = new byte[16 * 1024];
            for (int n = in.read(block); n >= 0; n = in.read(block)) {
                if (out.size() + n > HandoffSession.MAX_REPLY) {
                    throw new IOException("réponse trop grande");
                }
                out.write(block, 0, n);
            }
            return out.toByteArray();
        }
    }
}
