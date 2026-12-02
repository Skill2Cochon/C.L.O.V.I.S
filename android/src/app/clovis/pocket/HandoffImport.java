package app.clovis.pocket;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.security.SecureRandom;

/**
 * Passation des données, côté Android (cahier notes internes § 4.5, § 5.3, § 5.4) : la BRANCHE sur Android
 * de {@link HandoffFlow} (toute l'orchestration y est, testée par HandoffImportCheck). Seul point d'entrée de la copie :
 * {@link #run}, lancé par la boîte native de ServerHostChooser après le « Copier » de l'utilisateur, jamais par une méthode de la page
 * ni par un composant exporté. La copie se déroule sur le fil {@code EXEC} de {@link ServerLauncher} ; la relance surveillée
 * de Termux, sur un fil à elle. Le drapeau {@link #active} (en mémoire, lu par ServerLauncher : Termux n'est pas relancé
 * pendant la copie) est baissé dans un {@code finally}. La préférence durable « copie en cours » ({@link ServerMode}) survit à
 * la mort de l'app : {@link #recoveryWanted} le dit à `ensure` (une lecture de préférence et un {@code exists}).
 * Journal (étiquette ClovisPassation) : nombres, durées, raisons codées, noms de la liste blanche de premier niveau ; jamais
 * un nom de {@code journal/}, une valeur, un secret, un chemin ni un message d'exception.
 */
final class HandoffImport {
    /** Vrai de la levée (« Copier ») jusqu'à la fin de la copie, tous chemins. */
    static volatile boolean active;

    private static final String TAG = "ClovisPassation";
    private static final Fs FS = new HandoffFs();
    private static final long PORT_PROBE_MS = 500L;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    /** Génération de la surveillance de Termux : une nouvelle copie ou un nouvel échec remplace la précédente. */
    private static int watchGen;
    private static boolean watchRunning;

    private HandoffImport() {
    }

    /** `files/home` : le dossier qui porte `.clovis`, `.clovis.passation` et `.clovis.essai-*`. */
    static Path home(Context context) {
        return new java.io.File(context.getApplicationContext().getFilesDir(), "home").toPath();
    }

    /** Une copie complète attend-elle sa mise en place ? Un simple {@code exists} (§ 4.5) : appelable sur tout fil. */
    static boolean resumePending(Context context) {
        return new HandoffStore(home(context), FS).resumePending();
    }

    /**
     * Y a-t-il quelque chose à rattraper après une mort de l'app (copie complète en attente et reprise non interdite,
     * `.complet` resté dans `.clovis`, ou préférence « copie en cours » encore posée) ? Faux pendant la copie. Une lecture
     * de préférence et deux {@code exists} : appelable sur tout fil, y compris le fil principal.
     */
    static boolean recoveryWanted(Context context) {
        if (active) {
            return false;
        }
        Context app = context.getApplicationContext();
        if (ServerMode.copyRunning(app)) {
            return true;
        }
        HandoffStore store = new HandoffStore(home(app), FS);
        return (store.resumePending() && !ServerMode.resumeBanned(app)) || store.leftoverMark();
    }

    /**
     * Lève le drapeau puis lance la copie sur EXEC ; {@code done} est posté sur le fil principal à la fin, quelle qu'elle
     * soit. Faux (rien lancé) si une copie est déjà en cours. Fil principal : le drapeau est levé AVANT le retour, pour que
     * l'activité recréée voie tout de suite la vue d'attente.
     */
    static boolean run(Context context, Runnable done) {
        Context app = context.getApplicationContext();
        synchronized (HandoffImport.class) {
            if (active) {
                return false;
            }
            active = true;
        }
        try {
            ServerLauncher.execute(() -> copy(app, done));
        } catch (RuntimeException e) {
            active = false;
            Log.w(TAG, "passation : tâche refusée (" + e.getClass().getSimpleName() + ")");
            return false;
        }
        return true;
    }

    /**
     * Reprise après coupure (§ 4.5), SUR EXEC, dans les deux modes et avant tout dépôt : copie complète en attente = mise en
     * place, jour J s'il manque, mode intégré, démarrage si {@code start}. Faux si rien n'a été mis en place.
     */
    static boolean resume(Context context, boolean start) {
        return new HandoffFlow(new AndroidEnv(context.getApplicationContext())).resume(start) == HandoffFlow.Resumed.PLACED;
    }

    /**
     * Ce que fait `ensure` quand {@link #recoveryWanted} (SUR EXEC) : reprise, ou surveillance de Termux. Vrai = tout est pris
     * en charge, l'appelant ne lance rien d'autre ; faux = la suite normale.
     */
    static boolean recover(Context context) {
        return new HandoffFlow(new AndroidEnv(context.getApplicationContext())).recover(true);
    }

    // ------------------------------------------------------------------ la copie (fil EXEC)

    private static void copy(Context app, Runnable done) {
        String message;
        HandoffFlow flow = new HandoffFlow(new AndroidEnv(app));
        try {
            message = flow.copy();
        } catch (RuntimeException e) {
            Log.w(TAG, "passation : erreur interne (" + e.getClass().getSimpleName() + ")");
            message = HandoffPlan.FAILED_SOON;
            try {
                flow.recover(true);   // l'état durable (disque, préférences) dit quoi finir : reprise ou surveillance
            } catch (RuntimeException again) {
                Log.w(TAG, "passation : rattrapage impossible (" + again.getClass().getSimpleName() + ")");
            }
        } finally {
            active = false;   // tous les chemins : réussite, échec, exception
        }
        post(app, message, done);
    }

