package app.clovis.pocket;

import android.content.Context;
import android.util.Log;

import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig;

import java.io.File;

/**
 * Extraction de l'empreinte de voix par le {@code SpeakerEmbeddingExtractor} de sherpa-onnx (CAM++). Chargé à la
 * demande, un calcul à la fois, jamais d'audio gardé. Un échec rend null (le contrôle devient indisponible) : jamais
 * d'exception vers l'appelant.
 */
final class SpeakerModel implements SpeakerEmbedder {
    private static final String TAG = "ClovisWake";
    private static SpeakerModel instance;

    private final Context context;
    private SpeakerEmbeddingExtractor extractor;
    private boolean failed;

    private SpeakerModel(Context context) {
        this.context = context.getApplicationContext();
    }

    static synchronized SpeakerModel get(Context context) {
        if (instance == null) {
            instance = new SpeakerModel(context);
        }
        return instance;
    }

    private SpeakerEmbeddingExtractor open() {
        if (extractor != null || failed) {
            return extractor;
        }
        File model = SpeakerModelFile.file(context);
        if (model == null) {
            // copie ratée (mémoire pleine) ou modèle absent : retenté à la commande suivante, jamais mémorisé comme un échec
            Log.i(TAG, "locuteur : modèle absent");
            return null;
        }
        try {
            SpeakerEmbeddingExtractorConfig config = SpeakerEmbeddingExtractorConfig.builder()
                    .setModel(model.getAbsolutePath()).setNumThreads(1).setDebug(false).setProvider("cpu").build();
            extractor = new SpeakerEmbeddingExtractor(config);
        } catch (RuntimeException | LinkageError | OutOfMemoryError e) {
            Log.w(TAG, "locuteur : modèle en échec (" + e.getClass().getSimpleName() + ")");
            failed = true;
        }
        return extractor;
    }

    @Override
    public synchronized float[] embed(short[] pcm) {
        SpeakerEmbeddingExtractor ex = open();
        if (ex == null || pcm == null || pcm.length == 0) {
            return null;
        }
        OnlineStream stream = null;
        try {
            stream = ex.createStream();
            stream.acceptWaveform(SpeakerDecision.toFloat(pcm), SpeakerDecision.SAMPLE_RATE);
            stream.inputFinished();
            return ex.isReady(stream) ? ex.compute(stream) : null;
        } catch (RuntimeException | LinkageError | OutOfMemoryError e) {
            Log.w(TAG, "locuteur : calcul en échec (" + e.getClass().getSimpleName() + ")");
            return null;
        } finally {
            if (stream != null) {
                stream.release();
            }
        }
    }
}
