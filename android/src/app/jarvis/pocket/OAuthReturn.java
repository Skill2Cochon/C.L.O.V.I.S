package app.jarvis.pocket;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;

/**
 * Retour OAuth Google (1.50) : analyse pure (sans Android) de l'URI à schéma personnalisé reçue par
 * {@link OAuthRedirectActivity}. Ne garde que code, state, error, chacun borné à {@link #MAX_FIELD} caractères.
 * Rien n'est journalisé ici : l'URI contient le code d'autorisation.
 */
final class OAuthReturn {
    static final String SCHEME = "com.googleusercontent.apps.123456789012-exempleexempleexempleexempleexem";
    static final String PATH = "/oauth2redirect";
    static final int MAX_FIELD = 2048;
    /** Longueur brute maximale de l'URI : trois champs de 2 048 caractères, encodés au pire en %XX, plus la marge. */
    static final int MAX_URI = 3 * MAX_FIELD * 3 + 512;

    final String code;
    final String state;
    final String error;

    private OAuthReturn(String code, String state, String error) {
        this.code = code;
        this.state = state;
        this.error = error;
    }

    /** Null si l'URI n'est pas le retour attendu, dépasse une borne, ou n'a pas de state et (code ou error). */
    static OAuthReturn parse(String uri) {
        if (uri == null || uri.length() > MAX_URI) {
            return null;
        }
        String head = SCHEME + ":" + PATH;
        if (!uri.startsWith(head)) {
            return null;
        }
        String rest = uri.substring(head.length());
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            rest = rest.substring(0, hash);
        }
        if (rest.isEmpty() || rest.charAt(0) != '?') {
            return null;
        }
        String code = null;
        String state = null;
        String error = null;
        for (String pair : rest.substring(1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = pair.substring(0, eq);
            if (!"code".equals(name) && !"state".equals(name) && !"error".equals(name)) {
                continue;
            }
            String value = decode(pair.substring(eq + 1));
            if (value == null || value.length() > MAX_FIELD) {
                return null;
            }
            if ("code".equals(name)) {
                code = value;
            } else if ("state".equals(name)) {
                state = value;
            } else {
                error = value;
            }
        }
        if (state == null || state.isEmpty()) {
            return null;
        }
        boolean hasCode = code != null && !code.isEmpty();
        boolean hasError = error != null && !error.isEmpty();
        if (!hasCode && !hasError) {
            return null;
        }
        return new OAuthReturn(hasCode ? code : null, state, hasError ? error : null);
    }

    private static String decode(String raw) {
        try {
            return URLDecoder.decode(raw, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return null;
        }
    }

    /** Corps JSON de POST /api/google/callback : {"code"?, "state", "error"?}. */
    String toJson() {
        StringBuilder out = new StringBuilder("{");
        if (code != null) {
            out.append("\"code\":").append(quote(code)).append(',');
        }
        out.append("\"state\":").append(quote(state));
        if (error != null) {
            out.append(",\"error\":").append(quote(error));
        }
        return out.append('}').toString();
    }

    static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        return out.append('"').toString();
    }
}
