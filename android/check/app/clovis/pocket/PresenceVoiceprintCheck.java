package app.clovis.pocket;

import app.clovis.pocket.VoiceprintMatcher.Clip;
import app.clovis.pocket.VoiceprintMatcher.Voiceprint;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Banc d'essai PC (hors APK) de l'empreinte « parle » : porte G0 du copilote. TEST DE NON-RÉGRESSION DU CODE, pas preuve
 * de faisabilité (voix de synthèse). Les mêmes mesures sont faites pour « Jarvis » dans le même rapport.
 * usage : PresenceVoiceprintCheck &lt;dossier modèles&gt; &lt;dossier WAV&gt;
 * (WAV produits par tools/voiceprint-check/gen-wavs-parle.ps1 ET gen-wavs.ps1 dans le même dossier)
 */
public final class PresenceVoiceprintCheck {
    private static final int LEARN_CLIPS = 6;
    private static final int POSITIVES = 10;
    private static final int CLIP_SAMPLES = 40000;
    private static final double MIN_MARGIN = 0.04;
    private static final int[] SPANS = {1, 3};

    /** Un mot mesuré : fichiers de positifs, autres voix, phrases de contexte. */
    private static final class Word {
        final String label;
        final String positivePattern;
        final String otherPrefix;
        final String contextPrefix;

        Word(String label, String positivePattern, String otherPrefix, String contextPrefix) {
            this.label = label;
            this.positivePattern = positivePattern;
            this.otherPrefix = otherPrefix;
            this.contextPrefix = contextPrefix;
        }
    }

    /** Résultat chiffré d'une variante (gabarits d'une embedding ou de trois). */
    private static final class Outcome {
        Voiceprint print;
        int span;
        float[] testScores;
        float heldOutMax;
        float[] others;
        float otherMax;
        float[] context;
        float contextMax;

        /** Marge si la voix étrangère comptait comme un négatif : posLow moins le pire négatif (voix mélangées). */
        float mixedMargin() {
            return print.posLow - Math.max(print.negMax, otherMax);
        }

        boolean g0() {
            if (print.margin() < MIN_MARGIN || heldOutMax >= print.threshold || otherMax >= print.threshold) {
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
            System.err.println("usage : PresenceVoiceprintCheck <dossier modèles> <dossier WAV>");
            System.exit(2);
        }
        Path models = Paths.get(args[0]);
        Path wav = Paths.get(args[1]);
        boolean ok;
        try (HotwordDetector detector = new HotwordDetector(
                Files.readAllBytes(models.resolve("embedding_model.onnx")),
                Files.readAllBytes(models.resolve("hey_jarvis_v0.1.onnx")))) {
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
            Word parle = new Word("parle", "pos-parle-%02d.wav", "other-parle-", "neg-context-");
            Word jarvis = new Word("Jarvis", "pos-fr-%02d.wav", "other-en-jarvis", null);
            System.out.println("##### Jarvis (référence, banc VoiceprintCheck) #####");
            measure(jarvis, wav, embedder);
            System.out.println();
            System.out.println("##### parle (porte G0) #####");
            ok = measure(parle, wav, embedder);
        }
        System.out.println();
        System.out.println(ok ? "G0 : PASSE (marge >= 0,04, positifs de test >= seuil, heldOutMax < seuil, autre voix < seuil)"
                : "G0 : ÉCHEC");
        if (!ok) {
            System.exit(1);
        }
    }

    private static boolean measure(Word word, Path wav, VoiceprintMatcher.Embedder embedder) throws Exception {
        List<Clip> positives = new ArrayList<>();
        for (int i = 0; i < POSITIVES; i++) {
            positives.add(clip(wav.resolve(String.format(word.positivePattern, i)), true, embedder));
        }
        List<Clip> calib = new ArrayList<>();
        calib.add(clip(wav.resolve("neg-calib.wav"), false, embedder));
        List<Clip> heldOut = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            heldOut.add(clip(wav.resolve("neg-test-" + i + ".wav"), false, embedder));
        }
        List<Clip> others = clips(wav, word.otherPrefix, true, embedder);
        List<Clip> context = word.contextPrefix == null ? new ArrayList<>() : clips(wav, word.contextPrefix, false, embedder);

