package app.jarvis.pocket;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Banc PC (java pur) du repli de la fenêtre « parle » (1.50, lot 2) : découpe des segments voisés ({@link VoicedSegmenter}),
 * compteur de replis, tampon et règle d'acceptation ({@link PresenceFallback}). Audio synthétique : un bloc de 1 280
 * échantillons (80 ms) dont le niveau efficace est celui demandé.
 * usage : PresenceFallbackCheck
 */
public final class PresenceFallbackCheck {
    private static final int BLOCK = 1280;
    private static final int BEEP_END = 400 * 16;
    private static final int LOUD = 2000;
    private static final int QUIET = 50;
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        silence();
        continuousNoiseAfterSilence();
        continuousLoudNoiseFromTheStart();
        continuousNoiseThreeSeconds();
        segmentCap();
        immediateAnswerThenQuiet();
        answerAtBlockFourThenQuiet();
        speechCoveringTheEchoRefused();
        segmentTooShort();
        shortestValidSegment();
        parleAloneAccepted();
        leadWordRefused();
        decoyAndUnknownRefused();
        lowConfidenceRefused();
        thirdSegmentNotVerified();
        speechDuringBeepIgnored();
        closeWithSegmentInProgress();
        closeCountsInTheTwo();
        closeWithNothingToVerify();
        marginBeforeSegment();
        startRuleRefusesSwallowedLeadWord();
        wordAt042Refused();
        decisionDescribed();
        stepOnRealWindow();
        clearErasesBuffer();
        logLine();
        windowResolve();
        System.out.println(failures == 0 ? "PresenceFallbackCheck OK (" + cases + " cas)"
                : "PresenceFallbackCheck : " + failures + " échec(s) sur " + cases + " cas");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static short[] audio(int level) {
        short[] out = new short[BLOCK];
        for (int i = 0; i < BLOCK; i++) {
            out[i] = (short) ((i & 1) == 0 ? level : -level);
        }
        return out;
    }

    /** Fenêtre simulée : bip fini à BEEP_END, huit secondes de blocs. */
    private static final class Sim {
        final PresenceFallback fb = new PresenceFallback(BEEP_END, (8000 + 1000) * 16L);
        long next;
        int requests;
        PresenceFallback.Request last;

        /** Un bloc ; rend la demande de vérification éventuelle (comme PresenceTap.onBlock). */
        PresenceFallback.Request block(int level) {
            fb.feed(next, audio(level));
            next += BLOCK;
            PresenceFallback.Request r = fb.takeDue();
            if (r != null) {
                requests++;
                last = r;
            }
            return r;
        }

        void blocks(int level, int count) {
            for (int i = 0; i < count; i++) {
                block(level);
            }
        }

        /** Avance jusqu'à la fin du bip, en blocs calmes (non comptés dans les demandes). */
        Sim afterBeep() {
            next = BEEP_END;
            return this;
        }
    }

