package app.jarvis.pocket;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Banc Java pur (1.51) de {@link HeyCue} et de la condition (f) de {@link PhraseRule} : « Hey » obligatoire quand le nom
 * est le 1er mot rendu par Vosk. Fond de bruit RMS 24, nom de 390 ms à 1,17 s (mesure réelle du journal), 14 cas du
 * cahier (le cas 6 remplacé par l'amendement : « hey » avalé dans l'horodatage du nom) et les bornes de durée.
 * usage : HeyCueCheck
 */
public final class HeyCueCheck {
    private static final int RATE = WakeDecision.SAMPLE_RATE;
    private static final double NOISE = 24.0;
    private static final double HEY = 1500.0;
    private static final double NAME = 2000.0;
    private static final double NAME_START = 1.17;
    private static final double NAME_END = 1.56;
    private static int failures;
    private static int total;

    private HeyCueCheck() {
    }

    public static void main(String[] args) {
        cookbookCases();
        amendmentCases();
        boundaryCases();
        reprise2Cases();
        reprise155Cases();
        notMeasurableCases();
        callWordCases();
        journalCases();
        trailCases();
        System.out.println(failures == 0 ? "HeyCueCheck OK (" + total + " cas)"
                : "HeyCueCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    // ---- fabrication de l'audio : fond gaussien RMS 24, plus des plages parlées

    private static short[] base(int seconds10) {
        Random random = new Random(51);
        short[] out = new short[RATE * seconds10 / 10];
        for (int i = 0; i < out.length; i++) {
            out[i] = (short) Math.round(random.nextGaussian() * NOISE);
        }
        return out;
    }

    private static short[] base() {
        return base(20);
    }

    /** Ajoute une plage parlée [fromMs, toMs[ d'écart type {@code sigma}. */
    private static short[] voice(short[] audio, int fromMs, int toMs, double sigma) {
        Random random = new Random(1000 + fromMs * 7 + toMs);
        short[] out = audio.clone();
        int from = Math.max(0, fromMs * RATE / 1000);
        int to = Math.min(out.length, toMs * RATE / 1000);
        for (int i = from; i < to; i++) {
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE,
                    out[i] + Math.round(random.nextGaussian() * sigma)));
        }
        return out;
    }

    /** Nom de 390 ms à 1,17 s, calme avant et après. */
    private static short[] nameOnly() {
        return voice(base(), 1170, 1560, NAME);
    }

    private static WakeDecision.Word w(String text, double conf, double start, double end) {
        return new WakeDecision.Word(text, conf, start, end);
    }

    private static List<WakeDecision.Word> jarvis() {
        return Arrays.asList(w("jarvis", 1.0, NAME_START, NAME_END));
    }

    private static boolean hh(HeyCue.Measure m) {
        return HeyCue.heyHeard(m, WakeName.DEFAULT);
    }

    private static HeyCue.Measure measure(short[] audio) {
        return HeyCue.measure(audio, NAME_START, NAME_END, WakeDecision.floorRms(audio));
    }

    private static PhraseRule.Report eval(List<WakeDecision.Word> words, short[] audio) {
        return PhraseRule.evaluate(words, audio, WakeName.DEFAULT);
    }

    private static void accepted(String label, short[] audio) {
        PhraseRule.Report r = eval(jarvis(), audio);
        expect(label + " : accepté (" + r.reason + ")", r.accepted() && r.heyHeard);
        expect(label + " : drapeaux a à f à 1", r.flags().equals("a1 b1 c1 d1 e1 f1"));
    }

    private static void refused(String label, short[] audio) {
        PhraseRule.Report r = eval(jarvis(), audio);
        expect(label + " : refusé", !r.accepted() && !r.heyHeard);
        expect(label + " : drapeau f à 0", r.flags().endsWith(" f0"));
    }

    // ---- les 14 cas du cahier

