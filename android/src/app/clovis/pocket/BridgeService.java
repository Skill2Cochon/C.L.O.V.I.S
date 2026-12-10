package app.clovis.pocket;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.io.FileDescriptor;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Pont local entre le serveur Clovis (Termux) et le téléphone (lot 3, sous-lot L2 ; notes internes §2).
 * Service de premier plan `specialUse`, START_STICKY, indépendant de l'écoute et du micro. Écoute sur
 * 127.0.0.1:8766 seulement ({@link BridgeServer}). Au démarrage : secret du pont créé une fois (SecureRandom,
 * SharedPreferences privées `clovis_bridge`), puis transmis à Termux par RUN_COMMAND, sur l'entrée standard de
 * `clovis-bridge-register` (jamais par TCP, jamais en argument, jamais dans logcat).
 * 1.48 (lot A) : possède aussi le cœur de Clovis ({@link ClovisCore} : voix, copilote, boîte d'envoi, canal d'attente,
 * économiseur, verrou, écoute muette), qui vit et meurt avec lui, mot d'éveil allumé ou non.
 */
public final class BridgeService extends Service {
    static final String ACTION_RESTART_SERVER = "app.clovis.pocket.bridge.RESTART_SERVER";
    static final String ACTION_BACK_TO_TERMUX = "app.clovis.pocket.bridge.BACK_TO_TERMUX";

    private static final String TAG = "ClovisBridge";
    private static final int ID_FOREGROUND = 43;
    private static final String CHANNEL = "clovis_bridge";
    private static final int REQUEST_OPEN = 1;
    private static final int REQUEST_RESTART = 2;
    private static final int REQUEST_BACK = 3;

    /** Nouvel essai de liaison si le port est pris (autre occupant, ancien processus qui se ferme). */
    private static final long BIND_RETRY_S = 30;

    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(
            r -> new Thread(r, "clovis-bridge-start"));
    private volatile BridgeServer server;
    private volatile boolean destroyed;
    private boolean begun;
    /** 1.48 (lot A) : hôte toujours présent, créé au premier passage (fil principal). */
    private ClovisCore core;

    /** Vrai tant que le service est au premier plan (processus principal) : seul cas où la notification se rafraîchit. */
    private static volatile boolean running;

    static void start(Context context) {
        context.startForegroundService(new Intent(context, BridgeService.class));
    }

