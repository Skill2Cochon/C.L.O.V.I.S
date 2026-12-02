package app.clovis.pocket;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Analyse HTTP/1.x minimale et sûre du pont (java pur). Une requête par connexion, pas de corps « chunked ».
 * Bornes : ligne de requête 2 Kio, en-têtes 8 Kio et 32 lignes au plus, en-tête en double refusé, CRLF exigé,
 * octets de contrôle refusés. Le corps est lu à part ({@link #readBody}) une fois sa taille acceptée.
 */
final class BridgeHttp {
    static final int MAX_TARGET = 2048;
    static final int MAX_HEAD_BYTES = 8192;
    static final int MAX_HEADERS = 32;

    private static final Pattern REQUEST_LINE = Pattern.compile("([A-Z]{1,10}) (/[!-~]{0,2047}) HTTP/1\\.[01]");
    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,64}");

    /** Requête refusée par l'analyse (400). */
    static final class HttpError extends Exception {
        final int status;
        final String code;

        HttpError(int status, String code) {
            super(code, null, false, false);
            this.status = status;
            this.code = code;
        }
    }

    /** Ligne de requête et en-têtes (noms en minuscules). */
    static final class Head {
        final String method;
        final String target;
        final String path;
        final String query;
        private final Map<String, String> headers;

        Head(String method, String target, Map<String, String> headers) {
            this.method = method;
            this.target = target;
            int mark = target.indexOf('?');
            this.path = mark < 0 ? target : target.substring(0, mark);
            this.query = mark < 0 ? null : target.substring(mark + 1);
            this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
        }

        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }

        boolean has(String name) {
            return headers.containsKey(name.toLowerCase(Locale.ROOT));
        }

        /** Content-Length : 0 s'il est absent ; HttpError 400 s'il est illisible ou avec Transfer-Encoding. */
        long contentLength() throws HttpError {
            if (has("transfer-encoding")) {
                throw new HttpError(400, "bad_request");
            }
            String value = header("content-length");
            if (value == null) {
                return 0;
            }
            if (!value.matches("[0-9]{1,10}")) {
                throw new HttpError(400, "bad_request");
            }
            return Long.parseLong(value);
        }
    }

    /** Requête complète. */
    static final class Request {
        final Head head;
        final byte[] body;

        Request(Head head, byte[] body) {
            this.head = head;
            this.body = body;
        }
    }

    private BridgeHttp() {
    }

    /** Lit la ligne de requête et les en-têtes jusqu'à la ligne vide. IOException : connexion coupée ou délai. */
    static Head readHead(InputStream in) throws IOException, HttpError {
        Counter budget = new Counter(MAX_HEAD_BYTES);
        String requestLine = readLine(in, budget, MAX_TARGET + 32);
        java.util.regex.Matcher matcher = REQUEST_LINE.matcher(requestLine);
        if (!matcher.matches()) {
            throw new HttpError(400, "bad_request");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        while (true) {
            String line = readLine(in, budget, MAX_HEAD_BYTES);
            if (line.isEmpty()) {
                break;
            }
            if (headers.size() >= MAX_HEADERS || line.charAt(0) == ' ' || line.charAt(0) == '\t') {
                throw new HttpError(400, "bad_request");
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw new HttpError(400, "bad_request");
            }
            String name = line.substring(0, colon);
            if (!TOKEN.matcher(name).matches()) {
                throw new HttpError(400, "bad_request");
            }
            String key = name.toLowerCase(Locale.ROOT);
            if (headers.containsKey(key)) {
                throw new HttpError(400, "bad_request");
            }
            headers.put(key, trim(line.substring(colon + 1)));
        }
        return new Head(matcher.group(1), matcher.group(2), headers);
    }

    /** Lit exactement `length` octets (taille déjà bornée par l'appelant). */
    static byte[] readBody(InputStream in, long length) throws IOException {
        if (length < 0 || length > Integer.MAX_VALUE) {
            throw new IOException("taille");
        }
        byte[] body = new byte[(int) length];
        int done = 0;
        while (done < body.length) {
            int n = in.read(body, done, body.length - done);
            if (n < 0) {
                throw new EOFException("corps tronqué");
            }
            done += n;
        }
        return body;
    }

    /** Réponse complète : statut, JSON, signature, aucune mise en cache, connexion fermée. */
    static byte[] response(int status, byte[] body, String signature) {
        String head = "HTTP/1.1 " + status + " " + reason(status) + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "X-Bridge-Sig: " + signature + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "Connection: close\r\n\r\n";
        byte[] headBytes = head.getBytes(StandardCharsets.US_ASCII);
        byte[] all = new byte[headBytes.length + body.length];
        System.arraycopy(headBytes, 0, all, 0, headBytes.length);
        System.arraycopy(body, 0, all, headBytes.length, body.length);
        return all;
    }

    static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 409: return "Conflict";
            case 413: return "Payload Too Large";
            case 415: return "Unsupported Media Type";
            case 423: return "Locked";
            case 429: return "Too Many Requests";
            case 503: return "Service Unavailable";
            case 504: return "Gateway Timeout";
            default: return "Internal Server Error";
        }
    }

    /** Paramètres d'une requête `a=b&c=d` (sans décodage %) ; doublon ou paramètre sans « = » : 400. */
    static Map<String, String> queryParams(String query) throws HttpError {
        Map<String, String> params = new LinkedHashMap<>();
        if (query == null || query.isEmpty()) {
            return Collections.unmodifiableMap(params);
        }
        for (String part : query.split("&", -1)) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                throw new HttpError(400, "bad_request");
            }
            String key = part.substring(0, eq);
            if (params.containsKey(key)) {
                throw new HttpError(400, "bad_request");
            }
            params.put(key, part.substring(eq + 1));
        }
        return Collections.unmodifiableMap(params);
    }

    // ------------------------------------------------------------------ interne

    private static final class Counter {
        int left;

        Counter(int left) {
            this.left = left;
        }
    }

    /** Une ligne terminée par CRLF ; CR ou LF isolé, octet de contrôle, ligne trop longue : 400. */
    private static String readLine(InputStream in, Counter budget, int maxLine) throws IOException, HttpError {
        StringBuilder line = new StringBuilder();
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("en-têtes tronqués");
            }
            if (--budget.left < 0) {
                throw new HttpError(400, "bad_request");
            }
            if (b == '\r') {
                int lf = in.read();
                if (lf < 0) {
                    throw new EOFException("en-têtes tronqués");
                }
                if (lf != '\n' || --budget.left < 0) {
                    throw new HttpError(400, "bad_request");
                }
                return line.toString();
            }
            if (b == '\n' || (b < 0x20 && b != '\t') || b >= 0x7f) {
                throw new HttpError(400, "bad_request");
            }
            if (line.length() >= maxLine) {
                throw new HttpError(400, "bad_request");
            }
            line.append((char) b);
        }
    }

    private static String trim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && (value.charAt(start) == ' ' || value.charAt(start) == '\t')) {
            start++;
        }
        while (end > start && (value.charAt(end - 1) == ' ' || value.charAt(end - 1) == '\t')) {
            end--;
        }
        return value.substring(start, end);
    }
}