    private static void cookbookCases() {
        // 1. nom seul, calme avant (journal du 28/11) : refus ; toutes les autres conditions passent, seul f échoue
        short[] alone = nameOnly();
        refused("1 nom seul", alone);
        PhraseRule.Report r1 = eval(jarvis(), alone);
        expect("1 : a à e remplies, refus dû au seul « hey »", r1.heyOnlyRefusal() && r1.heard && r1.placed
                && r1.confident && r1.quiet && r1.late);
        expect("1 : raison « pas de hey » avec nombres", r1.reason.startsWith("formule : pas de hey (av ")
                && r1.reason.contains("dur 390 ms") && r1.reason.endsWith("lim 560)"));
        expect("1 : raison fermée sans nouvelle valeur", WakeReject.of(r1) == WakeReject.CALME);
        HeyCue.Measure m1 = measure(alone);
        expect("1 : mesure avance 0, durée 390", m1.measurable && m1.leadMs == 0 && m1.spanMs == 390
                && m1.nameMs == 390 && m1.voicedLeadMs == 0);
        // 2. bouffée de 200 ms collée au nom : accepté
        short[] burst = voice(nameOnly(), 970, 1170, HEY);
        accepted("2 bouffée 200 ms collée", burst);
        HeyCue.Measure m2 = measure(burst);
        expect("2 : avance 200, durée 590, voisé 200", m2.leadMs == 200 && m2.spanMs == 590 && m2.voicedLeadMs == 200);
        // 3. bouffée de 200 ms, creux de 100 ms : accepté
        accepted("3 bouffée + creux 100 ms", voice(nameOnly(), 870, 1070, HEY));
        // 4. creux de 250 ms entre la bouffée et le nom : refus (limite connue)
        refused("4 creux 250 ms", voice(nameOnly(), 720, 920, HEY));
        // 5. « Hey, Jarvis » avec pause de 200 ms : refus (limite connue)
        refused("5 hey, pause 200 ms", voice(nameOnly(), 570, 970, HEY));
        // 6. remplacé (voir amendement) : voir amendmentCases
        // 7. clic de 30 ms avant le nom : refus (collé et séparé)
        refused("7 clic 30 ms collé", voice(nameOnly(), 1140, 1170, 3000.0));
        refused("7 clic 30 ms séparé de 240 ms", voice(nameOnly(), 900, 930, 3000.0));
        // 1.55 : un clic séparé de 80 ms du nom a maintenant une avance de 110 ms (>= 80) : accepté (limite connue)
        accepted("7 clic 30 ms séparé de 80 ms (limite 1.55)", voice(nameOnly(), 1060, 1090, 3000.0));
        // 8. toux de 200 ms collée au nom : accepté (limite connue, documentée)
        accepted("8 toux 200 ms", voice(nameOnly(), 970, 1170, 2500.0));
        // 9. 1.55 : bouffée de 100 ms (borne basse 80) : accepté ; de 70 ms : refus
        short[] short100 = voice(nameOnly(), 1070, 1170, HEY);
        accepted("9 bouffée 100 ms", short100);
        expect("9 : avance 100", measure(short100).leadMs == 100);
        short[] short70 = voice(nameOnly(), 1100, 1170, HEY);
        refused("9 bouffée 70 ms", short70);
        expect("9 : avance 70", measure(short70).leadMs == 70);
        // 10. mot de 500 ms avant le nom : refus (collé et avec un creux de 100 ms)
        refused("10 mot 500 ms collé", voice(nameOnly(), 670, 1170, HEY));
        refused("10 mot 500 ms, creux 100 ms", voice(nameOnly(), 570, 1070, HEY));
        // 11. « hey » faible à 2 x le bruit : refus, « voisé » le montre
        short[] weak = voice(nameOnly(), 970, 1170, 2 * NOISE);
        refused("11 hey faible", weak);
        expect("11 : voisé 0", measure(weak).voicedLeadMs == 0);
        expect("11 : champ du journal montre voisé0", HeyCue.field(measure(weak), false).contains("/voisé0/"));
        // 13 : voir callWordCases. 14. « Hey Jarvis quelle heure » : la commande ne change pas la mesure
        short[] hey = voice(nameOnly(), 970, 1170, HEY);
        short[] withCommand = voice(hey, 1650, 1980, NAME);
        HeyCue.Measure a = measure(hey);
        HeyCue.Measure b = measure(withCommand);
        expect("14 : mesure identique avec une commande enchaînée", a.leadMs == b.leadMs && a.spanMs == b.spanMs
                && a.voicedLeadMs == b.voicedLeadMs && a.nameMs == b.nameMs);
        List<WakeDecision.Word> command = Arrays.asList(w("jarvis", 1.0, NAME_START, NAME_END),
                w("quelle", 0.9, 1.65, 1.80), w("heure", 0.9, 1.80, 1.98));
        PhraseRule.Report r14 = eval(command, withCommand);
        expect("14 : accepté avec la commande derrière", r14.accepted());
        refusedWithCommand();
    }

