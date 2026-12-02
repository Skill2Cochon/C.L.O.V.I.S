package app.jarvis.pocket;

/**
 * 1.61 (D1) : preuves PURES qu'un lancement (alarme, guidage, recherche musicale) a vraiment abouti, pour ne plus dire
 * « fait » sur un simple {@code startActivity}. Deux valeurs seulement : {@code oui} (preuve vue) ou {@code inconnu}
 * (jamais « non » : une autre alarme plus proche masque la nouvelle, une fenêtre peut s'ouvrir après le délai). Le
 * minuteur n'est jamais confirmable. Aucune dépendance Android, aucun contenu : l'heure demandée et le lieu ne sont
 * jamais écrits ici. Banc : {@code LaunchProofCheck}.
 */
final class LaunchProof {
    /** Intervalle de relecture, puis attente maximale (l'ensemble reste sous le délai de 15 s du client). */
    static final long POLL_MS = 250L;
    static final long MAX_WAIT_MS = 2_000L;

    static final String YES = "oui";
    static final String UNKNOWN = "inconnu";

    private LaunchProof() {
    }

    /**
     * Prochaine alarme du téléphone ({@code AlarmManager.getNextAlarmClock}) : {@code oui} si elle existe
     * ({@code nextTriggerMs > 0}) et que son heure et sa minute LOCALES valent la demande, sinon {@code inconnu}.
     * {@code offsetMin} = décalage du téléphone à l'heure de déclenchement, en minutes.
     */
    static String alarm(long nextTriggerMs, int offsetMin, int hour, int minute) {
        if (nextTriggerMs <= 0) {
            return UNKNOWN;
        }
        long localMinutes = Math.floorDiv(nextTriggerMs + offsetMin * 60_000L, 60_000L);
        int minuteOfDay = (int) Math.floorMod(localMinutes, 1_440L);
        return minuteOfDay == hour * 60 + minute ? YES : UNKNOWN;
    }

    /**
     * Dernière fenêtre vue par l'accessibilité : {@code oui} si c'est le paquet visé (non vide) ET qu'elle est apparue
     * après le lancement ({@code seenAtMs >= launchedAtMs}, même horloge monotone), sinon {@code inconnu}.
     */
    static String window(String seenPackage, long seenAtMs, String expected, long launchedAtMs) {
        if (seenPackage == null || expected == null || expected.isEmpty() || !expected.equals(seenPackage)) {
            return UNKNOWN;
        }
        return seenAtMs >= launchedAtMs ? YES : UNKNOWN;
    }

    /** Un minuteur n'est jamais confirmable (aucune lecture sûre de l'Horloge). */
    static String timer() {
        return UNKNOWN;
    }
}
