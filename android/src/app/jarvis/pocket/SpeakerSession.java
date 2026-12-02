package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.List;

/**
 * Séance d'apprentissage en 8 phrases (pur, un seul fil). Chaque prise est jugée ({@link SpeakerAudio}), transformée en
 * embedding puis oubliée : seule la liste d'embeddings reste. {@link #finish} rend l'empreinte (ou la raison du refus).
 */
final class SpeakerSession {
    /** Résultat d'une prise : état pour la page, numéro, durée de parole comptée. */
    static final class Step {
        final String state;
        final int count;
        final long voicedMs;

        Step(String state, int count, long voicedMs) {
            this.state = state;
            this.count = count;
            this.voicedMs = voicedMs;
        }
    }

    /** Fin de séance : {@code print} non nul si ok, sinon {@code reason} ({@code court} ou {@code modele_absent}). */
    static final class Outcome {
        final SpeakerPrint print;
        final String reason;

        Outcome(SpeakerPrint print, String reason) {
            this.print = print;
            this.reason = reason;
        }
    }

    private final SpeakerEmbedder embedder;
    private final List<float[]> embeddings = new ArrayList<>();
    private int dim = -1;

    SpeakerSession(SpeakerEmbedder embedder) {
        this.embedder = embedder;
    }

    int count() {
        return embeddings.size();
    }

    /** Juge une prise ; au-delà de 8 prises valides les suivantes sont refusées en {@code long}. Embedding nul : {@code bruit}. */
    Step add(short[] pcm) {
        SpeakerAudio.Quality q = SpeakerAudio.analyze(pcm);
        if (!"ok".equals(q.state)) {
            return new Step(q.state, embeddings.size(), q.voicedMs);
        }
        if (embeddings.size() >= SpeakerDecision.PHRASES) {
            return new Step("long", embeddings.size(), q.voicedMs);
        }
        float[] e = embedder.embed(pcm);
        if (e == null || e.length == 0 || (dim >= 0 && e.length != dim)) {
            return new Step("bruit", embeddings.size(), q.voicedMs);
        }
        dim = e.length;
        embeddings.add(e);
        return new Step("ok", embeddings.size(), q.voicedMs);
    }

    Outcome finish(long nowMs) {
        if (embeddings.size() < SpeakerDecision.PHRASES) {
            return new Outcome(null, "court");
        }
        float[] mean = SpeakerDecision.mean(embeddings);
        double intra = SpeakerDecision.intraMin(embeddings);
        if (mean == null || intra < -0.999) {
            return new Outcome(null, "modele_absent");
        }
        double threshold = SpeakerDecision.thresholdFor(intra);
        return new Outcome(new SpeakerPrint(mean, embeddings.size(), threshold, intra, nowMs), "");
    }
}
