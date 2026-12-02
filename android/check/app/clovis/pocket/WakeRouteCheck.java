package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Banc PC 1.57 (D9, D10, D11) : l'aiguillage original / copie de {@link WakeVerifier#routeHey} sans Vosk. Le
 * reconnaisseur reçoit la copie mise à niveau (effacée ensuite), les règles et le journal lisent l'ORIGINAL.
 * Compilé avec les jars Vosk (la classe les référence) ; aucun modèle ni bibliothèque native n'est chargé.
 */
public final class WakeRouteCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        short[] audio = speechLike();
        short[] backup = audio.clone();
        List<WakeDecision.Word> words = new ArrayList<>();
        words.add(new WakeDecision.Word("jarvis", 1.0, 0.9, 1.5));
        for (boolean phrase : new boolean[] {true, false}) {
            short[][] seen = new short[1][];
            short[][] seenCopy = new short[1][];
            WakeVerifier.Outcome outcome = WakeVerifier.routeHey(copy -> {
                seen[0] = copy;
                seenCopy[0] = copy.clone();
                return words;
            }, audio, WakeName.DEFAULT, phrase);
            String tag = phrase ? "formule" : "hey";
            LevelLift.Result lift = LevelLift.apply(audio);
            expect(tag + " : gain > 1 dans ce cas de banc (" + lift.gain + ")", lift.gain > 4.0);
            expect(tag + " : le reconnaisseur reçoit une copie, pas l'original", seen[0] != audio);
            expect(tag + " : la copie est la version mise à niveau", Arrays.equals(seenCopy[0], lift.audio));
            expect(tag + " : original intact", Arrays.equals(audio, backup));
            expect(tag + " : copie amplifiée effacée après la vérification (D9)", allZero(seen[0]));
            String expected = phrase ? WakeDiag.phrase(words, audio, WakeName.DEFAULT)
                    : WakeDiag.hey(words, audio, WakeName.DEFAULT);
            String onLifted = phrase ? WakeDiag.phrase(words, lift.audio, WakeName.DEFAULT)
                    : WakeDiag.hey(words, lift.audio, WakeName.DEFAULT);
            expect(tag + " : le cas distingue l'original de la copie (diag différent)", !expected.equals(onLifted));
            String wanted = WakeDiag.forLog(expected + " " + LevelLift.field(lift.gain), outcome.accepted);
            expect(tag + " : le journal lit l'ORIGINAL (" + outcome.diag + ")", outcome.diag.equals(wanted));
            double conf = WakeDecision.wakeConfidenceOf(words, WakeName.DEFAULT);
            expect(tag + " : confiance du nom", outcome.wakeConfidence == conf);
        }
        // 1.81 (D) : nameOnly = accepté ET tous les mots entendus sont l'appel ou le nom, nom en dernier ([unk] bloque) ; endGapCs mesuré (A) en règle de formule.
        List<WakeDecision.Word> alone = new ArrayList<>(words);
        List<WakeDecision.Word> withUnk = new ArrayList<>();
        withUnk.add(new WakeDecision.Word("[unk]", 0.3, 0.2, 0.4));
        withUnk.addAll(words);
        List<WakeDecision.Word> trailing = new ArrayList<>(words);
        trailing.add(new WakeDecision.Word("[unk]", 0.3, 1.6, 1.8));
        List<WakeDecision.Word> sentence = new ArrayList<>(words);
        sentence.add(new WakeDecision.Word("quelle", 0.9, 1.6, 1.8));
        sentence.add(new WakeDecision.Word("heure", 0.9, 1.8, 2.0));
        for (boolean phrase : new boolean[] {true, false}) {
            String tag = (phrase ? "formule" : "hey") + " 1.81";
            WakeVerifier.Outcome one = WakeVerifier.routeHey(copy -> alone, audio, WakeName.DEFAULT, phrase);
            expect(tag + " : nom seul accepté -> nameOnly (accepté " + one.accepted + ")", phrase ? one.accepted && one.nameOnly
                    : !one.accepted || one.nameOnly);
            WakeVerifier.Outcome unk = WakeVerifier.routeHey(copy -> withUnk, audio, WakeName.DEFAULT, phrase);
            expect(tag + " : [unk] bloque (accepté " + unk.accepted + ")", !unk.nameOnly);
            expect(tag + " : appel + nom + [unk] : jamais nameOnly",
                    !WakeVerifier.routeHey(copy -> trailing, audio, WakeName.DEFAULT, phrase).nameOnly);
            WakeVerifier.Outcome full = WakeVerifier.routeHey(copy -> sentence, audio, WakeName.DEFAULT, phrase);
            expect(tag + " : nom + phrase : jamais nameOnly", !full.nameOnly);
            WakeVerifier.Outcome none = WakeVerifier.routeHey(copy -> new ArrayList<>(), audio, WakeName.DEFAULT, phrase);
            expect(tag + " : rien entendu : refusé, pas nameOnly", !none.accepted && !none.nameOnly);
            expect(tag + " : nameOnly implique accepté", !(one.nameOnly && !one.accepted));
        }
        WakeVerifier.Outcome measured = WakeVerifier.routeHey(copy -> alone, audio, WakeName.DEFAULT, true);
        expect("formule : écart fin du nom / fin de fenêtre mesuré (50 cs : 2,00 s - 1,50 s), vu " + measured.endGapCs,
                measured.endGapCs == 50);
        expect("hey sans formule : écart non mesuré (-1)",
                WakeVerifier.routeHey(copy -> alone, audio, WakeName.DEFAULT, false).endGapCs == -1);
        expect("constructeurs historiques : nameOnly faux", !new WakeVerifier.Outcome(true, 1.0, "x").nameOnly);
        // Le reconnaisseur qui échoue ne laisse pas de copie amplifiée derrière lui.
        short[][] seen = new short[1][];
        boolean thrown = false;
        try {
            WakeVerifier.routeHey(copy -> {
                seen[0] = copy;
                throw new IllegalStateException("vosk");
            }, audio, WakeName.DEFAULT, true);
        } catch (IllegalStateException e) {
            thrown = true;
        }
        expect("erreur du reconnaisseur : relancée, jamais une acceptation", thrown);
        expect("erreur du reconnaisseur : copie effacée", seen[0] != null && allZero(seen[0]));
        // Gain 1 : la copie est un clone, effaçable sans toucher l'original.
        short[] quiet = new short[32000];
        short[] quietBackup = quiet.clone();
        Arrays.fill(quiet, (short) 10);
        quietBackup = quiet.clone();
        WakeVerifier.routeHey(copy -> {
            Arrays.fill(copy, (short) 7); // même un reconnaisseur qui écrit dans la copie ne touche pas l'original
            return new ArrayList<>();
        }, quiet, WakeName.DEFAULT, true);
        expect("gain 1 : original intact même si la copie est écrite", Arrays.equals(quiet, quietBackup));
        // D10 : l'histogramme réutilisé ne garde rien d'un appel à l'autre.
        double first = LevelLift.apply(audio).gain;
        LevelLift.apply(loudNoise());
        expect("D10 : même gain après un autre appel sur le même fil", LevelLift.apply(audio).gain == first);
        expect("D10 : un tableau court ne voit pas l'appel d'avant", LevelLift.apply(new short[1700]).gain == 1.0);
        System.out.println(failures == 0 ? "WakeRouteCheck OK (" + cases + " cas)" : "WakeRouteCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** 2 s : bruit faible, puis 0,6 s de voisé fort à partir de 0,9 s, puis calme. */
    private static short[] speechLike() {
        Random random = new Random(7);
        short[] out = new short[32000];
        for (int i = 0; i < out.length; i++) {
            out[i] = (short) (random.nextInt(61) - 30);
        }
        for (int i = 14400; i < 24000; i++) {
            out[i] = (short) Math.round(1500 * Math.sin(i * 0.12));
        }
        return out;
    }

    private static short[] loudNoise() {
        Random random = new Random(3);
        short[] out = new short[32000];
        for (int i = 0; i < out.length; i++) {
            out[i] = (short) (random.nextInt(20001) - 10000);
        }
        return out;
    }

    private static boolean allZero(short[] a) {
        for (short s : a) {
            if (s != 0) {
                return false;
            }
        }
        return true;
    }

    private static void expect(String label, boolean ok) {
        cases++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }
}
