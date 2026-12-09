package app.clovis.pocket;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Lecteur vocal local du topo autonome (repli sans clé Gemini) : lit un fichier script JSON
 * ({@code {"clovis_script":1,"lines":[...]}}) en mode solo avec la meilleure voix masculine française
 * choisie par {@link TopoVoices#chooseSoloMale}, sur le flux multimédia, avec repli hors ligne automatique
 * en cas d'échec réseau, pause, reprise, arrêt et estimation de position.
 */
final class TopoScriptPlayer {
    private static final String TAG = "ClovisTopo";
    private static final String PREFIX = "{\"clovis_script\":";
    private static final String UTTERANCE_PREFIX = "topo-local-";
    private static final double WORDS_PER_SEC = 2.5;
    private static final long LEVEL_POLL_MS = 65;
    /** Un mot dit il y a moins que ça : la voix est "en cours" ; au-delà, c'est une pause (niveau 0). */
    private static final long WORD_FRESH_MS = 550;
    /** Le moteur ne donne aucune frontière de mot : niveau constant et faible pendant une réplique, jamais une animation inventée. */
    private static final double NO_WORD_LEVEL = 0.30;

    private static final class LineItem {
        final String text;
        final int startS;

        LineItem(String text, int startS) {
            this.text = text;
            this.startS = startS;
        }
    }

    private final Context context;
    private final Handler main;
    private final TopoPlayer.Listener listener;

    private HandlerThread thread;
    private Handler work;
    private volatile TextToSpeech tts;
    private Voice soloVoice;
    private Voice offlineVoice;
    private volatile boolean fellBackOffline;
    private final List<LineItem> lines = new ArrayList<>();
    private volatile boolean playing;
    private volatile boolean released;
    private volatile boolean ready;
    private volatile int currentIndex;
    private volatile long lineStartMs;
    private int pendingFromS;
    /** 2.10 : niveau de la voix pour la page (source "topo") : frontières de mots du moteur, jamais de son gardé. */
    private final AudioLevels.Channel levelChannel = new AudioLevels.Channel(AudioLevels.SOURCE_TOPO);
    private final Runnable wordPoll = this::pollWordLevel;
    private volatile long lastWordMs = -1;
    private volatile boolean inUtterance;
    private volatile boolean anyWord;
    private boolean probing;

    TopoScriptPlayer(Context context, Handler main, TopoPlayer.Listener listener) {
        this.context = context.getApplicationContext();
        this.main = main;
        this.listener = listener;
    }

    /** Vrai si le fichier est un script JSON Clovis (et non un MP3/WAV binaire). */
    static boolean isScript(File file) {
        if (file == null || !file.isFile() || file.length() < PREFIX.length()) {
            return false;
        }
        byte[] head = new byte[PREFIX.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int n = in.read(head);
            return n == head.length && PREFIX.equals(new String(head, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }

    boolean start(File file, int fromS) {
        if (!loadLines(file)) {
            return false;
        }
        pendingFromS = Math.max(0, fromS);
        currentIndex = indexForSecond(pendingFromS);
        playing = true;
        released = false;
        ready = false;
        thread = new HandlerThread("clovis-topo-script");
        thread.start();
        work = new Handler(thread.getLooper());
        try {
            tts = TopoSynth.createTts(context, status -> {
                if (released) {
                    return;
                }
                if (status != TextToSpeech.SUCCESS) {
                    Log.w(TAG, "topo local : TTS indisponible (" + status + ")");
                    playing = false;
                    main.post(this::stopLevelProbe);
                    main.post(listener::onError);
                    return;
                }
                work.post(this::initVoicesAndSpeak);
            });
            startLevelProbe();
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "topo local : démarrage TTS refusé (" + e.getClass().getSimpleName() + ")");
            playing = false;
            release();
            return false;
        }
    }

    void pause() {
        playing = false;
        stopLevelProbe();
        TextToSpeech engine = tts;
        if (engine != null) {
            try {
                engine.stop();
            } catch (RuntimeException ignored) {
                // déjà arrêté
            }
        }
    }

    boolean resume(int fromS) {
        if (released || lines.isEmpty()) {
            return false;
        }
        if (fromS >= 0) {
            int target = indexForSecond(fromS);
            if (Math.abs(target - currentIndex) > 1) {
                currentIndex = target;
            }
        }
        playing = true;
        if (ready && work != null) {
            work.post(() -> queueFrom(currentIndex));
        }
        startLevelProbe();
        return true;
    }

    boolean isPlaying() {
        return playing && !released;
    }

    int positionS() {
        if (lines.isEmpty()) {
            return 0;
        }
        int idx = Math.max(0, Math.min(currentIndex, lines.size() - 1));
        int base = lines.get(idx).startS;
        if (playing && lineStartMs > 0) {
            long elapsed = (SystemClock.elapsedRealtime() - lineStartMs) / 1000L;
            return base + (int) Math.max(0L, Math.min(elapsed, 20L));
        }
        return base;
    }

    void release() {
        released = true;
        playing = false;
        ready = false;
        main.post(this::stopLevelProbe);
        TextToSpeech engine = tts;
        tts = null;
        if (engine != null) {
            try {
                engine.stop();
            } catch (RuntimeException ignored) {
                // ignore
            }
            try {
                engine.shutdown();
            } catch (RuntimeException ignored) {
                // ignore
            }
        }
        HandlerThread t = thread;
        thread = null;
        work = null;
        if (t != null) {
            t.quitSafely();
        }
    }

    private boolean loadLines(File file) {
        lines.clear();
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) Math.min(file.length(), 4 * 1024 * 1024L)];
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r < 0) {
                    break;
                }
                off += r;
            }
            JSONObject obj = new JSONObject(new String(buf, 0, off, StandardCharsets.UTF_8).trim());
            JSONArray arr = obj.optJSONArray("lines");
            if (arr == null || arr.length() == 0) {
                return false;
            }
            double elapsed = 0.0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String text = item.optString("texte", "").trim();
                if (text.isEmpty()) {
                    continue;
                }
                lines.add(new LineItem(text, (int) Math.round(elapsed)));
                int words = text.split("\\s+").length;
                elapsed += Math.max(1.2, words / WORDS_PER_SEC);
            }
            return !lines.isEmpty();
        } catch (IOException | JSONException | RuntimeException e) {
            Log.w(TAG, "topo local : script illisible (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    private int indexForSecond(int sec) {
        int idx = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startS <= sec) {
                idx = i;
            } else {
                break;
            }
        }
        return idx;
    }

    private void initVoicesAndSpeak() {
        TextToSpeech engine = tts;
        if (released || engine == null) {
            return;
        }
        VoiceSettings settings = new VoiceSettings(context);
        engine.setSpeechRate(settings.rate());
        engine.setPitch(settings.pitch());
        List<TopoVoices.Entry> entries = new ArrayList<>();
        List<Voice> available = new ArrayList<>();
        try {
            Set<Voice> all = engine.getVoices();
            if (all != null) {
                for (Voice v : all) {
                    Set<String> features = v.getFeatures();
                    if (features != null && features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) {
                        continue;
                    }
                    Locale loc = v.getLocale();
                    entries.add(new TopoVoices.Entry(v.getName(), loc == null ? "" : loc.toLanguageTag(),
                            v.isNetworkConnectionRequired(), v.getQuality()));
                    available.add(v);
                }
            }
        } catch (RuntimeException ignored) {
            // utilise la langue par défaut
        }
        TopoVoices.wantedLanguage = AppLocale.lang(context).split("-")[0];
        String country = Locale.getDefault().getCountry();
        TopoVoices.Entry soloEntry = TopoVoices.chooseSoloMale(entries, country, settings.voice(), true);
        TopoVoices.Entry offEntry = TopoVoices.chooseSoloMale(entries, country, settings.voice(), false);
        soloVoice = soloEntry == null ? null : findVoice(available, soloEntry.name);
        offlineVoice = offEntry == null ? null : findVoice(available, offEntry.name);
        fellBackOffline = false;
        if (soloVoice != null) {
            Log.i(TAG, "topo local : voix solo " + soloVoice.getName());
            engine.setVoice(soloVoice);
        } else {
            engine.setLanguage(Locale.forLanguageTag(AppLocale.lang(context)));
        }
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
                inUtterance = true;
                lastWordMs = SystemClock.elapsedRealtime();
                int idx = parseIdx(utteranceId);
                if (idx >= 0) {
                    currentIndex = idx;
                    lineStartMs = SystemClock.elapsedRealtime();
                }
            }

            @Override
            public void onRangeStart(String utteranceId, int start, int end, int frame) {
                anyWord = true;
                lastWordMs = SystemClock.elapsedRealtime();
            }

            @Override
            public void onDone(String utteranceId) {
                inUtterance = false;
                int idx = parseIdx(utteranceId);
                if (released || !playing) {
                    return;
                }
                if (idx == lines.size() - 1) {
                    playing = false;
                    main.post(TopoScriptPlayer.this::stopLevelProbe);
                    main.post(listener::onEnded);
                }
            }

            @Override
            public void onError(String utteranceId) {
                inUtterance = false;
                if (released || !playing) {
                    return;
                }
                if (!fellBackOffline && offlineVoice != null
                        && (soloVoice == null || !offlineVoice.getName().equals(soloVoice.getName()))) {
                    fellBackOffline = true;
                    Log.w(TAG, "topo local : repli hors ligne (" + offlineVoice.getName() + ")");
                    Handler h = work;
                    if (h != null) {
                        h.post(() -> queueFrom(currentIndex));
                        return;
                    }
                }
                playing = false;
                main.post(TopoScriptPlayer.this::stopLevelProbe);
                main.post(listener::onError);
            }
        });
        ready = true;
        if (playing) {
            queueFrom(currentIndex);
        }
    }

    private void queueFrom(int startIdx) {
        TextToSpeech engine = tts;
        if (released || engine == null || !playing) {
            return;
        }
        engine.stop();
        Voice activeVoice = (fellBackOffline && offlineVoice != null) ? offlineVoice : soloVoice;
        if (activeVoice != null) {
            engine.setVoice(activeVoice);
        }
        int from = Math.max(0, Math.min(startIdx, lines.size() - 1));
        for (int i = from; i < lines.size(); i++) {
            if (released || !playing) {
                return;
            }
            LineItem item = lines.get(i);
            int mode = i == from ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            if (TopoSynth.speakLine(engine, item.text, mode, UTTERANCE_PREFIX + i) == TextToSpeech.ERROR) {
                playing = false;
                main.post(this::stopLevelProbe);
                main.post(listener::onError);
                return;
            }
        }
    }

    /** Fil principal : démarre la mesure du niveau (une fois). */
    private void startLevelProbe() {
        if (probing || released) {
            return;
        }
        probing = true;
        main.postDelayed(wordPoll, LEVEL_POLL_MS);
    }

    /** Fil principal : arrête la mesure, dernier zéro envoyé à la page. */
    private void stopLevelProbe() {
        probing = false;
        main.removeCallbacks(wordPoll);
        levelChannel.finish();
    }

    private void pollWordLevel() {
        if (!probing || released) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (playing) {
            double target = 0;
            if (inUtterance) {
                if (anyWord) {
                    long age = now - lastWordMs;
                    target = lastWordMs >= 0 && age <= WORD_FRESH_MS ? LevelMeter.wordEnvelope(age) : 0;
                } else {
                    target = NO_WORD_LEVEL;
                }
            }
            levelChannel.offer(target, now);
        }
        main.postDelayed(wordPoll, LEVEL_POLL_MS);
    }

    private static int parseIdx(String id) {
        if (id == null || !id.startsWith(UTTERANCE_PREFIX)) {
            return -1;
        }
        try {
            return Integer.parseInt(id.substring(UTTERANCE_PREFIX.length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static Voice findVoice(List<Voice> list, String name) {
        for (Voice v : list) {
            if (name.equals(v.getName())) {
                return v;
            }
        }
        return null;
    }
}
