package app.jarvis.pocket;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Détection pure du mot d'éveil au début d'un transcript. Aucune dépendance Android. */
final class WakePhrase {
    private static final List<String[]> NAMES = Arrays.asList(
            new String[] {"jarvis"}, new String[] {"jarvisse"}, new String[] {"jarvice"},
            new String[] {"djarvis"}, new String[] {"jarvi"}, new String[] {"jervis"},
            new String[] {"charvis"}, new String[] {"j", "arvis"}, new String[] {"jarviss"});
    private static final String NAME = "jarvis";
    private static final int NEAR_MIN_LENGTH = 5;
    private static final int NEAR_MAX_LENGTH = 8;
    private static final int DIAGNOSE_MAX_DISTANCE = 3;
    private static final List<String> NOT_THE_NAME = Arrays.asList("parvis", "jadis", "avis");
    private static final List<String> STOP_WORDS = Arrays.asList("stop", "arrete", "annule", "tais toi");
    /** Interpellation retirée en tête de la commande (« hey », « hé », « eh », normalisés) ; jamais « et » (conjonction). */
    private static final List<String> CALL_WORDS = Arrays.asList("hey", "he", "eh");

    private WakePhrase() {
    }

    /**
     * Commande à exécuter pour un texte capté après le mot d'éveil : ce qui suit le nom s'il est trouvé (voir
     * {@link #match}), sinon tout le texte ; puis sans « hey » / « hé » / « eh » en tête. « Hey Jarvis, stop » donne
     * « stop » ; « hé, parle » donne « parle ». Jamais null.
     */
    static String commandOf(String transcript) {
        String stripped = match(transcript);
        return withoutCall(stripped != null ? stripped : transcript);
    }

    /**
     * Comme {@link #commandOf(String)}, pour le nom d'assistant {@code name} (lot 4, A2). « Jarvis » (ou null, ou vide)
     * : exactement {@link #commandOf(String)}.
     */
    static String commandOf(String transcript, String name) {
        String stripped = match(transcript, name);
        return withoutCall(stripped != null ? stripped : transcript);
    }

    /**
     * Comme {@link #match(String)}, pour le nom {@code name} : suite exacte de ses mots normalisés (dernière
     * occurrence), ou, pour un nom d'un seul mot d'au moins {@value #NEAR_MIN_LENGTH} lettres, une graphie à une lettre
     * près. « Jarvis », null ou vide : exactement {@link #match(String)} (graphies et exclusions de la 1.24).
     */
    static String match(String transcript, String name) {
        String[] nameTokens = nameTokens(name);
        if (nameTokens == null) {
            return match(transcript);
        }
        if (transcript == null) {
            return null;
        }
        String[] words = transcript.trim().split("\\s+");
        List<String> tokens = new ArrayList<>();
        List<Integer> owner = new ArrayList<>();
        fillTokens(words, tokens, owner);
        for (int i = tokens.size() - 1; i >= 0; i--) {
            int end = customEndAt(tokens, i, nameTokens);
            if (end >= 0) {
                return remainder(words, tokens, owner, end);
            }
        }
        return null;
    }

    /** Mots normalisés d'un nom autre que « Jarvis » ; null pour « Jarvis », null ou un nom vide. */
    static String[] nameTokens(String name) {
        String plain = normalize(name);
        return plain.isEmpty() || NAME.equals(plain) ? null : plain.split(" ");
    }

    private static int customEndAt(List<String> tokens, int from, String[] name) {
        if (startsWith(tokens, from, name)) {
            return from + name.length;
        }
        String token = tokens.get(from);
        boolean near = name.length == 1 && name[0].length() >= NEAR_MIN_LENGTH && token.length() >= NEAR_MIN_LENGTH
                && Math.abs(token.length() - name[0].length()) <= 1 && distance(token, name[0]) <= 1;
        return near ? from + 1 : -1;
    }

    /** Le texte sans les mots « hey » / « hé » / « eh » en tête (ponctuation comprise) ; « et » n'est jamais retiré. */
    static String withoutCall(String command) {
        if (command == null) {
            return "";
        }
        String[] words = command.trim().split("\\s+");
        int first = 0;
        while (first < words.length && isCallWord(words[first])) {
            first++;
        }
        StringBuilder out = new StringBuilder();
        for (int w = first; w < words.length; w++) {
            out.append(words[w]).append(' ');
        }
        return out.toString().trim();
    }

