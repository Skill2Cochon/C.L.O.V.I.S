package app.jarvis.pocket;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Patience de fin de phrase (1.28) : silence qui clôt une commande ou une écoute de suite. Classe pure (aucune dépendance
 * Android), testée par {@code PhraseEndCheck}.
 *
 * Base selon le réglage (courte 900, normale 1 100, longue 1 600 ms) ; retour aux 2 500 ms de la 1.27 dès qu'un indice dit
 * « inachevé » (début de parole trop court : moins de 480 ms de parole comptée depuis la 1.29 ; aucune source de texte :
 * lecture impossible ou moteur sans Vosk ; un texte lu mais vide garde la base ; dernier mot en suspens). La pause ne
 * descend jamais sous la base et ne dépasse jamais {@link #HOLD_MS} : jamais plus lent que la 1.27.
 * 1.29 : quand la voix comptée est faible (moins de {@link #WORDS_RESTART_MAX_VOICED_MS}), un texte de Vosk qui a GRANDI
 * pendant la pause relance l'attente (au plus {@link #WORDS_RESTARTS_MAX} fois), sans jamais dépasser {@link #HOLD_MS}
 * de silence depuis le dernier bloc de voix (règle {@link #RULE_CAP}). Aucun texte entendu n'est journalisé.
 */
final class PhraseEnd {
    enum Patience {
        COURTE("courte", 900), NORMALE("normale", 1100), LONGUE("longue", 1600);

        final String setting;
        final long baseMs;

        Patience(String setting, long baseMs) {
            this.setting = setting;
            this.baseMs = baseMs;
        }

        /** Valeur exacte du réglage ; null si inconnue ou null. */
        static Patience fromSetting(String value) {
            if (value == null) {
                return null;
            }
            for (Patience p : values()) {
                if (p.setting.equals(value)) {
                    return p;
                }
            }
            return null;
        }
    }

    static final Patience DEFAULT = Patience.NORMALE;
    /** Pause de la 1.27, la seule éprouvée sur la voix de l'utilisateur (égale à {@code CommandCapture.COMMAND_SILENCE_MS}). */
    static final long HOLD_MS = 2500;
    static final long MIN_VOICED_MS = 480;
    static final long SLOW_PAUSE_MS = 600;
    static final long SLOW_MARGIN_MS = 500;
    static final long LONG_SPAN_MS = 6000;
    static final long LONG_SPAN_PAUSE_MS = 1500;
    static final String RULE_BASE = "base", RULE_START = "debut", RULE_NO_TEXT = "sans_texte",
            RULE_SUSPENDED = "suspens", RULE_LONG = "longue", RULE_SLOW = "lent", RULE_FIXED = "fixe";
    static final long WORDS_SNAPSHOT_MS = 400;          // lecture du texte de Vosk 400 ms après la dernière parole
    static final int WORDS_RESTARTS_MAX = 2;
    static final long WORDS_RESTART_MAX_VOICED_MS = 960; // au-delà, voix nette : jamais de relance par les mots
    static final String RULE_CAP = "plafond";           // fin imposée : 2 500 ms de silence depuis le dernier bloc de voix

    /** Mots après lesquels une phrase est presque toujours inachevée (pronoms exclus exprès). */
    private static final Set<String> SUSPENDED = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "et", "ou", "mais", "donc", "car", "puis", "si", "que", "qu'", "quand", "lorsque", "comme", "parce",
            "de", "d'", "du", "des", "à", "au", "aux", "pour", "par", "avec", "sans", "dans", "sur", "sous", "chez",
            "vers", "en", "entre", "jusqu'", "le", "la", "les", "l'", "un", "une", "mon", "ma", "mes", "ton", "ta",
            "tes", "son", "sa", "ses", "notre", "votre", "nos", "vos", "leur", "leurs", "ce", "cet", "cette", "ces",
            "euh", "heu", "hum", "hmm", "mmh", "ben", "bah")));

    private PhraseEnd() {
    }

    /** Décision immuable : seuil et étiquette. toString() = "<pauseMs> <rule>". */
    static final class Choice {
        final long pauseMs;
        final String rule;

        Choice(long pauseMs, String rule) {
            this.pauseMs = pauseMs;
            this.rule = rule;
        }

        @Override
        public String toString() {
            return pauseMs + " " + rule;
        }
    }

    /** lastWord : mot normalisé ; "" = source présente mais rien ; null = aucune source. patience null = DEFAULT. */
    static Choice choose(Patience patience, long voicedMs, long spanMs, long longestPauseMs, String lastWord) {
        Patience p = patience == null ? DEFAULT : patience;
        if (voicedMs < MIN_VOICED_MS) {
            return new Choice(HOLD_MS, RULE_START);
        }
        if (lastWord == null) {
            return new Choice(HOLD_MS, RULE_NO_TEXT);
        }
        if (suspends(lastWord)) {
            return new Choice(HOLD_MS, RULE_SUSPENDED);
        }
        long pause = p.baseMs;
        String rule = RULE_BASE;
        if (spanMs >= LONG_SPAN_MS && LONG_SPAN_PAUSE_MS > pause) {
            pause = LONG_SPAN_PAUSE_MS;
            rule = RULE_LONG;
        }
        if (longestPauseMs >= SLOW_PAUSE_MS) {
            long slow = Math.min(HOLD_MS, longestPauseMs + SLOW_MARGIN_MS);
            if (slow > pause) {
                pause = slow;
                rule = RULE_SLOW;
            }
        }
        return new Choice(pause, rule);
    }

    /** Pause fixe (fenêtre oui/non). */
    static Choice fixed(long silenceMs) {
        return new Choice(silenceMs, RULE_FIXED);
    }

    /** Vrai seulement si le texte a GRANDI : après trim, atDecision commence par atSnapshot et il est plus long. null d'un côté = faux. */
    static boolean wordsGrew(String atSnapshot, String atDecision) {
        if (atSnapshot == null || atDecision == null) {
            return false;
        }
        String before = atSnapshot.trim();
        String after = atDecision.trim();
        return after.length() > before.length() && after.startsWith(before);
    }

    /** Classe du texte lu au silence, pour le journal : absent (null), vide, présent. Jamais le texte. */
    static String tailClass(String raw) {
        if (raw == null) {
            return "absent";
        }
        return raw.trim().isEmpty() ? "vide" : "présent";
    }

    /** Vrai si le mot laisse la phrase en suspens ; null ou "" : faux. */
    static boolean suspends(String word) {
        return word != null && !word.isEmpty() && SUSPENDED.contains(word);
    }

    /** Dernier mot normalisé du texte ; null si aucune source, "" si aucun mot. */
    static String lastWord(String text) {
        if (text == null) {
            return null;
        }
        String[] tokens = text.trim().split("\\s+");
        String token = tokens.length == 0 ? "" : tokens[tokens.length - 1];
        token = token.toLowerCase(Locale.ROOT).replace('’', '\'');
        int dash = token.lastIndexOf('-');
        if (dash >= 0) {
            token = token.substring(dash + 1);
        }
        int start = 0;
        int end = token.length();
        while (start < end && !kept(token.charAt(start))) {
            start++;
        }
        while (end > start && !kept(token.charAt(end - 1))) {
            end--;
        }
        return token.substring(start, end);
    }

    private static boolean kept(char c) {
        return Character.isLetterOrDigit(c) || c == '\'';
    }

    /** Fragment de la ligne « fin ». choice null = fin sans silence ; patience null = capture fixe. Nombres et étiquettes. */
    static String logPart(Choice choice, long measuredPauseMs, Patience patience, long longestPauseMs,
            long voicedMs, int reads, long slowestReadMs) {
        StringBuilder out = new StringBuilder("pause de fin ");
        if (choice == null) {
            out.append("- (règle aucune");
        } else {
            out.append(String.format(Locale.ROOT, "%d ms (seuil %d, règle %s", measuredPauseMs, choice.pauseMs,
                    choice.rule));
        }
        if (patience != null) {
            out.append(", patience ").append(patience.setting);
        }
        out.append(String.format(Locale.ROOT, "), pause interne max %d ms, parole %d ms, texte lu %d fois, %d ms au plus",
                longestPauseMs, voicedMs, reads, slowestReadMs));
        return out.toString();
    }

    /** Comme la version à 7 arguments (1.29), suivie des relances par les mots, de la classe du texte et de l'étendue. */
    static String logPart(Choice choice, long measuredPauseMs, Patience patience, long longestPauseMs,
            long voicedMs, int reads, long slowestReadMs, int restarts, String tailClass, long spanMs) {
        return logPart(choice, measuredPauseMs, patience, longestPauseMs, voicedMs, reads, slowestReadMs)
                + ", mots en pause " + restarts + " fois, texte au silence " + tailClass + ", étendue " + spanMs + " ms";
    }

    /** Suivi d'une capture : état mutable mais pur (le temps est passé en paramètre). Un seul fil. */
    static final class Tracker {
        private final Patience patience;
        private final long chunkMs;
        private boolean speech;
        private boolean voiced;
        private long lastSpeechMs;
        private long firstVoicedMs;
        private long lastVoicedMs;
        private long voicedMs;
        private long longestPauseMs;
        private Choice choice;
        /** 1.29 : texte de Vosk lu WORDS_SNAPSHOT_MS après la dernière parole (jamais journalisé). */
        private String snapshot;
        private boolean snapshotTaken;
        private int restarts;

        Tracker(Patience patience, long chunkMs) {
            this.patience = patience == null ? DEFAULT : patience;
            this.chunkMs = chunkMs;
        }

        /** Bloc parlé au niveau sonore finissant à elapsedMs. */
        void onVoiced(long elapsedMs) {
            if (voiced) {
                long gap = elapsedMs - chunkMs - lastVoicedMs;
                if (gap > longestPauseMs) {
                    longestPauseMs = gap;
                }
            } else {
                firstVoicedMs = elapsedMs;
                voiced = true;
            }
            lastVoicedMs = elapsedMs;
            voicedMs += chunkMs;
            lastSpeechMs = elapsedMs;
            speech = true;
            choice = null;
            snapshot = null;
            snapshotTaken = false;
        }

        /** Parole posée par les mots (1.27 bis), sans bloc parlé. */
        void onWords(long elapsedMs) {
            speech = true;
            lastSpeechMs = elapsedMs;
            choice = null;
        }

        boolean speech() {
            return speech;
        }

        long lastSpeechMs() {
            return lastSpeechMs;
        }

        /** speech && aucune décision dans la pause en cours && elapsedMs - lastSpeechMs >= base. */
        boolean needsDecision(long elapsedMs) {
            return speech && choice == null && elapsedMs - lastSpeechMs >= patience.baseMs;
        }

        void decide(String lastWord) {
            choice = choose(patience, voicedMs, spanMs(), longestPauseMs, lastWord);
        }

        /** Vrai quand il faut lire le texte de Vosk une fois dans la pause en cours, avant la décision (1.29). */
        boolean needsSnapshot(long elapsedMs) {
            return voiced && choice == null && !snapshotTaken && voicedMs < WORDS_RESTART_MAX_VOICED_MS
                    && restarts < WORDS_RESTARTS_MAX && elapsedMs - lastSpeechMs >= WORDS_SNAPSHOT_MS;
        }

        void takeSnapshot(String raw) {
            snapshot = raw;
            snapshotTaken = true;
        }

        /**
         * Relance l'attente si le texte a grandi depuis l'instantané, voix comptée faible, moins de HOLD_MS depuis le
         * dernier bloc de voix et moins de WORDS_RESTARTS_MAX relances. voicedMs n'est pas changé. Sinon rien ne change.
         */
        boolean restartOnWords(long elapsedMs, String raw) {
            if (!(voiced && snapshotTaken && restarts < WORDS_RESTARTS_MAX && voicedMs < WORDS_RESTART_MAX_VOICED_MS
                    && elapsedMs - lastVoicedMs < HOLD_MS && wordsGrew(snapshot, raw))) {
                return false;
            }
            lastSpeechMs = elapsedMs;
            choice = null;
            restarts++;
            snapshot = null;
            snapshotTaken = false;
            return true;
        }

        /** Après une relance : fin imposée dès HOLD_MS de silence depuis le dernier bloc de voix. */
        boolean capped(long elapsedMs) {
            return restarts > 0 && voiced && elapsedMs - lastVoicedMs >= HOLD_MS;
        }

        /** (choice != null && elapsedMs - lastSpeechMs >= choice.pauseMs) || capped(elapsedMs). */
        boolean ended(long elapsedMs) {
            return (choice != null && elapsedMs - lastSpeechMs >= choice.pauseMs) || capped(elapsedMs);
        }

        /** Décision qui a clos la capture : la règle plafond si c'est elle qui a fini la pause, sinon choice. */
        Choice endChoice(long elapsedMs) {
            if (capped(elapsedMs) && (choice == null || elapsedMs - lastSpeechMs < choice.pauseMs)) {
                return new Choice(HOLD_MS, RULE_CAP);
            }
            return choice;
        }

        int restarts() {
            return restarts;
        }

        /** Null tant que non décidé dans la pause en cours. */
        Choice choice() {
            return choice;
        }

        Patience patience() {
            return patience;
        }

        long voicedMs() {
            return voicedMs;
        }

        long spanMs() {
            return voiced ? lastVoicedMs - firstVoicedMs + chunkMs : 0;
        }

        long longestPauseMs() {
            return longestPauseMs;
        }
    }
}
