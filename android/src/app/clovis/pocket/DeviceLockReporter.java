package app.clovis.pocket;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Dit au serveur si le téléphone est verrouillé ({@code POST /api/device/lock}, spec 1.17 §1) : écran éteint = verrouillé
 * (le verrou réel peut arriver plus tard, on ne prend pas ce risque), {@code USER_PRESENT} = déverrouillé, plus l'état
 * au démarrage. LECTURE SEULE : rien ici ne verrouille ni ne déverrouille. Récepteur dynamique, enregistré par
 * {@link WakeService}. 1.32 : au déverrouillage, la carte d'accord neutre est remplacée par la carte complète
 * ({@link WakeNotifier#refreshConfirm}) ; à l'extinction de l'écran, une carte complète repasse en neutre
 * ({@link WakeNotifier#hideConfirmOnScreenOff}).
 */
final class DeviceLockReporter {
    private static final String TAG = "ClovisWake";
    private static final String PATH = "/api/device/lock";

    /** Dernier état reçu par le serveur, partagé entre le récepteur et le sondage de la boîte d'envoi. */
    private static final LockSync SYNC = new LockSync();

    /**
     * Un seul envoi à la fois, de bout en bout (lecture de l'état + POST), quel que soit le fil : sans cela un état
     * lu « déverrouillé » par le sondage pouvait arriver au serveur APRÈS le « verrouillé » de l'extinction.
     */
    private static final Object SEND_LOCK = new Object();

    /** 1.59 : instant (elapsedRealtime) de la dernière lecture de l'état, tous chemins confondus ; -1 = jamais. */
    private static volatile long lastCheckMs = -1L;

    private final Context context;
    private final ExecutorService poster = Executors.newSingleThreadExecutor(r -> new Thread(r, "clovis-lock"));
    /** 1.59 : fil du rattrapage rapide, ni le fil principal ni celui du micro. */
    private final ScheduledExecutorService pulseExec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "clovis-lock-pulse");
        t.setDaemon(true);
        return t;
    });
    private final LockPulse pulse = new LockPulse();
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            String action = intent == null ? "" : intent.getAction();
            Log.i(TAG, "verrou : diffusion " + LockPulse.broadcastName(action) + " reçue");
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                report(true, LockPulse.SRC_BROADCAST);
                WakeNotifier.hideConfirmOnScreenOff(context);
                fireScreen();
            } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                report(false, LockPulse.SRC_BROADCAST);
                WakeNotifier.refreshConfirm(context);
                WidgetMascot.refreshAll(context, null);
                fireScreen();
                fireUnlock();
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                // Écran rallumé sans verrou (délai de grâce) : pas de USER_PRESENT, mais la carte peut se montrer en entier.
                // L'état réel est lu et envoyé sur le fil d'envoi (1.34 : avant, SCREEN_ON ne postait rien).
                reportActual();
                WakeNotifier.refreshConfirm(context);
                fireScreen();
            }
        }
    };
    private boolean registered;
    /**
     * 1.42 : rappel d'écran (SCREEN_ON / SCREEN_OFF / USER_PRESENT), fil principal. DÉSARMÉ par défaut (null) : en
     * continuous, personne ne s'y abonne et rien de plus ne tourne qu'en 1.41. Armé par le service en conditional seulement.
     */
    private volatile Runnable screenCallback;
    /** 1.57 : abonnés au déverrouillage ({@code USER_PRESENT} seul), fil principal : le topo (1.51) et les routines. */
    private final UnlockFanout unlockFanout = new UnlockFanout();

    DeviceLockReporter(Context context) {
        this.context = context.getApplicationContext();
    }

    /** État courant : verrou affiché ou écran éteint. */
    static boolean lockedNow(Context context) {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        return LockSync.lockedNow(keyguard != null, keyguard != null && keyguard.isKeyguardLocked(),
                power != null, power != null && power.isInteractive());
    }

    /** 1.42 : état d'écran pour {@link MicPlan} : allumé ET sans écran de verrouillage affiché (pas isDeviceLocked). */
    static MicPlan.Screen screenNow(Context context) {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        boolean interactive = power != null && power.isInteractive();
        boolean keyguardLocked = keyguard != null && keyguard.isKeyguardLocked();
        return MicPlan.Screen.of(interactive, keyguardLocked);
    }

    /** 1.42 : arme (rappel non nul) ou désarme (null) le rappel d'écran. Fil principal. */
    void setScreenCallback(Runnable callback) {
        screenCallback = callback;
    }

    /** 1.57 : ajoute un abonné au déverrouillage (remplace le rappel unique de la 1.51). Fil principal. */
    void addUnlockCallback(Runnable callback) {
        unlockFanout.add(callback);
    }

    private void fireUnlock() {
        int failures = unlockFanout.fire();
        if (failures > 0) {
            Log.w(TAG, "déverrouillage : " + failures + " abonné(s) en échec");
        }
    }

    private void fireScreen() {
        Runnable callback = screenCallback;
        if (callback != null) {
            callback.run();
        }
    }

    void start() {
        if (registered) {
            return;
        }
        // 1.59 : le rattrapage rapide démarre AVANT le récepteur et n'en dépend pas (récepteur refusé ou jamais remis).
        startPulse();
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
            registered = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "verrou : récepteur refusé (" + e.getClass().getSimpleName() + ")");
        }
        report(lockedNow(context), LockPulse.SRC_START);
    }

    /** 1.59 : un tour toutes les 20 s (au repos écran éteint et « verrouillé » déjà reçu), fil {@code clovis-lock-pulse}. */
    private void startPulse() {
        if (pulse.start()) {
            schedulePulse(LockPulse.FAST_MS);
        }
    }

    private void schedulePulse(long delayMs) {
        if (!pulse.active()) {
            return;
        }
        try {
            pulseExec.schedule(this::pulseTick, delayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            Log.i(TAG, "verrou : rattrapage arrêté (service arrêté)");
        }
    }

    private void pulseTick() {
        if (!pulse.active()) {
            return;   // arrêt propre : un tour déjà planifié ne fait rien et ne se replanifie pas
        }
        // 1.61 (F1) : la replanification est dans un finally (LockPulse.runThenReschedule), même sur une Error.
        LockPulse.runThenReschedule(this::pulseBody, this::schedulePulse, LockPulse.FAST_MS);
    }

    /** Corps d'un tour : rend le délai avant le suivant. Une Error est journalisée (classe seule) puis relancée. */
    private long pulseBody() {
        try {
            long now = SystemClock.elapsedRealtime();
            long seen = lastCheckMs;
            int decision = LockPulse.decide(now, seen, () -> isInteractive(context), SYNC.lastOk());
            if (decision == LockPulse.TICK_SYNC) {
                syncNow(context, LockPulse.SRC_PULSE);
            }
            return LockPulse.delayAfter(decision, now, seen);
        } catch (RuntimeException e) {
            Log.w(TAG, "verrou : rattrapage en échec (" + e.getClass().getSimpleName() + ")");
            return LockPulse.FAST_MS;
        } catch (Error e) {
            Log.w(TAG, "verrou : rattrapage en échec grave (" + e.getClass().getSimpleName() + ")");
            throw e;
        }
    }

    private static boolean isInteractive(Context context) {
        PowerManager power = context.getSystemService(PowerManager.class);
        return power != null && power.isInteractive();
    }

    void stop() {
        pulse.stop();
        pulseExec.shutdownNow();
        if (registered) {
            try {
                context.unregisterReceiver(receiver);
            } catch (IllegalArgumentException e) {
                Log.w(TAG, "verrou : récepteur déjà retiré");
            }
            registered = false;
        }
        screenCallback = null;
        unlockFanout.clear();
        poster.shutdownNow();
    }

    private void report(boolean locked, String source) {
        try {
            poster.execute(() -> post(context, locked, source));
        } catch (RejectedExecutionException e) {
            Log.i(TAG, "verrou : envoi refusé (service arrêté)");
        }
    }

    private void reportActual() {
        try {
            poster.execute(() -> {
                synchronized (SEND_LOCK) {
                    lastCheckMs = SystemClock.elapsedRealtime();
                    post(context, SYNC.atScreenOn(lockedNow(context)), LockPulse.SRC_BROADCAST);
                }
            });
        } catch (RejectedExecutionException e) {
            Log.i(TAG, "verrou : envoi refusé (service arrêté)");
        }
    }

    /** Serveur vu pour la première fois ou redémarré : il ne sait rien, on renvoie l'état réel. Fil appelant. */
    static void postNow(Context context) {
        synchronized (SEND_LOCK) {
            SYNC.forget();
            lastCheckMs = SystemClock.elapsedRealtime();
            post(context, lockedNow(context), LockPulse.SRC_POLL);
        }
    }

    /** Un tour de sondage : envoie l'état réel s'il diffère du dernier état reçu avec succès. Fil appelant. */
    static void syncNow(Context context) {
        syncNow(context, LockPulse.SRC_POLL);
    }

    /** Idem, avec la source journalisée (sondage de la boîte d'envoi ou rattrapage rapide). Rien ne part si inchangé. */
    static void syncNow(Context context, String source) {
        synchronized (SEND_LOCK) {
            lastCheckMs = SystemClock.elapsedRealtime();
            Boolean state = SYNC.atPoll(lockedNow(context));
            if (state != null) {
                post(context, state, source);
            }
        }
    }

    /** Un résultat de tâche a aussi donné l'état du verrou au serveur : le retenir (sinon le sondage l'ignore). */
    static void resultSent(boolean locked, int status) {
        SYNC.sent(locked, LockSync.ok(status));
    }

    /**
     * SEND_LOCK reste tenu pendant l'appel HTTP (borné à NOTIFY_TIMEOUT_MS, 127.0.0.1) : le protocole n'a pas de numéro
     * d'ordre, deux envois simultanés pourraient arriver inversés au serveur (« déverrouillé » avant « verrouillé »).
     */
    private static void post(Context context, boolean locked, String source) {
        String key = new PairingStore(context).key();
        if (key.isEmpty()) {
            Log.i(TAG, "verrou : envoi sans clé d'appairage (source " + source + ")");
            return;
        }
        synchronized (SEND_LOCK) {
            int status = 0;
            long begin = SystemClock.elapsedRealtime();
            try {
                ClovisHttp.Response r = ClovisHttp.postJson(PATH, key, new JSONObject().put("locked", locked),
                        Config.NOTIFY_TIMEOUT_MS);
                status = r.status;
            } catch (IOException | JSONException | RuntimeException e) {
                status = 0;
            }
            long took = SystemClock.elapsedRealtime() - begin;
            SYNC.sent(locked, LockSync.ok(status));
            Log.i(TAG, "verrou : locked=" + locked + " statut=" + status + " source=" + source + " durée=" + took + " ms");
        }
    }
}
