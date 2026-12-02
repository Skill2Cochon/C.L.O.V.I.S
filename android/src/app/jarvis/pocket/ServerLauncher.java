package app.jarvis.pocket;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * SEUL point de décision du lancement du serveur (1.69, cahier § 2, § 3.3, § 3.6, § 3.8). Processus PRINCIPAL seulement :
 * il est le seul à lire et écrire le mode (SharedPreferences {@code jarvis_server}, clé {@code host}) et à compter les sorties
 * du processus {@code :serveur} (C8). Mode {@code termux} (défaut, retour arrière) : {@link TermuxLauncher}, inchangé. Mode
 * {@code app} : liaison à {@link ServerService} ; repli : démarrage au premier plan puis liaison.
 * Journal : étiquette JarvisLanceur, mots d'état seulement.
 */
final class ServerLauncher {
    static final String MODE_TERMUX = ServerLauncherCore.MODE_TERMUX;
    static final String MODE_APP = ServerLauncherCore.MODE_APP;

    private static final String TAG = "JarvisLanceur";
    /** Plus long que KILL_AFTER_MS de ServerService (10 s) : un processus mourant est tué avant l'échéance (V7). */
    private static final long STOP_WAIT_MS = 12_000L;
    private static final long POLL_MS = 200L;
    /** Première ouverture en mode intégré : extraction et compilation, donc une fenêtre d'attente allongée (C23). */
    private static final long BOOT_WINDOW_APP_MS = 90_000L;
    private static final String PROCESS_SUFFIX = ":serveur";

