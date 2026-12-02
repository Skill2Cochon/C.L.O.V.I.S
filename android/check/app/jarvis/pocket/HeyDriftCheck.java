package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Banc Java pur (1.57) : dérive SIMULÉE de l'apprentissage passif que le cahier refuse
 * (notes internes, § 5.4). Il appelle les vraies classes {@link VoiceprintMatcher.Stream},
 * {@code feature}, {@code normalize} et {@code thresholdFor} sur des embeddings SYNTHÉTIQUES (graine fixe) : un vecteur
 * « hey » H, un vecteur « jarvis » J, du bruit, et une autre voix (télé). La politique naïve est écrite ICI : elle
 * n'existe pas en production. Limite : des embeddings synthétiques ne prédisent ni la voix de l'utilisateur ni l'espace
 * d'openWakeWord ; le banc prouve le mécanisme de la dérive, pas son ampleur. usage : HeyDriftCheck
 */
public final class HeyDriftCheck {
    private static final int DIM = VoiceprintMatcher.EMBEDDING_SIZE;
    private static final int SPAN = 8;
    private static final int LEAD_BLOCKS = 10;
    private static final int TURNS = 200;
    private static final int PROBES = 300;
    private static final long SEED = 157L;
    /** Bruit de réalisation, de la voix de l'utilisateur et du bruit de fond. */
    private static final double VOICE_NOISE = 0.30;
    private static final double BACKGROUND_NOISE = 1.0;
    /** Part de la voix de l'utilisateur dans la voix de la télé (le reste est autre). */
    private static final double TV_SIMILARITY = 0.90;
    private static final double WEAK_HEY_SIMILARITY = 0.80;

    private static int failures;
    private static int total;

    private final Random rnd = new Random(SEED);
    private final float[] hey = unit();
    private final float[] jarvis = unit();
    /** Reste de « hey » dans un « Jarvis » dit seul (souffle, début de voyelle) : cosinus avec le vrai « hey ». */
    private final float[] weakHey;
    private final float[] tvHey;
    private final float[] tvJarvis;

    private HeyDriftCheck() {
        weakHey = mix(hey, unit(), WEAK_HEY_SIMILARITY);
        tvHey = mix(hey, unit(), TV_SIMILARITY);
        tvJarvis = mix(jarvis, unit(), TV_SIMILARITY);
    }

