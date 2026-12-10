package app.clovis.pocket;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Serveur Clovis intégré (1.69, notes internes § 3) : processus à part {@code :serveur}, qui lance
 * CPython par JNA ({@code Py_BytesMain -m clovis}). Jamais deux interpréteurs dans un processus (C6) ; la fin de
 * l'interpréteur, pour quelque raison que ce soit, termine le processus (C7). Le mode par défaut reste Termux.
 * Aucune SharedPreferences ici (C8) : le processus principal décide, et lit le fichier de sortie écrit à la fin.
 * Journal : étiquette {@code ClovisServeur}, mots d'état et nombres seulement. Les erreurs de l'interpréteur lui-même sortent
 * sous les étiquettes {@code python.stderr} / {@code python.stdout} (flux logcat de CPython) : à lire aussi (V3).
 */
public final class ServerService extends Service {
    static final String ACTION_STOP = "app.clovis.pocket.server.STOP";
    /** Fichier de {@code getFilesDir()} écrit à la sortie de l'interpréteur : « occupe » (port tenu) ou « fin ». */
    static final String EXIT_FILE = "serveur.sortie";
    /** Code de transaction du Binder : arrêt demandé par le processus principal. */
    static final int TX_STOP = IBinder.FIRST_CALL_TRANSACTION;

    private static final String TAG = "ClovisServeur";
    private static final int ID_FOREGROUND = 44;
    private static final String CHANNEL = "clovis_serveur";
    private static final long PYTHON_STACK_BYTES = 8L * 1024 * 1024;
    private static final long KILL_AFTER_MS = 10_000L;
    private static final int PORT = Config.SERVER_PORT;
    private static final int MAX_LINE = 400;
    private static final int TAIL_LINES = 200;
    private static final long TAIL_BYTES = 128 * 1024;

    /** Un seul interpréteur par processus : jamais deux Py_BytesMain. */
    private static final AtomicBoolean LAUNCHED = new AtomicBoolean();
    private static final AtomicBoolean STOPPING = new AtomicBoolean();
    private static volatile String stamp = "";
    private static volatile int authorities = -1;
    private static volatile long extractMs = -1;

    private final IBinder binder = new StopBinder();

    // ------------------------------------------------------------------ cycle de vie