    /** 14 bis : « Jarvis quelle heure » SANS hey reste refusé (la commande ne fabrique pas de hey). */
    private static void refusedWithCommand() {
        short[] audio = voice(nameOnly(), 1650, 1980, NAME);
        List<WakeDecision.Word> words = Arrays.asList(w("jarvis", 1.0, NAME_START, NAME_END),
                w("quelle", 0.9, 1.65, 1.80), w("heure", 0.9, 1.80, 1.98));
        expect("14 bis : « Jarvis quelle heure » sans hey refusé", !eval(words, audio).accepted());
    }

    // ---- amendement de l'orchestrateur (prime sur le cas 6)

    private static void amendmentCases() {
        // « hey » avalé : le nom rendu par Vosk dure 660 ms et tout est voisé
        short[] swallowed = voice(base(), 900, 1560, NAME);
        List<WakeDecision.Word> words = Arrays.asList(w("jarvis", 1.0, 0.90, 1.56));
        HeyCue.Measure m = HeyCue.measure(swallowed, 0.90, 1.56, WakeDecision.floorRms(swallowed));
        PhraseRule.Report r = eval(words, swallowed);
        expect("hey avalé 660 ms : accepté (" + r.reason + ")", r.accepted() && m.leadMs == 0 && m.spanMs == 660
                && m.nameMs == 660);
        // nom seul 390 ms : refus
        expect("nom seul 390 ms : refus", !eval(jarvis(), nameOnly()).accepted());
        // mot de 1 200 ms : refus (nom de 1 200 ms, puis 390 ms précédés d'un mot de 810 ms)
        short[] longName = voice(base(), 360, 1560, NAME);
        PhraseRule.Report rl = eval(Arrays.asList(w("jarvis", 1.0, 0.36, 1.56)), longName);
        expect("mot de 1 200 ms (nom long) : refus", !rl.accepted() && !rl.heyHeard);
        short[] longBefore = voice(base(), 360, 1560, NAME);
        expect("mot de 1 200 ms avant la fin du nom : refus", !eval(jarvis(), longBefore).accepted());
        // durée 560 pile : accepté ; 550 mesuré (trame de 10 ms) : refus
        short[] d560 = voice(base(), 1000, 1560, NAME);
        PhraseRule.Report r560 = eval(Arrays.asList(w("jarvis", 1.0, 1.0, 1.56)), d560);
        expect("durée 560 pile : accepté (" + r560.reason + ")", r560.accepted() && r560.cue.spanMs == 560);
        short[] d550 = voice(base(), 1010, 1560, NAME);
        PhraseRule.Report r550 = eval(Arrays.asList(w("jarvis", 1.0, 1.01, 1.56)), d550);
        expect("durée 550 : refus", !r550.accepted() && r550.cue.spanMs == 550);
    }

    /** Bornes exactes des conditions (i) et (ii), sur des mesures construites (la mesure audio est au pas de 10 ms). */
    private static void boundaryCases() {
        expect("560 pile : accepté", hh(new HeyCue.Measure(true, 0, 560, 560, 0)));
        expect("559 : refus", !hh(new HeyCue.Measure(true, 0, 559, 559, 0)));
        expect("1000 : accepté", hh(new HeyCue.Measure(true, 0, 1000, 1000, 0)));
        expect("1001 : refus", !hh(new HeyCue.Measure(true, 0, 1001, 1001, 0)));
        expect("durée 1200 : refus", !hh(new HeyCue.Measure(true, 0, 1200, 1200, 0)));
        expect("avance 120 : accepté", hh(new HeyCue.Measure(true, 120, 510, 390, 120)));
        expect("avance 119 : accepté (1.55)", hh(new HeyCue.Measure(true, 119, 509, 390, 119)));
        expect("avance 80 : accepté (1.55)", hh(new HeyCue.Measure(true, 80, 470, 390, 80)));
        expect("avance 79 : refus, f0 (1.55)", !hh(new HeyCue.Measure(true, 79, 469, 390, 79)));
        expect("avance 79 : règle (i) fausse", !HeyCue.heyBeforeName(new HeyCue.Measure(true, 79, 469, 390, 79))
                && HeyCue.heyBeforeName(new HeyCue.Measure(true, 80, 470, 390, 80)));
        expect("avance 450 : accepté", hh(new HeyCue.Measure(true, 450, 840, 390, 450)));
        expect("avance 451 : refus", !hh(new HeyCue.Measure(true, 451, 841, 390, 451)));
        expect("avance négative, durée 390 : refus", !hh(new HeyCue.Measure(true, -30, 360, 390, 0)));
        expect("avance 500 et durée 800 : pas de repli (ii) hors de l'avance 120", !hh(
                new HeyCue.Measure(true, 500, 890, 390, 500)));
        expect("constantes de l'amendement", HeyCue.FALLBACK_MIN_LEAD_MS == 80 && HeyCue.MAX_LEAD_MS == 450
                && HeyCue.SWALLOWED_MIN_SPAN_MS == 560 && HeyCue.SWALLOWED_MAX_SPAN_MS == 1000
                && HeyCue.FRAME_MS == 10 && HeyCue.LOOKBACK_MS == 800 && HeyCue.MAX_INNER_GAP_MS == 150
                && HeyCue.NOISE_FACTOR == 3.0 && HeyCue.NAME_PEAK_RATIO == 0.1);
    }

