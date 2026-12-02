package app.clovis.pocket;

/** Banc PC de {@link PowerPolicy} (1.48, L7). */
public final class PowerPolicyCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        expect("économiseur actif : micro du mot d'éveil fermé", !PowerPolicy.wakeMicAllowed(true));
        expect("normal : micro permis", PowerPolicy.wakeMicAllowed(false));
        expect("actif : aucune écoute de suite", !PowerPolicy.followUpAllowed(true) && PowerPolicy.followUpAllowed(false));
        expect("actif : aucun rappel vocal", !PowerPolicy.reminderAllowed(true) && PowerPolicy.reminderAllowed(false));
        expect("actif : aucune écoute de pièce", !PowerPolicy.roomListenAllowed(true));
        expect("actif, dossier ordinaire : silence « economie »", "economie".equals(PowerPolicy.copilotReason(true, false)));
        expect("actif, dossier important : il parle", PowerPolicy.copilotReason(true, true) == null);
        expect("normal : aucun frein", PowerPolicy.copilotReason(false, false) == null);
        expect("ligne de journal", PowerPolicy.line(true, 202).equals("énergie : économiseur actif, envoi statut 202")
                && PowerPolicy.line(false, 0).equals("énergie : économiseur inactif, envoi statut 0"));
        java.util.List<String> ready = java.util.Arrays.asList("ordinaire", "important-1", "ordinaire-2", "important-2");
        java.util.function.Predicate<String> imp = x -> x.startsWith("important");
        expect("économiseur : seuls les important sont posables, ordre gardé",
                PowerPolicy.askable(true, ready, imp).equals(java.util.Arrays.asList("important-1", "important-2")));
        expect("économiseur : aucun important, rien à poser", PowerPolicy.askable(true, java.util.Arrays.asList("a", "b"), imp).isEmpty());
        expect("hors économiseur : tout est posable", PowerPolicy.askable(false, ready, imp).equals(ready));
        expect("corps du POST", PowerPolicy.body(true).equals("{\"saver\":true}") && PowerPolicy.body(false)
                .equals("{\"saver\":false}"));
        expect("serveur qui ne sait rien : renvoyer", PowerPolicy.mustResend(false, null));
        expect("serveur d'accord : rien à dire", !PowerPolicy.mustResend(true, Boolean.TRUE));
        expect("serveur en désaccord : renvoyer", PowerPolicy.mustResend(true, Boolean.FALSE));
        // Les décisions de silence passent par CopilotTrace : la raison est dans le vocabulaire fermé.
        expect("raison de trace", CopilotTrace.Silence.of("economie") == CopilotTrace.Silence.ECONOMIE);
        System.out.println(failures == 0 ? "PowerPolicyCheck OK (" + cases + " cas)"
                : "PowerPolicyCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
