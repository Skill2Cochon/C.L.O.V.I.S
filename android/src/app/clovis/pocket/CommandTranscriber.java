package app.clovis.pocket;

import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Transcription locale d'une commande vocale (Vosk). Ne dépend que de {@code org.vosk.*} : même code sur PC et sur Android.
 * Usage : {@code start()}, {@code feed(bloc)} tant que la commande dure, {@code finish()} pour le texte final.
 * Non thread-safe : utilisé par le seul fil audio. Le modèle (lourd) se charge une fois ; chaque commande a son reconnaisseur.
 */
public final class CommandTranscriber implements AutoCloseable {
    public static final int SAMPLE_RATE = 16000;

    private static final String KEY_TEXT = "\"text\"";
    static final String KEY_PARTIAL = "\"partial\"";
    private static final String KEY_WORD = "\"word\"";
    private static final String KEY_CONF = "\"conf\"";
    private static final String KEY_START = "\"start\"";
    /** Valeur rendue quand aucune confiance n'est lisible : volontairement sous tout seuil. */
    static final double NO_CONFIDENCE = 0.0;

    /**
     * Quels reconnaisseurs Vosk alimenter : libre, libre + grammaire oui/non en parallèle, grammaire seule, ou aucun
     * (la dictée libre est alors confiée à un {@link FreeTranscriber} externe).
     */
    public enum Mode { FREE, FREE_AND_VERDICT, VERDICT_ONLY, NONE }

    private final Model model;
    private Recognizer recognizer;
    private Recognizer verdictRecognizer;
    private final StringBuilder text = new StringBuilder();
    private final StringBuilder verdictText = new StringBuilder();
    private final List<String> verdictWords = new ArrayList<>();
    private final List<Double> verdictConfs = new ArrayList<>();
    /** 1.81 : confiance de chaque mot du reconnaisseur libre (mots eux-mêmes jetés : jamais gardés). */
    private final List<Double> freeConfs = new ArrayList<>();
    private String grammar = VerdictGrammar.json();

    /** Charge le modèle Vosk depuis un dossier (celui qui contient {@code am/}, {@code conf/}, {@code graph/}). */
    public CommandTranscriber(String modelDir) throws IOException {
        this.model = new Model(modelDir);
    }

    /** Commence une nouvelle commande (efface la précédente). */
    public void start() throws IOException {
        start(Mode.FREE);
    }

    /** Modèle Vosk partagé (étage 2 du mot d'éveil) ; reste la propriété de ce transcripteur, qui le ferme. */
    Model model() {
        return model;
    }

    /** Remplace la grammaire oui/non (banc PC : retrait des mots que le modèle ne connaît pas). */
    public void setGrammar(String grammarJson) {
        grammar = grammarJson;
    }

    public void start(Mode mode) throws IOException {
        closeRecognizer();
        text.setLength(0);
        verdictText.setLength(0);
        verdictWords.clear();
        verdictConfs.clear();
        freeConfs.clear();
        if (mode == Mode.FREE || mode == Mode.FREE_AND_VERDICT) {
            recognizer = new Recognizer(model, SAMPLE_RATE);
            recognizer.setWords(true);   // 1.81 : confiance par mot (garde de langue) ; texte et partiel inchangés
        }
        if (mode == Mode.FREE_AND_VERDICT || mode == Mode.VERDICT_ONLY) {
            verdictRecognizer = new Recognizer(model, SAMPLE_RATE, grammar);
            verdictRecognizer.setWords(true);
        }
    }

    /** Envoie un bloc d'audio ; vrai quand Vosk signale une fin d'énoncé (du reconnaisseur libre, sinon de la grammaire). */
    public boolean feed(short[] chunk) {
        boolean freeEnded = false;
        boolean verdictEnded = false;
        if (recognizer != null) {
            freeEnded = recognizer.acceptWaveForm(chunk, chunk.length);
            if (freeEnded) {
                collectFree(recognizer.getResult());
            }
        }
        if (verdictRecognizer != null) {
            verdictEnded = verdictRecognizer.acceptWaveForm(chunk, chunk.length);
            if (verdictEnded) {
                collectVerdict(verdictRecognizer.getResult());
            }
        }
        return recognizer != null ? freeEnded : verdictEnded;
    }

