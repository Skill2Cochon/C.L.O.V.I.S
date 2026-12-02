package app.clovis.pocket;

import java.util.Arrays;
import java.util.Random;

/** Banc PC (java pur) de {@link LevelLift} (1.56). Sortie 0 = tout est bon. */
public final class LevelLiftCheck {
    private static int failures;
    private static int total;

    public static void main(String[] args) {
        short[] silence = new short[32000];
        for (int i = 0; i < silence.length; i++) {
            silence[i] = (short) (i % 2 == 0 ? 100 : -100);
        }
        LevelLift.Result r = LevelLift.apply(silence);
        expect("silence (pic 100) : gain 1", r.gain == 1.0 && Arrays.equals(r.audio, silence));
        expect("silence : copie, pas l'original", r.audio != silence);
        expect("tableau vide : gain 1", LevelLift.apply(new short[0]).gain == 1.0);

        r = LevelLift.apply(tone(1000, 32000));
        expect("pic 1 000 : gain 12 (" + r.gain + ")", Math.abs(r.gain - 12.0) < 0.01 && peakOf(r.audio) == 12000);
        r = LevelLift.apply(tone(12000, 32000));
        expect("pic 12 000 : gain 1", r.gain == 1.0);
        r = LevelLift.apply(tone(20000, 32000));
        expect("pic 20 000 : jamais de baisse (gain 1)", r.gain == 1.0);
        r = LevelLift.apply(tone(300, 32000));
        expect("pic 300 : gain 16 borné", r.gain == 16.0 && peakOf(r.audio) == 4800);
        r = LevelLift.apply(tone(150, 32000));
        expect("pic 150 : amplifié (seuil inclus), gain 16", r.gain == 16.0);
        r = LevelLift.apply(tone(149, 32000));
        expect("pic 149 : gain 1", r.gain == 1.0);

        short[] clicked = tone(800, 32000);
        clicked[5001] = 30000;
        r = LevelLift.apply(clicked);
        expect("clic isolé à 30 000 sur 800 : amplifie quand même (" + r.gain + ")", r.gain > 14.0 && r.gain <= 16.0);
        expect("clic : écrêté sans dépassement", peakOf(r.audio) <= 32767 && r.audio[5001] == 32767);

        short[] loud = tone(2000, 32000);
        for (int i = 0; i < 400; i++) {
            loud[i * 80 + 1] = (short) (i % 2 == 0 ? 32767 : -32768);
        }
        r = LevelLift.apply(loud);
        boolean inRange = true;
        for (short s : r.audio) {
            inRange &= s >= -32768 && s <= 32767;
        }
        expect("pas de dépassement (extrêmes -32768 compris)", inRange);

        short[] source = tone(1000, 32000);
        short[] backup = source.clone();
        r = LevelLift.apply(source);
        expect("longueur identique", r.audio.length == source.length);
        expect("original non modifié", Arrays.equals(source, backup));
        boolean sign = true;
        for (int i = 0; i < source.length; i++) {
            sign &= (long) r.audio[i] * source[i] >= 0;
        }
        expect("signe conservé", sign);
        expect("champ de journal", LevelLift.field(12.04).equals("gain=12.0") && LevelLift.field(1).equals("gain=1.0"));


        // 1.57 (D2) : la falaise du plancher. Bruit seul (gaussien) : jamais amplifié, quel que soit son niveau.
        for (int rms : new int[] {52, 53, 60, 100, 200, 400}) {
            expect("D2 bruit seul RMS " + rms + " : gain 1", LevelLift.apply(noise(rms, 32000, rms)).gain == 1.0);
        }
        short[] spoken = noise(60, 32000, 9);
        for (int i = 16000; i < 24000; i++) {
            spoken[i] = (short) Math.round(3000 * Math.sin(i * 0.3));
        }
        expect("D2 parole (pic 3 000) sur bruit RMS 60 : amplifiée", LevelLift.apply(spoken).gain > 3.0);

        // 1.57 (D4) : un bip fort en tête écrase le gain, sauf si la mesure commence après lui.
        short[] beeped = new short[32000];
        for (int i = 0; i < 2400; i++) {
            beeped[i] = (short) Math.round(8000 * Math.sin(i * 0.2));
        }
        for (int i = 2400; i < beeped.length; i++) {
            beeped[i] = (short) Math.round(3 * Math.sin(i * 0.1));
        }
        for (int i = 12000; i < 18000; i++) {
            beeped[i] = (short) Math.round(600 * Math.sin(i * 0.3));
        }
        expect("D4 bip dominant, mesure sur tout le tampon : gain bas (" + LevelLift.apply(beeped).gain + ")",
                LevelLift.apply(beeped).gain < 3.0);
        r = LevelLift.apply(beeped, 2400);
        expect("D4 mesure après le bip : gain 16 (" + r.gain + ")", r.gain == 16.0 && r.audio.length == beeped.length);
        expect("D4 mesure après le bip : original intact", beeped[100] == (short) Math.round(8000 * Math.sin(20.0)));
        expect("D4 début hors bornes : borné", LevelLift.apply(beeped, -50).gain == LevelLift.apply(beeped).gain
                && LevelLift.apply(beeped, 99999).gain == 1.0);

        // 1.57 (D7) : gain 1 = copie identique, -32768 compris.
        short[] extreme = tone(20000, 32000);
        extreme[7] = -32768;
        r = LevelLift.apply(extreme);
        expect("D7 gain 1 : copie identique (-32768 gardé)", r.gain == 1.0 && Arrays.equals(r.audio, extreme)
                && r.audio != extreme);

        // 1.57 (D8) : sous 100 ms le centile est le maximum : pas d'amplification.
        short[] one = new short[] {500};
        expect("D8 un échantillon à 500 : gain 1", LevelLift.apply(one).gain == 1.0);
        short[] clicked150 = new short[150];
        clicked150[75] = 20000;
        expect("D8 150 échantillons dont un clic : gain 1", LevelLift.apply(clicked150).gain == 1.0);
        expect("D8 1 599 échantillons : gain 1", LevelLift.apply(tone(300, 1599)).gain == 1.0);
        expect("D8 1 600 échantillons : amplifié", LevelLift.apply(tone(300, 1600)).gain > 1.0);
        expect("D8 tableau vide : longueur 0", LevelLift.apply(new short[0]).audio.length == 0);

        System.out.println(failures == 0 ? "LevelLiftCheck OK (" + total + " cas)"
                : "LevelLiftCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    /**
     * Parole simulée : un quart de calme (amplitude / 60), puis une sinusoïde d'amplitude donnée avec assez de crêtes
     * exactes pour que le 99,5e centile soit l'amplitude (1.57 : sans calme, la mise à niveau prend le signal pour du bruit).
     */
    private static short[] tone(int amplitude, int length) {
        short[] out = new short[length];
        int voiced = length / 4;
        for (int i = 0; i < length; i++) {
            double a = i < voiced ? Math.max(1, amplitude / 60.0) : amplitude;
            out[i] = (short) Math.round(a * Math.sin(2 * Math.PI * i / 50.0 + 0.3));
        }
        for (int i = voiced; i < length; i += 100) {
            out[i] = (short) amplitude;
        }
        return out;
    }

    private static short[] noise(double rms, int length, long seed) {
        Random random = new Random(seed);
        short[] out = new short[length];
        for (int i = 0; i < length; i++) {
            out[i] = (short) Math.max(-32768, Math.min(32767, Math.round(random.nextGaussian() * rms)));
        }
        return out;
    }

    private static int peakOf(short[] a) {
        int p = 0;
        for (short s : a) {
            p = Math.max(p, Math.abs((int) s));
        }
        return p;
    }

    private static void expect(String what, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + what);
        }
    }
}
