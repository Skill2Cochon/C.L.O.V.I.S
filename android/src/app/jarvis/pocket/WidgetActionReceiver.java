package app.jarvis.pocket;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/**
 * Reçoit les appuis du widget d'accueil ({@link JarvisWidget}). Non exporté. La décision est dans
 * {@link WidgetDecision} ; ici on l'exécute, par les chemins qui existent déjà. Journal {@code JarvisWake} : le nom du
 * résultat seulement.
 */
public final class WidgetActionReceiver extends BroadcastReceiver {
    private static final String TAG = "JarvisWake";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        WakeBus.ServiceHook coreHook = WakeBus.coreHook;
        WidgetDecision.Outcome outcome = WidgetDecision.decide(action, WakeBus.serviceRunning, WakeBus.modelsReady,
                WakeBus.captureActive, coreHook != null);
        WakeBus.ServiceHook hook = WakeBus.hook;
        if (outcome == WidgetDecision.Outcome.STOP_SERVICE && hook == null) {
            // service en train de s'arrêter : le cœur s'il est là, sinon l'arrêt local
            outcome = coreHook != null ? WidgetDecision.Outcome.STOP_CORE : WidgetDecision.Outcome.STOP_LOCAL;
        }
        Log.i(TAG, "widget : " + outcome);
        switch (outcome) {
            case STOP_SERVICE:
                hook.onStopRequested();
                break;
            case STOP_CORE:
                coreHook.onStopRequested();   // arrêt complet du cœur (un seul /api/stop, muet)
                break;
            case STOP_LOCAL:
                WakeBus.silenceAllVoices();
                stopServerRun(context.getApplicationContext());
                break;
            case LISTEN:
                // Comme le bouton micro de la page : d'abord se taire si Jarvis parle, puis écoute manuelle.
                if (WakeBus.anyVoiceSpeaking()) {
                    WakeBus.silenceAllVoices();
                }
                WakeBus.requestManualListen(context, RequestTrace.Source.WIDGET);
                break;
            case IGNORE:
                // Seule une demande d'écoute ignorée est une demande perdue ; une action inconnue n'en est pas une.
                if (WidgetDecision.ACTION_LISTEN.equals(action)) {
                    RequestLog.rejected(context, RequestTrace.Source.WIDGET, RequestTrace.Code.IGNORE);
                }
                break;
            default:
                break;
        }
    }

    /** Arrête la demande en cours côté serveur (service arrêté : pas de chemin vocal), sans la formule brève du « stop » vocal. */
    private void stopServerRun(Context app) {
        final String key = new PairingStore(app).key();
        if (key.isEmpty()) {
            return;
        }
        final PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                JarvisHttp.postJson("/api/stop", key, new JSONObject().put("voice", false), Config.HTTP_TIMEOUT_MS);
            } catch (IOException | JSONException e) {
                Log.w(TAG, "arrêt du widget non transmis : " + e.getClass().getSimpleName());
            } finally {
                pending.finish();
            }
        }, "jarvis-widget").start();
    }
}