    private static final ServerLauncherCore CORE = new ServerLauncherCore();
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> new Thread(r, "jarvis-server-launch"));
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Link link;
    /** V5 : un autre serveur (Termux) tient le port, le serveur intégré attend. Lu par la notification du pont. */
    private static volatile boolean portHeld;

    private ServerLauncher() {
    }

    // ------------------------------------------------------------------ mode

    static String mode(Context context) {
        return ServerMode.read(context);
    }

    /** Vrai si le dernier démarrage intégré a trouvé le port tenu par un autre serveur (V5). */
    static boolean portHeld() {
        return portHeld;
    }

    static boolean isApp(Context context) {
        return MODE_APP.equals(mode(context));
    }

    /** Écrit le mode (processus principal seulement). */
    static void setMode(Context context, String mode) {
        // le prochain changement de mode efface la phrase du retour forcé (durable : elle survit à la mort du processus, constat 10)
        if (!ServerMode.prefs(context).edit().putString(ServerMode.KEY_HOST, mode).remove(ServerMode.KEY_FORCED_NOTICE).commit()) {
            Log.w(TAG, "mode non enregistré (écriture refusée)");
        }
        Log.i(TAG, "mode : " + mode);
        TermuxReturn.sync(context, MODE_APP.equals(mode));   // raccourci de l'icône : posé en mode intégré, retiré en Termux
    }

    /** Remet le raccourci « Revenir à Termux » d'accord avec le mode courant (démarrage du pont). Fil quelconque. */
    static void syncShortcut(Context context) {
        Context app = context.getApplicationContext();
        TermuxReturn.sync(app, isApp(app));
    }

    static long bootWindowMs(Context context) {
        return ServerLauncherCore.bootWindowMs(mode(context), Config.BOOT_WINDOW_MS, BOOT_WINDOW_APP_MS);
    }

    // ------------------------------------------------------------------ points d'entrée

    /** Renvoie null si la demande est partie, sinon un message d'erreur français (comme {@link TermuxLauncher#start}). */
    static String ensure(Context context) {
        Context app = context.getApplicationContext();
        if (ServerLauncherCore.route(mode(app), HandoffImport.active, HandoffImport.recoveryWanted(app))
                == ServerLauncherCore.Route.RESUME) {
            // Quelque chose à rattraper après une mort de l'app (cahier passation § 4.5 ; relecture B, constat 2) : copie
            // complète en attente, `.complet` resté dans `.jarvis`, ou préférence « copie en cours » : reprise d'abord, sinon
            // surveillance de Termux, sur EXEC, dans les deux modes et avant tout dépôt. Rien à rattraper : la suite normale.
            EXEC.execute(() -> {
                if (!HandoffImport.recover(app)) {
                    launch(app);
                }
            });
            return null;
        }
        return launch(app);
    }

    private static String launch(Context app) {
        switch (ServerLauncherCore.route(mode(app), HandoffImport.active, false)) {
            case LAUNCH_TERMUX:
                return TermuxLauncher.start(app);
            case HOLD:
                Log.i(TAG, "ensure : copie des données en cours, Termux non lancé");
                return null;
            default:
                break;
        }
        if (CORE.state() == ServerLauncherCore.State.UP && !processAlive(app)) {
            Log.w(TAG, "serveur intégré : processus absent, état remis à zéro");
            dropLink(app);
            CORE.markDown();
        }
        if (CORE.requestStart()) {
            EXEC.execute(() -> startApp(app));
        }
        return null;
    }

    /** « Relancer le serveur » : en mode intégré, arrêt (12 s au plus) puis démarrage ; en Termux, comme avant. */
    static void restart(Context context) {
        Context app = context.getApplicationContext();
        if (ServerLauncherCore.route(mode(app), HandoffImport.active, HandoffImport.recoveryWanted(app))
                == ServerLauncherCore.Route.RESUME) {
            EXEC.execute(() -> {
                if (!HandoffImport.recover(app)) {
                    restartNow(app);
                }
            });
            return;
        }
        restartNow(app);
    }

    private static void restartNow(Context app) {
        switch (ServerLauncherCore.route(mode(app), HandoffImport.active, false)) {
            case LAUNCH_TERMUX:
                String error = TermuxLauncher.start(app);
                Log.i(TAG, "relance Termux " + (error == null ? "demandée" : "impossible"));
                return;
            case HOLD:
                Log.i(TAG, "restart : copie des données en cours, Termux non lancé");
                return;
            default:
                EXEC.execute(() -> {
                    stopAndWait(app);
                    if (CORE.requestStart()) {
                        startApp(app);
                    }
                });
        }
    }

    /** Choix du mode (geste caché, notification « Revenir à Termux », garde de plantage). Asynchrone. */
    static void switchTo(Context context, String target) {
        switchTo(context, target, null);
    }

    /**
     * Comme {@link #switchTo(Context, String)}, avec un rappel (R3) posté sur le fil principal à la FIN de la tâche, même si
     * elle a échoué. Une erreur de {@link TermuxLauncher#start} remonte à l'utilisateur par un Toast.
     */
    static void switchTo(Context context, String target, Runnable done) {
        Context app = context.getApplicationContext();
        String wanted = ServerLauncherCore.parseMode(target);
        if (!ServerLauncherCore.switchAllowed(HandoffImport.active)) {
            Log.i(TAG, "changement de mode refusé : copie des données en cours");
            toastOnMain(app, HandoffPlan.REFUSED_BUSY);
            return;
        }
        EXEC.execute(() -> {
            try {
                HandoffImport.resume(app, false);   // copie complète en attente : mise en place d'abord, avant tout dépôt (deux modes)
                if (MODE_APP.equals(wanted)) {
                    AppPairing.key(app);   // relecture 02 (7) : la clé de l'app est créée ici (fil EXEC), jamais sur le fil principal
                }
                setMode(app, wanted);
                CORE.reset();
                portHeld = false;
                if (MODE_APP.equals(wanted)) {
                    if (CORE.requestStart()) {
                        startApp(app);
                    }
                } else {
                    stopAndWait(app);
                    if (ServerLauncherCore.mayLaunchTermux(HandoffImport.active)) {
                        String error = TermuxLauncher.start(app);
                        Log.i(TAG, "retour Termux " + (error == null ? "demandé" : "impossible"));
                        if (error != null) {
                            toastOnMain(app, error);
                        } else {
                            // Les trois portes de retour et la boîte : la phrase datée de la passation réussie (§ 5.5).
                            String notice = HandoffPlan.returnNotice(ServerMode.handoffDay(app), ZoneId.systemDefault());
                            if (notice != null) {
                                noticeWhenUp(app, notice);   // constat 11 : dite quand Termux RÉPOND, pas à l'envoi de la demande
                            }
                        }
                    } else {
                        Log.i(TAG, "retour Termux : copie des données en cours, Termux non lancé");
                    }
                    BridgeService.registerTermux(app);   // R8 : l'enregistrement du pont est redemandé (idempotent)
                }
                refreshBridgeNotification(app);
            } finally {
                if (done != null) {
                    MAIN.post(done);
                }
            }
        });
    }

    /** La phrase datée, une seule fois, dès que Termux répond (60 s au plus, fil à part) ; jamais si Termux ne répond pas. */
    private static void noticeWhenUp(Context app, String notice) {
        Thread waiter = new Thread(() -> {
            long deadline = System.currentTimeMillis() + 60_000L;
            while (System.currentTimeMillis() < deadline) {
                if (JarvisHttp.isServerUp()) {
                    toastOnMain(app, notice);
                    return;
                }
                if (!sleep(1_000L)) {
                    return;
                }
            }
            Log.i(TAG, "retour Termux : pas de réponse en 60 s, phrase datée non dite");
        }, "jarvis-return-notice");
        waiter.setDaemon(true);
        waiter.start();
    }

    /** Mode termux, un :serveur survit : arrêt demandé (12 s au plus), asynchrone ; l'écran d'attente le suit (relecture 02, 4). */
    static void stopStray(Context context) {
        Context app = context.getApplicationContext();
        EXEC.execute(() -> {
            if (isApp(app)) {
                Log.i(TAG, "serveur errant : mode intégré entre-temps, rien arrêté");
                return;
            }
            stopAndWait(app);
            if (!isApp(app)) {
                if (!ServerLauncherCore.mayLaunchTermux(HandoffImport.active)) {
                    Log.i(TAG, "serveur errant arrêté : copie des données en cours, Termux non lancé");
                    return;
                }
                String error = TermuxLauncher.start(app);   // Termux n'a pas pu prendre le port tant que le :serveur le tenait
                Log.i(TAG, "serveur errant arrêté : Termux " + (error == null ? "relancé" : "non relancé"));
            }
        });
    }

    private static void toastOnMain(Context app, String message) {
        MAIN.post(() -> Toast.makeText(app, message, Toast.LENGTH_LONG).show());
    }

    // ------------------------------------------------------------------ démarrage et arrêt (fil jarvis-server-launch)

    /** Arrête le serveur intégré par le chemin existant (12 s au plus), SUR EXEC : la mise en place d'une copie l'exige. */
    static void stopServerNow(Context context) {
        stopAndWait(context.getApplicationContext());
    }

    /** Tâche sur le fil unique du lanceur (la passation s'y déroule : jamais deux changements d'état à la fois). */
    static void execute(Runnable task) {
        EXEC.execute(task);
    }

    /**
     * Sur EXEC : une copie vient d'être mise en place (passation réussie ou reprise). Jour J (écrit s'il manque, ou toujours
     * si {@code overwriteDay}), mode intégré par commit, puis démarrage si {@code start}. La clé de l'app est créée ici
     * (fil EXEC), comme dans {@link #switchTo}.
     */
    static void enterApp(Context context, long dayMs, boolean overwriteDay, boolean start) {
        Context app = context.getApplicationContext();
        AppPairing.key(app);
        SharedPreferences prefs = ServerMode.prefs(app);
        if ((overwriteDay || !prefs.contains(ServerMode.KEY_HANDOFF_DAY))
                && !prefs.edit().putLong(ServerMode.KEY_HANDOFF_DAY, dayMs).commit()) {
            Log.w(TAG, "jour de la passation non enregistré (écriture refusée)");
        }
        setMode(app, MODE_APP);
        CORE.reset();
        portHeld = false;
        if (start && CORE.requestStart()) {
            startApp(app);
        }
        refreshBridgeNotification(app);
    }

    /** Phrase datée du retour forcé pour la notification du pont (préférence durable) ; null = textes 1.73 inchangés. */
    static String forcedNotice(Context context) {
        return ServerMode.forcedNotice(context);
    }

    private static void startApp(Context app) {
        portHeld = false;
        deleteExitMarker(app);
        AppPairing.deposit(app);   // D2 : dépôt du pont et de la clé d'appairage AVANT la liaison (ne lève jamais)
        Link candidate = new Link(app);
        Intent intent = new Intent(app, ServerService.class);
        if (tryBind(app, intent, candidate, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT)) {
            link = candidate;
            Log.i(TAG, "serveur intégré : liaison demandée");
            return;
        }
        unbindQuietly(app, candidate);
        Log.w(TAG, "serveur intégré : liaison impossible, repli au premier plan");
        try {
            if (app.startForegroundService(intent) == null) {
                Log.w(TAG, "serveur intégré : service introuvable");
                CORE.markDown();
                return;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "serveur intégré : démarrage refusé (" + e.getClass().getSimpleName() + ")");
            CORE.markDown();
            return;
        }
        Link follower = new Link(app);
        if (tryBind(app, intent, follower, Context.BIND_IMPORTANT)) {
            link = follower;
        } else {
            unbindQuietly(app, follower);
            Log.w(TAG, "serveur intégré : démarré sans suivi de sa fin");
            CORE.markUp();
        }
    }

    private static boolean tryBind(Context app, Intent intent, ServiceConnection connection, int flags) {
        try {
            return app.bindService(intent, connection, flags);
        } catch (RuntimeException e) {
            Log.w(TAG, "liaison refusée (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    private static void unbindQuietly(Context app, ServiceConnection connection) {
        try {
            app.unbindService(connection);
        } catch (IllegalArgumentException e) {
            Log.i(TAG, "déliaison : déjà faite");
        }
    }

    private static void dropLink(Context app) {
        Link current = link;
        link = null;
        if (current != null) {
            unbindQuietly(app, current);
        }
    }

    /** Arrête le serveur intégré et attend la mort du processus (12 s au plus). */
    private static void stopAndWait(Context app) {
        CORE.expectStop();
        Link current = link;
        IBinder binder = current == null ? null : current.binder;
        link = null;
        if (current != null) {
            unbindQuietly(app, current);   // plus aucun rappel : l'arrêt voulu n'est pas une panne
        }
        if (binder != null && sendStop(binder)) {
            Log.i(TAG, "arrêt demandé par la liaison");
        } else if (processAlive(app)) {
            requestStopByIntent(app);
        }
        long deadline = System.currentTimeMillis() + STOP_WAIT_MS;
        while (processAlive(app) && System.currentTimeMillis() < deadline) {
            if (!sleep(POLL_MS)) {
                break;
            }
        }
        Log.i(TAG, processAlive(app) ? "arrêt : processus encore vivant après 12 s" : "arrêt : processus terminé");
        CORE.clearStop();
        CORE.markDown();
    }

    private static boolean sendStop(IBinder binder) {
        Parcel data = Parcel.obtain();
        try {
            return binder.transact(ServerService.TX_STOP, data, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, "arrêt : transaction impossible (" + e.getClass().getSimpleName() + ")");
            return false;
        } finally {
            data.recycle();
        }
    }

    private static void requestStopByIntent(Context app) {
        try {
            app.startForegroundService(new Intent(app, ServerService.class).setAction(ServerService.ACTION_STOP));
        } catch (RuntimeException e) {
            Log.w(TAG, "arrêt : intention refusée (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static boolean sleep(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Le processus {@code :serveur} existe-t-il ? (liste des processus de l'application seulement). */
    static boolean processAlive(Context context) {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        List<ActivityManager.RunningAppProcessInfo> list = manager == null ? null : manager.getRunningAppProcesses();
        if (list == null) {
            return false;
        }
        String wanted = context.getPackageName() + PROCESS_SUFFIX;
        for (ActivityManager.RunningAppProcessInfo info : list) {
            if (wanted.equals(info.processName)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ sortie du processus :serveur

    /** Rend IGNORED (port tenu ou arrêt voulu), COUNTED ou TRIPPED. */
    private static ServerLauncherCore.Verdict onServerGone(Context app) {
        boolean busy = ServerLauncherCore.exitBusy(readAndDeleteExitMarker(app));
        ServerLauncherCore.Verdict verdict = CORE.onExit(System.currentTimeMillis(), busy);
        Log.i(TAG, "serveur intégré : sortie " + verdict.name().toLowerCase(java.util.Locale.ROOT)
                + (busy ? " (port tenu par un autre serveur)" : ""));
        switch (ServerLauncherCore.actionAfterExit(busy, verdict)) {
            case ABANDON:
                portHeld = true;
                dropLink(app);       // « serveur déjà lancé » : pas de relance en boucle
                CORE.markDown();
                refreshBridgeNotification(app);
                EXEC.execute(() -> returnIfTermuxHolds(app));   // constat 5 : port pris juste après la passation
                break;
            case FORCE_TERMUX:
                Log.w(TAG, "retour termux forcé (3 sorties en 10 min)");
                dropLink(app);
                CORE.markDown();
                EXEC.execute(() -> forceTermux(app));
                break;
            default:
                break;   // la liaison reste, Android recrée le service (BIND_AUTO_CREATE)
        }
        return verdict;
    }

    /**
     * Le serveur intégré abandonne (port tenu) dans les 10 minutes qui suivent le jour J et l'occupant répond
     * {@code host: termux} : retour forcé à Termux, avec la phrase datée. Sans passation récente : rien (une seule lecture de
     * préférence, aucune requête).
     */
    private static void returnIfTermuxHolds(Context app) {
        long day = ServerMode.handoffDay(app);
        if (!HandoffPlan.forceAfterAbandon(day, System.currentTimeMillis(), MODE_TERMUX)) {
            return;
        }
        JarvisHttp.Response answer = ServerGate.queryHost(app);
        String host = answer == null ? null : answer.json().optString("host", null);
        if (HandoffPlan.forceAfterAbandon(day, System.currentTimeMillis(), host) && isApp(app)) {
            Log.w(TAG, "retour termux forcé (port pris par Termux juste après la passation)");
            forceTermux(app);
        }
    }

    private static void forceTermux(Context app) {
        setMode(app, MODE_TERMUX);
        CORE.reset();
        portHeld = false;
        String notice = HandoffPlan.returnNotice(ServerMode.handoffDay(app), ZoneId.systemDefault());
        if (notice != null && !ServerMode.prefs(app).edit().putString(ServerMode.KEY_FORCED_NOTICE, notice).commit()) {   // après setMode, qui l'efface
            Log.w(TAG, "phrase du retour forcé non enregistrée (écriture refusée)");
        }
        if (ServerLauncherCore.mayLaunchTermux(HandoffImport.active)) {
            String error = TermuxLauncher.start(app);
            Log.i(TAG, "retour Termux forcé : serveur " + (error == null ? "demandé" : "impossible"));
        } else {
            Log.i(TAG, "retour Termux forcé : copie des données en cours, Termux non lancé");
        }
        BridgeService.registerTermux(app);   // R8
        refreshBridgeNotification(app);
        MAIN.post(ServerGate::recreateLive);   // relecture 02 (3) : l'activité au premier plan reprend la clé de Termux
    }

    private static String readAndDeleteExitMarker(Context app) {
        File marker = new File(app.getFilesDir(), ServerService.EXIT_FILE);
        try {
            if (!marker.isFile()) {
                return null;
            }
            String text = new String(Files.readAllBytes(marker.toPath()), StandardCharsets.US_ASCII);
            Files.deleteIfExists(marker.toPath());
            return text;
        } catch (IOException e) {
            Log.w(TAG, "marqueur de sortie illisible (" + e.getClass().getSimpleName() + ")");
            return null;
        }
    }

    private static void deleteExitMarker(Context app) {
        try {
            Files.deleteIfExists(new File(app.getFilesDir(), ServerService.EXIT_FILE).toPath());
        } catch (IOException e) {
            Log.w(TAG, "marqueur de sortie non effacé (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Rafraîchit le texte de la notification du pont (mode affiché, action « Revenir à Termux »). */
    private static void refreshBridgeNotification(Context app) {
        try {
            BridgeService.refreshNotification(app);   // V9 : notify() seul, aucun démarrage de service depuis l'arrière-plan
        } catch (RuntimeException e) {
            Log.w(TAG, "notification du pont non rafraîchie (" + e.getClass().getSimpleName() + ")");
        }
    }

    // ------------------------------------------------------------------ liaison

    /** Liaison au service : sa perte est la seule façon de voir une sortie du processus {@code :serveur}. */
    private static final class Link implements ServiceConnection {
        private final Context app;
        volatile IBinder binder;
        /** V8 : verdict de la perte déjà comptée (une seule perte = un seul compte), remis à zéro à la connexion. */
        private volatile ServerLauncherCore.Verdict counted;

        Link(Context app) {
            this.app = app;
        }

        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            binder = service;
            counted = null;
            CORE.markUp();
            Log.i(TAG, "serveur intégré : liaison établie");
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            binder = null;
            Log.w(TAG, "serveur intégré : liaison perdue");
            counted = onServerGone(app);
        }

        @Override
        public void onBindingDied(ComponentName name) {
            Log.w(TAG, "serveur intégré : liaison morte");
            ServerLauncherCore.Verdict verdict = counted != null ? counted : onServerGone(app);
            counted = null;
            unbindQuietly(app, this);
            if (link == this) {
                link = null;
                CORE.markDown();
            }
            if (verdict == ServerLauncherCore.Verdict.COUNTED) {
                EXEC.execute(() -> {
                    if (CORE.requestStart()) {
                        startApp(app);   // la liaison morte ne se refait pas seule
                    }
                });
            }
        }
    }
}
