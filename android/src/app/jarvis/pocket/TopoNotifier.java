package app.jarvis.pocket;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Notifications du topo (1.51), canal silencieux {@code jarvis_topo} (importance basse, ni son ni vibration). Lecture :
 * titre fixe « Topo du jour », jamais un mot du topo, version publique identique, boutons Pause / Reprendre / Arrêter.
 * Proposition : « Topo du matin prêt » avec « Écouter ». Boutons : récepteur non exporté, PendingIntent immuables.
 * Appelable depuis le fil principal.
 */
final class TopoNotifier {
    static final String CHANNEL = "jarvis_topo";
    static final int ID_PLAYING = 61;
    static final int ID_READY = 62;
    static final String TITLE_PLAYING = AppLocale.t(R.string.topo_playing);
    static final String TITLE_READY = AppLocale.t(R.string.topo_ready);

    private final Context context;

    TopoNotifier(Context context) {
        this.context = context.getApplicationContext();
    }

    private void ensureChannel(NotificationManager m) {
        if (m.getNotificationChannel(CHANNEL) != null) {
            return;
        }
        NotificationChannel c = new NotificationChannel(CHANNEL, AppLocale.t(R.string.topo_channel_name), NotificationManager.IMPORTANCE_LOW);
        c.setSound(null, null);
        c.enableVibration(false);
        c.setShowBadge(false);
        c.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        m.createNotificationChannel(c);
    }

    private Notification.Builder base(NotificationManager m, String title) {
        ensureChannel(m);
        Notification pub = new Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title).build();
        return new Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title).setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(pub)
                .setOnlyAlertOnce(true).setContentIntent(ListenNotifier.openApp(context));
    }

    /** Lecture en cours ({@code paused} faux : « Pause », « Arrêter ») ou en pause (« Reprendre », « Arrêter »). */
    void playing(String date, String sha, boolean paused) {
        NotificationManager m = context.getSystemService(NotificationManager.class);
        if (m == null) {
            return;
        }
        Notification.Builder b = base(m, TITLE_PLAYING).setOngoing(!paused).setCategory(Notification.CATEGORY_TRANSPORT);
        if (paused) {
            b.addAction(guarded(new Notification.Action.Builder(null, AppLocale.t(R.string.resume),
                    action(TopoActionReceiver.ACTION_RESUME, 1, date, sha))));
        } else {
            b.addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.pause),
                    action(TopoActionReceiver.ACTION_PAUSE, 2, date, sha)).build());
        }
        b.addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.stop),
                action(TopoActionReceiver.ACTION_STOP, 3, date, sha)).build());
        m.notify(ID_PLAYING, b.build());
    }

    /** Verrouillé, « Écouter » et « Reprendre » exigent le déverrouillage (API 31+, comme les cartes de {@code WakeNotifier}) : le topo est privé. */
    private static Notification.Action guarded(Notification.Action.Builder action) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            action.setAuthenticationRequired(true);
        }
        return action.build();
    }

    void clearPlaying() {
        cancel(ID_PLAYING);
    }

    /** « Topo du matin prêt » avec « Écouter » ; une seule, remplacée si le topo change. */
    void ready(String date, String sha) {
        NotificationManager m = context.getSystemService(NotificationManager.class);
        if (m == null) {
            return;
        }
        Notification.Builder b = base(m, TITLE_READY).setAutoCancel(true);
        b.addAction(guarded(new Notification.Action.Builder(null, AppLocale.t(R.string.listen),
                action(TopoActionReceiver.ACTION_LISTEN, 4, date, sha))));
        m.notify(ID_READY, b.build());
    }

    void clearReady() {
        cancel(ID_READY);
    }

    void clearAll() {
        cancel(ID_PLAYING);
        cancel(ID_READY);
    }

    private void cancel(int id) {
        NotificationManager m = context.getSystemService(NotificationManager.class);
        if (m != null) {
            m.cancel(id);
        }
    }

    private PendingIntent action(String action, int code, String date, String sha) {
        Intent i = new Intent(action).setComponent(new ComponentName(context, TopoActionReceiver.class))
                .putExtra(TopoActionReceiver.EXTRA_DATE, date).putExtra(TopoActionReceiver.EXTRA_SHA, sha);
        return PendingIntent.getBroadcast(context, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
