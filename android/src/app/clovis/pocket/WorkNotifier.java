package app.clovis.pocket;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Afficheur de la puce « Claude travaille » (1.34) : notification en cours, silencieuse, barre sans fin, demande de mise
 * en avant (Android 16, « Live Updates »). Les API de niveau 36 n'existent pas dans android-35 : tout passe par la
 * réflexion, gardé par {@code SDK_INT >= 36} et des try/catch qui journalisent la raison. Sous Android 15 ou si la mise
 * en avant est refusée : la même notification, non mise en avant. Décision : {@link WorkDecision}.
 * Journal {@code ClovisWork} : début / rafraîchie / fin / expirée / écartée, jamais de contenu.
 */
final class WorkNotifier {
    private static final String TAG = "ClovisWork";
    private static final String CHANNEL = "clovis_work";
    private static final int ID = 44;
    private static final int REQUEST_DELETE = 5;
    private static final String FALLBACK_EXTRA = "android.requestPromotedOngoing";
    private static final String DENIED = "non (autorisation retirée)";

    private static final String PREFS = "clovis_work_state";
    private static final WorkDecision DECISION = new WorkDecision();
    private static boolean loaded;

    private WorkNotifier() {
    }

    /** L'état survit à la mort du processus : sinon un écart reçu par un processus neuf serait perdu. */
    private static void load(Context context, long now) {
        if (loaded) {
            return;
        }
        loaded = true;
        try {
            SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            DECISION.restore(p.getBoolean("active", false), p.getBoolean("dismissed", false),
                    p.getLong("expiresAt", 0L), now);
        } catch (RuntimeException e) {
            Log.w(TAG, "état non relu : " + e.getClass().getSimpleName());
        }
    }

    private static void save(Context context) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean("active", DECISION.isActive())
                    .putBoolean("dismissed", DECISION.isDismissed())
                    .putLong("expiresAt", DECISION.expiresAt())
                    .apply();
        } catch (RuntimeException e) {
            Log.w(TAG, "état non écrit : " + e.getClass().getSimpleName());
        }
    }

    /** Signal de Claude (début / fin) ou écart par l'utilisateur : décide puis exécute. */
    static synchronized void handle(Context context, String action) {
        long now = SystemClock.elapsedRealtime();
        load(context, now);
        if (DECISION.tick(now) == WorkDecision.Outcome.EXPIRED) {
            Log.i(TAG, "expirée");
        }
        WorkDecision.Outcome outcome = DECISION.onSignal(action, now);
        save(context);
        try {
            switch (outcome) {
                case STARTED:
                    post(context, "début");
                    break;
                case REFRESHED:
                    post(context, "rafraîchie");
                    break;
                case ENDED:
                    context.getSystemService(NotificationManager.class).cancel(ID);
                    Log.i(TAG, "fin");
                    break;
                case DISMISSED:
                    Log.i(TAG, "écartée");
                    break;
                default:
                    break;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "affichage impossible : " + e.getClass().getSimpleName());
        }
    }

    private static void post(Context context, String what) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, AppLocale.t(R.string.work_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);

        Intent dismiss = new Intent(context, WorkDismissReceiver.class).setAction(WorkDecision.ACTION_DISMISSED);
        PendingIntent deleteIntent = PendingIntent.getBroadcast(context, REQUEST_DELETE, dismiss,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(WorkDecision.TITLE)
                .setContentText(WorkDecision.TEXT)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(0, 0, true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setTimeoutAfter(WorkDecision.LIFETIME_MS)
                .setDeleteIntent(deleteIntent);

        String promotion = "non (Android " + Build.VERSION.SDK_INT + ", avant la 16)";
        if (Build.VERSION.SDK_INT >= 36) {
            promotion = requestPromotion(builder, manager);
        }
        Notification notification = builder.build();
        manager.notify(ID, notification);
        if (Build.VERSION.SDK_INT >= 36) {
            promotion = verdict(manager, notification, promotion);
        }
        Log.i(TAG, what + " ; mise en avant : " + promotion);
    }

    /** Pose la demande de mise en avant et le texte de la pastille. Rend « inconnue (raison) » si quelque chose échoue. */
    private static String requestPromotion(Notification.Builder builder, NotificationManager manager) {
        String problem = null;
        try {
            builder.getExtras().putBoolean(promotedExtraKey(), true);
        } catch (RuntimeException e) {
            problem = "demande : " + e.getClass().getSimpleName();
        }
        try {
            Method chip = Notification.Builder.class.getMethod("setShortCriticalText", String.class);
            chip.invoke(builder, WorkDecision.CHIP);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "pastille : " + e.getClass().getSimpleName());
        }
        try {
            Method can = NotificationManager.class.getMethod("canPostPromotedNotifications");
            if (!Boolean.TRUE.equals(can.invoke(manager))) {
                return DENIED;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            problem = problem == null ? "autorisation : " + e.getClass().getSimpleName() : problem;
        }
        return problem == null ? "demandée" : "inconnue (" + problem + ")";
    }

    private static String promotedExtraKey() {
        try {
            Object value = Notification.class.getField("EXTRA_REQUEST_PROMOTED_ONGOING").get(null);
            if (value instanceof String && !((String) value).isEmpty()) {
                return (String) value;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "clé de demande par défaut : " + e.getClass().getSimpleName());
        }
        return FALLBACK_EXTRA;
    }

    /** Relit la notification réellement affichée : FLAG_PROMOTED_ONGOING dit si elle est mise en avant. */
    private static String verdict(NotificationManager manager, Notification posted, String before) {
        if (DENIED.equals(before)) {
            return before;
        }
        try {
            Method promotable = Notification.class.getMethod("hasPromotableCharacteristics");
            if (!Boolean.TRUE.equals(promotable.invoke(posted))) {
                return "non (forme refusée)";
            }
            Field flagField = Notification.class.getField("FLAG_PROMOTED_ONGOING");
            int flag = flagField.getInt(null);
            for (StatusBarNotification active : manager.getActiveNotifications()) {
                if (active.getId() == ID) {
                    return (active.getNotification().flags & flag) != 0 ? "oui" : "non";
                }
            }
            return "inconnue (notification pas encore listée)";
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "inconnue (" + e.getClass().getSimpleName() + ")";
        }
    }
}
