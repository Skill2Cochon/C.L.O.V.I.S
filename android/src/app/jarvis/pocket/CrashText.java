package app.jarvis.pocket;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Textes d'un plantage SANS contenu : classes, méthodes et numéros de ligne seulement. Jamais le message d'une exception
 * (il peut contenir un nom, un texte lu à l'écran ou une adresse). Pur : jamais d'import android.*.
 */
final class CrashText {
    static final int MAX_FRAMES = 24;
    static final int MAX_CAUSES = 3;
    static final int MAX_SERVER_LINES = 8;
    /** Ligne du serveur : « Type [fichier.py:12 fonction > …] », la forme écrite par jarvis/lifecycle.py ; rien d'autre ne passe. */
    private static final Pattern SERVER = Pattern.compile(
            "([A-Za-z_][A-Za-z0-9_]{0,60}) \\[((?:[A-Za-z0-9_<>.]{1,60}:\\d{1,6} [A-Za-z0-9_<>]{1,60})"
                    + "(?: > [A-Za-z0-9_<>.]{1,60}:\\d{1,6} [A-Za-z0-9_<>]{1,60}){0,40})\\]$");

    private CrashText() {
    }

    /** Pile d'une exception Java, causes comprises, sans aucun message. */
    static String of(Throwable error) {
        StringBuilder out = new StringBuilder();
        Throwable current = error;
        for (int depth = 0; current != null && depth <= MAX_CAUSES; depth++) {
            out.append(depth == 0 ? "" : "cause : ").append(current.getClass().getName()).append('\n');
            StackTraceElement[] frames = current.getStackTrace();
            for (int i = 0; i < frames.length && i < MAX_FRAMES; i++) {
                out.append("  ").append(frames[i].getClassName()).append('.').append(frames[i].getMethodName())
                        .append(':').append(frames[i].getLineNumber()).append('\n');
            }
            if (current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return out.toString();
    }

    /** Dernières erreurs du serveur réduites à leur type et à leur pile ; toute ligne d'une autre forme est ignorée. */
    static String server(Iterable<String> logLines) {
        java.util.ArrayDeque<String> kept = new java.util.ArrayDeque<>();
        for (String line : logLines) {
            Matcher match = SERVER.matcher(line == null ? "" : line.trim());
            if (match.find()) {
                kept.addLast(match.group(1) + " [" + match.group(2) + "]");
                if (kept.size() > MAX_SERVER_LINES) {
                    kept.removeFirst();
                }
            }
        }
        return String.join("\n", kept);
    }
}
