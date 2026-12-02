package app.jarvis.pocket;

import android.util.Log;

/**
 * Ordre de silence reconnu dans l'app (1.66, cahier § 2 et 7.3) : arrêt complet MUET ({@link CoreRuns#stopEverything}),
 * ligne de journal sans le texte entendu, trace et compteur (nombres seulement). Sorti de {@link WakeService} pour tenir
 * sous 2 500 lignes.
 */
final class SilenceRoute {
    private static final String TAG = "JarvisWake";

    private SilenceRoute() {
    }

    /** Situation écrite au journal : réveil, suite, bouton, carte (une carte attend) ou demande (une exécution tourne). */
    static String situation(WakeService.CaptureKind kind, boolean cardPending, boolean running) {
        if (cardPending) {
            return "carte";
        }
        if (running) {
            return "demande";
        }
        switch (kind) {
            case FOLLOW_UP:
                return "suite";
            case MANUAL:
                return "bouton";
            default:
                return "reveil";
        }
    }

    /** Commande dite (mot d'éveil, écoute de suite ou bouton) : fil principal. */
    static void obey(JarvisCore core, String traceId, WakeService.CaptureKind kind, boolean cardPending) {
        RequestLog.end(traceId, RequestTrace.Code.ORDRE_SILENCE);
        Log.i(TAG, "silence : ordre reconnu (situation " + situation(kind, cardPending, core.bridge().serverBusy())
                + ", source app)");
        WakeStatsBook.onSilence();
        // Comme dispatch : « Hey Jarvis, silence » est la commande du réveil, pas un geste suspect (non compté douteux).
        core.runs().stopEverything(kind != WakeService.CaptureKind.COMMAND);
    }

    /** Fenêtre oui / non d'une carte : le serveur refuse la carte par /api/stop (jamais un « non » qui ferait parler). */
    static void obeyInReply(JarvisCore core) {
        Log.i(TAG, "silence : ordre reconnu dans la fenêtre oui/non (source app)");
        WakeStatsBook.onSilence();
        core.runs().stopEverything(false);   // la fenêtre oui/non n'est pas un réveil : rien à mesurer
    }
}
