package app.clovis.pocket;

import app.clovis.pocket.VoiceprintMatcher.Clip;
import app.clovis.pocket.VoiceprintMatcher.Voiceprint;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Banc PC (hors APK, hors build) de l'empreinte « formule entière » (1.26) : apprend « Hey Jarvis » (6 répétitions de
 * synthèse, 3 s chacune comme la séance, 0,3 s de silence en tête) et 20 s de parole, pour CHAQUE span du balayage
 * ({@link VoiceprintMatcher#SWEEP_SPANS}), puis mesure les scores sur 4 « Hey Jarvis » non appris, sur 10 « Jarvis »
 * seuls, sur 5 phrases ordinaires qui contiennent « Jarvis » et sur ~60 s de parole hors étalonnage. Donne aussi le
 * span que retient la règle de l'app ({@link VoiceprintMatcher#choose}). 1.26 bis : 3 « Jarvis » seuls
 * (alone-learn-N.wav, autres variantes de débit et de hauteur) sont pris comme négatifs d'apprentissage ; la mesure
 * se fait sur les 10 name-fr-NN, jamais appris. Chaque span est donné avec et sans ces négatifs. Seule preuve hors téléphone que l'empreinte
 * distingue la formule du nom seul, en voix de synthèse : elle ne prédit pas la voix de l'utilisateur.
 * usage : PhraseVoiceprintCheck &lt;dossier modèles ONNX&gt; &lt;dossier WAV de gen-wavs-phrase.ps1&gt;
 * Code de sortie : 0 (mesure), 2 (arguments ou fichiers manquants).
 */
public final class PhraseVoiceprintCheck {
    private static final int RATE = 16000;
    private static final int LEARN = 6;
    private static final int CLIP_SAMPLES = 3 * RATE;
    private static final int LEAD_SAMPLES = RATE * 3 / 10;

    private PhraseVoiceprintCheck() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage : PhraseVoiceprintCheck <dossier modèles> <dossier WAV>");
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
        List<Clip> hey = clips(embedder, wav, "hey-fr-%02d.wav", 10, true);
        List<Clip> name = clips(embedder, wav, "name-fr-%02d.wav", 10, true);
        List<Clip> ctx = clips(embedder, wav, "ctx-%d.wav", 5, false);
        List<Clip> calib = new ArrayList<>();
        calib.add(VoiceprintMatcher.buildClip(TranscriberCheck.readWav(wav.resolve("neg-calib.wav")), embedder));
        List<Clip> test = clips(embedder, wav, "neg-test-%d.wav", 4, false);
        List<Clip> aloneLearn = clips(embedder, wav, "alone-learn-%d.wav", 3, true);
        List<Clip> learn = hey.subList(0, LEARN);
        List<Clip> heldOut = hey.subList(LEARN, hey.size());
        // Reprise 1.26 : durée de parole (contrôle « formule trop courte » de la séance, seuil 0,7 s).
        durations("« Hey Jarvis » (10)", hey);
        durations("« Jarvis » seul (10)", name);
        durations("« Jarvis » seul appris (3)", aloneLearn);
        System.out.printf(Locale.ROOT, "parole médiane des 6 formules apprises : %d ms, des 3 noms seuls appris : %d ms ;"
                        + " séance refusée pour « hey » manquant : %s%n", VoiceprintMatcher.medianSpeechMs(learn),
                VoiceprintMatcher.medianSpeechMs(aloneLearn), VoiceprintMatcher.heyMissing(learn, aloneLearn));
        System.out.printf(Locale.ROOT, "contre-épreuve : 6 « Jarvis » seuls dits à l'étape formule -> refusée : %s%n",
                VoiceprintMatcher.heyMissing(name.subList(0, LEARN), aloneLearn));

        List<Voiceprint> before = new ArrayList<>();
        List<Voiceprint> candidates = new ArrayList<>();
        System.out.println("apprentissage : 6 « Hey Jarvis » + 20 s de parole + 3 « Jarvis » seuls (négatifs), voix Hortense ;"
                + " seuil étage 1 = seuil - 0,03 ; mesure sur 10 « Jarvis » seuls JAMAIS appris");
        for (int span : VoiceprintMatcher.SWEEP_SPANS) {
            Voiceprint old = VoiceprintMatcher.calibrate(learn, calib, span, 0L);
            Voiceprint print = VoiceprintMatcher.calibrate(learn, calib, aloneLearn, span, 0L);
            before.add(old);
            candidates.add(print);
            System.out.printf(Locale.ROOT, "%n%s%n", VoiceprintMatcher.describeSpan(print));
            System.out.printf(Locale.ROOT, "  sans nom seul (rapport APP) : seuil %.3f ; avec : seuil %.3f%n",
                    old.threshold, print.threshold);
            float stage1 = print.threshold - WakeEngine.STAGE1_RELAX;
            report("  « Hey Jarvis » non appris", heldOut, print, stage1);
            report("  « Jarvis » seul        ", name, print, stage1);
            report("  phrases avec « Jarvis »", ctx, print, stage1);
            report("  parole ~60 s           ", test, print, stage1);
            float oldStage1 = old.threshold - WakeEngine.STAGE1_RELAX;
            report("  [sans nom seul] « Jarvis » seul", name, old, oldStage1);
        }
        Voiceprint chosen = VoiceprintMatcher.choose(candidates, VoiceprintMatcher.FORM_HEY_NAME);
        System.out.printf(Locale.ROOT, "%nspan retenu par la nouvelle règle (forme hey_name, avec nom seul) : %s%n",
                chosen == null ? "aucun (séance refusée)" : chosen.span + " (" + VoiceprintMatcher.describe(chosen) + ")");
        if (chosen != null) {
            float stage1 = chosen.threshold - WakeEngine.STAGE1_RELAX;
            report("  « Hey Jarvis » non appris", heldOut, chosen, stage1);
            report("  « Jarvis » seul        ", name, chosen, stage1);
            report("  phrases avec « Jarvis »", ctx, chosen, stage1);
            report("  parole ~60 s           ", test, chosen, stage1);
        }
        Voiceprint previous = VoiceprintMatcher.choose(before, VoiceprintMatcher.FORM_HEY_NAME);
        System.out.printf(Locale.ROOT, "pour comparaison, règle du rapport APP (sans nom seul) : %s%n",
                previous == null ? "aucun" : "span " + previous.span + ", séparation " + previous.separation().label);
        Voiceprint nameRule = VoiceprintMatcher.choose(candidates, VoiceprintMatcher.FORM_NAME);
        System.out.printf(Locale.ROOT, "pour comparaison, forme name : %s%n",
                nameRule == null ? "aucun" : "span " + nameRule.span);
    }

    /** Durée de parole de chaque clip et nombre refusé par la séance en forme formule (sous 0,7 s). */
    private static void durations(String label, List<Clip> clips) {
        StringBuilder all = new StringBuilder();
        int refused = 0;
        for (Clip clip : clips) {
            int ms = VoiceprintMatcher.speechSpanMs(clip);
            all.append(' ').append(ms);
            refused += ms < VoiceprintMatcher.MIN_PHRASE_SPEECH_MS ? 1 : 0;
        }
        System.out.printf(Locale.ROOT, "durée de parole %s : refusés comme formule (< %d ms) %d/%d ;%s ms%n", label,
                VoiceprintMatcher.MIN_PHRASE_SPEECH_MS, refused, clips.size(), all);
    }

    /** Scores max par clip ; nombre au-dessus du seuil de l'empreinte et du seuil effectif de l'étage 1. */
    private static void report(String label, List<Clip> clips, Voiceprint print, float stage1) {
        StringBuilder scores = new StringBuilder();
        int overThreshold = 0;
        int overStage1 = 0;
        float min = Float.MAX_VALUE;
        float max = 0f;
        for (Clip clip : clips) {
            float s = VoiceprintMatcher.maxScore(clip, print);
            scores.append(String.format(Locale.ROOT, " %.3f", s));
            overThreshold += s >= print.threshold ? 1 : 0;
            overStage1 += s >= stage1 ? 1 : 0;
            min = Math.min(min, s);
            max = Math.max(max, s);
        }
        System.out.printf(Locale.ROOT, "%s : min %.3f max %.3f, >= seuil %d/%d, >= étage 1 %d/%d ;%s%n", label, min, max,
                overThreshold, clips.size(), overStage1, clips.size(), scores);
    }

    private static List<Clip> clips(VoiceprintMatcher.Embedder embedder, Path dir, String pattern, int count,
                                    boolean likeSession) throws Exception {
        List<Clip> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            short[] pcm = TranscriberCheck.readWav(dir.resolve(String.format(pattern, i)));
            out.add(VoiceprintMatcher.buildClip(likeSession ? session(pcm) : pcm, embedder));
        }
        return out;
    }

    /** Comme une répétition de la séance : 3 s, la parole commence 0,3 s après le début. */
    private static short[] session(short[] pcm) {
        short[] out = new short[CLIP_SAMPLES];
        System.arraycopy(pcm, 0, out, LEAD_SAMPLES, Math.min(pcm.length, CLIP_SAMPLES - LEAD_SAMPLES));
        return out;
    }
}
