package app.jarvis.pocket;

/**
 * Banc d'essai PC (hors APK) de la décision du widget d'accueil (1.32) : quel bouton fait quoi selon l'état du service.
 * usage : WidgetDecisionCheck
 */
public final class WidgetDecisionCheck {
    private static int failures;

    public static void main(String[] args) {
        silence();
        listen();
        unknown();
        contract();
        System.out.println(failures == 0 ? "WidgetDecisionCheck OK" : "WidgetDecisionCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static WidgetDecision.Outcome decide(String action, boolean running, boolean ready, boolean capture) {
        return WidgetDecision.decide(action, running, ready, capture);
    }

    private static void silence() {
        String a = WidgetDecision.ACTION_SILENCE;
        expect("Silence, service en marche -> arrêt par le service (comme « Jarvis, stop »)",
                decide(a, true, true, false) == WidgetDecision.Outcome.STOP_SERVICE);
        expect("Silence, service en marche, modèles pas prêts -> arrêt par le service",
                decide(a, true, false, false) == WidgetDecision.Outcome.STOP_SERVICE);
        expect("Silence, service en marche, capture ouverte -> arrêt par le service",
                decide(a, true, true, true) == WidgetDecision.Outcome.STOP_SERVICE);
        expect("Silence, service arrêté -> arrêt local (voix du processus + serveur)",
                decide(a, false, false, false) == WidgetDecision.Outcome.STOP_LOCAL);
        expect("Silence ne dépend jamais des modèles ni de la capture quand le service est arrêté",
                decide(a, false, true, true) == WidgetDecision.Outcome.STOP_LOCAL);
        // 1.48, reprise 2 : service arrêté, cœur présent = arrêt complet par le cœur.
        expect("Silence, service arrêté, cœur présent -> arrêt complet par le cœur",
                WidgetDecision.decide(a, false, false, false, true) == WidgetDecision.Outcome.STOP_CORE);
        expect("Silence, service en marche, cœur présent -> toujours le service",
                WidgetDecision.decide(a, true, true, false, true) == WidgetDecision.Outcome.STOP_SERVICE);
        expect("Silence, ni service ni cœur -> arrêt local",
                WidgetDecision.decide(a, false, false, false, false) == WidgetDecision.Outcome.STOP_LOCAL);
        expect("Parler, service arrêté, cœur présent -> rien",
                WidgetDecision.decide(WidgetDecision.ACTION_LISTEN, false, true, false, true) == WidgetDecision.Outcome.IGNORE);
    }

    private static void listen() {
        String a = WidgetDecision.ACTION_LISTEN;
        expect("Parler, service prêt -> écoute manuelle", decide(a, true, true, false) == WidgetDecision.Outcome.LISTEN);
        expect("Parler, service arrêté -> rien (jamais un micro ouvert d'ici)",
                decide(a, false, true, false) == WidgetDecision.Outcome.IGNORE);
        expect("Parler, service arrêté, modèles marqués prêts par erreur -> rien",
                decide(a, false, true, true) == WidgetDecision.Outcome.IGNORE);
        expect("Parler, modèles pas chargés -> rien", decide(a, true, false, false) == WidgetDecision.Outcome.IGNORE);
        expect("Parler, capture déjà ouverte -> rien", decide(a, true, true, true) == WidgetDecision.Outcome.IGNORE);
    }

    private static void unknown() {
        for (String bad : new String[] {null, "", "app.jarvis.pocket.WIDGET_STOP", "android.intent.action.BOOT_COMPLETED",
                "app.jarvis.pocket.widget_silence", " app.jarvis.pocket.WIDGET_LISTEN"}) {
            expect("action inconnue ignorée : « " + bad + " »",
                    decide(bad, true, true, false) == WidgetDecision.Outcome.IGNORE);
        }
    }

    /** Les noms d'action sont figés : un changement doit être voulu. */
    private static void contract() {
        expect("actions du contrat", "app.jarvis.pocket.WIDGET_SILENCE".equals(WidgetDecision.ACTION_SILENCE)
                && "app.jarvis.pocket.WIDGET_LISTEN".equals(WidgetDecision.ACTION_LISTEN));
    }
}
