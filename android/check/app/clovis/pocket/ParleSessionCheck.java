package app.clovis.pocket;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Banc PC de {@link ParleSession} (1.48, lot B, L9) : fenêtre « parle » en grammaire fermée seule, sans micro ni modèle.
 * Le vérificateur et le contrôle de voix sont des doubles ; les blocs sont des constantes de 80 ms (RMS = amplitude).
 * Compilé avec le jar Vosk (comme {@code PresenceVerifyCheck}) : {@link PresenceVerifier.Outcome} le référence.
 */
public final class ParleSessionCheck {
    private static final int BLOCK = 1280;
    private static final long BEEP_END = 120 * 16;
    private static final long WINDOW = ParleSession.windowSamples();
    private static int failures;
    private static int cases;

    /** Vérificateur de banc : rend toujours les mêmes mots, compte les appels, garde la longueur du segment. */
    private static final class FakeVerifier implements ParleSession.Verifier {
        final List<String> words;
        final List<Double> confs;
        final AtomicInteger calls = new AtomicInteger();
        volatile int lastLength;
        final boolean throwing;

        FakeVerifier(List<String> words, List<Double> confs, boolean throwing) {
            this.words = words;
            this.confs = confs;
            this.throwing = throwing;
        }

        @Override
        public PresenceVerifier.Outcome verify(short[] audio) {
            calls.incrementAndGet();
            lastLength = audio.length;
            if (throwing) {
                throw new IllegalStateException("banc");
            }
            return new PresenceVerifier.Outcome(words, confs);
        }
    }

    private static final class FakeGate implements ParleSession.Gate {
        final CommandGate.Verdict verdict;
        final AtomicInteger calls = new AtomicInteger();
        volatile int lastLength;

        FakeGate(CommandGate.Verdict verdict) {
            this.verdict = verdict;
        }

        @Override
        public CommandGate.Verdict check(short[] segment) {
            calls.incrementAndGet();
            lastLength = segment.length;
            return verdict;
        }
    }

