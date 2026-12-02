package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Ordre de silence (1.66, notes internes § 3 et 7.3), partie pure (ni Android ni Vosk) : « silence »,
 * « tais-toi », « ta gueule »… Constantes IDENTIQUES au contrat tests/fixtures/silence_contract.json (copie de
 * clovis/policy.py ; {@code SilenceOrderCheck} les compare, aucun JSON n'est lu à l'exécution). Une phrase n'est un
 * ordre que si son cœur est EXACTEMENT une formule, entourée seulement de mots d'appel, de politesse ou de renfort
 * (listes fermées) : jamais « mets une alarme et tais-toi ». Jamais un accord de carte.
 */
final class SilenceOrder {
    static final int MAX_WORDS = 8;
    static final int MAX_USEFUL = 4;
    static final List<String> PHRASES = list(
            "silence", "chut", "tais toi", "taisez vous", "taisez", "tais toi donc", "arrete de parler",
            "arretez de parler", "arrete de causer", "arrete de jacasser", "ne parle plus", "parle plus",
            "ne dis rien", "dis rien", "ne dis plus rien", "dis plus rien", "plus un mot", "pas un mot", "ca suffit",
            "c est assez", "assez", "ferme la", "la ferme", "boucle la", "mets toi en veille", "met toi en veille",
            "mettez vous en veille", "en veille", "veille", "retourne en veille", "retourne dormir", "rendors toi",
            "rendort toi", "dors", "va dormir", "laisse moi tranquille", "laissez moi tranquille",
            "fous moi la paix", "fiche moi la paix", "foutez moi la paix", "pas maintenant", "je ne te parlais pas",
            "je te parlais pas", "je ne parlais pas a toi", "je parlais pas a toi", "c est pas a toi que je parle",
            "ce n est pas a toi que je parle", "je ne t ai pas appele", "je t ai pas appele", "fausse alerte",
            "c etait pas pour toi", "ce n etait pas pour toi", "ta gueule", "ferme ta gueule", "ferme ta bouche",
            "ferme ton clapet", "ta bouche", "la ferme toi", "boucle la toi", "ta gueule toi", "shut up", "be quiet",
            "quiet", "hush", "stop talking", "enough", "that s enough", "go to sleep", "leave me alone", "not now",
            "false alarm", "tes toi", "t es toi", "tait toi", "taie toi", "tai toi", "tes toit", "tais toit",
            "chute", "chutt", "chuut", "chuuut", "chhut", "silences", "si lance", "si lence", "silence silence",
            "ta gueul", "t a gueule", "ta geule", "ferme la toi", "boucles la", "boucle las", "mais toi en veille",
            "shot up", "shut op");
    static final List<String> HEADS = list(
            "oh", "bon", "allez", "ok", "okay", "mais", "non", "bref", "c est bon", "ca va", "stop", "bon ben",
            "putain", "merde");
    static final List<String> TAILS = list(
            "maintenant", "tout de suite", "un peu", "deja", "now", "bordel", "putain", "merde", "please", "toi");

    /** Mots d'appel et de politesse (STOP_FILLER de policy.py) et « please ». */
    private static final List<String> FILLER = list("hey", "he", "eh", "jarvis", "stp", "svp", "s", "il", "te", "vous",
            "plait", "merci", "please");
    /** Retirés dans la seconde comparaison : « taisez vous » garde son « vous » final dans la première. */
    private static final List<String> KEEP_END = list("vous", "te");
    /** Mots des ordres d'arrêt (STOP_PHRASES et STOP_ALL_PHRASES de policy.py) : un nom ne peut pas les retirer. */
    private static final List<String> STOP_ONLY_WORDS = list("stop", "stoppe", "arrete", "toi", "ca", "annule", "laisse",
            "tomber", "c", "est", "bon", "oublie", "non", "rien", "du", "tout", "abandonne", "j", "toutes", "les",
            "demandes");
    private static final Pattern CHUT = Pattern.compile("^ch+u+t+e?$");
    private static final Set<String> PHRASE_SET = new HashSet<>(PHRASES);
    private static final Set<String> PHRASE_WORDS = phraseWords();

    private SilenceOrder() {
    }

    private static List<String> list(String... items) {
        return Collections.unmodifiableList(Arrays.asList(items));
    }

    private static Set<String> phraseWords() {
        Set<String> words = new HashSet<>(STOP_ONLY_WORDS);
        for (String phrase : PHRASES) {
            words.addAll(Arrays.asList(phrase.split(" ")));
        }
        return words;
    }

