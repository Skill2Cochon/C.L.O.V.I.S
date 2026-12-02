package app.jarvis.pocket;

/**
 * Aiguillages du cœur (1.48, lot A), Java pur : ce que le cœur fait seul, et ce qu'il confie au client du micro
 * ({@link CoreMicClient}, le service du mot d'éveil) quand celui-ci est attaché.
 */
final class CoreRoute {
    private CoreRoute() {
    }

    /**
     * Constat C2 : le copilote parle si la voix du cœur est prête ; avec un client attaché, il attend aussi ses modèles
     * (exactement la règle d'avant, {@code WakeBus.modelsReady}). Sans client : la voix seule suffit.
     */
    static boolean serviceReady(boolean voiceReady, boolean attached, boolean clientModels) {
        return voiceReady && (!attached || clientModels);
    }

    /**
     * Constat C3 : STOP, Silence et appui long. Le crochet du service du mot d'éveil (s'il tourne) garde tout le travail,
     * comme avant ; sinon le crochet du cœur (null s'il n'y a ni l'un ni l'autre). Jamais les deux (pas de double coupure
     * ni de double /api/stop). Générique : le banc la prouve avec des crochets factices.
     */
    static <T> T hookFor(T serviceHook, T coreHook) {
        return serviceHook != null ? serviceHook : coreHook;
    }

    /**
     * Le pont doit-il (re)démarrer le cœur ? Oui tant qu'il n'y en a pas et que le service vit : un démarrage en échec est
     * retenté au prochain {@code onStartCommand} (jamais en boucle : aucun redémarrage automatique n'est ajouté).
     */
    static boolean coreStartWanted(boolean corePresent, boolean destroyed) {
        return !corePresent && !destroyed;
    }

    /**
     * Le service du mot d'éveil s'arrête : efface-t-il le réglage de l'utilisateur ? Pas quand la cause est l'absence du
     * cœur (panne du pont, pas un choix de l'auteur), comme un échec du fil audio ; oui pour les autres arrêts d'avant
     * (micro refusé, premier plan refusé, modèles indisponibles).
     */
    static boolean giveUpClearsSetting(boolean causeIsMissingCore) {
        return !causeIsMissingCore;
    }

    /** Où s'exécute la fenêtre « parle » (1.48, lot B). */
    enum Presence { CLIENT, OWN_MIC, NONE }

    /**
     * Aiguillage de la fenêtre « parle » selon le plan ({@link ParleWindowPlan}) : le fil de veille du client attaché pour
     * les modes STANDBY_* (empreinte, ou grammaire seule quand il n'y a pas d'empreinte) ; le micro court du cœur
     * ({@code ParleMic}) pour les modes OWN_MIC_*, et aussi pour un mode STANDBY_* dont le client vient de se détacher.
     */
    static Presence presenceTarget(ParleWindowPlan.Mode mode, boolean clientAttached) {
        if (mode == null || mode == ParleWindowPlan.Mode.NONE) {
            return Presence.NONE;
        }
        if (mode == ParleWindowPlan.Mode.OWN_MIC_PRINT || mode == ParleWindowPlan.Mode.OWN_MIC_GRAMMAR) {
            return Presence.OWN_MIC;
        }
        return clientAttached ? Presence.CLIENT : Presence.OWN_MIC;
    }

    /** Le micro court emploie-t-il l'empreinte « parle » (sinon grammaire seule) ? */
    static boolean ownMicUsesPrint(ParleWindowPlan.Mode mode) {
        return mode == ParleWindowPlan.Mode.OWN_MIC_PRINT || mode == ParleWindowPlan.Mode.STANDBY_PRINT;
    }
}
