package app.clovis.pocket;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Grammaire restreinte « oui / non » pour Vosk et lecture du verdict. Pur Java (aucune dépendance Android ni Vosk) :
 * le même code sert sur le téléphone et sur le banc PC.
 */
final class VerdictGrammar {
    static final String UNKNOWN = "[unk]";

    private static final String NAME = "jarvis";
    private static final List<String> YES = Arrays.asList("oui", "ouais", "d'accord", "confirme", "vas-y", "envoie");
    private static final List<String> NO = Arrays.asList("non", "annule", "stop", "arrête");
    // Leurres : mots proches des verdicts que Vosk entend quand la voix est déformée.
    private static final List<String> DECOYS = Arrays.asList("jarvis", "huit", "lui", "nuit", "puis", "louis",
            "mais", "moi", "quoi", "pas", "attends", "bonjour", "merci");
    /** 1.66 : mots de l'ordre de silence (« silence », « chut », « tais-toi », « ta gueule »), dans la grammaire fermée. */
    private static final List<String> SILENCE = Arrays.asList("silence", "chut", "tais", "toi", "gueule");
    private static final String NEGATION = "pas";
    /** Confiance minimale (champ {@code conf} de Vosk) de chaque mot OUI pour accepter un accord à la voix. */
    static final double MIN_YES_CONFIDENCE = 0.85;

    private VerdictGrammar() {
    }

    /** Tableau JSON des mots autorisés, tel que le attend {@code new Recognizer(model, rate, grammaire)}. */
    static String json() {
        return json(YES, NO, withSilence(DECOYS));
    }

    /** Mots SILENCE (lecture seule) : jamais un oui ni un non ; {@link WakeName} les réserve comme les leurres. */
    static List<String> silenceWords() {
        return java.util.Collections.unmodifiableList(SILENCE);
    }

    private static List<String> withSilence(List<String> decoys) {
        List<String> all = new java.util.ArrayList<>(decoys);
        all.addAll(SILENCE);
        return all;
    }

    /** Même tableau, avec une liste de mots à retirer (banc PC : mots absents du vocabulaire du modèle). */
    static String jsonWithout(List<String> excluded) {
        return json(without(YES, excluded), without(NO, excluded), without(withSilence(DECOYS), excluded));
    }

    /** Leurres de la grammaire oui / non (lecture seule) : {@link WakeName} les réserve, aucun nom ne peut en être un. */
    static List<String> decoyWords() {
        return java.util.Collections.unmodifiableList(DECOYS);
    }

    static List<String> allWords() {
        String[] all = new String[YES.size() + NO.size() + DECOYS.size() + SILENCE.size()];
        int i = 0;
        for (List<String> group : Arrays.asList(YES, NO, DECOYS, SILENCE)) {
            for (String word : group) {
                all[i++] = word;
            }
        }
        return Arrays.asList(all);
    }

    private static List<String> without(List<String> words, List<String> excluded) {
        String[] kept = new String[words.size()];
        int n = 0;
        for (String word : words) {
            if (!excluded.contains(word)) {
                kept[n++] = word;
            }
        }
        return Arrays.asList(Arrays.copyOf(kept, n));
    }

    private static String json(List<String> yes, List<String> no, List<String> decoys) {
        StringBuilder out = new StringBuilder("[");
        for (List<String> group : Arrays.asList(yes, no, decoys)) {
            for (String word : group) {
                out.append('"').append(word).append("\", ");
            }
        }
        return out.append('"').append(UNKNOWN).append("\"]").toString();
    }

    /**
     * Verdict lu dans le texte de la grammaire, en mode strict (un accord n'est jamais deviné) :
     * un mot NON donne {@code false} ; « pas » à côté d'un mot OUI (accord nié) donne {@code false} ;
     * {@code true} seulement si TOUS les mots (hors « jarvis ») sont des mots OUI : un leurre, un {@code [unk]}
     * ou tout autre mot (y compris un mot SILENCE : « oui tais toi » n'est jamais un accord) compte comme « autre mot »
     * et donne {@code null}.
     */
    static Boolean verdictOf(String grammarText) {
        if (grammarText == null) {
            return null;
        }
        int yes = 0;
        int others = 0;
        boolean negation = false;
        for (String raw : grammarText.trim().split("\\s+")) {
            String word = plain(raw);
            if (word.isEmpty() || word.equals(NAME)) {
                continue;
            }
            if (contains(NO, word)) {
                return Boolean.FALSE;
            }
            if (word.equals(NEGATION)) {
                negation = true;
            } else if (contains(YES, word)) {
                yes++;
            } else {
                others++;
            }
        }
        if (negation && yes >= 1) {
            return Boolean.FALSE;
        }
        return yes >= 1 && others == 0 && !negation ? Boolean.TRUE : null;
    }

