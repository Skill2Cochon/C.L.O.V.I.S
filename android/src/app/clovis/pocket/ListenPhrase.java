package app.clovis.pocket;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Phrases d'écoute muette reconnues en local (pur) : démarrage et arrêt. Texte normalisé (casse, accents, ponctuation) ;
 * un appel « Jarvis » ou « hey Jarvis » en tête est toléré. Arrêt : ÉGALITÉ avec une phrase connue. Démarrage (1.71) :
 * vocabulaire fermé de 8 mots au plus, avec « écoute » et un objet ou une qualité (ou un verbe de départ suivi de « écoute »
 * : « lance l'écoute »), liste de refus prioritaire ; texte dicté ou tapé, la même fonction. « silence » est un ordre de
 * silence (refusé) SAUF juste après « en » : « écoute en silence » (phrase d'origine, 1.36) est une qualité. Aucun filtre de langue ici.
 */
final class ListenPhrase {
    /** 1.71 : longueur brute au-delà de laquelle un texte n'est jamais une phrase de démarrage (rien n'est traité). */
    static final int MAX_RAW_CHARS = 200;
    /** 1.71 : nombre de mots au plus d'une phrase de démarrage, appel retiré. */
    static final int MAX_START_WORDS = 8;
    private static final Set<String> VERBS = set("ecoute", "ecouter", "lance", "lancer", "commence", "commencer",
            "demarre", "demarrer", "listen", "listening", "start", "begin", "transcribe", "transcription");
    /** 1.71 : verbes de départ ; suivis du mot « écoute » / « listening » / « transcription », ils suffisent. */
    private static final Set<String> STARTERS = set("lance", "lancer", "commence", "commencer", "demarre", "demarrer",
            "start", "begin");
    private static final Set<String> LISTEN_NOUNS = set("ecoute", "listening", "transcription");
    /** 1.71 : « silence » n'est une qualité d'écoute que juste après « en » (« écoute en silence »), refus partout ailleurs. */
    private static final String QUIET = "silence";
    private static final String QUIET_LEAD = "en";
    private static final Set<String> LINKS = set("la", "l", "une", "cette", "notre", "ma", "mon", "de", "du", "pour", "en",
            "the", "a", "this", "our", "my", "to", "in");
    private static final Set<String> LISTEN = set("ecoute", "ecouter", "listen", "listening", "transcribe");
    private static final Set<String> OBJECTS = set("reunion", "conversation", "discussion", "silencieuse", "muette",
            "meeting", "silent", "silently", "quiet", "quietly", "mute");
    private static final Set<String> POLITE = set("s", "il", "te", "plait", "please");
    private static final Set<String> REFUSED = set("appel", "telephone", "telephonique", "musique", "radio", "podcast",
            "topo", "moi", "me", "pas", "ne", "n", "jamais", "demain", "hier", "quand", "si", "peux", "tu", "est", "quelle",
            "heure", "arrete", "stop", "fin",
            "call", "phone", "music", "briefing", "not", "don", "dont", "never", "tomorrow", "yesterday", "when", "if",
            "can", "you", "is", "what", "time", "end",
            "silence");   // 1.71 (relecture C4) : « silence » est un ordre de silence (1.66), jamais une qualité d'écoute
    private static final Set<String> STOP = set("arrete l ecoute", "arrete d ecouter", "fin de l ecoute", "stop ecoute",
            "stop listening", "stop transcription", "end listening", "end transcription", "finish listening");
    private static final Set<String> STOP_WITH_NAME = set("jarvis stop", "hey jarvis stop");
    private static final String[] CALLS = {"hey jarvis ", "jarvis "};

    private ListenPhrase() {
    }

    private static Set<String> set(String... values) {
        return new HashSet<>(Arrays.asList(values));
    }

    /** Minuscules, sans accents, tout ce qui n'est pas lettre ou chiffre devient espace, espaces réduits. */
    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String s = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        StringBuilder out = new StringBuilder();
        boolean space = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                out.append(c);
                space = false;
            } else if (!space) {
                out.append(' ');
                space = true;
            }
        }
        return out.toString().trim();
    }

    private static String withoutCall(String normalized) {
        for (String call : CALLS) {
            if (normalized.startsWith(call)) {
                return normalized.substring(call.length());
            }
        }
        return normalized;
    }

    private static boolean inVocabulary(String word) {
        return VERBS.contains(word) || LINKS.contains(word) || OBJECTS.contains(word) || POLITE.contains(word);
    }

    /** Démarrage : 8 mots au plus, tous du vocabulaire, aucun refus, « écoute » et un objet ou une qualité, ou verbe de départ + « écoute ». */
    static boolean isStart(String text) {
        if (text == null || text.length() > MAX_RAW_CHARS) {
            return false;
        }
        String phrase = withoutCall(normalize(text));
        if (phrase.isEmpty()) {
            return false;
        }
        String[] words = phrase.split(" ");
        if (words.length > MAX_START_WORDS) {
            return false;
        }
        boolean listen = false;
        boolean object = false;
        boolean starter = false;
        boolean ordered = false;   // 1.71 : verbe de départ puis « écoute »
        String previous = "";
        for (String word : words) {
            boolean quiet = QUIET.equals(word) && QUIET_LEAD.equals(previous);   // 1.71 : « en silence » seulement
            if (!quiet && (REFUSED.contains(word) || !inVocabulary(word))) {
                return false;
            }
            previous = word;
            object |= quiet;
            listen |= LISTEN.contains(word);
            object |= OBJECTS.contains(word);
            ordered |= starter && LISTEN_NOUNS.contains(word);
            starter |= STARTERS.contains(word);
        }
        return (listen && object) || ordered;
    }

    static boolean isStop(String text) {
        String n = normalize(text);
        return STOP_WITH_NAME.contains(n) || STOP.contains(withoutCall(n));
    }
}
