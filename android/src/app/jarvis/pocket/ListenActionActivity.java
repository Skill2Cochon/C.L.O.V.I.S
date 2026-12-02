package app.jarvis.pocket;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * « Accepter » de la notification de fin d'écoute (1.36, lot 3b). Transparente, NON exportée, lancée seulement par un
 * PendingIntent immuable : une activité sur l'écran verrouillé exige le déverrouillage, donc l'acceptation ne se fait
 * jamais téléphone verrouillé (même effet que l'authentification exigée du cahier, sans API au-dessus de 30). La
 * décision part au serveur, puis l'action préremplie est lancée DEPUIS cette activité (visible : Android l'autorise).
 */
public final class ListenActionActivity extends Activity {
    private static final String TAG = "JarvisListen";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent in = getIntent();
        ListenDriver driver = ListenHub.driver;
        String session = in == null ? null : in.getStringExtra(ListenActionReceiver.EXTRA_SESSION);
        int index = in == null ? -1 : in.getIntExtra(ListenActionReceiver.EXTRA_INDEX, -1);
        NotificationManager m = getSystemService(NotificationManager.class);
        if (m != null) {
            m.cancel(ListenNotifier.ID_RESULT);
        }
        if (driver == null || session == null) {
            finish();
            return;
        }
        driver.decide(session, index, true, outcome -> {
            ListenHub.grants.take(session, index);   // lancée ici même : la page ne peut pas la relancer
            runOnUiThread(() -> finishWith(outcome));
        });
    }

    private void finishWith(ListenDecider.Outcome outcome) {
        if (outcome.action != null) {
            String cause = ListenActions.run(this, outcome.action);
            if (cause != null) {
                ListenHub.toPage("onListenDecided", "{\"ok\":false}");
                Log.i(TAG, "action non lancée");
            }
        }
        finish();
    }
}