    /**
     * Comme {@link #verdictOf(String)}, mais un {@code true} exige que chaque mot OUI soit reconnu avec une confiance
     * d'au moins {@link #MIN_YES_CONFIDENCE} ; sinon {@code null} (dans le doute, rien n'est envoyé).
     */
    static Boolean verdictOf(String grammarText, double minYesConfidence) {
        Boolean verdict = verdictOf(grammarText);
        return Boolean.TRUE.equals(verdict) && !(minYesConfidence >= MIN_YES_CONFIDENCE) ? null : verdict;
    }

    /**
     * Décision croisée des deux reconnaisseurs : un OUI exige que la grammaire (avec confiance suffisante) ET le texte libre
     * disent oui ; un NON exige que la grammaire dise non et que le texte libre ne dise pas oui. Tout le reste : {@code null}.
     */
    static Boolean crossCheck(String freeText, String grammarText, double yesConfidence) {
        Boolean grammar = verdictOf(grammarText, yesConfidence);
        boolean freeYes = Boolean.TRUE.equals(verdictOf(freeText));
        if (Boolean.TRUE.equals(grammar)) {
            return freeYes ? Boolean.TRUE : null;
        }
        return Boolean.FALSE.equals(grammar) && !freeYes ? Boolean.FALSE : null;
    }

    // ---- nom libre (lot 4, A2). « Jarvis » (WakeName.DEFAULT ou null) : la 1.24 à l'identique.

    private static boolean custom(WakeName name) {
        return name != null && !name.isDefault;
    }

    /** Grammaire oui / non pour ce nom : le leurre « jarvis » laisse la place aux mots du nom (« Pégase, oui »). */
    static String json(WakeName name) {
        if (!custom(name)) {
            return json();
        }
        List<String> decoys = new java.util.ArrayList<>(name.words);
        for (String decoy : DECOYS) {
            if (!NAME.equals(decoy) && !decoys.contains(decoy) && !YES.contains(decoy) && !NO.contains(decoy)) {
                decoys.add(decoy);
            }
        }
        return json(YES, NO, withSilence(decoys));
    }

    /** {@link #verdictOf(String)} où les mots du nom (et non plus « jarvis ») sont ignorés. */
    static Boolean verdictOf(String grammarText, WakeName name) {
        if (!custom(name)) {
            return verdictOf(grammarText);
        }
        if (grammarText == null) {
            return null;
        }
        StringBuilder kept = new StringBuilder();
        for (String raw : grammarText.trim().split("\\s+")) {
            String word = plain(raw);
            if (word.equals(NAME)) {
                kept.append(UNKNOWN).append(' ');
            } else if (!isNameWordPlain(word, name)) {
                kept.append(raw).append(' ');
            }
        }
        return verdictOf(kept.toString());
    }

    static Boolean verdictOf(String grammarText, double minYesConfidence, WakeName name) {
        Boolean verdict = verdictOf(grammarText, name);
        return Boolean.TRUE.equals(verdict) && !(minYesConfidence >= MIN_YES_CONFIDENCE) ? null : verdict;
    }

    /** {@link #crossCheck(String, String, double)} pour ce nom. */
    static Boolean crossCheck(String freeText, String grammarText, double yesConfidence, WakeName name) {
        if (!custom(name)) {
            return crossCheck(freeText, grammarText, yesConfidence);
        }
        Boolean grammar = verdictOf(grammarText, yesConfidence, name);
        boolean freeYes = Boolean.TRUE.equals(verdictOf(freeText, name));
        if (Boolean.TRUE.equals(grammar)) {
            return freeYes ? Boolean.TRUE : null;
        }
        return Boolean.FALSE.equals(grammar) && !freeYes ? Boolean.FALSE : null;
    }

    private static boolean isNameWordPlain(String plainWord, WakeName name) {
        for (String word : name.words) {
            if (plain(word).equals(plainWord)) {
                return true;
            }
        }
        return false;
    }

    /** Vrai si le mot (tel que rendu par Vosk) est un mot OUI de la grammaire. */
    static boolean isYesWord(String word) {
        return contains(YES, plain(word));
    }

    /** Vrai si le texte de la grammaire ne contient aucun mot réel (vide ou seulement {@code [unk]}). */
    static boolean hasNoWords(String grammarText) {
        return grammarText == null || grammarText.replace(UNKNOWN, "").trim().isEmpty();
    }

    private static boolean contains(List<String> words, String plainWord) {
        for (String word : words) {
            if (plain(word).equals(plainWord)) {
                return true;
            }
        }
        return false;
    }

    private static String plain(String word) {
        String decomposed = Normalizer.normalize(word, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT).trim();
    }
}
