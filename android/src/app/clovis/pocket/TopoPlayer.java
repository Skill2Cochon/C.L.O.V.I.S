package app.clovis.pocket;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.audiofx.Visualizer;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.IOException;

/**
 * Lecteur du topo (1.51) : {@link MediaPlayer} sur un fichier privé, flux MÉDIA (USAGE_MEDIA, CONTENT_TYPE_SPEECH), jamais
 * le flux d'alarme. Focus audio GAIN ; pas de verrou d'éveil (permission non ajoutée). Dit à son écouteur : fin, erreur,
 * perte ou retour du focus, bruit (casque débranché). Fil principal seulement.
 */
final class TopoPlayer {
    private static final String TAG = "ClovisTopo";
    /** 2.10 : niveau de la voix du topo pour la page, relevé toutes les 65 ms (comme la voix de Clovis). */
    private static final long LEVEL_POLL_MS = 65;
    private static final long LEVEL_IDLE_MS = 250;

    interface Listener {
        void onEnded();

        void onError();

        void onFocusLost(boolean permanent);

        void onFocusGained();

        void onNoisy();
    }

    private final Context context;
    private final Handler main;
    private final Listener listener;
    private final AudioManager audio;
    private MediaPlayer player;
    private TopoScriptPlayer scriptPlayer;
    private AudioFocusRequest focus;
    private boolean noisyRegistered;
    private final AudioLevels.Channel levelChannel = new AudioLevels.Channel(AudioLevels.SOURCE_TOPO);
    private final Visualizer.MeasurementPeakRms measurement = new Visualizer.MeasurementPeakRms();
    private final Runnable levelPoll = this::pollLevel;
    private Visualizer visualizer;
    private boolean probing;
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            if (intent != null && AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                listener.onNoisy();
            }
        }
    };

    TopoPlayer(Context context, Handler main, Listener listener) {
        this.context = context.getApplicationContext();
        this.main = main;
        this.listener = listener;
        this.audio = this.context.getSystemService(AudioManager.class);
    }

    /** Prépare le fichier, prend le focus, se place à {@code fromS} et démarre. Faux si quelque chose échoue. */
    boolean start(File file, int fromS) {
        release();
        if (TopoScriptPlayer.isScript(file)) {
            if (!requestFocus()) {
                return false;
            }
            TopoScriptPlayer sp = new TopoScriptPlayer(context, main, listener);
            if (!sp.start(file, fromS)) {
                abandonFocus();
                return false;
            }
            scriptPlayer = sp;
            registerNoisy();
            return true;
        }
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(attributes());
            mp.setDataSource(file.getPath());
            mp.setOnCompletionListener(m -> {
                stopLevelProbe();
                listener.onEnded();
            });
            mp.setOnErrorListener((m, what, extra) -> {
                stopLevelProbe();
                listener.onError();
                return true;
            });
            mp.prepare();
            if (!requestFocus()) {
                mp.release();
                return false;
            }
            player = mp;
            int from = Math.max(0, Math.min(fromS * 1000, Math.max(0, mp.getDuration() - 1000)));
            if (from > 0) {
                mp.seekTo(from);
            }
            mp.start();
            registerNoisy();
            startLevelProbe();
            return true;
        } catch (IOException | IllegalStateException | SecurityException e) {
            Log.w(TAG, "topo : lecteur refusé (" + e.getClass().getSimpleName() + ")");
            player = null;
            try {
                mp.release();
            } catch (RuntimeException ignored) {
                // déjà libéré
            }
            abandonFocus();
            return false;
        }
    }

    /** Reprend à {@code fromS} ; faux si le focus est refusé. */
    boolean resume(int fromS) {
        if (scriptPlayer != null) {
            if (!requestFocus()) {
                return false;
            }
            if (scriptPlayer.resume(fromS)) {
                registerNoisy();
                return true;
            }
            return false;
        }
        if (player == null || !requestFocus()) {
            return false;
        }
        try {
            player.seekTo(Math.max(0, fromS) * 1000);
            player.start();
            registerNoisy();
            startLevelProbe();
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    void pause() {
        stopLevelProbe();
        if (scriptPlayer != null) {
            scriptPlayer.pause();
            return;
        }
        if (player != null) {
            try {
                player.pause();
            } catch (IllegalStateException ignored) {
                // lecteur déjà arrêté
            }
        }
    }

    boolean isPlaying() {
        if (scriptPlayer != null) {
            return scriptPlayer.isPlaying();
        }
        try {
            return player != null && player.isPlaying();
        } catch (IllegalStateException e) {
            return false;
        }
    }

    int positionS() {
        if (scriptPlayer != null) {
            return scriptPlayer.positionS();
        }
        try {
            return player == null ? 0 : player.getCurrentPosition() / 1000;
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    /** "hautparleur", "casque" ou "bluetooth" (type seulement, jamais le nom d'un appareil). */
    String outputKind() {
        try {
            AudioDeviceInfo d = player == null ? null : player.getRoutedDevice();
            if (d == null) {
                return "hautparleur";
            }
            switch (d.getType()) {
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                case AudioDeviceInfo.TYPE_BLE_HEADSET:
                case AudioDeviceInfo.TYPE_BLE_SPEAKER:
                    return "bluetooth";
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                    return "casque";
                default:
                    return "hautparleur";
            }
        } catch (RuntimeException e) {
            return "hautparleur";
        }
    }

    /** Arrête, libère le lecteur, rend le focus. */
    void release() {
        stopLevelProbe();
        unregisterNoisy();
        TopoScriptPlayer sp = scriptPlayer;
        scriptPlayer = null;
        if (sp != null) {
            sp.release();
        }
        MediaPlayer mp = player;
        player = null;
        if (mp != null) {
            try {
                mp.stop();
            } catch (IllegalStateException ignored) {
                // pas démarré
            }
            mp.release();
        }
        abandonFocus();
    }

    // ---- niveau de la voix du topo (2.10) : un nombre 0..1 pour la page, jamais un échantillon ni une valeur au journal

    private void startLevelProbe() {
        if (probing || scriptPlayer != null) {   // la voix locale a son propre rythme (frontières de mots)
            return;
        }
        probing = true;
        main.postDelayed(levelPoll, LEVEL_POLL_MS);
    }

    private void stopLevelProbe() {
        probing = false;
        main.removeCallbacks(levelPoll);
        closeVisualizer();
        levelChannel.finish();
    }

    private void pollLevel() {
        if (!probing || player == null) {
            return;
        }
        if (!isPlaying()) {
            stopLevelProbe();
            return;
        }
        if (!AudioLevels.pageListening()) {   // page absente : aucun Visualizer ouvert, on regarde à nouveau dans un instant
            closeVisualizer();
            levelChannel.finish();
            main.postDelayed(levelPoll, LEVEL_IDLE_MS);
            return;
        }
        if (visualizer == null) {
            openVisualizer();
        }
        if (visualizer != null) {
            try {
                if (visualizer.getMeasurementPeakRms(measurement) == Visualizer.SUCCESS) {
                    levelChannel.offer(LevelMeter.fromMillibels(measurement.mRms), SystemClock.elapsedRealtime());
                }
            } catch (RuntimeException e) {
                closeVisualizer();   // mesure impossible : la page garde son lecteur, sans animation réelle
            }
        }
        main.postDelayed(levelPoll, LEVEL_POLL_MS);
    }

    private void openVisualizer() {
        MediaPlayer mp = player;
        if (mp == null) {
            return;
        }
        Visualizer v = null;
        try {
            int session = mp.getAudioSessionId();
            if (session <= 0) {   // jamais la sortie générale (session 0)
                return;
            }
            v = new Visualizer(session);
            v.setMeasurementMode(Visualizer.MEASUREMENT_MODE_PEAK_RMS);
            if (v.setEnabled(true) != Visualizer.SUCCESS) {
                v.release();
                return;
            }
            visualizer = v;
        } catch (RuntimeException e) {
            if (v != null) {
                try {
                    v.release();
                } catch (RuntimeException ignored) {
                    // déjà libéré
                }
            }
        }
    }

    private void closeVisualizer() {
        Visualizer v = visualizer;
        visualizer = null;
        if (v != null) {
            try {
                v.setEnabled(false);
            } catch (RuntimeException ignored) {
                // déjà coupé
            }
            try {
                v.release();
            } catch (RuntimeException ignored) {
                // déjà libéré
            }
        }
    }

    private static AudioAttributes attributes() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    }

    private boolean requestFocus() {
        if (audio == null) {
            return false;
        }
        if (focus == null) {
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes())
                    .setOnAudioFocusChangeListener(this::onFocusChange, main).build();
        }
        return audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonFocus() {
        if (audio != null && focus != null) {
            audio.abandonAudioFocusRequest(focus);
        }
        focus = null;
    }

    private void onFocusChange(int change) {
        if (change == AudioManager.AUDIOFOCUS_GAIN) {
            listener.onFocusGained();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS) {
            listener.onFocusLost(true);
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            listener.onFocusLost(false);
        }
    }

    private void registerNoisy() {
        if (!noisyRegistered) {
            IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(noisy, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                context.registerReceiver(noisy, filter);
            }
            noisyRegistered = true;
        }
    }

    private void unregisterNoisy() {
        if (noisyRegistered) {
            try {
                context.unregisterReceiver(noisy);
            } catch (IllegalArgumentException ignored) {
                // déjà retiré
            }
            noisyRegistered = false;
        }
    }
}
