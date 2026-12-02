package app.clovis.pocket;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Boutons des notifications de l'écoute muette (1.36, lot 3b). NON exporté : seuls nos PendingIntent immuables
 * (composant explicite) l'atteignent. Aucun extra n'est cru sans contrôle : la séance doit être celle du résultat gardé en
 * mémoire. Arrêter, tout effacer, répondre à « Écouter cet appel ? », ignorer une proposition. Sans pilote (service
 * arrêté) il n'y a rien à faire : la notification est simplement retirée.
 */
public final class ListenActionReceiver extends BroadcastReceiver {
    static final String ACTION_STOP = "app.clovis.pocket.LISTEN_STOP";
    static final String ACTION_ABORT = "app.clovis.pocket.LISTEN_ABORT";
    static final String ACTION_OFFER_YES = "app.clovis.pocket.LISTEN_OFFER_YES";
    static final String ACTION_OFFER_NO = "app.clovis.pocket.LISTEN_OFFER_NO";
    static final String ACTION_IGNORE = "app.clovis.pocket.LISTEN_IGNORE";
    static final String ACTION_IGNORE_ALL = "app.clovis.pocket.LISTEN_IGNORE_ALL";
    static final String EXTRA_SESSION = "listen_session";
    static final String EXTRA_INDEX = "listen_index";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        ListenDriver driver = ListenHub.driver;
        if (action == null || driver == null) {
            cancel(context, ListenNotifier.ID_OFFER);
            return;
        }
        switch (action) {
            case ACTION_STOP:
                driver.stop();
                break;
            case ACTION_ABORT:
                driver.abort();
                break;
            case ACTION_OFFER_YES:
                cancel(context, ListenNotifier.ID_OFFER);
                driver.confirmOffer();
                break;
            case ACTION_OFFER_NO:
                cancel(context, ListenNotifier.ID_OFFER);
                driver.declineOffer();
                break;
            case ACTION_IGNORE:
                cancel(context, ListenNotifier.ID_RESULT);
                driver.ignore(intent.getStringExtra(EXTRA_SESSION), 0);
                break;
            case ACTION_IGNORE_ALL:
                cancel(context, ListenNotifier.ID_RESULT);
                driver.ignoreAll(intent.getStringExtra(EXTRA_SESSION));
                break;
            default:
                break;
        }
    }

    private static void cancel(Context context, int id) {
        NotificationManager m = context.getSystemService(NotificationManager.class);
        if (m != null) {
            m.cancel(id);
        }
    }
}
