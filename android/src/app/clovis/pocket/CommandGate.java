package app.clovis.pocket;

/**
 * Crochet de contrôle d'une commande vocale (1.48, contrat §L8, posé par app-coeur). Sans crochet installé,
 * {@link #run} accepte toujours : comportement de la 1.47. L'équipe « locuteur » installe plus tard une vérification
 * (une ligne dans {@code WakeService.onCreate}) ; ce fichier ne contient aucune règle de voix.
 */
final class CommandGate {
    /**
     * ACCEPT : la commande passe sans que la voix ait été jugée (contrôle éteint, voix pas apprise, commande trop courte,
     * panne). VERIFIED (1.51) : le contrôle est actif, l'empreinte est apprise et ce locuteur est accepté pour CETTE commande.
     */
    enum Verdict { ACCEPT, VERIFIED, REJECT, BYPASS }

    interface Check {
        Verdict check(short[] wakePcm, short[] commandPcm, boolean unlockedForeground);
    }

    /** Phrase dite sur un refus. */
    static final String REFUSAL_PHRASE = UiText.t("gate_refusal_phrase", "Je ne reconnais pas votre voix.");

    private static volatile Check installed;
    /** Commandes acceptées parce que la vérification a échoué (panne) : un nombre seulement, jamais un contenu. */
    private static final java.util.concurrent.atomic.AtomicInteger FAILED_OPEN = new java.util.concurrent.atomic.AtomicInteger();

    private CommandGate() {
    }

    static void install(Check check) {
        installed = check;
    }

    static Verdict run(short[] wakePcm, short[] commandPcm, boolean unlockedForeground) {
        Check check = installed;
        if (check == null) {
            return Verdict.ACCEPT;
        }
        try {
            Verdict v = check.check(wakePcm, commandPcm, unlockedForeground);
            return v == null ? Verdict.ACCEPT : v;
        } catch (RuntimeException e) {
            // Une vérification en panne ne ferme pas l'assistant : le contrôle se désactive pour cette commande.
            FAILED_OPEN.incrementAndGet();
            return Verdict.ACCEPT;
        }
    }

    /** Nombre de commandes acceptées faute de contrôle (panne de la vérification) depuis le démarrage du processus. */
    static int failedOpenCount() {
        return FAILED_OPEN.get();
    }

    /**
     * Passage « écran » du contrôle de voix (cahier L8) : accordé SEULEMENT au bouton micro, app devant et téléphone
     * déverrouillé. Mot d'éveil, écoute de suite, fenêtre oui/non : jamais.
     */
    static boolean screenBypass(boolean manualButton, boolean appForeground, boolean phoneLocked) {
        return manualButton && appForeground && !phoneLocked;
    }

    /** Vrai si la commande peut partir (accord, ou passage par l'écran déverrouillé). */
    static boolean passes(Verdict v) {
        return v != Verdict.REJECT;
    }
}