    // ---- reprise après relecture adverse (défauts 1 à 5)

    private static void reprise2Cases() {
        // défaut 2 : fin faible (160 derniers ms à 2 x le bruit) : les trames faibles de la fin du nom ne coupent pas
        short[] weakTail = voice(voice(base(), 1170, 1400, NAME), 1400, 1560, 2 * NOISE);
        accepted("2b fin de nom faible + hey 200 ms collé", voice(weakTail, 970, 1170, HEY));
        HeyCue.Measure mt = measure(voice(weakTail, 970, 1170, HEY));
        expect("2b : avance 200 malgré la fin faible", mt.measurable && mt.leadMs == 200);
        refused("2b nom seul à fin faible", weakTail);
        // défaut 5 : enveloppes en morceaux, voyelle forte puis /s/ à 0,1 x pic, hey à 0,15 x pic
        short[] piece = voice(voice(base(), 1170, 1400, NAME), 1400, 1560, 0.1 * NAME);
        accepted("5 hey à 0,15 x pic, fin à 0,1 x pic", voice(piece, 970, 1170, 0.15 * NAME));
        refused("5 nom seul, fin à 0,1 x pic", piece);
        refused("5 hey à 0,04 x pic (sous la limite)", voice(piece, 970, 1170, 0.04 * NAME));
        // défaut 5 : début Vosk décalé de +-40 ms autour d'un vrai « hey Jarvis »
        short[] hey = voice(nameOnly(), 970, 1170, HEY);
        for (int shift : new int[] {-40, 40}) {
            double s = NAME_START + shift / 1000.0;
            HeyCue.Measure m = HeyCue.measure(hey, s, NAME_END, WakeDecision.floorRms(hey));
            expect("5 début Vosk décalé de " + shift + " ms : hey entendu", hh(m));
        }
        // défaut 3 : nom de 450 ms + 110 ms collés : refus ; hey avalé (660 ms, avance 0) : accepté
        short[] glued60 = voice(base(), 1050, 1560, NAME);
        PhraseRule.Report rg = eval(Arrays.asList(w("jarvis", 1.0, 1.11, 1.56)), glued60);
        expect("3 nom 450 ms + 60 ms collés : refus (" + rg.reason + ")", !rg.accepted() && rg.cue.leadMs == 60
                && rg.cue.spanMs == 510 && rg.cue.nameMs == 450);
        PhraseRule.Report rs = eval(Arrays.asList(w("jarvis", 1.0, 0.90, 1.56)), voice(base(), 900, 1560, NAME));
        expect("3 hey avalé 660 ms : toujours accepté", rs.accepted());
        expect("3 constante du mot minimal", HeyCue.SWALLOWED_MIN_NAME_MS == 560);
        // défaut 1 : (ii) réservé au nom par défaut
        WakeName pegase = WakeName.parse("Pégase");
        short[] a600 = voice(base(), 900, 1500, NAME);
        List<WakeDecision.Word> p600 = Arrays.asList(w("pégase", 0.95, 0.90, 1.50));
        expect("1 nom libre seul de 600 ms : refusé", !PhraseRule.evaluate(p600, a600, pegase).accepted());
        expect("1 même durée avec « jarvis » (hey avalé) : accepté",
                eval(Arrays.asList(w("jarvis", 0.95, 0.90, 1.50)), a600).accepted());
        expect("1 mesure d'un nom libre : (ii) fermée", !HeyCue.heyHeard(new HeyCue.Measure(true, 0, 600, 600, 0), pegase)
                && HeyCue.heyHeard(new HeyCue.Measure(true, 0, 600, 600, 0), WakeName.DEFAULT));
        expect("1 nom libre : (i) reste ouvert", HeyCue.heyHeard(new HeyCue.Measure(true, 200, 800, 600, 200), pegase));
        // défaut 1 : nom libre à 2 mots, pause de 200 ms entre eux
        WakeName two = WakeName.parse("Alpha Bravo");
        List<WakeDecision.Word> twoWords = Arrays.asList(w("alpha", 0.95, 1.17, 1.40), w("bravo", 0.95, 1.60, 1.85));
        short[] pair = voice(voice(base(), 1170, 1400, NAME), 1600, 1850, NAME);
        PhraseRule.Report rp = PhraseRule.evaluate(twoWords, pair, two);
        expect("1 nom à 2 mots, pause 200 ms, seul : refusé (" + rp.reason + ")", two != null && !rp.accepted()
                && rp.cue != null && rp.cue.measurable);
        PhraseRule.Report rh = PhraseRule.evaluate(twoWords, voice(pair, 970, 1170, HEY), two);
        expect("1 nom à 2 mots, pause 200 ms, après un hey : accepté (" + rh.reason + ")", rh.accepted()
                && rh.cue.leadMs == 200);
    }

