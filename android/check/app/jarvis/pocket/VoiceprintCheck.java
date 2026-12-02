package app.jarvis.pocket;

import app.jarvis.pocket.VoiceprintMatcher.Clip;
import app.jarvis.pocket.VoiceprintMatcher.Voiceprint;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Banc d'essai PC (hors APK) du mot d'éveil par empreinte.
 * usage : VoiceprintCheck &lt;dossier modèles&gt; &lt;dossier WAV&gt; (WAV produits par tools/voiceprint-check/gen-wavs.ps1)
 */
public final class VoiceprintCheck {
    private static final int LEARN_CLIPS = 6;
    private static final int POSITIVES = 10;
    private static final int CLIP_SAMPLES = 40000;
    private static final double GOOD_ENOUGH_MARGIN = 0.05;
    private static final double MIN_MARGIN = 0.04;
    private static final int[] SPANS = {1, 3};

    /** Résultat chiffré d'une variante (gabarits d'une embedding ou de trois). */
    private static final class Outcome {
        Voiceprint print;
        float[] testScores;
        float heldOutMax;
        float other;
        float other2;

        boolean passes() {
            if (print.margin() < MIN_MARGIN || heldOutMax >= print.threshold) {
                return false;
            }
            for (float s : testScores) {
                if (s < print.threshold) {
                    return false;
                }
            }
            return true;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage : VoiceprintCheck <dossier modèles> <dossier WAV>");
            System.exit(2);
        }
        Path models = Paths.get(args[0]);
        Path wav = Paths.get(args[1]);
        try (HotwordDetector detector = new HotwordDetector(
                Files.readAllBytes(models.resolve("embedding_model.onnx")),
                Files.readAllBytes(models.resolve("hey_jarvis_v0.1.onnx")))) {
            run(detector, wav);
        }
    }

    private static void run(HotwordDetector detector, Path wav) throws Exception {
        VoiceprintMatcher.Embedder embedder = new VoiceprintMatcher.Embedder() {
            @Override
            public float[] embed(short[] block) throws Exception {
                return detector.feedEmbedding(block);
            }

            @Override
            public void reset() throws Exception {
                detector.reset();
            }
        };
        List<Clip> positives = new ArrayList<>();
        for (int i = 0; i < POSITIVES; i++) {
            positives.add(VoiceprintMatcher.buildClip(fixedLength(readWav(wav.resolve(String.format("pos-fr-%02d.wav", i)))), embedder));
        }
        List<Clip> calib = new ArrayList<>();
        calib.add(VoiceprintMatcher.buildClip(readWav(wav.resolve("neg-calib.wav")), embedder));
        List<Clip> heldOut = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            heldOut.add(VoiceprintMatcher.buildClip(readWav(wav.resolve("neg-test-" + i + ".wav")), embedder));
        }
        Clip other = VoiceprintMatcher.buildClip(fixedLength(readWav(wav.resolve("other-en-jarvis.wav"))), embedder);
        Clip other2 = VoiceprintMatcher.buildClip(fixedLength(readWav(wav.resolve("other-en-jarvis2.wav"))), embedder);

