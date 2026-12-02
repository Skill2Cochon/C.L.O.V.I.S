package app.clovis.pocket;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * État du téléphone lu par la boucle d'écoute muette (1.36, lot 3b) : implémentation Android de {@link ListenPorts.Env}.
 * Lectures seulement, rien n'est changé ; en particulier la sortie audio n'est JAMAIS modifiée par Clovis (il propose le
 * haut-parleur, l'utilisateur choisit). Fil de la boucle seulement. Aucune valeur n'est journalisée ici.
 */
final class ListenEnv implements ListenPorts.Env {
    /** Ce que l'environnement demande au service et aux réglages. */
    interface Source {
        boolean parakeetReady();

        boolean serverBusy();

        ListenSettings settings();

        /** Paquet de l'appel en cours (vide si inconnu). */
        String callPackage();

        boolean micTaken();

        /** Session audio du micro de l'écoute de Clovis, -1 si fermé (son enregistrement ne compte pas comme « autre appli »). */
        default int micSession() {
            return -1;
        }
    }

    private final Context context;
    private final Source source;
    private final AudioManager audio;

    ListenEnv(Context context, Source source) {
        this.context = context.getApplicationContext();
        this.source = source;
        this.audio = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
    }

    @Override
    public long nowMs() {
        return SystemClock.elapsedRealtime();
    }

    @Override
    public int audioMode() {
        return audio == null ? AudioManager.MODE_NORMAL : audio.getMode();
    }

    /**
     * Sortie de l'appel (API 30 : pas de périphérique de communication). Haut-parleur allumé, sinon Bluetooth ou casque
     * filaire branché, sinon écouteur. Heuristique à valider aux essais C3 et C5.
     */
    @Override
    public CallRoute.Output output() {
        if (audio == null) {
            return CallRoute.Output.UNKNOWN;
        }
        if (audio.isSpeakerphoneOn()) {
            return CallRoute.Output.SPEAKER;
        }
        CallRoute.Output plugged = CallRoute.Output.EARPIECE;
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            CallRoute.Output o = CallRoute.outputFromAndroidType(d.getType());
            if (o == CallRoute.Output.BLUETOOTH) {
                return o;
            }
            if (o == CallRoute.Output.WIRED) {
                plugged = o;
            }
        }
        return plugged;
    }

    @Override
    public boolean micTaken() {
        return source.micTaken();
    }

    @Override
    public int batteryPct() {
        BatteryManager b = context.getSystemService(BatteryManager.class);
        return b == null ? -1 : b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
    }

    @Override
    public boolean charging() {
        BatteryManager b = context.getSystemService(BatteryManager.class);
        return b != null && b.isCharging();
    }

    @Override
    public int thermalStatus() {
        PowerManager p = context.getSystemService(PowerManager.class);
        return p == null ? 0 : p.getCurrentThermalStatus();
    }

    /** Notifications permises ET canal de l'écoute pas coupé : sans cela l'écoute serait invisible. */
    @Override
    public boolean notificationVisible() {
        NotificationManager m = context.getSystemService(NotificationManager.class);
        if (m == null || ListenHub.noticeHidden || !m.areNotificationsEnabled()) {
            return false;
        }
        ListenNotifier.ensureChannel(context);
        NotificationChannel c = m.getNotificationChannel(ListenNotifier.CHANNEL);
        return c != null && c.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    @Override
    public boolean parakeetReady() {
        return source.parakeetReady();
    }

    @Override
    public boolean serverBusy() {
        return source.serverBusy();
    }

    /**
     * Appel d'une appli choisie ET service d'accessibilité de Clovis relié : sans lui Android rend du silence au micro
     * pendant un appel. (L'état d'armement n'a qu'un drapeau « paquet » ; la cause exacte va au journal par le pilote.)
     */
    @Override
    public boolean callPackageSafe() {
        String pkg = source.callPackage();
        return !pkg.isEmpty() && source.settings().apps.contains(pkg) && ClovisAccessibilityService.connected();
    }

    @Override
    public boolean accessibilityOn() {
        return ClovisAccessibilityService.connected();
    }

    /**
     * La pièce est fermée pendant tout appel : un avis d'appel d'une appli quelconque est présent, ou une autre appli
     * enregistre en mode communication (sans permission : {@code getActiveRecordingConfigurations}).
     */
    @Override
    public boolean roomBlocked() {
        if (!ListenHub.callNotices().isEmpty()) {
            return true;
        }
        try {
            if (audio != null) {
                int mine = source.micSession();
                for (AudioRecordingConfiguration c : audio.getActiveRecordingConfigurations()) {
                    if (mine > 0 && c.getClientAudioSessionId() == mine) {
                        continue;     // l'enregistrement de Clovis lui-même (si un essai passe en VOICE_COMMUNICATION)
                    }
                    if (c.getClientAudioSource() == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
                        return true;
                    }
                }
            }
        } catch (RuntimeException e) {
            return false;
        }
        return false;
    }

    @Override
    public int maxMin() {
        return source.settings().maxMin;
    }

    @Override
    public int silenceMin() {
        return source.settings().silenceMin;
    }
}
