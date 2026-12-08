package app.clovis.pocket;

import android.content.Context;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Version 0 du topo autonome : joue l'échantillon d'écoute ({@link TopoSample}) avec les deux voix choisies par
 * {@link TopoVoices}, réplique par réplique (QUEUE_ADD), avec son PROPRE TextToSpeech (une seule instance à la fois,
 * libérée à la fin ou à l'arrêt). Avant la lecture, une réplique de chaque voix passe par {@code synthesizeToFile} dans le
 * cache privé : format, durée et octets sont relevés au journal, puis le fichier est supprimé.
 *
 * <p>Ne passe volontairement ni par VoiceRoute ni par les attributs audio du moteur : c'est un essai d'écoute sur le flux
 * multimédia par défaut, avec un focus audio transitoire. Tous les travaux du moteur se font sur un fil de travail ; le
 * fil principal ne fait que démarrer, arrêter et afficher. {@link #play} et {@link #stop} s'appellent sur le fil principal.
 * Journal : {@code topo essai : voix N, réplique N, durée_ms N, octets N} (nombres et noms techniques de voix seulement).
 */
final class TopoSynth {
    private static final String TAG = "ClovisTopo";
    private static final String FILE_ID = "topo-file-";
    private static final String LINE_ID = "topo-line-";
    private static final long INIT_WATCHDOG_MS = 20_000;
    private static final long TOTAL_WATCHDOG_MS = 240_000;
    private static final int HEAD_BYTES = 512;

    /** Lignes d'état pour la boîte (rappel sur le fil principal). */
    interface Status {
        void onStatus(String text);
    }

    private static TopoSynth live;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Status status;
    private final int requestedPair;
    private final HandlerThread thread = new HandlerThread("topo-essai");
    private Handler work;
    private volatile TextToSpeech synth;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private volatile boolean closed;
    private volatile boolean prepared;
    private File dir;
    private final int[] fileLine = {-1, -1};

    private TopoSynth(Context context, int pair, Status status) {
        this.app = context.getApplicationContext();
        this.requestedPair = pair;
        this.status = status;
    }

    /** Fabrique un moteur TextToSpeech pour la lecture locale du topo (garde-fou : instancié uniquement ici). */
    static TextToSpeech createTts(Context app, TextToSpeech.OnInitListener listener) {
        return new TextToSpeech(app, listener, new VoiceSettings(app).engine());
    }

    /** Dit une réplique du topo local sur le moteur (centralisé ici pour le garde-fou voix). */
    static int speakLine(TextToSpeech engine, String text, int mode, String utteranceId) {
        return engine.speak(text, mode, null, utteranceId);
    }

    /** Vrai pendant qu'un essai est en cours (fil principal). */
    static synchronized boolean busy() {
        return live != null;
    }

    /** Lance l'essai (remplace un essai en cours). Fil principal. Rend tout de suite : le moteur démarre en arrière-plan. */
    static void play(Context context, int pair, Status status) {
        stop();
        TopoSynth next = new TopoSynth(context, pair, status);
        synchronized (TopoSynth.class) {
            live = next;
        }
        next.begin();
    }

    /** Arrête l'essai en cours, s'il y en a un. Fil principal. */
    static void stop() {
        TopoSynth current;
        synchronized (TopoSynth.class) {
            current = live;
        }
        if (current != null) {
            current.close(AppLocale.t(R.string.topo_stopped));
        }
    }

    private void begin() {
        thread.start();
        work = new Handler(thread.getLooper());
        audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        main.postDelayed(() -> {
            if (!prepared) {
                close(AppLocale.t(R.string.topo_voice_silent));
            }
        }, INIT_WATCHDOG_MS);
        main.postDelayed(() -> close(AppLocale.t(R.string.topo_too_long)), TOTAL_WATCHDOG_MS);
        try {
            synth = new TextToSpeech(app, this::onInit, new VoiceSettings(app).engine());
        } catch (RuntimeException e) {
            close(AppLocale.t(R.string.topo_voice_unavailable));
        }
    }

    private void onInit(int result) {
        if (result != TextToSpeech.SUCCESS) {
            close(AppLocale.t(R.string.topo_voice_unavailable));
            return;
        }
        if (!closed) {
            work.post(this::prepare);
        }
    }

    /** Fil de travail : liste les voix, choisit la paire, relève un fichier par voix puis met toute la lecture en file. */
    private void prepare() {
        TextToSpeech engine = synth;
        if (closed || engine == null) {
            return;
        }
        VoiceSettings settings = new VoiceSettings(app);
        List<TopoVoices.Entry> entries = new ArrayList<>();
        List<Voice> voices = new ArrayList<>();
        try {
            Set<Voice> all = engine.getVoices();
            if (all != null) {
                for (Voice v : all) {
                    Set<String> features = v.getFeatures();
                    if (features != null && features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) {
                        continue;
                    }
                    Locale locale = v.getLocale();
                    entries.add(new TopoVoices.Entry(v.getName(), locale == null ? "" : locale.toLanguageTag(),
                            v.isNetworkConnectionRequired(), v.getQuality()));
                    voices.add(v);
                }
            }
        } catch (RuntimeException e) {
            close(AppLocale.t(R.string.topo_voices_unreadable));
            return;
        }
        TopoVoices.wantedLanguage = AppLocale.lang(app).split("-")[0];
        TopoVoices.Pick pick = TopoVoices.choose(entries, Locale.getDefault().getCountry(), settings.voice(), requestedPair);
        if (pick.a == null) {
            close(pick.say);
            return;
        }
        Voice[] chosen = {find(voices, pick.a.name), pick.b == null ? null : find(voices, pick.b.name)};
        Log.i(TAG, "topo essai : paire " + (pick.pairIndex + 1) + " sur " + pick.pairCount + ", voix 1 " + pick.a.name
                + (pick.b == null ? ", une seule voix" : ", voix 2 " + pick.b.name));
        if (!requestFocus()) {
            close(AppLocale.t(R.string.topo_sound_busy));
            return;
        }
        engine.setOnUtteranceProgressListener(listener());
        engine.setSpeechRate(settings.rate());
        engine.setPitch(settings.pitch());
        dir = new File(app.getCacheDir(), "topo-essai");
        cleanDir();
        dir.mkdirs();
        List<TopoSample.Line> lines = TopoSample.lines();
        for (int v = 0; v < 2; v++) {
            if (chosen[v] == null) {
                continue;
            }
            int index = TopoSample.firstLineOf(v);
            fileLine[v] = index;
            if (engine.setVoice(chosen[v]) != TextToSpeech.ERROR) {
                engine.synthesizeToFile(lines.get(index).text, new Bundle(), new File(dir, "voix" + (v + 1) + ".wav"),
                        FILE_ID + v);
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            int v = chosen[1] != null ? lines.get(i).voice : 0;
            if (closed) {
                return;
            }
            if (engine.setVoice(chosen[v]) == TextToSpeech.ERROR
                    || engine.speak(lines.get(i).text, TextToSpeech.QUEUE_ADD, null, LINE_ID + i) == TextToSpeech.ERROR) {
                close(AppLocale.t(R.string.topo_engine_refused));
                return;
            }
        }
        prepared = true;
        postStatus(pick.say + (pick.b == null ? "" : " " + AppLocale.t(R.string.topo_voices_ab)) + " " + AppLocale.t(R.string.topo_reading));
    }

    private static Voice find(List<Voice> voices, String name) {
        for (Voice v : voices) {
            if (name.equals(v.getName())) {
                return v;
            }
        }
        return null;
    }

    private UtteranceProgressListener listener() {
        final String last = LINE_ID + (TopoSample.lines().size() - 1);
        return new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
                // rien à faire
            }

            @Override
            public void onDone(String utteranceId) {
                if (utteranceId != null && utteranceId.startsWith(FILE_ID)) {
                    measure(utteranceId.charAt(utteranceId.length() - 1) - '0');
                } else if (last.equals(utteranceId)) {
                    close(AppLocale.t(R.string.topo_sample_end));
                }
            }

            @Override
            public void onError(String utteranceId) {
                if (utteranceId != null && utteranceId.startsWith(FILE_ID)) {
                    measure(utteranceId.charAt(utteranceId.length() - 1) - '0');
                } else {
                    close(AppLocale.t(R.string.topo_engine_error));
                }
            }

            @Override
            public void onStop(String utteranceId, boolean interrupted) {
                // l'arrêt est géré par close()
            }
        };
    }

    /** Relève format, durée et octets du fichier d'une voix, écrit une ligne au journal, supprime le fichier. */
    private void measure(int v) {
        if (v < 0 || v > 1 || dir == null) {
            return;
        }
        File file = new File(dir, "voix" + (v + 1) + ".wav");
        byte[] head = new byte[HEAD_BYTES];
        int read = 0;
        long size = file.length();
        try (FileInputStream in = new FileInputStream(file)) {
            read = Math.max(0, in.read(head));
        } catch (IOException e) {
            read = 0;
        }
        byte[] used = new byte[read];
        System.arraycopy(head, 0, used, 0, read);
        TopoWav info = TopoWav.parse(used, size);
        Log.i(TAG, "topo essai : voix " + (v + 1) + ", réplique " + (fileLine[v] + 1) + ", durée_ms " + info.durationMs
                + ", octets " + size);
        Log.i(TAG, "topo essai : format " + (info.wav ? "wav" : "inconnu") + ", canaux " + info.channels + ", hz "
                + info.sampleRate + ", bits " + info.bitsPerSample);
        if (!file.delete() && file.exists()) {
            Log.w(TAG, "topo essai : fichier de mesure non supprimé");
        }
    }

    private boolean requestFocus() {
        if (audio == null) {
            return false;
        }
        // Focus transitoire, sans attributs audio (les attributs du moteur sont interdits par build.sh : flux par défaut).
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setOnAudioFocusChangeListener(change -> {
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        close(AppLocale.t(R.string.topo_sound_taken));
                    }
                }, main).build();
        return audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void cleanDir() {
        File[] left = dir == null ? null : dir.listFiles();
        if (left != null) {
            for (File f : left) {
                if (!f.delete()) {
                    Log.w(TAG, "topo essai : reste de mesure non supprimé");
                }
            }
        }
    }

    private void postStatus(String text) {
        main.post(() -> {
            if (status != null) {
                status.onStatus(text);
            }
        });
    }

    /** Arrêt propre, une seule fois, de n'importe quel fil : le travail lourd (moteur, focus, fichiers) part sur le fil de travail. */
    private void close(String text) {
        synchronized (TopoSynth.class) {
            if (closed) {
                return;
            }
            closed = true;
            if (live == this) {
                live = null;
            }
        }
        main.removeCallbacksAndMessages(null);
        Runnable cleanup = () -> {
            TextToSpeech engine = synth;
            if (engine != null) {
                try {
                    engine.stop();
                    engine.shutdown();
                } catch (RuntimeException e) {
                    Log.w(TAG, "topo essai : arrêt du moteur en erreur");
                }
                synth = null;
            }
            if (audio != null && focus != null) {
                audio.abandonAudioFocusRequest(focus);
            }
            cleanDir();
            thread.quitSafely();
        };
        if (work != null) {
            work.post(cleanup);
        } else {
            cleanup.run();
        }
        postStatus(text);
    }
}
