package app.clovis.pocket;

/**
 * Économiseur de batterie d'Android (1.48, L7), décisions pures. Aucun seuil propre à Clovis : on suit l'état que donne
 * {@code PowerManager.isPowerSaveMode()}. Actif : micro du mot d'éveil fermé, aucune écoute de suite, aucun rappel vocal,
 * aucune question du copilote sauf dossier {@code important}. L'app envoie l'état au serveur (POST /api/device/power).
 */
final class PowerPolicy {
    static final String REASON = "economie";

    private PowerPolicy() {
    }

    /** Le micro du mot d'éveil peut-il être ouvert ? */
    static boolean wakeMicAllowed(boolean saver) {
        return !saver;
    }

    /** Une écoute de suite (micro rouvert après une question de Clovis) est-elle permise ? */
    static boolean followUpAllowed(boolean saver) {
        return !saver;
    }

    /** Un rappel vocal (accusé de réception, relance) est-il permis ? */
    static boolean reminderAllowed(boolean saver) {
        return !saver;
    }

    /** Dossiers que la porte de présence peut poser : en économiseur, ceux de niveau `important` seulement. */
    static <T> java.util.List<T> askable(boolean saver, java.util.List<T> ready, java.util.function.Predicate<T> important) {
        if (!saver) {
            return ready;
        }
        java.util.List<T> kept = new java.util.ArrayList<>();
        for (T item : ready) {
            if (important.test(item)) {
                kept.add(item);
            }
        }
        return kept;
    }

    /** Raison de silence du copilote : « economie » sauf pour un dossier important ; null = pas de frein. */
    static String copilotReason(boolean saver, boolean importantReady) {
        return saver && !importantReady ? REASON : null;
    }

    /** Écoute muette (notes, appels) : l'économiseur ne la coupe pas de lui-même, mais aucune écoute de pièce ne démarre. */
    static boolean roomListenAllowed(boolean saver) {
        return !saver;
    }

    /** Ligne de journal (logcat ClovisCopilot) : état et statut HTTP seulement. */
    static String line(boolean saver, int status) {
        return "énergie : économiseur " + (saver ? "actif" : "inactif") + ", envoi statut " + status;
    }

    /** Corps de POST /api/device/power. */
    static String body(boolean saver) {
        return "{\"saver\":" + (saver ? "true" : "false") + "}";
    }

    /** Vrai si l'état annoncé par le serveur ({@code power_saver}) diffère du nôtre : il faut le lui redire. */
    static boolean mustResend(boolean ours, Boolean serverView) {
        return serverView == null || serverView != ours;
    }
}
