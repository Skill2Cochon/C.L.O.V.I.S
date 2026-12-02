package app.clovis.pocket;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.util.Log;

/**
 * Service de premier plan {@code microphone}, COURT (1.48, L4) : il ne vit que la durée d'un appel. Il est démarré par
 * {@link ListenCalls} (événement d'appel vu par {@code MessageListener} ou changement de mode audio) et arrêté à la fin de
 * l'appel ; il ne contient aucune règle et ne touche pas au micro lui-même : il donne seulement à l'app le statut de
 * premier plan que demande Android pour garder le micro d'une écoute d'appel. Android peut refuser le démarrage depuis
 * l'arrière-plan : la cause est alors tracée {@code REFUS raison=service} et l'écoute continue sans lui. Non exporté.
 */
public final class CallListenService extends Service {
    private static final String TAG = "ClovisListen";
    private static volatile boolean running;

    static boolean running() {
        return running;
    }

    /** Demande de démarrage ; faux si Android refuse (tracé). Fil principal. */
    static boolean begin(Context context) {
        try {
            context.startForegroundService(new Intent(context, CallListenService.class));
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "appel : service refusé par Android (" + e.getClass().getSimpleName() + ")");
            ListenTrace.shared().refus(ListenTrace.Refus.SERVICE, -1);
            return false;
        }
    }

    static void end(Context context) {
        try {
            context.stopService(new Intent(context, CallListenService.class));
        } catch (RuntimeException e) {
            Log.w(TAG, "appel : arrêt du service (" + e.getClass().getSimpleName() + ")");
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(WakeNotifier.ID_CALL_LISTEN, WakeNotifier.callListening(this),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            running = true;
            Log.i(TAG, "appel : service de premier plan lancé");
        } catch (RuntimeException e) {
            Log.w(TAG, "appel : service de premier plan refusé (" + e.getClass().getSimpleName() + ")");
            ListenTrace.shared().refus(ListenTrace.Refus.SERVICE, -1);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        Log.i(TAG, "appel : service de premier plan arrêté");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
