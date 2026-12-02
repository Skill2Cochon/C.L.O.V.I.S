package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Étage 2 du mot « parle », partie pure (aucune dépendance Android ni Vosk) : grammaire fermée et décision d'après les
 * mots reconnus, leur confiance et le calme du début de la fenêtre vérifiée. Même code sur le téléphone et sur le banc PC.
 */
final class PresenceDecision {
    static final String WORD = "parle";
    static final double MIN_CONFIDENCE = 0.80;
    /** Les 400 premières ms de l'audio vérifié, à 16 kHz. */
    static final int LEAD_SAMPLES = 6400;
    static final double LEAD_MIN_RMS = 350.0;
    static final double LEAD_NOISE_FACTOR = 3.0;
    static final int SAMPLES_PER_MS = 16;
    /** Début de mot inconnu (non horodaté). */
    static final int NO_WORD = Integer.MIN_VALUE;

    // Leurres : mots proches de « parle » que le reconnaisseur à grammaire fermée choisirait à sa place (à retirer au banc
    // s'ils sont hors du vocabulaire de vosk-model-small-fr-0.22). « parles » est retiré (PresenceVerifyCheck, 13/11) :
    // homophone exact de « parle », Vosk le choisissait pour tous les « parle » de synthèse, aucun ne passait.
    private static final List<String> DECOYS = Arrays.asList("parler", "parlé", "parlez", "perle", "par",
            "parc", "pâle", "balle", "parent", "parti", "part", "passe", "pareil", "parfait", "paris", "parole",
            "quelle", "elle", "arrête");

    private PresenceDecision() {
    }

    /** Tableau JSON des mots autorisés, tel que le attend {@code new Recognizer(model, rate, grammaire)}. */
    static String grammarJson() {
        return grammarJson(Arrays.<String>asList());
    }

    /** Même tableau, sans les leurres exclus (banc PC : mots absents du vocabulaire du modèle). */
    static String grammarJson(List<String> excluded) {
        List<String> words = new ArrayList<>();
        words.add(WORD);
        words.add(WakeDecision.WAKE_WORD);
        for (String decoy : DECOYS) {
            if (!excluded.contains(decoy) && !words.contains(decoy)) {
                words.add(decoy);
            }
        }
        StringBuilder out = new StringBuilder("[");
        for (String word : words) {
            out.append('"').append(word).append("\", ");
        }
        return out.append('"').append(VerdictGrammar.UNKNOWN).append("\"]").toString();
    }

    /**
     * Grammaire pour ce nom (lot 4, A2) : « parle », les mots du nom au lieu de « jarvis », les leurres, [unk].
     * « Jarvis » (ou null) : {@link #grammarJson()} à l'identique.
     */
    static String grammarJson(WakeName name) {
        if (name == null || name.isDefault) {
            return grammarJson();
        }
        List<String> words = new ArrayList<>();
        words.add(WORD);
        for (String word : name.words) {
            if (!words.contains(word)) {
                words.add(word);
            }
        }
        for (String decoy : DECOYS) {
            if (!words.contains(decoy)) {
                words.add(decoy);
            }
        }
        StringBuilder out = new StringBuilder("[");
        for (String word : words) {
            out.append('"').append(word).append("\", ");
        }
        return out.append('"').append(VerdictGrammar.UNKNOWN).append("\"]").toString();
    }

