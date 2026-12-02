package app.clovis.pocket;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * Banc Java pur (1.43) de {@link WakeStats} : bornes des cases, classes de niveau, fusion, e1 = rej + ok + sansverdict,
 * changement de jour, 31 jours, 64 Kio avec tous les compteurs à 9 chiffres. usage : WakeStatsCheck
 */
public final class WakeStatsCheck {
    private static final String DAY = "2026-11-24";
    private static int failures;
    private static int total;

    private WakeStatsCheck() {
    }

    public static void main(String[] args) {
        binCases();
        levelCases();
        outcomeInvariantCases();
        histogramCases();
        mergeCases();
        dayCases();
        boundCases();
        tallyKeeps31Days();
        refusalCases();
        dayCacheCases();
        keepRecentCases();
        System.out.println(failures == 0 ? "WakeStatsCheck OK (" + total + " cas)"
                : "WakeStatsCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static long f(WakeStats s, String mode, String level, String key) {
        return s.snapshot().get("F " + mode + " " + level, key);
    }

    private static void binCases() {
        WakeStats s = new WakeStats(DAY);
        expect("0,749 compté", s.addWindowMax("continuous", 0, 0.749));
        expect("0,75 compté", s.addWindowMax("continuous", 0, 0.75));
        expect("0,7599 compté", s.addWindowMax("continuous", 0, 0.759));
        expect("0,949 compté", s.addWindowMax("continuous", 0, 0.949));
        expect("0,95 compté", s.addWindowMax("continuous", 0, 0.95));
        expect("0,95f (flottant) compté", s.addWindowMax("continuous", 0, (double) 0.95f));
        expect("1,0 compté", s.addWindowMax("continuous", 0, 1.0));
        expect("-0,3 compté", s.addWindowMax("continuous", 0, -0.3));
        expect("NaN NON compté", !s.addWindowMax("continuous", 0, Double.NaN));
        expect("mode inconnu NON compté", !s.addWindowMax("salon", 0, 0.8));
        expect("mode null NON compté", !s.addWindowMax(null, 0, 0.8));
        expect("0,749 -> lt75 (2 avec -0,3)", f(s, "continuous", "calme", "lt75") == 2);
        expect("0,75 et 0,759 -> 75", f(s, "continuous", "calme", "75") == 2);
        expect("0,949 -> 94", f(s, "continuous", "calme", "94") == 1);
        expect("0,95 -> ge95 (3 avec 0,95f et 1,0)", f(s, "continuous", "calme", "ge95") == 3);
        expect("n = nombre de fenêtres comptées (8)", f(s, "continuous", "calme", "n") == 8);
        expect("aucun mode vu = aucune ligne F de ce mode", s.snapshot().get("F conditional calme", "n") == 0);
        expect("une seule famille de modes écrite : 3 niveaux", countRows(s, 'F') == 3);
        WakeStats two = new WakeStats(DAY);
        two.addWindowMax("continuous", 100, 0.8);
        two.addWindowMax("on_demand", 5000, 0.8);
        expect("deux modes vus : 6 lignes F", countRows(two, 'F') == 6);
        expect("on_demand fort compté", f(two, "on_demand", "fort", "80") == 1);
    }

    private static int countRows(WakeStats s, char type) {
        int n = 0;
        for (WakeStatsLine.Row r : s.snapshot().rows()) {
            n += r.type == type ? 1 : 0;
        }
        return n;
    }

    private static void levelCases() {
        expect("299 -> calme", "calme".equals(WakeStats.levelClass(299)));
        expect("300 -> moyen", "moyen".equals(WakeStats.levelClass(300)));
        expect("1999 -> moyen", "moyen".equals(WakeStats.levelClass(1999)));
        expect("2000 -> fort", "fort".equals(WakeStats.levelClass(2000)));
        expect("0 -> calme", "calme".equals(WakeStats.levelClass(0)));
        expect("32767 -> fort", "fort".equals(WakeStats.levelClass(32767)));
        WakeStats s = new WakeStats(DAY);
        s.addWindowMax("continuous", 299, 0.8);
        s.addWindowMax("continuous", 300, 0.8);
        s.addWindowMax("continuous", 1999, 0.8);
        s.addWindowMax("continuous", 2000, 0.8);
        expect("niveaux 299 / 300+1999 / 2000 rangés", f(s, "continuous", "calme", "n") == 1
                && f(s, "continuous", "moyen", "n") == 2 && f(s, "continuous", "fort", "n") == 1);
    }

    private static void outcomeInvariantCases() {
        WakeStats s = new WakeStats(DAY);
        s.addOk();
        s.addOk();
        s.addRejected(WakeReject.CONF, null);
        s.addRejected(WakeReject.NOM_ABSENT, WakeReject.FirstWord.HEY);
        s.addRejected(WakeReject.NOM_ABSENT, WakeReject.FirstWord.LEURRE);
        s.addRejected(WakeReject.NOM_ABSENT, null);
        s.addNoVerdict();
        s.addException();
        s.addBlocked();
        s.addMuted();
        s.addSilence();
        s.addSilence();
        s.addBargeCut();
        s.addBargeCut();
        s.addBargeCut();
        s.addBargeDoubt();
        s.noteGuardSteps(3);
        s.noteGuardSteps(1);
        WakeStats.Snapshot snap = s.snapshot();
        long e1 = snap.get("N", "e1");
        long rej = snap.get("N", "rej");
        long ok = snap.get("N", "ok");
        long none = snap.get("N", "sansverdict");
        expect("e1 = rej + ok + sansverdict (8 = 5 + 2 + 1)", e1 == rej + ok + none && e1 == 8 && rej == 5);
        expect("exception : comptée dans rej ET dans exc", snap.get("N", "exc") == 1);
        long rSum = 0;
        for (String k : Arrays.asList("rien", "nom_absent", "place", "conf", "calme", "tot", "regle_autre")) {
            rSum += snap.get("R", k);
        }
        expect("somme des raisons R = rej", rSum == rej);
        expect("exception rangée en regle_autre", snap.get("R", "regle_autre") == 1);
        expect("m1_* sommés = nom_absent (3)", snap.get("R", "m1_hey") + snap.get("R", "m1_leurre")
                + snap.get("R", "m1_inconnu") == snap.get("R", "nom_absent") && snap.get("R", "m1_inconnu") == 1);
        expect("m1 ignoré hors nom absent", noM1Outside());
        expect("garde = maximum (3)", snap.get("N", "garde") == 3);
        expect("bloque et muet comptés", snap.get("N", "bloque") == 1 && snap.get("N", "muet") == 1);
        expect("ordres de silence comptés (1.66, nombre seul)", snap.get("N", "silence") == 2);
        expect("coupe-parole comptées (1.66, nombres seuls)", snap.get("N", "coupe_parole") == 3 && snap.get("N", "coupe_douteuse") == 1);
        expect("raison null = regle_autre", nullReason());
    }

    private static boolean noM1Outside() {
        WakeStats s = new WakeStats(DAY);
        s.addRejected(WakeReject.CONF, WakeReject.FirstWord.HEY);
        WakeStats.Snapshot snap = s.snapshot();
        return snap.get("R", "m1_hey") == 0 && snap.get("R", "conf") == 1;
    }

    private static boolean nullReason() {
        WakeStats s = new WakeStats(DAY);
        s.addRejected(null, null);
        return s.snapshot().get("R", "regle_autre") == 1;
    }

    private static void histogramCases() {
        WakeStats s = new WakeStats(DAY);
        for (int milli : new int[] {-5, 0, 9, 10, 19, 20, 29, 30, 39, 40, 500}) {
            s.addS1Gap(milli);
        }
        WakeStats.Snapshot a = s.snapshot();
        expect("D s1 : (-5,0,9) m0=3, (10,19) m10=2, (20,29) m20=2, (30,39) m30=2, (40,500) ge40=2",
                a.get("D s1", "m0") == 3 && a.get("D s1", "m10") == 2 && a.get("D s1", "m20") == 2
                        && a.get("D s1", "m30") == 2 && a.get("D s1", "ge40") == 2);
        WakeStats c = new WakeStats(DAY);
        for (double conf : new double[] {0.0, 0.099, 0.1, 0.849, 0.85, 1.0, Double.NaN, -1.0}) {
            c.addNameConfidence(conf);
        }
        WakeStats.Snapshot b = c.snapshot();
        expect("D c2 : 0 -> 0 et -1 -> 0 et 0,099 -> 0 (3)", b.get("D c2", "0") == 3);
        expect("D c2 : 0,1 -> 1 ; 0,849 -> 8", b.get("D c2", "1") == 1 && b.get("D c2", "8") == 1);
        expect("D c2 : 0,85 et 1,0 -> ge85 ; NaN ignorée", b.get("D c2", "ge85") == 2);
        WakeStats e = new WakeStats(DAY);
        for (int centis : new int[] {-1, 9, 10, 19, 20, 39, 40, 900}) {
            e.addEndGap(centis);
        }
        WakeStats.Snapshot d = e.snapshot();
        expect("D fin : lt10=2, lt20=2, lt40=2, ge40=2", d.get("D fin", "lt10") == 2 && d.get("D fin", "lt20") == 2
                && d.get("D fin", "lt40") == 2 && d.get("D fin", "ge40") == 2);
        WakeStats t = new WakeStats(DAY);
        for (long ms : new long[] {0, 49, 50, 99, 100, 199, 200, 399, 400, 9000}) {
            t.addVerifyMs(ms);
        }
        WakeStats.Snapshot tt = t.snapshot();
        expect("T verif : 2 par case", tt.get("T verif", "lt50") == 2 && tt.get("T verif", "lt100") == 2
                && tt.get("T verif", "lt200") == 2 && tt.get("T verif", "lt400") == 2 && tt.get("T verif", "ge400") == 2);
    }

    private static void mergeCases() {
        WakeStats a = new WakeStats(DAY);
        a.addOk();
        a.addRejected(WakeReject.CONF, null);
        a.noteGuardSteps(2);
        a.addWindowMax("continuous", 0, 0.8);
        a.setValue("raise_max", "4");
        a.setValue("src", "vr");
        a.count('S', "rej_iso");
        WakeStats b = new WakeStats(DAY);
        b.addOk();
        b.addRejected(WakeReject.TOT, null);
        b.noteGuardSteps(5);
        b.addWindowMax("continuous", 0, 0.8);
        b.addWindowMax("on_demand", 0, 0.8);
        b.setValue("raise_max", "1");
        b.setValue("src", "mic");
        b.count('S', "rej_iso");
        a.merge(b.snapshot());
        WakeStats.Snapshot m = a.snapshot();
        expect("fusion : e1 sommé (4)", m.get("N", "e1") == 4 && m.get("N", "ok") == 2 && m.get("N", "rej") == 2);
        expect("fusion : e1 = rej + ok + sansverdict", m.get("N", "e1") == m.get("N", "rej") + m.get("N", "ok")
                + m.get("N", "sansverdict"));
        expect("fusion : garde = maximum (5)", m.get("N", "garde") == 5);
        expect("fusion : raise_max = maximum (4)", "4".equals(m.text("V", "raise_max")));
        expect("fusion : V, le dernier gagne (mic)", "mic".equals(m.text("V", "src")));
        expect("fusion : S sommé", m.get("S", "rej_iso") == 2);
        expect("fusion : F sommé, n recalculé (2) et mode ajouté", m.get("F continuous calme", "n") == 2
                && m.get("F on_demand calme", "n") == 1);
        boolean threw = false;
        try {
            a.merge(new WakeStats("2026-11-25").snapshot());
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        expect("fusion de deux jours différents refusée", threw);
        WakeStats copy = WakeStats.from(m);
        expect("from(snapshot) refait le même instantané", WakeStatsLine.render(Arrays.asList(copy.snapshot()))
                .equals(WakeStatsLine.render(Arrays.asList(m))));
        expect("jour vide : aucune ligne", new WakeStats(DAY).snapshot().rows().isEmpty()
                && new WakeStats(DAY).isEmpty());
    }

    private static void dayCases() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        TimeZone brussels = TimeZone.getTimeZone("Europe/Brussels");
        long before = Instant.parse("2026-11-23T23:59:30Z").toEpochMilli();
        long after = before + 60000;
        expect("23:59:30Z et 00:00:30Z : deux jours en UTC",
                WakeStats.dayOf(before, utc).equals("2026-11-23") && WakeStats.dayOf(after, utc).equals("2026-11-24"));
        expect("même instants à Bruxelles (UTC+1) : jour local", WakeStats.dayOf(before, brussels).equals("2026-11-24")
                && WakeStats.dayOf(after, brussels).equals("2026-11-24"));
        expect("le jour n'a aucune heure", !WakeStats.dayOf(before, utc).contains(":"));
        WakeStats d1 = new WakeStats(WakeStats.dayOf(before, utc));
        WakeStats d2 = new WakeStats(WakeStats.dayOf(after, utc));
        d1.addOk();
        d2.addOk();
        d2.addOk();
        String text = WakeStatsLine.render(Arrays.asList(d2.snapshot(), d1.snapshot()));
        expect("changement de jour : deux groupes de lignes, dans l'ordre des dates",
                text.indexOf("2026-11-23 N") >= 0 && text.indexOf("2026-11-23 N") < text.indexOf("2026-11-24 N"));
        expect("chaque événement compte pour son jour", d1.snapshot().get("N", "e1") == 1
                && d2.snapshot().get("N", "e1") == 2);
        boolean threw = false;
        try {
            new WakeStats("2026-13-01");
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        expect("mois 13 refusé", threw);
        threw = false;
        try {
            new WakeStats("2026-11-24 12:00");
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        expect("jour avec une heure refusé", threw);
    }

    private static WakeStats.Snapshot fullSnapshot(String day, String value) {
        List<WakeStatsLine.Row> rows = new ArrayList<>();
        List<String> none = Collections.<String>emptyList();
        for (char type : new char[] {'N', 'R', 'S', 'A', 'P'}) {
            rows.add(new WakeStatsLine.Row(type, none, all(WakeStatsLine.keys(type, none), value)));
        }
        for (String mode : WakeStatsLine.MODES) {
            for (String level : WakeStatsLine.LEVELS) {
                List<String> pos = Arrays.asList(mode, level);
                rows.add(new WakeStatsLine.Row('F', pos, all(WakeStatsLine.keys('F', pos), value)));
            }
        }
        for (String id : Arrays.asList("s1", "c2", "fin")) {
            List<String> pos = Arrays.asList(id);
            rows.add(new WakeStatsLine.Row('D', pos, all(WakeStatsLine.keys('D', pos), value)));
        }
        List<String> verif = Arrays.asList("verif");
        rows.add(new WakeStatsLine.Row('T', verif, all(WakeStatsLine.keys('T', verif), value)));
        return new WakeStats.Snapshot(day, rows);
    }

    private static Map<String, String> all(List<String> keys, String value) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : keys) {
            out.put(key, value);
        }
        return out;
    }

    private static void boundCases() {
        List<WakeStats.Snapshot> forty = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            forty.add(snapshotOf(LocalDate.of(2026, 10, 1).plusDays(i).toString(), i + 1));
        }
        String text = WakeStatsLine.render(forty);
        Map<String, Boolean> days = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            days.put(line.substring(0, 10), Boolean.TRUE);
        }
        expect("40 jours en entrée : 31 au plus en sortie", days.size() == 31);
        expect("le plus vieux jour sort d'abord (2026-10-01 absent, le dernier présent)",
                !days.containsKey("2026-10-01") && days.containsKey("2026-11-09"));
        expect("petit jour : sous 64 Kio", text.getBytes(StandardCharsets.UTF_8).length < WakeStatsLine.MAX_BYTES);