    // ---- 1.55 : avance 80 ms, seuil de confiance 0,80 quand un son voisé précède le nom (mesures du journal du 29/11)

    private static PhraseRule.Report evalConf(double conf, double nameStart, short[] audio) {
        return eval(Arrays.asList(w("jarvis", conf, nameStart, NAME_END)), audio);
    }

    private static void reprise155Cases() {
        expect("1.55 constantes : seuils 0,85 et 0,80", PhraseRule.MIN_NAME_CONFIDENCE == 0.85
                && PhraseRule.MIN_NAME_CONFIDENCE_LEAD == 0.80);
        // vrai appel 1 : avance 100 ms, confiance 0,828 : accepté, seuil 0,80
        short[] lead100 = voice(nameOnly(), 1070, 1170, HEY);
        PhraseRule.Report r1 = evalConf(0.828, NAME_START, lead100);
        expect("1.55 avance 100 + confiance 0,828 : accepté (" + r1.reason + ")", r1.accepted()
                && r1.nameThreshold == 0.80 && r1.flags().equals("a1 b1 c1 d1 e1 f1"));
        expect("1.55 diag2 : seuil=80", WakeDiag.phrase(Arrays.asList(w("jarvis", 0.828, NAME_START, NAME_END)), lead100,
                WakeName.DEFAULT).endsWith(" seuil=80"));
        // vrai appel 2 : avance 118 ms, confiance 0,467 : refus par la confiance seule (f = 1)
        short[] lead118 = voice(nameOnly(), 1060, 1170, HEY);
        PhraseRule.Report r2 = evalConf(0.467, 1.178, lead118);
        expect("1.55 avance 118 : mesure (" + r2.reason + ")", r2.cue != null && r2.cue.leadMs == 118);
        expect("1.55 avance 118 + confiance 0,467 : refus par la confiance (" + r2.reason + ")", !r2.accepted()
                && r2.heyHeard && !r2.confident && r2.nameThreshold == 0.80
                && r2.reason.startsWith("formule : confiance nom 0.467 (min 0.80)"));
        // avance 70 ms (sous la borne, nom court donc pas de (ii)) : f0, seuil 0,85
        short[] lead70 = voice(nameOnly(), 1100, 1170, HEY);
        PhraseRule.Report r3 = evalConf(1.0, NAME_START, lead70);
        expect("1.55 avance 70 ms : f0, refus", !r3.accepted() && !r3.heyHeard && r3.flags().endsWith(" f0")
                && r3.nameThreshold == 0.85);
        // « Jarvis » seul : avance 0, durée 390, confiance 1,0 : refus
        PhraseRule.Report r4 = evalConf(1.0, NAME_START, nameOnly());
        expect("1.55 « Jarvis » seul confiance 1,0 : refus, f0, seuil 0,85", !r4.accepted() && !r4.heyHeard
                && r4.cue.leadMs == 0 && r4.cue.spanMs == 390 && r4.nameThreshold == 0.85);
        // confiance 0,80 pile avec avance : accepté ; 0,799 : refus
        expect("1.55 confiance 0,80 pile avec avance : accepté", evalConf(0.80, NAME_START, lead100).accepted());
        PhraseRule.Report r6 = evalConf(0.799, NAME_START, lead100);
        expect("1.55 confiance 0,799 avec avance : refus", !r6.accepted() && !r6.confident && r6.heyHeard);
        expect("1.55 avance 200 + 0,81 : accepté", evalConf(0.81, NAME_START, voice(nameOnly(), 970, 1170, HEY)).accepted());
        // confiance 0,84 SANS avance, hey avalé (ii) : refus ; 0,85 : accepté ; 0,80 : refus
        short[] swallowed = voice(base(), 900, 1560, NAME);
        PhraseRule.Report r7 = evalConf(0.84, 0.90, swallowed);
        expect("1.55 (ii) confiance 0,84 : refus, seuil 0,85 (" + r7.reason + ")", !r7.accepted() && r7.heyHeard
                && !r7.confident && r7.nameThreshold == 0.85 && r7.cue.leadMs == 0);
        expect("1.55 (ii) confiance 0,85 : accepté", evalConf(0.85, 0.90, swallowed).accepted());
        expect("1.55 (ii) confiance 0,80 : refus", !evalConf(0.80, 0.90, swallowed).accepted());
        // second vrai appel sans (ii) : nom de 472 ms, avance 118 : la règle (ii) exige 560 ms de mot, la (i) suffit
        expect("1.55 (ii) refusée pour un mot de 472 ms (seuil 560)", !HeyCue.heyHeard(
                new HeyCue.Measure(true, 70, 590, 472, 70), WakeName.DEFAULT)
                && HeyCue.heyHeard(new HeyCue.Measure(true, 118, 590, 472, 120), WakeName.DEFAULT));
        // un mot d'appel avant le nom garde 0,85
        List<WakeDecision.Word> call = Arrays.asList(w("et", 0.3, 0.80, 1.05), w("jarvis", 0.84, 1.10, 1.50));
        PhraseRule.Report r8 = eval(call, base());
        expect("1.55 mot d'appel + 0,84 : refus, seuil 0,85", !r8.accepted() && r8.nameThreshold == 0.85);
    }