    /** Vrai pour un mot qui, normalisé, n'est qu'une interpellation (« Hey, », « Hé ! ») ou que de la ponctuation. */
    private static boolean isCallWord(String word) {
        String normalized = normalize(word);
        return normalized.isEmpty() ? !word.isEmpty() : CALL_WORDS.contains(normalized);
    }

    /** Minuscules, sans accents ni ponctuation, espaces réduits. */
    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFD);
        String lower = decomposed.replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
        return lower.replaceAll("[^a-z0-9]+", " ").trim();
    }

    static boolean isStopCommand(String command) {
        return STOP_WORDS.contains(normalize(command));
    }

    /** Commande restante (peut être vide) si le transcript commence par le mot d'éveil, sinon null. */
    /**
     * Cherche le nom d'éveil n'importe où dans la phrase (dernière occurrence) et renvoie ce qui suit.
     * L'écoute est continue : la phrase peut commencer par d'autres mots (télé, conversation).
     */
    static String match(String transcript) {
        if (transcript == null) {
            return null;
        }
        String[] words = transcript.trim().split("\\s+");
        List<String> tokens = new ArrayList<>();
        List<Integer> owner = new ArrayList<>();
        fillTokens(words, tokens, owner);
        for (int i = tokens.size() - 1; i >= 0; i--) {
            int end = nameEndAt(tokens, i);
            if (end >= 0) {
                return remainder(words, tokens, owner, end);
            }
        }
        return null;
    }

    private static void fillTokens(String[] words, List<String> tokens, List<Integer> owner) {
        for (int w = 0; w < words.length; w++) {
            String normalized = normalize(words[w]);
            if (normalized.isEmpty()) {
                continue;
            }
            for (String token : normalized.split(" ")) {
                tokens.add(token);
                owner.add(w);
            }
        }
    }

    private static int nameEndAt(List<String> tokens, int from) {
        for (String[] name : NAMES) {
            if (startsWith(tokens, from, name)) {
                return from + name.length;
            }
        }
        return isNearName(tokens.get(from)) ? from + 1 : -1;
    }

    /** Vrai pour une graphie à une lettre près de « jarvis » (hors vrais mots français). */
    static boolean isNearName(String token) {
        return token.length() >= NEAR_MIN_LENGTH && token.length() <= NEAR_MAX_LENGTH
                && !NOT_THE_NAME.contains(token) && distance(token, NAME) <= 1;
    }

    /**
     * Diagnostic sans contenu privé : nombre de mots, et le mot qui ressemble le plus au nom
     * (seulement s'il en est proche), pour savoir comment le téléphone transcrit « Jarvis ».
     */
    static String diagnose(String transcript) {
        String[] tokens = normalize(transcript).split(" ");
        String closest = "-";
        int best = DIAGNOSE_MAX_DISTANCE + 1;
        int position = -1;
        for (int i = 0; i < tokens.length; i++) {
            int d = distance(tokens[i], NAME);
            if (tokens[i].length() >= 4 && d < best) {
                best = d;
                closest = tokens[i];
                position = i;
            }
        }
        return "mots=" + tokens.length + " proche=" + closest + " position=" + position;
    }

    static int distance(String a, String b) {
        int[] previous = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int[] current = new int[b.length() + 1];
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int swap = previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(swap, Math.min(previous[j], current[j - 1]) + 1);
            }
            previous = current;
        }
        return previous[b.length()];
    }

    private static boolean startsWith(List<String> tokens, int from, String[] expected) {
        if (from + expected.length > tokens.size()) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if (!tokens.get(from + i).equals(expected[i])) {
                return false;
            }
        }
        return true;
    }

    private static String remainder(String[] words, List<String> tokens, List<Integer> owner, int end) {
        StringBuilder out = new StringBuilder();
        int lastWord = owner.get(end - 1);
        for (int i = end; i < tokens.size() && owner.get(i) == lastWord; i++) {
            out.append(tokens.get(i)).append(' ');
        }
        for (int w = lastWord + 1; w < words.length; w++) {
            if (!normalize(words[w]).isEmpty()) {
                out.append(words[w]).append(' ');
            }
        }
        return out.toString().trim();
    }
}
