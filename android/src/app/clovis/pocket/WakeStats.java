package app.clovis.pocket;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * 1.43 : compteurs et cases d'histogramme de l'éveil pour UN jour local (aucune heure, aucun texte, aucun son).
 * Un événement = une méthode {@code add…} ; {@link #snapshot()} rend une copie immuable, écrite par
 * {@link WakeStatsLine}. Chaque compteur est plafonné à 999 999 999. Pas thread-safe : l'appelant sérialise (verrou
 * de {@code WakeStatsBook}, lot B). Java pur ; ne tient jamais le micro.
 * <p>
 * Contrôle exact : e1 = rej + ok + sansverdict, car chaque issue incrémente e1 elle-même.
 */
final class WakeStats implements WakeRetry.Counter {
    private static final List<String> TYPES_IN_ORDER = Arrays.asList("N", "R", "S", "A", "P");

    private final String day;
    /** Compteurs par ligne : identité de la ligne -> clé -> valeur. */
    private final Map<String, Map<String, Long>> counts = new LinkedHashMap<>();
    private final Map<String, String> settings = new LinkedHashMap<>();
    private final Map<String, Boolean> modesSeen = new HashMap<>();

    WakeStats(String day) {
        if (!WakeStatsLine.validDay(day)) {
            throw new IllegalArgumentException("date refusée");
        }
        this.day = day;
    }

    /** Copie immuable d'un jour : une date et des lignes valides. */
    static final class Snapshot {
        private final String day;
        private final List<WakeStatsLine.Row> rows;

        Snapshot(String day, List<WakeStatsLine.Row> rows) {
            if (!WakeStatsLine.validDay(day)) {
                throw new IllegalArgumentException("date refusée");
            }
            this.day = day;
            this.rows = Collections.unmodifiableList(new ArrayList<>(rows));
        }

        String day() {
            return day;
        }

        List<WakeStatsLine.Row> rows() {
            return rows;
        }

        /** Valeur entière d'une clé d'une ligne ; 0 si la ligne ou la clé manque. */
        long get(String rowId, String key) {
            for (WakeStatsLine.Row row : rows) {
                if (row.id().equals(rowId)) {
                    String v = row.values.get(key);
                    return v == null ? 0L : Long.parseLong(v);
                }
            }
            return 0L;
        }

        /** Valeur textuelle d'une clé (ligne V surtout) ; null si absente. */
        String text(String rowId, String key) {
            for (WakeStatsLine.Row row : rows) {
                if (row.id().equals(rowId)) {
                    return row.values.get(key);
                }
            }
            return null;
        }
    }

    String day() {
        return day;
    }

