package app.jarvis.pocket;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Résumé lisible de la trace des demandes (1.39, java pur, banc TraceViewCheck) : une ligne par tentative, regroupée
 * par identifiant complet ({@code #id heure source dernière_étape code [inachevee]}), les lignes de mot d'éveil
 * additionnées par jour. Mode brut : en plus, les 50 dernières lignes. Ne lit que ce que la trace contient (aucun texte).
 */
final class TraceView {
    static final int RAW_LINES = 50;
    private static final Pattern LINE = Pattern.compile("^(\\S+) #(\\S+) \\+\\d+ms (\\S+) (\\S+)(?: (.*))?$");
    private static final Pattern NUM = Pattern.compile("(e1|e2|ok)=(\\d+)");

    private TraceView() {
    }

    private static final class Row {
        String time = "";
        String source = "?";
        String step = "";
        String code = "";
        boolean finished;
    }

    static String summary(List<String> lines, boolean raw) {
        Map<String, Row> rows = new LinkedHashMap<>();
        Map<String, long[]> wakes = new TreeMap<>();
        for (String line : lines) {
            Matcher m = LINE.matcher(line);
            if (!m.matches()) {
                continue;
            }
            String step = m.group(3);
            String label = m.group(4);
            if ("EVEIL".equals(step)) {
                addWake(wakes, m.group(1).substring(0, 10), m.group(5));
                continue;
            }
            if ("DEBUT".equals(step) && "processus".equals(label)) {
                continue;
            }
            Row row = rows.computeIfAbsent(m.group(2), k -> new Row());
            if (row.time.isEmpty()) {
                row.time = m.group(1).substring(11, 19);
            }
            String code = label;
            int colon = label.indexOf(':');
            if (colon > 0) {
                row.source = label.substring(0, colon);
                code = label.substring(colon + 1);
            } else if ("DEBUT".equals(step)) {
                row.source = label;
            }
            row.step = step;
            row.code = code;
            row.finished |= "FIN".equals(step);
        }
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Row> e : rows.entrySet()) {
            Row r = e.getValue();
            String code = "DEBUT".equals(r.step) ? "" : " " + r.code;
            out.append('#').append(e.getKey()).append(' ').append(r.time).append(' ').append(r.source).append(' ')
                    .append(r.step).append(code).append(r.finished ? "" : " inachevee").append('\n');
        }
        for (Map.Entry<String, long[]> e : wakes.entrySet()) {
            long[] v = e.getValue();
            out.append(e.getKey()).append(" EVEIL e1=").append(v[0]).append(" e2=").append(v[1]).append(" ok=")
                    .append(v[2]).append('\n');
        }
        if (out.length() == 0) {
            out.append("aucune demande tracée\n");
        }
        if (raw) {
            out.append("--\n");
            for (int i = Math.max(0, lines.size() - RAW_LINES); i < lines.size(); i++) {
                out.append(lines.get(i)).append('\n');
            }
        }
        return out.substring(0, out.length() - 1);
    }

    private static void addWake(Map<String, long[]> wakes, String day, String rest) {
        long[] sums = wakes.computeIfAbsent(day, k -> new long[3]);
        if (rest == null) {
            return;
        }
        Matcher n = NUM.matcher(rest);
        while (n.find()) {
            int slot = "e1".equals(n.group(1)) ? 0 : "e2".equals(n.group(1)) ? 1 : 2;
            sums[slot] += Long.parseLong(n.group(2));
        }
    }
}
