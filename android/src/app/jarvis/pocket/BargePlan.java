package app.jarvis.pocket;

import android.content.Context;
import android.util.Log;

/**
 * Décision « écouter le mot d'éveil pendant la parole ? » (1.66, cahier 6.2) : réunit l'état de l'appareil (annuleur d'écho,
 * empreinte, nom dans la phrase dite) et la décision pure {@link MicPlan#bargeIn}. Sorti de {@link WakeService} pour tenir
 * sous 2 500 lignes. Journal : une ligne par parole et par raison, classes fixes seulement.
 */
final class BargePlan {
    private static final String TAG = "JarvisWake";
    private static volatile String loggedWhy = "";

    private BargePlan() {
    }

    /**
     * @param speaking     une voix de Jarvis parle (service, page ou topo)
     * @param cardOrWindow carte d'accord, fenêtre oui/non ou fenêtre « parle » en cours
     */
    static boolean wanted(Context context, MicMode mode, MicPlan.Screen screen, MicPlan.Base base, boolean speaking,
                          boolean cardOrWindow) {
        if (!speaking) {
            BargeIn.speechOver();
            loggedWhy = "";
            return false;
        }
        boolean print = VoiceprintStore.stamp(context) != 0 && AppSettings.voiceprintMatchesName(context);
        String why = BargeIn.denial(BargeIn.nameInSpeech(), EchoCancel.active(), print, BargeIn.topoPlaying());
        if (why != null && MicPlan.wakeWord(mode, screen) && !why.equals(loggedWhy)) {
            loggedWhy = why;
            Log.i(TAG, "écoute pendant la parole : coupée (" + why + ")");
        }
        return MicPlan.bargeIn(mode, screen, base, true, WakeBus.activityMic, cardOrWindow, why == null)
                == MicPlan.Standby.WAKE_ONLY;
    }
}