    /** Vrai si {@code command} (ce qui suit le nom, ou la phrase entière) est un ordre de silence pour ce nom. */
    static boolean matches(String command, WakeName name) {
        String plain = WakePhrase.normalize(command);
        if (plain.isEmpty()) {
            return false;
        }
        List<String> words = Arrays.asList(plain.split(" "));
        if (words.size() > MAX_WORDS) {
            return false;
        }
        Set<String> base = new HashSet<>(FILLER);
        if (name != null && !name.isDefault) {
            for (String nameWord : name.words) {
                for (String w : WakePhrase.normalize(nameWord).split(" ")) {
                    if (!w.isEmpty() && !PHRASE_WORDS.contains(w)) {
                        base.add(w);
                    }
                }
            }
        }
        Set<String> withoutEnd = new HashSet<>(base);
        withoutEnd.removeAll(KEEP_END);
        return matchesWith(words, base) || matchesWith(words, withoutEnd);
    }

    private static boolean matchesWith(List<String> words, Set<String> filler) {
        int from = 0;
        int to = words.size();
        while (from < to && filler.contains(words.get(from))) {
            from++;
        }
        while (to > from && filler.contains(words.get(to - 1))) {
            to--;
        }
        List<String> trimmed = words.subList(from, to);
        for (int[] head : strips(trimmed, HEADS, false)) {
            List<String> rest = trimmed.subList(head[0], trimmed.size());
            for (int[] tail : strips(rest, TAILS, true)) {
                List<String> core = rest.subList(0, rest.size() - tail[0]);
                boolean reinforced = head[1] > 0 || tail[1] > 0;
                int useful = (head[1] > 0 ? 1 : 0) + (tail[1] > 0 ? 1 : 0);
                for (String w : core) {
                    useful += filler.contains(w) ? 0 : 1;
                }
                if (!core.isEmpty() && isCore(core) && (!reinforced || useful <= MAX_USEFUL)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Façons de retirer 0 à 2 renforts (liste fermée) au début ou à la fin : {@code [mots retirés, renforts retirés]}.
     * Il reste toujours au moins un mot.
     */
    private static List<int[]> strips(List<String> words, List<String> runs, boolean end) {
        List<int[]> found = new ArrayList<>();
        found.add(new int[] {0, 0});
        List<int[]> frontier = new ArrayList<>(found);
        for (int round = 0; round < 2; round++) {
            List<int[]> next = new ArrayList<>();
            for (int[] state : frontier) {
                for (String run : runs) {
                    List<String> parts = Arrays.asList(run.split(" "));
                    int n = parts.size();
                    if (words.size() - state[0] <= n) {
                        continue;
                    }
                    int start = end ? words.size() - state[0] - n : state[0];
                    if (parts.equals(words.subList(start, start + n))) {
                        next.add(new int[] {state[0] + n, state[1] + 1});
                    }
                }
            }
            found.addAll(next);
            frontier = next;
        }
        return found;
    }

    private static boolean isChut(String word) {
        return CHUT.matcher(word).matches();
    }

    /** Le cœur est une formule, ou deux fois la même formule courte (« chut chut »). */
    private static boolean isCore(List<String> core) {
        if (PHRASE_SET.contains(String.join(" ", core)) || (core.size() == 1 && isChut(core.get(0)))) {
            return true;
        }
        int half = core.size() / 2;
        if (core.size() % 2 != 0 || half <= 0 || half > 2 || !core.subList(0, half).equals(core.subList(half, core.size()))) {
            return false;
        }
        return PHRASE_SET.contains(String.join(" ", core.subList(0, half))) || (half == 1 && isChut(core.get(0)));
    }

    /** Texte de la grammaire oui / non (fenêtre de réponse d'une carte) : un ordre de silence, avec le nom par défaut. */
    static boolean grammarSilence(String grammarText) {
        return grammarSilence(grammarText, WakeName.DEFAULT);
    }

    /**
     * Seuls des mots de la classe SILENCE de la grammaire ({@link VerdictGrammar#silenceWords()}), des {@code [unk]} et
     * le nom : « silence », « chut », « tais toi ». « toi » seul n'est pas un ordre ; « oui silence » n'en est pas un.
     * Revue 1.66 : « non » et « stop » (renforts de tête de la formule serveur) et « arrête » seul (le serveur le tient
     * pour un arrêt muet à la voix) sont acceptés, pour que le refus reste muet ; « annule » et « non » seuls restent un NON.
     */
    static boolean grammarSilence(String grammarText, WakeName name) {
        if (grammarText == null) {
            return false;
        }
        boolean strong = false;
        for (String raw : grammarText.trim().split("\\s+")) {
            String word = WakePhrase.normalize(raw);
            if (word.isEmpty() || word.equals("unk") || word.equals("jarvis") || isNameWord(word, name)) {
                continue;
            }
            if (word.equals("non")) {
                continue;
            }
            if (word.equals("stop") || word.equals("arrete")) {
                strong = true;
                continue;
            }
            if (!VerdictGrammar.silenceWords().contains(word)) {
                return false;
            }
            strong |= !word.equals("toi");
        }
        return strong;
    }

    private static boolean isNameWord(String word, WakeName name) {
        if (name == null || name.isDefault) {
            return false;
        }
        for (String nameWord : name.words) {
            if (WakePhrase.normalize(nameWord).equals(word)) {
                return true;
            }
        }
        return false;
    }
}