    /** Jour local d'un instant, « AAAA-MM-JJ » : jamais d'heure. */
    static String dayOf(long epochMs, TimeZone zone) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        format.setTimeZone(zone);
        return format.format(new Date(epochMs));
    }

    /**
     * Jour local gardé en cache avec ses bornes en millisecondes : le fil audio (12,5 blocs par seconde) ne reformate la
     * date que lorsque l'horloge sort du jour connu (minuit, ou horloge réglée). Le fuseau est relu à ce moment seulement.
     */
    static final class DayCache {
        private final java.util.function.Supplier<TimeZone> zones;
        private String day = "";
        private long start = Long.MAX_VALUE;
        private long end = Long.MIN_VALUE;

        DayCache(java.util.function.Supplier<TimeZone> zones) {
            this.zones = zones;
        }

        String dayOf(long epochMs) {
            if (epochMs < start || epochMs >= end) {
                TimeZone zone = zones.get();
                java.util.Calendar cal = java.util.Calendar.getInstance(zone, Locale.ROOT);
                cal.setTimeInMillis(epochMs);
                cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
                cal.set(java.util.Calendar.MINUTE, 0);
                cal.set(java.util.Calendar.SECOND, 0);
                cal.set(java.util.Calendar.MILLISECOND, 0);
                start = cal.getTimeInMillis();
                cal.add(java.util.Calendar.DAY_OF_MONTH, 1);
                end = cal.getTimeInMillis();
                day = WakeStats.dayOf(epochMs, zone);
            }
            return day;
        }

        /** Minuit local du dernier jour rendu (heure du fichier : jamais plus fine que le jour). */
        long startMs() {
            return start;
        }
    }

    /**
     * Jours gardés autour d'aujourd'hui : ni plus de {@code MAX_DAYS} jours en arrière, ni plus d'un jour en avant
     * (horloge fausse avant la synchronisation) ; par date croissante, au plus {@code MAX_DAYS}.
     */
    static List<Snapshot> keepRecent(List<Snapshot> all, String today) {
        java.time.LocalDate now = java.time.LocalDate.parse(today);
        java.time.LocalDate oldest = now.minusDays(WakeStatsLine.MAX_DAYS);
        java.time.LocalDate newest = now.plusDays(1);
        List<Snapshot> kept = new ArrayList<>();
        for (Snapshot s : all) {
            java.time.LocalDate d = java.time.LocalDate.parse(s.day());
            if (!d.isBefore(oldest) && !d.isAfter(newest)) {
                kept.add(s);
            }
        }
        Collections.sort(kept, (a, b) -> a.day().compareTo(b.day()));
        int first = Math.max(0, kept.size() - WakeStatsLine.MAX_DAYS);
        return new ArrayList<>(kept.subList(first, kept.size()));
    }

    /** Classe de niveau d'un pic d'échantillon : calme (moins de 300), moyen (300 à 1999), fort (2000 et plus). */
    static String levelClass(int level) {
        if (level < 300) {
            return "calme";
        }
        return level < 2000 ? "moyen" : "fort";
    }

    boolean isEmpty() {
        return counts.isEmpty() && settings.isEmpty();
    }

    // ---- ligne N : issues de l'étage 2

    void addOk() {
        bump("N", "e1");
        bump("N", "ok");
    }

    /** Refus de l'étage 2 ; {@code firstWord} ne compte que si le nom manque. */
    void addRejected(WakeReject reason, WakeReject.FirstWord firstWord) {
        WakeReject r = reason == null ? WakeReject.other() : reason;
        bump("N", "e1");
        bump("N", "rej");
        bump("R", r.key);
        if (r == WakeReject.NOM_ABSENT) {
            bump("R", "m1_" + (firstWord == null ? WakeReject.FirstWord.INCONNU : firstWord).key);
        }
    }

    /** Exception de l'étage 2 : un refus (rej) compté à part (exc), raison « regle_autre ». */
    void addException() {
        bump("N", "exc");
        addRejected(WakeReject.other(), null);
    }

    /** Sortie sans verdict (micro perdu, arrêt) : e1 compté, ni refus ni acceptation. */
    void addNoVerdict() {
        bump("N", "e1");
        bump("N", "sansverdict");
    }

    /** 1.51 : refus dont la seule cause est le « hey » absent (refusHey). */
    void addHeyRefused() {
        bump("N", "refus_hey");
    }

    /** 1.51 : acceptation en 10 s au plus après un refus par « hey » absent (refusHeyPuisAccepte10s). */
    void addHeyRepeated() {
        bump("N", "refus_hey_puis_ok10");
    }

    /** Un bloc où le score atteint le seuil, le mot d'éveil est permis, mais l'étage 1 reste bloqué. */
    void addBlocked() {
        bump("N", "bloque");
    }

    /** Une fenêtre à niveau 0. */
    void addMuted() {
        bump("N", "muet");
    }

    /** 1.66 : un ordre de silence reconnu dans l'app (nombre seulement, jamais le texte). */
    void addSilence() {
        bump("N", "silence");
    }

    /** 1.66 : parole coupée par le mot d'éveil écouté pendant la parole (nombre seulement). */
    void addBargeCut() {
        bump("N", "coupe_parole");
    }

    /** 1.66 : une coupure suivie d'une commande vide (douteuse : voix de Clovis ou bruit ; nombre seulement). */
    void addBargeDoubt() {
        bump("N", "coupe_douteuse");
    }

    /** Plus haut cran de relèvement vu dans le jour. */
    void noteGuardSteps(int steps) {
        long current = get("N", "garde");
        if (steps > current) {
            put("N", "garde", Math.min(steps, WakeStatsLine.MAX_COUNT));
        }
    }

    /** Compteur des lignes S, A, P (et toute autre clé connue) ; clé inconnue = exception. */
    @Override
    public void count(char line, String key) {
        if (line != 'S' && line != 'A' && line != 'P') {
            throw new IllegalArgumentException("ligne non comptable ici : " + line);
        }
        bump(String.valueOf(line), key);
    }

    // ---- ligne F : maximum d'une fenêtre, par mode et classe de niveau

    /** Vrai si la fenêtre a été comptée ; faux (rien compté) pour un score NaN, un mode ou une valeur hors liste. */
    boolean addWindowMax(String mode, int level, double score) {
        if (Double.isNaN(score) || !WakeStatsLine.MODES.contains(mode)) {
            return false;
        }
        long milli = Math.round(score * 1000.0);
        String key;
        if (milli < 750) {
            key = "lt75";
        } else if (milli >= 950) {
            key = "ge95";
        } else {
            key = Long.toString(milli / 10);
        }
        modesSeen.put(mode, Boolean.TRUE);
        add(rowId('F', Arrays.asList(mode, levelClass(level))), 'F', Arrays.asList(mode, levelClass(level)), key, 1L);
        return true;
    }

    // ---- lignes D et T : histogrammes

    /** Écart du score au seuil du moment, en millièmes, au déclenchement. */
    void addS1Gap(int milli) {
        String key = milli < 10 ? "m0" : milli < 20 ? "m10" : milli < 30 ? "m20" : milli < 40 ? "m30" : "ge40";
        addD("s1", key);
    }

    /** Confiance du nom, dixièmes de 0 à 8, puis « ge85 » dès 0,85. NaN ignorée. */
    void addNameConfidence(double confidence) {
        if (Double.isNaN(confidence)) {
            return;
        }
        long milli = Math.round(confidence * 1000.0);
        addD("c2", milli >= 850 ? "ge85" : Long.toString(Math.max(0L, milli / 100)));
    }

    /** Écart entre la fin du nom et la fin de la fenêtre vérifiée, en centièmes de seconde. */
    void addEndGap(int centiseconds) {
        addD("fin", centiseconds < 10 ? "lt10" : centiseconds < 20 ? "lt20" : centiseconds < 40 ? "lt40" : "ge40");
    }

    /** Durée du vérificateur, en millisecondes. */
    void addVerifyMs(long ms) {
        String key = ms < 50 ? "lt50" : ms < 100 ? "lt100" : ms < 200 ? "lt200" : ms < 400 ? "lt400" : "ge400";
        add(rowId('T', Arrays.asList("verif")), 'T', Arrays.asList("verif"), key, 1L);
    }

    /**
     * 1.57 : score absolu de l'étage 1 dans les cases de l'id {@code sc_*} (voir {@link WakeScoreTally}) ; id hors schéma
     * ou score invalide = exception.
     */
    void addScore(String id, float score) {
        if (!WakeStatsLine.isScoreId(id) || Float.isNaN(score) || score < 0f || score > 1f) {
            throw new IllegalArgumentException("score refusé");
        }
        addD(id, WakeScoreTally.scoreKey(score));
    }

    /** 1.57 : voie du « hey » ({@code voie_ok}, {@code voie_douteux}) ; id ou voie hors schéma = exception. */
    void addPath(String id, String path) {
        if (!WakeStatsLine.isPathId(id)) {
            throw new IllegalArgumentException("voie refusée");
        }
        addD(id, path);
    }

    /** 1.57 : une case d'un id de collecte déjà réduite en clé (relais de {@link WakeScoreTally.Counter}). */
    void addTally(String id, String key) {
        if (!WakeStatsLine.isTallyId(id)) {
            throw new IllegalArgumentException("id de collecte inconnu");
        }
        addD(id, key);
    }

    private void addD(String id, String key) {
        add(rowId('D', Arrays.asList(id)), 'D', Arrays.asList(id), key, 1L);
    }

    // ---- ligne V : réglages et chaîne du micro, dernier état du jour

    /** Valeur de la ligne V ; clé ou valeur hors schéma = exception. */
    void setValue(String key, String value) {
        if (!WakeStatsLine.validValue('V', key, value) || !WakeStatsLine.keys('V', Collections.<String>emptyList())
                .contains(key)) {
            throw new IllegalArgumentException("clé ou valeur refusée pour la ligne V");
        }
        settings.put(key, value);
    }

    void setValues(Map<String, String> values) {
        for (Map.Entry<String, String> e : values.entrySet()) {
            setValue(e.getKey(), e.getValue());
        }
    }

    // ---- instantané, fusion

    Snapshot snapshot() {
        List<WakeStatsLine.Row> rows = new ArrayList<>();
        if (isEmpty()) {
            return new Snapshot(day, rows);
        }
        if (!settings.isEmpty()) {
            Map<String, String> ordered = new LinkedHashMap<>();
            for (String key : WakeStatsLine.keys('V', Collections.<String>emptyList())) {
                if (settings.containsKey(key)) {
                    ordered.put(key, settings.get(key));
                }
            }
            rows.add(new WakeStatsLine.Row('V', Collections.<String>emptyList(), ordered));
        }
        for (String type : TYPES_IN_ORDER) {
            rows.add(countRow(type.charAt(0), Collections.<String>emptyList()));
        }
        for (String mode : WakeStatsLine.MODES) {
            if (modesSeen.containsKey(mode)) {
                for (String level : WakeStatsLine.LEVELS) {
                    rows.add(countRow('F', Arrays.asList(mode, level)));
                }
            }
        }
        for (String id : Arrays.asList("s1", "c2", "fin")) {
            rows.add(countRow('D', Arrays.asList(id)));
        }
        // 1.57 : lignes de collecte écrites seulement quand elles ont une case, et seulement leurs cases non nulles
        // (reprise : avec les 18 cases à zéro un jour doublait de taille et le fichier ne tenait plus 31 jours).
        for (String id : WakeStatsLine.TALLY_IDS) {
            if (counts.containsKey(rowId('D', Arrays.asList(id)))) {
                rows.add(countRow('D', Arrays.asList(id), true));
            }
        }
        rows.add(countRow('T', Arrays.asList("verif")));
        return new Snapshot(day, rows);
    }

    /** Ajoute un instantané du MÊME jour : sommes, sauf « garde » et « raise_max » (maximum) ; V : le dernier gagne. */
    void merge(Snapshot other) {
        if (!day.equals(other.day())) {
            throw new IllegalArgumentException("jours différents");
        }
        for (WakeStatsLine.Row row : other.rows()) {
            if (row.type == 'V') {
                for (Map.Entry<String, String> e : row.values.entrySet()) {
                    String old = settings.get(e.getKey());
                    if (e.getKey().equals("raise_max") && old != null
                            && Long.parseLong(old) > Long.parseLong(e.getValue())) {
                        continue;
                    }
                    settings.put(e.getKey(), e.getValue());
                }
                continue;
            }
            if (row.type == 'F') {
                modesSeen.put(row.positional.get(0), Boolean.TRUE);
            }
            for (Map.Entry<String, String> e : row.values.entrySet()) {
                if (row.type == 'F' && e.getKey().equals("n")) {
                    continue;
                }
                long n = Long.parseLong(e.getValue());
                if (row.type == 'N' && e.getKey().equals("garde")) {
                    noteGuardSteps((int) Math.min(n, Integer.MAX_VALUE));
                } else if (n > 0) {
                    add(row.id(), row.type, row.positional, e.getKey(), n);
                }
            }
        }
    }

    /** Statistiques d'un jour relues d'un instantané. */
    static WakeStats from(Snapshot snapshot) {
        WakeStats stats = new WakeStats(snapshot.day());
        stats.merge(snapshot);
        return stats;
    }

    // ---- interne

    private WakeStatsLine.Row countRow(char type, List<String> positional) {
        return countRow(type, positional, false);
    }

    /** {@code sparse} : seules les cases non nulles sont écrites (ordre des clés gardé) ; la relecture lit un absent comme 0. */
    private WakeStatsLine.Row countRow(char type, List<String> positional, boolean sparse) {
        Map<String, Long> row = counts.get(rowId(type, positional));
        Map<String, String> values = new LinkedHashMap<>();
        long total = 0;
        for (String key : WakeStatsLine.keys(type, positional)) {
            if (type == 'F' && key.equals("n")) {
                continue;
            }
            long v = row == null || !row.containsKey(key) ? 0L : row.get(key);
            total += v;
            if (sparse && v == 0L) {
                continue;
            }
            values.put(key, Long.toString(v));
        }
        if (type == 'F') {
            Map<String, String> withN = new LinkedHashMap<>();
            withN.put("n", Long.toString(Math.min(total, WakeStatsLine.MAX_COUNT)));
            withN.putAll(values);
            values = withN;
        }
        return new WakeStatsLine.Row(type, positional, values);
    }

    private static String rowId(char type, List<String> positional) {
        return type + (positional.isEmpty() ? "" : " " + String.join(" ", positional));
    }

    private long get(String type, String key) {
        Map<String, Long> row = counts.get(type);
        return row == null || !row.containsKey(key) ? 0L : row.get(key);
    }

    private void put(String type, String key, long value) {
        Map<String, Long> row = counts.get(type);
        if (row == null) {
            row = new HashMap<>();
            counts.put(type, row);
        }
        row.put(key, value);
    }

    private void bump(String type, String key) {
        add(type, type.charAt(0), Collections.<String>emptyList(), key, 1L);
    }

    private void add(String id, char type, List<String> positional, String key, long n) {
        List<String> allowed = WakeStatsLine.keys(type, positional);
        if (allowed == null || !allowed.contains(key) || (type == 'F' && key.equals("n"))) {
            throw new IllegalArgumentException("compteur inconnu : " + type + " " + key);
        }
        Map<String, Long> row = counts.get(id);
        if (row == null) {
            row = new HashMap<>();
            counts.put(id, row);
        }
        long current = row.containsKey(key) ? row.get(key) : 0L;
        row.put(key, Math.min(WakeStatsLine.MAX_COUNT, current + n));
    }
}
