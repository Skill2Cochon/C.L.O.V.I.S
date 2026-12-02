package app.clovis.pocket;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Nom de l'assistant au réveil (lot 4, sous-lot A2), partie pure (aucune dépendance Android ni Vosk) : forme affichée,
 * mots de la grammaire Vosk et leurres. {@link #DEFAULT} (« Jarvis ») garde exactement la grammaire, les leurres et les
 * graphies de la 1.24 : les classes du mot d'éveil s'en remettent alors à leur code d'avant.
 * <p>
 * Un nom libre : 2 à 20 lettres latines (accents permis), en 1 à 3 mots séparés par une espace ou un trait d'union
 * (découpage en mots connus) ; aucun mot réservé (oui, non, stop, hey, parle, pronoms, articles…), qui volerait une
 * réponse ou un appel. Seules des lettres entrent dans la grammaire JSON : aucun guillemet possible.
 */
final class WakeName {
    static final String DEFAULT_DISPLAY = "Jarvis";
    static final int MIN_LETTERS = 2;
    static final int MAX_LETTERS = 20;
    static final int MAX_WORDS = 3;

    /**
     * Leurres communs d'un nom autre que « Jarvis » : mots fréquents qui absorbent la parole ordinaire. Jamais
     * d'homophone de « hé » (est, les, mais, c'est), qui volerait les vrais « Hé <nom> » (règle de la 1.15).
     */
    static final List<String> COMMON_DECOYS = Collections.unmodifiableList(Arrays.asList("alors", "bonjour", "merci",
            "avec", "pour", "dans", "rien", "tout", "faire", "dire", "quoi", "comme", "bien", "encore", "toujours",
            "maintenant", "aussi", "quand", "demain", "ici", "service", "travail", "jamais", "déjà", "arrive", "voilà"));

    /**
     * Mots qui ne peuvent pas être (ou faire partie d') un nom : réponses, appels, arrêt, mots-outils, et tous les
     * leurres de la grammaire oui / non ({@link VerdictGrammar#decoyWords()}) : un leurre pris comme nom serait effacé
     * par {@code verdictOf(…, name)}, et « attends oui » deviendrait un oui. « jarvis » seul reste le nom par défaut.
     */
    private static final List<String> RESERVED = reserved();

    private static List<String> reserved() {
        List<String> out = new ArrayList<>(Arrays.asList("hey", "he", "eh", "et", "oui", "ouais", "non", "stop",
                "annule", "arrete", "confirme", "envoie", "vas", "accord", "parle", "parler", "pas", "le", "la", "les",
                "un", "une", "de", "des", "du", "je", "tu", "il", "elle", "on", "nous", "vous", "ils", "elles", "a",
                "au", "aux", "en", "est", "ne", "ce", "ca", "mais", "ou", "que", "qui", "moi", "toi", "lui", "ok",
                "okay", "tais", "unk"));
        for (String decoy : VerdictGrammar.decoyWords()) {
            String word = plain(decoy);
            if (!"jarvis".equals(word) && !out.contains(word)) {
                out.add(word);
            }
        }
        for (String word : VerdictGrammar.silenceWords()) {   // 1.66 : mots de l'ordre de silence, réservés comme les leurres
            if (!out.contains(word)) {
                out.add(word);
            }
        }
        return Collections.unmodifiableList(out);
    }

    static final WakeName DEFAULT = new WakeName(DEFAULT_DISPLAY, Collections.singletonList("jarvis"),
            Collections.<String>emptyList(), true, false);

    /** Forme affichée et dite : « Pégase ». */
    final String display;
    /** Mots de la grammaire Vosk, en minuscules avec accents : {@code ["pégase"]}. */
    final List<String> words;
    /** Leurres propres au nom (vides pour {@link #DEFAULT}, dont les leurres restent ceux de {@link WakeDecision}). */
    final List<String> ownDecoys;
    final boolean isDefault;
    /** Nom de la liste proposée (leurres choisis à la main et vocabulaire Vosk vérifié). */
    final boolean proposed;

    private WakeName(String display, List<String> words, List<String> ownDecoys, boolean isDefault, boolean proposed) {
        this.display = display;
        this.words = Collections.unmodifiableList(new ArrayList<>(words));
        this.ownDecoys = Collections.unmodifiableList(new ArrayList<>(ownDecoys));
        this.isDefault = isDefault;
        this.proposed = proposed;
    }

    /** Nom de la liste : un seul mot, ses leurres faits main. */
    static WakeName proposal(String display, String... decoys) {
        return new WakeName(display, Collections.singletonList(display.toLowerCase(Locale.ROOT)), Arrays.asList(decoys),
                false, true);
    }

    /**
     * Nom tapé ou choisi ; null s'il est invalide. « Jarvis » (toutes casses, accents ou espaces autour) donne
     * {@link #DEFAULT} ; un nom de la liste (même écrit sans accents) donne la proposition, avec ses leurres.
     */
    static WakeName parse(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim().replaceAll("\\s+", " ");
        if (trimmed.isEmpty() || trimmed.length() > MAX_LETTERS + MAX_WORDS) {
            return null;
        }
        String plain = plain(trimmed);
        if ("jarvis".equals(plain)) {
            return DEFAULT;
        }
        WakeName known = WakeNameList.find(plain);
        if (known != null) {
            return known;
        }
        List<String> words = splitWords(trimmed);
        return words == null ? null : new WakeName(displayOf(words), words, Collections.<String>emptyList(), false, false);
    }

    /** Mots du nom en minuscules, ou null si une règle n'est pas tenue. */
    private static List<String> splitWords(String trimmed) {
        int letters = 0;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == ' ' || c == '-') {
                continue;
            }
            if (!isLatinLetter(c)) {
                return null;
            }
            letters++;
        }
        if (letters < MIN_LETTERS || letters > MAX_LETTERS) {
            return null;
        }
        List<String> words = new ArrayList<>();
        for (String part : trimmed.toLowerCase(Locale.ROOT).split("[ -]+")) {
            if (part.isEmpty()) {
                return null;
            }
            if (RESERVED.contains(plain(part))) {
                return null;
            }
            words.add(part);
        }
        return words.isEmpty() || words.size() > MAX_WORDS ? null : words;
    }

    private static boolean isLatinLetter(char c) {
        if (!Character.isLetter(c)) {
            return false;
        }
        String base = plain(String.valueOf(c));
        return base.length() == 1 && base.charAt(0) >= 'a' && base.charAt(0) <= 'z';
    }

    private static String displayOf(List<String> words) {
        StringBuilder out = new StringBuilder();
        for (String word : words) {
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.toString();
    }

    /** Minuscules sans accents (comparaisons seulement ; la grammaire garde les accents). */
    static String plain(String text) {
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT).trim();
    }

    /** Vrai si {@code word} (rendu par Vosk) est l'un des mots du nom. */
    boolean isNameWord(String word) {
        return word != null && words.contains(word.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Leurres de la grammaire d'un nom autre que « Jarvis » : les siens puis les communs, sans doublon ni mot du nom.
     * Pour {@link #DEFAULT}, la liste de {@link WakeDecision} reste seule en vigueur (ceci n'y sert pas).
     */
    List<String> decoys() {
        List<String> out = new ArrayList<>();
        for (List<String> group : Arrays.asList(ownDecoys, COMMON_DECOYS)) {
            for (String decoy : group) {
                if (!out.contains(decoy) && !words.contains(decoy)) {
                    out.add(decoy);
                }
            }
        }
        return out;
    }

    /** Syllabes à peu près (groupes de voyelles, « e » muet final retiré) : sert au banc de la liste. */
    static int roughSyllables(String word) {
        String p = plain(word);
        int groups = 0;
        boolean inVowel = false;
        for (int i = 0; i < p.length(); i++) {
            boolean vowel = "aeiouy".indexOf(p.charAt(i)) >= 0;
            if (vowel && !inVowel) {
                groups++;
            }
            inVowel = vowel;
        }
        int n = p.length();
        // « e » muet final : seulement sans accent dans le mot d'origine (« Hermès » garde ses deux syllabes).
        String accented = word.trim().toLowerCase(Locale.ROOT);
        int before = accented.endsWith("es") ? n - 3 : accented.endsWith("e") ? n - 2 : -1;
        boolean muteE = before >= 0 && groups > 1 && "aeiouy".indexOf(p.charAt(before)) < 0;
        return muteE ? groups - 1 : groups;
    }

    @Override
    public String toString() {
        return display;
    }
}
