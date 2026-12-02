package app.jarvis.pocket;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.Random;

/**
 * Détecteur de mot d'éveil openWakeWord (v0.5.1) : mélspectrogramme, embedding puis modèle du mot.
 * Classe Java pure (ONNX Runtime seulement), identique sur bureau et sur Android.
 * Reproduit le traitement en flux de {@code AudioFeatures} (utils.py) et de {@code Model.predict} (model.py).
 * Non thread-safe : un seul fil appelle {@link #feed}.
 */
public final class HotwordDetector implements AutoCloseable {
    public static final int CHUNK = 1280;

    private static final int MEL_BANDS = 32;
    private static final int MEL_CONTEXT = 160 * 3;
    private static final int MEL_WINDOW = 76;
    private static final int MEL_STEP = 8;
    private static final int EMBEDDING_SIZE = 96;
    private static final int WAKE_FRAMES = 16;
    private static final int IGNORED_PREDICTIONS = 5;
    private static final int WARMUP_SAMPLES = 16000 * 4;
    private static final int WARMUP_AMPLITUDE = 1000;
    private static final long WARMUP_SEED = 1234L;
    private static final float MEL_SCALE = 10f;
    private static final float MEL_OFFSET = 2f;
    /**
     * Garde historique (inchangée) : en dessous, le détecteur refuse l'entrée. Le calcul Java exige {@code MelSpectrum.FRAME}
     * = 512 échantillons : de 400 à 511, il lève IllegalArgumentException (l'ancien modèle des bancs, une OrtException).
     * Jamais atteint : un bloc d'écoute fait 1 280 à 1 760 échantillons, le préchauffage 64 000.
     */
    private static final int MIN_MEL_SAMPLES = 400;

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    /** Trames mel en dB bruts (calcul Java ; l'ancien modèle seulement dans les bancs) ; fermée avec le détecteur. */
    private final MelSource mel;
    private final OrtSession embeddingSession;
    private final OrtSession wakeSession;
    private final String embeddingInput;
    private final String wakeInput;

    /** Derniers échantillons bruts (assez pour une fenêtre mel : CHUNK + contexte). */
    private final float[] raw = new float[CHUNK + MEL_CONTEXT];
    private int rawCount;
    /** Les 76 dernières trames mel, la plus récente en dernier. */
    private final float[][] melWindow = new float[MEL_WINDOW][MEL_BANDS];
    /** Les 16 dernières embeddings, la plus récente en dernier. */
    private final float[][] features = new float[WAKE_FRAMES][EMBEDDING_SIZE];
    private int predictions;

    /** Détecteur de production : spectre mel calculé en Java ({@link MelJava}), seuls l'embedding et le mot passent par ONNX. */
    public HotwordDetector(byte[] embeddingModel, byte[] wakeModel) throws OrtException {
        this(new MelJava(), embeddingModel, wakeModel);
    }

    /**
     * Prend la propriété de {@code melSource} : elle est fermée avec le détecteur, et aussi si la construction échoue
     * (aucune session ne fuit).
     */
    HotwordDetector(MelSource melSource, byte[] embeddingModel, byte[] wakeModel) throws OrtException {
        mel = melSource;
        OrtSession embedding = null;
        OrtSession wake = null;
        boolean built = false;
        try {
            OrtSession.SessionOptions options = new OrtSession.SessionOptions();
            options.setInterOpNumThreads(1);
            options.setIntraOpNumThreads(1);
            try {
                embedding = env.createSession(embeddingModel, options);
                wake = env.createSession(wakeModel, options);
            } finally {
                options.close();
            }
            embeddingInput = embedding.getInputNames().iterator().next();
            wakeInput = wake.getInputNames().iterator().next();
            embeddingSession = embedding;
            wakeSession = wake;
            reset();
            built = true;
        } finally {
            if (!built) {
                closeQuietly(embedding);
                closeQuietly(wake);
                closeQuietly(melSource);
            }
        }
    }

    /** Reçoit exactement 1280 échantillons (80 ms, 16 kHz, mono) et renvoie le score 0..1 du modèle « hey jarvis ». */
    public float feed(short[] chunk) throws OrtException {
        feedEmbedding(chunk);
        return scoreAfterEmbedding();
    }

    /**
     * Score 0..1 du modèle « hey jarvis » après un {@link #feedEmbedding} (0 pendant les premières prédictions). Permet de
     * calculer l'embedding UNE fois par bloc et de le partager (empreinte « parle » du copilote).
     */
    public float scoreAfterEmbedding() throws OrtException {
        float score = wakeScore();
        return predictions <= IGNORED_PREDICTIONS ? 0f : score;
    }

    /**
     * Reçoit exactement 1280 échantillons et renvoie l'embedding (96 valeurs) du bloc, qui couvre
     * environ les 775 ms écoulées. Le tableau renvoyé ne doit pas être modifié.
     */
    public float[] feedEmbedding(short[] chunk) throws OrtException {
        if (chunk == null || chunk.length != CHUNK) {
            throw new IllegalArgumentException("Il faut exactement " + CHUNK + " échantillons.");
        }
        appendRaw(chunk);
        pushMel(melFrames(raw, rawCount));
        float[] embedding = embed(melWindow);
        pushFeature(embedding);
        predictions++;
        return embedding;
    }