    @Override
    public IBinder onBind(Intent intent) {
        Log.i(TAG, "liaison reçue");
        launchOnce();
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        goForeground();
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            requestStop();
        } else {
            launchOnce();
        }
        return START_NOT_STICKY;   // jamais de relance par Android : le processus principal décide (C8)
    }

    @Override
    public void onDestroy() {
        Log.i(TAG, "service détruit");
        requestStop();   // plus aucun client : l'interpréteur doit s'arrêter, le processus ne se termine pas seul
        super.onDestroy();
    }

    private final class StopBinder extends Binder {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
            if (code == TX_STOP) {
                Log.i(TAG, "arrêt demandé");
                requestStop();
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    }

    // ------------------------------------------------------------------ lancement de l'interpréteur

    private void launchOnce() {
        if (!LAUNCHED.compareAndSet(false, true)) {
            if (STOPPING.get()) {
                // V7 : processus en train de mourir, jamais réutilisé : le principal verra la sortie et relancera proprement.
                Log.w(TAG, "arrêt en cours : processus abandonné pour une relance propre");
                Process.killProcess(Process.myPid());
                return;
            }
            Log.i(TAG, "interpréteur déjà lancé : rien à faire");
            return;
        }
        Thread python = new Thread(null, this::runInterpreter, "clovis-python", PYTHON_STACK_BYTES);
        python.start();
    }

    private void runInterpreter() {
        try {
            PythonJna.Libc libc = PythonJna.loadLibc();
            File pythonHome = prepare(libc);
            if (libc.chdir(dataDir().getPath()) != 0) {
                Log.w(TAG, "dossier courant : chdir refusé");
            }
            redirectOutput();
            PythonJna.PythonLib lib = PythonJna.loadPython(getApplicationInfo().nativeLibraryDir);
            Log.i(TAG, "étape : interpréteur lancé (home " + (pythonHome.isDirectory() ? "ok" : "absent") + ")");
            String[] argv = PythonJna.serverArgv();
            int code = lib.Py_BytesMain(argv.length, argv);
            Log.i(TAG, "étape : interpréteur terminé, code " + code);
        } catch (Exception | LinkageError e) {
            Log.e(TAG, "étape : échec (" + e.getClass().getSimpleName() + ")");
        } finally {
            finishProcess();
        }
    }

    /** Fin du service : marque la sortie pour le processus principal, puis tue le processus (C7). */
    private void finishProcess() {
        String marker = portAnswers() ? "occupe" : "fin";
        try {
            Files.write(new File(getFilesDir(), EXIT_FILE).toPath(), marker.getBytes(StandardCharsets.US_ASCII));
        } catch (IOException e) {
            Log.w(TAG, "marqueur de sortie non écrit (" + e.getClass().getSimpleName() + ")");
        }
        Log.i(TAG, "étape : fin du processus (" + marker + ")");
        stopSelf();
        Process.killProcess(Process.myPid());
    }

    /** Le port du serveur répond-il (un autre serveur le tient après notre sortie) ? */
    private static boolean portAnswers() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(Config.SERVER_HOST, PORT), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ préparation

    /** Extraction, autorités, dossiers, variables d'environnement. Rend le dossier PYTHONHOME. */
    private File prepare(PythonJna.Libc libc) throws IOException, ErrnoException {
        long t0 = SystemClock.elapsedRealtime();
        String wanted = readAsset("py/STAMP").trim();
        String manifest = readAsset("py/MANIFEST.sha256");
        PythonFiles.Result files = PythonFiles.ensure(new File(getNoBackupFilesDir(), "py"), wanted, manifest,
                () -> getAssets().open("py/runtime.zip"));
        stamp = wanted;
        extractMs = SystemClock.elapsedRealtime() - t0;
        Log.i(TAG, "étape : fichiers prêts (" + (files.extracted ? "extraits" : "déjà là") + ", " + files.fileCount
                + " fichiers, " + extractMs + " ms, avertissements " + files.warnings + ")");
        File caFile = new File(new File(getFilesDir(), "tls"), "autorites.pem");
        authorities = writeAuthorities(caFile);
        File data = dataDir();
        File tmp = ensureDir(new File(getCacheDir(), "tmp"));
        File pycache = ensureDir(new File(getCacheDir(), "pycache"));
        ensureDir(data);
        setEnvironment(libc, files.dir, data, tmp, pycache, authorities > 0 ? caFile : null);
        Log.i(TAG, "étape : environnement posé");
        return files.dir;
    }

    private int writeAuthorities(File caFile) {
        try {
            KeyStore store = KeyStore.getInstance("AndroidCAStore");
            store.load(null, null);
            CaFile.Result result = CaFile.write(caFile, CaFile.entriesOf(store));
            Log.i(TAG, "étape : autorités " + result.count + (result.rewritten ? " (écrites)" : " (inchangées)"));
            return result.count;
        } catch (IOException | GeneralSecurityException e) {
            Log.w(TAG, "étape : autorités illisibles (" + e.getClass().getSimpleName() + ")");
            return -1;
        }
    }

    private File dataDir() {
        return new File(new File(getFilesDir(), "home"), ".clovis");
    }

    private static File ensureDir(File dir) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("dossier impossible");
        }
        return dir;
    }

    private static void putEnv(PythonJna.Libc libc, String key, String value) throws ErrnoException {
        Os.setenv(key, value, true);
        if (libc != null) {
            libc.setenv(key, value, 1);
        }
    }

    private void setEnvironment(PythonJna.Libc libc, File pythonHome, File data, File tmp, File pycache, File caFile) throws ErrnoException {
        putEnv(libc, "HOME", data.getParentFile().getPath());
        putEnv(libc, "CLOVIS_DATA_DIR", data.getPath());
        putEnv(libc, "CLOVIS_SERVER_HOST", ServerLauncherCore.MODE_APP);
        putEnv(libc, "TMPDIR", tmp.getPath());
        putEnv(libc, "PYTHONHOME", pythonHome.getPath());
        putEnv(libc, "PYTHONPATH", new File(pythonHome, "app").getPath());
        putEnv(libc, "PYTHONPYCACHEPREFIX", pycache.getPath());
        putEnv(libc, "PYTHONNOUSERSITE", "1");
        putEnv(libc, "PYTHONSAFEPATH", "1");
        if (caFile != null) {
            putEnv(libc, "SSL_CERT_FILE", caFile.getPath());
        }
    }

    private String readAsset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    // ------------------------------------------------------------------ sortie standard vers logcat

    /** Descripteurs 1 et 2 vers un tube lu par un fil qui recopie chaque ligne (bornée) vers logcat (C5). */
    private void redirectOutput() throws ErrnoException {
        FileDescriptor[] pipe = Os.pipe();
        Os.dup2(pipe[1], 1);
        Os.dup2(pipe[1], 2);
        Os.close(pipe[1]);
        Thread pump = new Thread(() -> pump(new FileInputStream(pipe[0])), "clovis-python-sortie");
        pump.setDaemon(true);
        pump.start();
        Log.i(TAG, "étape : sorties redirigées vers logcat");
    }

    private static void pump(InputStream in) {
        StringBuilder line = new StringBuilder();
        try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            for (int c = reader.read(); c >= 0; c = reader.read()) {
                if (c == '\n') {
                    flush(line);
                } else if (line.length() < MAX_LINE) {
                    line.append((char) c);
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "sortie de l'interpréteur : lecture arrêtée (" + e.getClass().getSimpleName() + ")");
        }
        flush(line);
    }

    private static void flush(StringBuilder line) {
        if (line.length() > 0) {
            Log.w(TAG, PyLine.describe(line.toString()));   // D9 : longueur et nom de classe seulement, jamais le texte
            line.setLength(0);
        }
    }

    // ------------------------------------------------------------------ arrêt

    /** SIGTERM (traité par Python : arrêt propre, plafond 5 s de son côté), puis mort forcée du processus après 10 s. */
    private void requestStop() {
        if (!STOPPING.compareAndSet(false, true)) {
            return;
        }
        if (!LAUNCHED.get()) {
            stopSelf();
            Process.killProcess(Process.myPid());
            return;
        }
        Process.sendSignal(Process.myPid(), 15);
        Thread killer = new Thread(() -> {
            try {
                Thread.sleep(KILL_AFTER_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            Log.w(TAG, "arrêt : mort forcée après " + KILL_AFTER_MS / 1000 + " s");
            Process.killProcess(Process.myPid());
        }, "clovis-serveur-kill");
        killer.setDaemon(true);
        killer.start();
    }

    // ------------------------------------------------------------------ premier plan (repli seulement)

    private void goForeground() {
        try {
            NotificationManager manager = getSystemService(NotificationManager.class);
            NotificationChannel channel = new NotificationChannel(CHANNEL, AppLocale.t(R.string.server_channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setSound(null, null);
            channel.enableVibration(false);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
            Notification notification = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                    .setContentTitle(AppLocale.t(R.string.server_notif_title))
                    .setContentText(AppLocale.t(R.string.server_notif_text))
                    .setOngoing(true)
                    .setGroup("clovis_bg")
                    .setCategory(Notification.CATEGORY_SERVICE)
                    .build();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ID_FOREGROUND, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(ID_FOREGROUND, notification);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "premier plan refusé (" + e.getClass().getSimpleName() + ")");
        }
    }

    // ------------------------------------------------------------------ dumpsys

    /**
     * {@code adb shell dumpsys activity service app.clovis.pocket/.ServerService journal} : une ligne d'état, puis avec
     * l'argument {@code journal} les 200 dernières lignes de server.log (modèle de BridgeService.dump ; DUMP : shell seulement).
     */
    @Override
    protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        writer.println("serveur : stamp=" + stamp + " autorites=" + authorities + " interpreteur="
                + (LAUNCHED.get() ? "oui" : "non") + " extraction_ms=" + extractMs
                + " logcat : ClovisServeur, python.stderr, python.stdout");
        if (args == null || !Arrays.asList(args).contains("journal")) {
            return;
        }
        for (String line : tailOfLog(new File(dataDir(), "server.log"))) {
            writer.println(line);
        }
    }

    private static Deque<String> tailOfLog(File log) {
        Deque<String> lines = new ArrayDeque<>();
        try (RandomAccessFile file = new RandomAccessFile(log, "r")) {
            long start = Math.max(0, file.length() - TAIL_BYTES);
            file.seek(start);
            byte[] bytes = new byte[(int) (file.length() - start)];
            file.readFully(bytes);
            String[] all = new String(bytes, StandardCharsets.UTF_8).split("\n");
            for (int i = (start > 0 ? 1 : 0); i < all.length; i++) {
                lines.addLast(all[i]);
                if (lines.size() > TAIL_LINES) {
                    lines.removeFirst();
                }
            }
        } catch (IOException e) {
            lines.addLast("journal illisible (" + e.getClass().getSimpleName() + ")");
        }
        return lines;
    }
}
