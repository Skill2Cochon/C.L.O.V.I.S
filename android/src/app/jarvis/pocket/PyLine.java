package app.jarvis.pocket;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ce que le logcat reçoit d'une ligne de sortie Python (cahier termux2 § D9, R6) : « py: ligne (N car.) » et, si la
 * ligne commence par un nom (qualifié ou non) suivi de « : » ou de la fin, le dernier segment s'il est un nom de classe
 * d'erreur (majuscule initiale, lettres seules, suffixe Error, Exception, Warning, Exit ou Interrupt ; ex. ValueError). Jamais le texte. Pur : aucun import android.*.
 */
final class PyLine {
    /** Garde-fou : un « nom » plus long qu'une classe d'erreur plausible n'est pas recopié (une clé seule sur sa ligne fait 43). */
    static final int MAX_NAME = 40;
    /** Relecture 02 (constat 6) : seul un nom de classe d'erreur (lettres, suffixe connu, aucun chiffre) est recopié, jamais un jeton court. */
    private static final Pattern CLASS_NAME = Pattern.compile("[A-Za-z]*(?:Error|Exception|Warning|Exit|Interrupt)");
    private static final Pattern HEAD = Pattern.compile("^([A-Za-z_][\\w.]*)(:|$)");

    private PyLine() {
    }

    static String describe(String line) {
        String text = line == null ? "" : line;
        int end = text.length();
        while (end > 0 && (text.charAt(end - 1) == '\n' || text.charAt(end - 1) == '\r')) {
            end--;
        }
        text = text.substring(0, end);
        String out = "py: ligne (" + text.length() + " car.)";
        String name = className(text);
        return name == null ? out : out + " " + name;
    }

    private static String className(String text) {
        Matcher m = HEAD.matcher(text);
        if (!m.find()) {
            return null;
        }
        String path = m.group(1);
        String last = path.substring(path.lastIndexOf('.') + 1);
        if (last.isEmpty() || last.length() > MAX_NAME || !Character.isUpperCase(last.charAt(0))
                || !CLASS_NAME.matcher(last).matches()) {
            return null;
        }
        return last;
    }
}