    /** L'environnement Android de {@link HandoffFlow}. */
    private static final class AndroidEnv implements HandoffFlow.Env {
        private final Context app;
        private final HandoffStore store;

        AndroidEnv(Context app) {
            this.app = app;
            this.store = new HandoffStore(home(app), FS);
        }

        @Override
        public HandoffStore store() {
            return store;
        }

        @Override
        public HandoffSession.Result runSession() {
            return new HandoffSession(new HandoffClient(), System::currentTimeMillis, HandoffImport::nonce, store,
                    BridgeIdentity.of(app), new PairingStore(app).termuxKey(), () -> app.getFilesDir().getUsableSpace()).run();
        }

        @Override
        public boolean active() {
            return active;
        }

        @Override
        public void setActive(boolean on) {
            active = on;
        }

        @Override
        public boolean running() {
            return ServerMode.copyRunning(app);
        }

        @Override
        public boolean setRunning(boolean on) {
            return ServerMode.putFlag(app, ServerMode.KEY_COPY_RUNNING, on);
        }

        @Override
        public boolean resumeBanned() {
            return ServerMode.resumeBanned(app);
        }

        @Override
        public void setResumeBanned(boolean on) {
            ServerMode.putFlag(app, ServerMode.KEY_NO_RESUME, on);
        }

        @Override
        public HandoffFlow.Probe probe() {
            return HandoffImport.probe();
        }

        @Override
        public long elapsedMs() {
            return SystemClock.elapsedRealtime();
        }

        @Override
        public long wallMs() {
            return System.currentTimeMillis();
        }

        @Override
        public void sleep(long ms) {
            HandoffImport.sleep(ms);
        }

        @Override
        public String launchTermux() {
            return TermuxLauncher.start(app);
        }

        @Override
        public String mode() {
            return ServerLauncher.mode(app);
        }

        @Override
        public void setMode(String mode) {
            ServerLauncher.setMode(app, mode);
        }

        @Override
        public boolean serverAlive() {
            return ServerLauncher.processAlive(app);
        }

        @Override
        public void stopServer() {
            ServerLauncher.stopServerNow(app);
        }

        @Override
        public void enterApp(long dayMs, boolean overwriteDay, boolean start) {
            ServerLauncher.enterApp(app, dayMs, overwriteDay, start);
        }

        @Override
        public void counts(HandoffSession.Result result) {
            HandoffCounts.log(store, result.google, line -> Log.i(TAG, line));
        }

        @Override
        public void message(String text) {
            new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app, text, Toast.LENGTH_LONG).show());
        }

        @Override
        public void log(String line) {
            Log.i(TAG, line);
        }

        @Override
        public void spawnWatch(boolean force, HandoffFlow.WatchBody body) {
            final int gen;
            synchronized (HandoffImport.class) {
                if (!force && watchRunning) {
                    return;   // une surveillance tourne déjà : `ensure` ne la relance pas à chaque appel
                }
                gen = ++watchGen;
                watchRunning = true;
            }
            Thread thread = new Thread(() -> {
                try {
                    body.run(() -> watchGen != gen);
                } catch (RuntimeException e) {
                    Log.w(TAG, "surveillance de Termux : erreur interne (" + e.getClass().getSimpleName() + ")");
                } finally {
                    synchronized (HandoffImport.class) {
                        if (watchGen == gen) {
                            watchRunning = false;
                        }
                    }
                }
            }, "clovis-termux-watch");
            thread.setDaemon(true);
            thread.start();
        }
    }

    // ------------------------------------------------------------------ aides

    /** Le port 8765 : refus de connexion = libre ; 200 sur « / » = Termux répond ; sinon occupé (gelé, 503, autre). */
    private static HandoffFlow.Probe probe() {
        if (!portBusy()) {
            return HandoffFlow.Probe.LIBRE;
        }
        return ClovisHttp.isServerUp() ? HandoffFlow.Probe.REPOND_200 : HandoffFlow.Probe.OCCUPE;
    }

    /** Le port 8765 accepte-t-il une connexion ? Refus de connexion = libre ; tout autre résultat = tenu (prudence). */
    private static boolean portBusy() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(Config.SERVER_HOST, Config.SERVER_PORT), (int) PORT_PROBE_MS);
            return true;
        } catch (ConnectException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Nonce : 32 hexadécimaux minuscules (16 octets du générateur sûr), neuf à chaque appel. */
    private static String nonce() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        char[] out = new char[32];
        for (int i = 0; i < bytes.length; i++) {
            out[2 * i] = HEX[(bytes[i] >> 4) & 0xf];
            out[2 * i + 1] = HEX[bytes[i] & 0xf];
        }
        return new String(out);
    }

    /** Message (Toast) puis rappel, sur le fil principal. */
    private static void post(Context app, String message, Runnable done) {
        new Handler(Looper.getMainLooper()).post(() -> {
            if (message != null) {
                Toast.makeText(app, message, Toast.LENGTH_LONG).show();
            }
            if (done != null) {
                done.run();
            }
        });
    }
}
