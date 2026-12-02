package app.jarvis.pocket;

import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Règles pures de la réponse par la notification (spec 1.17 §1) : quelle action de réponse garder, quelle clé utiliser
 * pour une tâche {@code reply}, et validation des champs reçus du serveur. Aucune dépendance Android (banc
 * {@code ReplyRulesCheck}). Rien ici ne voit le texte d'un message de tiers ; le texte dicté n'est que borné.
 */
final class ReplyRules {
    /** Au plus 8 clés par tâche (contrat). */
    static final int MAX_KEYS = 8;
    /** Texte de la réponse : 1000 caractères au plus (contrat). */
    static final int MAX_TEXT = 1000;
    private static final Pattern JOB_ID = Pattern.compile("^o[0-9]{1,9}$");
    private static final Pattern PACKAGE = Pattern.compile("^[A-Za-z0-9._]{1,100}$");
    private static final int MAX_KEY_LENGTH = 300;

    /** Description d'une action de notification, sans Android : ce que {@link #pick} doit savoir. */
    static final class Candidate {
        final int index;
        final boolean semanticReply, freeFormInput, authenticationRequired, activity;

        Candidate(int index, boolean semanticReply, boolean freeFormInput, boolean authenticationRequired,
                  boolean activity) {
            this.index = index;
            this.semanticReply = semanticReply;
            this.freeFormInput = freeFormInput;
            this.authenticationRequired = authenticationRequired;
            this.activity = activity;
        }
    }

    /** Action retenue : {@code wearable} vrai si elle vient du {@code WearableExtender}. */
    static final class Pick {
        final int index;
        final boolean wearable;

        Pick(int index, boolean wearable) {
            this.index = index;
            this.wearable = wearable;
        }
    }

    /** État d'une clé de notification connue de {@link ReplyActions}. */
    enum KeyState { UNKNOWN, NO_ACTION, USABLE }

    /** Décision pour une tâche {@code reply} : clé à utiliser (vide si aucune) et statut si rien n'est envoyé. */
    static final class Choice {
        final String key;
        final String status;

        Choice(String key, String status) {
            this.key = key;
            this.status = status;
        }

        boolean usable() {
            return !key.isEmpty();
        }
    }

    private ReplyRules() {
    }

    /** Paquet admissible : surveillé, et jamais Jarvis lui-même. */
    static boolean packageAllowed(String pkg, String ownPackage, Collection<String> watched) {
        return pkg != null && !pkg.equals(ownPackage) && watched != null && watched.contains(pkg);
    }

    /** Action utilisable : saisie libre, sans authentification, et pas une activité (rien ne s'ouvre à l'écran). */
    static boolean usable(Candidate c) {
        return c != null && c.freeFormInput && !c.authenticationRequired && !c.activity;
    }

    /**
     * Action sémantique « répondre » d'abord, sinon la première action à saisie libre ; puis les mêmes règles sur les
     * actions du {@code WearableExtender}. Toute action à authentification ou vers une activité est écartée. Null si rien.
     */
    static Pick pick(List<Candidate> actions, List<Candidate> wearable) {
        Pick found = pickIn(actions, false);
        return found != null ? found : pickIn(wearable, true);
    }

    private static Pick pickIn(List<Candidate> list, boolean wearable) {
        if (list == null) {
            return null;
        }
        for (Candidate c : list) {
            if (c != null && c.semanticReply && usable(c)) {
                return new Pick(c.index, wearable);
            }
        }
        for (Candidate c : list) {
            if (usable(c)) {
                return new Pick(c.index, wearable);
            }
        }
        return null;
    }

    /**
     * Première clé vivante dans l'ordre de préférence du serveur. Une clé à action utilisable gagne ; sinon une clé connue
     * sans action donne {@code no_action} ; aucune clé connue : {@code gone}.
     */
    static Choice choose(List<String> keys, Function<String, KeyState> state) {
        boolean known = false;
        for (int i = 0; keys != null && i < keys.size(); i++) {
            KeyState s = state.apply(keys.get(i));
            if (s == KeyState.USABLE) {
                return new Choice(keys.get(i), "sent");
            }
            known |= s == KeyState.NO_ACTION;
        }
        return new Choice("", known ? "no_action" : "gone");
    }

    static boolean validJobId(String id) {
        return id != null && JOB_ID.matcher(id).matches();
    }

    /** Champs d'une tâche {@code reply} prise : paquet, 1 à 8 clés non vides, texte non vide de 1000 caractères au plus. */
    static boolean validReply(String pkg, List<String> keys, String text) {
        if (pkg == null || !PACKAGE.matcher(pkg).matches() || keys == null || keys.isEmpty() || keys.size() > MAX_KEYS) {
            return false;
        }
        for (String key : keys) {
            if (key == null || key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
                return false;
            }
        }
        return text != null && !text.trim().isEmpty() && text.length() <= MAX_TEXT;
    }
}
