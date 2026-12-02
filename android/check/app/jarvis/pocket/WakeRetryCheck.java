package app.jarvis.pocket;

import java.util.HashMap;
import java.util.Map;

/**
 * Banc Java pur (1.43) de {@link WakeRetry} : horloge en entrée, refus isolé ou en rafale, refus puis acceptation ou
 * geste, STOP après un réveil, épisodes « presque ». Les limites sont testées des deux côtés (5,9 s / 6,1 s ; 29 s /
 * 31 s ; 9 s / 11 s ; niveau 299 / 300). usage : WakeRetryCheck
 */
public final class WakeRetryCheck {
    private static final float THRESHOLD = 0.861f;
    private static int failures;
    private static int total;

    private WakeRetryCheck() {
    }

    /** Double du banc : compte chaque (ligne, clé) et refuse comme WakeStats toute clé inconnue. */
    private static final class Tally implements WakeRetry.Counter {
        final Map<String, Integer> counts = new HashMap<>();
        final WakeStats checker = new WakeStats("2026-11-24");

        @Override
        public void count(char line, String key) {
            checker.count(line, key);
            counts.merge(line + " " + key, 1, Integer::sum);
        }

        int get(char line, String key) {
            Integer n = counts.get(line + " " + key);
            return n == null ? 0 : n;
        }
    }

