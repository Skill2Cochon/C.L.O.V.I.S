package app.clovis.pocket;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * 1.43 : lignes du fichier de mesure de l'éveil ({@code files/trace/eveil.log}), écriture ET relecture. Une ligne =
 * {@code AAAA-MM-JJ T [mots...] clé=valeur ...} : une date sans heure, un type, des clés CONNUES, des valeurs entières
 * (9 chiffres au plus) ou prises dans une liste fermée par clé. Toute autre chose est refusée à l'écriture comme à la
 * relecture. Java pur, aucune horloge, aucun texte libre.
 */
final class WakeStatsLine {
    static final int MAX_DAYS = 31;
    static final int MAX_BYTES = 64 * 1024;
    static final long MAX_COUNT = 999_999_999L;

    /** Motif général d'une ligne : aucune heure (pas de « : »), que des mots et des clé=valeur en minuscules. */
    static final Pattern LINE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2} [VNRSAPFDT]( [a-z0-9_]+(=[a-z0-9_]+)?)*$");
    private static final Pattern DAY = Pattern.compile("^\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])$");
    private static final Pattern INT = Pattern.compile("^(0|[1-9][0-9]{0,8})$");

    static final List<String> MODES = list("continuous", "conditional", "on_demand");
    static final List<String> LEVELS = list("calme", "moyen", "fort");
    /** 1.57 : ids de collecte des scores absolus (clés {@link WakeScoreTally#scoreKeys}) et de la voie du « hey ». */
    static final List<String> SCORE_IDS = list("sc_ok", "sc_ok_envoye", "sc_ok_vide", "sc_ok_stop", "sc_rej",
            "sc_rej_hey", "sc_rej_puis_ok");
    static final List<String> PATH_IDS = list("voie_ok", "voie_douteux");
    static final List<String> TALLY_IDS = tallyIds();
    private static final List<String> D_IDS = dIds();

    private static final List<String> V_KEYS = list("v", "mode", "forme", "span", "sep", "seuil", "base", "relax",
            "raise_max", "sens", "src", "dev", "pos", "fx_agc_dispo", "fx_ns_dispo", "fx_aec_dispo", "fx_actifs",
            "muet_os");
    private static final List<String> N_KEYS = list("e1", "rej", "ok", "sansverdict", "exc", "bloque", "garde", "muet",
            "refus_hey", "refus_hey_puis_ok10", "silence", "coupe_parole", "coupe_douteuse");
    private static final List<String> R_KEYS = list("rien", "nom_absent", "place", "conf", "calme", "tot", "regle_autre",
            "m1_hey", "m1_leurre", "m1_inconnu");
    private static final List<String> S_KEYS = list("rej_puis_ok", "rej_iso", "rej_rafale", "rej_iso_calme",
            "rej_iso_moyen", "rej_iso_fort", "iso_conf", "iso_place", "iso_calme", "iso_tot", "iso_nom_absent",
            "iso_rien", "iso_regle_autre", "rej_geste");
    private static final List<String> A_KEYS = list("ok_stop", "ok_fort", "ok_vide");
    private static final List<String> P_KEYS = list("presque", "presque_reprise", "presque_puis_e1", "presque_geste");
    private static final List<String> F_KEYS = fKeys();
    private static final List<String> S1_KEYS = list("m0", "m10", "m20", "m30", "ge40");
    private static final List<String> C2_KEYS = list("0", "1", "2", "3", "4", "5", "6", "7", "8", "ge85");
    private static final List<String> FIN_KEYS = list("lt10", "lt20", "lt40", "ge40");
    private static final List<String> SCORE_KEYS = WakeScoreTally.scoreKeys();
    private static final List<String> PATH_KEYS = list("appel", "avance", "avale", "autre");
    private static final List<String> T_KEYS = list("lt50", "lt100", "lt200", "lt400", "ge400");

    /** Listes fermées de la ligne V (les autres clés de V sont des entiers). */
    private static final Map<String, List<String>> V_LISTS = vLists();

    private WakeStatsLine() {
    }

    private static List<String> list(String... values) {
        return Collections.unmodifiableList(Arrays.asList(values));
    }

    private static List<String> tallyIds() {
        List<String> out = new ArrayList<>(SCORE_IDS);
        out.addAll(PATH_IDS);
        return Collections.unmodifiableList(out);
    }

    private static List<String> dIds() {
        List<String> out = new ArrayList<>(Arrays.asList("s1", "c2", "fin"));
        out.addAll(TALLY_IDS);
        return Collections.unmodifiableList(out);
    }

    static boolean isScoreId(String id) {
        return SCORE_IDS.contains(id);
    }

    static boolean isPathId(String id) {
        return PATH_IDS.contains(id);
    }

    static boolean isTallyId(String id) {
        return TALLY_IDS.contains(id);
    }

    private static List<String> fKeys() {
        List<String> out = new ArrayList<>();
        out.add("n");
        out.add("lt75");
        for (int i = 75; i <= 94; i++) {
            out.add(Integer.toString(i));
        }
        out.add("ge95");
        return Collections.unmodifiableList(out);
    }

    private static Map<String, List<String>> vLists() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        out.put("mode", list("continuous", "conditional", "on_demand", "autre"));
        out.put("forme", list("name", "hey_name", "aucune", "autre"));
        out.put("sep", list("bonne", "moyenne", "faible", "inconnue"));
        out.put("src", list("vr", "mic", "unp", "autre"));
        out.put("dev", list("builtin", "wired", "usb", "bt", "autre", "inconnu"));
        out.put("pos", list("bas", "haut", "milieu", "peripherique", "inconnu"));
        return Collections.unmodifiableMap(out);
    }

    /** Clés autorisées (dans l'ordre d'écriture) pour ce type et ces mots de tête ; null si la combinaison est inconnue. */
    static List<String> keys(char type, List<String> positional) {
        switch (type) {
            case 'V':
                return positional.isEmpty() ? V_KEYS : null;
            case 'N':
                return positional.isEmpty() ? N_KEYS : null;
            case 'R':
                return positional.isEmpty() ? R_KEYS : null;
            case 'S':
                return positional.isEmpty() ? S_KEYS : null;
            case 'A':
                return positional.isEmpty() ? A_KEYS : null;
            case 'P':
                return positional.isEmpty() ? P_KEYS : null;
            case 'F':
                return positional.size() == 2 && MODES.contains(positional.get(0))
                        && LEVELS.contains(positional.get(1)) ? F_KEYS : null;
            case 'D':
                if (positional.size() != 1 || !D_IDS.contains(positional.get(0))) {
                    return null;
                }
                String id = positional.get(0);
                if (isScoreId(id)) {
                    return SCORE_KEYS;
                }
                if (isPathId(id)) {
                    return PATH_KEYS;
                }
                return id.equals("s1") ? S1_KEYS : id.equals("c2") ? C2_KEYS : FIN_KEYS;
            case 'T':
                return positional.size() == 1 && positional.get(0).equals("verif") ? T_KEYS : null;
            default:
                return null;
        }
    }

    /** Valeur permise pour cette clé : liste fermée (ligne V) ou entier de 9 chiffres au plus. */
    static boolean validValue(char type, String key, String value) {
        if (value == null) {
            return false;
        }
        if (type == 'V' && V_LISTS.containsKey(key)) {
            return V_LISTS.get(key).contains(value);
        }
        return INT.matcher(value).matches();
    }

    static boolean validDay(String day) {
        return day != null && DAY.matcher(day).matches();
    }

    /** Une ligne sans sa date : type, mots de tête, valeurs. Toujours valide (le constructeur refuse le reste). */
    static final class Row {
        final char type;
        final List<String> positional;
        final Map<String, String> values;

        Row(char type, List<String> positional, Map<String, String> values) {
            List<String> pos = Collections.unmodifiableList(new ArrayList<>(positional));
            Map<String, String> vals = Collections.unmodifiableMap(new LinkedHashMap<>(values));
            List<String> allowed = keys(type, pos);
            if (allowed == null) {
                throw new IllegalArgumentException("ligne inconnue : type " + type);
            }
            int last = -1;
            for (Map.Entry<String, String> e : vals.entrySet()) {
                int index = allowed.indexOf(e.getKey());
                if (index <= last) {
                    throw new IllegalArgumentException("clé inconnue, répétée ou dans le désordre : " + e.getKey());
                }
                last = index;
                if (!validValue(type, e.getKey(), e.getValue())) {
                    throw new IllegalArgumentException("valeur refusée pour la clé " + e.getKey());
                }
            }
            this.type = type;
            this.positional = pos;
            this.values = vals;
        }

        /** Identité de la ligne dans un jour : type et mots de tête. */
        String id() {
            return type + (positional.isEmpty() ? "" : " " + String.join(" ", positional));
        }
    }

    /** Une ligne relue : sa date et son contenu. */
    static final class Parsed {
        final String day;
        final Row row;

        Parsed(String day, Row row) {
            this.day = day;
            this.row = row;
        }
    }

    /** Écrit une ligne (sans fin de ligne) ; refuse tout ce que {@link #parse} refuserait. */
    static String format(String day, Row row) {
        if (!validDay(day)) {
            throw new IllegalArgumentException("date refusée");
        }
        StringBuilder sb = new StringBuilder(day).append(' ').append(row.type);
        for (String word : row.positional) {
            sb.append(' ').append(word);
        }
        for (Map.Entry<String, String> e : row.values.entrySet()) {
            sb.append(' ').append(e.getKey()).append('=').append(e.getValue());
        }
        String line = sb.toString();
        if (!LINE.matcher(line).matches()) {
            throw new IllegalArgumentException("ligne hors motif");
        }
        return line;
    }

    /** Relit une ligne ; lève {@link IllegalArgumentException} pour toute clé, valeur, date ou forme refusée. */
    static Parsed parse(String line) {
        if (line == null || !LINE.matcher(line).matches()) {
            throw new IllegalArgumentException("ligne hors motif");
        }
        String[] tokens = line.split(" ");
        String day = tokens[0];
        if (!validDay(day)) {
            throw new IllegalArgumentException("date refusée");
        }
        char type = tokens[1].charAt(0);
        List<String> positional = new ArrayList<>();
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 2; i < tokens.length; i++) {
            int eq = tokens[i].indexOf('=');
            if (eq < 0) {
                if (!values.isEmpty()) {
                    throw new IllegalArgumentException("mot après une valeur");
                }
                positional.add(tokens[i]);
            } else {
                if (values.put(tokens[i].substring(0, eq), tokens[i].substring(eq + 1)) != null) {
                    throw new IllegalArgumentException("clé répétée");
                }
            }
        }
        return new Parsed(day, new Row(type, positional, values));
    }

    /**
     * Texte du fichier : les 31 derniers jours au plus, puis les plus vieux jours retirés tant que le texte dépasse 64 Kio.
     * Jours triés par date ; deux instantanés du même jour : le dernier de la liste gagne.
     */
    static String render(List<WakeStats.Snapshot> days) {
        TreeMap<String, WakeStats.Snapshot> byDay = new TreeMap<>();
        for (WakeStats.Snapshot s : days) {
            byDay.put(s.day(), s);
        }
        List<String> texts = new ArrayList<>();
        for (WakeStats.Snapshot s : byDay.values()) {
            StringBuilder sb = new StringBuilder();
            for (Row row : s.rows()) {
                sb.append(format(s.day(), row)).append('\n');
            }
            texts.add(sb.toString());
        }
        int first = Math.max(0, texts.size() - MAX_DAYS);
        int bytes = 0;
        for (int i = first; i < texts.size(); i++) {
            bytes += texts.get(i).getBytes(StandardCharsets.UTF_8).length;
        }
        while (bytes > MAX_BYTES && first < texts.size()) {
            bytes -= texts.get(first).getBytes(StandardCharsets.UTF_8).length;
            first++;
        }
        StringBuilder out = new StringBuilder();
        for (int i = first; i < texts.size(); i++) {
            out.append(texts.get(i));
        }
        return out.toString();
    }

    /**
     * Relit le fichier : lecture bornée à 64 Kio, ligne refusée = ignorée (un fichier ne se croit jamais), lignes en
     * double ignorées. Jours rendus par date croissante.
     */
    static List<WakeStats.Snapshot> parseAll(String text) {
        String bounded = text == null ? "" : text;
        if (bounded.length() > MAX_BYTES) {
            bounded = bounded.substring(0, MAX_BYTES);
        }
        TreeMap<String, List<Row>> rows = new TreeMap<>();
        Map<String, Set<String>> seen = new LinkedHashMap<>();
        for (String line : bounded.split("\n", -1)) {
            Parsed parsed;
            try {
                parsed = parse(line);
            } catch (IllegalArgumentException e) {
                continue;
            }
            Set<String> ids = seen.get(parsed.day);
            if (ids == null) {
                ids = new HashSet<>();
                seen.put(parsed.day, ids);
                rows.put(parsed.day, new ArrayList<Row>());
            }
            if (ids.add(parsed.row.id())) {
                rows.get(parsed.day).add(parsed.row);
            }
        }
        List<WakeStats.Snapshot> out = new ArrayList<>();
        for (Map.Entry<String, List<Row>> e : rows.entrySet()) {
            out.add(new WakeStats.Snapshot(e.getKey(), e.getValue()));
        }
        return out;
    }
}
