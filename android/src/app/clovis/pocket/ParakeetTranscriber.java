package app.clovis.pocket;

import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.function.Consumer;

/**
 * Dictée libre par NVIDIA Parakeet TDT 0.6b v3 (sherpa-onnx, modèle int8). Pas un moteur en flux : les blocs sont
 * accumulés (PCM 16 bits vers float [-1, 1]) et UNE passe de reconnaissance rend le texte à {@code finish()}.
 * La capture s'arrête avant {@link #PARAKEET_MAX_AUDIO_S} secondes ({@link #maxAudioMs()}) : l'anneau ne perd donc rien
 * (s'il déborde malgré tout, le fait est journalisé). Même code sur PC et sur Android :
 * le journal passe par un rappel (jamais de texte transcrit ni d'audio dedans).
 */
final class ParakeetTranscriber implements FreeTranscriber, AutoCloseable {
    static final int PARAKEET_MAX_AUDIO_S = 90;
    static final int PARAKEET_THREADS = 4;
    // Marge pour la pré-amorce rejouée en tête de capture (4 blocs de 80 ms) et l'arrondi au bloc.
    static final long PARAKEET_PREROLL_MARGIN_MS = 3000;
    static final String FILE_ENCODER = "encoder.int8.onnx";
    static final String FILE_DECODER = "decoder.int8.onnx";
    static final String FILE_JOINER = "joiner.int8.onnx";
    static final String FILE_TOKENS = "tokens.txt";
    static final String[] FILES = {FILE_ENCODER, FILE_DECODER, FILE_JOINER, FILE_TOKENS};

    private static final int SAMPLE_RATE = CommandTranscriber.SAMPLE_RATE;
    private static final int CAPACITY = PARAKEET_MAX_AUDIO_S * SAMPLE_RATE;
    private static final float PCM_SCALE = 1.0f / 32768.0f;
    private static final String DECODING_METHOD = "greedy_search";
    private static final String MODEL_TYPE = "nemo_transducer";

    private final OfflineRecognizer recognizer;
    private final Consumer<String> log;
    private volatile boolean closed;
    // Anneau des derniers échantillons : alloué au premier bloc, pour ne rien coûter tant qu'on ne dicte pas.
    private float[] ring;
    private int head;
    private int count;
    private boolean overflowed;

    /** Échec du calcul de Parakeet (erreur ONNX, mémoire native, moteur fermé) : distinct d'un texte vide. */
    static final class DecodeFailedException extends RuntimeException {
        DecodeFailedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Premier fichier du modèle absent du dossier, ou null si les quatre sont là. */
    static String missingFile(File dir) {
        for (String name : FILES) {
            File f = new File(dir, name);
            if (!f.isFile() || f.length() == 0) {
                return name;
            }
        }
        return null;
    }

    /** Charge le modèle (plusieurs secondes : à appeler hors du fil principal). */
    ParakeetTranscriber(File dir, int threads, Consumer<String> log) throws IOException {
        this.log = log;
        String missing = missingFile(dir);
        if (missing != null) {
            throw new FileNotFoundException(missing);
        }
        OfflineTransducerModelConfig transducer = OfflineTransducerModelConfig.builder()
                .setEncoder(new File(dir, FILE_ENCODER).getAbsolutePath())
                .setDecoder(new File(dir, FILE_DECODER).getAbsolutePath())
                .setJoiner(new File(dir, FILE_JOINER).getAbsolutePath())
                .build();
        OfflineModelConfig model = OfflineModelConfig.builder()
                .setTransducer(transducer)
                .setTokens(new File(dir, FILE_TOKENS).getAbsolutePath())
                .setNumThreads(threads)
                .setModelType(MODEL_TYPE)
                .setDebug(false)
                .build();
        OfflineRecognizerConfig config = OfflineRecognizerConfig.builder()
                .setOfflineModelConfig(model)
                .setDecodingMethod(DECODING_METHOD)
                .build();
        this.recognizer = new OfflineRecognizer(config);
    }

    @Override
    public void start() {
        head = 0;
        count = 0;
        overflowed = false;
    }

