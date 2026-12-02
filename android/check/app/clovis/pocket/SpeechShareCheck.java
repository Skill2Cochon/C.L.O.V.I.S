package app.clovis.pocket;

import java.util.Random;

/**
 * Banc Java pur de {@link SpeechShare} (1.49) : la décision « assez de parole » de l'étape de lecture de 20 s de
 * l'apprentissage de la voix. Les niveaux sont des RMS par bloc de 80 ms, comme {@code VoiceprintMatcher.Clip.rms} :
 * 12 blocs de silence en tête, 3 en fin, des zéros. Le cas « lecture normale + pic 10 fois plus fort » ÉCHOUAIT avec la
 * règle d'avant (seuil à 20 % du maximum) : {@link #legacyRefuses} en est la copie exacte, utilisée pour le prouver.
 * usage : SpeechShareCheck
 */
public final class SpeechShareCheck {
    private static final int LEAD = VoiceprintMatcher.LEAD_PAD_BLOCKS;
    private static final int TAIL = VoiceprintMatcher.TAIL_PAD_BLOCKS;
    private static final int DATA_20S = 250;
    private static int failures;
    private static int total;

    private SpeechShareCheck() {
    }

    public static void main(String[] args) {
        normalReading();
        spikes();
        refusals();
        referenceAndPads();
        wordStepFinding();
        reprise();
        System.out.println(failures == 0 ? "SpeechShareCheck OK (" + total + " cas)"
                : "SpeechShareCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        failures += ok ? 0 : 1;
        System.out.printf("%-92s %s%n", label, ok ? "OK" : "ECHEC");
    }

    // ---- fabrication de lectures

    /** Clip de {@code data} blocs : silence en tête et en fin, niveaux donnés au milieu. */
    private static float[] clip(float[] data) {
        float[] rms = new float[LEAD + data.length + TAIL];
        System.arraycopy(data, 0, rms, LEAD, data.length);
        return rms;
    }

    /** Lecture : {@code speechShare} des blocs entre {@code low} et {@code high}, le reste en pauses de 30 à 80. */
    private static float[] reading(int blocks, double speechShare, float low, float high, long seed) {
        Random random = new Random(seed);
        float[] data = new float[blocks];
        for (int i = 0; i < blocks; i++) {
            data[i] = random.nextDouble() < speechShare ? low + random.nextFloat() * (high - low)
                    : 30f + random.nextFloat() * 50f;
        }
        return data;
    }

    private static float[] noise(int blocks, float level, long seed) {
        Random random = new Random(seed);
        float[] data = new float[blocks];
        for (int i = 0; i < blocks; i++) {
            data[i] = level * (0.9f + 0.2f * random.nextFloat());
        }
        return data;
    }

    private static float[] withSpike(float[] data, int at, float level) {
        float[] copy = data.clone();
        copy[at] = level;
        return copy;
    }

    /** Règle d'AVANT (copie de VoiceEnroller.checkSpeech et speechBlocks, 1.48) : vrai si la lecture est refusée. */
    private static boolean legacyRefuses(float[] rms) {
        float max = 0f;
        for (float v : rms) {
            max = Math.max(max, v);
        }
        if (max < 200f) {
            return true;
        }
        int data = rms.length - LEAD - TAIL;
        int speech = 0;
        for (float v : rms) {
            if (v >= max * 0.2f) {
                speech++;
            }
        }
        return speech < data * 0.25f;
    }

    private static SpeechShare.Verdict judge(float[] rms) {
        return SpeechShare.judge(rms, LEAD, TAIL);
    }

    // ---- cas

    private static void normalReading() {
        float[] normal = clip(reading(DATA_20S, 0.7, 600f, 1500f, 1));
        expect("lecture normale (70 % de parole) : acceptée", judge(normal).ok);
        expect("lecture normale : la règle d'avant l'acceptait aussi", !legacyRefuses(normal));
        float[] quiet = clip(reading(DATA_20S, 0.7, 250f, 500f, 2));
        expect("voix basse mais nette (250 à 500) : acceptée", judge(quiet).ok);
        float[] continuous = clip(reading(DATA_20S, 1.0, 500f, 1500f, 3));
        expect("lecture continue sans pause (500 à 1500) : acceptée", judge(continuous).ok);
        float[] half = clip(reading(DATA_20S, 0.35, 600f, 1500f, 4));
        expect("lecture à 35 % de parole : acceptée (le seuil est 25 %)", judge(half).ok);
    }

    private static void spikes() {
        float[] base = reading(DATA_20S, 0.7, 600f, 1500f, 5);
        float[] one = clip(withSpike(base, 100, 15000f));
        expect("lecture normale + UN pic 10 fois plus fort : acceptée", judge(one).ok);
        expect("  ... et la règle d'avant la REFUSAIT (preuve du défaut)", legacyRefuses(one));
        float[] two = clip(withSpike(withSpike(base, 40, 15000f), 41, 14000f));
        expect("lecture normale + deux pics consécutifs : acceptée", judge(two).ok);
        expect("  ... règle d'avant : refusée", legacyRefuses(two));
        float[] first = clip(withSpike(base, 0, 20000f));
        expect("pic de l'appui sur Enregistrer (premier bloc) : acceptée", judge(first).ok);
        SpeechShare.Verdict v = judge(one);
        expect("niveau de référence robuste : bien sous le maximum (pic 15000)", v.reference < 3000f && v.max >= 15000f);
        expect("blocs parlés comptés par rapport à la référence (plus de la moitié)", v.spoken > v.useful / 2);
    }

    private static void refusals() {
        SpeechShare.Verdict silence = judge(clip(noise(DATA_20S, 15f, 6)));
        expect("silence complet : refusé « trop faible »", !silence.ok && silence.reason == SpeechShare.Reason.FAIBLE);
        SpeechShare.Verdict zeros = judge(clip(new float[DATA_20S]));
        expect("silence numérique (zéros) : refusé « trop faible »", !zeros.ok && zeros.reason == SpeechShare.Reason.FAIBLE);
        SpeechShare.Verdict three = judge(clip(reading(DATA_20S, 0.0, 0f, 0f, 7)));
        expect("aucune parole, pauses seules : refusé « trop faible »", !three.ok && three.reason == SpeechShare.Reason.FAIBLE);
        float[] data = reading(DATA_20S, 0.0, 0f, 0f, 8);
        for (int i = 60; i < 97; i++) {
            data[i] = 800f + (i % 5) * 120f;                 // 37 blocs = 3 s de parole sur 20
        }
        SpeechShare.Verdict brief = judge(clip(data));
        expect("3 s de parole sur 20 : refusé « pas assez »", !brief.ok && brief.reason == SpeechShare.Reason.PAS_ASSEZ);
        expect("  ... avec 37 blocs parlés sur 250 comptés", brief.spoken == 37 && brief.useful == DATA_20S);
        expect("  ... et la règle d'avant le refusait aussi", legacyRefuses(clip(data)));
        SpeechShare.Verdict loud = judge(clip(noise(DATA_20S, 300f, 9)));
        expect("bruit de fond constant à 300, sans parole : refusé", !loud.ok);
        expect("  ... pour « pas assez » (assez fort, mais plat)", loud.reason == SpeechShare.Reason.PAS_ASSEZ);
        expect("  ... alors que la règle d'avant l'acceptait (défaut inverse)", !legacyRefuses(clip(noise(DATA_20S, 300f, 9))));
        SpeechShare.Verdict faint = judge(clip(noise(DATA_20S, 100f, 10)));
        expect("bruit de fond constant à 100 : refusé « trop faible »", !faint.ok && faint.reason == SpeechShare.Reason.FAIBLE);
        SpeechShare.Verdict spikeOnly = judge(clip(withSpike(noise(DATA_20S, 20f, 11), 120, 9000f)));
        expect("silence + un seul pic fort : refusé « trop faible » (un pic n'est pas une lecture)",
                !spikeOnly.ok && spikeOnly.reason == SpeechShare.Reason.FAIBLE);
    }

    private static void referenceAndPads() {
        float[] ten = new float[10];
        for (int i = 0; i < 10; i++) {
            ten[i] = i + 1;
        }
        expect("90e centile de 1..10 = 9", SpeechShare.percentile(ten, 0.9) == 9f);
        expect("centile d'un tableau vide = 0", SpeechShare.percentile(new float[0], 0.9) == 0f);
        float[] data = reading(DATA_20S, 0.7, 600f, 1500f, 12);
        SpeechShare.Verdict v = judge(clip(data));
        expect("blocs utiles = blocs - silence de tête - silence de fin", v.useful == DATA_20S);
        expect("clip trop court pour avoir des blocs utiles : refusé sans exception",
                !SpeechShare.judge(new float[LEAD + TAIL], LEAD, TAIL).ok);
        expect("tableau nul : refusé sans exception", !SpeechShare.judge(null, LEAD, TAIL).ok);
        expect("les silences ajoutés (zéros) ne font pas baisser la référence",
                Math.abs(v.reference - judgeNoPads(data)) < 1f);
    }

    private static float judgeNoPads(float[] data) {
        return SpeechShare.percentile(data, SpeechShare.REFERENCE_PERCENTILE);
    }

    /**
     * Constat d'origine (étape du mot, corrigée ensuite par WordShare, banc WordShareCheck) : checkWord et
     * startsAtFirstBlock jugeaient « parole » à 20 % du maximum. Copie de speechBlocks pour un clip de mot de 2,5 s (31 blocs) : un pic d'appui de 6000 sur un mot à 800
     * laisse 0 bloc parlé, sous MIN_WORD_BLOCKS = 2.
     */
    private static void wordStepFinding() {
        float[] word = new float[31];
        for (int i = 8; i < 18; i++) {
            word[i] = 800f;
        }
        float[] clean = clip(word);
        float[] tapped = clip(withSpike(word, 1, 6000f));
        expect("constat mot : sans pic, 10 blocs parlés (>= MIN_WORD_BLOCKS 2)", legacyBlocks(clean) == 10);
        expect("constat mot : avec un pic d'appui 7,5 fois plus fort, 1 bloc seulement (< 2 : refus « pas de parole nette »)",
                legacyBlocks(tapped) == 1);
    }

    /**
     * Reprise 1.49 (relecture adverse) : deux régressions de la première version, et la limite connue « bruit sans
     * parole accepté », qui n'est pas une régression (la règle de la 1.48 l'acceptait aussi).
     */
    private static void reprise() {
        for (long seed = 21; seed < 26; seed++) {
            float[] quiet = clip(withSpike(reading(DATA_20S, 0.7, 100f, 190f, seed), 120, 400f));
            expect("voix basse (100 à 190) + un pic à 400, graine " + seed + " : acceptée comme en 1.48",
                    judge(quiet).ok && !legacyRefuses(quiet));
        }
        for (long seed = 31; seed < 36; seed++) {
            float[] flat = clip(reading(DATA_20S, 1.0, 500f, 700f, seed));
            expect("lecture continue peu variée (500 à 700), graine " + seed + " : acceptée comme en 1.48",
                    judge(flat).ok && !legacyRefuses(flat));
        }
        for (long seed = 41; seed < 44; seed++) {
            SpeechShare.Verdict hum = judge(clip(noise(DATA_20S, 600f, seed)));
            expect("bruit constant à 600 (±10 %), graine " + seed + " : refusé « pas assez »",
                    !hum.ok && hum.reason == SpeechShare.Reason.PAS_ASSEZ);
        }
        SpeechShare.Verdict roomSpike = judge(clip(withSpike(noise(DATA_20S, 70f, 45), 60, 9000f)));
        expect("pièce calme (70) + un pic fort : refusé « trop faible »",
                !roomSpike.ok && roomSpike.reason == SpeechShare.Reason.FAIBLE);
        // Limite connue, comme en 1.48 : un bruit qui varie autant qu'une voix passe pour une lecture.
        float[] breath = new float[DATA_20S];
        for (int i = 0; i < DATA_20S; i++) {
            breath[i] = i % 37 < 10 ? 250f + (i % 7) * 25f : 20f;
        }
        float[] fan = new float[DATA_20S];
        Random random = new Random(46);
        for (int i = 0; i < DATA_20S; i++) {
            fan[i] = 150f + random.nextFloat() * 250f;
        }
        float[] music = clip(reading(DATA_20S, 1.0, 300f, 1500f, 47));
        for (float[] data : new float[][] {clip(breath), clip(fan), music}) {
            expect("limite connue : bruit variable sans parole jugé comme en 1.48 (pas de régression)",
                    judge(data).ok == !legacyRefuses(data));
        }
        // Branchement de VoiceEnroller : la lecture passe par judgeClip puis problemOf (cas sur un vrai Clip).
        float[] normal = clip(reading(DATA_20S, 0.7, 600f, 1500f, 48));
        VoiceprintMatcher.Clip clip = new VoiceprintMatcher.Clip(new float[normal.length][], normal);
        SpeechShare.Verdict fromClip = SpeechShare.judgeClip(clip);
        SpeechShare.Verdict direct = judge(normal);
        expect("judgeClip = judge avec les silences de VoiceprintMatcher", fromClip.ok == direct.ok
                && fromClip.useful == direct.useful && fromClip.reference == direct.reference);
        expect("problemOf : lecture acceptée → aucun message", SpeechShare.problemOf(fromClip, "Q", "S") == null);
        SpeechShare.Verdict quietClip = SpeechShare.judgeClip(
                new VoiceprintMatcher.Clip(new float[LEAD + DATA_20S + TAIL][], clip(noise(DATA_20S, 15f, 49))));
        expect("problemOf : trop faible → message « trop faible »", "Q".equals(SpeechShare.problemOf(quietClip, "Q", "S")));
        SpeechShare.Verdict humClip = SpeechShare.judgeClip(
                new VoiceprintMatcher.Clip(new float[LEAD + DATA_20S + TAIL][], clip(noise(DATA_20S, 300f, 50))));
        expect("problemOf : pas assez → message « pas assez »", "S".equals(SpeechShare.problemOf(humClip, "Q", "S")));
        expect("problemOf : verdict nul → « trop faible » (jamais d'exception)",
                "Q".equals(SpeechShare.problemOf(null, "Q", "S")));
    }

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
}