        List<WakeStats.Snapshot> big = new ArrayList<>();
        for (int i = 1; i <= 31; i++) {
            big.add(fullSnapshot(String.format("2026-10-%02d", i), "999999999"));
        }
        String bigText = WakeStatsLine.render(big);
        int bytes = bigText.getBytes(StandardCharsets.UTF_8).length;
        Map<String, Boolean> bigDays = new LinkedHashMap<>();
        for (String line : bigText.split("\n")) {
            bigDays.put(line.substring(0, 10), Boolean.TRUE);
        }
        expect("31 jours à 9 chiffres partout : " + bytes + " octets <= 65536", bytes <= WakeStatsLine.MAX_BYTES);
        expect("31 jours à 9 chiffres : des jours retirés (" + bigDays.size() + " restent)", bigDays.size() < 31
                && bigDays.size() > 0);
        expect("le jour le plus récent est gardé, le plus vieux retiré", bigDays.containsKey("2026-10-31")
                && !bigDays.containsKey("2026-10-01"));
        expect("texte entièrement relisible", WakeStatsLine.parseAll(bigText).size() == bigDays.size());

        WakeStats sat = WakeStats.from(fullSnapshot(DAY, "999999999"));
        sat.merge(fullSnapshot(DAY, "999999999"));
        sat.addOk();
        expect("compteur plafonné à 999 999 999", sat.snapshot().get("N", "ok") == 999_999_999L
                && sat.snapshot().get("N", "e1") == 999_999_999L);
        expect("n plafonné aussi", sat.snapshot().get("F continuous calme", "n") == 999_999_999L);
        expect("même jour deux fois dans render : un seul gardé", WakeStatsLine.render(Arrays.asList(
                fullSnapshot(DAY, "1"), fullSnapshot(DAY, "2"))).split("2026-11-24 N").length == 2);
    }

    /** 1.57, reprise D1 : un jour typique AVEC les lignes de collecte tient 31 jours sous 64 Kio, sans case à zéro. */
    private static void tallyKeeps31Days() {
        List<WakeStats.Snapshot> month = new ArrayList<>();
        for (int i = 1; i <= 31; i++) {
            month.add(typicalDayWithTally(String.format("2026-10-%02d", i)));
        }
        String text = WakeStatsLine.render(month);
        int bytes = text.getBytes(StandardCharsets.UTF_8).length;
        Map<String, Boolean> days = new LinkedHashMap<>();
        boolean zeroInTally = false;
        int tallyLines = 0;
        for (String line : text.split("\n")) {
            days.put(line.substring(0, 10), Boolean.TRUE);
            for (String id : WakeStatsLine.TALLY_IDS) {
                if (line.contains(" D " + id + " ") || line.endsWith(" D " + id)) {
                    tallyLines++;
                    zeroInTally |= line.contains("=0 ") || line.endsWith("=0");
                }
            }
        }
        expect("D1 : jour typique + collecte, 31 jours gardés (" + days.size() + ", " + bytes + " octets)",
                days.size() == 31 && bytes <= WakeStatsLine.MAX_BYTES);
        expect("D1 : 31 jours x 9 lignes de collecte écrites (" + tallyLines + ")", tallyLines == 31 * 9);
        expect("D1 : aucune case à zéro dans les lignes de collecte", !zeroInTally);
        List<WakeStats.Snapshot> back = WakeStatsLine.parseAll(text);
        expect("D1 : relu en entier, puis réécrit à l'identique", back.size() == 31
                && WakeStatsLine.render(back).equals(text));
        WakeStats merged = new WakeStats("2026-10-31");
        merged.merge(back.get(30));
        List<String> k = WakeStatsLine.keys('D', Arrays.asList("sc_ok"));
        expect("D1 : cases écrites relues (12 et 1), case absente lue 0",
                merged.snapshot().get("D sc_ok", k.get(0)) == 12L && merged.snapshot().get("D sc_ok", k.get(1)) == 1L
                        && merged.snapshot().get("D sc_ok", k.get(5)) == 0L);
    }

    private static WakeStats.Snapshot typicalDayWithTally(String day) {
        List<WakeStatsLine.Row> rows = new ArrayList<>();
        for (WakeStatsLine.Row row : fullSnapshot(day, "1").rows()) {
            if (row.type == 'F' && !row.positional.get(0).equals("continuous")) {
                continue;
            }
            rows.add(row);
        }
        WakeStats s = WakeStats.from(new WakeStats.Snapshot(day, rows));
        for (String id : WakeStatsLine.TALLY_IDS) {
            List<String> keys = WakeStatsLine.keys('D', Arrays.asList(id));
            for (int n = 0; n < 12; n++) {
                s.addTally(id, keys.get(0));
            }
            s.addTally(id, keys.get(1));
            s.addTally(id, keys.get(2));
        }
        return s.snapshot();
    }

    private static WakeStats.Snapshot snapshotOf(String day, int events) {
        WakeStats s = new WakeStats(day);
        for (int i = 0; i < events; i++) {
            s.addOk();
        }
        return s.snapshot();
    }

    private static void refusalCases() {
        expect("clé N inconnue refusée", throwsOn(() -> new WakeStats(DAY).count('N', "e1")));
        expect("clé S inconnue refusée", throwsOn(() -> new WakeStats(DAY).count('S', "bonjour")));
        expect("ligne V non comptable refusée", throwsOn(() -> new WakeStats(DAY).count('V', "v")));
        expect("src=bonjour refusé", throwsOn(() -> new WakeStats(DAY).setValue("src", "bonjour")));
        expect("clé V inconnue refusée", throwsOn(() -> new WakeStats(DAY).setValue("appareil", "pixel")));
        expect("valeur négative refusée", throwsOn(() -> new WakeStats(DAY).setValue("sens", "-1")));
        expect("valeur à 10 chiffres refusée", throwsOn(() -> new WakeStats(DAY).setValue("seuil", "1000000000")));
        expect("valeur vide refusée", throwsOn(() -> new WakeStats(DAY).setValue("seuil", "")));
        expect("valeur valide acceptée", !throwsOn(() -> new WakeStats(DAY).setValue("seuil", "861")));
        WakeStats s = new WakeStats(DAY);
        s.addOk();
        for (String line : WakeStatsLine.render(Arrays.asList(s.snapshot())).split("\n")) {
            expect("ligne sans heure ni majuscule : " + line, !line.contains(":") && WakeStatsLine.LINE.matcher(line)
                    .matches());
        }
    }

    /** Cache du jour : même résultat que dayOf, changement de jour vu à la seconde près, une seule mise en forme par jour. */
    private static void dayCacheCases() {
        final TimeZone zone = TimeZone.getTimeZone("Europe/Brussels");
        final int[] zoneReads = {0};
        WakeStats.DayCache cache = new WakeStats.DayCache(() -> {
            zoneReads[0]++;
            return zone;
        });
        long before = java.time.ZonedDateTime.of(2026, 11, 23, 23, 59, 59, 0, zone.toZoneId()).toInstant().toEpochMilli();
        long after = before + 1000;
        expect("cache : jour avant minuit", cache.dayOf(before).equals("2026-11-23"));
        expect("cache : même jour relu sans relire le fuseau", cache.dayOf(before - 5000).equals("2026-11-23")
                && cache.dayOf(before).equals("2026-11-23") && zoneReads[0] == 1);
        expect("cache : minuit franchi à 00:00:00", cache.dayOf(after).equals("2026-11-24"));
        expect("cache : minuit local, pas minuit UTC", cache.startMs() == after);
        expect("cache : horloge qui recule revue", cache.dayOf(before).equals("2026-11-23"));
        expect("cache : égal à dayOf", cache.dayOf(after + 3_600_000L).equals(WakeStats.dayOf(after + 3_600_000L, zone)));
    }

    /** Jours gardés : ni futur lointain, ni plus de 31 jours en arrière, au plus 31, ordre croissant. */
    private static void keepRecentCases() {
        List<WakeStats.Snapshot> all = Arrays.asList(snapshotOf("2099-01-01", 1), snapshotOf("2026-11-25", 1),
                snapshotOf("2026-11-20", 1), snapshotOf("2026-10-23", 1), snapshotOf("2026-10-22", 1),
                snapshotOf("1970-01-01", 1));
        List<WakeStats.Snapshot> kept = WakeStats.keepRecent(all, "2026-11-23");
        expect("jour de 2099 écarté", kept.stream().noneMatch(s -> s.day().equals("2099-01-01")));
        expect("1970 écarté", kept.stream().noneMatch(s -> s.day().equals("1970-01-01")));
        expect("après-demain écarté", kept.stream().noneMatch(s -> s.day().equals("2026-11-25")));
        expect("il y a 31 jours gardé, 32 écarté", kept.stream().anyMatch(s -> s.day().equals("2026-10-23"))
                && kept.stream().noneMatch(s -> s.day().equals("2026-10-22")));
        expect("ordre croissant", kept.get(0).day().equals("2026-10-23") && kept.get(kept.size() - 1).day().equals("2026-11-20"));
        List<WakeStats.Snapshot> many = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            many.add(snapshotOf(java.time.LocalDate.of(2026, 11, 23).minusDays(i % 31).toString(), 1));
        }
        expect("au plus 31 jours", WakeStats.keepRecent(many, "2026-11-23").size() <= WakeStatsLine.MAX_DAYS);
        expect("demain (+1) gardé", WakeStats.keepRecent(Arrays.asList(snapshotOf("2026-11-24", 1)), "2026-11-23").size() == 1);
        expect("après-demain (+2) écarté", WakeStats.keepRecent(Arrays.asList(snapshotOf("2026-11-25", 1)), "2026-11-23").isEmpty());
    }

    private static boolean throwsOn(Runnable r) {
        try {
            r.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }
}