    /**
     * {@link #accepts(List, List, boolean)} pour ce nom : la forme longue devient exactement les mots du nom puis
     * « parle » (chaque mot du nom au moins {@link WakeDecision#MIN_WAKE_CONFIDENCE}). « Jarvis » : à l'identique.
     */
    static boolean accepts(List<String> words, List<Double> confs, boolean leadQuiet, WakeName name) {
        if (name == null || name.isDefault) {
            return accepts(words, confs, leadQuiet);
        }
        if (words == null || confs == null) {
            return false;
        }
        List<String> heard = new ArrayList<>();
        List<Double> heardConf = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            String word = words.get(i) == null ? "" : words.get(i).trim().toLowerCase(Locale.ROOT);
            if (word.isEmpty()) {
                continue;
            }
            if (i >= confs.size() || confs.get(i) == null) {
                return false;
            }
            heard.add(word);
            heardConf.add(confs.get(i));
        }
        if (heard.size() == 1 && WORD.equals(heard.get(0))) {
            return leadQuiet && heardConf.get(0) >= MIN_CONFIDENCE;
        }
        int size = name.words.size();
        if (heard.size() != size + 1 || !heard.subList(0, size).equals(name.words) || !WORD.equals(heard.get(size))) {
            return false;
        }
        for (int k = 0; k < size; k++) {
            if (!WakeDecision.accepts(heardConf.get(k))) {
                return false;
            }
        }
        return heardConf.get(size) >= MIN_CONFIDENCE;
    }

    static int decoyCount() {
        return DECOYS.size();
    }

    static List<String> decoys() {
        return new ArrayList<>(DECOYS);
    }

    /**
     * Vrai seulement si la suite des mots reconnus ({@code [unk]} compris, il compte comme un mot) est exactement
     * {@code ["parle"]} avec {@code leadQuiet} vrai, OU exactement {@code ["jarvis", "parle"]} ; ET la confiance de
     * « parle » est au moins {@link #MIN_CONFIDENCE} ; ET, pour la forme à deux mots, celle de « jarvis » au moins
     * {@link WakeDecision#MIN_WAKE_CONFIDENCE}. Une confiance absente ou NaN refuse.
     */
    static boolean accepts(List<String> words, List<Double> confs, boolean leadQuiet) {
        if (words == null || confs == null) {
            return false;
        }
        List<String> heard = new ArrayList<>();
        List<Double> heardConf = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            String word = words.get(i) == null ? "" : words.get(i).trim().toLowerCase(Locale.ROOT);
            if (word.isEmpty()) {
                continue;
            }
            if (i >= confs.size() || confs.get(i) == null) {
                return false;
            }
            heard.add(word);
            heardConf.add(confs.get(i));
        }
        if (heard.size() == 1 && WORD.equals(heard.get(0))) {
            return leadQuiet && heardConf.get(0) >= MIN_CONFIDENCE;
        }
        if (heard.size() == 2 && WakeDecision.WAKE_WORD.equals(heard.get(0)) && WORD.equals(heard.get(1))) {
            return WakeDecision.accepts(heardConf.get(0)) && heardConf.get(1) >= MIN_CONFIDENCE;
        }
        return false;
    }

    /** RMS d'un bloc (0 pour un bloc vide). */
    static double rms(short[] block) {
        if (block == null || block.length == 0) {
            return 0.0;
        }
        double sum = 0;
        for (short s : block) {
            sum += (double) s * s;
        }
        return Math.sqrt(sum / block.length);
    }

    /**
     * Bruit de fond estimé d'après le RMS des premiers blocs lus après le bip (1.32 : plus de blocs de chauffe avant lui) :
     * le plus petit, donc jamais gonflé par un « parle » dit tôt. Aucun bloc : 0 (le plancher fixe {@link #LEAD_MIN_RMS}
     * s'applique alors, il n'est jamais relâché).
     */
    static double noiseFloor(double[] blockRms) {
        if (blockRms == null || blockRms.length == 0) {
            return 0.0;
        }
        double min = Double.MAX_VALUE;
        for (double v : blockRms) {
            min = Math.min(min, Double.isNaN(v) ? 0.0 : v);
        }
        return min;
    }

    /** Règle du début qui a joué, pour le journal (classes seulement). */
    enum LeadRule {
        /** Mot non horodaté, ou commençant après les 400 ms : calme exigé sur les 400 premières ms (règle d'avant 1.33). */
        FIXED("calme sur les 400 premières ms"),
        /** Le mot commence avant la fin du bip : refusé (bip, voix de Jarvis ou paroles d'avant). */
        BEFORE_BEEP_END("mot avant la fin du bip"),
        /** Le mot commence après la fin du bip, avant les 400 ms : il n'y a pas de calme à mesurer, le bip occupe le début. */
        AFTER_BEEP("mot après la fin du bip, calme non exigé");

        final String label;

        LeadRule(String label) {
            this.label = label;
        }
    }

    /** Verdict du début de fenêtre et règle qui l'a rendu. */
    static final class Lead {
        final boolean passed;
        final LeadRule rule;
        /** Début du mot par rapport à la fin du bip, en ms (négatif : avant) ; {@link #NO_WORD} si inconnu. */
        final int wordAfterBeepMs;

        Lead(boolean passed, LeadRule rule, int wordAfterBeepMs) {
            this.passed = passed;
            this.rule = rule;
            this.wordAfterBeepMs = wordAfterBeepMs;
        }

        /** Règle et nombres, jamais d'audio ni de mot : « règle : <classe>[, mot à +N ms de la fin du bip] ». */
        String describe() {
            String out = "règle : " + rule.label;
            return wordAfterBeepMs == NO_WORD ? out : out + String.format(Locale.ROOT, ", mot à %+d ms de la fin du bip",
                    wordAfterBeepMs);
        }
    }

    /**
     * Règle du début de fenêtre pour un « parle » seul (1.33 bis). Depuis la 1.32 le bip part à l'ouverture et la réponse suit
     * aussitôt : le début de l'audio est le bip lui-même, il ne reste presque rien de calme à mesurer avant le mot (essai du
     * 19/11 : 1 mot, confiance 1,00, refusé pour « début calme non »). Donc, d'après le début du mot rendu par Vosk
     * ({@code wordStartSeconds}, NaN si inconnu) : mot commençant avant la fin du bip ({@code beepEndSample}) : refusé ;
     * mot commençant après le bip mais avant {@link #LEAD_SAMPLES} : accepté, le calme n'est pas exigé ; sinon (mot plus tard
     * ou non horodaté) : {@link #leadQuiet(short[], int, double)}, comme avant. Seuils et facteur de bruit inchangés.
     */
    static Lead lead(short[] verified, int quietUntilSample, int beepEndSample, double noiseRms, double wordStartSeconds) {
        boolean timed = !Double.isNaN(wordStartSeconds) && wordStartSeconds >= 0;
        int wordStart = timed ? (int) Math.round(wordStartSeconds * SAMPLES_PER_MS * 1000) : -1;
        int afterBeepMs = timed ? (wordStart - beepEndSample) / SAMPLES_PER_MS : NO_WORD;
        if (verified == null || verified.length == 0 || !timed || wordStart >= LEAD_SAMPLES) {
            return new Lead(leadQuiet(verified, quietUntilSample, noiseRms), LeadRule.FIXED, afterBeepMs);
        }
        if (wordStart < beepEndSample) {
            return new Lead(false, LeadRule.BEFORE_BEEP_END, afterBeepMs);
        }
        return new Lead(true, LeadRule.AFTER_BEEP, afterBeepMs);
    }

    /**
     * Les 400 premières ms des 1,6 s vérifiées sont-elles calmes (RMS sous max(350, 3 x bruit)) ? Les échantillons
     * d'indice inférieur à {@code quietUntilSample} (indice dans {@code verified} : fin du bip + 150 ms) comptent comme
     * calmes, quel que soit leur contenu : le micro n'a pas d'annulation d'écho et le bip ne doit pas faire refuser un
     * « parle » dit tôt.
     */
    static boolean leadQuiet(short[] verified, int quietUntilSample, double noiseRms) {
        if (verified == null || verified.length == 0) {
            return false;
        }
        int count = Math.min(LEAD_SAMPLES, verified.length);
        double sum = 0;
        for (int i = Math.max(0, quietUntilSample); i < count; i++) {
            sum += (double) verified[i] * verified[i];
        }
        double rms = Math.sqrt(sum / count);
        double limit = Math.max(LEAD_MIN_RMS, LEAD_NOISE_FACTOR * (Double.isNaN(noiseRms) ? 0.0 : noiseRms));
        return rms < limit;
    }
}
