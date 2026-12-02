package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Étage 2 du mot d'éveil, partie pure (aucune dépendance Android ni Vosk) : grammaire fermée et décision d'après les mots
 * reconnus, leur confiance et, en mode « hey », leur début et le calme qui précède. Le même code sert sur le téléphone et
 * sur le banc PC.
 * <ul>
 * <li>Mode {@link Mode#NAME} (réglage {@code nom}, comportement 1.14) : « jarvis » + 23 leurres + [unk], 1,6 s vérifiées,
 * confiance de « jarvis » au moins {@link #MIN_WAKE_CONFIDENCE}.</li>
 * <li>Mode {@link Mode#HEY} (réglage {@code hey}, défaut) : classe « hey » + « jarvis » + leurres, 2 s vérifiées, règle
 * de {@link #judgeHey}.</li>
 * </ul>
 */
final class WakeDecision {
    static final String WAKE_WORD = "jarvis";
    /** Confiance minimale (champ {@code conf} de Vosk) du mot « jarvis » pour confirmer le mot d'éveil. */
    static final double MIN_WAKE_CONFIDENCE = 0.70;
    static final int SAMPLE_RATE = 16000;
    private static final int BLOCK_SAMPLES = 1280;

    /** Réglage app {@code wake_phrase} (cahier 1.15, §2.2 et §8). */
    enum Mode {
        /** Seul « Hey Jarvis » réveille. Tout le tampon (2 s) est vérifié, pour entendre le calme avant « hey ». */
        HEY("hey", "Hey Jarvis", SAMPLE_RATE * 2),
        /** « Jarvis » seul suffit (1.14 : fenêtre de 1,6 s). */
        NAME("nom", "Jarvis", SAMPLE_RATE * 16 / 10);

        /** Valeur du réglage. */
        final String setting;
        /** Formule à dire, pour les textes : « Hey Jarvis, parle » ou « Jarvis, parle ». */
        final String call;
        /** Nombre d'échantillons vérifiés par l'étage 2 (fin du tampon). */
        final int verifySamples;

        Mode(String setting, String call, int verifySamples) {
            this.setting = setting;
            this.call = call;
            this.verifySamples = verifySamples;
        }

        /** Formule à dire pour ce nom : « Hey Pégase » ou « Pégase » ; {@link #call} pour « Jarvis » (ou null). */
        String callFor(WakeName name) {
            if (name == null || name.isDefault) {
                return call;
            }
            return this == HEY ? "Hey " + name.display : name.display;
        }

        /** Mode d'une valeur de réglage ; null si elle n'est pas dans la liste fermée ({@code hey} / {@code nom}). */
        static Mode fromSetting(String value) {
            for (Mode mode : values()) {
                if (mode.setting.equals(value)) {
                    return mode;
                }
            }
            return null;
        }
    }

    /** Défaut du réglage (choix de l'auteur) : seul « Hey Jarvis » réveille. */
    static final Mode DEFAULT_MODE = Mode.HEY;

    // Leurres : mots proches de « Jarvis » (ou fréquents) que le reconnaisseur à grammaire fermée choisirait à sa place.
    private static final List<String> DECOYS = Arrays.asList("j'arrive", "j'avais", "jamais", "jardin", "service",
            "parvis", "jadis", "avis", "déjà", "charles", "travail", "gérard", "j'ai", "javel", "jeudi", "gervais",
            "harvey", "travis", "arrive", "avais", "assis", "agis", "jarre");

    /*
     * Mode hey, d'après le banc du 14/11/2026 (WakeVerifyCheck mode hey, WAV de tools/voiceprint-check/gen-wavs-hey.ps1) :
     * - les quatre graphies sont dans le vocabulaire de vosk-model-small-fr-0.22 (Vosk n'en ignore aucune) ;
     * - « hé », « eh » et « et » sont homophones : Vosk rend l'une ou l'autre, ou « hey », avec une confiance de 0,24 à
     *   0,37 seulement (partagée entre homophones) : aucun seuil de confiance n'est donc posé sur ce mot ;
     * - compromis assumé : « Et Jarvis… » dit après un silence réveille, comme « Eh Jarvis ».
     */
    private static final List<String> HEY_WORDS = Arrays.asList("hey", "hé", "eh", "et");
    /*
     * Leurres du mode hey (ajoutés après ceux de 1.14, dont les indices ne bougent pas) : sans « elle », « Elle et
     * Jarvis » dit après un silence devenait « hey jarvis » (confiance 0,73 à 1,0) ; « toi », « à »… donnent au
     * reconnaisseur le vrai mot qui précède « et Jarvis » ou « à Jarvis ». Jamais d'homophone de « hé » (est, les, mais,
     * c'est), qui volerait les vrais « Hé Jarvis ».
     */
    private static final List<String> HEY_DECOYS = Arrays.asList("elle", "toi", "moi", "lui", "nous", "vous", "à");
    /** Début minimal du mot « hey » dans l'audio vérifié : un mot coupé au début du tampon ne passe pas pour « hey ». */
    static final double HEY_MIN_START_S = 0.25;
    /** Durée de calme exigée juste avant « hey ». */
    static final double LEAD_S = 0.25;
    /** Calme = RMS sous max(3 × plancher de bruit, 0,2 × RMS de « hey jarvis ») : indépendant du niveau du micro. */
    static final double LEAD_NOISE_FACTOR = 3.0;
    static final double LEAD_SPEECH_RATIO = 0.2;

    private WakeDecision() {
    }

    /** Un mot reconnu par Vosk : texte (minuscules), confiance, début et fin en secondes depuis le début de l'audio. */
    static final class Word {
        final String text;
        final double conf;
        final double start;
        final double end;

        Word(String text, double conf, double start, double end) {
            this.text = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
            this.conf = conf;
            this.start = start;
            this.end = end;
        }
    }

    /** Verdict du mode hey ; {@code reason} ne cite jamais un mot entendu (classes et nombres seulement). */
    static final class HeyVerdict {
        final boolean accepted;
        final String reason;

        HeyVerdict(boolean accepted, String reason) {
            this.accepted = accepted;
            this.reason = reason;
        }
    }

    // ---- grammaire

    /** Grammaire du mode nom (1.14), telle que l'attend {@code new Recognizer(model, rate, grammaire)}. */
    static String grammarJson() {
        return grammarJson(Mode.NAME);
    }

    /** Même tableau, sans les mots exclus (banc PC : mots absents du vocabulaire du modèle). */
    static String grammarJson(List<String> excluded) {
        return grammarJson(Mode.NAME, excluded);
    }

    static String grammarJson(Mode mode) {
        return grammarJson(mode, Collections.<String>emptyList());
    }

    /** Tableau JSON des mots autorisés pour ce mode, sans les mots exclus, terminé par [unk]. */
    static String grammarJson(Mode mode, List<String> excluded) {
        StringBuilder out = new StringBuilder("[");
        for (String word : grammarWords(mode)) {
            if (!excluded.contains(word)) {
                out.append('"').append(word).append("\", ");
            }
        }
        return out.append("\"").append(VerdictGrammar.UNKNOWN).append("\"]").toString();
    }

    private static List<String> grammarWords(Mode mode) {
        List<String> words = new ArrayList<>();
        if (mode == Mode.HEY) {
            words.addAll(HEY_WORDS);
        }
        words.add(WAKE_WORD);
        words.addAll(allDecoys(mode));
        return words;
    }

    private static List<String> allDecoys(Mode mode) {
        List<String> decoys = new ArrayList<>(DECOYS);
        if (mode == Mode.HEY) {
            decoys.addAll(HEY_DECOYS);
        }
        return decoys;
    }

    /** Leurres du mode nom (1.14). */
    static int decoyCount() {
        return DECOYS.size();
    }

    static int decoyCount(Mode mode) {
        return allDecoys(mode).size();
    }

    static boolean isHeyWord(String word) {
        return word != null && HEY_WORDS.contains(word.trim().toLowerCase(Locale.ROOT));
    }

    // ---- mode nom (1.14, inchangé)

    /**
     * Classe du meilleur mot entendu autre que « jarvis », sans jamais citer le mot : « leurre n° K » (indice dans la liste
     * des leurres), « inconnu » ou « rien » ; suivie de sa confiance.
     */
    static String otherClass(List<String> words, List<Double> confidences) {
        int bestIndex = -1;
        double best = -1.0;
        for (int i = 0; i < words.size() && i < confidences.size(); i++) {
            String word = words.get(i).trim().toLowerCase(Locale.ROOT);
            if (!word.isEmpty() && !WAKE_WORD.equals(word) && confidences.get(i) > best) {
                best = confidences.get(i);
                bestIndex = i;
            }
        }
        if (bestIndex < 0) {
            return "autre : rien";
        }
        int decoy = DECOYS.indexOf(words.get(bestIndex).trim().toLowerCase(Locale.ROOT));
        String kind = decoy >= 0 ? "leurre n° " + decoy : "inconnu";
        return String.format(Locale.ROOT, "autre : %s (confiance %.3f)", kind, best);
    }

    /** Meilleure confiance parmi les mots « jarvis » reconnus ; 0 s'il n'y en a aucun. */
    static double wakeConfidence(List<String> words, List<Double> confidences) {
        double best = 0.0;
        for (int i = 0; i < words.size() && i < confidences.size(); i++) {
            if (WAKE_WORD.equals(words.get(i).trim().toLowerCase(Locale.ROOT))) {
                best = Math.max(best, confidences.get(i));
            }
        }
        return best;
    }

    /** Vrai si la confiance du mot « jarvis » suffit (une confiance absente ou NaN refuse). */
    static boolean accepts(double wakeConfidence) {
        return wakeConfidence >= MIN_WAKE_CONFIDENCE;
    }

    /** Décision complète du mode nom sur la liste des mots reconnus et de leurs confiances. */
    static boolean isWakeWord(List<String> words, List<Double> confidences) {
        return accepts(wakeConfidence(words, confidences));
    }

    // ---- mode hey

    /** Meilleure confiance de « jarvis » parmi des mots datés ; 0 s'il n'y en a aucun. */
    static double wakeConfidenceOf(List<Word> words) {
        double best = 0.0;
        for (Word word : words) {
            if (WAKE_WORD.equals(word.text) && word.conf > best) {
                best = word.conf;
            }
        }
        return best;
    }

    static boolean acceptsHey(List<Word> words, short[] audio) {
        return judgeHey(words, audio).accepted;
    }

    /**
     * Mode hey : accepté si et seulement si le PREMIER mot reconnu ([unk] et leurres compris) est de la classe « hey » ;
     * le deuxième est « jarvis » avec une confiance d'au moins {@link #MIN_WAKE_CONFIDENCE} ; « hey » commence au moins
     * {@link #HEY_MIN_START_S} après le début de {@code audio} ; et les {@link #LEAD_S} qui le précèdent sont calmes
     * (voir {@link #leadQuiet}). Les mots qui suivent « jarvis » (la commande) ne comptent pas. Le test de calme rattrape
     * la fin d'un mot coupé que Vosk ignore (au banc : le « et » de « toi et Jarvis » commençait à 0,21 s, sous le
     * seuil de 0,25 s de 40 ms seulement, avec un bruit de 2 855 avant lui).
     */
    static HeyVerdict judgeHey(List<Word> words, short[] audio) {
        List<Word> heard = heardWords(words);
        if (heard.isEmpty()) {
            return new HeyVerdict(false, "hey : rien");
        }
        Word first = heard.get(0);
        if (!HEY_WORDS.contains(first.text)) {
            return new HeyVerdict(false, "hey : 1er mot = " + wordClass(first.text));
        }
        if (heard.size() < 2 || !WAKE_WORD.equals(heard.get(1).text)) {
            return new HeyVerdict(false, "hey : pas de « jarvis » juste après");
        }
        Word wake = heard.get(1);
        if (!accepts(wake.conf)) {
            return new HeyVerdict(false, String.format(Locale.ROOT, "hey : confiance jarvis %.3f", wake.conf));
        }
        if (!(first.start >= HEY_MIN_START_S)) {
            return new HeyVerdict(false, String.format(Locale.ROOT, "hey : début %.2f s (min %.2f)", first.start,
                    HEY_MIN_START_S));
        }
        return judgeLead(audio, first.start, wake);
    }

    private static HeyVerdict judgeLead(short[] audio, double heyStart, Word wake) {
        return judgeLead(audio, heyStart, wake.end, wake.conf, "jarvis");
    }

    private static HeyVerdict judgeLead(short[] audio, double heyStart, double wakeEnd, double conf, String label) {
        double[] lead = leadLevels(audio, heyStart, wakeEnd);
        boolean quiet = lead != null && lead[0] < lead[1];
        String levels = lead == null ? "audio trop court"
                : String.format(Locale.ROOT, "bruit avant %.0f, limite %.0f", lead[0], lead[1]);
        String reason = String.format(Locale.ROOT, "hey : %s (début %.2f s, %s, %s %.3f)",
                quiet ? "accepté" : "bruit avant « hey »", heyStart, levels, label, conf);
        return new HeyVerdict(quiet, reason);
    }

    /**
     * Les {@link #LEAD_S} avant {@code heyStart} sont-elles calmes ? RMS sous max(3 × plancher, 0,2 × RMS de
     * {@code heyStart}..{@code wakeEnd}) ; plancher = bloc de 80 ms le plus calme de {@code audio}. Faux si l'audio ne
     * couvre pas la période.
     */
    static boolean leadQuiet(short[] audio, double heyStart, double wakeEnd) {
        double[] lead = leadLevels(audio, heyStart, wakeEnd);
        return lead != null && lead[0] < lead[1];
    }

    /** {RMS des LEAD_S avant « hey », limite de calme}, ou null si l'audio ne couvre pas la période. */
    static double[] leadLevels(short[] audio, double heyStart, double wakeEnd) {
        if (audio == null || Double.isNaN(heyStart) || Double.isNaN(wakeEnd)) {
            return null;
        }
        int to = toSample(heyStart);
        int from = to - toSample(LEAD_S);
        if (from < 0 || to > audio.length) {
            return null;
        }
        double speech = rms(audio, to, Math.min(audio.length, toSample(wakeEnd)));
        double limit = Math.max(LEAD_NOISE_FACTOR * floorRms(audio), LEAD_SPEECH_RATIO * speech);
        return new double[] {rms(audio, from, to), limit};
    }

    /** RMS du bloc de 80 ms le plus calme (plancher de bruit) ; 0 si l'audio est plus court qu'un bloc. */
    static double floorRms(short[] audio) {
        double best = Double.MAX_VALUE;
        for (int from = 0; from + BLOCK_SAMPLES <= audio.length; from += BLOCK_SAMPLES) {
            best = Math.min(best, rms(audio, from, from + BLOCK_SAMPLES));
        }
        return best == Double.MAX_VALUE ? 0.0 : best;
    }

    private static double rms(short[] audio, int from, int to) {
        if (to <= from) {
            return 0.0;
        }
        double sum = 0;
        for (int i = from; i < to; i++) {
            sum += (double) audio[i] * audio[i];
        }
        return Math.sqrt(sum / (to - from));
    }

    private static int toSample(double seconds) {
        return (int) Math.round(seconds * SAMPLE_RATE);
    }

    /** Vrai si {@code word} est un mot d'appel du mode hey (« hey », « hé », « eh », « et »), casse et espaces ignorés. */
    static boolean isCallWord(String word) {
        return word != null && HEY_WORDS.contains(word.trim().toLowerCase(Locale.ROOT));
    }

    static List<Word> heardWords(List<Word> words) {
        List<Word> heard = new ArrayList<>();
        if (words != null) {
            for (Word word : words) {
                if (word != null && !word.text.isEmpty()) {
                    heard.add(word);
                }
            }
        }
        return heard;
    }

    /** Classe d'un mot pour le journal, jamais le mot : « jarvis », « leurre n° K », « inconnu ». */
    static String wordClass(String word) {
        if (WAKE_WORD.equals(word)) {
            return "jarvis";
        }
        int decoy = allDecoys(Mode.HEY).indexOf(word);
        return decoy >= 0 ? "leurre n° " + decoy : "inconnu";
    }

    // ---- nom libre (lot 4, A2). « Jarvis » (WakeName.DEFAULT ou null) : chaque méthode rend la 1.24 à l'identique.

    static boolean custom(WakeName name) {
        return name != null && !name.isDefault;
    }

    static String grammarJson(Mode mode, WakeName name) {
        return grammarJson(mode, name, Collections.<String>emptyList());
    }

    /**
     * Grammaire de ce mode pour ce nom, sans les mots exclus, terminée par [unk]. Nom libre : classe « hey » (mode hey),
     * mots du nom, leurres du nom puis communs, leurres du mode hey ; jamais un doublon ni un mot du nom parmi les leurres.
     */
    static String grammarJson(Mode mode, WakeName name, List<String> excluded) {
        if (!custom(name)) {
            return grammarJson(mode, excluded);
        }
        List<String> words = new ArrayList<>();
        if (mode == Mode.HEY) {
            words.addAll(HEY_WORDS);
        }
        words.addAll(name.words);
        for (String decoy : customDecoys(mode, name)) {
            if (!words.contains(decoy)) {
                words.add(decoy);
            }
        }
        StringBuilder out = new StringBuilder("[");
        for (String word : words) {
            if (!excluded.contains(word)) {
                out.append('"').append(word).append("\", ");
            }
        }
        return out.append("\"").append(VerdictGrammar.UNKNOWN).append("\"]").toString();
    }

    private static List<String> customDecoys(Mode mode, WakeName name) {
        List<String> decoys = new ArrayList<>(name.decoys());
        if (mode == Mode.HEY) {
            for (String decoy : HEY_DECOYS) {
                if (!decoys.contains(decoy) && !name.words.contains(decoy)) {
                    decoys.add(decoy);
                }
            }
        }
        return decoys;
    }

    static int decoyCount(Mode mode, WakeName name) {
        return custom(name) ? customDecoys(mode, name).size() : decoyCount(mode);
    }

    /**
     * Confiance du nom : pour « Jarvis », {@link #wakeConfidence(List, List)} ; pour un nom libre, la meilleure parmi ses
     * occurrences, une occurrence valant la plus petite confiance de ses mots dits à la suite (aucun mot entre eux).
     */
    static double wakeConfidence(List<String> words, List<Double> confidences, WakeName name) {
        if (!custom(name)) {
            return wakeConfidence(words, confidences);
        }
        List<String> plainWords = new ArrayList<>();
        for (String word : words) {
            plainWords.add(word == null ? "" : word.trim().toLowerCase(Locale.ROOT));
        }
        double best = 0.0;
        int size = name.words.size();
        for (int i = 0; i + size <= plainWords.size() && i + size <= confidences.size(); i++) {
            if (plainWords.subList(i, i + size).equals(name.words)) {
                double min = Double.MAX_VALUE;
                for (int k = i; k < i + size; k++) {
                    Double c = confidences.get(k);
                    min = Math.min(min, c == null || c.isNaN() ? 0.0 : c);
                }
                best = Math.max(best, min);
            }
        }
        return best;
    }

    static boolean isWakeWord(List<String> words, List<Double> confidences, WakeName name) {
        return accepts(wakeConfidence(words, confidences, name));
    }

    /** Classe du meilleur mot hors nom, jamais le mot ; pour « Jarvis », {@link #otherClass(List, List)}. */
    static String otherClass(List<String> words, List<Double> confidences, WakeName name) {
        if (!custom(name)) {
            return otherClass(words, confidences);
        }
        int bestIndex = -1;
        double best = -1.0;
        for (int i = 0; i < words.size() && i < confidences.size(); i++) {
            String word = words.get(i).trim().toLowerCase(Locale.ROOT);
            if (!word.isEmpty() && !name.isNameWord(word) && confidences.get(i) > best) {
                best = confidences.get(i);
                bestIndex = i;
            }
        }
        if (bestIndex < 0) {
            return "autre : rien";
        }
        int decoy = name.decoys().indexOf(words.get(bestIndex).trim().toLowerCase(Locale.ROOT));
        String kind = decoy >= 0 ? "leurre n° " + decoy : "inconnu";
        return String.format(Locale.ROOT, "autre : %s (confiance %.3f)", kind, best);
    }

    /** Confiance du nom parmi des mots datés (mêmes règles que {@link #wakeConfidence(List, List, WakeName)}). */
    static double wakeConfidenceOf(List<Word> words, WakeName name) {
        if (!custom(name)) {
            return wakeConfidenceOf(words);
        }
        List<String> texts = new ArrayList<>();
        List<Double> confs = new ArrayList<>();
        for (Word word : heardWords(words)) {
            texts.add(word.text);
            confs.add(word.conf);
        }
        return wakeConfidence(texts, confs, name);
    }

    static boolean acceptsHey(List<Word> words, short[] audio, WakeName name) {
        return judgeHey(words, audio, name).accepted;
    }

    /**
     * Mode hey pour ce nom : la règle de {@link #judgeHey(List, short[])} où « jarvis » est remplacé par la suite des
     * mots du nom (dits juste après « hey », chacun d'une confiance d'au moins {@link #MIN_WAKE_CONFIDENCE}) ; le calme
     * est mesuré de « hey » à la fin du dernier mot du nom. « Jarvis » : {@link #judgeHey(List, short[])}.
     */
    static HeyVerdict judgeHey(List<Word> words, short[] audio, WakeName name) {
        if (!custom(name)) {
            return judgeHey(words, audio);
        }
        List<Word> heard = heardWords(words);
        if (heard.isEmpty()) {
            return new HeyVerdict(false, "hey : rien");
        }
        Word first = heard.get(0);
        if (!HEY_WORDS.contains(first.text)) {
            return new HeyVerdict(false, "hey : 1er mot = " + customClass(first.text, name));
        }
        int size = name.words.size();
        double conf = Double.MAX_VALUE;
        for (int k = 0; k < size; k++) {
            if (heard.size() < 2 + k || !name.words.get(k).equals(heard.get(1 + k).text)) {
                return new HeyVerdict(false, "hey : pas de nom juste après");
            }
            double c = heard.get(1 + k).conf;
            conf = Math.min(conf, Double.isNaN(c) ? 0.0 : c);
        }
        if (!accepts(conf)) {
            return new HeyVerdict(false, String.format(Locale.ROOT, "hey : confiance nom %.3f", conf));
        }
        if (!(first.start >= HEY_MIN_START_S)) {
            return new HeyVerdict(false, String.format(Locale.ROOT, "hey : début %.2f s (min %.2f)", first.start,
                    HEY_MIN_START_S));
        }
        return judgeLead(audio, first.start, heard.get(size).end, conf, "nom");
    }

    static String customClass(String word, WakeName name) {
        if (name.isNameWord(word)) {
            return "nom";
        }
        int decoy = customDecoys(Mode.HEY, name).indexOf(word);
        return decoy >= 0 ? "leurre n° " + decoy : "inconnu";
    }
}
