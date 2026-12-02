package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Banc Java pur (lancé par build.sh) de la décision de l'étage 2 en mode « hey » et du réglage wake_phrase : mots,
 * confiances, débuts et calme avant « hey », sur des audios synthétiques (aucun modèle, aucun WAV). Le banc sur WAV de
 * synthèse est dans WakeVerifyCheck (mode hey). Code de sortie 1 si un cas échoue.
 */
public final class WakeDecisionCheck {
    private static final int RATE = WakeDecision.SAMPLE_RATE;
    private static final int SPEECH = 3000;
    private static int failures;
    private static int total;

    private WakeDecisionCheck() {
    }

    public static void main(String[] args) {
        modeCases();
        grammarCases();
        ruleCases();
        startCases();
        leadCases();
        nameModeCases();
        phraseCases();
        phraseRefusals();
        phraseReportCases();
        if (failures > 0) {
            System.out.println("WakeDecisionCheck : " + failures + " échec(s) sur " + total);
            System.exit(1);
        }
        System.out.println("WakeDecisionCheck : " + total + "/" + total + " OK");
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static WakeDecision.Word w(String text, double conf, double start, double end) {
        return new WakeDecision.Word(text, conf, start, end);
    }

    /** 2 s : silence (bruit faible) puis parole de {@code from} à {@code to} secondes. */
    private static short[] audio(double from, double to, int noise, int speech) {
        short[] out = new short[RATE * 2];
        for (int i = 0; i < out.length; i++) {
            double t = (double) i / RATE;
            boolean voiced = t >= from && t < to;
            int value = (i % 2 == 0 ? noise : -noise) + (voiced ? (int) (speech * Math.sin(i * 0.3)) : 0);
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, value));
        }
        return out;
    }

    private static short[] heyAudio() {
        return audio(0.80, 1.70, 20, SPEECH);
    }

    private static List<WakeDecision.Word> heyJarvis(String hey, double start) {
        return Arrays.asList(w(hey, 0.30, start, start + 0.25), w("jarvis", 1.0, start + 0.25, 1.70));
    }

    private static void modeCases() {
        expect("réglage hey -> HEY", WakeDecision.Mode.fromSetting("hey") == WakeDecision.Mode.HEY);
        expect("réglage nom -> NAME", WakeDecision.Mode.fromSetting("nom") == WakeDecision.Mode.NAME);
        for (String bad : Arrays.asList(null, "", "HEY", " hey", "hé", "name", "true", "1")) {
            expect("réglage invalide [" + bad + "] -> null", WakeDecision.Mode.fromSetting(bad) == null);
        }
        expect("défaut = hey", WakeDecision.DEFAULT_MODE == WakeDecision.Mode.HEY);
        expect("formules dites", "Hey Jarvis".equals(WakeDecision.Mode.HEY.call) && "Jarvis".equals(WakeDecision.Mode.NAME.call));
        expect("fenêtres : hey 2 s, nom 1,6 s (1.14)", WakeDecision.Mode.HEY.verifySamples == 2 * RATE
                && WakeDecision.Mode.NAME.verifySamples == RATE * 16 / 10);
    }

    private static void grammarCases() {
        String hey = WakeDecision.grammarJson(WakeDecision.Mode.HEY);
        for (String word : Arrays.asList("hey", "hé", "eh", "et", "jarvis", "elle", "toi", "à", "jamais", "[unk]")) {
            expect("grammaire hey contient " + word, hey.contains("\"" + word + "\""));
        }
        expect("grammaire hey : aucun homophone voleur (est, les, mais)", !hey.contains("\"est\"")
                && !hey.contains("\"les\"") && !hey.contains("\"mais\""));
        String name = WakeDecision.grammarJson(WakeDecision.Mode.NAME);
        expect("grammaire nom inchangée (1.14)", name.equals(WakeDecision.grammarJson()) && !name.contains("\"hey\"")
                && !name.contains("\"elle\"") && name.startsWith("[\"jarvis\", ") && name.endsWith("\"[unk]\"]"));
        expect("leurres : 23 en nom, 30 en hey", WakeDecision.decoyCount() == 23
                && WakeDecision.decoyCount(WakeDecision.Mode.NAME) == 23 && WakeDecision.decoyCount(WakeDecision.Mode.HEY) == 30);
        expect("classe hey : hey, hé, eh et « et » (homophone), pas « elle »", WakeDecision.isHeyWord("et")
                && WakeDecision.isHeyWord("Hé") && !WakeDecision.isHeyWord("elle") && !WakeDecision.isHeyWord(null));
    }

    private static void ruleCases() {
        short[] a = heyAudio();
        for (String hey : Arrays.asList("hey", "hé", "eh", "et")) {
            expect(hey + " jarvis après un silence -> accepté", WakeDecision.acceptsHey(heyJarvis(hey, 0.80), a));
        }
        expect("hey jarvis + commande (mots après jarvis) -> accepté", WakeDecision.acceptsHey(Arrays.asList(
                w("hey", 1.0, 0.80, 1.05), w("jarvis", 1.0, 1.05, 1.70), w("[unk]", 0.9, 1.75, 1.95)), a));
        expect("jarvis seul -> refusé", !WakeDecision.acceptsHey(Arrays.asList(w("jarvis", 1.0, 0.8, 1.5)), a));
        expect("aucun mot -> refusé", !WakeDecision.acceptsHey(new ArrayList<WakeDecision.Word>(), a));
        expect("null -> refusé", !WakeDecision.acceptsHey(null, a));
        expect("hey seul -> refusé", !WakeDecision.acceptsHey(Arrays.asList(w("hey", 1.0, 0.8, 1.0)), a));
        expect("[unk] avant hey -> refusé", !WakeDecision.acceptsHey(Arrays.asList(w("[unk]", 0.9, 0.3, 0.7),
                w("hé", 0.3, 0.8, 1.0), w("jarvis", 1.0, 1.0, 1.7)), a));
        expect("toi et jarvis (leurre avant) -> refusé", !WakeDecision.acceptsHey(Arrays.asList(w("toi", 1.0, 0.4, 0.75),
                w("et", 0.3, 0.8, 1.0), w("jarvis", 1.0, 1.0, 1.7)), a));
        expect("hey puis un leurre puis jarvis -> refusé", !WakeDecision.acceptsHey(Arrays.asList(w("hey", 1.0, 0.8, 1.0),
                w("jamais", 0.8, 1.0, 1.3), w("jarvis", 1.0, 1.3, 1.7)), a));
        expect("jarvis hey -> refusé", !WakeDecision.acceptsHey(Arrays.asList(w("jarvis", 1.0, 0.8, 1.4),
                w("hey", 1.0, 1.4, 1.7)), a));
        expect("jarvis confiance 0,70 -> accepté (seuil inclus)", WakeDecision.acceptsHey(Arrays.asList(
                w("hey", 1.0, 0.8, 1.05), w("jarvis", 0.70, 1.05, 1.7)), a));
        expect("jarvis confiance 0,69 -> refusé", !WakeDecision.acceptsHey(Arrays.asList(
                w("hey", 1.0, 0.8, 1.05), w("jarvis", 0.69, 1.05, 1.7)), a));
        expect("jarvis confiance NaN -> refusé", !WakeDecision.acceptsHey(Arrays.asList(
                w("hey", 1.0, 0.8, 1.05), w("jarvis", Double.NaN, 1.05, 1.7)), a));
        expect("mots vides ignorés", WakeDecision.acceptsHey(Arrays.asList(w(" ", 1.0, 0.1, 0.2),
                w("Hey", 1.0, 0.8, 1.05), w("JARVIS", 1.0, 1.05, 1.7)), a));
        String reason = WakeDecision.judgeHey(Arrays.asList(w("toi", 1.0, 0.4, 0.75), w("et", 0.3, 0.8, 1.0),
                w("jarvis", 1.0, 1.0, 1.7)), a).reason;
        expect("journal : classe du mot, jamais le mot", reason.contains("leurre n° 24") && !reason.contains("toi"));
        expect("journal : [unk] -> inconnu", WakeDecision.judgeHey(Arrays.asList(w("[unk]", 0.9, 0.3, 0.7)), a)
                .reason.contains("inconnu"));
    }

    private static void startCases() {
        short[] early = audio(0.25, 1.20, 20, SPEECH);
        expect("hey à 0,25 s -> accepté (seuil inclus)", WakeDecision.acceptsHey(heyJarvis("hé", 0.25), early));
        short[] earlier = audio(0.24, 1.20, 20, SPEECH);
        expect("hey à 0,24 s -> refusé", !WakeDecision.acceptsHey(heyJarvis("hé", 0.24), earlier));
        expect("hey à 0 s (mot coupé en tête) -> refusé", !WakeDecision.acceptsHey(heyJarvis("hey", 0.0), audio(0, 1.2, 20, SPEECH)));
        expect("début NaN -> refusé", !WakeDecision.acceptsHey(heyJarvis("hey", Double.NaN), heyAudio()));
    }

    private static void leadCases() {
        // Fin de « toi » ignorée par Vosk : parole jusqu'à 0,75 s, « et » à 0,80 s (début correct mais pas de calme).
        short[] tail = audio(0.45, 1.70, 20, SPEECH);
        expect("parole dans les 0,25 s avant hey -> refusé", !WakeDecision.acceptsHey(heyJarvis("et", 0.80), tail));
        expect("parole finie 0,25 s avant hey (vraie pause) -> accepté",
                WakeDecision.acceptsHey(heyJarvis("et", 0.80), withSpeech(audio(0.80, 1.70, 20, SPEECH), 0.20, 0.55)));
        expect("pièce bruyante (bruit 150) -> accepté", WakeDecision.acceptsHey(heyJarvis("hey", 0.80),
                audio(0.80, 1.70, 150, SPEECH)));
        expect("micro faible (parole 300, bruit 10) -> accepté", WakeDecision.acceptsHey(heyJarvis("hey", 0.80),
                audio(0.80, 1.70, 10, 300)));
        expect("micro faible, fin de mot avant hey -> refusé", !WakeDecision.acceptsHey(heyJarvis("hey", 0.80),
                audio(0.60, 1.70, 10, 300)));
        expect("silence numérique total -> refusé", !WakeDecision.acceptsHey(heyJarvis("hey", 0.80), new short[RATE * 2]));
        expect("audio null -> refusé", !WakeDecision.acceptsHey(heyJarvis("hey", 0.80), null));
        expect("audio trop court pour le début -> refusé", !WakeDecision.acceptsHey(heyJarvis("hey", 0.80), new short[RATE / 2]));
        expect("leadQuiet direct", WakeDecision.leadQuiet(heyAudio(), 0.80, 1.70)
                && !WakeDecision.leadQuiet(tail, 0.80, 1.70));
        expect("plancher = bloc le plus calme", Math.abs(WakeDecision.floorRms(heyAudio()) - 20.0) < 0.01);
    }

    /** Copie de {@code base} avec de la parole entre {@code from} et {@code to} secondes. */
    private static short[] withSpeech(short[] base, double from, double to) {
        short[] out = base.clone();
        for (int i = (int) (from * RATE); i < (int) (to * RATE) && i < out.length; i++) {
            out[i] = (short) (SPEECH * Math.sin(i * 0.3));
        }
        return out;
    }

    // ---- 1.26 : règle PhraseRule (mode hey + empreinte « formule entière »)

    private static boolean phrase(List<WakeDecision.Word> words, short[] audio) {
        return PhraseRule.accepts(words, audio, WakeName.DEFAULT);
    }

    private static List<WakeDecision.Word> two(String call, double callStart, double callEnd, double nameStart,
                                               double nameEnd, double conf) {
        return Arrays.asList(w(call, 0.30, callStart, callEnd), w("jarvis", conf, nameStart, nameEnd));
    }

    private static void phraseCases() {
        short[] a = heyAudio();
        // 1.51 : le nom dit seul après un calme (390 ms, mesure du journal) n'est plus accepté ; le « hey » est exigé.
        short[] alone = audio(0.80, 1.19, 20, SPEECH);
        expect("formule : nom seul net (390 ms) après un calme -> refusé (1.51)",
                !phrase(Arrays.asList(w("jarvis", 0.95, 0.80, 1.19)), alone));
        expect("formule : nom seul confiance 1,0 (390 ms) -> refusé (1.51)",
                !phrase(Arrays.asList(w("jarvis", 1.0, 0.80, 1.19)), alone));
        expect("formule : nom seul de 550 ms (sous 560) -> refusé (1.51)",
                !phrase(Arrays.asList(w("jarvis", 1.0, 0.80, 1.35)), audio(0.80, 1.35, 20, SPEECH)));
        expect("formule : nom de 900 ms (hey avalé dans l'horodatage) -> accepté (1.51, amendement)",
                phrase(Arrays.asList(w("jarvis", 0.95, 0.80, 1.70)), a));
        expect("formule : nom de 900 ms confiance 1,0 -> accepté (1.51, amendement)",
                phrase(Arrays.asList(w("jarvis", 1.0, 0.80, 1.70)), a));
        expect("formule : hey + nom -> accepté", phrase(two("hey", 0.80, 1.05, 1.05, 1.70, 0.90), a));
        expect("formule : hé + nom -> accepté", phrase(two("hé", 0.80, 1.05, 1.05, 1.70, 0.90), a));
        expect("formule : « elle » + nom collé -> accepté", phrase(two("elle", 0.80, 1.00, 1.02, 1.70, 0.90), a));
        expect("formule : [unk] + nom -> accepté", phrase(two("[unk]", 0.80, 1.00, 1.05, 1.70, 0.90), a));
        expect("formule : « et » + nom (compromis) -> accepté", phrase(two("et", 0.80, 1.00, 1.00, 1.70, 0.90), a));
        expect("formule : 0,4 s de son non reconnu puis nom -> accepté",
                phrase(Arrays.asList(w("jarvis", 0.95, 1.00, 1.70)), audio(0.60, 1.70, 20, SPEECH)));
        expect("formule : 0,445 s de son non reconnu (sous la limite) -> accepté",
                phrase(Arrays.asList(w("jarvis", 0.95, 1.00, 1.70)), audio(0.555, 1.70, 20, SPEECH)));
        // 1.55 : un son voisé de 100 ms précède le nom -> seuil 0,80
        short[] lead100 = audio(0.90, 1.70, 20, SPEECH);
        expect("formule : avance 100 ms + confiance 0,828 -> accepté (1.55)",
                phrase(Arrays.asList(w("jarvis", 0.828, 1.00, 1.70)), lead100));
        expect("formule : avance 100 ms + confiance 0,80 pile -> accepté (1.55)",
                phrase(Arrays.asList(w("jarvis", 0.80, 1.00, 1.70)), lead100));
        expect("formule : confiance 0,85 (seuil inclus) -> accepté",
                phrase(Arrays.asList(w("jarvis", 0.85, 0.80, 1.70)), a));
        expect("formule : mot d'appel de 0,45 s (limite incluse) -> accepté",
                phrase(two("hey", 0.80, 1.25, 1.25, 1.70, 0.90), a));
        expect("formule : écart de 0,15 s (limite incluse) -> accepté",
                phrase(two("hey", 0.80, 1.00, 1.15, 1.70, 0.90), a));
        expect("formule : commande après le nom -> accepté", phrase(Arrays.asList(w("jarvis", 0.95, 0.80, 1.40),
                w("[unk]", 0.9, 1.45, 1.70), w("jamais", 0.8, 1.70, 1.90)), a));
        expect("formule : confiance du « hey » ignorée (0,05) -> accepté", phrase(Arrays.asList(
                w("hey", 0.05, 0.80, 1.05), w("jarvis", 0.90, 1.05, 1.70)), a));
        expect("formule : pièce bruyante (bruit 150) -> accepté",
                phrase(Arrays.asList(w("jarvis", 0.95, 0.80, 1.70)), audio(0.80, 1.70, 150, SPEECH)));
        expect("formule : micro faible (parole 300, bruit 10) -> accepté",
                phrase(Arrays.asList(w("jarvis", 0.95, 0.80, 1.70)), audio(0.80, 1.70, 10, 300)));
        expect("formule : nom au début exact de 0,25 s -> accepté",
                phrase(Arrays.asList(w("jarvis", 0.95, 0.25, 1.20)), audio(0.25, 1.20, 20, SPEECH)));
        WakeName pegase = WakeName.parse("Pégase");
        expect("formule : hey pégase -> accepté", PhraseRule.accepts(Arrays.asList(w("hey", 0.3, 0.80, 1.05),
                w("pégase", 0.9, 1.05, 1.70)), a, pegase));
        expect("formule : pégase seul net (900 ms) -> refusé (1.51 : (ii) réservée à « Jarvis »)",
                !PhraseRule.accepts(Arrays.asList(w("pégase", 0.9, 0.80, 1.70)), a, pegase));
        expect("formule : pégase seul de 400 à 650 ms -> refusé",
                !PhraseRule.accepts(Arrays.asList(w("pégase", 0.9, 0.80, 1.20)), audio(0.80, 1.20, 20, SPEECH), pegase)
                && !PhraseRule.accepts(Arrays.asList(w("pégase", 0.9, 0.80, 1.45)), audio(0.80, 1.45, 20, SPEECH),
                pegase));
        expect("formule : nom libre, « jarvis » ne réveille pas Pégase",
                !PhraseRule.accepts(Arrays.asList(w("jarvis", 1.0, 0.80, 1.70)), a, pegase));
    }

    private static void phraseRefusals() {
        short[] a = heyAudio();
        short[] lead100 = audio(0.90, 1.70, 20, SPEECH);
        expect("formule : avance 100 ms + confiance 0,799 -> refusé (1.55)",
                !phrase(Arrays.asList(w("jarvis", 0.799, 1.00, 1.70)), lead100));
        expect("formule : avance 100 ms + confiance 0,467 -> refusé (1.55)",
                !phrase(Arrays.asList(w("jarvis", 0.467, 1.00, 1.70)), lead100));
        expect("formule : avance 70 ms (sous la borne) -> refusé (1.55)",
                !phrase(Arrays.asList(w("jarvis", 1.0, 1.00, 1.55)), audio(0.93, 1.55, 20, SPEECH)));
        expect("formule : « hey » avalé (ii) + confiance 0,80 -> refusé, seuil 0,85 (1.55)",
                !phrase(Arrays.asList(w("jarvis", 0.80, 0.80, 1.70)), a));
        expect("formule : confiance 0,84 -> refusé", !phrase(Arrays.asList(w("jarvis", 0.84, 0.80, 1.70)), a));
        expect("formule : confiance NaN -> refusé", !phrase(Arrays.asList(w("jarvis", Double.NaN, 0.80, 1.70)), a));
        expect("formule : hey + nom confiance 0,84 -> refusé", !phrase(two("hey", 0.80, 1.05, 1.05, 1.70, 0.84), a));
        expect("formule : hey + nom confiance 0,82 -> refusé, seuil 0,85 avec mot d'appel (1.57, D6)",
                !phrase(two("hey", 0.80, 1.05, 1.05, 1.70, 0.82), a));
        expect("formule : nom premier mot, avance 100 ms, confiance 0,82 -> accepté, seuil 0,80 sans mot d'appel (1.57, D6)",
                phrase(Arrays.asList(w("jarvis", 0.82, 1.00, 1.70)), audio(0.90, 1.70, 20, SPEECH)));
        expect("formule : deux mots avant le nom -> refusé", !phrase(Arrays.asList(w("toi", 1.0, 0.80, 1.00),
                w("et", 0.3, 1.00, 1.10), w("jarvis", 1.0, 1.10, 1.70)), a));
        expect("formule : mot d'appel long de 0,6 s -> refusé",
                !phrase(two("hey", 0.80, 1.40, 1.40, 1.90, 0.95), audio(0.80, 1.90, 20, SPEECH)));
        expect("formule : écart de 0,3 s -> refusé",
                !phrase(two("hey", 0.80, 1.00, 1.30, 1.90, 0.95), audio(0.80, 1.90, 20, SPEECH)));
        expect("formule : pas de calme avant le mot d'appel -> refusé",
                !phrase(two("hey", 0.80, 1.05, 1.05, 1.70, 0.95), audio(0.30, 1.70, 20, SPEECH)));
        expect("formule : pas de calme avant le nom seul -> refusé",
                !phrase(Arrays.asList(w("jarvis", 0.95, 0.80, 1.70)), audio(0.10, 1.70, 20, SPEECH)));
        expect("formule : plus de 0,45 s de parole avant le nom (0,6 s) -> refusé",
                !phrase(Arrays.asList(w("jarvis", 0.95, 1.00, 1.70)), audio(0.40, 1.70, 20, SPEECH)));
        expect("formule : 0,5 s de parole avant le nom -> refusé",
                !phrase(Arrays.asList(w("jarvis", 0.95, 1.00, 1.70)), audio(0.50, 1.70, 20, SPEECH)));
        expect("formule : nom au milieu d'une phrase -> refusé", !phrase(Arrays.asList(w("[unk]", 0.9, 0.30, 0.60),
                w("jamais", 0.8, 0.60, 0.90), w("jarvis", 1.0, 0.90, 1.50)), audio(0.30, 1.50, 20, SPEECH)));
        expect("formule : début trop tôt (nom à 0,20 s) -> refusé",
                !phrase(Arrays.asList(w("jarvis", 0.95, 0.20, 1.10)), audio(0.20, 1.10, 20, SPEECH)));
        expect("formule : mot d'appel à 0,24 s -> refusé",
                !phrase(two("hey", 0.24, 0.45, 0.45, 1.10, 0.95), audio(0.24, 1.10, 20, SPEECH)));
        expect("formule : liste vide -> refusé", !phrase(new ArrayList<WakeDecision.Word>(), a));
        expect("formule : null -> refusé", !phrase(null, a));
        expect("formule : leurres seuls, pas de nom -> refusé", !phrase(Arrays.asList(w("elle", 1.0, 0.8, 1.1),
                w("jamais", 1.0, 1.1, 1.6)), a));
        expect("formule : hey seul -> refusé", !phrase(Arrays.asList(w("hey", 1.0, 0.8, 1.0)), a));
        expect("formule : silence numérique total -> refusé",
                !phrase(Arrays.asList(w("jarvis", 0.95, 0.80, 1.70)), new short[RATE * 2]));
        expect("formule : audio null -> refusé", !phrase(Arrays.asList(w("jarvis", 0.95, 0.80, 1.70)), null));
        expect("formule : audio trop court -> refusé",
                !phrase(Arrays.asList(w("jarvis", 0.95, 0.80, 1.70)), new short[RATE / 2]));
        expect("formule : début NaN -> refusé", !phrase(Arrays.asList(w("jarvis", 0.95, Double.NaN, 1.70)), a));
        WakeName pegase = WakeName.parse("Pégase");
        expect("formule : hey pégase 0,84 -> refusé", !PhraseRule.accepts(Arrays.asList(w("hey", 0.3, 0.80, 1.05),
                w("pégase", 0.84, 1.05, 1.70)), a, pegase));
    }

    private static void phraseReportCases() {
        short[] a = heyAudio();
        expect("constantes : nom 0,85 en formule, 0,80 avec avance (1.55), 0,70 inchangé ailleurs",
                PhraseRule.MIN_NAME_CONFIDENCE == 0.85 && PhraseRule.MIN_NAME_CONFIDENCE_LEAD == 0.80
                && WakeDecision.MIN_WAKE_CONFIDENCE == 0.70);
        expect("ancienne règle inchangée : nom seul refusé par judgeHey",
                !WakeDecision.acceptsHey(Arrays.asList(w("jarvis", 1.0, 0.80, 1.70)), a));
        PhraseRule.Report all = PhraseRule.evaluate(Arrays.asList(w("jarvis", 0.50, 0.80, 1.70)),
                audio(0.10, 1.70, 20, SPEECH), WakeName.DEFAULT);
        expect("rapport : toutes les conditions évaluées (c0 et d0 ensemble)", "a1 b1 c0 d0 e1 f0".equals(all.flags()));
        String reason = PhraseRule.judge(Arrays.asList(w("toi", 1.0, 0.80, 1.00), w("et", 0.3, 1.00, 1.10),
                w("jarvis", 1.0, 1.10, 1.70)), a, WakeName.DEFAULT).reason;
        expect("raison : classes et nombres, jamais le mot", reason.contains("2 mots") && !reason.contains("toi"));
        String noName = PhraseRule.judge(Arrays.asList(w("elle", 1.0, 0.8, 1.1)), a, WakeName.DEFAULT).reason;
        expect("raison : « elle » = leurre n° 23, pas le mot", noName.contains("leurre n° 23") && !noName.contains("elle"));
        String diag = WakeDiag.phrase(Arrays.asList(w("toi", 1.0, 0.80, 1.00), w("et", 0.3, 1.00, 1.10),
                w("jarvis", 1.0, 1.10, 1.70)), a, WakeName.DEFAULT);
        expect("diag2 formule : drapeaux et classes, aucun mot", diag.contains("règle=formule")
                && diag.contains("tests=a1 b0") && diag.contains("m1=leurre n° 24") && !diag.contains("toi"));
        String heyDiag = WakeDiag.hey(Arrays.asList(w("jarvis", 0.913, 0.80, 1.70)), a, WakeName.DEFAULT);
        expect("diag2 hey : H0 et la suite évaluée", heyDiag.contains("règle=hey") && heyDiag.contains("H0 J0 C1 S1 Q1"));
        String nameDiag = WakeDiag.name(Arrays.asList("jamais", "jarvis"), Arrays.asList(0.8, 0.95), WakeName.DEFAULT);
        expect("diag2 nom : classes, aucun mot", nameDiag.contains("m1=leurre n° 2|0.800") && nameDiag.contains("tests=C1")
                && !nameDiag.contains("jamais"));
        diagLogCases(diag, nameDiag);
    }

    /**
     * Reprise 1.26 : la ligne diag2 d'un passage REFUSÉ (conversation ordinaire) ne porte plus le numéro du leurre, qui
     * désigne un seul mot d'une liste publique ; un passage accepté le garde. Ces cas auraient attrapé le défaut.
     */
    private static void diagLogCases(String phraseDiag, String nameDiag) {
        String refused = WakeDiag.forLog(phraseDiag, false);
        expect("diag2 refusé (formule) : « leurre » sans numéro", !refused.contains("n°")
                && refused.contains("m1=leurre|") && refused.contains("tests=a1 b0"));
        String refusedName = WakeDiag.forLog(nameDiag, false);
        expect("diag2 refusé (nom) : « leurre » sans numéro, confiance gardée", !refusedName.contains("n°")
                && refusedName.contains("m1=leurre|0.800"));
        expect("diag2 accepté : numéro du leurre gardé", WakeDiag.forLog(phraseDiag, true).equals(phraseDiag));
        String elle = WakeDiag.forLog(WakeDiag.phrase(Arrays.asList(w("elle", 1.0, 0.8, 1.1)), heyAudio(),
                WakeName.DEFAULT), false);
        expect("diag2 refusé : « elle » (leurre n° 23) ne se lit plus", !elle.contains("n° 23") && !elle.contains("n°")
                && elle.contains("m1=leurre|"));
        expect("diag2 : null -> vide", WakeDiag.forLog(null, false).isEmpty());
    }

    private static void nameModeCases() {
        expect("mode nom : jarvis 0,70 accepté", WakeDecision.isWakeWord(Arrays.asList("jarvis"), Arrays.asList(0.70)));
        expect("mode nom : jarvis 0,69 refusé", !WakeDecision.isWakeWord(Arrays.asList("jarvis"), Arrays.asList(0.69)));
        expect("mode nom : « toi et jarvis » accepté (1.14, pas de hey exigé)",
                WakeDecision.isWakeWord(Arrays.asList("[unk]", "et", "jarvis"), Arrays.asList(0.9, 0.3, 0.95)));
    }
}
