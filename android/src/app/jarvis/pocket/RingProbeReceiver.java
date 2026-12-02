package app.jarvis.pocket;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Calibrage du rond et du contour (1.36, lot 4), par adb :
 * {@code am broadcast -n app.jarvis.pocket/.RingProbeReceiver -a app.jarvis.pocket.LISTEN_RING_PROBE --es mode ring
 * --ei dx 0 --ei dy 0 --ei size 6 --ei seconds 8} ({@code mode} : ring, dot ou pill). Exporté MAIS protégé dans le
 * manifeste par {@code android:permission="android.permission.DUMP"}, comme {@link ListenProbeReceiver} : seuls le shell
 * adb et le système la détiennent. Montre la forme seule avec des textes fixes ; n'ouvre jamais le micro, n'appelle aucune
 * route, n'enregistre rien (les décalages se recopient à la main dans {@link ListenTuning}). Hors bornes : valeur par
 * défaut. Refusée si l'écoute est éteinte, sans accessibilité ou si une fenêtre d'appel est déjà montrée.
 */
public final class RingProbeReceiver extends BroadcastReceiver {
    static final String ACTION = "app.jarvis.pocket.LISTEN_RING_PROBE";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) {
            return;
        }
        ListenCalls calls = ListenHub.calls;
        if (calls == null) {
            Log.i("JarvisListen", "forme d'essai : service arrêté");
            return;
        }
        String mode = intent.getStringExtra("mode");
        mode = "dot".equals(mode) || "pill".equals(mode) ? mode : "ring";
        RingPlacement.Input in = new RingPlacement.Input();
        if (intent.hasExtra("dx")) {
            float dx = RingPlacement.offsetDp(intent.getIntExtra("dx", 0), in.dxPortraitDp);
            in.dxPortraitDp = dx;
            in.dxLandscapeDp = dx;
        }
        if (intent.hasExtra("dy")) {
            in.dyDp = RingPlacement.offsetDp(intent.getIntExtra("dy", 0), in.dyDp);
            in.pillDyDp = in.dyDp;
        }
        in.dotDiameterDp = RingPlacement.sizeDp(intent.getIntExtra("size", 0), ListenTuning.DOT_DIAMETER_DP);
        calls.probe(mode, in, RingPlacement.seconds(intent.getIntExtra("seconds", 0)));
    }
}
