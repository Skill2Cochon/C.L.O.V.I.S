package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Rappel par le mot d'éveil dans un micro déjà ouvert (1.81, défaut D), décision pure, banc WakeRecallCheck. « Hey Jarvis »
 * redit pendant une capture (commande ou écoute de suite) n'est pas une phrase : l'étage 2 est rejoué sur l'audio d'une
 * capture COURTE ; s'il l'accepte et que seuls l'appel et le nom ont été entendus, la phrase n'est pas envoyée et UNE capture
 * neuve est ouverte. Rien d'entendu n'est gardé : des booléens et des nombres.
 */
final class WakeRecall {
    /** Au-delà de cette parole mesurée, c'est une vraie phrase : l'étage 2 n'est pas rejoué. */
    static final long MAX_VOICED_MS = 1600;
    /** Mots d'appel (« hey ») au plus avant le nom pour dire « le nom seul ». */
    static final int MAX_CALL_WORDS = 1;
    static final String LINE = "dictée : rappel par le mot d'éveil, micro rouvert";

    private WakeRecall() {
    }

    /**
     * Vérifier ? Il faut l'audio d'une capture courte (parole mesurée de 1 ms à {@link #MAX_VOICED_MS} ; -1 = non mesurée),
     * jamais en capture manuelle, jamais si une carte attend un verdict, jamais deux rappels de suite.
     */
    static boolean check(boolean hasAudio, long voicedMs, boolean manual, boolean cardWaiting, boolean again) {
        return hasAudio && voicedMs > 0 && voicedMs <= MAX_VOICED_MS && !manual && !cardWaiting && !again;
    }

    /**
     * L'étage 2 a accepté et TOUS les mots entendus (mots vides ignorés) sont l'appel (« hey » et ses graphies) ou le nom,
     * avec au moins le nom, le nom en dernier, au plus {@link #MAX_CALL_WORDS} appel avant lui. L'étage 2 est une grammaire
     * fermée : tout mot d'une vraie commande y devient « [unk] » ou un leurre ; un « [unk] », un leurre ou tout autre mot
     * bloque donc, la phrase part comme avant. {@code name} null : « Jarvis ».
     */
    static boolean nameOnly(boolean accepted, List<String> heard, WakeName name) {
        if (!accepted || heard == null) {
            return false;
        }
        List<String> words = new ArrayList<>();
        for (String word : heard) {
            if (word != null && !word.trim().isEmpty()) {
                words.add(word.trim().toLowerCase(Locale.ROOT));
            }
        }
        List<String> nameWords = (name == null ? WakeName.DEFAULT : name).words;
        int calls = words.size() - nameWords.size();
        if (calls < 0 || calls > MAX_CALL_WORDS) {
            return false;
        }
        for (int i = 0; i < calls; i++) {
            if (!WakeDecision.isCallWord(words.get(i))) {
                return false;
            }
        }
        for (int i = 0; i < nameWords.size(); i++) {
            if (!WakeName.plain(nameWords.get(i)).equals(WakeName.plain(words.get(calls + i)))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Le texte libre de Vosk (celui de la capture) contient-il le nom, sans accents ni casse ? Sans lui, aucune passe de
     * l'étage 2 : une commande courte qui ne dit pas le nom ne coûte pas un passage de Vosk. {@code name} null : « Jarvis ».
     */
    static boolean mentionsName(String freeText, WakeName name) {
        if (freeText == null || freeText.trim().isEmpty()) {
            return false;
        }
        String plain = WakeName.plain(freeText);
        for (String word : (name == null ? WakeName.DEFAULT : name).words) {
            if (!plain.contains(WakeName.plain(word))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Décision entière : {@code nameHeard} (le texte libre de la capture dit le nom, {@link #mentionsName}) puis vérifie
     * ({@link #check}) ; sans lui, aucune passe. Rejoue l'étage 2 par {@code verify} (vrai = accepté ET nom seul, voir
     * {@link #reopen}). Vrai : la phrase n'est pas envoyée, journal {@link #LINE}. Exception de {@code verify} : faux (comportement
     * d'avant), une ligne avec la classe seulement.
     */
    static boolean decide(short[] audio, long voicedMs, boolean manual, boolean cardWaiting, boolean again,
                          boolean nameHeard, Predicate<short[]> verify, Consumer<String> journal) {
        if (!nameHeard || !check(audio != null, voicedMs, manual, cardWaiting, again)) {
            return false;
        }
        try {
            if (!verify.test(audio)) {
                return false;
            }
        } catch (RuntimeException | LinkageError e) {
            journal.accept("dictée : rappel non vérifié (" + e.getClass().getSimpleName() + ")");
            return false;
        }
        journal.accept(LINE);
        return true;
    }

    /** Rouvrir une capture neuve : accepté ET nom seul. */
    static boolean reopen(boolean accepted, boolean nameOnly) {
        return accepted && nameOnly;
    }
}
