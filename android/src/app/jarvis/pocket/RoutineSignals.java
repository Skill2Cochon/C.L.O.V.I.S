package app.jarvis.pocket;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.time.LocalDate;
import java.util.TimeZone;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 1.57 : envoie au serveur les signaux qui peuvent lancer une routine : chargeur branché ou débranché, casque ou écouteurs
 * Bluetooth connectés ou déconnectés, premier déverrouillage du jour ({@code POST /api/routines/signal}). L'app écoute
 * toujours (aucune permission, quelques envois par jour) ; c'est le serveur qui dit « éteint ». Le Bluetooth est reconnu par
 * son TYPE ({@link RoutineSignalRules#audioKind}), jamais par son nom ni son adresse. Aucun contenu dans le journal.
 * Règles pures et bancs : {@link RoutineSignalRules}.
 */
final class RoutineSignals {
    private static final String TAG = "JarvisRoutine";
    private static final String PATH = "/api/routines/signal";
    private static final String PREFS = "jarvis_routine_signals";
    private static final String PREF_UNLOCK_DAY = "unlock_day";
    private static final long FLUSH_SLACK_MS = 50L;

    private final Context context;
    private final Handler main;
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> new Thread(r, "jarvis-routine-signal"));
    private final RoutineSignalRules.Debounce charger = new RoutineSignalRules.Debounce(RoutineSignalRules.CHARGER_STABLE_MS);
    private final RoutineSignalRules.Debounce headset = new RoutineSignalRules.Debounce(RoutineSignalRules.AUDIO_STABLE_MS);
    private final RoutineSignalRules.Debounce bluetooth = new RoutineSignalRules.Debounce(RoutineSignalRules.AUDIO_STABLE_MS);
    private final RoutineSignalRules.UnlockGate unlockGate = new RoutineSignalRules.UnlockGate();
    private final SharedPreferences prefs;
    private boolean started;
    private boolean initialAudioBatchSeen;
    private long lastUnlockPostMs = -1L;
    private volatile BooleanSupplier topoBusy = () -> false;
    /** 1.61 (G2) : suivi des événements d'une routine prise ({@code pris: true}) ; nul tant que rien n'est branché. */
    private volatile IntConsumer follow;

    private final BroadcastReceiver powerReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            String action = intent == null ? "" : intent.getAction();
            if (Intent.ACTION_POWER_CONNECTED.equals(action)) {
                offer(charger, "chargeur", "branche", "");
            } else if (Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
                offer(charger, "chargeur", "debranche", "");
            }
        }
    };

    private final AudioDeviceCallback audioCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            if (!initialAudioBatchSeen) {
                initialAudioBatchSeen = true;   // Android livre ici les appareils déjà présents à l'inscription
                Log.i(TAG, "appareils audio : lot initial ignoré (" + (added == null ? 0 : added.length) + ")");
                return;
            }
            handleDevices(added, "connecte");
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            handleDevices(removed, "deconnecte");
        }
    };

    RoutineSignals(Context context, Handler main) {
        this.context = context.getApplicationContext();
        this.main = main;
        this.prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    void start() {
        if (started) {
            return;
        }
        started = true;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                context.registerReceiver(powerReceiver, filter);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "chargeur : récepteur refusé (" + e.getClass().getSimpleName() + ")");
        }
        try {
            AudioManager audio = context.getSystemService(AudioManager.class);
            if (audio != null) {
                audio.registerAudioDeviceCallback(audioCallback, main);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "audio : rappel refusé (" + e.getClass().getSimpleName() + ")");
        }
    }

    void stop() {
        if (!started) {
            return;
        }
        started = false;
        try {
            context.unregisterReceiver(powerReceiver);
        } catch (RuntimeException e) {
            Log.w(TAG, "chargeur : récepteur déjà retiré");
        }
        try {
            AudioManager audio = context.getSystemService(AudioManager.class);
            if (audio != null) {
                audio.unregisterAudioDeviceCallback(audioCallback);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "audio : rappel déjà retiré");
        }
        main.removeCallbacksAndMessages(this);
        sender.shutdownNow();
    }

    /** 1.57 (M5) : le topo du matin joue-t-il ? (branché par {@link JarvisCore} ; faux tant que rien n'est branché). */
    void setTopoBusy(BooleanSupplier busy) {
        topoBusy = busy == null ? () -> false : busy;
    }

    /** 1.61 (G2) : branché par {@link JarvisCore} ({@code id -> runs().followSignal(id)}). */
    void setFollow(IntConsumer follow) {
        this.follow = follow;
    }

    /** Premier déverrouillage de la journée (appelé par {@code DeviceLockReporter}, fil principal). */
    void onUnlock() {
        String today = LocalDate.now().toString();
        long now = SystemClock.elapsedRealtime();
        if (!unlockGate.due(today, prefs.getString(PREF_UNLOCK_DAY, ""), lastUnlockPostMs, now)) {
            Log.i(TAG, "signal ignoré (deverrouillage_jour : rebond)");
            return;
        }
        if (!unlockGate.begin()) {
            Log.i(TAG, "signal ignoré (deverrouillage_jour : envoi déjà programmé)");
            return;
        }
        main.postAtTime(() -> finishUnlock(0L), this, SystemClock.uptimeMillis() + RoutineSignalRules.UNLOCK_DELAY_MS);
    }

    /** Fil principal : envoie le signal du déverrouillage, ou attend la fin du topo du matin (au plus 10 min). */
    private void finishUnlock(long waitedMs) {
        if (!started) {
            unlockGate.end();
            return;
        }
        if (DeviceLockReporter.lockedNow(context)) {
            unlockGate.end();
            Log.i(TAG, "signal ignoré (deverrouillage_jour : verrouillé)");
            return;
        }
        long next = RoutineSignalRules.UnlockDefer.next(topoBusyNow(), waitedMs);
        if (next == RoutineSignalRules.UnlockDefer.GIVE_UP) {
            unlockGate.end();
            Log.i(TAG, "signal ignoré (deverrouillage_jour : topo trop long)");
            return;
        }
        if (next != RoutineSignalRules.UnlockDefer.NOW) {
            main.postAtTime(() -> finishUnlock(waitedMs + next), this, SystemClock.uptimeMillis() + next);
            return;
        }
        unlockGate.end();
        lastUnlockPostMs = SystemClock.elapsedRealtime();
        send("deverrouillage_jour", "", "", true);
    }

    private boolean topoBusyNow() {
        try {
            return topoBusy.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void handleDevices(AudioDeviceInfo[] devices, String state) {
        if (devices == null) {
            return;
        }
        Set<String> kinds = new HashSet<>();
        for (AudioDeviceInfo info : devices) {
            String kind = info.isSink() ? RoutineSignalRules.audioKind(info.getType()) : null;   // jamais le nom ni l'adresse
            if (kind != null) {
                kinds.add(kind);
            }
        }
        for (String kind : kinds) {   // au plus un signal par genre et par lot
            offer("casque".equals(kind) ? headset : bluetooth, "audio", state, kind);
        }
    }

    private void offer(RoutineSignalRules.Debounce debounce, String type, String state, String genre) {
        long delay = "chargeur".equals(type) ? RoutineSignalRules.CHARGER_STABLE_MS : RoutineSignalRules.AUDIO_STABLE_MS;
        if (debounce.offer(state, SystemClock.elapsedRealtime())) {
            main.postAtTime(() -> flush(debounce, type, genre), this,
                    SystemClock.uptimeMillis() + delay + FLUSH_SLACK_MS);
        } else {
            Log.i(TAG, "signal ignoré (" + type + " : rebond)");
        }
    }

    private void flush(RoutineSignalRules.Debounce debounce, String type, String genre) {
        String state = debounce.due(SystemClock.elapsedRealtime());
        if (state != null && started) {
            send(type, state, genre, false);
        }
    }

    private void send(String type, String state, String genre, boolean unlock) {
        try {
            sender.execute(() -> post(type, state, genre, unlock));
        } catch (RejectedExecutionException e) {
            Log.i(TAG, "signal ignoré (" + type + " : arrêt)");
        }
    }

    /** Fil d'envoi. Aucun nouvel essai : un vieil événement serait faux (le déverrouillage repart au suivant). */
    private void post(String type, String state, String genre, boolean unlock) {
        String key = new PairingStore(context).key();
        if (key.isEmpty()) {
            Log.i(TAG, "signal ignoré (" + type + " : clé absente)");
            return;
        }
        String body = RoutineSignalRules.body(type, state, genre, privateOutput(), quietReason(),
                TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000);
        // 1.61 (G2) : dernier id d'événement lu AVANT le signal (une requête de plus par signal). Échec : le signal part
        // quand même, sans suivi.
        IntConsumer follower = follow;
        int sinceId = -1;
        if (follower != null) {
            try {
                sinceId = HeadlessRun.fetchServerLastId(key);
            } catch (IOException | JSONException | RuntimeException e) {
                Log.i(TAG, "signal : suivi impossible (" + e.getClass().getSimpleName() + ")");
            }
        }
        try {
            JarvisHttp.Response r = JarvisHttp.postJson(PATH, key, new JSONObject(body), Config.NOTIFY_TIMEOUT_MS);
            Log.i(TAG, "signal envoyé (" + type + ", statut " + r.status + ", raison " + RoutineSignalRules.reason(r.body) + ")");
            if (follower != null && sinceId >= 0 && RoutineSignalRules.follows(r.status, r.body)) {
                follower.accept(sinceId);
            }
            if (unlock && r.status == 202 && RoutineSignalRules.jourFait(r.body)) {
                prefs.edit().putString(PREF_UNLOCK_DAY, LocalDate.now().toString()).apply();
            }
        } catch (IOException | JSONException | RuntimeException e) {
            Log.i(TAG, "signal ignoré (" + type + " : envoi ko " + e.getClass().getSimpleName() + ")");
        }
    }

    private boolean privateOutput() {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) {
            return false;
        }
        AudioDeviceInfo[] outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        int[] types = new int[outputs.length];
        for (int i = 0; i < outputs.length; i++) {
            types[i] = outputs[i].getType();
        }
        return RoutineSignalRules.privateOutput(types);
    }

    /** Calme lu juste avant l'envoi, comme {@code TopoCoordinator.facts} : vibreur et silencieux comptent toujours. */
    private String quietReason() {
        AudioManager audio = context.getSystemService(AudioManager.class);
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        int mode = audio == null ? CopilotQuiet.MODE_NORMAL : audio.getMode();
        int ringer = audio == null ? CopilotQuiet.RINGER_MODE_NORMAL : audio.getRingerMode();
        int filter = notifications == null ? 0 : notifications.getCurrentInterruptionFilter();
        return CopilotQuiet.phoneReason(mode, ringer, filter);
    }
}
