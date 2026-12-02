package app.clovis.pocket;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Boutons des notifications du topo (1.51). NON exporté : seuls nos PendingIntent immuables (composant explicite) l'atteignent.
 * Les extras sont validés (date, empreinte) puis comparés au topo connu du cœur ; sans cœur (service arrêté), la
 * notification est simplement retirée.
 */
public final class TopoActionReceiver extends BroadcastReceiver {
    static final String ACTION_PAUSE = "app.clovis.pocket.TOPO_PAUSE";
    static final String ACTION_RESUME = "app.clovis.pocket.TOPO_RESUME";
    static final String ACTION_STOP = "app.clovis.pocket.TOPO_STOP";
    static final String ACTION_LISTEN = "app.clovis.pocket.TOPO_LISTEN";
    static final String EXTRA_DATE = "topo_date";
    static final String EXTRA_SHA = "topo_sha";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        ClovisCore core = CoreHub.core;
        TopoCoordinator topo = core == null ? null : core.topo();
        String date = intent == null ? null : intent.getStringExtra(EXTRA_DATE);
        String sha = intent == null ? null : intent.getStringExtra(EXTRA_SHA);
        if (action == null || topo == null || !TopoGate.validDate(date) || !TopoGate.validSha(sha)) {
            NotificationManager m = context.getSystemService(NotificationManager.class);
            if (m != null) {
                m.cancel(TopoNotifier.ID_PLAYING);
                m.cancel(TopoNotifier.ID_READY);
            }
            return;
        }
        topo.onAction(action, date, sha);
    }
}
