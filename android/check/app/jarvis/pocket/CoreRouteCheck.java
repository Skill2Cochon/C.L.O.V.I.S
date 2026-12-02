package app.jarvis.pocket;

/** Banc PC de {@link CoreRoute} (1.48, lot A) : aiguillages du cœur avec ou sans service du mot d'éveil. */
public final class CoreRouteCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        // C2 : modelsReady du copilote.
        expect("sans client, voix prête : le copilote parle", CoreRoute.serviceReady(true, false, false));
        expect("sans client, voix pas prête : il se tait", !CoreRoute.serviceReady(false, false, true));
        expect("client attaché, modèles prêts : il parle (règle d'avant)", CoreRoute.serviceReady(true, true, true));
        expect("client attaché, modèles en chargement : il attend (règle d'avant)", !CoreRoute.serviceReady(true, true, false));
        expect("client attaché, voix arrêtée : il se tait", !CoreRoute.serviceReady(false, true, true));
        // C3 : un seul crochet sert STOP / Silence / appui long (vraie décision de WakeBus.activeHook, crochets factices).
        Object service = new Object();
        Object coreHook = new Object();
        expect("service et cœur : le crochet du service, jamais les deux", CoreRoute.hookFor(service, coreHook) == service);
        expect("cœur seul : le crochet du cœur", CoreRoute.hookFor(null, coreHook) == coreHook);
        expect("service seul : le sien", CoreRoute.hookFor(service, null) == service);
        expect("aucun : null", CoreRoute.hookFor(null, null) == null);
        // Démarrage du cœur atomique et retenté ; réglage du mot d'éveil gardé sans cœur.
        expect("pas de cœur, service vivant : (re)démarrage", CoreRoute.coreStartWanted(false, false));
        expect("cœur présent : rien", !CoreRoute.coreStartWanted(true, false));
        expect("service détruit : rien", !CoreRoute.coreStartWanted(false, true));
        expect("cœur absent : le réglage du mot d'éveil n'est pas effacé", !CoreRoute.giveUpClearsSetting(true));
        expect("autres arrêts (micro refusé...) : comme avant", CoreRoute.giveUpClearsSetting(false));
        // Lot B : fenêtre « parle ».
        ParleWindowPlan.Mode[] standby = {ParleWindowPlan.Mode.STANDBY_PRINT, ParleWindowPlan.Mode.STANDBY_GRAMMAR};
        for (ParleWindowPlan.Mode m : standby) {
            expect(m + " avec client : le fil de veille", CoreRoute.presenceTarget(m, true) == CoreRoute.Presence.CLIENT);
            expect(m + " sans client (détaché entre-temps) : micro court", CoreRoute.presenceTarget(m, false) == CoreRoute.Presence.OWN_MIC);
        }
        for (ParleWindowPlan.Mode m : new ParleWindowPlan.Mode[] {ParleWindowPlan.Mode.OWN_MIC_PRINT, ParleWindowPlan.Mode.OWN_MIC_GRAMMAR}) {
            expect(m + " : toujours le micro court, client ou non", CoreRoute.presenceTarget(m, true) == CoreRoute.Presence.OWN_MIC
                    && CoreRoute.presenceTarget(m, false) == CoreRoute.Presence.OWN_MIC);
        }
        expect("NONE : rien", CoreRoute.presenceTarget(ParleWindowPlan.Mode.NONE, true) == CoreRoute.Presence.NONE
                && CoreRoute.presenceTarget(null, false) == CoreRoute.Presence.NONE);
        expect("empreinte employée : modes PRINT seulement", CoreRoute.ownMicUsesPrint(ParleWindowPlan.Mode.OWN_MIC_PRINT)
                && CoreRoute.ownMicUsesPrint(ParleWindowPlan.Mode.STANDBY_PRINT)
                && !CoreRoute.ownMicUsesPrint(ParleWindowPlan.Mode.OWN_MIC_GRAMMAR)
                && !CoreRoute.ownMicUsesPrint(ParleWindowPlan.Mode.STANDBY_GRAMMAR));

        System.out.println(failures == 0 ? "CoreRouteCheck OK (" + cases + " cas)" : "CoreRouteCheck : " + failures + " échec(s)");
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