    private static void silence() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 100);
        expect("silence : aucune vérification", sim.requests == 0);
        expect("silence : rien à la fermeture", sim.fb.closeRequest() == null);
        expect("silence : repli non tenté, parole 0 ms", sim.fb.attempts() == 0 && sim.fb.speechMs() == 0);
    }

    private static void continuousNoiseAfterSilence() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 12);
        sim.blocks(LOUD, 80);
        expect("bruit continu : aucune fin de segment, aucune vérification en cours de fenêtre", sim.requests == 0);
        PresenceFallback.Request close = sim.fb.closeRequest();
        expect("bruit continu (plus de 1,6 s) : segment trop long, jamais vérifié à la fermeture", close == null
                && sim.fb.attempts() == 0);
        expect("bruit continu : la parole comptée est celle des blocs voisés", sim.fb.speechMs() == 80 * 80);
    }

    private static void continuousLoudNoiseFromTheStart() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 2);                       // l'écho du bip, calme
        sim.blocks(LOUD, 98);                       // bruit continu sans fin de segment
        expect("bruit continu fort : aucune fin de segment, aucune vérification", sim.requests == 0);
        expect("bruit continu fort : segment trop long, rien à la fermeture", sim.fb.closeRequest() == null);
        expect("bruit continu fort : aucun repli consommé", sim.fb.attempts() == 0);
    }

    private static void continuousNoiseThreeSeconds() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 12);
        sim.blocks(LOUD, 38);                       // 3 040 ms de bruit voisé
        expect("bruit voisé de 3 s : closeRequest rend null (jamais vérifié)", sim.fb.closeRequest() == null);
        expect("bruit voisé de 3 s : aucun appel Vosk compté", sim.fb.attempts() == 0);
    }

    private static void segmentCap() {
        Sim ok = new Sim().afterBeep();
        ok.blocks(QUIET, 12);
        ok.blocks(LOUD, 20);                        // 1 600 ms : au plafond, encore vérifié
        ok.blocks(QUIET, 8);
        expect("segment de 1 600 ms : vérifié", ok.requests == 1);
        Sim over = new Sim().afterBeep();
        over.blocks(QUIET, 12);
        over.blocks(LOUD, 21);                      // 1 680 ms : trop long
        over.blocks(QUIET, 8);
        expect("segment de 1 680 ms : trop long, jamais vérifié", over.requests == 0 && over.fb.closeRequest() == null);
        over.blocks(QUIET, 4);
        over.blocks(LOUD, 5);
        over.blocks(QUIET, 8);
        expect("après un segment trop long, un segment normal est vérifié", over.requests == 1);
    }

    private static void immediateAnswerThenQuiet() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 2);                       // écho du bip
        sim.blocks(LOUD, 6);                        // réponse dès le premier bloc après l'écho
        PresenceFallback.Request r = null;
        for (int i = 0; i < 10 && r == null; i++) {
            r = sim.block(QUIET);
        }
        expect("réponse dès le premier bloc après l'écho puis calme : 1 demande", r != null && sim.requests == 1);
        expect("réponse immédiate : l'audio ne remonte pas avant la fin du bip", r != null && r.audioStart >= BEEP_END);
    }

    private static void answerAtBlockFourThenQuiet() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 4);
        sim.blocks(LOUD, 6);                        // blocs 4 à 9
        for (int i = 0; i < 10; i++) {
            sim.block(QUIET);
        }
        expect("parle aux blocs 4 à 9 puis calme : 1 demande", sim.requests == 1 && sim.fb.speechMs() == 480);
    }

    private static void speechCoveringTheEchoRefused() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(LOUD, 8);                        // parole commencée pendant le bip, qui déborde après l'écho
        for (int i = 0; i < 10; i++) {
            sim.block(QUIET);
        }
        expect("parole pendant le bip qui déborde après l'écho : refusée", sim.requests == 0 && sim.fb.closeRequest() == null);
        Sim echoOnly = new Sim().afterBeep();
        echoOnly.blocks(LOUD, 1);
        echoOnly.blocks(QUIET, 1);
        echoOnly.blocks(QUIET, 10);
        echoOnly.blocks(LOUD, 5);
        for (int i = 0; i < 10; i++) {
            echoOnly.block(QUIET);
        }
        expect("écho fort mais parole plus tard : vérifiée", echoOnly.requests == 1);
    }

    private static void segmentTooShort() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 12);
        sim.blocks(LOUD, 2);     // 160 ms
        sim.blocks(QUIET, 10);
        expect("segment de 160 ms : trop court, aucune vérification", sim.requests == 0);
        expect("segment trop court : rien à la fermeture", sim.fb.closeRequest() == null);
    }

    private static void shortestValidSegment() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 12);
        sim.blocks(LOUD, 3);     // 240 ms
        sim.blocks(QUIET, 6);    // 480 ms : pas encore
        expect("240 ms voisés puis 480 ms de calme : segment pas encore fini", sim.requests == 0);
        sim.block(QUIET);        // 560 ms
        expect("240 ms voisés puis 500 ms de calme : une vérification", sim.requests == 1);
    }

    private static PresenceFallback.Request oneSegment(Sim sim) {
        sim.blocks(QUIET, 12);
        sim.blocks(LOUD, 5);
        PresenceFallback.Request got = null;
        for (int i = 0; i < 8 && got == null; i++) {
            got = sim.block(QUIET);
        }
        return got;
    }

    private static PresenceFallback.Decision decideAt(PresenceFallback.Request r, String[] words, double conf, int offsetMs) {
        Double[] c = new Double[words.length];
        Arrays.fill(c, conf);
        double start = (r.speechIndex + offsetMs * 16L) / 16000.0;
        return PresenceFallback.decide(Arrays.asList(words), Arrays.asList(c), start, null, r);
    }

    private static boolean decide(PresenceFallback.Request r, String[] words, double conf) {
        return decideAt(r, words, conf, 0).accepted;
    }

    private static PresenceFallback.Request request() {
        return oneSegment(new Sim().afterBeep());
    }

    private static void parleAloneAccepted() {
        PresenceFallback.Request r = request();
        expect("segment complet : demande rendue, tentative 1", r != null && r.attempt == 1 && r.audio.length > 0);
        expect("la marge de 300 ms précède le segment dans l'audio", r.speechIndex == 300 * 16);
        expect("« parle » seul, confiance 0,95, début du segment : accepté", decide(r, new String[] {"parle"}, 0.95));
        expect("« parle » seul, confiance 0,80 (seuil) : accepté", decide(r, new String[] {"parle"}, 0.80));
        expect("« parle » à 80 ms du début du segment : accepté", decideAt(r, new String[] {"parle"}, 0.95, 80).accepted);
        expect("« parle » à 80 ms avant le début du segment : accepté", decideAt(r, new String[] {"parle"}, 0.95, -80).accepted);
    }

    private static void leadWordRefused() {
        PresenceFallback.Request r = request();
        String[] twoWords = {"jarvis", "parle"};
        expect("référence : la règle de l'étage 2 accepterait « jarvis parle »", PresenceDecision.accepts(
                Arrays.asList(twoWords), Arrays.asList(1.0, 1.0), true));
        expect("mot de tête (jarvis parle) : refusé dans le repli", !decide(r, twoWords, 1.0));
        expect("mot de tête inconnu ([unk] parle) : refusé", !decide(r, new String[] {"[unk]", "parle"}, 1.0));
        expect("deux fois « parle » : refusé", !decide(r, new String[] {"parle", "parle"}, 1.0));
    }

    private static void decoyAndUnknownRefused() {
        PresenceFallback.Request r = request();
        List<String> decoys = PresenceDecision.decoys();
        boolean any = false;
        for (String d : decoys) {
            any |= decide(r, new String[] {d}, 1.0);
        }
        expect("leurre seul (les " + decoys.size() + " leurres) : refusé", !any);
        expect("[unk] seul : refusé", !decide(r, new String[] {"[unk]"}, 1.0));
        expect("aucun mot : refusé", !decide(r, new String[] {}, 1.0));
    }

    private static void lowConfidenceRefused() {
        PresenceFallback.Request r = request();
        expect("« parle » à 0,79 : refusé (seuil non assoupli)", !decide(r, new String[] {"parle"}, 0.79));
        expect("« parle » sans confiance : refusé", !PresenceFallback.decide(Arrays.asList("parle"),
                Collections.<Double>emptyList(), r.speechIndex / 16000.0, null, r).accepted);
    }

    /** « tu parles » / « on parle » : la grammaire avale le mot de tête, « parle » arrive après le début de la parole. */
    private static void startRuleRefusesSwallowedLeadWord() {
        PresenceFallback.Request r = request();
        expect("« parle » daté à +200 ms du début de la parole (mot de tête avalé) : refusé",
                !decideAt(r, new String[] {"parle"}, 1.0, 200).accepted);
        expect("« parle » daté 200 ms avant le début de la parole : refusé", !decideAt(r, new String[] {"parle"}, 1.0, -200).accepted);
        expect("« parle » sans horodatage : refusé", !PresenceFallback.decide(Arrays.asList("parle"), Arrays.asList(1.0),
                Double.NaN, null, r).accepted);
        expect("« parle » horodaté négatif : refusé", !PresenceFallback.decide(Arrays.asList("parle"), Arrays.asList(1.0),
                -1.0, null, r).accepted);
    }

    /** Mot daté à 0,42 s dans l'audio du repli : 120 ms après le début de la parole (300 ms de marge) : refusé. */
    private static void wordAt042Refused() {
        PresenceFallback.Request r = request();
        PresenceFallback.Decision d = PresenceFallback.decide(Arrays.asList("parle"), Arrays.asList(1.0), 0.42, null, r);
        expect("mot daté à 0,42 s (marge 300 ms) : refusé, début non, mot seul oui", !d.accepted && d.onlyParle && !d.startOk);
        expect("mot daté à 0,42 s : décalage lu +120 ms", d.startOffsetMs == 120);
    }

    private static void decisionDescribed() {
        PresenceFallback.Request r = request();
        String ok = decideAt(r, new String[] {"parle"}, 1.0, 0).describe();
        String multi = decideAt(r, new String[] {"parle", "parle"}, 1.0, 0).describe();
        String untimed = PresenceFallback.decide(Arrays.asList("parle"), Arrays.asList(1.0), Double.NaN, null, r).describe();
        expect("journal du repli : mot seul oui, début ok", ok.equals("mot seul oui, début ok (mot à +0 ms du début de la parole)"));
        expect("journal du repli : plusieurs mots", multi.startsWith("mot seul non, début ok"));
        expect("journal du repli : non horodaté", untimed.equals("mot seul oui, début non (non horodaté)"));
    }

    private static void stepOnRealWindow() {
        PresenceWindow w = openWindow();
        PresenceFallback.Step s = PresenceFallback.apply(w, true, false, false);
        expect("branchement : accepté en fenêtre -> ACCEPTED et fermeture", w.result() == PresenceWindow.Result.ACCEPTED
                && s.resolve && s.finish);
        PresenceFallback.apply(w, false, true, false);
        expect("branchement : aucune seconde livraison après la fermeture", w.result() == PresenceWindow.Result.ACCEPTED);

        w = openWindow();
        s = PresenceFallback.apply(w, false, true, false);
        expect("branchement : refus du contrôle de voix -> REJECTED et fermeture", w.result() == PresenceWindow.Result.REJECTED
                && s.resolve && s.finish);

        w = openWindow();
        s = PresenceFallback.apply(w, false, false, false);
        expect("branchement : repli refusé sans phrase -> fenêtre ouverte", !w.done() && !s.resolve && !s.finish);

        w = openWindow();
        w.onBlock(0f, 0.9f, 400 + 8000);
        s = PresenceFallback.apply(w, true, false, true);
        expect("branchement : accepté à la fermeture -> ACCEPTED, la fermeture suit seule", w.result()
                == PresenceWindow.Result.ACCEPTED && s.resolve && !s.finish);

        w = openWindow();
        w.onBlock(0f, 0.9f, 400 + 8000);
        s = PresenceFallback.apply(w, false, false, true);
        expect("branchement : refusé à la fermeture -> NOTHING inchangé", w.result() == PresenceWindow.Result.NOTHING && !s.resolve);

        w = openWindow();
        w.interrupt();
        PresenceFallback.apply(w, true, false, false);
        expect("branchement : INTERRUPTED inchangé", w.result() == PresenceWindow.Result.INTERRUPTED);
    }

    private static void thirdSegmentNotVerified() {
        Sim sim = new Sim().afterBeep();
        PresenceFallback.Request a = oneSegment(sim);
        PresenceFallback.Request b = oneSegment(sim);
        PresenceFallback.Request c = oneSegment(sim);
        expect("2 segments : 2 vérifications (tentatives 1 et 2)", a != null && b != null && a.attempt == 1 && b.attempt == 2);
        expect("3e segment : non vérifié", c == null && sim.requests == 2);
        expect("3e segment : rien à la fermeture non plus", sim.fb.closeRequest() == null);
        expect("compteur : 2 replis tentés", sim.fb.attempts() == 2);
    }

    private static void speechDuringBeepIgnored() {
        PresenceFallback fb = new PresenceFallback(BEEP_END, 9000 * 16L);
        PresenceFallback.Request any = null;
        long at = 0;
        for (int i = 0; i < 5; i++) {              // 0..6400 : le bip, voix forte
            fb.feed(at, audio(LOUD));
            at += BLOCK;
            any = any != null ? any : fb.takeDue();
        }
        for (int i = 0; i < 30; i++) {
            fb.feed(at, audio(QUIET));
            at += BLOCK;
            any = any != null ? any : fb.takeDue();
        }
        expect("parole pendant le bip : ignorée, aucune vérification", any == null && fb.closeRequest() == null);
        expect("parole pendant le bip : non comptée", fb.speechMs() == 0);
    }

    private static void closeWithSegmentInProgress() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 12);
        sim.blocks(LOUD, 4);
        sim.blocks(QUIET, 2);                       // 160 ms de calme : le segment est en cours
        expect("segment en cours : rien avant la fermeture", sim.requests == 0);
        PresenceFallback.Request close = sim.fb.closeRequest();
        expect("segment en cours : une dernière vérification à la fermeture", close != null && close.attempt == 1);
        expect("segment en cours : l'audio couvre la parole (>= 320 ms)", close != null && close.audio.length >= 5120);
        expect("fermeture : une seule demande", sim.fb.closeRequest() == null);
    }

    private static void closeCountsInTheTwo() {
        Sim sim = new Sim().afterBeep();
        oneSegment(sim);
        oneSegment(sim);
        sim.blocks(LOUD, 4);
        expect("2 replis faits : le segment en cours n'est pas vérifié à la fermeture", sim.fb.closeRequest() == null);

        Sim one = new Sim().afterBeep();
        oneSegment(one);
        one.blocks(LOUD, 4);
        PresenceFallback.Request close = one.fb.closeRequest();
        expect("1 repli fait : la fermeture est le 2e", close != null && close.attempt == 2 && one.fb.attempts() == 2);
    }

    private static void closeWithNothingToVerify() {
        Sim sim = new Sim().afterBeep();
        oneSegment(sim);
        sim.blocks(QUIET, 20);
        expect("segment déjà vérifié puis calme : rien à la fermeture", sim.fb.closeRequest() == null);
    }

    private static void marginBeforeSegment() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 12);                       // la parole commence à BEEP_END + 12 blocs
        long segStart = BEEP_END + 12L * BLOCK;
        sim.blocks(LOUD, 5);
        PresenceFallback.Request r = null;
        for (int i = 0; i < 8 && r == null; i++) {
            r = sim.block(QUIET);
        }
        expect("marge : la demande commence 300 ms avant la parole", r != null && r.audioStart == segStart - 300 * 16);
        Sim e2 = new Sim().afterBeep();
        e2.blocks(QUIET, 4);                         // bruit mesuré, puis parole à 320 ms du bip
        e2.blocks(LOUD, 5);
        PresenceFallback.Request r2 = null;
        for (int i = 0; i < 8 && r2 == null; i++) {
            r2 = e2.block(QUIET);
        }
        expect("marge : jamais avant la fin du bip", r2 != null && r2.audioStart >= BEEP_END);
    }

    private static void clearErasesBuffer() {
        Sim sim = new Sim().afterBeep();
        sim.blocks(QUIET, 12);
        sim.blocks(LOUD, 4);
        sim.fb.clear();
        expect("effacement : tampon vide et plus de demande", sim.fb.cleared() && sim.fb.closeRequest() == null);
        sim.block(LOUD);
        expect("effacement : plus rien n'est gardé ensuite", sim.fb.cleared() && sim.fb.takeDue() == null);
    }

    private static PresenceWindow openWindow() {
        PresenceWindow w = new PresenceWindow(8000);
        w.askBeep();
        w.onBeep(400, BEEP_END);
        return w;
    }

    private static void windowResolve() {
        PresenceWindow w = openWindow();
        w.onBlock(0f, 0.9f, 1000);
        w.resolveByFallback(true);
        expect("fenêtre : repli accepté en cours de fenêtre -> ACCEPTED", w.done() && w.result() == PresenceWindow.Result.ACCEPTED);
        w = openWindow();
        w.resolveByFallback(false);
        expect("fenêtre : repli refusé par le contrôle de voix -> REJECTED", w.result() == PresenceWindow.Result.REJECTED);
        w = openWindow();
        w.onBlock(0f, 0.9f, 400 + 8000);
        expect("fenêtre : délai sans repli -> NOTHING", w.result() == PresenceWindow.Result.NOTHING);
        w.resolveByFallback(true);
        expect("fenêtre : dernière vérification à la fermeture -> ACCEPTED", w.result() == PresenceWindow.Result.ACCEPTED);
        w = openWindow();
        w.interrupt();
        w.resolveByFallback(true);
        expect("fenêtre : interrompue (appel, carte, STOP) reste INTERRUPTED", w.result() == PresenceWindow.Result.INTERRUPTED);
    }

    private static void logLine() {
        String line = PresenceFallback.closeLine(0.874, 0.906, 2979, 640, 2, "NOTHING");
        expect("journal : meilleur score, seuil, niveau, parole, repli, verdict", line.equals(
                "fenêtre « parle » : meilleur score 0.874 (seuil 0.906), niveau max 2979, parole 640 ms, "
                        + "repli tenté 2 fois, verdict NOTHING"));
        expect("journal : repli non tenté", PresenceFallback.closeLine(0.1, 0.9, 10, 0, 0, "NOTHING").contains("repli non,"));
        expect("journal : repli tenté 1 fois", PresenceFallback.closeLine(0.1, 0.9, 10, 0, 1, "ACCEPTED").contains(
                "repli tenté 1 fois"));
    }
}