        Outcome best = null;
        int bestSpan = 0;
        for (int span : SPANS) {
            Outcome o = evaluate(span, positives, calib, heldOut, other, other2);
            report(span, o);
            if (best == null || o.print.margin() > best.print.margin()) {
                best = o;
                bestSpan = span;
            }
            if (span == 1 && o.print.margin() >= GOOD_ENOUGH_MARGIN) {
                System.out.println("(marge >= 0,05 avec une embedding : la variante à 3 embeddings est calculée à titre de comparaison)");
            }
        }
        System.out.printf("%nVARIANTE RETENUE : %d embedding(s) par gabarit%n", bestSpan);
        System.out.println(best.passes() ? "RÉSULTAT : OK (marge >= 0,04, positifs de test au-dessus, aucun négatif au-dessus)"
                : "RÉSULTAT : ÉCHEC");
        checkJson(best, positives.get(LEARN_CLIPS));
        if (!best.passes()) {
            System.exit(1);
        }
    }

    private static Outcome evaluate(int span, List<Clip> positives, List<Clip> calib, List<Clip> heldOut,
                                    Clip other, Clip other2) {
        Outcome o = new Outcome();
        o.print = VoiceprintMatcher.calibrate(positives.subList(0, LEARN_CLIPS), calib, span, 0L);
        o.testScores = new float[positives.size() - LEARN_CLIPS];
        for (int i = 0; i < o.testScores.length; i++) {
            o.testScores[i] = VoiceprintMatcher.maxScore(positives.get(LEARN_CLIPS + i), o.print);
        }
        for (Clip clip : heldOut) {
            o.heldOutMax = Math.max(o.heldOutMax, VoiceprintMatcher.maxScore(clip, o.print));
        }
        o.other = VoiceprintMatcher.maxScore(other, o.print);
        o.other2 = VoiceprintMatcher.maxScore(other2, o.print);
        return o;
    }

    private static void report(int span, Outcome o) {
        System.out.printf("%n=== gabarits de %d embedding(s) (%d vecteurs de %d valeurs) ===%n", span,
                o.print.templateCount(), span * VoiceprintMatcher.EMBEDDING_SIZE);
        System.out.print("un de côté (apprentissage) :");
        for (float s : o.print.leaveOneOut) {
            System.out.printf(" %.3f", s);
        }
        System.out.printf("%n%s%n", VoiceprintMatcher.describe(o.print));
        System.out.print("positifs de test :");
        for (float s : o.testScores) {
            System.out.printf(" %.3f", s);
        }
        System.out.printf("%nnégatifs : étalonnage (negMax) %.3f, hors étalonnage ~66 s : max %.3f%n", o.print.negMax,
                o.heldOutMax);
        System.out.printf("autre locuteur (voix anglaise « Jarvis ») : %.3f et %.3f (seuil %.3f)%n", o.other, o.other2,
                o.print.threshold);
        System.out.printf("%s%n", o.passes() ? "-> critères remplis" : "-> critères NON remplis");
    }

    private static void checkJson(Outcome o, Clip probe) {
        Voiceprint back = Voiceprint.fromJson(o.print.toJson());
        float a = VoiceprintMatcher.maxScore(probe, o.print);
        float b = VoiceprintMatcher.maxScore(probe, back);
        System.out.printf("JSON aller-retour : score %.4f -> %.4f, seuil %.4f -> %.4f, %d chars%n", a, b, o.print.threshold,
                back.threshold, o.print.toJson().length());
        for (int level = -VoiceprintMatcher.SENSITIVITY_MAX; level <= VoiceprintMatcher.SENSITIVITY_MAX; level++) {
            System.out.printf("sensibilité %+d : seuil %.3f%n", level, back.effectiveThreshold(level));
        }
    }

    private static short[] fixedLength(short[] in) {
        short[] out = new short[CLIP_SAMPLES];
        System.arraycopy(in, 0, out, 0, Math.min(in.length, CLIP_SAMPLES));
        return out;
    }

    private static short[] readWav(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 12;
        while (pos + 8 <= bytes.length) {
            String id = new String(bytes, pos, 4, "US-ASCII");
            int size = buf.getInt(pos + 4);
            if (id.equals("fmt ")) {
                if (buf.getShort(pos + 10) != 1 || buf.getInt(pos + 12) != 16000 || buf.getShort(pos + 22) != 16) {
                    throw new IOException("WAV attendu : mono, 16 kHz, 16 bits : " + new File(path.toString()).getName());
                }
            } else if (id.equals("data")) {
                int n = Math.min(size, bytes.length - pos - 8) / 2;
                short[] out = new short[n];
                buf.position(pos + 8);
                buf.asShortBuffer().get(out);
                return out;
            }
            pos += 8 + size + (size & 1);
        }
        throw new IOException("Pas de bloc data : " + path);
    }
}
