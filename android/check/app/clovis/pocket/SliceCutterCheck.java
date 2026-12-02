package app.clovis.pocket;

/** Banc d'essai PC de {@link SliceCutter} : coupure par pause ou par durée, tranche trop pauvre en parole jetée. */
public final class SliceCutterCheck {
    private static final int QUIET = 50;
    private static final int LOUD = 2000;
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        voiced();
        roomCuts();
        callCuts();
        maxCut();
        discard();
        callQueue();
        labels();
        floors();
        loudDiscards();
        flush();
        immutability();
        System.out.println(failures == 0 ? "SliceCutterCheck OK (" + cases + " cas)"
                : "SliceCutterCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    /** Pousse n blocs de même niveau ; rend le dernier pas, ou le premier pas qui coupe. */
    private static SliceCutter.Step feed(SliceCutter c, int rms, int n) {
        SliceCutter.Step step = null;
        SliceCutter cur = c;
        for (int i = 0; i < n; i++) {
            step = cur.push(rms);
            if (step.cut != null) {
                return step;
            }
            cur = step.next;
        }
        return step;
    }

    private static SliceCutter after(SliceCutter c, int rms, int n) {
        SliceCutter cur = c;
        for (int i = 0; i < n; i++) {
            cur = cur.push(rms).next;
        }
        return cur;
    }

    private static void voiced() {
        SliceCutter c = SliceCutter.start(SliceCutter.Mode.ROOM, "piece");
        expect("1er bloc calme : pas de parole", !c.push(QUIET).voiced);
        SliceCutter q = after(c, QUIET, 3);
        expect("bloc fort après du calme : parole", q.push(LOUD).voiced);
        expect("bloc à 349 : sous le plancher", !q.push(349).voiced);
        expect("bloc à 350 : au plancher, mais 3 x bloc calme (150) = 450 > 350", !after(SliceCutter.start(
                SliceCutter.Mode.ROOM, "piece"), 150, 3).push(350).voiced);
        expect("bruit à 150, bloc à 450 : parole", after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), 150, 3)
                .push(450).voiced);
        expect("niveau négatif traité comme 0", !SliceCutter.start(SliceCutter.Mode.ROOM, "piece").push(-5).voiced);
    }

    private static void roomCuts() {
        SliceCutter c = after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), QUIET, 3);
        c = after(c, LOUD, 238);
        // 241 blocs = 19 280 ms ; 9 blocs calmes = 720 ms de pause -> 250 blocs = 20 000 ms
        SliceCutter.Step early = feed(c, QUIET, 8);
        expect("pause de 640 ms et 19,9 s : pas de coupure", early.cut == null);
        SliceCutter.Step cut = feed(c, QUIET, 9);
        expect("20 s et pause de 720 ms : coupure", cut.cut != null && "pause".equals(cut.cut.reason));
        expect("durée de la tranche : 20 000 ms", cut.cut.durationMs == 20000);
        expect("parole comptée : 238 blocs voisés", cut.cut.speechMs == 238 * 80);
        expect("tranche gardée", cut.cut.keep);
        expect("étiquette de la tranche", "piece".equals(cut.cut.label));
        expect("après la coupure : tranche vide", cut.next.push(QUIET).cut == null && cut.next.blocks() == 0);

        SliceCutter shortSlice = after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), QUIET, 3);
        shortSlice = after(shortSlice, LOUD, 100);
        expect("10 s de parole puis pause longue en pièce : pas encore coupé (< 20 s)",
                feed(shortSlice, QUIET, 20).cut == null);
    }

    private static void callCuts() {
        SliceCutter c = after(SliceCutter.start(SliceCutter.Mode.CALL, "appel_mixte"), QUIET, 3);
        c = after(c, LOUD, 70);
        SliceCutter.Step cut = feed(c, QUIET, 9);
        expect("appel : 6 s et pause de 720 ms : coupure (73 + 9 blocs = 6 560 ms)",
                cut.cut != null && cut.cut.durationMs == 82 * 80);
        SliceCutter c2 = after(SliceCutter.start(SliceCutter.Mode.CALL, "appel_mixte"), QUIET, 3);
        c2 = after(c2, LOUD, 40);
        expect("appel : 4 s, pause longue : pas de coupure", feed(c2, QUIET, 20).cut == null);
        expect("appel : coupure plus tôt que la pièce (6 s contre 20 s)",
                ListenTuning.CALL_MIN_SLICE_MS < ListenTuning.ROOM_MIN_SLICE_MS);
    }

    private static void maxCut() {
        SliceCutter c = after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), QUIET, 3);
        SliceCutter.Step cut = feed(c, LOUD, 800);
        expect("parole continue : coupure à 60 s", cut.cut != null && "max".equals(cut.cut.reason)
                && cut.cut.durationMs == 60000);
        SliceCutter.Step before = feed(c, LOUD, 746);
        expect("59,92 s : pas de coupure", before.cut == null);
    }

    private static void discard() {
        SliceCutter c = after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), QUIET, 3);
        SliceCutter.Step silence = feed(c, QUIET, 300);
        expect("20 s de silence : coupée", silence.cut != null);
        expect("silence : moins de 1 s de parole -> jetée sans calcul", !silence.cut.keep && silence.cut.speechMs == 0);
        SliceCutter c2 = after(after(SliceCutter.start(SliceCutter.Mode.CALL, "appel_vous"), QUIET, 3), LOUD, 11);
        SliceCutter.Step brief = feed(c2, QUIET, 70);
        expect("appel, 11 blocs de parole (880 ms) puis pause longue : plus de coupe « pause », elle continue (1.46)",
                brief.cut == null && brief.next.blocks() == 84);
        SliceCutter c3 = after(after(SliceCutter.start(SliceCutter.Mode.CALL, "appel_vous"), QUIET, 3), LOUD, 13);
        SliceCutter.Step ok = feed(c3, QUIET, 70);
        expect("13 blocs de parole (1 040 ms) : gardée", ok.cut != null && ok.cut.keep);
    }

    /** 1.46, plan 2.1 c : en appel, la queue n'est plus jetée sans calcul. La pièce et le plafond de 60 s ne changent pas. */
    private static void callQueue() {
        SliceCutter call = after(SliceCutter.start(SliceCutter.Mode.CALL, "appel_mixte"), QUIET, 3);
        SliceCutter room = after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), QUIET, 3);
        boolean table = true;
        for (int n = 0; n <= 20; n++) {
            SliceCutter.Step s = feed(after(call, LOUD, n), QUIET, 700);       // 56 s de calme derrière n blocs de parole
            boolean pauseCut = s.cut != null && "pause".equals(s.cut.reason);
            boolean rich = n * 80 >= 1000;
            // riche en parole : coupe dès 6 s et 700 ms de pause, gardée ; pauvre : coupe après 20 s de calme, jetée
            int want = rich ? Math.max(6000, (3 + n) * 80 + 720) : (3 + n) * 80 + 20000;
            if (n == 0) {
                want = 20000;                                                   // les 3 blocs calmes du départ comptent
            }
            table &= pauseCut && s.cut.keep == rich && s.cut.durationMs == want && s.cut.speechMs == n * 80;
        }
        expect("appel : coupe « pause » gardée dès 1 000 ms de parole ; en dessous, après 20 s de calme, jetée", table);
        // Relecture de la 1.46 (D2) : le silence pur et le bruit bref ne font plus courir la tranche jusqu'à 60 s.
        SliceCutter.Step s1 = feed(SliceCutter.start(SliceCutter.Mode.CALL, "appel_mixte"), QUIET, 800);
        SliceCutter.Step s2 = feed(s1.next, QUIET, 800);
        expect("appel, silence pur : coupe « pause » toutes les 20 s, jetée (plus de tranche de 60 s)", s1.cut != null
                && "pause".equals(s1.cut.reason) && s1.cut.durationMs == 20000 && !s1.cut.keep && s2.cut != null
                && "pause".equals(s2.cut.reason) && s2.cut.durationMs == 20000 && s2.next.blocks() == 0);
        SliceCutter after55 = SliceCutter.start(SliceCutter.Mode.CALL, "appel_mixte");
        int silentCuts = 0;
        for (int i = 0; i < 687; i++) {                                         // 54,96 s de silence
            SliceCutter.Step s = after55.push(QUIET);
            silentCuts += s.cut != null ? 1 : 0;
            after55 = s.next;
        }
        SliceCutter.Step phrase = feed(after(after55, LOUD, 125), QUIET, 9);    // puis une phrase de 10 s et sa pause
        expect("appel, 55 s de silence puis une phrase de 10 s : la phrase tient en UNE tranche (pas de coupe à 60 s)",
                silentCuts == 2 && phrase.cut != null && "pause".equals(phrase.cut.reason) && phrase.cut.keep
                        && phrase.cut.speechMs == 10000 && phrase.cut.durationMs == 54960 - 40000 + 10000 + 720);
        SliceCutter.Step noise = feed(after(call, LOUD, 6), QUIET, 725);        // 480 ms de bruit, 58 s de silence
        expect("appel, 480 ms de bruit puis du silence : coupée après 20 s de calme, jetée", noise.cut != null
                && "pause".equals(noise.cut.reason) && !noise.cut.keep && noise.cut.speechMs == 480
                && noise.cut.durationMs == (3 + 6) * 80 + 20000);
        SliceCutter rest = after(noise.next, QUIET, 200);
        expect("appel, arrêt après ce silence : la tranche en cours n'a aucune parole, jetée (rien à calculer)",
                rest.flush() != null && !rest.flush().keep && rest.flush().speechMs == 0 && rest.flush().durationMs <= 20000);
        SliceCutter sparse = call;
        SliceCutter.Step sparseCut = null;
        for (int i = 0; i < 800 && sparseCut == null; i++) {                    // un bloc fort toutes les 15 s
            SliceCutter.Step s = sparse.push(i % 187 == 0 ? LOUD : QUIET);
            sparseCut = s.cut != null ? s : null;
            sparse = s.next;
        }
        expect("appel, parole rare (jamais 20 s de calme d'affilée) : coupe à 60 s (plafond inchangé), jetée",
                sparseCut != null && "max".equals(sparseCut.cut.reason) && sparseCut.cut.durationMs == 60000
                        && sparseCut.cut.speechMs == 320 && !sparseCut.cut.keep);
        SliceCutter.Step late = feed(after(after(after(call, LOUD, 5), QUIET, 100), LOUD, 8), QUIET, 9);
        expect("appel : parole tardive (400 ms, 8 s de calme, 640 ms) : une seule tranche de 10 s, gardée",
                late.cut != null && "pause".equals(late.cut.reason) && late.cut.durationMs == 10000
                        && late.cut.speechMs == 1040 && late.cut.keep);
        SliceCutter.Step capped = feed(after(call, LOUD, 10), QUIET, 249);
        expect("appel : 800 ms de parole puis 19,92 s de calme : pas encore coupée (elle attend la suite)",
                capped.cut == null && capped.next.blocks() == 3 + 10 + 249);
        SliceCutter.Step roomCut = feed(after(room, LOUD, 12), QUIET, 400);
        expect("pièce : 960 ms de parole, coupe « pause » à 20 s comme avant, jetée", roomCut.cut != null
                && "pause".equals(roomCut.cut.reason) && roomCut.cut.durationMs == 20000 && !roomCut.cut.keep);
        expect("appel, arrêt : 240 ms de parole (3 blocs) gardée, 160 ms (2 blocs) jetée",
                after(call, LOUD, 3).flush().keep && !after(call, LOUD, 2).flush().keep
                        && "flush".equals(after(call, LOUD, 3).flush().reason));
        expect("appel, changement de sortie : 240 ms gardée, 160 ms jetée",
                after(call, LOUD, 3).withLabel("appel_vous").cut.keep && !after(call, LOUD, 2).withLabel("appel_vous").cut.keep);
        expect("pièce, arrêt : 240 ms et 960 ms jetées, 1 040 ms gardée (inchangé)", !after(room, LOUD, 3).flush().keep
                && !after(room, LOUD, 12).flush().keep && after(room, LOUD, 13).flush().keep);
        expect("appel, arrêt sans aucune parole : jetée", !after(call, QUIET, 40).flush().keep);
        expect("appel, queue gardée à gros volume : pas comptée comme jetée", !after(call, LOUD, 3).flush().loudDiscard());
    }

    private static void labels() {
        SliceCutter c = SliceCutter.start(SliceCutter.Mode.CALL, "appel_mixte");
        c = after(c, QUIET, 3);
        c = after(c, LOUD, 70);
        SliceCutter.Step cut = c.withLabel("appel_vous");
        expect("changement d'étiquette en cours de tranche : la tranche est coupée (route)",
                cut.cut != null && "route".equals(cut.cut.reason));
        expect("la partie d'avant garde son étiquette", "appel_mixte".equals(cut.cut.label));
        expect("durée et parole de la partie d'avant", cut.cut.durationMs == 73 * 80 && cut.cut.speechMs == 70 * 80
                && cut.cut.keep);
        expect("la suite est vide", cut.next.blocks() == 0);
        SliceCutter next = after(cut.next, LOUD, 70);
        SliceCutter.Step cut2 = feed(next, QUIET, 9);
        expect("la tranche suivante prend la nouvelle étiquette",
                cut2.cut != null && "appel_vous".equals(cut2.cut.label));
        expect("même étiquette : aucune coupure", c.withLabel("appel_mixte").cut == null
                && c.withLabel("appel_mixte").next.blocks() == 73);
        SliceCutter.Step empty = SliceCutter.start(SliceCutter.Mode.CALL, "appel_mixte").withLabel("appel_vous");
        expect("tranche encore vide : pas de coupure", empty.cut == null);
        SliceCutter e2 = after(empty.next, LOUD, 70);
        expect("tranche vide relabelisée : nouvelle étiquette", feed(e2, QUIET, 9).cut.label.equals("appel_vous"));
        SliceCutter poor = after(after(SliceCutter.start(SliceCutter.Mode.CALL, "appel_mixte"), QUIET, 3), LOUD, 5);
        SliceCutter.Step poorCut = poor.withLabel("appel_vous");
        expect("appel, partie coupée par la sortie avec 400 ms de parole : gardée (dès 240 ms, 1.46)",
                poorCut.cut != null && poorCut.cut.keep && "route".equals(poorCut.cut.reason));
        SliceCutter.Step poorest = after(after(SliceCutter.start(SliceCutter.Mode.CALL, "appel_mixte"), QUIET, 3), LOUD, 2)
                .withLabel("appel_vous");
        expect("appel, partie coupée par la sortie avec 160 ms de parole : jetée", poorest.cut != null
                && !poorest.cut.keep && "route".equals(poorest.cut.reason));
        SliceCutter hs = SliceCutter.start(SliceCutter.Mode.CALL, "appel_mixte", CallRoute.Hearing.BOTH);
        hs = after(after(hs, QUIET, 3), LOUD, 70);
        SliceCutter.Step hr = hs.withRoute("appel_vous", CallRoute.Hearing.SELF_ONLY);
        expect("route : la partie d'avant garde son hearing (both)", hr.cut != null
                && hr.cut.hearing == CallRoute.Hearing.BOTH);
        SliceCutter hnext = after(after(hr.next, QUIET, 3), LOUD, 70);
        SliceCutter.Step hr2 = hnext.withRoute("appel_vous", CallRoute.Hearing.SELF_ONLY);
        expect("même étiquette et même hearing : pas de coupure", hr2.cut == null);
        SliceCutter.Step hr3 = hnext.withRoute("appel_vous", CallRoute.Hearing.SELF_LIKELY);
        expect("même étiquette, hearing différent : coupée, ancien hearing gardé", hr3.cut != null
                && hr3.cut.hearing == CallRoute.Hearing.SELF_ONLY && "appel_vous".equals(hr3.cut.label));
    }

    private static void floors() {
        SliceCutter c = SliceCutter.start(SliceCutter.Mode.CALL, "appel_vous");
        expect("1er bloc fort d'une tranche ouverte en pleine parole : voisé", c.push(LOUD).voiced);
        SliceCutter.Step steady = feed(c, 2000, 750);
        expect("appel, parole à niveau constant : coupe à 60 s, toute comptée comme parole", steady.cut != null
                && "max".equals(steady.cut.reason) && steady.cut.speechMs == 60000 && steady.cut.keep);
        SliceCutter.Step steadyPause = feed(feed(c, 2000, 74).next, 10, 9);
        expect("appel, parole constante puis pause : coupe à la pause, parole comptée", steadyPause.cut != null
                && "pause".equals(steadyPause.cut.reason) && steadyPause.cut.speechMs >= 74 * 80);
        SliceCutter r = SliceCutter.start(SliceCutter.Mode.ROOM, "piece");
        SliceCutter.Step steadyRoom = feed(r, 2000, 750);
        expect("pièce, niveau constant : coupe à 60 s, tranche gardée", steadyRoom.cut != null
                && "max".equals(steadyRoom.cut.reason) && steadyRoom.cut.keep);
        SliceCutter quiet = after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), QUIET, 3);
        SliceCutter.Step q = feed(quiet, QUIET, 300);
        expect("plancher reporté : tranche suivante, 1er bloc à 400 voisé (3 x 50 = 150)", q.cut != null
                && q.next.push(400).voiced);
        expect("plancher initial fixe sous le plancher de parole", ListenTuning.INITIAL_QUIET_RMS > 0
                && ListenTuning.INITIAL_QUIET_RMS < ListenTuning.SPEECH_FLOOR_RMS);
    }

    private static void loudDiscards() {
        SliceCutter c = SliceCutter.start(SliceCutter.Mode.ROOM, "piece");
        expect("compteur de départ : 0", c.discardedLoud() == 0);
        SliceCutter cur = after(after(c, QUIET, 3), 1500, 5);
        SliceCutter.Step cut = feed(cur, QUIET, 300);
        expect("tranche jetée à gros volume : keep faux, comptée", cut.cut != null && !cut.cut.keep
                && cut.cut.loudDiscard() && cut.next.discardedLoud() == 1);
        SliceCutter.Step silent = feed(after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), QUIET, 3), QUIET, 300);
        expect("tranche jetée au calme : non comptée", silent.cut != null && !silent.cut.keep
                && !silent.cut.loudDiscard() && silent.next.discardedLoud() == 0);
        expect("niveau max pile au seuil (1 000) : non compté", !feed(after(after(SliceCutter.start(
                SliceCutter.Mode.ROOM, "piece"), QUIET, 3), ListenTuning.LEVEL_THRESHOLD, 5), QUIET, 300).cut
                .loudDiscard());
        expect("niveau max 1 001 : compté", feed(after(after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), QUIET,
                3), ListenTuning.LEVEL_THRESHOLD + 1, 5), QUIET, 300).cut.loudDiscard());
        SliceCutter.Step kept = feed(after(after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), QUIET, 3), LOUD,
                238), QUIET, 9);
        expect("tranche gardée : non comptée", kept.cut != null && kept.cut.keep && !kept.cut.loudDiscard()
                && kept.next.discardedLoud() == 0);
        SliceCutter.Step two = feed(cut.next, QUIET, 300);
        expect("le compteur se reporte de tranche en tranche", two.cut != null && two.next.discardedLoud() == 1);
        SliceCutter poor = after(after(SliceCutter.start(SliceCutter.Mode.ROOM, "piece"), QUIET, 3), 1500, 5);
        expect("flush d'une partie jetée à gros volume", poor.flush().loudDiscard());
    }

    private static void flush() {
        SliceCutter fresh = SliceCutter.start(SliceCutter.Mode.ROOM, "piece");
        expect("flush d'une tranche vide : rien", fresh.flush() == null);
        SliceCutter c = after(after(fresh, QUIET, 3), LOUD, 30);
        SliceCutter.Cut cut = c.flush();
        expect("flush : tranche partielle rendue", cut != null && "flush".equals(cut.reason) && cut.keep
                && cut.durationMs == 33 * 80 && cut.speechMs == 30 * 80);
        SliceCutter poor = after(after(fresh, QUIET, 3), LOUD, 5);
        expect("flush : trop peu de parole -> jetée", !poor.flush().keep);
    }

    private static void immutability() {
        SliceCutter c = SliceCutter.start(SliceCutter.Mode.ROOM, "piece");
        c.push(LOUD);
        expect("push ne modifie pas le découpeur source", c.blocks() == 0);
        expect("durée en ms d'un bloc : 80", ListenTuning.BLOCK_MS == 80);
    }
}
