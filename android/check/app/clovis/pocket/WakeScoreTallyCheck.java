package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

/**
 * Banc Java pur (1.57) de {@link WakeScoreTally} et de son passage par {@link WakeStats} / {@link WakeStatsLine}
 * (contrat notes internes, § 5.4). usage : WakeScoreTallyCheck
 */
public final class WakeScoreTallyCheck {
    private static final String DAY = "2026-11-29";
    private static int failures;
    private static int total;

    private WakeScoreTallyCheck() {
    }

    /** Double de WakeStats : compte id/clé. */
    private static final class Rec implements WakeScoreTally.Counter {
        final Map<String, Integer> n = new TreeMap<>();

        @Override
        public void count(String id, String key) {
            n.merge(id + "/" + key, 1, Integer::sum);
        }

        int get(String id, String key) {
            Integer v = n.get(id + "/" + key);
            return v == null ? 0 : v;
        }

        int all(String id) {
            int s = 0;
            for (Map.Entry<String, Integer> e : n.entrySet()) {
                if (e.getKey().startsWith(id + "/")) {
                    s += e.getValue();
                }
            }
            return s;
        }
    }

    public static void main(String[] args) {
        keyCases();
        rejectedInputCases();
        acceptCases();
        followCases();
        rejectCases();
        pathCases();
        sumCase();
        roundTripCases();
        System.out.println(failures == 0 ? "WakeScoreTallyCheck OK (" + total + " cas)"
                : "WakeScoreTallyCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static WakeScoreTally tally(Rec r) {
        return new WakeScoreTally(r);
    }

    private static void keyCases() {
        expect("0,8499 lt850", WakeScoreTally.scoreKey(0.8499f).equals("lt850"));
        expect("0,850 k850", WakeScoreTally.scoreKey(0.850f).equals("k850"));
        expect("0,8549 k850", WakeScoreTally.scoreKey(0.8549f).equals("k850"));
        expect("0,855 k855", WakeScoreTally.scoreKey(0.855f).equals("k855"));
        expect("0,861 k860", WakeScoreTally.scoreKey(0.861f).equals("k860"));
        expect("0,872 k870", WakeScoreTally.scoreKey(0.872f).equals("k870"));
        expect("0,9299 k925", WakeScoreTally.scoreKey(0.9299f).equals("k925"));
        expect("0,930 ge930", WakeScoreTally.scoreKey(0.930f).equals("ge930"));
        expect("1,0 ge930", WakeScoreTally.scoreKey(1.0f).equals("ge930"));
        expect("0,0 lt850", WakeScoreTally.scoreKey(0f).equals("lt850"));
        expect("18 clés fermées", WakeScoreTally.scoreKeys().size() == 18);
        boolean every = true;
        for (int m = 0; m <= 1000; m++) {
            every &= WakeScoreTally.scoreKeys().contains(WakeScoreTally.scoreKey(m / 1000f));
        }
        expect("toute valeur de 0 à 1 donne une clé du schéma", every);
    }

    private static void rejectedInputCases() {
        Rec r = new Rec();
        WakeScoreTally t = tally(r);
        t.onVerdict(0, true, true, false, Float.NaN, "appel");
        t.onVerdict(0, true, true, false, -0.1f, "appel");
        t.onVerdict(0, true, false, false, 1.1f, "appel");
        expect("NaN, -0,1, 1,1 : rien compté", r.n.isEmpty());
        t.onVerdict(0, false, true, false, 0.9f, "appel");
        t.onVerdict(0, false, false, false, 0.9f, "appel");
        expect("modèle anglais (cosine faux) : rien compté", r.n.isEmpty());
        t.onCommandSent(10);
        t.onStop(10);
        expect("aucune suite sans réveil compté", r.n.isEmpty());
    }

    private static void acceptCases() {
        Rec r = new Rec();
        WakeScoreTally t = tally(r);
        t.onVerdict(1000, true, true, false, 0.872f, "avance");
        expect("acceptation 0,872 : sc_ok/k870", r.get("sc_ok", "k870") == 1);
        expect("acceptation : voie_ok/avance", r.get("voie_ok", "avance") == 1);
        t.onCommandSent(2000);
        t.onCommandSent(3000);
        expect("commande envoyée une seule fois", r.get("sc_ok_envoye", "k870") == 1);
        t.onVerdict(5000, true, true, false, 0.9f, "bidon");
        expect("voie inconnue : autre", r.get("voie_ok", "autre") == 1);
    }

    private static void followCases() {
        Rec r = new Rec();
        WakeScoreTally t = tally(r);
        t.onVerdict(0, true, true, false, 0.88f, "avale");
        t.onEmptyCommand(1000);
        expect("vide : sc_ok_vide", r.get("sc_ok_vide", "k880") == 1);
        expect("vide : voie_douteux", r.get("voie_douteux", "avale") == 1);
        t.onStop(2000);
        expect("vide puis STOP : voie_douteux une seule fois", r.all("voie_douteux") == 1);
        expect("vide puis STOP : sc_ok_stop compté", r.get("sc_ok_stop", "k880") == 1);

        Rec r2 = new Rec();
        WakeScoreTally t2 = tally(r2);
        t2.onVerdict(0, true, true, false, 0.88f, "appel");
        t2.onStop(10000);
        expect("STOP à 10 000 ms : compté", r2.get("sc_ok_stop", "k880") == 1);
        Rec r3 = new Rec();
        WakeScoreTally t3 = tally(r3);
        t3.onVerdict(0, true, true, false, 0.88f, "appel");
        t3.onStop(10001);
        expect("STOP à 10 001 ms : rien", r3.all("sc_ok_stop") == 0 && r3.all("voie_douteux") == 0);

        Rec r4 = new Rec();
        WakeScoreTally t4 = tally(r4);
        t4.onVerdict(0, true, true, false, 0.88f, "appel");
        t4.onCommandSent(500);
        t4.onStop(900);
        expect("envoyée puis STOP : les deux comptés", r4.all("sc_ok_envoye") == 1 && r4.all("sc_ok_stop") == 1);
        expect("envoyée puis STOP : voie_douteux une fois", r4.all("voie_douteux") == 1);
        t4.onStop(1000);
        expect("second STOP : rien de plus", r4.all("sc_ok_stop") == 1 && r4.all("voie_douteux") == 1);

        Rec r5 = new Rec();
        WakeScoreTally t5 = tally(r5);
        t5.onCommandSent(100);
        t5.onEmptyCommand(100);
        t5.onStop(100);
        expect("sans acceptation en attente (bouton micro) : rien", r5.n.isEmpty());

        Rec r6 = new Rec();
        WakeScoreTally t6 = tally(r6);
        t6.onVerdict(0, true, true, false, 0.88f, "appel");
        t6.onCommandSent(WakeScoreTally.PENDING_MS + 1);
        expect("acceptation trop ancienne : commande non imputée", r6.all("sc_ok_envoye") == 0);
    }

    private static void rejectCases() {
        Rec r = new Rec();
        WakeScoreTally t = tally(r);
        t.onVerdict(0, true, false, true, 0.866f, "autre");
        expect("refus heyRefused : sc_rej/k865", r.get("sc_rej", "k865") == 1);
        expect("refus heyRefused : sc_rej_hey/k865", r.get("sc_rej_hey", "k865") == 1);
        t.onVerdict(9000, true, true, false, 0.9f, "appel");
        expect("refus puis acceptation 9 s après : sc_rej_puis_ok au score du refus",
                r.get("sc_rej_puis_ok", "k865") == 1);

        Rec r2 = new Rec();
        WakeScoreTally t2 = tally(r2);
        t2.onVerdict(0, true, false, false, 0.866f, "autre");
        t2.onVerdict(10500, true, true, false, 0.9f, "appel");
        expect("10,5 s après : rien pour sc_rej_puis_ok", r2.all("sc_rej_puis_ok") == 0);
        expect("refus ordinaire : pas de sc_rej_hey", r2.all("sc_rej_hey") == 0);

        Rec r3 = new Rec();
        WakeScoreTally t3 = tally(r3);
        t3.onVerdict(0, true, false, false, 0.866f, "autre");
        t3.onVerdict(1000, true, false, false, 0.89f, "autre");
        t3.onVerdict(2000, true, true, false, 0.9f, "appel");
        expect("deux refus puis acceptation : seul le dernier, une fois",
                r3.all("sc_rej_puis_ok") == 1 && r3.get("sc_rej_puis_ok", "k890") == 1);
        t3.onVerdict(3000, true, true, false, 0.9f, "appel");
        expect("une acceptation de plus : pas de recompte", r3.all("sc_rej_puis_ok") == 1);
    }

    private static void pathCases() {
        PhraseRule.Report call = new PhraseRule.Report(true, true, true, true, false, true, null, 1, 0.9, 0.5, 0.2,
                null, "ok");
        expect("pathOf : mot d'appel", WakeScoreTally.pathOf(call).equals("appel"));
        HeyCue.Measure lead = new HeyCue.Measure(true, 200, 700, 400, 150);
        PhraseRule.Report r1 = new PhraseRule.Report(true, true, true, true, false, true, lead, 0, 0.9, 0.5, 0.2,
                null, "ok");
        expect("pathOf : règle (i)", WakeScoreTally.pathOf(r1).equals("avance"));
        HeyCue.Measure swallowed = new HeyCue.Measure(true, 20, 700, 600, 0);
        PhraseRule.Report r2 = new PhraseRule.Report(true, true, true, true, false, true, swallowed, 0, 0.9, 0.5, 0.2,
                null, "ok");
        expect("pathOf : règle (ii)", WakeScoreTally.pathOf(r2).equals("avale"));
        PhraseRule.Report r3 = new PhraseRule.Report(true, true, true, true, false, false, HeyCue.Measure.NONE, 0, 0.9,
                0.5, 0.2, null, "hey");
        expect("pathOf : cue non mesurable, hey non entendu", WakeScoreTally.pathOf(r3).equals("autre"));
        expect("pathOf : rapport null", WakeScoreTally.pathOf(null).equals("autre"));
    }

    private static void sumCase() {
        Rec r = new Rec();
        WakeScoreTally t = tally(r);
        Random rnd = new Random(57);
        int verdicts = 0;
        long now = 0;
        for (int i = 0; i < 200; i++) {
            now += 1000 + rnd.nextInt(20000);
            boolean cosine = rnd.nextInt(5) != 0;
            boolean accepted = rnd.nextBoolean();
            float score = 0.8f + rnd.nextFloat() * 0.18f;
            t.onVerdict(now, cosine, accepted, rnd.nextBoolean(), score, "avale");
            if (rnd.nextInt(3) == 0) {
                t.onCommandSent(now + 500);
            }
            if (cosine) {
                verdicts++;
            }
        }
        expect("somme : sc_ok + sc_rej = verdicts cosinus sur 200 tirages", r.all("sc_ok") + r.all("sc_rej") == verdicts);
        expect("somme : voie_ok = sc_ok", r.all("voie_ok") == r.all("sc_ok"));
    }

    private static void roundTripCases() {
        WakeStats s = new WakeStats(DAY);
        s.addScore("sc_ok", 0.872f);
        s.addScore("sc_rej_puis_ok", 0.9f);
        s.addPath("voie_ok", "avale");
        s.addPath("voie_douteux", "appel");
        List<String> ids = new ArrayList<>(WakeStatsLine.TALLY_IDS);
        expect("9 nouveaux ids", ids.size() == 9);
        for (String id : WakeStatsLine.TALLY_IDS) {
            s.addTally(id, WakeStatsLine.isPathId(id) ? "autre" : "lt850");
        }
        String text = WakeStatsLine.render(Arrays.asList(s.snapshot()));
        boolean pattern = true;
        for (String line : text.split("\n")) {
            pattern &= WakeStatsLine.LINE.matcher(line).matches() && !line.contains(":");
        }
        expect("les 9 ids passent le motif LINE, sans heure", pattern && text.contains(" D sc_ok_stop "));
        List<WakeStats.Snapshot> back = WakeStatsLine.parseAll(text);
        expect("aller-retour : 1 jour relu", back.size() == 1);
        WakeStats.Snapshot b = back.get(0);
        expect("aller-retour : sc_ok k870", b.get("D sc_ok", "k870") == 1);
        expect("aller-retour : sc_ok lt850 (ajouté par la boucle)", b.get("D sc_ok", "lt850") == 1);
        expect("aller-retour : voie_ok avale", b.get("D voie_ok", "avale") == 1);
        expect("relecture identique au texte écrit", WakeStatsLine.render(back).equals(text));
        expect("sans collecte : aucune ligne neuve écrite",
                !WakeStatsLine.render(Arrays.asList(emptyWithOk())).contains("sc_"));
        expect("clé inconnue refusée (addPath)", throwsPath(s, "voie_ok", "bidon"));
        expect("id inconnu refusé (addScore)", throwsScore(s, "sc_bidon"));
        expect("id de voie refusé par addScore", throwsScore(s, "voie_ok"));
        expect("ligne relue avec clé inconnue ignorée",
                WakeStatsLine.parseAll(DAY + " D sc_ok k851=1\n").isEmpty());
        expect("ligne relue avec valeur 1 case de voie refusée",
                WakeStatsLine.parseAll(DAY + " D voie_ok k850=1\n").isEmpty());
        WakeStats merged = WakeStats.from(b);
        merged.addScore("sc_ok", 0.872f);
        expect("fusion : les cases se somment", merged.snapshot().get("D sc_ok", "k870") == 2);
    }

    private static WakeStats.Snapshot emptyWithOk() {
        WakeStats s = new WakeStats(DAY);
        s.addOk();
        return s.snapshot();
    }

    private static boolean throwsPath(WakeStats s, String id, String path) {
        try {
            s.addPath(id, path);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static boolean throwsScore(WakeStats s, String id) {
        try {
            s.addScore(id, 0.9f);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }
}
