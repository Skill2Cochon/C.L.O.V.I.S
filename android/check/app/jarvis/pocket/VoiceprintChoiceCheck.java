package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Banc Java pur (lancé par build.sh) de l'empreinte « formule entière » (1.26) : durée couverte par un gabarit, règle
 * de choix du span ({@link VoiceprintMatcher#choose}), champ {@code form} du fichier (aller-retour, fichier d'avant la
 * 1.26), calibration à grand span sur des clips synthétiques ; puis (1.26 bis) les clips « nom seul » : seuil,
 * séparation, choix par min(marge, séparation), fichier, et preuve que sans clips « nom seul » tout est identique. Aucun modèle, aucun audio. Code de sortie 1 si un cas échoue.
 */
public final class VoiceprintChoiceCheck {
    private static int failures;
    private static int total;

    private VoiceprintChoiceCheck() {
    }

    public static void main(String[] args) {
        coverCases();
        choiceCases();
        formCases();
        calibrateCases();
        aloneThresholdCases();
        aloneChoiceCases();
        aloneFileCases();
        aloneCalibrateCases();
        stage1SeparationCases();
        phraseDurationCases();
        robustDurationCases();
        if (failures > 0) {
            System.out.println("VoiceprintChoiceCheck : " + failures + " échec(s) sur " + total);
            System.exit(1);
        }
        System.out.println("VoiceprintChoiceCheck : " + total + "/" + total + " OK");
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static VoiceprintMatcher.Voiceprint print(int span, float posLow, float negMax) {
        float[][] templates = {new float[span * VoiceprintMatcher.EMBEDDING_SIZE]};
        return new VoiceprintMatcher.Voiceprint(span, templates, negMax + 0.6f * (posLow - negMax), posLow, negMax, 8,
                0L, new float[0]);
    }

    /** Empreinte avec {@code aloneMax} mesuré sur 3 clips « nom seul » ; seuil par la règle de l'app. */
    private static VoiceprintMatcher.Voiceprint alonePrint(int span, float posLow, float negMax, float aloneMax) {
        float[][] templates = {new float[span * VoiceprintMatcher.EMBEDDING_SIZE]};
        return new VoiceprintMatcher.Voiceprint(span, templates,
                VoiceprintMatcher.thresholdFor(posLow, negMax, aloneMax), posLow, negMax, 8, 0L, new float[0],
                VoiceprintMatcher.FORM_NAME, aloneMax, 3);
    }

    private static void aloneThresholdCases() {
        boolean same = true;
        float[][] pairs = {{0.95f, 0.85f}, {0.923f, 0.882f}, {0.99f, 0.91f}, {0.901f, 0.86f}, {0.5f, 0.6f}};
        for (float[] pair : pairs) {
            float old = (float) (pair[1] + 0.6 * (pair[0] - pair[1]));
            same &= Float.floatToIntBits(old) == Float.floatToIntBits(
                    VoiceprintMatcher.thresholdFor(pair[0], pair[1], Float.NaN));
        }
        expect("seuil sans nom seul : au bit près celui de la 1.26 (negMax + 0,6 × marge)", same);
        float t = VoiceprintMatcher.thresholdFor(0.95f, 0.85f, 0.92f);
        expect("nom seul entre negMax et posLow : seuil au-dessus de aloneMax, sous posLow (0,92 + 0,6 × 0,03)",
                t > 0.92f && t < 0.95f && Math.abs(t - 0.938f) < 1e-4);
        expect("nom seul sous negMax : seuil inchangé", VoiceprintMatcher.thresholdFor(0.95f, 0.85f, 0.80f)
                == VoiceprintMatcher.thresholdFor(0.95f, 0.85f, Float.NaN));
        expect("nom seul au-dessus de posLow : impossible sans refuser les vrais appels -> seuil de la parole",
                VoiceprintMatcher.thresholdFor(0.95f, 0.85f, 0.97f)
                        == VoiceprintMatcher.thresholdFor(0.95f, 0.85f, Float.NaN));
        expect("nom seul égal à posLow : seuil de la parole, jamais au-dessus de posLow",
                VoiceprintMatcher.thresholdFor(0.95f, 0.85f, 0.95f) < 0.95f);
        expect("étiquettes de séparation : 0,08 bonne, 0,079 moyenne, 0,04 moyenne, 0,039 faible, NaN inconnue",
                VoiceprintMatcher.Separation.fromValue(0.08) == VoiceprintMatcher.Separation.GOOD
                        && VoiceprintMatcher.Separation.fromValue(0.079) == VoiceprintMatcher.Separation.MEDIUM
                        && VoiceprintMatcher.Separation.fromValue(0.04) == VoiceprintMatcher.Separation.MEDIUM
                        && VoiceprintMatcher.Separation.fromValue(0.039) == VoiceprintMatcher.Separation.WEAK
                        && VoiceprintMatcher.Separation.fromValue(Double.NaN) == VoiceprintMatcher.Separation.UNKNOWN);
        expect("libellés : bonne, moyenne, faible, inconnue", "bonne".equals(VoiceprintMatcher.Separation.GOOD.label)
                && "moyenne".equals(VoiceprintMatcher.Separation.MEDIUM.label)
                && "faible".equals(VoiceprintMatcher.Separation.WEAK.label)
                && "inconnue".equals(VoiceprintMatcher.Separation.UNKNOWN.label));
        VoiceprintMatcher.Voiceprint bad = alonePrint(8, 0.95f, 0.85f, 0.97f);
        expect("séparation négative -> « faible »", bad.separation() == VoiceprintMatcher.Separation.WEAK
                && bad.separationValue() < 0);
    }

    private static void aloneChoiceCases() {
        String hey = VoiceprintMatcher.FORM_HEY_NAME;
        // Cas du rapport APP : 8 a la plus grande marge, mais laisse passer le nom seul ; 12 le sépare.
        List<VoiceprintMatcher.Voiceprint> measured = Arrays.asList(alonePrint(6, 0.99f, 0.85f, 0.80f),
                alonePrint(8, 0.97f, 0.85f, 0.96f), alonePrint(10, 0.96f, 0.85f, 0.92f),
                alonePrint(12, 0.95f, 0.85f, 0.86f));
        VoiceprintMatcher.Voiceprint chosen = VoiceprintMatcher.choose(measured, hey);
        expect("avec nom seul : min(marge, séparation) -> 12 (clé 0,09), pas 8 (clé 0,01) ni 6 (ne couvre pas)",
                chosen != null && chosen.span == 12 && chosen.isPhrase() && chosen.hasAlone());
        List<VoiceprintMatcher.Voiceprint> plain = Arrays.asList(print(6, 0.99f, 0.85f), print(8, 0.97f, 0.85f),
                print(10, 0.96f, 0.85f), print(12, 0.95f, 0.85f));
        VoiceprintMatcher.Voiceprint old = VoiceprintMatcher.choose(plain, hey);
        expect("sans nom seul : mêmes marges -> 8 (règle du rapport APP), séparation inconnue",
                old != null && old.span == 8 && old.separation() == VoiceprintMatcher.Separation.UNKNOWN);
        List<VoiceprintMatcher.Voiceprint> marginBound = Arrays.asList(alonePrint(8, 0.90f, 0.85f, 0.70f),
                alonePrint(10, 0.94f, 0.85f, 0.86f));
        VoiceprintMatcher.Voiceprint m = VoiceprintMatcher.choose(marginBound, hey);
        expect("la marge compte aussi : 8 (marge 0,05, sép. 0,20 -> clé 0,05) perd contre 10 (clé 0,08)",
                m != null && m.span == 10);
        List<VoiceprintMatcher.Voiceprint> tie = Arrays.asList(alonePrint(12, 0.95f, 0.85f, 0.88f),
                alonePrint(8, 0.95f, 0.85f, 0.88f), alonePrint(10, 0.95f, 0.85f, 0.88f));
        VoiceprintMatcher.Voiceprint tied = VoiceprintMatcher.choose(tie, hey);
        expect("clé égale -> plus petit span (8)", tied != null && tied.span == 8);
        List<VoiceprintMatcher.Voiceprint> none = Arrays.asList(alonePrint(8, 0.95f, 0.85f, 0.97f),
                alonePrint(10, 0.95f, 0.85f, 0.94f), alonePrint(12, 0.95f, 0.85f, 0.96f));
        VoiceprintMatcher.Voiceprint weak = VoiceprintMatcher.choose(none, hey);
        expect("aucun span ne sépare le nom seul : la séance N'ÉCHOUE PAS, meilleur span (10), « faible »",
                weak != null && weak.span == 10 && weak.separation() == VoiceprintMatcher.Separation.WEAK);
        List<VoiceprintMatcher.Voiceprint> insufficient = Arrays.asList(alonePrint(8, 0.87f, 0.86f, 0.50f),
                alonePrint(12, 0.88f, 0.86f, 0.40f));
        expect("bonne séparation mais marge insuffisante contre la parole -> aucune (comme avant)",
                VoiceprintMatcher.choose(insufficient, hey) == null);
        List<VoiceprintMatcher.Voiceprint> nameForm = Arrays.asList(alonePrint(1, 0.95f, 0.85f, 0.99f),
                alonePrint(12, 0.99f, 0.85f, 0.50f));
        VoiceprintMatcher.Voiceprint n = VoiceprintMatcher.choose(nameForm, VoiceprintMatcher.FORM_NAME);
        expect("forme nom : toujours span 1, séparation ignorée", n != null && n.span == 1);
        expect("forme formule gardée par withForm, avec aloneMax", weak.isPhrase() && weak.aloneClips == 3
                && weak.aloneMax == 0.94f);
    }

    private static void aloneFileCases() {
        VoiceprintMatcher.Voiceprint p = alonePrint(12, 0.95f, 0.85f, 0.86f).withForm(VoiceprintMatcher.FORM_HEY_NAME);
        String json = p.toJson();
        VoiceprintMatcher.Voiceprint back = VoiceprintMatcher.Voiceprint.fromJson(json);
        expect("fichier : aloneMax, aloneClips et séparation écrits et relus", json.contains("\"separation\":\"bonne\"")
                && back.aloneMax == 0.86f && back.aloneClips == 3 && back.separation() == VoiceprintMatcher.Separation.GOOD
                && back.threshold == p.threshold && back.isPhrase() && back.clips == 8);
        VoiceprintMatcher.Voiceprint w = VoiceprintMatcher.Voiceprint.fromJson(
                alonePrint(8, 0.95f, 0.85f, 0.97f).toJson());
        expect("fichier : séparation « faible » relue", w.separation() == VoiceprintMatcher.Separation.WEAK);
        String old = "{\"version\":1,\"span\":1,\"threshold\":0.9,\"posLow\":0.92,\"negMax\":0.88,\"clips\":8,"
                + "\"createdMs\":5,\"templates\":[[" + zeros(VoiceprintMatcher.EMBEDDING_SIZE) + "]]}";
        expect("fichier d'avant (sans séparation) lu comme « inconnue »", VoiceprintMatcher.Voiceprint.fromJson(old)
                .separation() == VoiceprintMatcher.Separation.UNKNOWN);
        String app126 = old.replace("{\"version\":1,", "{\"version\":1,\"form\":\"hey_name\",");
        VoiceprintMatcher.Voiceprint a = VoiceprintMatcher.Voiceprint.fromJson(app126);
        expect("fichier du rapport APP (form sans séparation) : formule, « inconnue »", a.isPhrase()
                && a.separation() == VoiceprintMatcher.Separation.UNKNOWN && !a.hasAlone());
        String labelOnly = old.replace("{\"version\":1,", "{\"version\":1,\"separation\":\"bonne\",");
        expect("étiquette sans aloneMax -> « inconnue »", VoiceprintMatcher.Voiceprint.fromJson(labelOnly)
                .separation() == VoiceprintMatcher.Separation.UNKNOWN);
        String oddLabel = json.replace("\"separation\":\"bonne\"", "\"separation\":\"BONNE\"");
        expect("étiquette inconnue avec aloneMax -> « inconnue »", VoiceprintMatcher.Voiceprint.fromJson(oddLabel)
                .separation() == VoiceprintMatcher.Separation.UNKNOWN);
        String unknownJson = print(8, 0.95f, 0.85f).toJson();
        expect("sans nom seul : « inconnue » écrit, pas de aloneMax", unknownJson.contains("\"separation\":\"inconnue\"")
                && !unknownJson.contains("aloneMax"));
        expect("describe sans nom seul : texte de la 1.26 (pas de séparation)",
                !VoiceprintMatcher.describe(print(8, 0.95f, 0.85f)).contains("séparation")
                        && VoiceprintMatcher.describe(p).contains("séparation 0.090 (bonne)"));
    }

    /** Preuve sur clips synthétiques : calibrate sans clips « nom seul » == 1.26 ; avec, aloneMax = meilleur score. */
    private static void aloneCalibrateCases() {
        List<VoiceprintMatcher.Clip> words = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            words.add(clip(0.30f + 0.01f * i, 38, 14));
        }
        List<VoiceprintMatcher.Clip> speech = Arrays.asList(clip(0.9f, 250, 200));
        List<VoiceprintMatcher.Clip> alone = Arrays.asList(clip(0.33f, 30, 8), clip(0.6f, 30, 8), clip(0.31f, 30, 6));
        boolean identical = true;
        boolean measured = true;
        List<VoiceprintMatcher.Voiceprint> before = new ArrayList<>();
        List<VoiceprintMatcher.Voiceprint> empty = new ArrayList<>();
        for (int span : VoiceprintMatcher.SWEEP_SPANS) {
            VoiceprintMatcher.Voiceprint a = VoiceprintMatcher.calibrate(words, speech, span, 7L);
            VoiceprintMatcher.Voiceprint b = VoiceprintMatcher.calibrate(words, speech,
                    new ArrayList<VoiceprintMatcher.Clip>(), span, 7L);
            before.add(a);
            empty.add(b);
            identical &= Float.floatToIntBits(a.threshold) == Float.floatToIntBits(b.threshold)
                    && a.posLow == b.posLow && a.negMax == b.negMax && !a.hasAlone() && !b.hasAlone()
                    && a.toJson().equals(b.toJson())
                    && Float.floatToIntBits(a.threshold) == Float.floatToIntBits(
                            (float) (a.negMax + 0.6 * (a.posLow - a.negMax)));
            VoiceprintMatcher.Voiceprint c = VoiceprintMatcher.calibrate(words, speech, alone, span, 7L);
            float best = 0f;
            for (VoiceprintMatcher.Clip clip : alone) {
                best = Math.max(best, VoiceprintMatcher.maxScore(clip, c));
            }
            measured &= c.aloneClips == 3 && c.aloneMax == best && c.posLow == a.posLow && c.negMax == a.negMax
                    && c.threshold == VoiceprintMatcher.thresholdFor(c.posLow, c.negMax, c.aloneMax)
                    && (c.aloneMax <= c.negMax || c.aloneMax >= c.posLow || c.threshold > c.aloneMax);
        }
        expect("calibrate sans clips « nom seul » : seuil, posLow, negMax et fichier identiques à la 1.26", identical);
        VoiceprintMatcher.Voiceprint x = VoiceprintMatcher.choose(before, VoiceprintMatcher.FORM_HEY_NAME);
        VoiceprintMatcher.Voiceprint y = VoiceprintMatcher.choose(empty, VoiceprintMatcher.FORM_HEY_NAME);
        expect("choix sans clips « nom seul » : même span et même seuil qu'avant",
                (x == null && y == null) || (x != null && y != null && x.span == y.span && x.threshold == y.threshold));
        expect("calibrate avec 3 clips « nom seul » : aloneMax = meilleur score glissant, seuil au-dessus quand possible",
                measured);
    }

    /** Seuil réel de l'étage 1 (WakeEngine.recompute sans plancher ni relèvement, qui ne peuvent que le monter). */
    private static float stage1(VoiceprintMatcher.Voiceprint p, int level) {
        return p.effectiveThreshold(level) - VoiceprintMatcher.STAGE1_RELAX;
    }

    /**
     * Reprise 1.26, défaut 1 : l'étiquette de séparation suit le vrai seuil de l'étage 1 (relâchement 0,03 et curseur).
     * Avant, une séparation de 0,045 était « moyenne » alors que le nom seul appris passait l'étage 1.
     */
    private static void stage1SeparationCases() {
        expect("STAGE1_RELAX : 0,03 (même valeur que WakeEngine)", VoiceprintMatcher.STAGE1_RELAX == 0.03f);
        VoiceprintMatcher.Voiceprint s45 = alonePrint(12, 0.95f, 0.85f, 0.905f);
        expect("séparation 0,045 : brute « moyenne » mais « faible » (nom seul au-dessus du seuil de l'étage 1)",
                VoiceprintMatcher.Separation.fromValue(s45.separationValue()) == VoiceprintMatcher.Separation.MEDIUM
                        && s45.separation() == VoiceprintMatcher.Separation.WEAK && s45.aloneMax >= stage1(s45, 0));
        VoiceprintMatcher.Voiceprint s55 = alonePrint(12, 0.95f, 0.85f, 0.895f);
        expect("séparation 0,055 : « moyenne » au cran 0, « faible » au cran +1",
                s55.separation(0) == VoiceprintMatcher.Separation.MEDIUM
                        && s55.separation(1) == VoiceprintMatcher.Separation.WEAK);
        VoiceprintMatcher.Voiceprint s90 = alonePrint(12, 0.95f, 0.85f, 0.86f);
        expect("séparation 0,09 « bonne » : bonne aux crans 0 et +1, « faible » au cran +2",
                s90.separation(0) == VoiceprintMatcher.Separation.GOOD
                        && s90.separation(1) == VoiceprintMatcher.Separation.GOOD
                        && s90.separation(2) == VoiceprintMatcher.Separation.WEAK);
        expect("cran négatif : l'étiquette ne s'améliore pas (0,045 reste « faible » à -2)",
                s45.separation(-2) == VoiceprintMatcher.Separation.WEAK);
        expect("sans nom seul : « inconnue » à tous les crans", print(12, 0.95f, 0.85f).separation(2)
                == VoiceprintMatcher.Separation.UNKNOWN && Float.isNaN(print(12, 0.95f, 0.85f).stage1AloneMargin(0)));
        // Propriété : jamais une étiquette autre que « faible » quand le nom seul appris passe le vrai étage 1.
        boolean coherent = true;
        for (int a = 0; a <= 130; a++) {
            float aloneMax = 0.82f + 0.001f * a;
            VoiceprintMatcher.Voiceprint p = alonePrint(12, 0.95f, 0.85f, aloneMax);
            for (int level = -2; level <= 2; level++) {
                boolean passes = p.aloneMax >= stage1(p, Math.max(0, level));
                boolean weak = p.separation(level) == VoiceprintMatcher.Separation.WEAK;
                coherent &= !passes || weak;
            }
        }
        expect("cohérence : nom seul appris au-dessus du seuil de l'étage 1 -> toujours « faible » (131 × 5 cas)",
                coherent);
        expect("fichier : étiquette écrite au cran 0 (0,045 -> « faible »)", s45.toJson().contains(
                "\"separation\":\"faible\""));
        expect("describe : marge de l'étage 1 sur le nom seul journalisée",
                VoiceprintMatcher.describe(s45).contains("marge étage 1 sur le nom seul -0.003"));
    }

    private static VoiceprintMatcher.Voiceprint timedPrint(int span, float posLow, float negMax, int speechMs) {
        float[][] templates = {new float[span * VoiceprintMatcher.EMBEDDING_SIZE]};
        return new VoiceprintMatcher.Voiceprint(span, templates, negMax + 0.6f * (posLow - negMax), posLow, negMax, 8,
                0L, new float[0], VoiceprintMatcher.FORM_NAME, Float.NaN, 0, speechMs);
    }

    /**
     * Reprise 1.26, défaut 2 : une répétition de la formule trop courte (nom seul) est repérable, et un span dont le
     * gabarit décalé de 160 ms ne couvre plus la parole médiane n'est jamais retenu.
     */
    private static void phraseDurationCases() {
        expect("décalage du dernier gabarit : 160 ms", VoiceprintMatcher.TEMPLATE_SHIFT_MS == 160);
        expect("parole d'un clip : 14 blocs parlés -> 1120 ms", VoiceprintMatcher.speechSpanMs(clip(0.3f, 38, 14)) == 1120);
        expect("plancher 0,6 s : nom seul (7 blocs, 560 ms) dessous ; formule rapide (8 blocs, 640 ms) au-dessus",
                VoiceprintMatcher.MIN_PHRASE_SPEECH_MS == 600
                        && VoiceprintMatcher.speechSpanMs(clip(0.3f, 38, 7)) < VoiceprintMatcher.MIN_PHRASE_SPEECH_MS
                        && VoiceprintMatcher.speechSpanMs(clip(0.3f, 38, 8)) >= VoiceprintMatcher.MIN_PHRASE_SPEECH_MS);
        List<VoiceprintMatcher.Clip> phrases = Arrays.asList(clip(0.3f, 38, 10), clip(0.3f, 38, 11), clip(0.3f, 38, 12));
        List<VoiceprintMatcher.Clip> names = Arrays.asList(clip(0.3f, 38, 7), clip(0.3f, 38, 8), clip(0.3f, 38, 9));
        expect("séance : formule 880 ms contre nom seul 640 ms -> le « hey » est là",
                !VoiceprintMatcher.heyMissing(phrases, names));
        expect("séance : « Jarvis » dit à l'étape formule (même durée que le nom seul) -> « hey » manquant",
                VoiceprintMatcher.heyMissing(names, names));
        expect("séance : écart de 80 ms seulement (< 100) -> « hey » manquant", VoiceprintMatcher.heyMissing(
                Arrays.asList(clip(0.3f, 38, 9)), Arrays.asList(clip(0.3f, 38, 8))));
        expect("séance sans nom seul : rien à comparer -> pas de refus", !VoiceprintMatcher.heyMissing(names,
                new ArrayList<VoiceprintMatcher.Clip>()));
        int n = VoiceprintMatcher.LEAD_PAD_BLOCKS + 38 + VoiceprintMatcher.TAIL_PAD_BLOCKS;
        expect("clip silencieux : 0 ms", VoiceprintMatcher.speechSpanMs(new VoiceprintMatcher.Clip(
                new float[n][VoiceprintMatcher.EMBEDDING_SIZE], new float[n])) == 0);
        List<VoiceprintMatcher.Voiceprint> slow = Arrays.asList(timedPrint(8, 0.99f, 0.85f, 1200),
                timedPrint(10, 0.95f, 0.85f, 1200), timedPrint(12, 0.94f, 0.85f, 1200));
        VoiceprintMatcher.Voiceprint c = VoiceprintMatcher.choose(slow, VoiceprintMatcher.FORM_HEY_NAME);
        expect("parole 1200 ms : span 8 écarté (1335 − 160 = 1175 < 1200) malgré la plus grande marge -> 10",
                c != null && c.span == 10 && c.speechMs == 1200);
        expect("forme nom : la durée n'est pas regardée (span 1)", VoiceprintMatcher.choose(Arrays.asList(
                timedPrint(1, 0.95f, 0.85f, 1500)), VoiceprintMatcher.FORM_NAME) != null);
        List<VoiceprintMatcher.Voiceprint> tooSlow = Arrays.asList(timedPrint(8, 0.99f, 0.85f, 1600),
                timedPrint(12, 0.95f, 0.85f, 1600));
        expect("parole 1600 ms : aucun span ne couvre -> séance refusée, motif « trop lente »",
                VoiceprintMatcher.choose(tooSlow, VoiceprintMatcher.FORM_HEY_NAME) == null
                        && VoiceprintMatcher.phraseTooLong(tooSlow));
        expect("motif « trop lente » faux quand un span couvre, ou quand la marge manque",
                !VoiceprintMatcher.phraseTooLong(slow) && !VoiceprintMatcher.phraseTooLong(Arrays.asList(
                        timedPrint(12, 0.87f, 0.86f, 1600))));
        expect("durée inconnue (0) : choix inchangé (8)", VoiceprintMatcher.choose(Arrays.asList(
                timedPrint(8, 0.99f, 0.85f, 0), timedPrint(12, 0.94f, 0.85f, 0)), VoiceprintMatcher.FORM_HEY_NAME).span == 8);
        List<VoiceprintMatcher.Clip> words = new ArrayList<>();
        for (int voiced : new int[] {10, 12, 14, 16, 18}) {
            words.add(clip(0.30f + 0.001f * voiced, 38, voiced));
        }
        VoiceprintMatcher.Voiceprint cal = VoiceprintMatcher.calibrate(words, Arrays.asList(clip(0.9f, 250, 200)), 8, 0L);
        expect("calibrate : parole médiane des répétitions (14 blocs -> 1120 ms), gardée par withForm",
                cal.speechMs == 1120 && cal.withForm(VoiceprintMatcher.FORM_HEY_NAME).speechMs == 1120);
        expect("speechMs non écrit dans le fichier (relu à 0)", !cal.toJson().contains("speech")
                && VoiceprintMatcher.Voiceprint.fromJson(cal.toJson()).speechMs == 0);
        expect("describeSpan : parole médiane et gabarit trop court signalés", VoiceprintMatcher.describeSpan(
                slow.get(0)).contains("parole médiane 1200 ms, gabarit trop court pour la parole"));
    }

    private static void coverCases() {
        expect("span 1 couvre 775 ms (76 trames mel)", VoiceprintMatcher.coverMs(1) == 775);
        expect("span 6 couvre 1175 ms", VoiceprintMatcher.coverMs(6) == 1175);
        expect("span 7 couvre 1255 ms", VoiceprintMatcher.coverMs(7) == 1255);
        expect("span 8 couvre 1335 ms", VoiceprintMatcher.coverMs(8) == 1335);
        expect("span 12 couvre 1655 ms", VoiceprintMatcher.coverMs(12) == 1655);
        expect("formule couverte : non pour 1, 4, 6 ; oui pour 8, 10, 12", !VoiceprintMatcher.coversPhrase(1)
                && !VoiceprintMatcher.coversPhrase(4) && !VoiceprintMatcher.coversPhrase(6)
                && VoiceprintMatcher.coversPhrase(8) && VoiceprintMatcher.coversPhrase(10)
                && VoiceprintMatcher.coversPhrase(12));
        expect("balayage : contient 1, 4, 6, 8, 12", Arrays.toString(VoiceprintMatcher.SWEEP_SPANS)
                .matches(".*\\b1\\b.*\\b4\\b.*\\b6\\b.*\\b8\\b.*\\b12\\b.*"));
        expect("au moins un span du balayage couvre la formule", VoiceprintMatcher.coversPhrase(
                VoiceprintMatcher.SWEEP_SPANS[VoiceprintMatcher.SWEEP_SPANS.length - 1]));
    }

    private static void choiceCases() {
        List<VoiceprintMatcher.Voiceprint> all = Arrays.asList(print(1, 0.95f, 0.85f), print(4, 0.96f, 0.85f),
                print(6, 0.99f, 0.85f), print(8, 0.93f, 0.86f), print(10, 0.94f, 0.86f), print(12, 0.92f, 0.86f));
        VoiceprintMatcher.Voiceprint name = VoiceprintMatcher.choose(all, VoiceprintMatcher.FORM_NAME);
        expect("forme nom : span 1, comme avant la 1.26", name != null && name.span == 1
                && VoiceprintMatcher.FORM_NAME.equals(name.form));
        VoiceprintMatcher.Voiceprint hey = VoiceprintMatcher.choose(all, VoiceprintMatcher.FORM_HEY_NAME);
        expect("forme formule : plus grande marge parmi les spans couvrants (10), jamais 6 qui ne couvre pas",
                hey != null && hey.span == 10 && hey.isPhrase());
        List<VoiceprintMatcher.Voiceprint> shortOnly = Arrays.asList(print(1, 0.99f, 0.85f), print(6, 0.99f, 0.85f),
                print(8, 0.87f, 0.86f), print(12, 0.88f, 0.86f));
        expect("forme formule : couvrants de qualité insuffisante -> aucune (ancienne empreinte gardée)",
                VoiceprintMatcher.choose(shortOnly, VoiceprintMatcher.FORM_HEY_NAME) == null);
        List<VoiceprintMatcher.Voiceprint> weakName = Arrays.asList(print(1, 0.87f, 0.86f), print(8, 0.99f, 0.85f));
        expect("forme nom : span 1 insuffisant -> aucune (même si 8 est bon)",
                VoiceprintMatcher.choose(weakName, VoiceprintMatcher.FORM_NAME) == null);
        List<VoiceprintMatcher.Voiceprint> tie = Arrays.asList(print(12, 0.95f, 0.85f), print(8, 0.95f, 0.85f));
        VoiceprintMatcher.Voiceprint tied = VoiceprintMatcher.choose(tie, VoiceprintMatcher.FORM_HEY_NAME);
        expect("formule : marge égale -> plus petit span", tied != null && tied.span == 8);
        expect("formule : qualité moyenne (marge 0,041) suffit", VoiceprintMatcher.choose(
                Arrays.asList(print(8, 0.901f, 0.86f)), VoiceprintMatcher.FORM_HEY_NAME) != null);
        expect("formule : marge 0,039 refusée", VoiceprintMatcher.choose(
                Arrays.asList(print(8, 0.899f, 0.86f)), VoiceprintMatcher.FORM_HEY_NAME) == null);
        expect("liste vide -> aucune", VoiceprintMatcher.choose(new ArrayList<VoiceprintMatcher.Voiceprint>(),
                VoiceprintMatcher.FORM_HEY_NAME) == null);
        expect("forme inconnue traitée comme nom", VoiceprintMatcher.choose(all, "autre").span == 1);
    }

    private static void formCases() {
        VoiceprintMatcher.Voiceprint phrase = print(8, 0.95f, 0.85f).withForm(VoiceprintMatcher.FORM_HEY_NAME);
        String json = phrase.toJson();
        VoiceprintMatcher.Voiceprint back = VoiceprintMatcher.Voiceprint.fromJson(json);
        expect("fichier : form hey_name écrit et relu", json.contains("\"form\":\"hey_name\"") && back.isPhrase()
                && back.span == 8);
        expect("fichier : form name écrit", print(1, 0.95f, 0.85f).toJson().contains("\"form\":\"name\""));
        String old = "{\"version\":1,\"span\":1,\"threshold\":0.9,\"posLow\":0.92,\"negMax\":0.88,\"clips\":8,"
                + "\"createdMs\":5,\"templates\":[[" + zeros(VoiceprintMatcher.EMBEDDING_SIZE) + "]]}";
        VoiceprintMatcher.Voiceprint legacy = VoiceprintMatcher.Voiceprint.fromJson(old);
        expect("fichier d'avant la 1.26 (sans form) lu comme « name »", VoiceprintMatcher.FORM_NAME.equals(legacy.form)
                && !legacy.isPhrase() && legacy.span == 1 && legacy.clips == 8);
        String odd = old.replace("{\"version\":1,", "{\"version\":1,\"form\":\"HEY_NAME\",");
        expect("valeur de form inconnue lue comme « name »", !VoiceprintMatcher.Voiceprint.fromJson(odd).isPhrase());
        expect("withForm ne change pas l'original", !print(8, 0.95f, 0.85f).isPhrase() && phrase.isPhrase());
        expect("describeSpan : nombres seulement", VoiceprintMatcher.describeSpan(phrase)
                .startsWith("span 8 (couvre 1335 ms, formule couverte) : seuil "));
    }

    private static String zeros(int n) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < n; i++) {
            out.append(i == 0 ? "" : ",").append(i == 0 ? "1.0" : "0.0");
        }
        return out.toString();
    }

    /** Clips synthétiques : embeddings fixes (silence), puis « parole » ; calibration à chaque span du balayage. */
    private static void calibrateCases() {
        List<VoiceprintMatcher.Clip> words = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            words.add(clip(0.30f + 0.01f * i, 38, 14));
        }
        List<VoiceprintMatcher.Clip> speech = Arrays.asList(clip(0.9f, 250, 200));
        boolean ok = true;
        for (int span : VoiceprintMatcher.SWEEP_SPANS) {
            VoiceprintMatcher.Voiceprint p = VoiceprintMatcher.calibrate(words, speech, span, 0L);
            ok &= p.span == span && p.templateCount() == 18 && p.toJson().length() > 0;
        }
        expect("calibration possible à chaque span du balayage (12 blocs de silence en tête)", ok);
    }

    /** Clip de {@code blocks} blocs (plus 12 + 3 de remplissage) dont les {@code voiced} premiers sont parlés. */
    /**
     * 1.49 : durée de parole mesurée à partir d'une référence robuste (3e bloc le plus fort, comme WordShare), pas du
     * maximum : un pic d'appui 7 fois plus fort ne fausse plus la durée de la formule ni du nom seul. Les anciennes
     * {@code speechSpanMs} / {@code medianSpeechMs} restent telles quelles (preuve du défaut ci-dessous).
     */
    private static void robustDurationCases() {
        int block = VoiceprintMatcher.BLOCK * 1000 / VoiceprintMatcher.SAMPLE_RATE;
        VoiceprintMatcher.Clip plain = clip(0.3f, 38, 14);
        int base = VoiceprintMatcher.robustSpeechSpanMs(plain);
        expect("robuste : formule normale (14 blocs) = 1120 ms", base == 1120);
        VoiceprintMatcher.Clip early = spiked(plain, 0, 14000f);
        VoiceprintMatcher.Clip late = spiked(plain, 30, 14000f);
        expect("pic 7x en début : l'ancienne mesure s'effondre (preuve du défaut)",
                VoiceprintMatcher.speechSpanMs(early) < base - 2 * block);
        expect("pic 7x en début : durée robuste à +-1 bloc de la durée sans pic",
                Math.abs(VoiceprintMatcher.robustSpeechSpanMs(early) - base) <= block);
        expect("pic 7x en fin : l'ancienne mesure se trompe (preuve du défaut)",
                Math.abs(VoiceprintMatcher.speechSpanMs(late) - base) > block);
        expect("pic 7x en fin : durée robuste à +-1 bloc de la durée sans pic",
                Math.abs(VoiceprintMatcher.robustSpeechSpanMs(late) - base) <= block);
        VoiceprintMatcher.Clip alone = clip(0.3f, 38, 8);
        expect("nom seul normal : plus court que la formule", VoiceprintMatcher.robustSpeechSpanMs(alone) < base
                && VoiceprintMatcher.robustSpeechSpanMs(alone) == 640);
        List<VoiceprintMatcher.Clip> words = Arrays.asList(early, plain, late);
        List<VoiceprintMatcher.Clip> names = Arrays.asList(spiked(alone, 0, 14000f), alone, alone);
        expect("séance avec pics d'appui : l'ancienne règle refuse à tort (« hey » manquant)",
                VoiceprintMatcher.heyMissing(words, names));
        expect("séance avec pics d'appui : la règle robuste ne refuse pas",
                !VoiceprintMatcher.heyMissingRobust(words, names));
        expect("séance sans le « hey » : toujours refusée en robuste", VoiceprintMatcher.heyMissingRobust(names, names));
        expect("séance sans nom seul : pas de refus en robuste",
                !VoiceprintMatcher.heyMissingRobust(words, new ArrayList<VoiceprintMatcher.Clip>()));
        expect("médiane robuste de la formule avec pics = 1120", VoiceprintMatcher.robustMedianSpeechMs(words) == 1120);
        int n = VoiceprintMatcher.LEAD_PAD_BLOCKS + 38 + VoiceprintMatcher.TAIL_PAD_BLOCKS;
        expect("clip silencieux : 0 ms en robuste", VoiceprintMatcher.robustSpeechSpanMs(new VoiceprintMatcher.Clip(
                new float[n][VoiceprintMatcher.EMBEDDING_SIZE], new float[n])) == 0);
        expect("pic seul sans parole : 0 ms en robuste", VoiceprintMatcher.robustSpeechSpanMs(
                spiked(clip(0.3f, 38, 0), 3, 14000f)) == 0);
        expect("liste vide : 0 ms", VoiceprintMatcher.robustMedianSpeechMs(new ArrayList<VoiceprintMatcher.Clip>()) == 0);
    }

    /** Copie du clip avec un seul bloc de niveau {@code level} à l'index utile {@code data}. */
    private static VoiceprintMatcher.Clip spiked(VoiceprintMatcher.Clip clip, int data, float level) {
        float[] rms = clip.rms.clone();
        rms[VoiceprintMatcher.LEAD_PAD_BLOCKS + data] = level;
        return new VoiceprintMatcher.Clip(clip.embeddings, rms);
    }

    private static VoiceprintMatcher.Clip clip(float tilt, int blocks, int voiced) {
        int total = VoiceprintMatcher.LEAD_PAD_BLOCKS + blocks + VoiceprintMatcher.TAIL_PAD_BLOCKS;
        float[][] embeddings = new float[total][VoiceprintMatcher.EMBEDDING_SIZE];
        float[] rms = new float[total];
        for (int b = 0; b < total; b++) {
            int data = b - VoiceprintMatcher.LEAD_PAD_BLOCKS;
            boolean speaking = data >= 2 && data < 2 + voiced;
            for (int k = 0; k < VoiceprintMatcher.EMBEDDING_SIZE; k++) {
                embeddings[b][k] = speaking ? (float) Math.sin(k * tilt + b) : 0.1f;
            }
            rms[b] = speaking ? 2000f : data >= 0 && data < blocks ? 30f : 0f;
        }
        return new VoiceprintMatcher.Clip(embeddings, rms);
    }
}
