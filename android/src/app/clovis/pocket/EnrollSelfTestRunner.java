package app.clovis.pocket;

import org.vosk.Model;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Mesure Vosk de l'auto-test d'un nom libre (lot 4, §1 écran 5). Les répétitions passent par l'étage 2 en mode nom
 * (le nom seul, comme pendant l'apprentissage) ; la lecture de 20 s est balayée fenêtre par fenêtre (pas de 240 ms)
 * dans les DEUX modes (« hey » et nom seul), pour que changer de forme plus tard ne réveille pas davantage. Aucun audio
 * n'est gardé ici : l'appelant efface les clips après la mesure. Non thread-safe : un seul fil (celui de la séance).
 * <p>
 * Forme « formule entière » (1.26, réglage hey) : les répétitions sont des « Hey &lt;nom&gt; » ; chacune, précédée de
 * {@link #PHRASE_LEAD_SAMPLES} de silence (le calme qu'exige l'étage 2), passe par la règle {@link PhraseRule} : elle
 * compte avec la confiance du nom si la règle l'accepte, 0 sinon. La lecture est balayée avec cette règle et en mode
 * nom seul (modes « hey_name » et « nom »).
 */
final class EnrollSelfTestRunner {
    private static final int BLOCK = 1280;
    private static final int TAIL = 5 * BLOCK;
    /** Silence mis devant une répétition « formule » : 0,5 s (calme et début minimal de l'étage 2). */
    static final int PHRASE_LEAD_SAMPLES = 8000;
    static final String MODE_PHRASE = VoiceprintMatcher.FORM_HEY_NAME;

    private EnrollSelfTestRunner() {
    }

    /** Mesure et décision ; {@code clipsErased} reste faux (voir {@link EnrollSelfTest.Result#erased()}). */
    static EnrollSelfTest.Result run(Model model, WakeName name, List<short[]> words, short[] reading)
            throws IOException {
        return run(model, name, words, reading, false);
    }

    /** {@code phrase} vrai : forme « formule entière » (voir l'en-tête) ; faux : la mesure du lot 1.25 à l'identique. */
    static EnrollSelfTest.Result run(Model model, WakeName name, List<short[]> words, short[] reading, boolean phrase)
            throws IOException {
        if (phrase) {
            return runPhrase(model, name, words, reading);
        }
        List<Double> confidences = new ArrayList<>();
        int[] counts = new int[2];
        try (WakeVerifier nameMode = new WakeVerifier(model, WakeDecision.Mode.NAME, name)) {
            for (short[] clip : words) {
                confidences.add(nameMode.verifyDetailed(clip).wakeConfidence);
            }
            scan(nameMode, reading, counts);
        }
        try (WakeVerifier heyMode = new WakeVerifier(model, WakeDecision.Mode.HEY, name)) {
            scan(heyMode, reading, counts);
        }
        return EnrollSelfTest.judge(name.display, confidences, counts[0], counts[1],
                Arrays.asList(WakeDecision.Mode.HEY.setting, WakeDecision.Mode.NAME.setting), false);
    }

    private static EnrollSelfTest.Result runPhrase(Model model, WakeName name, List<short[]> words, short[] reading)
            throws IOException {
        List<Double> confidences = new ArrayList<>();
        int[] counts = new int[2];
        try (WakeVerifier phraseMode = new WakeVerifier(model, WakeDecision.Mode.HEY, name, true)) {
            for (short[] clip : words) {
                short[] padded = withLead(clip);
                try {
                    confidences.add(phraseConfidence(phraseMode.verifyDetailed(padded)));
                } finally {
                    Arrays.fill(padded, (short) 0); // copie d'audio : effacée tout de suite
                }
            }
            scan(phraseMode, reading, counts);
        }
        try (WakeVerifier nameMode = new WakeVerifier(model, WakeDecision.Mode.NAME, name)) {
            scan(nameMode, reading, counts);
        }
        return EnrollSelfTest.judge(name.display, confidences, counts[0], counts[1],
                Arrays.asList(MODE_PHRASE, WakeDecision.Mode.NAME.setting), false);
    }

    /** Confiance comptée pour une répétition « formule » : celle du nom si la règle accepte, 0 sinon. */
    static double phraseConfidence(WakeVerifier.Outcome outcome) {
        return outcome.accepted ? outcome.wakeConfidence : 0.0;
    }

    /** Copie de la répétition précédée de {@link #PHRASE_LEAD_SAMPLES} de silence. */
    static short[] withLead(short[] clip) {
        short[] out = new short[PHRASE_LEAD_SAMPLES + clip.length];
        System.arraycopy(clip, 0, out, PHRASE_LEAD_SAMPLES, clip.length);
        return out;
    }

    /** Toutes les fins de fenêtre de la lecture, pas de 240 ms ; counts[0] += fenêtres, counts[1] += réveils. */
    private static void scan(WakeVerifier verifier, short[] reading, int[] counts) {
        if (reading == null || reading.length == 0) {
            return;
        }
        int length = verifier.windowSamples();
        for (int end = BLOCK; end <= reading.length + TAIL; end += EnrollSelfTest.READING_STEP_SAMPLES) {
            counts[0]++;
            if (verifier.verifyDetailed(window(reading, end, length)).accepted) {
                counts[1]++;
            }
        }
    }

    /** Les {@code length} échantillons qui finissent à {@code end}, complétés de silence avant et après. */
    static short[] window(short[] audio, int end, int length) {
        short[] out = new short[length];
        int from = end - length;
        for (int i = 0; i < length; i++) {
            int src = from + i;
            out[i] = src >= 0 && src < audio.length ? audio[src] : 0;
        }
        return out;
    }
}