    // ---- 12. rien de mesurable : refus

    private static void notMeasurableCases() {
        short[] tiny = new short[100];
        HeyCue.Measure shortAudio = HeyCue.measure(tiny, NAME_START, NAME_END, 0.0);
        expect("12 : audio trop court non mesurable", !shortAudio.measurable && !hh(shortAudio));
        HeyCue.Measure nan = HeyCue.measure(nameOnly(), Double.NaN, Double.NaN, 24.0);
        expect("12 : début NaN non mesurable", !nan.measurable && !hh(nan));
        expect("12 : audio nul", !HeyCue.measure(null, 1.0, 1.4, 10.0).measurable);
        expect("12 : silence complet", !HeyCue.measure(new short[RATE * 2], 1.0, 1.4, 0.0).measurable);
        expect("12 : mesure absente = refus", !hh(null));
        PhraseRule.Report r = eval(Arrays.asList(w("jarvis", 1.0, Double.NaN, Double.NaN)), tiny);
        expect("12 : règle complète, audio trop court : refus", !r.accepted() && !r.heyHeard);
        PhraseRule.Report r2 = eval(jarvis(), new short[RATE / 2]);
        expect("12 : nom au-delà de l'audio : refus", !r2.accepted());
        expect("12 : champ du journal sans mesure", HeyCue.field(shortAudio, false).startsWith("hey=av-1/dur-1/nom-1/voisé-1/"));
    }

    // ---- 13. mot d'appel avant le nom : f = 1, verdict inchangé

