package app.jarvis.pocket;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Accès réels du téléphone pour le pont (lot 4, A1 ; notes internes §2.2 et §3.2).
 * Ouverture d'une page, dans l'ordre de la spec : verrouillé -> aucune page, notification « Ouvrir la page : <accès> »
 * (le verrou n'est jamais contourné) ; déverrouillé et accessibilité reliée -> le service lance
 * {@link AccessOpenActivity} (NON exportée), qui appelle {@link PhoneAccess#perform} au premier plan ; sinon, ou si
 * l'activité n'a pas démarré dans {@link #LAUNCH_WAIT_MS}, même notification. La notification vise la même activité
 * par un PendingIntent immuable et explicite : aucune autre app ne peut faire surgir une demande. Rien n'est accordé
 * ni coché ici. Journal : id d'accès et voie, jamais de contenu.
 */
final class AndroidAccessActions implements AccessActions {
    private static final String TAG = "JarvisBridge";
    private static final String CHANNEL = "jarvis_access";
    private static final int NOTIFICATION_BASE = 4400;
    /** Délai pour constater que l'activité a vraiment démarré (le lancement depuis l'arrière-plan est NV). */
    static final long LAUNCH_WAIT_MS = 1500;
    private static final String PREFS = "jarvis_access_version";
    private static final String KEY_FINGERPRINT = "fingerprint";
    private static final String KEY_VERSION = "version";
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Jetons des lancements en attente : AccessOpenActivity signale son démarrage. */
    private static final Map<Long, CountDownLatch> LAUNCHES = new ConcurrentHashMap<>();

    private final Context context;

    AndroidAccessActions(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public List<PhoneAccessState.Item> items() {
        return PhoneAccess.items(context, null);
    }

    @Override
    public long version() {
        return version(context);
    }

    /** access_version : relu à chaque appel, +1 dès que l'empreinte des accès a changé (préférences privées). */
    static synchronized long version(Context context) {
        Context app = context.getApplicationContext();
        long fingerprint = PhoneAccessState.fingerprint(PhoneAccess.items(app, null));
        SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long stored = prefs.getLong(KEY_FINGERPRINT, -1L);
        long current = prefs.getLong(KEY_VERSION, 0L);
        long next = PhoneAccessState.nextVersion(stored, current, fingerprint);
        if (next != current || stored != fingerprint) {
            prefs.edit().putLong(KEY_FINGERPRINT, fingerprint).putLong(KEY_VERSION, next).apply();
        }
        return next;
    }

    @Override
    public Map<String, Object> open(String id) throws PhoneActions.Failure {
        boolean locked = DeviceLockReporter.lockedNow(context);
        JarvisAccessibilityService service = JarvisAccessibilityService.current();
        String reason = PhoneAccessState.notificationReason(locked, service != null);
        if (reason.isEmpty()) {
            if (launch(service, id)) {
                Log.i(TAG, "accès : page " + id + " ouverte (activité)");
                return PhoneAccessState.opened("activity", "");
            }
            reason = "refused";
        }
        if (notifyOpen(context, id)) {
            Log.i(TAG, "accès : page " + id + " proposée par notification (" + reason + ")");
            return PhoneAccessState.opened("notification", reason);
        }
        Log.i(TAG, "accès : page " + id + " non ouverte (" + reason + ", notifications coupées)");
        String code = PhoneAccessState.nothingDoneCode(locked);
        throw new PhoneActions.Failure(code, "locked".equals(code)
                ? "Téléphone verrouillé et notifications de Jarvis coupées : rien n'a été ouvert."
                : "Notifications de Jarvis coupées : la page n'a pas pu être proposée.",
                "locked".equals(code) ? null : PhoneAccessState.POST_NOTIFICATIONS);
    }

    /** Lancement par le service d'accessibilité ; vrai seulement si l'activité a signalé son démarrage. */
    private static boolean launch(JarvisAccessibilityService service, String id) {
        long token = RANDOM.nextLong();
        CountDownLatch started = new CountDownLatch(1);
        LAUNCHES.put(token, started);
        try {
            Intent intent = AccessOpenActivity.intent(service, id, token);
            service.onWorker(() -> service.launch(intent), ScreenRules.NODE_WAIT_MS);
            return started.await(LAUNCH_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (PhoneActions.Failure | RuntimeException e) {
            Log.w(TAG, "accès : lancement refusé (" + e.getClass().getSimpleName() + ")");
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            LAUNCHES.remove(token);
        }
    }

    /** Appelé par AccessOpenActivity au démarrage (jeton 0 : ouverte depuis la notification). */
    static void started(long token) {
        CountDownLatch latch = LAUNCHES.get(token);
        if (latch != null) {
            latch.countDown();
        }
    }

    /** Notification « Ouvrir la page : <accès> » ; faux si les notifications de Jarvis sont coupées. */
    static boolean notifyOpen(Context context, String id) {
        if (!PhoneAccess.notificationsAllowed(context)) {
            return false;
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return false;
        }
        try {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "Accès du téléphone",
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
            int index = PhoneAccessState.IDS.indexOf(id);
            PendingIntent open = PendingIntent.getActivity(context, NOTIFICATION_BASE + index,
                    AccessOpenActivity.intent(context, id, 0L),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String label = PhoneAccessState.LABELS.get(id);
            Notification notification = new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Ouvrir la page : " + label)
                    .setContentText("Déverrouillez puis touchez : c'est vous qui accordez.")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_REMINDER)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .build();
            manager.notify(NOTIFICATION_BASE + index, notification);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "accès : notification refusée (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    /** Retire la notification d'un accès (page ouverte entre-temps). */
    static void cancelNotification(Context context, String id) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        int index = PhoneAccessState.IDS.indexOf(id);
        if (manager != null && index >= 0) {
            manager.cancel(NOTIFICATION_BASE + index);
        }
    }
}