    /** Score du modèle « hey jarvis » sur les 16 dernières embeddings (sans filtre de démarrage). */
    public float wakeScore() throws OrtException {
        return predictWake();
    }

    /** Remet tous les tampons à l'état initial : plus aucune trace de l'audio entendu avant. */
    public void reset() throws OrtException {
        rawCount = 0;
        predictions = 0;
        for (int r = 0; r < MEL_WINDOW; r++) {
            melWindow[r] = filledRow();
        }
        for (int f = 0; f < WAKE_FRAMES; f++) {
            features[f] = new float[EMBEDDING_SIZE];
        }
        warmUp();
    }

    private static float[] filledRow() {
        float[] row = new float[MEL_BANDS];
        Arrays.fill(row, 1f);
        return row;
    }

    @Override
    public void close() {
        closeQuietly(mel);
        closeQuietly(embeddingSession);
        closeQuietly(wakeSession);
    }

    // ---- tampons

    private void appendRaw(short[] chunk) {
        int keep = Math.min(rawCount, raw.length - CHUNK);
        System.arraycopy(raw, rawCount - keep, raw, 0, keep);
        for (int i = 0; i < CHUNK; i++) {
            raw[keep + i] = chunk[i];
        }
        rawCount = keep + CHUNK;
    }

    private void pushMel(float[][] frames) {
        int n = Math.min(frames.length, MEL_WINDOW);
        System.arraycopy(melWindow, n, melWindow, 0, MEL_WINDOW - n);
        for (int i = 0; i < n; i++) {
            melWindow[MEL_WINDOW - n + i] = frames[frames.length - n + i];
        }
    }

    private void pushFeature(float[] embedding) {
        System.arraycopy(features, 1, features, 0, WAKE_FRAMES - 1);
        features[WAKE_FRAMES - 1] = embedding;
    }

    /** Remplit les embeddings avec le bruit initial de la référence (4 s d'entiers aléatoires). */
    private void warmUp() throws OrtException {
        Random random = new Random(WARMUP_SEED);
        float[] noise = new float[WARMUP_SAMPLES];
        for (int i = 0; i < noise.length; i++) {
            noise[i] = random.nextInt(2 * WARMUP_AMPLITUDE) - WARMUP_AMPLITUDE;
        }
        float[][] spec = melFrames(noise, noise.length);
        int windows = (spec.length - MEL_WINDOW) / MEL_STEP + 1;
        for (int w = Math.max(0, windows - WAKE_FRAMES); w < windows; w++) {
            float[][] window = new float[MEL_WINDOW][];
            System.arraycopy(spec, w * MEL_STEP, window, 0, MEL_WINDOW);
            pushFeature(embed(window));
        }
    }

    // ---- modèles

    private float[][] melFrames(float[] samples, int count) throws OrtException {
        int n = samples == raw ? Math.min(count, CHUNK + MEL_CONTEXT) : count;
        if (n < MIN_MEL_SAMPLES) {
            throw new IllegalStateException("Trop peu d'échantillons pour le mélspectrogramme.");
        }
        float[] input = new float[n];
        System.arraycopy(samples, count - n, input, 0, n);
        float[][] db;
        try {
            db = mel.frames(input);
        } catch (OrtException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            OrtException wrapped = new OrtException("Spectre mel : " + e.getClass().getSimpleName());
            wrapped.initCause(e); // la cause reste lisible (IOException de l'asset, par exemple)
            throw wrapped;
        }
        float[][] spec = new float[db.length][MEL_BANDS];
        for (int r = 0; r < db.length; r++) {
            for (int b = 0; b < MEL_BANDS; b++) {
                spec[r][b] = db[r][b] / MEL_SCALE + MEL_OFFSET;
            }
        }
        return spec;
    }

    private float[] embed(float[][] window) throws OrtException {
        float[] input = new float[MEL_WINDOW * MEL_BANDS];
        for (int r = 0; r < MEL_WINDOW; r++) {
            System.arraycopy(window[r], 0, input, r * MEL_BANDS, MEL_BANDS);
        }
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input),
                new long[]{1, MEL_WINDOW, MEL_BANDS, 1});
             OrtSession.Result result = embeddingSession.run(Collections.singletonMap(embeddingInput, tensor))) {
            FloatBuffer out = ((OnnxTensor) result.get(0)).getFloatBuffer();
            float[] embedding = new float[EMBEDDING_SIZE];
            out.get(embedding);
            return embedding;
        }
    }

    private float predictWake() throws OrtException {
        float[] input = new float[WAKE_FRAMES * EMBEDDING_SIZE];
        for (int f = 0; f < WAKE_FRAMES; f++) {
            System.arraycopy(features[f], 0, input, f * EMBEDDING_SIZE, EMBEDDING_SIZE);
        }
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input),
                new long[]{1, WAKE_FRAMES, EMBEDDING_SIZE});
             OrtSession.Result result = wakeSession.run(Collections.singletonMap(wakeInput, tensor))) {
            return ((OnnxTensor) result.get(0)).getFloatBuffer().get(0);
        }
    }

    private static void closeQuietly(MelSource source) {
        try {
            if (source != null) {
                source.close();
            }
        } catch (RuntimeException ignored) {
            // rien à faire à la fermeture
        }
    }

    private static void closeQuietly(OrtSession session) {
        try {
            if (session != null) {
                session.close();
            }
        } catch (OrtException ignored) {
            // rien à faire à la fermeture
        }
    }
}