        Outcome best = null;
        for (int span : SPANS) {
            Outcome o = evaluate(span, positives, calib, heldOut, others, context);
            report(word, o);
            if (best == null || o.print.margin() > best.print.margin()) {
                best = o;
            }
        }
        System.out.printf("%nVARIANTE RETENUE : %d embedding(s) par gabarit%n", best.span);
        System.out.printf("%s : %s%n", word.label, best.g0() ? "critères remplis" : "critères NON remplis");
        return best.g0();
    }

    private static Outcome evaluate(int span, List<Clip> positives, List<Clip> calib, List<Clip> heldOut,
                                    List<Clip> others, List<Clip> context) {
        Outcome o = new Outcome();
        o.span = span;
        o.print = VoiceprintMatcher.calibrate(positives.subList(0, LEARN_CLIPS), calib, span, 0L);
        o.testScores = new float[positives.size() - LEARN_CLIPS];
        for (int i = 0; i < o.testScores.length; i++) {
            o.testScores[i] = VoiceprintMatcher.maxScore(positives.get(LEARN_CLIPS + i), o.print);
        }
        for (Clip c : heldOut) {
            o.heldOutMax = Math.max(o.heldOutMax, VoiceprintMatcher.maxScore(c, o.print));
        }
        o.others = scores(others, o.print);
        o.otherMax = max(o.others);
        o.context = scores(context, o.print);
        o.contextMax = max(o.context);
        return o;
    }

    private static void report(Word word, Outcome o) {
        System.out.printf("%n=== %s : gabarits de %d embedding(s) (%d vecteurs) ===%n", word.label, o.span,
                o.print.templateCount());
        System.out.println(VoiceprintMatcher.describe(o.print));
        System.out.printf("negMax %.3f, posLow %.3f, marge %.3f, seuil %.3f (sans relâchement)%n", o.print.negMax,
                o.print.posLow, o.print.margin(), o.print.threshold);
        System.out.print("positifs de test :");
        printAll(o.testScores);
        System.out.printf("heldOutMax (4 phrases hors étalonnage) : %.3f%n", o.heldOutMax);
        System.out.print("autre voix (gabarits de la voix de référence) :");
        printAll(o.others);
        System.out.printf("   -> max %.3f contre seuil %.3f%n", o.otherMax, o.print.threshold);
        System.out.printf("marge en mode mélangé (posLow - max(negMax, autre voix)) : %.3f%n", o.mixedMargin());
        if (o.context.length > 0) {
            System.out.print("phrases de contexte (parle, parler, par là, perle, pâle, balle…) :");
            printAll(o.context);
            System.out.printf("   -> max %.3f (informatif : ces phrases contiennent des mots proches)%n", o.contextMax);
        }
        System.out.println(o.g0() ? "-> critères remplis" : "-> critères NON remplis");
    }

    private static void printAll(float[] values) {
        for (float v : values) {
            System.out.printf(" %.3f", v);
        }
        System.out.println();
    }

    private static float[] scores(List<Clip> clips, Voiceprint print) {
        float[] out = new float[clips.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = VoiceprintMatcher.maxScore(clips.get(i), print);
        }
        return out;
    }

    private static float max(float[] values) {
        float m = 0f;
        for (float v : values) {
            m = Math.max(m, v);
        }
        return m;
    }

    private static List<Clip> clips(Path dir, String prefix, boolean fixed, VoiceprintMatcher.Embedder embedder)
            throws Exception {
        List<Path> files;
        try (Stream<Path> list = Files.list(dir)) {
            files = list.filter(p -> p.getFileName().toString().startsWith(prefix)
                    && p.getFileName().toString().endsWith(".wav")).collect(Collectors.toList());
        }
        Collections.sort(files);
        if (files.isEmpty()) {
            throw new IOException("Aucun WAV « " + prefix + "* » dans " + dir);
        }
        List<Clip> out = new ArrayList<>();
        for (Path p : files) {
            out.add(clip(p, fixed, embedder));
        }
        return out;
    }

    private static Clip clip(Path path, boolean fixed, VoiceprintMatcher.Embedder embedder) throws Exception {
        short[] pcm = readWav(path);
        return VoiceprintMatcher.buildClip(fixed ? fixedLength(pcm) : pcm, embedder);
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
                    throw new IOException("WAV attendu : mono, 16 kHz, 16 bits : " + path.getFileName());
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