    public static void main(String[] args) {
        HeyDriftCheck c = new HeyDriftCheck();
        c.monotonicity();
        c.naiveJarvisAlone();
        c.naiveTv();
        c.naiveNegatives();
        c.guards();
        System.out.println(failures == 0 ? "HeyDriftCheck OK (" + total + " cas)"
                : "HeyDriftCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    // ---- synthèse

    private float[] unit() {
        float[] v = new float[DIM];
        for (int i = 0; i < DIM; i++) {
            v[i] = (float) rnd.nextGaussian();
        }
        return VoiceprintMatcher.normalize(v);
    }

    /** Vecteur unitaire à cosinus {@code similarity} avec {@code base}. */
    private static float[] mix(float[] base, float[] other, double similarity) {
        double side = Math.sqrt(1.0 - similarity * similarity);
        float[] v = new float[DIM];
        for (int i = 0; i < DIM; i++) {
            v[i] = (float) (similarity * base[i] + side * other[i]);
        }
        return VoiceprintMatcher.normalize(v);
    }

    private float[] noisy(float[] base, double noise) {
        float[] v = new float[DIM];
        for (int i = 0; i < DIM; i++) {
            v[i] = (float) (base[i] + noise * rnd.nextGaussian() / Math.sqrt(DIM));
        }
        return VoiceprintMatcher.normalize(v);
    }

    /** Séquence d'embeddings : bruit de fond, puis quatre blocs du premier mot et quatre du second . */
    private float[][] sequence(float[] first, float[] second) {
        float[][] e = new float[LEAD_BLOCKS + SPAN][];
        for (int t = 0; t < e.length; t++) {
            int k = t - LEAD_BLOCKS;
            if (k < 0) {
                e[t] = noisy(unit(), BACKGROUND_NOISE);
            } else if (k < SPAN / 2) {
                e[t] = noisy(first, VOICE_NOISE);
            } else {
                e[t] = noisy(second, VOICE_NOISE);
            }
        }
        return e;
    }

    private float[][] call() {
        return sequence(hey, jarvis);
    }

    private float[][] alone() {
        return sequence(weakHey, jarvis);
    }

    private float[][] tv() {
        return sequence(tvHey, tvJarvis);
    }

    private static float[] templateOf(float[][] seq) {
        return VoiceprintMatcher.feature(seq, seq.length - 1, SPAN);
    }

    /** Score lissé du dernier bloc par le vrai {@code Stream}. */
    private static float score(List<float[]> templates, float[][] seq) {
        VoiceprintMatcher.Stream stream = new VoiceprintMatcher.Stream(templates.toArray(new float[0][]), SPAN);
        float s = 0f;
        for (float[] e : seq) {
            s = stream.push(e);
        }
        return s;
    }

    private List<float[]> seedTemplates(int n) {
        List<float[]> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(templateOf(call()));
        }
        return out;
    }

    private float[][][] probes(int kind) {
        float[][][] out = new float[PROBES][][];
        for (int i = 0; i < PROBES; i++) {
            out[i] = kind == 0 ? alone() : tv();
        }
        return out;
    }

    private static double share(List<float[]> templates, float[][][] probes, float threshold) {
        int above = 0;
        for (float[][] p : probes) {
            if (score(templates, p) >= threshold) {
                above++;
            }
        }
        return above / (double) probes.length;
    }

    private static double mean(List<float[]> templates, float[][][] probes) {
        double sum = 0;
        for (float[][] p : probes) {
            sum += score(templates, p);
        }
        return sum / probes.length;
    }

    /** Seuil de la séance : calibré comme en production avec {@code thresholdFor} sur les scores des gabarits de séance. */
    private float threshold(List<float[]> seeds) {
        float posLow = 1f;
        for (int i = 0; i < 40; i++) {
            posLow = Math.min(posLow, score(seeds, call()));
        }
        float negMax = -1f;
        for (int i = 0; i < 40; i++) {
            negMax = Math.max(negMax, score(seeds, sequence(unit(), unit())));
        }
        float aloneMax = -1f;
        for (int i = 0; i < 40; i++) {
            aloneMax = Math.max(aloneMax, score(seeds, alone()));
        }
        System.out.println("  étalonnage : posLow " + posLow + ", negMax " + negMax + ", aloneMax " + aloneMax);
        // Seuil effectif de l'étage 1 : le seuil enregistré moins le relâchement de production.
        return VoiceprintMatcher.thresholdFor(posLow, negMax, aloneMax) - VoiceprintMatcher.STAGE1_RELAX;
    }

    // ---- cas

    /** 1. Monotonie : ajouter un gabarit ne peut que monter les scores. */
    private void monotonicity() {
        List<float[]> templates = seedTemplates(6);
        boolean never = true;
        int worse = 0;
        for (int i = 0; i < 500; i++) {
            float[][] input = i % 3 == 0 ? call() : i % 3 == 1 ? alone() : sequence(unit(), unit());
            float before = score(templates, input);
            List<float[]> more = new ArrayList<>(templates);
            more.add(templateOf(i % 2 == 0 ? alone() : tv()));
            float after = score(more, input);
            if (after < before) {
                never = false;
                worse++;
            }
        }
        expect("monotonie : 500 entrées, le score après ajout d'un gabarit n'est jamais plus bas (" + worse + " exceptions)",
                never);
    }

    /** Politique naïve : tout événement au-dessus du seuil devient un gabarit. Rend les parts au-dessus du seuil. */
    private double[] naive(int kind, double badShare, float[][][] probes, List<float[]> seeds, float threshold,
                           double[] meanOut) {
        List<float[]> templates = new ArrayList<>(seeds);
        double[] shares = new double[5];
        shares[0] = share(templates, probes, threshold);
        meanOut[0] = mean(templates, probes);
        for (int turn = 1; turn <= TURNS; turn++) {
            boolean bad = rnd.nextDouble() < badShare;
            float[][] event = bad ? (kind == 0 ? alone() : tv()) : call();
            if (score(templates, event) >= threshold) {
                templates.add(templateOf(event));
            }
            if (turn % 50 == 0) {
                shares[turn / 50] = share(templates, probes, threshold);
            }
        }
        meanOut[1] = mean(templates, probes);
        return shares;
    }

    private static boolean grows(double[] s) {
        for (int i = 1; i < s.length; i++) {
            if (s[i] < s[i - 1]) {
                return false;
            }
        }
        return s[s.length - 1] > s[0];
    }

    private static String curve(double[] s) {
        StringBuilder sb = new StringBuilder();
        for (double v : s) {
            sb.append(String.format(java.util.Locale.ROOT, "%.3f ", v));
        }
        return sb.toString().trim();
    }

    /** 2. 10 % de « Jarvis » seuls acceptés : le score moyen monte, la part au-dessus du seuil grandit. */
    private void naiveJarvisAlone() {
        List<float[]> seeds = seedTemplates(20);
        float threshold = threshold(seeds);
        float[][][] probes = probes(0);
        double[] means = new double[2];
        double[] shares = naive(0, 0.10, probes, seeds, threshold, means);
        System.out.println("  jarvis seul, politique naive : seuil " + String.format(java.util.Locale.ROOT, "%.3f", threshold)
                + ", score moyen " + String.format(java.util.Locale.ROOT, "%.4f -> %.4f", means[0], means[1])
                + ", part au-dessus du seuil (tours 0 50 100 150 200) : " + curve(shares));
        expect("naïf, « Jarvis » seul : le score moyen monte", means[1] > means[0]);
        expect("naïf, « Jarvis » seul : la part au-dessus du seuil grandit d'un palier à l'autre", grows(shares));
    }

    /** 3. 2 % de « Hey Jarvis » de télé : la part de la télé au-dessus du seuil grandit. */
    private void naiveTv() {
        List<float[]> seeds = seedTemplates(20);
        float threshold = threshold(seeds);
        float[][][] probes = probes(1);
        double[] means = new double[2];
        double[] shares = naive(1, 0.02, probes, seeds, threshold, means);
        System.out.println("  télé, politique naive : seuil " + String.format(java.util.Locale.ROOT, "%.3f", threshold)
                + ", score moyen " + String.format(java.util.Locale.ROOT, "%.4f -> %.4f", means[0], means[1])
                + ", part au-dessus du seuil : " + curve(shares));
        expect("naïf, télé : le score moyen monte", means[1] > means[0]);
        expect("naïf, télé : la part au-dessus du seuil grandit", grows(shares));
    }

    /** 4. Négatifs naïfs : relever negMax ne change pas le seuil tant que aloneMax est la référence. */
    private void naiveNegatives() {
        float posLow = 0.913f;
        float aloneMax = 0.908f;
        float base = VoiceprintMatcher.thresholdFor(posLow, 0.852f, aloneMax);
        float at90 = VoiceprintMatcher.thresholdFor(posLow, 0.90f, aloneMax);
        expect("negMax relevé à 0,90 (aloneMax 0,908, posLow 0,913) : seuil identique au bit près",
                Float.floatToIntBits(base) == Float.floatToIntBits(at90));
        float at915 = VoiceprintMatcher.thresholdFor(posLow, 0.915f, aloneMax);
        // Écart avec le cahier (§ 5.4 cas 4 : « identique aussi ») : au-delà de posLow, negMax redevient la référence.
        System.out.println("  negMax 0,915 : seuil " + at915 + " contre " + base + " (posLow " + posLow + ")");
        expect("negMax relevé à 0,915 (au-delà de posLow) : le seuil change ET dépasse posLow (refus des vrais appels)",
                Float.floatToIntBits(base) != Float.floatToIntBits(at915) && at915 > posLow);
    }

    /** 5. Garde-fous de la phase C : plafond de 8 gabarits, distance au centre, gabarit seulement si commande envoyée sans STOP. */
    private void guards() {
        List<float[]> seeds = seedTemplates(20);
        float threshold = threshold(seeds);
        float[][][] probes = probes(0);
        double[] naiveMeans = new double[2];
        double[] naiveShares = naive(0, 0.10, probes, seeds, threshold, naiveMeans);

        float[] center = center(seeds);
        float maxSeedDistance = 0f;
        for (float[] t : seeds) {
            maxSeedDistance = Math.max(maxSeedDistance, VoiceprintMatcher.dot(center, t));
        }
        float minSeedCos = 1f;
        for (float[] t : seeds) {
            minSeedCos = Math.min(minSeedCos, VoiceprintMatcher.dot(center, t));
        }
        List<float[]> templates = new ArrayList<>(seeds);
        int learned = 0;
        double[] shares = new double[5];
        shares[0] = share(templates, probes, threshold);
        double startMean = mean(templates, probes);
        for (int turn = 1; turn <= TURNS; turn++) {
            boolean bad = rnd.nextDouble() < 0.10;
            float[][] event = bad ? alone() : call();
            // Un faux réveil se voit à la suite : STOP ou commande vide dans 70 % des cas ; un vrai appel dans 5 %.
            boolean doubtful = rnd.nextDouble() < (bad ? 0.70 : 0.05);
            if (score(templates, event) >= threshold && !doubtful && learned < 8) {
                float[] t = templateOf(event);
                if (VoiceprintMatcher.dot(center, t) >= minSeedCos) {
                    templates.add(t);
                    learned++;
                }
            }
            if (turn % 50 == 0) {
                shares[turn / 50] = share(templates, probes, threshold);
            }
        }
        double endMean = mean(templates, probes);
        System.out.println("  garde-fous : " + learned + " gabarit(s) appris, part au-dessus du seuil : " + curve(shares)
                + " | naïf : " + curve(naiveShares));
        System.out.println("  score moyen « Jarvis » seul : garde-fous " + String.format(java.util.Locale.ROOT,
                "%.4f -> %.4f", startMean, endMean) + " | naïf " + String.format(java.util.Locale.ROOT, "%.4f -> %.4f",
                naiveMeans[0], naiveMeans[1]));
        expect("garde-fous : au plus 8 gabarits appris", learned <= 8);
        expect("garde-fous : la dérive du « Jarvis » seul est plus faible que la naïve (score moyen)",
                endMean - startMean < naiveMeans[1] - naiveMeans[0]);
        expect("garde-fous : la part au-dessus du seuil finit au plus au niveau de la naïve",
                shares[4] <= naiveShares[4]);
    }

    private static float[] center(List<float[]> templates) {
        float[] sum = new float[templates.get(0).length];
        for (float[] t : templates) {
            for (int i = 0; i < sum.length; i++) {
                sum[i] += t[i];
            }
        }
        return VoiceprintMatcher.normalize(sum);
    }
}
