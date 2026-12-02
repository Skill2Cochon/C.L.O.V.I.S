package app.clovis.pocket;

import app.clovis.pocket.PresenceWindow.Result;
import app.clovis.pocket.PresenceWindow.Step;

/**
 * Banc d'essai PC (hors APK) de {@link PresenceWindow} et {@link PresenceEngine} : fenêtre d'écoute du mot « parle », temps
 * simulé. Cas texte, fonctions pures. usage : PresenceWindowCheck
 */
public final class PresenceWindowCheck {
    private static final float THR = 0.9f;
    private static final long WINDOW = 8000;
    private static int failures;

    public static void main(String[] args) {
        beepAtOpen();
        scoring();
        endings();
        skipped();
        engine();
        System.out.println(failures == 0 ? "PresenceWindowCheck OK" : "PresenceWindowCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    /** Fenêtre ouverte, bip demandé à l'ouverture et fini à 1300 ms. Renvoie la fenêtre prête à écouter. */
    private static PresenceWindow listening() {
        PresenceWindow window = new PresenceWindow(WINDOW);
        window.askBeep();
        window.onBeep(1300, 20800);
        return window;
    }

    private static void beepAtOpen() {
        PresenceWindow window = new PresenceWindow(WINDOW);
        expect("askBeep : vrai à l'ouverture", window.askBeep());
        expect("askBeep : une seule fois", !window.askBeep());
        expect("onBlock ne rend jamais de bip : LISTENING", window.onBlock(0f, THR, 80) == Step.LISTENING);
        expect("... même longtemps après (plus d'abandon à la chauffe)", window.onBlock(0f, THR, 5000) == Step.LISTENING
                && window.result() == null);
        PresenceWindow done = new PresenceWindow(WINDOW);
        done.interrupt();
        expect("fenêtre finie : pas de bip", !done.askBeep());
        PresenceWindow early = new PresenceWindow(WINDOW);
        early.askBeep();
        expect("score haut avant la fin du bip enregistrée : ignoré", early.onBlock(0.99f, THR, 100) == Step.LISTENING);
        expect("... pas de pastIgnore avant onBeep", !early.pastIgnore(5000));
        PresenceWindow ignore = listening();
        expect("pastIgnore : avant beepEnd + 150", !ignore.pastIgnore(1300 + 149));
        expect("pastIgnore : pile à beepEnd + 150", ignore.pastIgnore(1300 + 150));
        expect("pastIgnore : après", ignore.pastIgnore(1300 + 400));
    }

    private static void scoring() {
        PresenceWindow window = listening();
        expect("quietUntilSample = échantillons + 150 ms (2400)", window.quietUntilSample() == 20800 + 2400);
        expect("beepEndSample = échantillons du bip, sans les 150 ms (1.33 bis)", window.beepEndSample() == 20800);
        expect("beepEndSample = 0 tant que le bip n'est pas fini", new PresenceWindow(8000).beepEndSample() == 0);
        expect("score haut pendant le bip + 150 ms : ignoré", window.onBlock(0.99f, THR, 1300 + 100) == Step.LISTENING);
        expect("score bas : rien", window.onBlock(0.5f, THR, 1300 + 200) == Step.LISTENING);
        for (long delay : new long[] {300, 800, 1500}) {
            PresenceWindow w = listening();
            expect("« parle » " + delay + " ms après le bip : VERIFY_DUE",
                    w.onBlock(0.95f, THR, 1300 + delay) == Step.VERIFY_DUE);
        }
        PresenceWindow once = listening();
        once.onBlock(0.95f, THR, 2000);
        expect("pas de seconde vérification pendant la première", once.onBlock(0.97f, THR, 2080) == Step.LISTENING);
        once.onVerified(false);
        expect("rejet : REJECTED", once.result() == Result.REJECTED);
        expect("fenêtre fermée après le rejet", once.onBlock(0.99f, THR, 2200) == Step.DONE);
        PresenceWindow accepted = listening();
        accepted.onBlock(0.95f, THR, 2000);
        accepted.onVerified(true);
        expect("accepté : ACCEPTED", accepted.result() == Result.ACCEPTED);
    }

    private static void endings() {
        PresenceWindow window = listening();
        expect("juste avant beepEnd + fenêtre : LISTENING", window.onBlock(0.1f, THR, 1300 + WINDOW - 1) == Step.LISTENING);
        expect("à beepEnd + fenêtre : DONE", window.onBlock(0.1f, THR, 1300 + WINDOW) == Step.DONE);
        expect("rien entendu : NOTHING", window.result() == Result.NOTHING);
        PresenceWindow interrupted = listening();
        expect("résultat null avant la fin", interrupted.result() == null);
        interrupted.interrupt();
        expect("interrupt : INTERRUPTED", interrupted.result() == Result.INTERRUPTED);
        PresenceWindow late = listening();
        late.onBlock(0.95f, THR, 8000);
        late.onBlock(0.1f, THR, 1300 + WINDOW + 500);
        expect("vérification en cours à l'échéance : pas NOTHING", late.result() == null);
        late.onVerified(true);
        expect("... et son résultat prévaut", late.result() == Result.ACCEPTED);
        PresenceWindow done = listening();
        done.interrupt();
        done.onVerified(true);
        expect("résultat figé après la fin", done.result() == Result.INTERRUPTED);
    }

    /** Blocs sautés (lus après un déclenchement du mot d'éveil) : déclenchement retenu, lancé au rejet de « Jarvis ». */
    private static void skipped() {
        PresenceWindow window = listening();
        expect("bloc sauté bas : rien", window.onBlock(0.5f, THR, 2000, true) == Step.LISTENING);
        expect("pic seulement sur bloc sauté : retenu (VERIFY_DUE)", window.onBlock(0.95f, THR, 2080, true) == Step.VERIFY_DUE);
        expect("bloc sauté suivant haut : pas retenu deux fois", window.onBlock(0.97f, THR, 2160, true) == Step.LISTENING);
        expect("retenu : pas de résultat", window.result() == null);
        expect("« Jarvis » rejeté : vérification lancée", window.takePending());
        expect("une seule fois", !window.takePending());
        expect("pas de seconde vérification ensuite", window.onBlock(0.99f, THR, 2400) == Step.LISTENING);
        window.onVerified(true);
        expect("vérification retenue acceptée : ACCEPTED", window.result() == Result.ACCEPTED);
        PresenceWindow fallBack = listening();
        fallBack.onBlock(0.95f, THR, 2080, true);
        expect("retenu puis bloc normal : VERIFY_DUE (score retombé)", fallBack.onBlock(0.1f, THR, 2500) == Step.VERIFY_DUE);
        expect("... et plus rien à reprendre", !fallBack.takePending());
        PresenceWindow beep = listening();
        expect("bloc sauté pendant le bip : rien", beep.onBlock(0.99f, THR, 1200, true) == Step.LISTENING);
        expect("bloc sauté dans les 150 ms : rien", beep.onBlock(0.99f, THR, 1300 + 149, true) == Step.LISTENING);
        expect("... rien de retenu", !beep.takePending());
        PresenceWindow warm = new PresenceWindow(WINDOW);
        warm.askBeep();
        expect("bloc sauté avant la fin du bip enregistrée : rien", warm.onBlock(0.99f, THR, 900, true) == Step.LISTENING);
        expect("... ni abandon après 2 s", warm.onBlock(0.99f, THR, 2500, true) == Step.LISTENING && warm.result() == null);
        expect("... rien de retenu", !warm.takePending());
        PresenceWindow late = listening();
        expect("bloc sauté après l'échéance : pas de NOTHING", late.onBlock(0.1f, THR, 1300 + WINDOW, true) == Step.LISTENING
                && late.result() == null);
        expect("... le bloc normal suivant ferme (NOTHING)", late.onBlock(0.1f, THR, 1300 + WINDOW + 80) == Step.DONE
                && late.result() == Result.NOTHING);
        PresenceWindow wake = listening();
        wake.onBlock(0.95f, THR, 2080, true);
        wake.interrupt();
        expect("« Jarvis » accepté : INTERRUPTED", wake.result() == Result.INTERRUPTED);
        expect("... déclenchement retenu abandonné", !wake.takePending());
        PresenceWindow busy = listening();
        busy.onBlock(0.95f, THR, 2000);
        expect("vérification en cours : bloc sauté ne retient rien", busy.onBlock(0.99f, THR, 2080, true) == Step.LISTENING
                && !busy.takePending());
    }

    private static VoiceprintMatcher.Voiceprint print() {
        float[] template = new float[VoiceprintMatcher.EMBEDDING_SIZE];
        template[0] = 1f;
        String zeros = "0";
        StringBuilder row = new StringBuilder("[1");
        for (int i = 1; i < VoiceprintMatcher.EMBEDDING_SIZE; i++) {
            row.append(',').append(zeros);
        }
        row.append(']');
        String json = "{\"version\":1,\"span\":1,\"threshold\":0.9,\"posLow\":0.95,\"negMax\":0.8,\"clips\":3,"
                + "\"createdMs\":1,\"templates\":[" + row + "]}";
        return VoiceprintMatcher.Voiceprint.fromJson(json);
    }

    private static void engine() {
        PresenceEngine engine = new PresenceEngine(print());
        expect("seuil = seuil étalonné, sans relâchement", Math.abs(engine.threshold() - 0.9f) < 1e-6f);
        float[] match = new float[VoiceprintMatcher.EMBEDDING_SIZE];
        match[0] = 1f;
        expect("pas chaud au départ", !engine.warm());
        float lastScore = 0f;
        boolean zeroDuringIgnore = true;
        for (int i = 1; i <= VoiceprintMatcher.IGNORED_BLOCKS; i++) {
            lastScore = engine.score(match);
            zeroDuringIgnore &= lastScore == 0f;
        }
        expect("score 0 pendant les blocs ignorés", zeroDuringIgnore);
        expect("pas chaud après IGNORED_BLOCKS blocs", !engine.warm());
        float score = engine.score(match);
        expect("chaud au bloc IGNORED_BLOCKS + 1", engine.warm());
        expect("embedding identique au gabarit : score ~1", score > 0.99f);
        engine.reset();
        expect("reset : plus chaud", !engine.warm());
        expect("reset : score 0 à nouveau", engine.score(match) == 0f);
    }
}