    /** Texte de la grammaire oui/non (valable après {@code finish()}) ; vide si ce reconnaisseur n'a pas servi. */
    public String verdictText() {
        return verdictText.toString();
    }

    /** Vrai si au moins un mot a déjà été reconnu dans cette commande (énoncés terminés). */
    public boolean hasText() {
        return text.length() > 0;
    }

    /** Texte libre vu jusqu'ici (énoncés terminés + partiel en cours) ; null sans reconnaisseur libre. Jamais journalisé. */
    String tailText() {
        return tailOf(recognizer, text);
    }

    /**
     * Texte d'un reconnaisseur libre : énoncés terminés + partiel en cours (1.28). {@code getPartialResult} ne change pas
     * l'état du reconnaisseur. Null sans reconnaisseur ou si la lecture échoue.
     */
    static String tailOf(Recognizer recognizer, CharSequence done) {
        if (recognizer == null) {
            return null;
        }
        try {
            return (done + " " + extractField(recognizer.getPartialResult(), KEY_PARTIAL)).trim();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** Texte final de la commande ; chaîne vide si rien n'a été reconnu. */
    public String finish() {
        if (recognizer != null) {
            collectFree(recognizer.getFinalResult());
        }
        if (verdictRecognizer != null) {
            collectVerdict(verdictRecognizer.getFinalResult());
        }
        closeRecognizer();
        return text.toString();
    }

    /** Abandonne la capture en cours sans demander de résultat final (arrêt, micro perdu) : ferme les reconnaisseurs. */
    public void abort() {
        closeRecognizer();
    }

    /**
     * Plus petite confiance (champ {@code conf} de Vosk, 0 à 1) parmi les mots OUI de la grammaire ; {@link #NO_CONFIDENCE}
     * s'il n'y en a aucun ou si la confiance n'est pas disponible. Valable après {@code finish()}.
     */
    public double verdictYesConfidence() {
        double min = Double.MAX_VALUE;
        for (int i = 0; i < verdictWords.size(); i++) {
            if (VerdictGrammar.isYesWord(verdictWords.get(i))) {
                min = Math.min(min, verdictConfs.get(i));
            }
        }
        return min == Double.MAX_VALUE ? NO_CONFIDENCE : min;
    }

    /**
     * 1.81 : confiance moyenne de TOUS les mots du reconnaisseur libre (valable après {@code finish()}) ; {@link
     * #NO_CONFIDENCE} s'il n'a reconnu aucun mot (ou s'il n'a pas servi).
     */
    public double freeConfidence() {
        if (freeConfs.isEmpty()) {
            return NO_CONFIDENCE;
        }
        double sum = 0;
        for (double conf : freeConfs) {
            sum += conf;
        }
        return sum / freeConfs.size();
    }

    private void collectFree(String json) {
        append(text, textField(json));
        wordConfidences(json, new ArrayList<String>(), freeConfs);
    }

    /**
     * Champ {@code text} du JSON d'un résultat AVEC mots (setWords) : {@code {"result" : [...], "text" : "..."}}. La clé est
     * cherchée suivie de « : » (en partant de la fin), pour qu'un mot reconnu qui s'écrit « text » ne soit pas pris pour elle.
     */
    static String textField(String json) {
        int from = json == null ? -1 : json.lastIndexOf(KEY_TEXT);
        while (from >= 0) {
            int after = from + KEY_TEXT.length();
            while (after < json.length() && Character.isWhitespace(json.charAt(after))) {
                after++;
            }
            if (after < json.length() && json.charAt(after) == ':') {
                return extractField(json.substring(from), KEY_TEXT);
            }
            from = json.lastIndexOf(KEY_TEXT, from - 1);
        }
        return "";
    }

    private void collectVerdict(String json) {
        append(verdictText, extractField(json, KEY_TEXT));
        wordConfidences(json, verdictWords, verdictConfs);
    }

    /** Lit les paires mot / confiance du résultat JSON de Vosk (setWords) : objets {@code {"conf":..,"word":".."}}. */
    static void wordConfidences(String json, List<String> words, List<Double> confs) {
        wordConfidences(json, words, confs, null);
    }

    /**
     * Idem, avec le début de chaque mot en secondes depuis le début de l'audio donné au reconnaisseur (champ {@code start},
     * NaN s'il manque) dans {@code starts} ; {@code starts} peut être null.
     */
    static void wordConfidences(String json, List<String> words, List<Double> confs, List<Double> starts) {
        int from = json == null ? -1 : json.indexOf("\"result\"");
        while (from >= 0) {
            int open = json.indexOf('{', from);
            int close = open < 0 ? -1 : json.indexOf('}', open);
            if (close < 0) {
                return;
            }
            String item = json.substring(open, close + 1);
            String word = extractField(item, KEY_WORD);
            if (!word.isEmpty()) {
                words.add(word);
                confs.add(extractNumber(item, KEY_CONF));
                if (starts != null) {
                    starts.add(item.contains(KEY_START) ? extractNumber(item, KEY_START) : Double.NaN);
                }
            }
            from = close;
        }
    }

    /** Valeur numérique d'un champ du JSON de Vosk ; {@link #NO_CONFIDENCE} si absente ou illisible. */
    static double extractNumber(String json, String key) {
        int k = json.indexOf(key);
        int colon = k < 0 ? -1 : json.indexOf(':', k + key.length());
        if (colon < 0) {
            return NO_CONFIDENCE;
        }
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        int end = start;
        while (end < json.length() && json.charAt(end) != ',' && json.charAt(end) != '}'
                && !Character.isWhitespace(json.charAt(end))) {
            end++;
        }
        try {
            return Double.parseDouble(json.substring(start, end));
        } catch (NumberFormatException e) {
            return NO_CONFIDENCE;
        }
    }

    @Override
    public void close() {
        closeRecognizer();
        model.close();
    }

    private static void append(StringBuilder target, String piece) {
        if (piece.isEmpty()) {
            return;
        }
        if (target.length() > 0) {
            target.append(' ');
        }
        target.append(piece);
    }

    private void closeRecognizer() {
        if (recognizer != null) {
            recognizer.close();
            recognizer = null;
        }
        if (verdictRecognizer != null) {
            verdictRecognizer.close();
            verdictRecognizer = null;
        }
    }

    /** Valeur texte d'un champ du JSON de Vosk ({@code {"text" : "..."}}), sans bibliothèque JSON. */
    static String extractField(String json, String key) {
        int k = json == null ? -1 : json.indexOf(key);
        if (k < 0) {
            return "";
        }
        int open = json.indexOf('"', json.indexOf(':', k + key.length()) + 1);
        if (open < 0) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (int i = open + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') {
                return out.toString().trim();
            }
            if (c == '\\' && i + 1 < json.length()) {
                i = unescape(json, i + 1, out);
            } else {
                out.append(c);
            }
        }
        return out.toString().trim();
    }

    /** Traite la séquence après la barre oblique inverse ; renvoie l'index du dernier caractère consommé. */
    private static int unescape(String json, int i, StringBuilder out) {
        char e = json.charAt(i);
        if (e == 'u' && i + 4 < json.length()) {
            try {
                out.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                return i + 4;
            } catch (NumberFormatException ex) {
                return i;
            }
        }
        out.append(e == 'n' || e == 't' || e == 'r' ? ' ' : e);
        return i;
    }
}
