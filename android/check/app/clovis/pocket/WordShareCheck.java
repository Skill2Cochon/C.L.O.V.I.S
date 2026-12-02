package app.clovis.pocket;

import java.util.Random;

/**
 * Banc Java pur de {@link WordShare} (1.49) : la décision de l'étape du MOT (mot seul, « Hey Jarvis », nom seul) de
 * l'apprentissage de la voix. Clip de 2,5 s = 31 blocs de 80 ms, 12 blocs de silence en tête, 3 en fin (zéros), comme
 * {@code VoiceprintMatcher.Clip.rms}. Le cas « mot normal + pic d'appui 7 fois plus fort » ÉCHOUAIT avec la règle
 * d'avant (blocs parlés à 20 % du MAXIMUM) : {@link #legacyBlocks} en est la copie exacte, utilisée pour le prouver.
 * usage : WordShareCheck
 */
public final class WordShareCheck {
    private static final int LEAD = VoiceprintMatcher.LEAD_PAD_BLOCKS;
    private static final int TAIL = VoiceprintMatcher.TAIL_PAD_BLOCKS;
    private static final int DATA = 31;
    private static int failures;
    private static int total;

    private WordShareCheck() {
    }

    public static void main(String[] args) {
        normalWord();
        spikes();
        refusals();
        cutAndEarly();
        phraseLength();
        edges();
        System.out.println(failures == 0 ? "WordShareCheck OK (" + total + " cas)"
                : "WordShareCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        failures += ok ? 0 : 1;
        System.out.printf("%-96s %s%n", label, ok ? "OK" : "ECHEC");
    }

    // ---- fabrication de clips

    /** Données du clip : pauses de 30 à 80, puis {@code level} (±10 %) sur les blocs {@code from} (inclus) à {@code to} (exclu). */
    private static float[] data(int from, int to, float level, long seed) {
        Random random = new Random(seed);
        float[] data = new float[DATA];
        for (int i = 0; i < DATA; i++) {
            data[i] = i >= from && i < to ? level * (0.9f + 0.2f * random.nextFloat()) : 30f + random.nextFloat() * 50f;
        }
        return data;
    }

    private static float[] clip(float[] data) {
        float[] rms = new float[LEAD + data.length + TAIL];
        System.arraycopy(data, 0, rms, LEAD, data.length);
        return rms;
    }

    private static float[] withSpike(float[] data, int at, float level) {
        float[] copy = data.clone();
        copy[at] = level;
        return copy;
    }

    private static WordShare.Verdict word(float[] data) {
        return WordShare.judge(clip(data), LEAD, TAIL, false);
    }

    private static WordShare.Verdict phrase(float[] data) {
        return WordShare.judge(clip(data), LEAD, TAIL, true);
    }

    /** Règle d'AVANT (copie de VoiceEnroller.speechBlocks, 1.48) : blocs à 20 % du maximum. */
    private static int legacyBlocks(float[] rms) {
        float max = 0f;
        for (float v : rms) {
            max = Math.max(max, v);
        }
        int count = 0;
        for (float v : rms) {
            if (v >= max * 0.2f) {
                count++;
            }
        }
        return count;
    }

    /** Règle d'AVANT : vrai si le mot est refusé pour « pas de parole nette » (moins de 2 blocs). */
    private static boolean legacyRefuses(float[] data) {
        return legacyBlocks(clip(data)) < 2;
    }

    // ---- cas

    private static void normalWord() {
        float[] normal = data(8, 18, 800f, 1);
        WordShare.Verdict v = word(normal);
        expect("mot normal (10 blocs à 800) : accepté", v.ok && v.reason == WordShare.Reason.OK);
        expect("  ... 10 blocs parlés, 31 utiles, niveau de référence ~800", v.spoken == 10 && v.useful == DATA
                && v.reference > 650f && v.reference < 900f);
        expect("  ... la règle d'avant l'acceptait aussi", !legacyRefuses(normal));
        expect("mot court mais net (3 blocs à 800) : accepté", word(data(10, 13, 800f, 2)).ok);
        expect("mot plus bas mais net (6 blocs à 500) : accepté", word(data(10, 16, 500f, 3)).ok);
        expect("formule normale (« Hey Jarvis », 14 blocs, 1,1 s) : acceptée", phrase(data(6, 20, 800f, 4)).ok);
        expect("nom seul normal : accepté", word(data(9, 17, 700f, 5)).ok);
    }

    private static void spikes() {
        float[] base = data(8, 18, 800f, 6);
        float[] one = withSpike(base, 1, 6000f);
        WordShare.Verdict v = word(one);
        expect("mot normal + pic d'appui 7,5 fois plus fort (bloc 1) : accepté", v.ok);
        expect("  ... la règle d'avant le REFUSAIT (1 bloc parlé < 2 : preuve du défaut)",
                legacyBlocks(clip(one)) == 1 && legacyRefuses(one));
        expect("  ... niveau de référence robuste bien sous le pic, maximum gardé pour le journal",
                v.reference < 1000f && v.max >= 6000f);
        float[] two = withSpike(withSpike(base, 1, 6000f), 2, 5500f);
        expect("mot normal + pic de 2 blocs consécutifs : accepté", word(two).ok);
        expect("  ... la règle d'avant ne comptait que les 2 blocs du pic comme parole (le mot n'était pas vu)",
                legacyBlocks(clip(two)) == 2);
        float[] late = withSpike(base, 25, 6000f);
        expect("mot normal + pic isolé après le mot (bloc 25) : accepté", word(late).ok);
        expect("  ... la règle d'avant le refusait", legacyRefuses(late));
        float[] ph = withSpike(data(6, 20, 800f, 7), 0, 6000f);
        expect("formule + pic d'appui sur le tout premier bloc : acceptée (pas « commencé trop tôt »)", phrase(ph).ok);
        float[] ph2 = withSpike(data(6, 20, 800f, 8), 1, 6000f);
        expect("formule + pic d'appui au 2e bloc : acceptée (durée de parole mesurée sans le pic)", phrase(ph2).ok);
    }

    private static void refusals() {
        WordShare.Verdict silence = word(data(0, 0, 0f, 9));
        expect("silence (pauses de 30 à 80) : refusé « trop faible »", !silence.ok && silence.reason == WordShare.Reason.FAIBLE);
        WordShare.Verdict zeros = WordShare.judge(new float[LEAD + DATA + TAIL], LEAD, TAIL, false);
        expect("silence numérique (zéros) : refusé « trop faible »", !zeros.ok && zeros.reason == WordShare.Reason.FAIBLE);
        WordShare.Verdict faint = word(data(8, 18, 120f, 10));
        expect("mot trop bas (120, maximum sous 250) : refusé « trop faible »",
                !faint.ok && faint.reason == WordShare.Reason.FAIBLE);
        WordShare.Verdict spikeOnly = word(withSpike(data(0, 0, 0f, 11), 10, 6000f));
        expect("un pic seul sans mot : refusé « trop faible »", !spikeOnly.ok && spikeOnly.reason == WordShare.Reason.FAIBLE);
        WordShare.Verdict spike2 = word(withSpike(withSpike(data(0, 0, 0f, 12), 10, 6000f), 11, 5800f));
        expect("deux blocs de pic seuls sans mot : refusé « trop faible »",
                !spike2.ok && spike2.reason == WordShare.Reason.FAIBLE);
        WordShare.Verdict twoBlocks = word(data(10, 12, 800f, 13));
        expect("deux blocs seulement à 800 (moins que le plus faible des 3 plus forts) : refusé",
                !twoBlocks.ok);
        WordShare.Verdict tooLong = word(data(2, 28, 800f, 14));
        expect("trop long (26 blocs de parole) : refusé « trop long »",
                !tooLong.ok && tooLong.reason == WordShare.Reason.TROP_LONG && tooLong.spoken == 26);
        expect("  ... la règle d'avant le refusait aussi", legacyBlocks(clip(data(2, 28, 800f, 14))) > 24);
        WordShare.Verdict noisy = word(data(0, DATA, 600f, 15));
        expect("bruit continu sur tout le clip : refusé « trop long »",
                !noisy.ok && noisy.reason == WordShare.Reason.TROP_LONG);
        expect("  ... même avec un pic d'appui en plus", !word(withSpike(data(0, DATA, 600f, 15), 1, 6000f)).ok);
    }

    private static void cutAndEarly() {
        WordShare.Verdict late = word(data(22, DATA, 800f, 16));
        expect("mot commencé trop tard (parole jusqu'au dernier bloc) : refusé « coupé »",
                !late.ok && late.reason == WordShare.Reason.COUPE);
        WordShare.Verdict lateSpike = word(withSpike(data(22, DATA, 800f, 17), 1, 6000f));
        expect("  ... même avec un pic d'appui en plus (la règle d'avant ne le voyait plus)",
                !lateSpike.ok && lateSpike.reason == WordShare.Reason.COUPE);
        expect("pic isolé sur le tout dernier bloc, mot fini avant : pas « coupé »",
                word(withSpike(data(8, 18, 800f, 18), DATA - 1, 6000f)).ok);
        WordShare.Verdict early = phrase(data(0, 14, 800f, 19));
        expect("formule commencée trop tôt (parole dès le 1er bloc) : refusée « début coupé »",
                !early.ok && early.reason == WordShare.Reason.TROP_TOT);
        WordShare.Verdict earlySpike = phrase(withSpike(data(0, 14, 800f, 20), 1, 6000f));
        expect("  ... même avec un pic d'appui en plus",
                !earlySpike.ok && earlySpike.reason == WordShare.Reason.TROP_TOT);
        expect("mot seul (pas la formule) dès le 1er bloc : pas « trop tôt »", word(data(0, 8, 800f, 21)).ok);
        expect("formule : parole qui commence au 3e bloc : pas « trop tôt »", phrase(data(2, 16, 800f, 22)).ok);
    }

    private static void phraseLength() {
        WordShare.Verdict shortOne = phrase(data(10, 15, 800f, 23));
        expect("formule de 5 blocs (400 ms, sans le « hey ») : refusée « trop court »",
                !shortOne.ok && shortOne.reason == WordShare.Reason.COURT);
        expect("formule de 8 blocs (640 ms, au-dessus de 600) : acceptée", phrase(data(10, 18, 800f, 24)).ok);
        expect("formule courte + pic d'appui AVANT : toujours « trop court » (le pic ne compte pas dans la durée)",
                phrase(withSpike(data(10, 15, 800f, 25), 1, 6000f)).reason == WordShare.Reason.COURT);
        expect("mot seul de 5 blocs : pas de contrôle de durée", word(data(10, 15, 800f, 26)).ok);
    }

    private static void edges() {
        expect("tableau nul : refusé sans exception", !WordShare.judge(null, LEAD, TAIL, false).ok);
        expect("aucun bloc utile : refusé sans exception", !WordShare.judge(new float[LEAD + TAIL], LEAD, TAIL, true).ok);
        expect("un seul bloc utile : refusé sans exception",
                !WordShare.judge(new float[LEAD + 1 + TAIL], LEAD, TAIL, true).ok);
        VoiceprintMatcher.Clip real = new VoiceprintMatcher.Clip(new float[LEAD + DATA + TAIL][], clip(data(8, 18, 800f, 27)));
        expect("judgeClip = judge avec les silences de VoiceprintMatcher",
                WordShare.judgeClip(real, false).ok && WordShare.judgeClip(real, false).spoken == 10);
        expect("judgeClip d'un clip nul : refusé sans exception", !WordShare.judgeClip(null, false).ok);
        expect("chaque refus a une raison, l'acceptation n'en a pas d'autre que OK",
                word(data(8, 18, 800f, 28)).reason == WordShare.Reason.OK
                        && word(data(0, 0, 0f, 29)).reason != WordShare.Reason.OK);
    }
}
