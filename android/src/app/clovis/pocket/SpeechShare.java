package app.clovis.pocket;

import java.util.Arrays;

/**
 * Décision pure (1.49, banc SpeechShareCheck) : y a-t-il assez de parole dans la lecture de 20 s de l'apprentissage de la
 * voix ? Avant, un bloc comptait comme parole à 20 % du niveau MAXIMUM de l'enregistrement : un seul pic fort (toux,
 * doigt sur le micro, bruit de l'appui) rendait toute la lecture « silencieuse ». Maintenant la référence est le
 * {@value #REFERENCE_PERCENTILE_PCT}e centile des blocs utiles (sans le silence ajouté en tête et en fin), que jusqu'à
 * 10 % de blocs bruyants ne peuvent pas tirer vers le haut.
 *
 * <p>« Trop faible » (reprise 1.49) : maximum sous {@link #MIN_SPEECH_RMS} (règle de la 1.48, inchangée), ou référence
 * sous {@link #MIN_REFERENCE_RMS} (un pic sur du silence n'est pas une lecture). Une voix basse qui touche 200 une fois
 * passe, comme en 1.48. Garde « plate » : référence sous {@link #FLAT_RATIO} fois le 10e centile = niveau presque
 * constant (ronflement, souffle continu), pas de la parole. Elle n'attrape QUE ce cas : un bruit qui varie autant
 * qu'une voix (ventilateur irrégulier, musique, souffle par bouffées) passe, comme en 1.48 ; il faudrait un détecteur
 * de voix pour le refuser. Aucun audio, des niveaux seulement.
 */
final class SpeechShare {
    static final float MIN_SPEECH_RMS = 200f;
    static final float SPEECH_BLOCK_SHARE = 0.25f;
    static final float SPEECH_BLOCK_RELATIVE = 0.2f;
    static final double REFERENCE_PERCENTILE = 0.90;
    static final int REFERENCE_PERCENTILE_PCT = 90;
    /** Sous ce niveau de référence, la lecture est trop faible même si un pic dépasse {@link #MIN_SPEECH_RMS}. */
    static final float MIN_REFERENCE_RMS = 80f;
    static final double FLOOR_PERCENTILE = 0.10;
    /** Sous ce rapport référence / 10e centile, les niveaux sont presque constants : bruit de fond, pas de parole. */
    static final float FLAT_RATIO = 1.25f;

    enum Reason { FAIBLE, PAS_ASSEZ }

    /** Résultat et nombres du refus (jamais d'audio) : blocs parlés, blocs utiles, niveau de référence, niveau maximum. */
    static final class Verdict {
        final boolean ok;
        final Reason reason;     // null si accepté
        final int spoken;
        final int useful;
        final float reference;
        final float max;

        Verdict(boolean ok, Reason reason, int spoken, int useful, float reference, float max) {
            this.ok = ok;
            this.reason = reason;
            this.spoken = spoken;
            this.useful = useful;
            this.reference = reference;
            this.max = max;
        }
    }

    private SpeechShare() {
    }

    /** {@code rms} : un niveau par bloc, {@code leadPad} blocs de silence ajoutés en tête et {@code tailPad} en fin. */
    static Verdict judge(float[] rms, int leadPad, int tailPad) {
        if (rms == null || rms.length - leadPad - tailPad <= 0) {
            return new Verdict(false, Reason.FAIBLE, 0, 0, 0f, 0f);
        }
        int useful = rms.length - leadPad - tailPad;
        float[] data = Arrays.copyOfRange(rms, leadPad, leadPad + useful);
        float max = 0f;
        for (float v : rms) {
            max = Math.max(max, v);
        }
        float reference = percentile(data, REFERENCE_PERCENTILE);
        if (max < MIN_SPEECH_RMS || reference < MIN_REFERENCE_RMS) {
            return new Verdict(false, Reason.FAIBLE, 0, useful, reference, max);
        }
        float floor = percentile(data, FLOOR_PERCENTILE);
        if (reference < floor * FLAT_RATIO) {
            return new Verdict(false, Reason.PAS_ASSEZ, 0, useful, reference, max);
        }
        int spoken = 0;
        for (float v : data) {
            if (v >= reference * SPEECH_BLOCK_RELATIVE) {
                spoken++;
            }
        }
        boolean ok = spoken >= useful * SPEECH_BLOCK_SHARE;
        return new Verdict(ok, ok ? null : Reason.PAS_ASSEZ, spoken, useful, reference, max);
    }

    /** Lecture d'un enregistrement de l'apprentissage : les silences ajoutés sont ceux de {@link VoiceprintMatcher}. */
    static Verdict judgeClip(VoiceprintMatcher.Clip clip) {
        return clip == null ? judge(null, 0, 0)
                : judge(clip.rms, VoiceprintMatcher.LEAD_PAD_BLOCKS, VoiceprintMatcher.TAIL_PAD_BLOCKS);
    }

    /** Message de refus de l'étape de lecture : {@code null} si acceptée ; verdict nul = « trop faible ». */
    static String problemOf(Verdict verdict, String tooQuiet, String tooShort) {
        if (verdict == null) {
            return tooQuiet;
        }
        return verdict.ok ? null : verdict.reason == Reason.FAIBLE ? tooQuiet : tooShort;
    }

    /** Centile {@code p} (0 à 1) par rang : l'élément d'indice ceil(p × n) - 1 du tableau trié ; 0 si vide. */
    static float percentile(float[] values, double p) {
        if (values == null || values.length == 0) {
            return 0f;
        }
        float[] sorted = values.clone();
        Arrays.sort(sorted);
        int index = (int) Math.ceil(p * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
    }
}
