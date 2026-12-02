package app.clovis.pocket;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Déclencheur des essais C1 à C5 (1.36, lot 3b), par adb :
 * {@code am broadcast -n app.clovis.pocket/.ListenProbeReceiver -a app.clovis.pocket.LISTEN_PROBE --es source <SOURCE>
 * --es mic <haut|bas|defaut> --ei seconds <1..20>}. Exporté MAIS protégé dans le manifeste par
 * {@code android:permission="android.permission.DUMP"}, comme {@link WorkSignalReceiver} : permission de niveau
 * signature / privilégié, que seuls le shell ADB et le système détiennent ; aucune appli tierce ne peut l'appeler. Les
 * extras sont validés (listes fermées, durée bornée) ; rien n'est lu ailleurs, rien n'est journalisé que des nombres.
 */
public final class ListenProbeReceiver extends BroadcastReceiver {
    static final String ACTION = "app.clovis.pocket.LISTEN_PROBE";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) {
            return;
        }
        ListenDriver driver = ListenHub.driver;
        if (driver == null) {
            Log.i("ClovisListen", "sonde : service arrêté");
            return;
        }
        driver.probe(intent.getStringExtra("source"), intent.getStringExtra("mic"),
                intent.getIntExtra("seconds", 10));
    }
}