    /** V9 : remplace le texte de la notification par notify(), sans (re)démarrer le service. Sans effet si le pont est arrêté. */
    static void refreshNotification(Context context) {
        if (!running) {
            return;
        }
        Context app = context.getApplicationContext();
        app.getSystemService(NotificationManager.class).notify(ID_FOREGROUND, buildNotification(app));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!goForeground()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_RESTART_SERVER.equals(intent.getAction())) {
            ServerLauncher.restart(this);   // 1.69 : Termux comme avant, ou arrêt puis démarrage du serveur intégré
        } else if (intent != null && ACTION_BACK_TO_TERMUX.equals(intent.getAction())) {
            ServerLauncher.switchTo(this, ServerLauncher.MODE_TERMUX, ServerGate::recreateLive);   // retour garanti, même page inutilisable ; l'activité vivante est recréée
        }
        if (CoreRoute.coreStartWanted(core != null, destroyed)) {
            startCore();   // premier passage, ou nouvel essai après un démarrage du cœur en échec
        }
        if (!begun) {
            begun = true;
            io.execute(this::begin);
            if (ServerLauncher.isApp(this) || HandoffImport.recoveryWanted(this)) {
                // V6 : pont recréé par Android = serveur intégré relancé (asynchrone, un seul à la fois). Passation (constat 2) :
                // dans LES DEUX modes, si une copie a été coupée (préférence durable ou copie complète en attente) : reprise
                // ou surveillance de Termux. Rien à rattraper en mode termux : aucun appel (une préférence et un exists).
                ServerLauncher.ensure(this);
            }
        }
        running = true;
        return START_STICKY;
    }

    /**
     * 1.39 : lecture de la trace des demandes par {@code adb shell dumpsys activity service app.clovis.pocket/.BridgeService
     * demandes [brut]} ({@code dumpsys} exige la permission DUMP : shell et système seulement ; aucune ligne de manifeste, aucune
     * permission ajoutée). Sans argument : une ligne de comptage seulement. Structure seule, jamais un texte.
     */
    @Override
    protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        RequestLog.dump(this, writer, args);
    }

    /** Démarre le cœur ; un échec n'empêche jamais le pont de démarrer (journal : classe seulement). */
    private void startCore() {
        try {
            core = ClovisCore.start(this);
        } catch (RuntimeException e) {
            Log.w(TAG, "cœur : démarrage en échec (" + e.getClass().getSimpleName() + ")");
        }
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        running = false;
        if (core != null) {
            core.stop();   // avant le démontage du pont
            core = null;
        }
        io.shutdownNow();
        BridgeServer current = server;
        if (current != null) {
            current.stop();
        }
        Log.i(TAG, "pont arrêté");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------------ démarrage (fil clovis-bridge-start)

    private void begin() {
        BridgeAuth auth = new BridgeAuth(BridgeIdentity.of(this));
        BridgeRouter router = new BridgeRouter(new AndroidPhoneActions(this), new AndroidScreenActions(this),
                new AndroidAccessActions(this), new AndroidMediaActions(this), versionName(), auth);
        BridgeServer candidate = new BridgeServer(Config.BRIDGE_HOST, Config.BRIDGE_PORT, auth, router,
                System::currentTimeMillis, line -> Log.i(TAG, line));
        bind(candidate);
        register();
        ServerLauncher.syncShortcut(this);   // raccourci « Revenir à Termux » d'accord avec le mode (D7 c)
    }

    private void bind(BridgeServer candidate) {
        try {
            if (destroyed) {
                return;
            }
            candidate.start();
            server = candidate;
            if (destroyed) {
                candidate.stop();   // arrêt arrivé pendant la liaison
                return;
            }
            Log.i(TAG, "pont à l'écoute sur la boucle locale, port " + Config.BRIDGE_PORT);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "pont : liaison impossible (" + e.getClass().getSimpleName() + "), nouvel essai dans "
                    + BIND_RETRY_S + " s");
            try {
                io.schedule(() -> bind(candidate), BIND_RETRY_S, TimeUnit.SECONDS);
            } catch (RejectedExecutionException stopped) {
                // service arrêté entre-temps
            }
        }
    }

    /**
     * Mode intégré : rien vers Termux (la remise se fait par dépôt de fichier dans {@code ServerLauncher.startApp}, cahier R8).
     * Mode Termux : remise à Termux comme avant.
     */
    private void register() {
        if (ServerLauncher.isApp(this)) {
            Log.i(TAG, "pont : mode intégré, aucun enregistrement vers Termux");
            return;
        }
        registerTermux(this);
    }

    /**
     * Remet le pont à Termux (clovis-bridge-register, entrée standard). Sans effet s'il est déjà adopté (idempotent). Appelée
     * par {@link #register()} et au retour à Termux par {@link ServerLauncher}. La valeur n'est jamais journalisée.
     */
    static void registerTermux(Context context) {
        Context app = context.getApplicationContext();
        if (app.checkSelfPermission(Config.TERMUX_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "pont : enregistrement impossible (autorisation Termux absente)");
            return;
        }
        Intent intent = new Intent(Config.TERMUX_ACTION_RUN);
        intent.setClassName(Config.TERMUX_PACKAGE, Config.TERMUX_SERVICE);
        intent.putExtra(Config.TERMUX_EXTRA_PATH, Config.TERMUX_REGISTER_PATH);
        intent.putExtra(Config.TERMUX_EXTRA_BACKGROUND, true);
        intent.putExtra(Config.TERMUX_EXTRA_STDIN, BridgeIdentity.of(app));
        try {
            if (app.startForegroundService(intent) == null) {
                Log.w(TAG, "pont : enregistrement impossible (Termux absent)");
                return;
            }
            Log.i(TAG, "pont : enregistrement demandé à Termux");
        } catch (RuntimeException e) {
            Log.w(TAG, "pont : enregistrement impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    private String versionName() {
        try {
            String name = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return name == null ? "" : name;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ notification permanente

    private boolean goForeground() {
        try {
            Notification notification = buildNotification(this);
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ID_FOREGROUND, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(ID_FOREGROUND, notification);
            }
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "pont : premier plan refusé (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    private static Notification buildNotification(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, AppLocale.t(R.string.bridge_title),
                NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
        PendingIntent open = PendingIntent.getActivity(context, REQUEST_OPEN,
                new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent restart = PendingIntent.getService(context, REQUEST_RESTART,
                new Intent(context, BridgeService.class).setAction(ACTION_RESTART_SERVER),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String mode = ServerLauncher.mode(context);
        Notification.Builder builder = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle(AppLocale.t(R.string.bridge_title))
                .setContentText(ServerLauncherCore.withNotice(AppLocale.t(R.string.bridge_text_prefix)
                        + ServerLauncherCore.label(mode, ServerLauncher.portHeld()) + ".", ServerLauncher.forcedNotice(context)))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setGroup("clovis_bg")
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.restart_server), restart).build());
        if (ServerLauncher.MODE_APP.equals(mode)) {
            PendingIntent back = PendingIntent.getService(context, REQUEST_BACK,
                    new Intent(context, BridgeService.class).setAction(ACTION_BACK_TO_TERMUX),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.back_to_termux), back).build());
        }
        return builder.build();
    }
}
