package app.clovis.pocket;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.nio.FloatBuffer;
import java.util.Collections;

/**
 * Ancien calcul du spectre : le modèle ONNX du mélspectrogramme (boîte noire : exécuté, jamais lu), sorti de
 * {@link HotwordDetector} à l'identique (une session, un fil). Rend les dB bruts.
 */
final class MelModel implements MelSource {
    private static final int MEL_BANDS = 32;

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final String inputName;

    MelModel(byte[] model) throws OrtException {
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        try {
            options.setInterOpNumThreads(1);
            options.setIntraOpNumThreads(1);
            session = env.createSession(model, options);
        } finally {
            options.close();
        }
        String name;
        try {
            name = session.getInputNames().iterator().next();
        } catch (RuntimeException e) {
            session.close();
            throw e;
        }
        inputName = name;
    }

    @Override
    public float[][] frames(float[] input) throws OrtException {
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), new long[]{1, input.length});
             OrtSession.Result result = session.run(Collections.singletonMap(inputName, tensor))) {
            FloatBuffer out = ((OnnxTensor) result.get(0)).getFloatBuffer();
            int rows = out.remaining() / MEL_BANDS;
            float[][] spec = new float[rows][MEL_BANDS];
            for (int r = 0; r < rows; r++) {
                for (int b = 0; b < MEL_BANDS; b++) {
                    spec[r][b] = out.get();
                }
            }
            return spec;
        }
    }

    @Override
    public void close() {
        try {
            session.close();
        } catch (OrtException ignored) {
            // rien à faire à la fermeture
        }
    }
}
