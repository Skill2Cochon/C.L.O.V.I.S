package app.jarvis.pocket;

/**
 * 1.51 : attestation du contrôle de voix portée par UNE commande vers le serveur (champ {@code voice_check} du corps de
 * {@code /api/chat} ou de {@code /api/copilot/deliver}). Pure, sans état : elle se calcule du verdict de CETTE commande et
 * voyage avec elle ; rien n'est gardé pour la suivante. Le serveur n'ouvre la lecture du topo téléphone verrouillé que pour
 * « accepte ».
 */
final class VoiceCheck {
    /** Contrôle actif, empreinte apprise, ce locuteur accepté pour cette commande. */
    static final String ACCEPTED = "accepte";
    /** Le contrôle a refusé (la commande ne part normalement pas : valeur de principe). */
    static final String REFUSED = "refuse";
    /** Pas de verdict de voix : contrôle éteint, voix pas apprise, commande trop courte, panne, passage par l'écran. */
    static final String OFF = "eteint";

    private VoiceCheck() {
    }

    static String of(CommandGate.Verdict verdict) {
        if (verdict == CommandGate.Verdict.VERIFIED) {
            return ACCEPTED;
        }
        if (verdict == CommandGate.Verdict.REJECT) {
            return REFUSED;
        }
        return OFF;   // ACCEPT par défaut, BYPASS (écran), null : jamais une attestation
    }

    /** Valeur à envoyer : toute chaîne autre que les trois connues devient « eteint » (jamais d'attestation par accident). */
    static String clean(String check) {
        return ACCEPTED.equals(check) || REFUSED.equals(check) ? check : OFF;
    }
}
