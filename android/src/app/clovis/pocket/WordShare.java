package app.clovis.pocket;

import java.util.Arrays;

/**
 * Décision pure (1.49, banc WordShareCheck) de l'étape du MOT de l'apprentissage de la voix : mot seul, formule
 * « Hey Jarvis » et nom seul. Avant, un bloc comptait comme parlé à 20 % du niveau MAXIMUM du clip : un pic d'appui sur
 * le bouton (6000 sur un mot à 800) laissait 1 bloc parlé, sous {@link #MIN_WORD_BLOCKS}, et l'utilisateur était refusé.
 *
 * <p>Référence robuste d'un clip COURT (2,5 à 3 s, soit 31 à 37 blocs : un centile n'a pas de sens sur si peu de blocs,
 * le 90e centile d'un mot de 10 blocs tombe sur 3 blocs de parole) : le {@value #REFERENCE_RANK}e bloc le plus fort des
 * blocs utiles (sans le silence ajouté). Choix : un bruit d'appui dure un ou deux blocs (80 à 160 ms) ; le 3e bloc le
 * plus fort ne peut venir de lui, il vient du mot. Un mot de moins de 3 blocs nets (240 ms) n'est pas « Jarvis » : il
 * tombe sous {@link #MIN_REFERENCE_RMS} et est refusé « trop faible », au lieu d'un pic qui passerait pour la parole.
 * Limite connue : un parasite de 3 blocs ou plus, plus fort que le mot, redevient la référence.
 *
 * <p>Les contrôles de bord (mot coupé en fin, formule coupée au début) demandent DEUX blocs parlés de suite : un pic
 * isolé sur le premier ou le dernier bloc n'est pas une parole coupée. La durée de la formule se mesure sans les blocs
 * parlés isolés. Mêmes seuils et mêmes refus qu'en 1.48 par ailleurs. Aucun audio, des niveaux seulement.
 */
final class WordShare {
    static final float MIN_WORD_RMS = 250f;
    /** Sous ce niveau de référence, il n'y a pas de mot (un pic seul, ou moins de 3 blocs nets). */
    static final float MIN_REFERENCE_RMS = 100f;
    static final int REFERENCE_RANK = 3;
    static final float SPEECH_BLOCK_RELATIVE = 0.2f;
    /** Seuil de la durée de parole de la formule : celui de VoiceprintMatcher (15 % de la référence). */
    static final float SPAN_RELATIVE = VoiceprintMatcher.SPEECH_RELATIVE_RMS;
    static final int MIN_WORD_BLOCKS = 2;
    static final int MAX_WORD_BLOCKS = 24;

    enum Reason { OK, FAIBLE, PAS_DE_PAROLE, TROP_LONG, COUPE, TROP_TOT, COURT }

    /** Résultat et nombres (jamais d'audio) : blocs parlés, blocs utiles, niveau de référence, niveau maximum. */
    static final class Verdict {
        final boolean ok;
        final Reason reason;
        final int spoken;
        final int useful;
        final float reference;
        final float max;

        Verdict(Reason reason, int spoken, int useful, float reference, float max) {
            this.ok = reason == Reason.OK;
            this.reason = reason;
            this.spoken = spoken;
            this.useful = useful;
            this.reference = reference;
            this.max = max;
        }
    }

    private WordShare() {
    }

    /** {@code rms} : un niveau par bloc, {@code leadPad} blocs de silence ajoutés en tête et {@code tailPad} en fin. */
    static Verdict judge(float[] rms, int leadPad, int tailPad, boolean phrase) {
        int useful = rms == null ? 0 : rms.length - leadPad - tailPad;
        if (useful < 2) {
            return new Verdict(Reason.FAIBLE, 0, Math.max(0, useful), 0f, 0f);
        }
        float[] data = Arrays.copyOfRange(rms, leadPad, leadPad + useful);
        float max = 0f;
        for (float v : data) {
            max = Math.max(max, v);
        }
        float reference = strongest(data, REFERENCE_RANK);
        if (max < MIN_WORD_RMS || reference < MIN_REFERENCE_RMS) {
            return new Verdict(Reason.FAIBLE, 0, useful, reference, max);
        }
        float threshold = reference * SPEECH_BLOCK_RELATIVE;
        int spoken = 0;
        for (float v : data) {
            spoken += v >= threshold ? 1 : 0;
        }
        return new Verdict(reasonOf(data, threshold, reference, spoken, phrase), spoken, useful, reference, max);
    }

