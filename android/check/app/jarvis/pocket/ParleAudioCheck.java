package app.jarvis.pocket;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Banc PC de {@link ParleAudio} et de {@link ParleWindowPlan#judgeIfLongEnough} (1.57, reprise de la relecture du lot 2) :
 * M1 (le seuil « trop court » compte la parole, pas le tampon) et M2 (l'audio jugé ne contient plus le bip).
 */
public final class ParleAudioCheck {
    private static final int BLOCK = ParleAudio.BLOCK_SAMPLES;
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        speechDuration();
        gateOnSpeech();
        beepRemoved();
        System.out.println(failures == 0 ? "ParleAudioCheck OK (" + cases + " cas)"
                : "ParleAudioCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void speechDuration() {
        expect("silence : 0 ms", ParleAudio.speechMs(audio(0, 20), 0, 0) == 0);
        expect("null : 0 ms", ParleAudio.speechMs(null, 0, 0) == 0);
        // 880 ms de tampon dont 80 ms de parole (le cas prouvé par la relecture) : 80 ms.
        short[] eighty = join(audio(0, 5), audio(3000, 1), audio(0, 5));
        expect("80 ms de parole dans 880 ms : 80 ms", ParleAudio.speechMs(eighty, 0, 0) == 80);
        expect("6 blocs de parole : 480 ms", ParleAudio.speechMs(join(audio(0, 5), audio(3000, 6), audio(0, 5)), 0, 0) == 480);
        // Un trou au milieu compte dans la durée (début du premier bloc à fin du dernier).
        expect("deux blocs séparés de 2 blocs : 320 ms",
                ParleAudio.speechMs(join(audio(3000, 1), audio(0, 2), audio(3000, 1)), 0, 0) == 320);
        // Le bruit de fond relève la limite : 200 x 3 = 600.
        expect("sous 3 x le bruit : pas de parole", ParleAudio.speechMs(audio(500, 8), 0, 200) == 0);
        expect("bruit NaN : plancher de 350", ParleAudio.speechMs(audio(500, 8), 0, Double.NaN) == 640);
        // `from` saute le début (le bip) : la parole qui s'y trouve ne compte pas.
        short[] beepThenQuiet = join(audio(4000, 4), audio(0, 10));
        expect("le bip avant `from` ne compte pas", ParleAudio.speechMs(beepThenQuiet, 4 * BLOCK, 0) == 0);
        expect("sans `from`, le bip compte comme de la parole", ParleAudio.speechMs(beepThenQuiet, 0, 0) == 320);
        expect("`from` négatif ou au-delà : sans plantage", ParleAudio.speechMs(eighty, -5, 0) == 80
                && ParleAudio.speechMs(eighty, 999999, 0) == 0);
    }

    private static void gateOnSpeech() {
        for (long ms : new long[] {0, 80, 160, 240, 320, 399}) {
            AtomicInteger calls = new AtomicInteger();
            CommandGate.Verdict v = ParleWindowPlan.judgeIfLongEnough(ms, () -> {
                calls.incrementAndGet();
                return CommandGate.Verdict.VERIFIED;
            });
            expect("parole " + ms + " ms : ACCEPT sans appeler le contrôle", v == CommandGate.Verdict.ACCEPT && calls.get() == 0);
            ParleWindowPlan.After after = ParleWindowPlan.afterVoice(true, v);
            expect("parole " + ms + " ms : ACCEPTED mais eteint (jamais accepte)",
                    after.result == PresenceWindow.Result.ACCEPTED && "eteint".equals(after.voiceCheck));
        }
        for (long ms : new long[] {400, 480, 1600}) {
            AtomicInteger calls = new AtomicInteger();
            CommandGate.Verdict v = ParleWindowPlan.judgeIfLongEnough(ms, () -> {
                calls.incrementAndGet();
                return CommandGate.Verdict.VERIFIED;
            });
            expect("parole " + ms + " ms : le contrôle est appelé, VERIFIED", v == CommandGate.Verdict.VERIFIED && calls.get() == 1);
        }
        expect("parole assez longue + REJECT : refuse", "refuse".equals(ParleWindowPlan.afterVoice(true,
                ParleWindowPlan.judgeIfLongEnough(500, () -> CommandGate.Verdict.REJECT)).voiceCheck));
    }

    private static void beepRemoved() {
        short[] audio = join(audio(4000, 3), audio(0, 2), audio(1000, 4));
        int from = 3 * BLOCK;
        short[] judged = ParleAudio.afterBeep(audio, from);
        expect("le bip est retiré : longueur", judged.length == audio.length - from);
        expect("le bip est retiré : premier échantillon", judged[0] == 0);
        expect("l'original n'est pas touché", audio[0] == 4000 && audio.length == 9 * BLOCK);
        expect("`from` au-delà : audio vide", ParleAudio.afterBeep(audio, 999999).length == 0);
        expect("`from` négatif : tout", ParleAudio.afterBeep(audio, -3).length == audio.length);
        expect("null : vide", ParleAudio.afterBeep(null, 0).length == 0);
    }

    private static short[] audio(int amplitude, int blocks) {
        short[] out = new short[blocks * BLOCK];
        Arrays.fill(out, (short) amplitude);
        return out;
    }

    private static short[] join(short[]... parts) {
        int n = 0;
        for (short[] p : parts) {
            n += p.length;
        }
        short[] out = new short[n];
        int at = 0;
        for (short[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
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
