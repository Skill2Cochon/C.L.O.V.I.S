package app.clovis.pocket;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/**
 * Notification active et icône barre d'état quand Clovis travaille ou contrôle l'écran (2.15).
 * Groupe isolé {@code clovis_control_solo} et vue personnalisée directe : le bouton Stop est cliquable
 * immédiatement sur le premier glissement vers le bas, sans aucun chevron imbriqué.
 */
final class ControlNotifier {
    static final int ID_CONTROL = 58;
    private static final String CHANNEL = "clovis_control_active";
    private static final String GROUP = "clovis_control_solo";
    private static final int REQUEST_OPEN = 11;
    private static final int REQUEST_STOP = 12;

    private static boolean shown;
    private static String lastTitle = "";
    private static String lastSub = "";

    private ControlNotifier() {
    }

    private static void ensureChannel(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL, AppLocale.t(R.string.control_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.enableLights(false);
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    static synchronized void show(Context context, boolean screenControl, String tool) {
        Context app = context.getApplicationContext();
        String title = screenControl
                ? AppLocale.t(R.string.control_notif_screen_title)
                : AppLocale.t(R.string.control_notif_work_title);
        String sub = toolLabel(tool);
        if (shown && title.equals(lastTitle) && sub.equals(lastSub)) {
            return;
        }
        NotificationManager manager = app.getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        ensureChannel(app);

        PendingIntent openApp = PendingIntent.getActivity(app, REQUEST_OPEN,
                new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopIntent = PendingIntent.getBroadcast(app, REQUEST_STOP,
                new Intent(app, ControlActionReceiver.class).setAction(ControlActionReceiver.ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        RemoteViews views = new RemoteViews(app.getPackageName(), R.layout.notif_control_active);
        views.setTextViewText(R.id.ctrl_title, title);
        views.setTextViewText(R.id.ctrl_sub, sub);
        views.setTextViewText(R.id.ctrl_stop, AppLocale.t(R.string.control_stop_btn));
        views.setOnClickPendingIntent(R.id.ctrl_stop, stopIntent);

        Notification notification = new Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_clovis_busy)
                .setContentTitle(title)
                .setContentText(sub)
                .setStyle(new Notification.DecoratedCustomViewStyle())
                .setCustomContentView(views)
                .setCustomBigContentView(views)
                .setContentIntent(openApp)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setGroup(GROUP)
                .setSortKey("000_clovis_active")
                .setTimeoutAfter(10 * 60 * 1000L)
                .build();
        manager.notify(ID_CONTROL, notification);
        shown = true;
        lastTitle = title;
        lastSub = sub;
    }

    static synchronized void cancel(Context context) {
        shown = false;
        lastTitle = "";
        lastSub = "";
        NotificationManager manager = context.getApplicationContext().getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.cancel(ID_CONTROL);
        }
    }

    private static String toolLabel(String tool) {
        if (tool == null || tool.isEmpty()) {
            return AppLocale.t(R.string.control_notif_sub);
        }
        return AppLocale.t(R.string.control_notif_sub);
    }
}