    private static Reason reasonOf(float[] data, float threshold, float reference, int spoken, boolean phrase) {
        if (spoken < MIN_WORD_BLOCKS) {
            return Reason.PAS_DE_PAROLE;
        }
        if (spoken > MAX_WORD_BLOCKS) {
            return Reason.TROP_LONG;
        }
        int n = data.length;
        if (data[n - 1] >= threshold && data[n - 2] >= threshold) {
            return Reason.COUPE;
        }
        if (phrase && data[0] >= threshold && data[1] >= threshold) {
            return Reason.TROP_TOT;
        }
        return phrase && spanMs(data, reference * SPAN_RELATIVE) < VoiceprintMatcher.MIN_PHRASE_SPEECH_MS
                ? Reason.COURT : Reason.OK;
    }

    /** Clip de l'apprentissage : les silences ajoutés sont ceux de {@link VoiceprintMatcher}. */
    static Verdict judgeClip(VoiceprintMatcher.Clip clip, boolean phrase) {
        return clip == null ? judge(null, 0, 0, phrase)
                : judge(clip.rms, VoiceprintMatcher.LEAD_PAD_BLOCKS, VoiceprintMatcher.TAIL_PAD_BLOCKS, phrase);
    }

    /** Durée (ms) du premier au dernier bloc parlé NON isolé (un bloc fort entre deux blocs faibles est un pic). */
    static int spanMs(float[] data, float threshold) {
        int first = -1;
        int last = -1;
        for (int b = 0; b < data.length; b++) {
            boolean before = b > 0 && data[b - 1] >= threshold;
            boolean after = b + 1 < data.length && data[b + 1] >= threshold;
            if (data[b] >= threshold && (before || after)) {
                first = first < 0 ? b : first;
                last = b;
            }
        }
        return first < 0 ? 0 : (last - first + 1) * VoiceprintMatcher.BLOCK * 1000 / VoiceprintMatcher.SAMPLE_RATE;
    }

    /**
     * Durée de parole (ms) d'un clip d'apprentissage, sans les silences ajoutés, à partir de la même référence robuste
     * que {@link #judge} (3e bloc le plus fort, seuil {@link #SPAN_RELATIVE}) et sans les blocs parlés isolés : un pic
     * d'appui ne fausse plus la durée. 0 sans parole (clip nul, silence, référence sous {@link #MIN_REFERENCE_RMS}).
     */
    static int robustSpanMs(VoiceprintMatcher.Clip clip) {
        if (clip == null || clip.rms == null) {
            return 0;
        }
        int useful = clip.rms.length - VoiceprintMatcher.LEAD_PAD_BLOCKS - VoiceprintMatcher.TAIL_PAD_BLOCKS;
        if (useful < 2) {
            return 0;
        }
        float[] data = Arrays.copyOfRange(clip.rms, VoiceprintMatcher.LEAD_PAD_BLOCKS,
                VoiceprintMatcher.LEAD_PAD_BLOCKS + useful);
        float reference = strongest(data, REFERENCE_RANK);
        return reference < MIN_REFERENCE_RMS ? 0 : spanMs(data, reference * SPAN_RELATIVE);
    }

    /** Le {@code rank}e niveau le plus fort (1 = le maximum) ; 0 s'il y a moins de {@code rank} blocs. */
    static float strongest(float[] values, int rank) {
        if (values == null || values.length < rank) {
            return 0f;
        }
        float[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length - rank];
    }
}
