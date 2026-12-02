package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Mot d'éveil par empreinte (« few-shot ») : compare en continu les embeddings entendues (96 valeurs par bloc
 * de 80 ms) à des gabarits tirés des enregistrements de l'utilisateur. Java pur : aucune dépendance Android
 * ni ONNX (l'embedding est fourni par un {@link Embedder}). Aucun audio n'est conservé, seulement des embeddings.
 */
public final class VoiceprintMatcher {
    public static final int BLOCK = 1280;
    public static final int EMBEDDING_SIZE = 96;
    /** Blocs ignorés après chaque (re)démarrage : les tampons du détecteur ne sont pas encore fiables. */
    public static final int IGNORED_BLOCKS = 10;
    /** Silence ajouté avant un clip (tampons à l'état stable) et après (le mot sort de la fenêtre). */
    static final int LEAD_PAD_BLOCKS = 12;
    static final int TAIL_PAD_BLOCKS = 3;
    static final int TEMPLATES_PER_CLIP = 3;
    static final float SPEECH_RELATIVE_RMS = 0.15f;
    static final double LOW_PERCENTILE = 0.20;
    static final double MARGIN_WEIGHT = 0.6;
    static final double QUALITY_GOOD = 0.08;
    static final double QUALITY_MEDIUM = 0.04;
    static final int MIN_WORD_CLIPS = 3;
    static final float SENSITIVITY_STEP = 0.02f;
    public static final int SENSITIVITY_MAX = 2;
    /**
     * Relâchement de l'étage 1 (l'étage 2 filtre les faux positifs) : défini ici pour que l'étiquette de séparation
     * suive le vrai seuil de l'étage 1 ; {@code WakeEngine.STAGE1_RELAX} en est l'alias (cette classe reste sans ONNX).
     */
    static final float STAGE1_RELAX = 0.03f;
    /** Décalage du dernier gabarit d'un clip (k = 0..2 blocs après la fin de la parole) : 160 ms. */
    static final int TEMPLATE_SHIFT_MS = (TEMPLATES_PER_CLIP - 1) * BLOCK * 1000 / 16000;
    /**
     * Parole minimale (du premier au dernier bloc parlé) d'une répétition de la formule « Hey &lt;nom&gt; » : 0,6 s.
     * Mesuré en synthèse (Hortense, reprise 1.26) : « Hey Jarvis » 640 à 1120 ms (3/10 à 640 ms), « Jarvis » seul 480 à
     * 880 ms ; 0,7 s aurait refusé 3 vraies formules sur 10, 0,6 s n'en refuse aucune et refuse 4 « Jarvis » seuls sur 10.
     * Les deux durées se chevauchent : ce plancher ne suffit pas seul, d'où {@link #heyMissing} sur la séance.
     */
    static final int MIN_PHRASE_SPEECH_MS = 600;
    /** Écart minimal entre la parole médiane de la formule et celle du nom seul (le « hey » ajoute ≈ 0,15 à 0,25 s). */
    static final int MIN_HEY_EXTRA_MS = 100;

    /** Forme apprise : le nom seul (toutes les empreintes d'avant la 1.26, et un fichier sans champ {@code form}). */
    public static final String FORM_NAME = "name";
    /** Forme apprise : la formule entière « Hey &lt;nom&gt; » (1.26) ; l'empreinte porte le « hey ». */
    public static final String FORM_HEY_NAME = "hey_name";
    /** Span de la forme « name » : une embedding, comme avant la 1.26. */
    static final int NAME_SPAN = 1;
    /** Spans essayés pendant une séance (calibration faite sur les clips en mémoire, embeddings seules). */
    static final int[] SWEEP_SPANS = {1, 4, 6, 8, 10, 12};
    /**
     * Durée qu'une empreinte « formule entière » doit couvrir, au moins : « Hey Jarvis » dure environ 0,8 à 1,2 s
     * (supposé, non mesuré sur la voix de l'utilisateur).
     */
    static final int MIN_PHRASE_COVER_MS = 1200;
    /*
     * Couverture d'une embedding, d'après les constantes de HotwordDetector (recopiées ici : cette classe reste sans
     * ONNX) : 76 trames mel (MEL_WINDOW), décalées de BLOCK / MEL_STEP = 1280 / 8 = 160 échantillons, fenêtre d'analyse
     * de 400 échantillons (MIN_MEL_SAMPLES) : (76 - 1) × 160 + 400 = 12 400 échantillons, soit 775 ms. Chaque embedding
     * de plus dans le gabarit ajoute un bloc (80 ms).
     */
    static final int MEL_WINDOW_FRAMES = 76;
    static final int MEL_FRAMES_PER_BLOCK = 8;
    static final int MEL_FRAME_SAMPLES = 400;
    static final int SAMPLE_RATE = 16000;

    /** Échantillons couverts par un gabarit de {@code span} embeddings. */
    static int coverSamples(int span) {
        int hop = BLOCK / MEL_FRAMES_PER_BLOCK;
        return (MEL_WINDOW_FRAMES - 1) * hop + MEL_FRAME_SAMPLES + (Math.max(1, span) - 1) * BLOCK;
    }

    /** Durée couverte (ms) par un gabarit de {@code span} embeddings : 775 ms pour 1, + 80 ms par embedding. */
    static int coverMs(int span) {
        return coverSamples(span) * 1000 / SAMPLE_RATE;
    }

    /** Vrai si ce span couvre la formule entière ({@link #MIN_PHRASE_COVER_MS}). */
    static boolean coversPhrase(int span) {
        return coverMs(span) >= MIN_PHRASE_COVER_MS;
    }

    /**
     * Règle de choix de l'empreinte enregistrée parmi les calibrations d'une séance (une par span) :
     * <ul>
     * <li>forme {@link #FORM_NAME} : celle de span {@link #NAME_SPAN} (comportement d'avant la 1.26), si sa qualité
     * n'est pas insuffisante ;</li>
     * <li>forme {@link #FORM_HEY_NAME} : seulement parmi les spans qui couvrent la formule ({@link #coversPhrase}) et
     * dont la qualité n'est pas insuffisante (marge ≥ {@link #QUALITY_MEDIUM}), celle de plus grande clé de choix
     * ({@link #choiceKey}) : {@code min(marge, séparation)} si des clips « nom seul » ont été mesurés, la marge
     * ({@code posLow − negMax}) sinon (règle du rapport APP, inchangée) ; à clé égale, le plus petit span.</li>
     * </ul>
     * Une séparation faible ne fait jamais échouer la séance : l'empreinte est rendue, marquée « faible ».
     * null si aucune ne convient : l'appelant refuse la séance et garde l'ancienne empreinte. Jamais une empreinte
     * « formule » qui ne couvre pas le « hey ».
     */
    public static Voiceprint choose(List<Voiceprint> candidates, String form) {
        Voiceprint best = null;
        boolean phrase = FORM_HEY_NAME.equals(form);
        for (Voiceprint print : candidates) {
            if (print == null || print.quality() == Quality.INSUFFICIENT) {
                continue;
            }
            if (phrase ? !coversPhrase(print.span) || !coversSpeech(print) : print.span != NAME_SPAN) {
                continue;
            }
            if (best == null || choiceKey(print) > choiceKey(best)
                    || (choiceKey(print) == choiceKey(best) && print.span < best.span)) {
                best = print;
            }
        }
        return best == null ? null : best.withForm(phrase ? FORM_HEY_NAME : FORM_NAME);
    }

    /**
     * Vrai si le gabarit le plus tardif d'un clip (décalé de {@link #TEMPLATE_SHIFT_MS}) couvre encore la parole médiane
     * des répétitions : {@code coverMs(span) − 160 ≥ speechMs}. Durée inconnue (0 : empreinte relue d'un fichier,
     * empreinte de banc) : vrai, comme avant.
     */
    static boolean coversSpeech(Voiceprint print) {
        return print.speechMs <= 0 || coverMs(print.span) - TEMPLATE_SHIFT_MS >= print.speechMs;
    }

    /**
     * Vrai si, en forme formule, au moins un span couvrant de qualité suffisante n'a été écarté QUE parce que ses
     * gabarits ne couvrent pas la parole médiane (formule dite trop lentement) : sert au message de refus.
     */
    static boolean phraseTooLong(List<Voiceprint> candidates) {
        boolean tooLong = false;
        for (Voiceprint print : candidates) {
            if (print == null || print.quality() == Quality.INSUFFICIENT || !coversPhrase(print.span)) {
                continue;
            }
            if (coversSpeech(print)) {
                return false;
            }
            tooLong = true;
        }
        return tooLong;
    }

    /** Durée (ms) de la parole d'un clip, du premier au dernier bloc parlé (RMS ≥ 15 % du maximum) ; 0 sans parole. */
    static int speechSpanMs(Clip clip) {
        int last = lastSpeechBlock(clip);
        if (last < 0) {
            return 0;
        }
        float max = 0;
        for (float v : clip.rms) {
            max = Math.max(max, v);
        }
        int first = last;
        for (int b = 0; b <= last; b++) {
            if (clip.rms[b] >= max * SPEECH_RELATIVE_RMS) {
                first = b;
                break;
            }
        }
        return (last - first + 1) * BLOCK * 1000 / SAMPLE_RATE;
    }

    /**
     * Vrai si, avec des clips « nom seul » mesurés, la formule ne dure pas au moins {@link #MIN_HEY_EXTRA_MS} de plus
     * que le nom seul (médianes) : le « hey » manque probablement, la séance est refusée. Sans clips « nom seul » :
     * faux (rien à comparer ; seul le plancher par répétition joue).
     */
    static boolean heyMissing(List<Clip> words, List<Clip> alone) {
        if (alone.isEmpty() || words.isEmpty()) {
            return false;
        }
        return medianSpeechMs(words) < medianSpeechMs(alone) + MIN_HEY_EXTRA_MS;
    }

    /**
     * Variante ROBUSTE de {@link #speechSpanMs} pour l'APPRENTISSAGE seulement (1.49) : référence = 3e bloc le plus fort
     * (comme {@link WordShare}), pas le maximum du clip, donc un pic d'appui bref ne fausse plus la durée.
     * {@link #speechSpanMs} et {@link #lastSpeechBlock} restent inchangés (les gabarits de l'empreinte en dépendent).
     */
    static int robustSpeechSpanMs(Clip clip) {
        return WordShare.robustSpanMs(clip);
    }

    /** Comme {@link #heyMissing}, mais avec les durées robustes : c'est celle que la séance d'apprentissage utilise. */
    static boolean heyMissingRobust(List<Clip> words, List<Clip> alone) {
        if (alone.isEmpty() || words.isEmpty()) {
            return false;
        }
        return robustMedianSpeechMs(words) < robustMedianSpeechMs(alone) + MIN_HEY_EXTRA_MS;
    }

    /** Médiane des durées robustes (ms) ; 0 si la liste est vide. */
    static int robustMedianSpeechMs(List<Clip> clips) {
        if (clips.isEmpty()) {
            return 0;
        }
        float[] values = new float[clips.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = robustSpeechSpanMs(clips.get(i));
        }
        return (int) Math.round(percentile(values, 0.5));
    }

    /** Durée médiane de parole des clips (ms) ; 0 si la liste est vide. */
    static int medianSpeechMs(List<Clip> clips) {
        if (clips.isEmpty()) {
            return 0;
        }
        float[] values = new float[clips.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = speechSpanMs(clips.get(i));
        }
        return (int) Math.round(percentile(values, 0.5));
    }

    /**
     * Clé de choix d'un span : {@code min(posLow − negMax, posLow − aloneMax)} quand des clips « nom seul » ont été
     * mesurés, sinon la marge seule (identique au choix de la 1.26 sans clips « nom seul »).
     */
    static float choiceKey(Voiceprint print) {
        return print.hasAlone() ? Math.min(print.margin(), print.separationValue()) : print.margin();
    }

    /**
     * Seuil enregistré : à {@link #MARGIN_WEIGHT} (60 %) du chemin entre le pire négatif et {@code posLow}. Le pire
     * négatif est {@code negMax} (parole ordinaire), remplacé par {@code aloneMax} (nom seul) seulement si celui-ci est
     * plus haut que {@code negMax} ET encore sous {@code posLow} : le seuil passe alors au-dessus de {@code aloneMax}
     * sans dépasser {@code posLow}. Si {@code aloneMax ≥ posLow} (le nom seul ressemble autant à la formule que les
     * vraies formules), on ne peut pas le dépasser sans refuser les vrais appels : seuil de la parole ordinaire
     * (séparation « faible »). {@code aloneMax} NaN (aucun clip « nom seul ») : même calcul, au bit près, que la 1.26.
     */
    static float thresholdFor(float posLow, float negMax, float aloneMax) {
        float ref = negMax;
        if (!Float.isNaN(aloneMax) && aloneMax > negMax && aloneMax < posLow) {
            ref = aloneMax;
        }
        return (float) (ref + MARGIN_WEIGHT * (posLow - ref));
    }

    /** Forme lue d'une valeur de fichier : {@link #FORM_HEY_NAME} seulement si c'est exactement elle, sinon « name ». */
    static String parseForm(String value) {
        return FORM_HEY_NAME.equals(value) ? FORM_HEY_NAME : FORM_NAME;
    }

    private VoiceprintMatcher() {
    }

    /** Source d'embeddings : un bloc de 1280 échantillons entre, une embedding sort. */
    public interface Embedder {
        float[] embed(short[] block) throws Exception;

        /** Remet les tampons à zéro (début d'un clip). */
        void reset() throws Exception;
    }

    /** Un enregistrement réduit à ses embeddings et à l'énergie RMS de chaque bloc. Pas d'audio. */
    public static final class Clip {
        final float[][] embeddings;
        final float[] rms;

        Clip(float[][] embeddings, float[] rms) {
            this.embeddings = embeddings;
            this.rms = rms;
        }

        public int blocks() {
            return embeddings.length;
        }
    }

    public enum Quality {
        GOOD("bonne"), MEDIUM("moyenne"), INSUFFICIENT("insuffisante");

        public final String label;

        Quality(String label) {
            this.label = label;
        }

        static Quality fromMargin(double margin) {
            if (margin >= QUALITY_GOOD) {
                return GOOD;
            }
            return margin >= QUALITY_MEDIUM ? MEDIUM : INSUFFICIENT;
        }
    }

    /**
     * Séparation de l'empreinte contre le nom dit seul ({@code posLow − aloneMax}), mêmes seuils que la qualité
     * (0,08 et 0,04). {@link #UNKNOWN} : aucun clip « nom seul » mesuré (ancienne page, forme « name », fichier d'avant).
     */
    public enum Separation {
        GOOD("bonne"), MEDIUM("moyenne"), WEAK("faible"), UNKNOWN("inconnue");

        public final String label;

        Separation(String label) {
            this.label = label;
        }

        static Separation fromValue(double separation) {
            if (Double.isNaN(separation)) {
                return UNKNOWN;
            }
            if (separation >= QUALITY_GOOD) {
                return GOOD;
            }
            return separation >= QUALITY_MEDIUM ? MEDIUM : WEAK;
        }

        /**
         * Étiquette tenant compte du vrai seuil de l'étage 1 : {@code stage1Margin} = seuil de l'étage 1 − aloneMax (voir
         * {@link Voiceprint#stage1AloneMargin}). 0 ou moins : les clips « nom seul » appris passent l'étage 1, donc
         * « faible » quelle que soit la séparation brute ; sinon l'étiquette de la séparation brute.
         */
        static Separation of(double separation, double stage1Margin) {
            if (Double.isNaN(separation)) {
                return UNKNOWN;
            }
            return !(stage1Margin > 0) ? WEAK : fromValue(separation);
        }

        /** Étiquette lue d'un fichier ; null si ce n'est pas une des quatre valeurs. */
        static Separation fromLabel(String label) {
            for (Separation s : values()) {
                if (s.label.equals(label)) {
                    return s;
                }
            }
            return null;
        }
    }

    // ---- clips

    /** Transforme un enregistrement en clip : silence avant et après, embeddings, RMS. L'audio n'est pas gardé. */
    public static Clip buildClip(short[] pcm, Embedder embedder) throws Exception {
        int dataBlocks = (pcm.length + BLOCK - 1) / BLOCK;
        int total = LEAD_PAD_BLOCKS + dataBlocks + TAIL_PAD_BLOCKS;
        float[][] embeddings = new float[total][];
        float[] rms = new float[total];
        embedder.reset();
        short[] block = new short[BLOCK];
        for (int b = 0; b < total; b++) {
            Arrays.fill(block, (short) 0);
            int from = (b - LEAD_PAD_BLOCKS) * BLOCK;
            if (from >= 0 && from < pcm.length) {
                System.arraycopy(pcm, from, block, 0, Math.min(BLOCK, pcm.length - from));
                rms[b] = rms(block);
            }
            embeddings[b] = embedder.embed(block).clone();
        }
        return new Clip(embeddings, rms);
    }

    static float rms(short[] block) {
        double sum = 0;
        for (short s : block) {
            sum += (double) s * s;
        }
        return (float) Math.sqrt(sum / block.length);
    }

    /** Dernier bloc de parole : dernier bloc dont le RMS atteint une part du maximum du clip, ou -1. */
    static int lastSpeechBlock(Clip clip) {
        float max = 0;
        for (float v : clip.rms) {
            max = Math.max(max, v);
        }
        if (max <= 0) {
            return -1;
        }
        for (int b = clip.rms.length - 1; b >= 0; b--) {
            if (clip.rms[b] >= max * SPEECH_RELATIVE_RMS) {
                return b;
            }
        }
        return -1;
    }

    // ---- gabarits et vecteurs

    /** Vecteur du bloc t : concaténation des {@code span} dernières embeddings, normalisée L2. */
    static float[] feature(float[][] embeddings, int t, int span) {
        float[] v = new float[span * EMBEDDING_SIZE];
        for (int k = 0; k < span; k++) {
            System.arraycopy(embeddings[t - span + 1 + k], 0, v, k * EMBEDDING_SIZE, EMBEDDING_SIZE);
        }
        return normalize(v);
    }

    static float[] normalize(float[] v) {
        double sum = 0;
        for (float x : v) {
            sum += (double) x * x;
        }
        float[] out = new float[v.length];
        if (sum <= 0) {
            return out;
        }
        float inv = (float) (1.0 / Math.sqrt(sum));
        for (int i = 0; i < v.length; i++) {
            out[i] = v[i] * inv;
        }
        return out;
    }

    static List<float[]> templatesOf(Clip clip, int span) {
        List<float[]> out = new ArrayList<>();
        int end = lastSpeechBlock(clip);
        if (end < 0) {
            return out;
        }
        for (int k = 0; k < TEMPLATES_PER_CLIP && end + k < clip.blocks(); k++) {
            if (end + k - span + 1 < 0) {
                continue; // gabarit plus long que l'audio qui précède : impossible (12 blocs de silence en tête)
            }
            out.add(feature(clip.embeddings, end + k, span));
        }
        return out;
    }

    static float dot(float[] a, float[] b) {
        float s = 0;
        for (int i = 0; i < a.length; i++) {
            s += a[i] * b[i];
        }
        return s;
    }

    // ---- empreinte

    /** Empreinte apprise : gabarits, seuil et chiffres d'étalonnage. Immuable. */
    public static final class Voiceprint {
        public final int span;
        final float[][] templates;
        public final float threshold;
        public final float posLow;
        public final float negMax;
        public final int clips;
        public final long createdMs;
        /** Scores « un de côté » des positifs (non sérialisés : diagnostic du banc d'essai). */
        public final float[] leaveOneOut;
        /** Forme apprise : {@link #FORM_NAME} (défaut, fichiers d'avant la 1.26) ou {@link #FORM_HEY_NAME}. */
        public final String form;
        /** Meilleur score des clips « nom seul » contre cette empreinte ; NaN si aucun n'a été mesuré. */
        public final float aloneMax;
        /** Nombre de clips « nom seul » mesurés (0 : séparation inconnue). */
        public final int aloneClips;
        /**
         * Durée médiane de parole des répétitions apprises (ms), pour le choix du span ; 0 si inconnue. Non sérialisée :
         * elle ne sert qu'au choix, pendant la séance.
         */
        public final int speechMs;

        Voiceprint(int span, float[][] templates, float threshold, float posLow, float negMax, int clips,
                   long createdMs, float[] leaveOneOut) {
            this(span, templates, threshold, posLow, negMax, clips, createdMs, leaveOneOut, FORM_NAME);
        }

        Voiceprint(int span, float[][] templates, float threshold, float posLow, float negMax, int clips,
                   long createdMs, float[] leaveOneOut, String form) {
            this(span, templates, threshold, posLow, negMax, clips, createdMs, leaveOneOut, form, Float.NaN, 0);
        }

        Voiceprint(int span, float[][] templates, float threshold, float posLow, float negMax, int clips,
                   long createdMs, float[] leaveOneOut, String form, float aloneMax, int aloneClips) {
            this(span, templates, threshold, posLow, negMax, clips, createdMs, leaveOneOut, form, aloneMax, aloneClips,
                    0);
        }

        Voiceprint(int span, float[][] templates, float threshold, float posLow, float negMax, int clips,
                   long createdMs, float[] leaveOneOut, String form, float aloneMax, int aloneClips, int speechMs) {
            this.span = span;
            this.templates = templates;
            this.threshold = threshold;
            this.posLow = posLow;
            this.negMax = negMax;
            this.clips = clips;
            this.createdMs = createdMs;
            this.leaveOneOut = leaveOneOut;
            this.form = parseForm(form);
            boolean known = aloneClips > 0 && !Float.isNaN(aloneMax) && !Float.isInfinite(aloneMax);
            this.aloneMax = known ? aloneMax : Float.NaN;
            this.aloneClips = known ? aloneClips : 0;
            this.speechMs = Math.max(0, speechMs);
        }

        /** Copie avec cette forme (les gabarits sont partagés : ils ne sont jamais modifiés). */
        public Voiceprint withForm(String newForm) {
            return new Voiceprint(span, templates, threshold, posLow, negMax, clips, createdMs, leaveOneOut, newForm,
                    aloneMax, aloneClips, speechMs);
        }

        public boolean isPhrase() {
            return FORM_HEY_NAME.equals(form);
        }

        /** Vrai si des clips « nom seul » ont été mesurés pour cette empreinte. */
        public boolean hasAlone() {
            return aloneClips > 0;
        }

        /** {@code posLow − aloneMax} ; NaN si inconnue. */
        public float separationValue() {
            return hasAlone() ? posLow - aloneMax : Float.NaN;
        }

        /** Séparation au curseur de sensibilité 0 (étiquette écrite dans le fichier et rendue à la fin de séance). */
        public Separation separation() {
            return separation(0);
        }

        /**
         * Séparation au curseur de sensibilité donné : « faible » dès que le seuil réel de l'étage 1
         * ({@link #stage1AloneMargin}) n'est plus au-dessus du meilleur score des clips « nom seul ».
         */
        public Separation separation(int sensitivity) {
            return Separation.of(separationValue(), stage1AloneMargin(sensitivity));
        }

        /**
         * Seuil de l'étage 1 moins {@code aloneMax} : {@code effectiveThreshold(max(0, cran)) − STAGE1_RELAX − aloneMax},
         * soit {@code 0,6 × séparation − 0,03 − 0,02 × cran} quand le seuil part de aloneMax. Un cran négatif (moins
         * sensible) ne compte pas : l'étiquette ne s'améliore jamais par le curseur (choix prudent). Le plancher et le
         * relèvement de WakeEngine ne peuvent que monter le seuil : ignorés ici (prudent aussi). NaN si inconnue.
         */
        public float stage1AloneMargin(int sensitivity) {
            if (!hasAlone()) {
                return Float.NaN;
            }
            return effectiveThreshold(Math.max(0, sensitivity)) - STAGE1_RELAX - aloneMax;
        }

        /** Durée couverte par un gabarit (ms). */
        public int coverMs() {
            return VoiceprintMatcher.coverMs(span);
        }

        public float margin() {
            return posLow - negMax;
        }

        public Quality quality() {
            return Quality.fromMargin(margin());
        }

        public int templateCount() {
            return templates.length;
        }

        /** Seuil effectif : sensibilité de -2 (moins sensible) à +2 (plus sensible), 0,02 par cran. */
        public float effectiveThreshold(int sensitivity) {
            int level = Math.max(-SENSITIVITY_MAX, Math.min(SENSITIVITY_MAX, sensitivity));
            return threshold - level * SENSITIVITY_STEP;
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder(templates.length * span * EMBEDDING_SIZE * 12 + 200);
            sb.append("{\"version\":1,\"form\":\"").append(form).append("\",\"span\":").append(span)
                    .append(",\"threshold\":").append(threshold)
                    .append(",\"posLow\":").append(posLow)
                    .append(",\"negMax\":").append(negMax)
                    .append(",\"clips\":").append(clips)
                    .append(",\"createdMs\":").append(createdMs)
                    .append(",\"separation\":\"").append(separation().label).append('"');
            if (hasAlone()) {
                sb.append(",\"aloneMax\":").append(aloneMax).append(",\"aloneClips\":").append(aloneClips);
            }
            sb.append(",\"templates\":[");
            for (int i = 0; i < templates.length; i++) {
                sb.append(i == 0 ? "[" : ",[");
                for (int j = 0; j < templates[i].length; j++) {
                    sb.append(j == 0 ? "" : ",").append(templates[i][j]);
                }
                sb.append(']');
            }
            return sb.append("]}").toString();
        }

        public static Voiceprint fromJson(String json) {
            try {
                int span = (int) number(json, "span");
                float[][] templates = parseTemplates(json, span * EMBEDDING_SIZE);
                if (templates.length == 0 || span < 1) {
                    throw new IllegalArgumentException("aucun gabarit");
                }
                // Séparation : gardée seulement si l'étiquette est une des quatre valeurs ET si aloneMax et aloneClips
                // sont présents ; sinon (fichier d'avant, champ abîmé) : « inconnue ».
                Separation label = Separation.fromLabel(text(json, "separation"));
                boolean alone = label != null && label != Separation.UNKNOWN && json.contains("\"aloneMax\":")
                        && json.contains("\"aloneClips\":");
                return new Voiceprint(span, templates, (float) number(json, "threshold"),
                        (float) number(json, "posLow"), (float) number(json, "negMax"),
                        (int) number(json, "clips"), (long) number(json, "createdMs"), new float[0],
                        text(json, "form"), alone ? (float) number(json, "aloneMax") : Float.NaN,
                        alone ? (int) number(json, "aloneClips") : 0);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Empreinte illisible.", e);
            }
        }

        /** Valeur d'un champ texte simple ({@code "clé":"valeur"}) ; null s'il est absent (fichier d'avant la 1.26). */
        private static String text(String json, String key) {
            String marker = "\"" + key + "\":\"";
            int at = json.indexOf(marker);
            if (at < 0) {
                return null;
            }
            int start = at + marker.length();
            int end = json.indexOf('"', start);
            return end < 0 ? null : json.substring(start, end);
        }

        private static double number(String json, String key) {
            int at = json.indexOf("\"" + key + "\":");
            if (at < 0) {
                throw new IllegalArgumentException("champ absent : " + key);
            }
            int start = at + key.length() + 3;
            int end = start;
            while (end < json.length() && "+-0123456789.eE".indexOf(json.charAt(end)) >= 0) {
                end++;
            }
            return Double.parseDouble(json.substring(start, end));
        }

        private static float[][] parseTemplates(String json, int size) {
            int at = json.indexOf("\"templates\":[");
            if (at < 0) {
                throw new IllegalArgumentException("champ absent : templates");
            }
            List<float[]> rows = new ArrayList<>();
            int pos = json.indexOf('[', at + "\"templates\":".length()) + 1;
            while (true) {
                int open = json.indexOf('[', pos);
                int close = json.indexOf(']', pos);
                if (open < 0 || (close >= 0 && close < open)) {
                    break;
                }
                String[] parts = json.substring(open + 1, json.indexOf(']', open)).split(",");
                if (parts.length != size) {
                    throw new IllegalArgumentException("gabarit de taille inattendue");
                }
                float[] row = new float[size];
                for (int i = 0; i < size; i++) {
                    row[i] = Float.parseFloat(parts[i].trim());
                }
                rows.add(row);
                pos = json.indexOf(']', open) + 1;
            }
            return rows.toArray(new float[0][]);
        }
    }

    // ---- étalonnage

    /**
     * Apprend l'empreinte. {@code words} : clips « Jarvis » ; {@code speech} : parole normale hors mot d'éveil.
     * La qualité se lit sur le résultat ; l'appelant refuse l'apprentissage si elle est insuffisante.
     */
    public static Voiceprint calibrate(List<Clip> words, List<Clip> speech, int span, long nowMs) {
        return calibrate(words, speech, new ArrayList<Clip>(), span, nowMs);
    }

    /**
     * Comme {@link #calibrate(List, List, int, long)}, avec en plus des clips « nom seul » ({@code alone}, négatifs) :
     * {@code aloneMax} = meilleur score de ces clips contre les gabarits de ce span (mêmes fenêtres glissantes que pour
     * la parole), et seuil par {@link #thresholdFor}. {@code alone} vide : résultat identique à la 1.26.
     */
    public static Voiceprint calibrate(List<Clip> words, List<Clip> speech, List<Clip> alone, int span, long nowMs) {
        if (words.size() < MIN_WORD_CLIPS) {
            throw new IllegalArgumentException("Il faut au moins " + MIN_WORD_CLIPS + " enregistrements du mot.");
        }
        if (speech.isEmpty()) {
            throw new IllegalArgumentException("Il faut un enregistrement de parole normale.");
        }
        float[] loo = leaveOneOutScores(words, span);
        float[][] all = allTemplates(words, -1, span);
        float negMax = 0;
        for (Clip clip : speech) {
            negMax = Math.max(negMax, maxScore(clip, all, span));
        }
        float posLow = (float) percentile(loo, LOW_PERCENTILE);
        float aloneMax = Float.NaN;
        for (Clip clip : alone) {
            float s = maxScore(clip, all, span);
            aloneMax = Float.isNaN(aloneMax) ? s : Math.max(aloneMax, s);
        }
        float threshold = thresholdFor(posLow, negMax, aloneMax);
        return new Voiceprint(span, all, threshold, posLow, negMax, words.size(), nowMs, loo, FORM_NAME, aloneMax,
                alone.size(), robustMedianSpeechMs(words));
    }

    private static float[] leaveOneOutScores(List<Clip> words, int span) {
        float[] scores = new float[words.size()];
        for (int i = 0; i < scores.length; i++) {
            float[][] others = allTemplates(words, i, span);
            scores[i] = others.length == 0 ? 0f : maxScore(words.get(i), others, span);
        }
        return scores;
    }

    private static float[][] allTemplates(List<Clip> words, int skip, int span) {
        List<float[]> out = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            if (i != skip) {
                out.addAll(templatesOf(words.get(i), span));
            }
        }
        return out.toArray(new float[0][]);
    }

    /** Score lissé maximal sur toute la durée d'un clip. */
    public static float maxScore(Clip clip, float[][] templates, int span) {
        Stream stream = new Stream(templates, span);
        float max = 0;
        for (float[] embedding : clip.embeddings) {
            max = Math.max(max, stream.push(embedding));
        }
        return max;
    }

    public static float maxScore(Clip clip, Voiceprint print) {
        return maxScore(clip, print.templates, print.span);
    }

    static double percentile(float[] values, double p) {
        float[] sorted = values.clone();
        Arrays.sort(sorted);
        double pos = p * (sorted.length - 1);
        int lo = (int) Math.floor(pos);
        int hi = Math.min(sorted.length - 1, lo + 1);
        return sorted[lo] + (pos - lo) * (sorted[hi] - sorted[lo]);
    }

    // ---- flux

    /** Score en continu : une embedding par bloc de 80 ms, score lissé sur deux blocs. Non thread-safe. */
    public static final class Stream {
        private final float[][] templates;
        private final int span;
        private final float[][] history;
        private int blocks;
        private float previous;

        public Stream(Voiceprint print) {
            this(print.templates, print.span);
        }

        Stream(float[][] templates, int span) {
            this.templates = templates;
            this.span = span;
            this.history = new float[span][];
        }

        public void reset() {
            blocks = 0;
            previous = 0;
            Arrays.fill(history, null);
        }

        /** Renvoie le score lissé (0 pendant les premiers blocs). */
        public float push(float[] embedding) {
            System.arraycopy(history, 1, history, 0, span - 1);
            history[span - 1] = embedding;
            blocks++;
            if (blocks < IGNORED_BLOCKS || blocks < span) {
                return 0f;
            }
            float current = bestCosine(currentFeature());
            float smoothed = blocks == IGNORED_BLOCKS ? current : (current + previous) / 2f;
            previous = current;
            return smoothed;
        }

        private float[] currentFeature() {
            float[] v = new float[span * EMBEDDING_SIZE];
            for (int k = 0; k < span; k++) {
                System.arraycopy(history[k], 0, v, k * EMBEDDING_SIZE, EMBEDDING_SIZE);
            }
            return normalize(v);
        }

        private float bestCosine(float[] feature) {
            float best = -1f;
            for (float[] template : templates) {
                best = Math.max(best, dot(feature, template));
            }
            return best;
        }
    }

    /** Nombres et étiquettes seulement ; la partie « nom seul » n'apparaît que si des clips « nom seul » ont été mesurés. */
    public static String describe(Voiceprint print) {
        String base = String.format(Locale.ROOT, "seuil %.3f, posBas %.3f, negMax %.3f, marge %.3f (%s)",
                print.threshold, print.posLow, print.negMax, print.margin(), print.quality().label);
        if (!print.hasAlone()) {
            return base;
        }
        return base + String.format(Locale.ROOT,
                ", nomSeulMax %.3f sur %d, séparation %.3f (%s), clé %.3f, marge étage 1 sur le nom seul %.3f",
                print.aloneMax, print.aloneClips, print.separationValue(), print.separation().label, choiceKey(print),
                print.stage1AloneMargin(0));
    }

    /** Ligne de journal d'un span du balayage : nombres et étiquettes seulement. */
    public static String describeSpan(Voiceprint print) {
        String speech = print.speechMs <= 0 ? "" : String.format(Locale.ROOT, ", parole médiane %d ms%s",
                print.speechMs, coversSpeech(print) ? "" : ", gabarit trop court pour la parole");
        return String.format(Locale.ROOT, "span %d (couvre %d ms%s) : %s%s", print.span, coverMs(print.span),
                coversPhrase(print.span) ? ", formule couverte" : "", describe(print), speech);
    }
}