    public static void main(String[] args) {
        noSpeech();
        acceptedSegment();
        confidenceBoundary();
        oneVerificationOnly();
        beepZoneIgnored();
        speechBounded();
        voiceControl();
        verifierFailure();
        interruption();
        wordRules();
        noiseFloorRaisesLimit();
        noBeep();
        shortSpeechNotJudged();
        System.out.println(failures == 0 ? "ParleSessionCheck OK (" + cases + " cas)"
                : "ParleSessionCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    // ---- scénarios

    private static void noSpeech() {
        FakeVerifier v = parle(0.95);
        ParleSession s = session(v, new FakeGate(CommandGate.Verdict.ACCEPT));
        feed(s, 0, 200);
        expect("aucune parole : NOTHING", s.done() && s.result() == PresenceWindow.Result.NOTHING);
        expect("aucune parole : aucune vérification", v.calls.get() == 0 && s.verifications() == 0);
        expect("aucune parole : pas de ligne de vérification", s.logLine().isEmpty());
    }

    private static void acceptedSegment() {
        FakeVerifier v = parle(0.90);
        FakeGate g = new FakeGate(CommandGate.Verdict.ACCEPT);
        ParleSession s = session(v, g);
        feed(s, 0, 20);                 // calme, après le bip et son écho
        feed(s, 3000, 6);               // « parle »
        feed(s, 0, 4);                  // 4 blocs calmes : pas encore la fin
        expect("400 ms de calme pas atteints : la fenêtre reste ouverte", !s.done());
        feed(s, 0, 1);                  // 5e bloc : 400 ms
        expect("parle bien reconnu : ACCEPTED", s.done() && s.result() == PresenceWindow.Result.ACCEPTED);
        expect("segment = 400 ms avant + parole + 400 ms de calme", v.lastLength == 5 * BLOCK + 6 * BLOCK + 5 * BLOCK);
        expect("le contrôle de voix reçoit le même segment", g.calls.get() == 1 && g.lastLength == v.lastLength);
        expect("aucune phrase de refus", s.refusalPhrase() == null);
        expect("la ligne de journal ne porte ni mot ni audio", !s.logLine().isEmpty() && !s.logLine().contains("[")
                && s.logLine().contains("grammaire seule"));
    }

    private static void confidenceBoundary() {
        for (double[] row : new double[][] {{0.84, 0}, {0.85, 1}, {0.80, 0}, {1.0, 1}, {0.0, 0}}) {
            FakeVerifier v = parle(row[0]);
            FakeGate g = new FakeGate(CommandGate.Verdict.ACCEPT);
            ParleSession s = session(v, g);
            feed(s, 0, 20);
            feed(s, 3000, 6);
            feed(s, 0, 5);
            boolean accepted = s.result() == PresenceWindow.Result.ACCEPTED;
            expect("confiance " + row[0] + (row[1] == 1 ? " acceptée" : " refusée"), accepted == (row[1] == 1));
            expect("confiance " + row[0] + " : le contrôle de voix n'est consulté que si le mot est accepté",
                    g.calls.get() == (accepted ? 1 : 0));
            if (!accepted) {
                expect("confiance " + row[0] + " : REJECTED sans phrase",
                        s.result() == PresenceWindow.Result.REJECTED && s.refusalPhrase() == null);
            }
        }
    }

    private static void oneVerificationOnly() {
        FakeVerifier v = parle(0.40);   // refusé : une seconde parole ne rouvre rien
        ParleSession s = session(v, new FakeGate(CommandGate.Verdict.ACCEPT));
        feed(s, 0, 20);
        feed(s, 3000, 6);
        feed(s, 0, 5);
        feed(s, 3000, 6);
        feed(s, 0, 5);
        expect("deux paroles : une seule vérification", v.calls.get() == 1 && s.verifications() == 1);
        expect("la première décision reste", s.result() == PresenceWindow.Result.REJECTED);
        expect("après la fin, tout bloc rend DONE", s.onBlock(block(3000)) == ParleSession.Step.DONE);
        expect("toujours une seule vérification", v.calls.get() == 1);
    }

    private static void beepZoneIgnored() {
        FakeVerifier v = parle(0.95);
        ParleSession s = session(v, new FakeGate(CommandGate.Verdict.ACCEPT));
        // Fin du bip + 150 ms = 120 + 150 ms = 4320 échantillons : les 4 premiers blocs (début < 4320) sont ignorés.
        feed(s, 3000, 4);
        feed(s, 0, 200);
        expect("parole pendant le bip et son écho : ignorée", s.done() && s.result() == PresenceWindow.Result.NOTHING
                && v.calls.get() == 0);
    }

    private static void speechBounded() {
        FakeVerifier v = parle(0.95);
        ParleSession s = session(v, new FakeGate(CommandGate.Verdict.ACCEPT));
        feed(s, 0, 20);
        feed(s, 3000, 60);               // parole continue de près de 5 s
        expect("parole continue : fermée sans attendre le calme", s.done());
        expect("segment borné : 400 ms avant + 1,6 s de parole au plus",
                v.lastLength == ParleSession.LEAD_SAMPLES + ParleSession.MAX_SPEECH_SAMPLES);
        expect("une seule vérification", v.calls.get() == 1);
    }

    private static void voiceControl() {
        for (CommandGate.Verdict verdict : new CommandGate.Verdict[] {CommandGate.Verdict.REJECT,
                CommandGate.Verdict.BYPASS}) {
            ParleSession s = session(parle(0.95), new FakeGate(verdict));
            feed(s, 0, 20);
            feed(s, 3000, 6);
            feed(s, 0, 5);
            expect("contrôle de voix " + verdict + " : REJECTED", s.result() == PresenceWindow.Result.REJECTED);
            expect("contrôle de voix " + verdict + " : la phrase de refus est dite",
                    CommandGate.REFUSAL_PHRASE.equals(s.refusalPhrase()));
        }
        ParleSession ok = session(parle(0.95), new FakeGate(CommandGate.Verdict.ACCEPT));
        feed(ok, 0, 20);
        feed(ok, 3000, 6);
        feed(ok, 0, 5);
        expect("contrôle de voix ACCEPT : ACCEPTED", ok.result() == PresenceWindow.Result.ACCEPTED);
        expect("contrôle de voix ACCEPT : voiceCheck eteint", "eteint".equals(ok.voiceCheck()));
        ParleSession ver = session(parle(0.95), new FakeGate(CommandGate.Verdict.VERIFIED));
        feed(ver, 0, 20);
        feed(ver, 3000, 6);
        feed(ver, 0, 5);
        expect("contrôle de voix VERIFIED : ACCEPTED, accepte", ver.result() == PresenceWindow.Result.ACCEPTED
                && "accepte".equals(ver.voiceCheck()));
        ParleSession rej = session(parle(0.95), new FakeGate(CommandGate.Verdict.REJECT));
        feed(rej, 0, 20);
        feed(rej, 3000, 6);
        feed(rej, 0, 5);
        expect("contrôle de voix REJECT : REJECTED, refuse", rej.result() == PresenceWindow.Result.REJECTED
                && "refuse".equals(rej.voiceCheck()));
        ParleSession fresh = session(parle(0.95), new FakeGate(CommandGate.Verdict.VERIFIED));
        expect("avant tout jugement : eteint", "eteint".equals(fresh.voiceCheck()));
    }

    private static void verifierFailure() {
        FakeGate g = new FakeGate(CommandGate.Verdict.ACCEPT);
        ParleSession s = session(new FakeVerifier(Arrays.asList("parle"), Arrays.asList(0.99), true), g);
        feed(s, 0, 20);
        feed(s, 3000, 6);
        feed(s, 0, 5);
        expect("vérificateur en échec : REJECTED, jamais d'acceptation par défaut",
                s.result() == PresenceWindow.Result.REJECTED && g.calls.get() == 0);
    }

    private static void interruption() {
        FakeVerifier v = parle(0.95);
        ParleSession s = session(v, new FakeGate(CommandGate.Verdict.ACCEPT));
        feed(s, 0, 10);
        s.interrupt();
        expect("interruption : INTERRUPTED", s.done() && s.result() == PresenceWindow.Result.INTERRUPTED);
        feed(s, 3000, 6);
        feed(s, 0, 5);
        expect("après l'interruption : rien n'est vérifié", v.calls.get() == 0
                && s.result() == PresenceWindow.Result.INTERRUPTED);
        expect("interruption : voiceCheck eteint", "eteint".equals(s.voiceCheck()));
        s.interrupt();
        expect("interrompre deux fois ne change rien", s.result() == PresenceWindow.Result.INTERRUPTED);
        ParleSession late = session(v, new FakeGate(CommandGate.Verdict.ACCEPT));
        feed(late, 0, 200);
        late.interrupt();
        expect("interruption après NOTHING : le résultat reste", late.result() == PresenceWindow.Result.NOTHING);
    }

    private static void wordRules() {
        // « jarvis parle » : accepté (confiance du nom au seuil du mot d'éveil, « parle » à 0,90).
        ParleSession a = session(new FakeVerifier(Arrays.asList("jarvis", "parle"), Arrays.asList(1.0, 0.90), false),
                new FakeGate(CommandGate.Verdict.ACCEPT));
        run(a);
        expect("« jarvis parle » : accepté", a.result() == PresenceWindow.Result.ACCEPTED);
        ParleSession b = session(new FakeVerifier(Arrays.asList("parle", "parle"), Arrays.asList(0.99, 0.99), false),
                new FakeGate(CommandGate.Verdict.ACCEPT));
        run(b);
        expect("« parle parle » : refusé", b.result() == PresenceWindow.Result.REJECTED);
        ParleSession c = session(new FakeVerifier(Arrays.asList("[unk]", "parle"), Arrays.asList(0.99, 0.99), false),
                new FakeGate(CommandGate.Verdict.ACCEPT));
        run(c);
        expect("un mot inconnu avant « parle » : refusé", c.result() == PresenceWindow.Result.REJECTED);
        ParleSession d = session(new FakeVerifier(Arrays.asList("[unk]"), Arrays.asList(0.99), false),
                new FakeGate(CommandGate.Verdict.ACCEPT));
        run(d);
        expect("rien de reconnu : refusé", d.result() == PresenceWindow.Result.REJECTED);
    }

    private static void noiseFloorRaisesLimit() {
        FakeVerifier v = parle(0.95);
        ParleSession s = session(v, new FakeGate(CommandGate.Verdict.ACCEPT));
        feed(s, 200, 30);                // bruit de fond constant à 200 : limite = max(350, 600)
        feed(s, 500, 6);                 // 500 < 600 : pas de la parole
        feed(s, 200, 200);
        expect("sous 3 x le bruit de fond : pas de la parole", s.done() && s.result() == PresenceWindow.Result.NOTHING
                && v.calls.get() == 0);
        FakeVerifier v2 = parle(0.95);
        ParleSession loud = session(v2, new FakeGate(CommandGate.Verdict.ACCEPT));
        feed(loud, 200, 30);
        feed(loud, 700, 6);
        feed(loud, 200, 5);
        expect("au-dessus de 3 x le bruit de fond : la parole est vue", v2.calls.get() == 1);
    }

    private static void noBeep() {
        FakeVerifier v = parle(0.95);
        ParleSession s = new ParleSession(v, new FakeGate(CommandGate.Verdict.ACCEPT), WINDOW, 0);
        feed(s, 0, 10);
        feed(s, 3000, 6);
        feed(s, 0, 5);
        expect("sans bip : la fenêtre marche aussi", s.result() == PresenceWindow.Result.ACCEPTED);
    }

    /** M1 (reprise 1.57) : sous 400 ms de PAROLE, le contrôle de voix n'est pas appelé, quelle que soit la longueur du segment. */
    private static void shortSpeechNotJudged() {
        for (int blocks = 1; blocks <= 4; blocks++) {   // 80 à 320 ms de parole, dans 880 à 1 120 ms de segment
            FakeGate g = new FakeGate(CommandGate.Verdict.VERIFIED);
            ParleSession s = session(parle(0.95), g);
            feed(s, 0, 20);
            feed(s, 3000, blocks);
            feed(s, 0, 5);
            expect(blocks * 80 + " ms de parole : ACCEPTED", s.result() == PresenceWindow.Result.ACCEPTED);
            expect(blocks * 80 + " ms de parole : contrôle non appelé", g.calls.get() == 0);
            expect(blocks * 80 + " ms de parole : eteint, jamais accepte", "eteint".equals(s.voiceCheck()));
        }
        FakeGate g = new FakeGate(CommandGate.Verdict.VERIFIED);   // 5 blocs = 400 ms : jugé
        ParleSession s = session(parle(0.95), g);
        feed(s, 0, 20);
        feed(s, 3000, 5);
        feed(s, 0, 5);
        expect("400 ms de parole : jugé, accepte", g.calls.get() == 1 && "accepte".equals(s.voiceCheck()));
    }

    // ---- aides

    private static FakeVerifier parle(double confidence) {
        return new FakeVerifier(Arrays.asList("parle"), Arrays.asList(confidence), false);
    }

    private static ParleSession session(ParleSession.Verifier v, ParleSession.Gate g) {
        return new ParleSession(v, g, WINDOW, BEEP_END);
    }

    private static void run(ParleSession s) {
        feed(s, 0, 20);
        feed(s, 3000, 6);
        feed(s, 0, 5);
    }

    private static void feed(ParleSession s, int amplitude, int blocks) {
        for (int i = 0; i < blocks; i++) {
            s.onBlock(block(amplitude));
        }
    }

    private static short[] block(int amplitude) {
        short[] out = new short[BLOCK];
        Arrays.fill(out, (short) amplitude);
        return out;
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