    @Override
    public void feed(short[] chunk) {
        if (ring == null) {
            ring = new float[CAPACITY];
        }
        if (count + chunk.length > CAPACITY) {
            overflowed = true;
        }
        for (short sample : chunk) {
            ring[head] = sample * PCM_SCALE;
            head = head + 1 == CAPACITY ? 0 : head + 1;
        }
        count = Math.min(CAPACITY, count + chunk.length);
    }

    @Override
    public String finish() {
        return detach().run();
    }

    @Override
    public Decoding detach() {
        if (count == 0) {
            return () -> "";
        }
        float[] samples = linearize();
        if (overflowed) {
            log.accept("dictée : parakeet, début de la dictée écrasé (anneau plein)");
        }
        start();
        return () -> decode(samples);
    }

    @Override
    public boolean needsBackup() {
        return true;
    }

    @Override
    public long maxAudioMs() {
        return PARAKEET_MAX_AUDIO_S * 1000L - PARAKEET_PREROLL_MARGIN_MS;
    }

    /**
     * Décode une tranche entière (écoute muette) SANS toucher à l'anneau de la dictée : mémoire privée du calcul, donc
     * sans risque entre fils. À exécuter sur le fil de calcul (un seul décodage à la fois).
     */
    String decodeSlice(short[] pcm) {
        float[] samples = new float[pcm.length];
        for (int i = 0; i < pcm.length; i++) {
            samples[i] = pcm[i] * PCM_SCALE;
        }
        return samples.length == 0 ? "" : decode(samples);
    }

    /** Normalise doucement une parole faible (même logique que LevelLift, bornée à 8x, sans toucher au bruit pur). */
    private static void normalizeQuietSpeech(float[] samples) {
        if (samples.length < LevelLift.MIN_SAMPLES) {
            return;
        }
        short[] pcm = new short[samples.length];
        for (int i = 0; i < samples.length; i++) {
            long v = Math.round(samples[i] * 32768.0f);
            pcm[i] = (short) Math.max(-32768, Math.min(32767, v));
        }
        LevelLift.Result lifted = LevelLift.apply(pcm);
        if (lifted.gain <= 1.05) {
            return;
        }
        float gain = (float) Math.min(8.0, lifted.gain);
        for (int i = 0; i < samples.length; i++) {
            float v = samples[i] * gain;
            samples[i] = v > 1.0f ? 1.0f : (v < -1.0f ? -1.0f : v);
        }
    }

    /** Une passe de reconnaissance (fil dédié, jamais le fil audio). */
    private String decode(float[] samples) {
        if (closed) {
            throw new DecodeFailedException("moteur fermé", null);
        }
        normalizeQuietSpeech(samples);
        long audioMs = samples.length * 1000L / SAMPLE_RATE;
        long t0 = System.nanoTime();
        OfflineStream stream = null;
        try {
            stream = recognizer.createStream();
            stream.acceptWaveform(samples, SAMPLE_RATE);
            recognizer.decode(stream);
            OfflineRecognizerResult result = recognizer.getResult(stream);
            String text = result == null || result.getText() == null ? "" : result.getText().trim();
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            log.accept("dictée : parakeet, " + ms + " ms pour " + audioMs + " ms d'audio, " + text.length()
                    + " caractères");
            return text;
        } catch (RuntimeException | LinkageError | OutOfMemoryError e) {
            log.accept("dictée : parakeet en échec (" + e.getClass().getSimpleName() + ")");
            throw new DecodeFailedException("parakeet en échec", e);
        } finally {
            if (stream != null) {
                stream.release();
            }
        }
    }

    @Override
    public void abort() {
        start();
    }

    @Override
    public String engineName() {
        return "parakeet";
    }

    /** Les {@code count} derniers échantillons, dans l'ordre. */
    private float[] linearize() {
        float[] out = new float[count];
        int first = (head - count + CAPACITY) % CAPACITY;
        int firstPart = Math.min(count, CAPACITY - first);
        System.arraycopy(ring, first, out, 0, firstPart);
        System.arraycopy(ring, 0, out, firstPart, count - firstPart);
        return out;
    }

    @Override
    public void close() {
        // À appeler sur le fil de calcul (après les décodages en cours) ; l'anneau reste au fil audio, on n'y touche pas.
        closed = true;
        recognizer.release();
    }
}
