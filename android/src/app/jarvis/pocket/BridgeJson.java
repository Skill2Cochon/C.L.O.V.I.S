package app.jarvis.pocket;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lecteur et écrivain JSON minimal du pont (java pur : org.json n'est qu'une coquille dans android.jar).
 * Lecture stricte : UTF-8 valide, profondeur bornée, clés en double refusées, rien après la valeur.
 * Valeurs : Map (ordre gardé, non modifiable), List (non modifiable), String, Long ou Double, Boolean, {@link #NULL}.
 */
final class BridgeJson {
    /** Corps reçus : profondeur JSON au plus 32 (inchangé). */
    static final int READ_MAX_DEPTH = 32;
    /** Réponses écrites (1.29) : l'arbre d'écran va jusqu'à ScreenDump.MAX_DEPTH (2 niveaux JSON par nœud, + 3 d'enveloppe). */
    static final int WRITE_MAX_DEPTH = 2 * ScreenDump.MAX_DEPTH + 8;

    /** Le null JSON (distinct d'une clé absente). */
    static final Object NULL = new Object() {
        @Override
        public String toString() {
            return "null";
        }
    };

    /** JSON refusé. Le message ne contient jamais le texte lu. */
    static final class ParseError extends Exception {
        ParseError(String message) {
            super(message, null, false, false);
        }
    }

    private final String text;
    private int pos;

    private BridgeJson(String text) {
        this.text = text;
    }

    // ------------------------------------------------------------------ lecture

    static Object parse(byte[] utf8) throws ParseError {
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(utf8)).toString();
            return parse(text);
        } catch (CharacterCodingException e) {
            throw new ParseError("UTF-8 invalide");
        }
    }

    static Object parse(String text) throws ParseError {
        if (text == null) {
            throw new ParseError("vide");
        }
        BridgeJson reader = new BridgeJson(text);
        reader.skipSpace();
        Object value = reader.value(0);
        reader.skipSpace();
        if (reader.pos != text.length()) {
            throw new ParseError("texte après la valeur");
        }
        return value;
    }

    private Object value(int depth) throws ParseError {
        if (depth > READ_MAX_DEPTH) {
            throw new ParseError("trop profond");
        }
        if (pos >= text.length()) {
            throw new ParseError("fin inattendue");
        }
        char c = text.charAt(pos);
        if (c == '{') {
            return object(depth);
        }
        if (c == '[') {
            return array(depth);
        }
        if (c == '"') {
            return string();
        }
        if (c == '-' || (c >= '0' && c <= '9')) {
            return number();
        }
        if (text.startsWith("true", pos)) {
            pos += 4;
            return Boolean.TRUE;
        }
        if (text.startsWith("false", pos)) {
            pos += 5;
            return Boolean.FALSE;
        }
        if (text.startsWith("null", pos)) {
            pos += 4;
            return NULL;
        }
        throw new ParseError("valeur inattendue");
    }

    private Map<String, Object> object(int depth) throws ParseError {
        pos++;
        Map<String, Object> map = new LinkedHashMap<>();
        skipSpace();
        if (peek() == '}') {
            pos++;
            return Collections.unmodifiableMap(map);
        }
        while (true) {
            skipSpace();
            if (peek() != '"') {
                throw new ParseError("clé attendue");
            }
            String key = string();
            if (map.containsKey(key)) {
                throw new ParseError("clé en double");
            }
            skipSpace();
            expect(':');
            skipSpace();
            map.put(key, value(depth + 1));
            skipSpace();
            char c = next();
            if (c == '}') {
                return Collections.unmodifiableMap(map);
            }
            if (c != ',') {
                throw new ParseError("virgule attendue");
            }
        }
    }

    private List<Object> array(int depth) throws ParseError {
        pos++;
        List<Object> list = new ArrayList<>();
        skipSpace();
        if (peek() == ']') {
            pos++;
            return Collections.unmodifiableList(list);
        }
        while (true) {
            skipSpace();
            list.add(value(depth + 1));
            skipSpace();
            char c = next();
            if (c == ']') {
                return Collections.unmodifiableList(list);
            }
            if (c != ',') {
                throw new ParseError("virgule attendue");
            }
        }
    }

    private String string() throws ParseError {
        expect('"');
        StringBuilder out = new StringBuilder();
        while (true) {
            char c = next();
            if (c == '"') {
                return out.toString();
            }
            if (c < 0x20) {
                throw new ParseError("caractère de contrôle dans une chaîne");
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            char e = next();
            switch (e) {
                case '"': out.append('"'); break;
                case '\\': out.append('\\'); break;
                case '/': out.append('/'); break;
                case 'b': out.append('\b'); break;
                case 'f': out.append('\f'); break;
                case 'n': out.append('\n'); break;
                case 'r': out.append('\r'); break;
                case 't': out.append('\t'); break;
                case 'u': out.append(hex4()); break;
                default: throw new ParseError("échappement inconnu");
            }
        }
    }

    private char hex4() throws ParseError {
        if (pos + 4 > text.length()) {
            throw new ParseError("échappement \\u tronqué");
        }
        int value = 0;
        for (int i = 0; i < 4; i++) {
            int digit = Character.digit(text.charAt(pos + i), 16);
            if (digit < 0) {
                throw new ParseError("échappement \\u invalide");
            }
            value = value * 16 + digit;
        }
        pos += 4;
        return (char) value;
    }

    private Object number() throws ParseError {
        int start = pos;
        if (peek() == '-') {
            pos++;
        }
        if (peek() == '0') {
            pos++;
        } else if (isDigit(peek())) {
            while (isDigit(peek())) {
                pos++;
            }
        } else {
            throw new ParseError("nombre invalide");
        }
        boolean integral = true;
        if (peek() == '.') {
            integral = false;
            pos++;
            if (!isDigit(peek())) {
                throw new ParseError("nombre invalide");
            }
            while (isDigit(peek())) {
                pos++;
            }
        }
        if (peek() == 'e' || peek() == 'E') {
            integral = false;
            pos++;
            if (peek() == '+' || peek() == '-') {
                pos++;
            }
            if (!isDigit(peek())) {
                throw new ParseError("nombre invalide");
            }
            while (isDigit(peek())) {
                pos++;
            }
        }
        String literal = text.substring(start, pos);
        if (literal.length() > 40) {
            throw new ParseError("nombre trop long");
        }
        if (integral) {
            try {
                return Long.parseLong(literal);
            } catch (NumberFormatException e) {
                // trop grand pour un long : lu comme décimal
            }
        }
        double value = Double.parseDouble(literal);
        if (Double.isInfinite(value) || Double.isNaN(value)) {
            throw new ParseError("nombre hors bornes");
        }
        return value;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private char peek() {
        return pos < text.length() ? text.charAt(pos) : '\0';
    }

    private char next() throws ParseError {
        if (pos >= text.length()) {
            throw new ParseError("fin inattendue");
        }
        return text.charAt(pos++);
    }

    private void expect(char c) throws ParseError {
        if (next() != c) {
            throw new ParseError("caractère inattendu");
        }
    }

    private void skipSpace() {
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                return;
            }
            pos++;
        }
    }

    // ------------------------------------------------------------------ écriture

    static byte[] writeBytes(Object value) {
        return write(value).getBytes(StandardCharsets.UTF_8);
    }

    /** JSON compact. Refuse (IllegalArgumentException) tout type hors JSON, clé non textuelle, nombre non fini. */
    static String write(Object value) {
        StringBuilder out = new StringBuilder();
        writeValue(out, value, 0);
        return out.toString();
    }

    private static void writeValue(StringBuilder out, Object value, int depth) {
        if (depth > WRITE_MAX_DEPTH) {
            throw new IllegalArgumentException("trop profond");
        }
        if (value == null || value == NULL) {
            out.append("null");
        } else if (value instanceof String) {
            writeString(out, (String) value);
        } else if (value instanceof Boolean) {
            out.append(((Boolean) value) ? "true" : "false");
        } else if (value instanceof Long || value instanceof Integer || value instanceof Short
                || value instanceof Byte) {
            out.append(((Number) value).longValue());
        } else if (value instanceof Double || value instanceof Float) {
            double number = ((Number) value).doubleValue();
            if (Double.isNaN(number) || Double.isInfinite(number)) {
                throw new IllegalArgumentException("nombre non fini");
            }
            out.append(Double.toString(number));
        } else if (value instanceof Map) {
            writeObject(out, (Map<?, ?>) value, depth);
        } else if (value instanceof List) {
            out.append('[');
            boolean first = true;
            for (Object item : (List<?>) value) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeValue(out, item, depth + 1);
            }
            out.append(']');
        } else {
            throw new IllegalArgumentException("type non JSON : " + value.getClass().getSimpleName());
        }
    }

    private static void writeObject(StringBuilder out, Map<?, ?> map, int depth) {
        out.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String)) {
                throw new IllegalArgumentException("clé non textuelle");
            }
            if (!first) {
                out.append(',');
            }
            first = false;
            writeString(out, (String) entry.getKey());
            out.append(':');
            writeValue(out, entry.getValue(), depth + 1);
        }
        out.append('}');
    }

    private static void writeString(StringBuilder out, String text) {
        out.append('"');
        int length = text.length();
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            boolean lone = Character.isSurrogate(c) && !pairedAt(text, i);
            if (Character.isHighSurrogate(c) && !lone) {
                out.append(c).append(text.charAt(i + 1));
                i++;
                continue;
            }
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20 || c == 0x2028 || c == 0x2029 || lone) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        out.append('"');
    }

    /**
     * Octets UTF-8 exacts que {@link #writeString} écrit pour {@code text}, guillemets compris (1.30, plafond de la
     * lecture d'écran). Mêmes règles : échappements courts 2, contrôles, U+2028, U+2029 et surrogat isolé 6 (échappement à 4 chiffres),
     * paire de surrogats 4, sinon 1, 2 ou 3 selon le point de code. Pure.
     */
    static long jsonStringBytes(String text) {
        long bytes = 2;
        int length = text.length();
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            boolean lone = Character.isSurrogate(c) && !pairedAt(text, i);
            if (Character.isHighSurrogate(c) && !lone) {
                bytes += 4;
                i++;
                continue;
            }
            if (c == '"' || c == '\\' || c == '\n' || c == '\r' || c == '\t') {
                bytes += 2;
            } else if (c < 0x20 || c == 0x2028 || c == 0x2029 || lone) {
                bytes += 6;
            } else if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    private static boolean pairedAt(String text, int i) {
        char c = text.charAt(i);
        if (Character.isHighSurrogate(c)) {
            return i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1));
        }
        return i > 0 && Character.isHighSurrogate(text.charAt(i - 1));
    }
}