    private static void callWordCases() {
        short[] audio = base();
        List<WakeDecision.Word> withCall = Arrays.asList(w("et", 0.3, 0.80, 1.05), w("jarvis", 1.0, 1.10, 1.50));
        PhraseRule.Report r = eval(withCall, audio);
        expect("13 : mot d'appel en 1er : f = 1, rien mesuré", r.heyHeard && r.cue == null);
        expect("13 : accepté comme avant (" + r.reason + ")", r.accepted() && r.flags().equals("a1 b1 c1 d1 e1 f1"));
        expect("13 : raison inchangée (accepté, sans mention du hey)", r.reason.startsWith("formule : accepté (appel ")
                && !r.reason.contains("hey ("));
        List<WakeDecision.Word> lowConf = Arrays.asList(w("et", 0.3, 0.80, 1.05), w("jarvis", 0.5, 1.10, 1.50));
        PhraseRule.Report rc = eval(lowConf, audio);
        expect("13 : verdict refusé inchangé pour une autre cause", !rc.accepted() && rc.heyHeard
                && rc.reason.startsWith("formule : confiance nom") && !rc.heyOnlyRefusal());
        expect("13 : ancien constructeur de rapport = f à 1", new PhraseRule.Report(true, true, true, true, true, 0, 1.0,
                1.0, 1.0, null, "x").heyHeard);
    }

    // ---- lignes de journal

    private static void journalCases() {
        expect("démarrage : constantes", HeyCue.describe().equals("indice hey repli avance 80-450 ms, durée 560-1000 ms"));
        short[] burst = voice(nameOnly(), 970, 1170, HEY);
        String diag = WakeDiag.phrase(jarvis(), burst, WakeName.DEFAULT);
        expect("diag2 : drapeaux a à f", diag.contains("tests=a1 b1 c1 d1 e1 f1"));
        HeyCue.Measure mb = measure(burst);
        expect("diag2 : champ hey= (" + diag + ")", mb.levelLimit > 0 && mb.peak > mb.levelLimit
                && diag.endsWith(" hey=av200/dur590/nom390/voisé200/lim" + mb.levelLimit + "/pic" + mb.peak + "/repli/f1 seuil=80"));
        String refusedDiag = WakeDiag.phrase(jarvis(), nameOnly(), WakeName.DEFAULT);
        HeyCue.Measure ma = measure(nameOnly());
        expect("diag2 refus : f0", refusedDiag.endsWith(" hey=av0/dur390/nom390/voisé0/lim" + ma.levelLimit + "/pic"
                + ma.peak + "/repli/f0 seuil=85")
                && refusedDiag.contains(" f0 hey="));
        String callDiag = WakeDiag.phrase(Arrays.asList(w("et", 0.3, 0.80, 1.05), w("jarvis", 1.0, 1.10, 1.50)),
                base(), WakeName.DEFAULT);
        expect("diag2 : pas de champ hey= quand un mot d'appel précède", !callDiag.contains("hey=av")
                && callDiag.endsWith(" seuil=85"));
    }

    // ---- compteurs durables

    private static void trailCases() {
        HeyCue.Trail t = new HeyCue.Trail();
        expect("suite : un refus par hey", t.onVerdict(1000, false, true) == HeyCue.Trail.REFUSED);
        expect("suite : accepté 10 000 ms après = répété (inclusif)", t.onVerdict(11000, true, false)
                == HeyCue.Trail.REPEATED);
        expect("suite : un seul décompte", t.onVerdict(11500, true, false) == HeyCue.Trail.NONE);
        t.onVerdict(20000, false, true);
        expect("suite : accepté 10 001 ms après = rien", t.onVerdict(30001, true, false) == HeyCue.Trail.NONE);
        t.onVerdict(40000, false, true);
        expect("suite : autre refus entre deux = rien", t.onVerdict(41000, false, false) == HeyCue.Trail.NONE);
        expect("suite : puis accepté en moins de 10 s = répété", t.onVerdict(45000, true, false) == HeyCue.Trail.REPEATED);
        expect("suite : accepté sans refus avant = rien", new HeyCue.Trail().onVerdict(5, true, false) == HeyCue.Trail.NONE);
        WakeStats stats = new WakeStats("2026-11-28");
        stats.addHeyRefused();
        stats.addHeyRefused();
        stats.addHeyRepeated();
        WakeStats.Snapshot snap = stats.snapshot();
        expect("compteurs durables dans la ligne N", snap.get("N", "refus_hey") == 2
                && snap.get("N", "refus_hey_puis_ok10") == 1);
        WakeStats again = new WakeStats("2026-11-28");
        again.merge(snap);
        expect("compteurs : fusion sans perte", again.snapshot().get("N", "refus_hey") == 2
                && again.snapshot().get("N", "refus_hey_puis_ok10") == 1);
    }
}
