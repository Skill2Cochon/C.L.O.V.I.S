package app.clovis.pocket;

import ai.onnxruntime.OrtException;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Banc d'essai PC AVEC modèles (hors APK) : le VRAI {@link HotwordDetector}, ancien modèle ({@link MelModel}) contre
 * {@link MelJava}, en flux bloc par bloc sur les mêmes blocs int16. Critère : écart de score hey_jarvis brut ≤ 0,005 par
 * bloc ET aucune décision différente aux seuils 0,5 et 0,3 / 0,7, ET cosinus ancien/Java des embeddings ≥
 * {@link #COSINE_LIMIT} sur chaque bloc de chaque flux (les écarts d'embedding sont affichés en plus). Le critère de décision
 * est VIDE si aucun flux ne dépasse 0,5 avec l'ancien modèle : le banc affiche combien le font, et, si des WAV sont donnés,
 * « AVERTISSEMENT : aucun réveil dans le corpus » quand aucun d'eux ne le fait. Vérifie aussi le constructeur de production
 * (embedding, mot), identique à MelJava, et la fermeture sans fuite quand la construction échoue.
 * L'ancien modèle vient du dossier de référence (tools/spectre-reference, hors APK et hors dépôt public) ; l'embedding et
 * le mot, du dossier des modèles (android/assets/wake).
 * WAV : facultatifs, en arguments et/ou dans le dossier de {@code CLOVIS_MEL_WAVS} (propriété ou variable d'environnement),
 * lus jamais écrits, jamais exigés ; aucun n'est fourni avec le dépôt.
 * usage : MelDetectorCheck <dossier référence> <dossier modèles> [fichier.wav]...   (code 1 si un critère n'est pas tenu)
 */
public final class MelDetectorCheck {
    static final double SCORE_LIMIT = 0.005;
    /** Similarité cosinus minimale, bloc par bloc, entre les embeddings de l'ancien modèle et de Java. */
    static final double COSINE_LIMIT = 0.9999;
    private static final float DECISION = 0.5f;
    private static final float[] THRESHOLDS = {0.3f, 0.5f, 0.7f};
    private static final int SECONDS = 8 * 16000;

    /** Ancien modèle de spectre, lu dans le dossier de référence (hors dépôt public). */
    private final byte[] melModel;
    private final byte[] embeddingModel;
    private final byte[] wakeModel;
    private int failures;
    private double cosineMin = 1;
    private long decisionBlocks;
    private long decisionDiffs;
    private int flowsOver;
    private int wavFlows;
    private int wavFlowsOver;

    private MelDetectorCheck(Path reference, Path models) throws Exception {
        melModel = Files.readAllBytes(reference.resolve("melspectrogram.onnx"));
        embeddingModel = Files.readAllBytes(models.resolve("embedding_model.onnx"));
        wakeModel = Files.readAllBytes(models.resolve("hey_jarvis_v0.1.onnx"));
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage : MelDetectorCheck <dossier référence> <dossier modèles> [fichier.wav]...");
            System.exit(2);
        }
        Locale.setDefault(Locale.ROOT);
        System.exit(run(Paths.get(args[0]), Paths.get(args[1]), Arrays.copyOfRange(args, 2, args.length)));
    }

    /** 0 si tous les critères sont tenus, 1 sinon. */
    static int run(Path reference, Path models, String[] wavs) throws Exception {
        return new MelDetectorCheck(reference, models).run(wavs);
    }

    private int run(String[] wavs) throws Exception {
        System.out.println("== Détecteur réel, flux bloc par bloc : ancien modèle contre MelJava (critère : score ≤ " + SCORE_LIMIT + ") ==");
        System.out.printf("%-26s %6s %12s %14s %12s %10s %s%n", "flux", "blocs", "emb. max", "emb. moy.blocs", "score max",
                "score ancien max", "décisions différentes 0,3 / 0,5 / 0,7, cosinus min");
        List<String> names = new ArrayList<>();
        List<float[]> streams = new ArrayList<>();
        add(names, streams, "pseudo-vocal", MelTestSignals.vocal(SECONDS));
        add(names, streams, "bruit blanc ±1000", MelTestSignals.white(SECONDS, 1000, 5));
        add(names, streams, "silence puis éclat", MelTestSignals.silenceThenBurst(SECONDS));
        add(names, streams, "balayage", MelTestSignals.sweep(SECONDS));
        add(names, streams, "balayage +-1 LSB", MelTestSignals.withLsbNoise(MelTestSignals.sweep(SECONDS), 31));
        add(names, streams, "bruit rose", MelTestSignals.pink(SECONDS, 77));
        add(names, streams, "préchauffage", MelTestSignals.white(SECONDS, 1000, 1234));
        add(names, streams, "sinus 7000 Hz a100", MelTestSignals.sine(SECONDS, 7000, 100));
        add(names, streams, "sinus 1000 Hz a30000", MelTestSignals.sine(SECONDS, 1000, 30000));
        int synthetic = names.size();
        for (String wav : withFolder(wavs)) {
            try {
                float[] speech = MelTestSignals.readWav(Paths.get(wav));
                float[] padded = new float[speech.length + 2 * 16000];
                System.arraycopy(speech, 0, padded, 16000, speech.length);
                add(names, streams, new File(wav).getName(), padded);
            } catch (IOException e) {
                System.out.println("WAV ignoré : " + e.getMessage());
            }
        }
        for (int i = 0; i < names.size(); i++) {
            oldAgainstJava(names.get(i), shorts(streams.get(i)), i >= synthetic);
        }
        decisionCriteria();
        short[] vocal = shorts(streams.get(0));
        productionConstructor(vocal);
        failedConstruction();
        System.out.println(failures == 0 ? "MelDetectorCheck : critères tenus" : "MelDetectorCheck : " + failures + " critère(s) NON tenu(s)");
        return failures == 0 ? 0 : 1;
    }

    /** Les WAV des arguments, plus ceux du dossier CLOVIS_MEL_WAVS s'il existe (jamais exigé), sans doublon. */
    static String[] withFolder(String[] given) {
        Set<String> all = new LinkedHashSet<>(Arrays.asList(given));
        String dir = System.getProperty("CLOVIS_MEL_WAVS", System.getenv("CLOVIS_MEL_WAVS"));
        if (dir != null && !dir.isEmpty()) {
            try (Stream<Path> files = Files.list(Paths.get(dir))) {
                files.filter(f -> f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".wav")).sorted()
                        .forEach(f -> all.add(f.toString()));
            } catch (IOException | RuntimeException e) {
                System.out.println("CLOVIS_MEL_WAVS ignoré (dossier illisible) : " + dir);
            }
        }
        return all.toArray(new String[0]);
    }

    private static void add(List<String> names, List<float[]> streams, String name, float[] signal) {
        names.add(name);
        streams.add(signal);
    }

    private static short[][] blocksOf(short[] pcm) {
        short[][] blocks = new short[pcm.length / HotwordDetector.CHUNK][];
        for (int i = 0; i < blocks.length; i++) {
            blocks[i] = Arrays.copyOfRange(pcm, i * HotwordDetector.CHUNK, (i + 1) * HotwordDetector.CHUNK);
        }
        return blocks;
    }

    /** Arrondi et borné int16, comme le short du micro. */
    private static short[] shorts(float[] signal) {
        short[] pcm = new short[signal.length];
        float[] q = MelTestSignals.quantize(signal);
        for (int i = 0; i < pcm.length; i++) {
            pcm[i] = (short) q[i];
        }
        return pcm;
    }

    private HotwordDetector oldDetector() throws Exception {
        return new HotwordDetector(new MelModel(melModel), embeddingModel, wakeModel);
    }

    private HotwordDetector javaDetector() throws Exception {
        return new HotwordDetector(new MelJava(), embeddingModel, wakeModel);
    }

    private void criterion(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-90s %s%n", label, ok ? "OK" : "NON TENU");
    }

    // ---- ancien modèle contre MelJava

    private void oldAgainstJava(String name, short[] pcm, boolean wav) throws Exception {
        try (HotwordDetector old = oldDetector(); HotwordDetector java = javaDetector()) {
            int blocks = 0;
            double embMax = 0;
            double embSum = 0;
            double scoreMax = 0;
            double oldScoreMax = 0;
            int[] flips = new int[THRESHOLDS.length];
            double cosine = 1;
            for (short[] block : blocksOf(pcm)) {
                float[] a = old.feedEmbedding(block);
                float[] b = java.feedEmbedding(block);
                double blockMax = 0;
                for (int k = 0; k < a.length; k++) {
                    blockMax = Math.max(blockMax, Math.abs((double) a[k] - b[k]));
                }
                cosine = Math.min(cosine, cosine(a, b));
                float sa = old.wakeScore();
                float sb = java.wakeScore();
                decisionBlocks++;
                decisionDiffs += (sa >= DECISION) != (sb >= DECISION) ? 1 : 0;
                embMax = Math.max(embMax, blockMax);
                embSum += blockMax;
                scoreMax = Math.max(scoreMax, Math.abs((double) sa - sb));
                oldScoreMax = Math.max(oldScoreMax, sa);
                for (int t = 0; t < THRESHOLDS.length; t++) {
                    flips[t] += (sa >= THRESHOLDS[t]) != (sb >= THRESHOLDS[t]) ? 1 : 0;
                }
                blocks++;
            }
            boolean flipped = flips[0] + flips[1] + flips[2] > 0;
            cosineMin = Math.min(cosineMin, cosine);
            flowsOver += oldScoreMax > DECISION ? 1 : 0;
            wavFlows += wav ? 1 : 0;
            wavFlowsOver += wav && oldScoreMax > DECISION ? 1 : 0;
            System.out.printf("%-26s %6d %12.3e %14.3e %12.3e %10.4f   %d / %d / %d, cos %.6f%s%n", name, blocks, embMax,
                    embSum / Math.max(1, blocks), scoreMax, oldScoreMax, flips[0], flips[1], flips[2], cosine,
                    scoreMax > SCORE_LIMIT || flipped ? "  <-- HORS CRITÈRE" : cosine < COSINE_LIMIT ? "  <-- COSINUS" : "");
            failures += scoreMax > SCORE_LIMIT || flipped ? 1 : 0;
        }
    }

    /** Similarité cosinus de deux embeddings (1 si les deux sont nulles, 0 si une seule l'est). */
    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int k = 0; k < a.length; k++) {
            dot += (double) a[k] * b[k];
            na += (double) a[k] * a[k];
            nb += (double) b[k] * b[k];
        }
        return na == 0 || nb == 0 ? (na == nb ? 1 : 0) : dot / Math.sqrt(na * nb);
    }

    /** Critères agrégés sur tous les flux : cosinus des embeddings, décisions à 0,5, et honnêteté sur le corpus. */
    private void decisionCriteria() {
        criterion(String.format(Locale.ROOT, "cosinus des embeddings ancien/Java ≥ %s sur chaque bloc de chaque flux (min %.6f)",
                COSINE_LIMIT, cosineMin), cosineMin >= COSINE_LIMIT);
        criterion("score : décision à " + DECISION + " identique bloc par bloc (" + decisionDiffs + " différente(s) sur "
                + decisionBlocks + " blocs)", decisionDiffs == 0);
        System.out.println("flux dont le score de l'ancien modèle dépasse " + DECISION + " : " + flowsOver + " (dont WAV : "
                + wavFlowsOver + " sur " + wavFlows + ") ; sans réveil le critère de décision ne prouve rien");
        if (wavFlows > 0 && wavFlowsOver == 0) {
            System.out.println("AVERTISSEMENT : aucun réveil dans le corpus");
        }
    }

    // ---- détecteur de production

    /** Le constructeur de production (embedding, mot) rend, bit à bit, ce que donne MelJava passé explicitement. */
    private void productionConstructor(short[] pcm) throws Exception {
        System.out.println("== Constructeur de production (calcul Java) ==");
        try (HotwordDetector reference = javaDetector(); HotwordDetector production = new HotwordDetector(embeddingModel, wakeModel)) {
            boolean same = true;
            for (short[] block : blocksOf(pcm)) {
                same &= Arrays.equals(reference.feedEmbedding(block), production.feedEmbedding(block));
                same &= reference.wakeScore() == production.wakeScore();
            }
            criterion("HotwordDetector(embedding, mot) identique bit à bit à MelJava passé explicitement", same);
        }
    }

    /** Source suiveuse : compte les fermetures. */
    private static final class Spy implements MelSource {
        int closes;
        Exception failure;

        @Override
        public float[][] frames(float[] input) throws Exception {
            throw failure != null ? failure : new IllegalStateException("ne devrait pas être appelé");
        }

        @Override
        public void close() {
            closes++;
        }
    }

    private void failedConstruction() {
        byte[] garbage = {1, 2, 3, 4};
        Spy first = new Spy();
        boolean thrown = false;
        try {
            new HotwordDetector(first, garbage, wakeModel);
        } catch (Exception | LinkageError e) {
            thrown = true;
        }
        criterion("embedding invalide : le constructeur échoue et ferme le MelSource", thrown && first.closes == 1);
        Spy second = new Spy();
        thrown = false;
        try {
            new HotwordDetector(second, embeddingModel, garbage);
        } catch (Exception | LinkageError e) {
            thrown = true;
        }
        criterion("modèle du mot invalide : le constructeur échoue et ferme le MelSource", thrown && second.closes == 1);
        Spy third = new Spy();
        thrown = false;
        try {
            new HotwordDetector(third, embeddingModel, wakeModel);
        } catch (Exception | LinkageError e) {
            thrown = true;
        }
        criterion("préchauffage qui échoue (source en panne) : le constructeur échoue et ferme le MelSource", thrown && third.closes == 1);
        Spy fourth = new Spy();
        fourth.failure = new IOException("asset");
        Exception seen = null;
        try {
            new HotwordDetector(fourth, embeddingModel, wakeModel);
        } catch (Exception e) {
            seen = e;
        }
        criterion("source en IOException : OrtException « Spectre mel » qui garde la cause (initCause), source fermée",
                seen instanceof OrtException && seen.getMessage().startsWith("Spectre mel") && seen.getCause() == fourth.failure
                        && fourth.closes == 1);
    }
}
