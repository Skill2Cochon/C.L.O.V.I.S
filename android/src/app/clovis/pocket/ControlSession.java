package app.clovis.pocket;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/**
 * Coordonne l'état du contrôle visuel (aura de bord d'écran), l'icône barre d'état / notification Stop 1-tap,
 * et la priorité absolue à l'utilisateur en cas de reprise en main (2.15).
 */
final class ControlSession {
    private static final String TAG = "ClovisControl";
    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable TICK = ControlSession::onTick;

    private static Context appContext;
    private static boolean serverBusy;
    private static boolean serverAwaiting;
    private static String serverTool = "";
    private static long bridgeUntilMs;
    private static long previewUntilMs;
    private static long stoppedUntilMs;

    private ControlSession() {
    }

    /** Reçoit l'état de travail du serveur via /api/wait. */
    static void onServerWork(Context context, boolean busy, boolean awaiting, String tool) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            appContext = app;
            serverBusy = busy;
            serverAwaiting = awaiting;
            serverTool = tool == null ? "" : tool;
            applyLocked(app);
        }
    }

    /** Prolonge l'état de contrôle écran lorsqu'une action pont (/v1/tap, /v1/state…) s'exécute. */
    static void onBridgeScreenAction(Context context, String route) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            appContext = app;
            long now = SystemClock.elapsedRealtime();
            if (now >= stoppedUntilMs) {
                bridgeUntilMs = now + ControlState.BRIDGE_LEASE_MS;
                serverTool = route == null ? serverTool : route;
            }
            applyLocked(app);
        }
    }

    /** Lève un arrêt prioritaire si l'utilisateur vient de couper ou de reprendre la main sur l'écran. */
    static void checkUserPriority(Context context) throws PhoneActions.Failure {
        synchronized (LOCK) {
            appContext = context.getApplicationContext();
            long now = SystemClock.elapsedRealtime();
            ControlState.View view = ControlState.decide(
                    serverBusy, serverAwaiting, serverTool,
                    bridgeUntilMs, previewUntilMs, stoppedUntilMs, now);
            if (view.blockScreenActions) {
                throw new PhoneActions.Failure("stopped", AppLocale.t(R.string.err_user_takeover));
            }
        }
    }

    /** Déclenché quand le doigt de l'utilisateur interrompt un geste d'accessibilité ({@code onCancelled}). */
    static void onUserTakeover(Context context) {
        Context app = context.getApplicationContext();
        boolean shouldTriggerStop;
        synchronized (LOCK) {
            appContext = app;
            long now = SystemClock.elapsedRealtime();
            shouldTriggerStop = now >= stoppedUntilMs && (serverBusy || now < bridgeUntilMs);
        }
        onUserStopped(app);
        if (!shouldTriggerStop) {
            return;
        }
        Log.i(TAG, "reprise en main utilisateur : geste interrompu, arrêt immédiat");
        WakeBus.ServiceHook hook = WakeBus.activeHook();
        if (hook != null) {
            hook.onStopRequested();
            return;
        }
        WakeBus.silenceAllVoices();
        final String key = new PairingStore(app).key();
        if (!key.isEmpty()) {
            new Thread(() -> {
                try {
                    ClovisHttp.postJson("/api/stop", key, new JSONObject().put("silence", true), Config.HTTP_TIMEOUT_MS);
                } catch (IOException | JSONException e) {
                    Log.w(TAG, "arrêt reprise en main non transmis : " + e.getClass().getSimpleName());
                }
            }, "clovis-takeover-stop").start();
        }
    }

    /** Coupe immédiatement aura, notification active et gestes en file après action Stop de l'utilisateur. */
    static void onUserStopped(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            appContext = app;
            long now = SystemClock.elapsedRealtime();
            serverBusy = false;
            serverAwaiting = false;
            serverTool = "";
            bridgeUntilMs = 0L;
            stoppedUntilMs = now + ControlState.USER_STOP_BARRIER_MS;
            applyLocked(app);
        }
    }

    /** Lance un aperçu du halo de 3 s depuis Réglages → Apparence. */
    static boolean preview(Context context) {
        Context app = context.getApplicationContext();
        boolean shown = ControlAuraOverlay.preview(app, 3000L);
        if (!shown) {
            return false;
        }
        synchronized (LOCK) {
            appContext = app;
            previewUntilMs = SystemClock.elapsedRealtime() + 3000L;
            scheduleTickLocked();
        }
        return true;
    }

    static void onAccessibilityConnected(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            appContext = app;
            applyLocked(app);
        }
    }

    static void resetAll(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            appContext = app;
            serverBusy = false;
            serverAwaiting = false;
            serverTool = "";
            bridgeUntilMs = 0L;
            previewUntilMs = 0L;
            stoppedUntilMs = 0L;
        }
        MAIN.removeCallbacks(TICK);
        ControlAuraOverlay.detachAll();
        ControlNotifier.cancel(app);
    }

    private static void onTick() {
        Context app;
        synchronized (LOCK) {
            app = appContext;
            if (app != null) {
                applyLocked(app);
            }
        }
    }

    private static void applyLocked(Context app) {
        long now = SystemClock.elapsedRealtime();
        ControlState.View view = ControlState.decide(
                serverBusy, serverAwaiting, serverTool,
                bridgeUntilMs, previewUntilMs, stoppedUntilMs, now);
        ControlAuraOverlay.setActive(app, view.showAura);
        if (view.showNotice) {
            ControlNotifier.show(app, view.screenControl, view.tool);
        } else {
            ControlNotifier.cancel(app);
        }
        scheduleTickLocked();
    }

    private static void scheduleTickLocked() {
        MAIN.removeCallbacks(TICK);
        long now = SystemClock.elapsedRealtime();
        long next = Long.MAX_VALUE;
        if (bridgeUntilMs > now) {
            next = Math.min(next, bridgeUntilMs);
        }
        if (previewUntilMs > now) {
            next = Math.min(next, previewUntilMs);
        }
        if (stoppedUntilMs > now) {
            next = Math.min(next, stoppedUntilMs);
        }
        if (next < Long.MAX_VALUE) {
            MAIN.postDelayed(TICK, Math.max(10L, next - now + 15L));
        }
    }
}
