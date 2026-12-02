package app.clovis.pocket;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 1.33 : décision pure sur l'audio d'une commande captée juste après le mot d'éveil, quand un dossier du copilote attend
 * et qu'une question a été posée : la grammaire fermée de {@link PresenceVerifier} (« parle », nom, leurres, {@code [unk]})
 * a-t-elle entendu « parle » seul ? Sert quand la dictée libre rend un mot proche (un prénom en « pa… ») : la règle stricte
 * « le texte est exactement parle » reste celle du serveur et de {@link PresenceGate#isParleCommand}.
 *
 * Limite de la grammaire fermée (banc du 19/11) : elle avale le mot qui précède « parle » (« ne parle », « on parle », « je
 * parle », « Jarvis, ne parle » donnent tous [parle] ou [[unk], parle]). {@link #accepts} seul ne suffit donc pas à
 * remplacer le texte de la dictée : {@link #replaces} limite le remplacement au cas visé, un texte vide ou d'un seul mot.
 */
final class CommandParle {
    private CommandParle() {
    }

    /**
     * Vrai seulement si les mots reconnus sont exactement {@code [parle]}, précédé d'au plus un seul mot de tête : le nom de
     * l'assistant (« jarvis », ou les mots du nom libre) ou un {@code [unk]} (fin de « Jarvis » et bip dans l'audio). Pas de
     * mot après « parle », pas de leurre, pas de second « parle ». La confiance de « parle » doit être au moins
     * {@link PresenceDecision#MIN_CONFIDENCE} ; une confiance absente ou NaN refuse. Celle du mot de tête n'est pas lue.
     */
    static boolean accepts(List<String> words, List<Double> confs, WakeName name) {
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
        int lead = leadLength(heard, name);
        if (lead < 0 || heard.size() != lead + 1 || !PresenceDecision.WORD.equals(heard.get(lead))) {
            return false;
        }
        double confidence = heardConf.get(lead);
        return !Double.isNaN(confidence) && confidence >= PresenceDecision.MIN_CONFIDENCE;
    }

    /**
     * Vrai si le texte de la dictée libre peut être remplacé par « parle » une fois la grammaire fermée satisfaite : texte
     * vide, ou d'un seul mot après retrait du nom d'éveil et de « hey » ({@link WakePhrase#commandOf}). Un texte de deux
     * mots ou plus (« ne parle », « on parle », « parle plus fort ») est une vraie phrase : il est gardé tel quel, même si
     * la grammaire a entendu « parle ». Le cas visé : la dictée d'un mot court dit bas rend un autre mot (un prénom en « pa… »).
     */
    static boolean replaces(String dictated) {
        if (dictated == null) {
            return true;
        }
        String command = WakePhrase.commandOf(dictated).trim();
        return command.isEmpty() || command.split("\\s+").length < 2;
    }

    /**
     * Raison pour laquelle la vérification de « parle » n'a pas lieu pour cette commande, ou null si elle doit avoir lieu.
     * Ordre fixe : commande manuelle (bouton micro, jamais journalisée), audio trop long (la capture a dépassé
     * {@link CommandCapture#PARLE_MAX_SAMPLES}), audio vide, vérificateur absent, réponse non attendue. Pur : sert à
     * {@code WakeService.checkParle} et au banc.
     */
    static String skipReason(boolean manual, short[] audio, boolean verifierOpen, boolean expected) {
        return skipReason(manual, true, audio, verifierOpen, expected);
    }

    /**
     * 1.42 : même décision, avec le mot d'éveil actif ou non. Sans mot d'éveil (« à la demande »), le geste au micro EST
     * le chemin normal : une capture manuelle ne saute plus. {@code expected} y vaut « un dossier prêt existe » (calculé par
     * l'appelant), faute de question posée ; sans dossier, « non attendu » saute encore la vérification. Avec le mot
     * d'éveil actif : exactement l'ordre et les raisons de la 1.41.
     */
    static String skipReason(boolean manual, boolean wakeWordActive, short[] audio, boolean verifierOpen,
                             boolean expected) {
        if (manual && wakeWordActive) {
            return "manuel";
        }
        if (audio == null) {
            return "audio trop long";
        }
        if (audio.length == 0) {
            return "audio vide";
        }
        if (!verifierOpen) {
            return "vérificateur absent";
        }
        return expected ? null : "non attendu";
    }

    /** Nombre de mots de tête tolérés (0, 1 ou les mots du nom), ou -1 si la tête n'est pas permise. */
    private static int leadLength(List<String> heard, WakeName name) {
        if (heard.isEmpty() || PresenceDecision.WORD.equals(heard.get(0))) {
            return 0;
        }
        if (VerdictGrammar.UNKNOWN.equals(heard.get(0))) {
            return 1;
        }
        List<String> nameWords = name == null || name.isDefault
                ? java.util.Collections.singletonList(WakeDecision.WAKE_WORD) : name.words;
        if (nameWords.size() < heard.size() && heard.subList(0, nameWords.size()).equals(nameWords)) {
            return nameWords.size();
        }
        return -1;
    }
}
