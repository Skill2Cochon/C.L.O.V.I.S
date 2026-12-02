package app.jarvis.pocket;

import android.content.Context;
import android.util.Log;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sonde des essais C1 à C5 (1.36, lot 3b), lancée seulement par {@link ListenProbeReceiver} (ordre adb). Ouvre le micro
 * choisi pendant 1 à 20 s, calcule {@link ListenProbeStats} et écrit UNE ligne de journal faite de nombres et
 * d'étiquettes d'une liste fermée : aucun son gardé, aucune transcription, aucun appel serveur. Notification visible
 * pendant la mesure. Refusée si une séance d'écoute est en cours ou si une autre mesure tourne. La veille rend le micro
 * (comme pour une vraie séance) et le reprend à la fin, quelle que soit la fin.
 */
final class ListenProbe {
    static final int MAX_SECONDS = 20;
    private static final String TAG = "JarvisListen";
    private static final List<String> SOURCES = Arrays.asList("VOICE_RECOGNITION", "UNPROCESSED", "MIC",
            "VOICE_COMMUNICATION", "CAMCORDER", "DEFAULT");
    private static final List<String> MICS = Arrays.asList("haut", "bas", "defaut");

    private final Context context;
    private final ListenDriver.Host host;
    private final ListenEnv env;
    private final ListenNotifier notifier;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile boolean stopped;
    private volatile ListenAudio current;

    ListenProbe(Context context, ListenDriver.Host host, ListenEnv env, ListenNotifier notifier) {
        this.context = context;
        this.host = host;
        this.env = env;
        this.notifier = notifier;
    }

    /** Vrai si la mesure est lancée. {@code busy} : une séance d'écoute existe déjà. */
    boolean start(String source, String mic, int seconds, boolean busy) {
        String s = source == null || source.isEmpty() ? "VOICE_RECOGNITION" : source;
        String m = mic == null || mic.isEmpty() ? "defaut" : mic;
        // Le drapeau d'abord, la vérification ensuite : une séance qui démarre en même temps voit « mesure en cours ».
        if (stopped || !SOURCES.contains(s) || !MICS.contains(m) || !running.compareAndSet(false, true)) {
            Log.i(TAG, "sonde : refusée");
            return false;
        }
        if (busy) {
            running.set(false);
            Log.i(TAG, "sonde : refusée (séance en cours)");
            return false;
        }
        int secs = Math.max(1, Math.min(MAX_SECONDS, seconds));
        Thread t = new Thread(() -> measure(s, m, secs), "jarvis-listen-probe");
        t.setDaemon(true);
        t.start();
        return true;
    }

    /** Mesure en cours : le pilote refuse alors tout démarrage de séance (un seul détenteur du micro). */
    boolean running() {
        return running.get();
    }

    /** Service détruit : la mesure s'arrête et le micro est rendu tout de suite. */
    void shutdown() {
        stopped = true;
        ListenAudio audio = current;
        if (audio != null) {
            audio.close();
        }
    }

    private void measure(String source, String mic, int seconds) {
        ListenAudio audio = new ListenAudio();
        current = audio;
        boolean announced = false;
        try {
            WakeBus.listening = true;
            host.listeningChanged(true);
            if (!host.awaitStandbyStopped() || stopped) {
                Log.i(TAG, "sonde : la veille n'a pas rendu le micro");
                return;
            }
            notifier.probe(true);
            announced = true;
            if (!audio.openProbe(context, source, mic)) {
                Log.i(TAG, "sonde : micro non ouvert (source " + source + ", micro " + mic + ")");
                return;
            }
            ListenProbeStats stats = new ListenProbeStats();
            short[] block = new short[ListenTuning.BLOCK_SAMPLES];
            int mode = env.audioMode();
            String output = env.output().name();
            long start = env.nowMs();
            long end = start + seconds * 1000L;
            while (!stopped && env.nowMs() < end && audio.read(block)) {
                stats.add(block, block.length);
            }
            Log.i(TAG, stats.line(source, mic, output, mode, env.nowMs() - start));
        } catch (RuntimeException e) {
            Log.w(TAG, "sonde : erreur (" + e.getClass().getSimpleName() + ")");
        } finally {
            audio.close();
            current = null;
            if (announced) {
                notifier.probe(false);
            }
            WakeBus.listening = false;
            host.listeningChanged(false);
            running.set(false);
        }
    }
}