    public static void main(String[] args) {
        followCases();
        burstCases();
        classificationCases();
        gestureCases();
        stopCases();
        episodeCases();
        resetAndClockCases();
        consistencyCases();
        System.out.println(failures == 0 ? "WakeRetryCheck OK (" + total + " cas)"
                : "WakeRetryCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static void followCases() {
        for (long gap : new long[] {5900, 6000, 6100}) {
            Tally t = new Tally();
            WakeRetry r = new WakeRetry(t);
            r.onRejected(0, WakeReject.CONF, 100);
            r.onAccepted(gap, 100);
            boolean inside = gap <= 6000;
            expect("refus puis acceptation à " + gap + " ms : rej_puis_ok " + (inside ? "1" : "0"),
                    t.get('S', "rej_puis_ok") == (inside ? 1 : 0));
            expect("refus puis acceptation à " + gap + " ms : isolé " + (inside ? "1" : "0"),
                    t.get('S', "rej_iso") == (inside ? 1 : 0) && t.get('S', "rej_rafale") == 0);
        }
        Tally t = new Tally();
        WakeRetry r = new WakeRetry(t);
        r.onRejected(0, WakeReject.CONF, 100);
        r.onRejected(5900, WakeReject.CONF, 100);
        expect("refus puis refus à 5,9 s : le premier est isolé, aucun rej_puis_ok", t.get('S', "rej_iso") == 1
                && t.get('S', "rej_puis_ok") == 0);
        Tally late = new Tally();
        WakeRetry rl = new WakeRetry(late);
        rl.onRejected(0, WakeReject.CONF, 100);
        rl.onRejected(6100, WakeReject.CONF, 100);
        expect("refus puis refus à 6,1 s : rien de classé", late.get('S', "rej_iso") == 0
                && late.get('S', "rej_rafale") == 0);
        Tally one = new Tally();
        WakeRetry ro = new WakeRetry(one);
        ro.onAccepted(0, 100);
        ro.onAccepted(1000, 100);
        expect("acceptation seule : aucun compte S", one.counts.keySet().stream().noneMatch(k -> k.startsWith("S ")));
    }

    private static void burstCases() {
        for (long gap : new long[] {29000, 30000, 31000}) {
            Tally t = new Tally();
            WakeRetry r = new WakeRetry(t);
            r.onRejected(0, WakeReject.CONF, 100);
            r.onRejected(gap, WakeReject.CONF, 100);
            r.onRejected(gap + 1000, WakeReject.CONF, 100);
            boolean burst = gap <= 30000;
            expect("2e refus à " + gap + " ms du 1er, suivi à 1 s : " + (burst ? "rafale" : "isolé"),
                    burst ? t.get('S', "rej_rafale") == 1 && t.get('S', "rej_iso") == 0
                            : t.get('S', "rej_rafale") == 0 && t.get('S', "rej_iso") == 1);
        }
        Tally chain = new Tally();
        WakeRetry r = new WakeRetry(chain);
        for (int i = 0; i < 5; i++) {
            r.onRejected(i * 2000L, WakeReject.NOM_ABSENT, 100);
        }
        expect("5 refus à 2 s : le 1er isolé, les 3 suivants (suivis) en rafale, le dernier non classé",
                chain.get('S', "rej_iso") == 1 && chain.get('S', "rej_rafale") == 3);
        Tally old = new Tally();
        WakeRetry ro = new WakeRetry(old);
        ro.onRejected(0, WakeReject.CONF, 100);
        ro.onRejected(35000, WakeReject.CONF, 100);
        ro.onRejected(36000, WakeReject.CONF, 100);
        expect("refus ancien de 35 s : le suivant reste isolé", old.get('S', "rej_iso") == 1
                && old.get('S', "rej_rafale") == 0);
    }

    private static void classificationCases() {
        int[] levels = {299, 300, 1999, 2000};
        String[] classes = {"calme", "moyen", "moyen", "fort"};
        for (int i = 0; i < levels.length; i++) {
            Tally t = new Tally();
            WakeRetry r = new WakeRetry(t);
            r.onRejected(0, WakeReject.CONF, levels[i]);
            r.onAccepted(1000, 0);
            expect("niveau " + levels[i] + " au refus -> rej_iso_" + classes[i], t.get('S', "rej_iso_" + classes[i]) == 1
                    && t.get('S', "rej_iso") == 1);
        }
        for (WakeReject reason : WakeReject.values()) {
            Tally t = new Tally();
            WakeRetry r = new WakeRetry(t);
            r.onRejected(0, reason, 100);
            r.onRejected(1000, WakeReject.CONF, 100);
            expect("raison " + reason.key + " -> iso_" + reason.key, t.get('S', "iso_" + reason.key) == 1);
        }
        Tally nul = new Tally();
        WakeRetry r = new WakeRetry(nul);
        r.onRejected(0, null, 100);
        r.onRejected(500, WakeReject.CONF, 100);
        expect("raison null -> iso_regle_autre", nul.get('S', "iso_regle_autre") == 1);
    }

    private static void gestureCases() {
        for (long gap : new long[] {29000, 30000, 31000}) {
            Tally t = new Tally();
            WakeRetry r = new WakeRetry(t);
            r.onRejected(0, WakeReject.CONF, 100);
            r.onMicGesture(gap);
            r.onMicGesture(gap + 100);
            expect("geste à " + gap + " ms du refus : rej_geste " + (gap <= 30000 ? "1 (une fois)" : "0"),
                    t.get('S', "rej_geste") == (gap <= 30000 ? 1 : 0));
        }
        Tally t = new Tally();
        WakeRetry r = new WakeRetry(t);
        r.onMicGesture(1000);
        expect("geste sans refus : rien", t.counts.isEmpty());
        r.onAccepted(2000, 100);
        r.onMicGesture(3000);
        expect("geste après une acceptation seule : pas de rej_geste", t.get('S', "rej_geste") == 0);
    }

    private static void stopCases() {
        for (long gap : new long[] {9000, 10000, 11000}) {
            Tally t = new Tally();
            WakeRetry r = new WakeRetry(t);
            r.onAccepted(0, 100);
            r.onStopGesture(gap);
            r.onStopGesture(gap + 10);
            expect("STOP à " + gap + " ms de l'acceptation : ok_stop " + (gap <= 10000 ? "1 (une fois)" : "0"),
                    t.get('A', "ok_stop") == (gap <= 10000 ? 1 : 0));
        }
        int[] levels = {1999, 2000};
        for (int level : levels) {
            Tally t = new Tally();
            new WakeRetry(t).onAccepted(0, level);
            expect("acceptation à niveau " + level + " : ok_fort " + (level >= 2000 ? 1 : 0),
                    t.get('A', "ok_fort") == (level >= 2000 ? 1 : 0));
        }
        Tally v = new Tally();
        new WakeRetry(v).onEmptyCommand();
        expect("commande vide : ok_vide", v.get('A', "ok_vide") == 1);
        Tally none = new Tally();
        WakeRetry r = new WakeRetry(none);
        r.onRejected(0, WakeReject.CONF, 100);
        r.onStopGesture(1000);
        expect("STOP après un REFUS : pas d'ok_stop", none.get('A', "ok_stop") == 0);
    }

    private static void episodeCases() {
        Tally t = new Tally();
        WakeRetry r = new WakeRetry(t);
        r.onBlock(0, 0.850f, THRESHOLD, 300);
        expect("épisode en cours : pas encore compté", t.get('P', "presque") == 0);
        r.onBlock(80, 0.700f, THRESHOLD, 300);
        expect("épisode fermé : presque = 1", t.get('P', "presque") == 1);
        Tally low = new Tally();
        WakeRetry rl = new WakeRetry(low);
        rl.onBlock(0, 0.850f, THRESHOLD, 299);
        rl.onBlock(80, 0.700f, THRESHOLD, 299);
        expect("niveau 299 : aucun épisode", low.get('P', "presque") == 0);
        Tally edge = new Tally();
        WakeRetry re = new WakeRetry(edge);
        re.onBlock(0, 0.840f, THRESHOLD, 300);
        re.onBlock(80, 0.700f, THRESHOLD, 300);
        expect("score 0,840 (sous seuil - 0,02 = 0,841) : aucun épisode", edge.get('P', "presque") == 0);
        Tally reach = new Tally();
        WakeRetry rr = new WakeRetry(reach);
        rr.onBlock(0, 0.850f, THRESHOLD, 500);
        rr.onBlock(80, 0.870f, THRESHOLD, 500);
        rr.onBlock(160, 0.700f, THRESHOLD, 500);
        expect("épisode qui atteint le seuil : pas un « presque »", reach.get('P', "presque") == 0);
        Tally mid = new Tally();
        WakeRetry rm = new WakeRetry(mid);
        rm.onBlock(0, 0.850f, THRESHOLD, 300);
        rm.onBlock(80, 0.855f, THRESHOLD, 100);
        rm.onBlock(160, 0.852f, THRESHOLD, 100);
        rm.onBlock(240, 0.700f, THRESHOLD, 100);
        expect("un seul épisode sur plusieurs blocs, niveau mesuré au début", mid.get('P', "presque") == 1);
        for (long gap : new long[] {9000, 10000, 11000}) {
            Tally rep = new Tally();
            WakeRetry rp = new WakeRetry(rep);
            rp.onBlock(0, 0.850f, THRESHOLD, 300);
            rp.onBlock(80, 0.700f, THRESHOLD, 300);
            rp.onBlock(gap, 0.850f, THRESHOLD, 300);
            rp.onBlock(gap + 80, 0.700f, THRESHOLD, 300);
            expect("2 épisodes à " + gap + " ms : reprise " + (gap <= 10000 ? 1 : 0),
                    rep.get('P', "presque") == 2 && rep.get('P', "presque_reprise") == (gap <= 10000 ? 1 : 0));
        }
        for (long gap : new long[] {9000, 10000, 11000}) {
            Tally e1 = new Tally();
            WakeRetry p = new WakeRetry(e1);
            p.onBlock(0, 0.850f, THRESHOLD, 300);
            p.onBlock(80, 0.700f, THRESHOLD, 300);
            p.onRejected(gap, WakeReject.CONF, 100);
            p.onAccepted(gap + 100, 100);
            expect("épisode puis déclenchement à " + gap + " ms : presque_puis_e1 " + (gap <= 10000 ? 1 : 0)
                    + " (une seule fois)", e1.get('P', "presque_puis_e1") == (gap <= 10000 ? 1 : 0));
        }
        for (long gap : new long[] {29000, 30000, 31000}) {
            Tally g = new Tally();
            WakeRetry p = new WakeRetry(g);
            p.onBlock(0, 0.850f, THRESHOLD, 300);
            p.onBlock(80, 0.700f, THRESHOLD, 300);
            p.onMicGesture(gap);
            p.onMicGesture(gap + 10);
            expect("épisode puis geste à " + gap + " ms : presque_geste " + (gap <= 30000 ? 1 : 0),
                    g.get('P', "presque_geste") == (gap <= 30000 ? 1 : 0));
        }
    }

    private static void resetAndClockCases() {
        Tally t = new Tally();
        WakeRetry r = new WakeRetry(t);
        r.onRejected(0, WakeReject.CONF, 100);
        r.onBlock(100, 0.850f, THRESHOLD, 300);
        r.reset();
        r.onAccepted(1000, 100);
        r.onBlock(1100, 0.700f, THRESHOLD, 300);
        expect("reset : le refus d'avant ne compte plus, l'épisode d'avant non plus", t.counts.isEmpty());
        Tally back = new Tally();
        WakeRetry rb = new WakeRetry(back);
        rb.onRejected(50000, WakeReject.CONF, 100);
        rb.onAccepted(1000, 100);
        expect("horloge qui recule : aucune relation inventée, aucun plantage", back.get('S', "rej_puis_ok") == 0);
    }

    /** Sur un vrai WakeStats : rej_iso = somme des niveaux = somme des raisons (aucune clé hors schéma). */
    private static void consistencyCases() {
        WakeStats stats = new WakeStats("2026-11-24");
        WakeRetry r = new WakeRetry(stats);
        WakeReject[] reasons = WakeReject.values();
        long now = 0;
        for (int i = 0; i < 60; i++) {
            r.onRejected(now, reasons[i % reasons.length], i * 50);
            now += (i % 7 == 0) ? 40000 : 2500;
            if (i % 11 == 0) {
                r.onAccepted(now, i * 100);
                now += 3000;
            }
            if (i % 13 == 0) {
                r.onMicGesture(now);
                r.onStopGesture(now);
            }
        }
        WakeStats.Snapshot s = stats.snapshot();
        long iso = s.get("S", "rej_iso");
        long levels = s.get("S", "rej_iso_calme") + s.get("S", "rej_iso_moyen") + s.get("S", "rej_iso_fort");
        long byReason = 0;
        for (String k : new String[] {"conf", "place", "calme", "tot", "nom_absent", "rien", "regle_autre"}) {
            byReason += s.get("S", "iso_" + k);
        }
        expect("simulation : rej_iso (" + iso + ") = somme des niveaux = somme des raisons", iso > 0 && iso == levels
                && iso == byReason);
    }
}
