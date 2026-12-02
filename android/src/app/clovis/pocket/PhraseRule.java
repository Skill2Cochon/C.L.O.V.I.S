package app.clovis.pocket;

import java.util.List;
import java.util.Locale;

/**
 * Étage 2 du mode « hey » quand l'empreinte a appris la formule entière ({@code form = hey_name}, 1.26), partie pure
 * (aucune dépendance Android ni Vosk). Mesure réelle du 15/11 : sur 10 vrais « Hey Jarvis » de l'utilisateur, le petit modèle
 * français de Vosk n'a jamais rendu le « hey » (7 fois « jarvis » en premier mot, 2 fois « elle », 1 fois rien). Cette
 * règle ne cherche donc plus le MOT « hey » : elle juge la FORME ACOUSTIQUE de l'appel, et c'est l'empreinte (étage 1)
 * qui porte le « hey ».
 * <ol>
 * <li>(a) au moins un mot reconnu ;</li>
 * <li>(b) le nom est le 1er mot, ou le 2e précédé d'UN seul mot d'appel (hey, leurre ou [unk], jamais un mot du nom),
 * court (≤ {@link #MAX_CALL_S}) et collé au nom (écart ≤ {@link #MAX_GAP_S}) ;</li>
 * <li>(c) confiance du nom ≥ {@link #MIN_NAME_CONFIDENCE} ;</li>
 * <li>(d) calme avant l'appel, même mesure que le mode hey ({@link WakeDecision#leadLevels}) : {@link
 * WakeDecision#LEAD_S} calmes finissant au début du mot d'appel ; nom en 1er mot : finissant au plus
 * {@link #MAX_UNHEARD_S} avant le début du nom (le « hey » non reconnu est ce son collé avant le nom, qui n'est PAS
 * calme) ;</li>
 * <li>(e) début de l'appel au moins {@link WakeDecision#HEY_MIN_START_S} après le début de la fenêtre ;</li>
 * <li>(f) 1.51, « hey » entendu ({@link HeyCue}), seulement quand le nom est le 1er mot rendu par Vosk : un son voisé
 * collé avant le nom, ou durée voisée d'un « hey » avalé dans l'horodatage du nom. Un mot d'appel avant le nom : f = 1
 * sans mesure.</li>
 * </ol>
 * Chaque condition est évaluée sans s'arrêter à la première qui échoue (journal {@code diag2}) ; la raison rendue ne
 * cite jamais un mot, seulement des classes et des nombres.
 * <p>
 * Ce que cette règle laisse passer et que {@link WakeDecision#judgeHey} refusait : « Et Jarvis » / « Elle Jarvis »
 * d'une traite après un silence, et tout mot court collé devant le nom. Depuis la 1.51 le nom dit SEUL après une pause
 * est refusé (condition f).
 */
final class PhraseRule {
    /** Confiance minimale du nom (plus haute que les 0,70 de l'ancienne règle, qui ne changent pas). */
    static final double MIN_NAME_CONFIDENCE = 0.85;
    /** 1.55 : seuil du nom premier mot quand un son voisé le précède réellement (règle (i) de {@link HeyCue}). */
    static final double MIN_NAME_CONFIDENCE_LEAD = 0.80;
    /** Durée maximale du mot d'appel reconnu devant le nom. */
    static final double MAX_CALL_S = 0.45;
    /** Écart maximal entre la fin du mot d'appel et le début du nom. */
    static final double MAX_GAP_S = 0.15;
    /** Nom en 1er mot : son non reconnu toléré juste avant le nom (le « hey » avalé). */
    static final double MAX_UNHEARD_S = 0.45;
    /** Pas de recherche de la fin du calme, nom en 1er mot. */
    static final double SEARCH_STEP_S = 0.01;

    private PhraseRule() {
    }

    /** Résultat complet, immuable : chaque condition, et les nombres pour le journal. */
    static final class Report {
        final boolean heard;
        final boolean placed;
        final boolean confident;
        final boolean quiet;
        final boolean late;
        /** 1.51 (f) : « hey » entendu ; vrai sans mesure quand un mot d'appel précède le nom. */
        final boolean heyHeard;
        /** 1.51 : mesure du « hey » ; null quand un mot d'appel précède le nom (rien n'est mesuré). */
        final HeyCue.Measure cue;
        /** Indice du nom parmi les mots entendus ; -1 s'il n'y est pas. */
        final int nameIndex;
        final double nameConf;
        final double nameStart;
        /** Début de l'appel : début du mot d'appel, ou fin du calme trouvé (nom en 1er mot) ; NaN sans nom. */
        final double callStart;
        /** {bruit avant, limite de calme} au point retenu ; null si non mesurable. */
        final double[] lead;
        final String reason;
        /** 1.55 : seuil de confiance du nom réellement appliqué (0,80 ou 0,85). */
        final double nameThreshold;

        Report(boolean heard, boolean placed, boolean confident, boolean quiet, boolean late, int nameIndex,
               double nameConf, double nameStart, double callStart, double[] lead, String reason) {
            this(heard, placed, confident, quiet, late, true, null, nameIndex, nameConf, nameStart, callStart, lead,
                    reason);
        }

        Report(boolean heard, boolean placed, boolean confident, boolean quiet, boolean late, boolean heyHeard,
               HeyCue.Measure cue, int nameIndex, double nameConf, double nameStart, double callStart, double[] lead,
               String reason) {
            this(heard, placed, confident, quiet, late, heyHeard, cue, nameIndex, nameConf, nameStart, callStart, lead,
                    reason, MIN_NAME_CONFIDENCE);
        }

        Report(boolean heard, boolean placed, boolean confident, boolean quiet, boolean late, boolean heyHeard,
               HeyCue.Measure cue, int nameIndex, double nameConf, double nameStart, double callStart, double[] lead,
               String reason, double nameThreshold) {
            this.nameThreshold = nameThreshold;
            this.heyHeard = heyHeard;
            this.cue = cue;
            this.heard = heard;
            this.placed = placed;
            this.confident = confident;
            this.quiet = quiet;
            this.late = late;
            this.nameIndex = nameIndex;
            this.nameConf = nameConf;
            this.nameStart = nameStart;
            this.callStart = callStart;
            this.lead = lead == null ? null : lead.clone();
            this.reason = reason;
        }

        boolean accepted() {
            return heard && placed && confident && quiet && late && heyHeard;
        }

        /** Refus dont la SEULE cause est le « hey » absent (a à e remplies, f non). */
        boolean heyOnlyRefusal() {
            return heard && placed && confident && quiet && late && !heyHeard;
        }

        /** Drapeaux du journal : a b c d e f, 1 = condition remplie. */
        String flags() {
            return "a" + bit(heard) + " b" + bit(placed) + " c" + bit(confident) + " d" + bit(quiet) + " e" + bit(late)
                    + " f" + bit(heyHeard);
        }

        private static int bit(boolean value) {
            return value ? 1 : 0;
        }
    }

    static WakeDecision.HeyVerdict judge(List<WakeDecision.Word> words, short[] audio, WakeName name) {
        Report report = evaluate(words, audio, name);
        return new WakeDecision.HeyVerdict(report.accepted(), report.reason);
    }

    static boolean accepts(List<WakeDecision.Word> words, short[] audio, WakeName name) {
        return evaluate(words, audio, name).accepted();
    }

    /** Évalue toutes les conditions (voir l'en-tête) ; {@code name} null = « Jarvis ». */
    static Report evaluate(List<WakeDecision.Word> words, short[] audio, WakeName name) {
        WakeName target = name == null ? WakeName.DEFAULT : name;
        List<WakeDecision.Word> heard = WakeDecision.heardWords(words);
        if (heard.isEmpty()) {
            return new Report(false, false, false, false, false, -1, 0.0, Double.NaN, Double.NaN, null,
                    "formule : rien");
        }
        int index = nameIndex(heard, target);
        if (index < 0) {
            return new Report(true, false, false, false, false, -1, 0.0, Double.NaN, Double.NaN, null,
                    "formule : pas de nom (1er mot = " + classOf(heard.get(0).text, target) + ")");
        }
        int size = target.words.size();
        WakeDecision.Word first = heard.get(index);
        double nameEnd = heard.get(index + size - 1).end;
        double conf = nameConfidence(heard, index, size);
        WakeDecision.Word call = index >= 1 ? heard.get(index - 1) : null;
        String placement = placement(heard, index, target);
        double callStart;
        double[] lead;
        boolean quiet;
        if (call != null) {
            callStart = call.start;
            lead = WakeDecision.leadLevels(audio, call.start, nameEnd);
            quiet = lead != null && lead[0] < lead[1];
        } else {
            double[] found = searchQuiet(audio, first.start, nameEnd);
            quiet = found != null && found[3] > 0;
            callStart = found == null ? first.start : found[0];
            lead = found == null ? null : new double[] {found[1], found[2]};
        }
        boolean late = callStart >= WakeDecision.HEY_MIN_START_S;
        boolean placed = placement == null;
        // 1.51 (f) : seulement quand le nom est le 1er mot ; un mot d'appel avant lui : f = 1, rien ne change.
        HeyCue.Measure cue = call == null ? HeyCue.measure(audio, first.start, nameEnd,
                audio == null ? 0.0 : WakeDecision.floorRms(audio)) : null;
        boolean heyHeard = call != null || HeyCue.heyHeard(cue, target);
        // 1.55 : seuil abaissé seulement quand un son voisé précède réellement le nom (règle (i)) ; sinon 0,85.
        double threshold = call == null && HeyCue.heyBeforeName(cue) ? MIN_NAME_CONFIDENCE_LEAD : MIN_NAME_CONFIDENCE;
        boolean confident = conf >= threshold;
        String reason = reason(placement, confident, conf, threshold, quiet, lead, late, callStart, call, target,
                heyHeard, cue);
        return new Report(true, placed, confident, quiet, late, heyHeard, cue, index, conf, first.start, callStart, lead,
                reason, threshold);
    }

    /** Premier indice où commence la suite des mots du nom ; -1 si absente. */
    private static int nameIndex(List<WakeDecision.Word> heard, WakeName name) {
        int size = name.words.size();
        for (int i = 0; i + size <= heard.size(); i++) {
            boolean match = true;
            for (int k = 0; k < size && match; k++) {
                match = name.words.get(k).equals(heard.get(i + k).text);
            }
            if (match) {
                return i;
            }
        }
        return -1;
    }

    /** Plus petite confiance des mots du nom (NaN vaut 0). */
    private static double nameConfidence(List<WakeDecision.Word> heard, int index, int size) {
        double conf = Double.MAX_VALUE;
        for (int k = index; k < index + size; k++) {
            double c = heard.get(k).conf;
            conf = Math.min(conf, Double.isNaN(c) ? 0.0 : c);
        }
        return conf;
    }

    /** null si la place du nom convient (condition b), sinon la raison (classes et nombres). */
    private static String placement(List<WakeDecision.Word> heard, int index, WakeName name) {
        if (index == 0) {
            return null;
        }
        if (index >= 2) {
            return "formule : " + index + " mots avant le nom";
        }
        WakeDecision.Word call = heard.get(0);
        if (name.isNameWord(call.text) || WakeDecision.WAKE_WORD.equals(call.text)) {
            return "formule : mot d'appel = nom";
        }
        double length = call.end - call.start;
        if (!(length <= MAX_CALL_S)) {
            return String.format(Locale.ROOT, "formule : mot d'appel long %.2f s (max %.2f)", length, MAX_CALL_S);
        }
        double gap = heard.get(1).start - call.end;
        if (!(gap <= MAX_GAP_S)) {
            return String.format(Locale.ROOT, "formule : écart %.2f s (max %.2f)", gap, MAX_GAP_S);
        }
        return null;
    }

    /**
     * Nom en 1er mot : cherche, du début du nom jusqu'à {@link #MAX_UNHEARD_S} avant, le premier point précédé de
     * {@link WakeDecision#LEAD_S} calmes. Rend {point, bruit, limite, 1 si calme} : le point calme le plus proche du nom,
     * ou sinon le point le moins bruyant (pour le journal) ; null si rien n'est mesurable.
     */
    private static double[] searchQuiet(short[] audio, double nameStart, double nameEnd) {
        if (Double.isNaN(nameStart)) {
            return null;
        }
        double[] best = null;
        int steps = (int) Math.round(MAX_UNHEARD_S / SEARCH_STEP_S);
        for (int k = 0; k <= steps; k++) {
            double point = nameStart - k * SEARCH_STEP_S;
            double[] lead = WakeDecision.leadLevels(audio, point, nameEnd);
            if (lead == null) {
                continue;
            }
            if (lead[0] < lead[1]) {
                return new double[] {point, lead[0], lead[1], 1};
            }
            if (best == null || ratio(lead) < ratio(new double[] {best[1], best[2]})) {
                best = new double[] {point, lead[0], lead[1], 0};
            }
        }
        return best;
    }

    private static double ratio(double[] lead) {
        return lead[1] <= 0 ? Double.MAX_VALUE : lead[0] / lead[1];
    }

    private static String reason(String placement, boolean confident, double conf, double threshold, boolean quiet,
                                 double[] lead,
                                 boolean late, double callStart, WakeDecision.Word call, WakeName name,
                                 boolean heyHeard, HeyCue.Measure cue) {
        String levels = lead == null ? "audio trop court"
                : String.format(Locale.ROOT, "bruit avant %.0f, limite %.0f", lead[0], lead[1]);
        String shape = call == null ? "nom seul" : "appel " + classOf(call.text, name);
        if (placement != null) {
            return placement;
        }
        if (!confident) {
            return String.format(Locale.ROOT, "formule : confiance nom %.3f (min %.2f)", conf, threshold);
        }
        if (!quiet) {
            return String.format(Locale.ROOT, "formule : bruit avant l'appel (%s, %s)", shape, levels);
        }
        if (!late) {
            return String.format(Locale.ROOT, "formule : début %.2f s (min %.2f)", callStart,
                    WakeDecision.HEY_MIN_START_S);
        }
        if (!heyHeard) {
            return String.format(Locale.ROOT, "formule : pas de hey (av %d ms, dur %d ms, lim %d)",
                    cue == null ? -1 : cue.leadMs, cue == null ? -1 : cue.spanMs, HeyCue.SWALLOWED_MIN_SPAN_MS);
        }
        return String.format(Locale.ROOT, "formule : accepté (%s, début %.2f s, %s, nom %.3f)", shape, callStart,
                levels, conf);
    }

    /** Classe d'un mot pour le journal, jamais le mot : « hey », « jarvis » / « nom », « leurre n° K », « inconnu ». */
    static String classOf(String word, WakeName name) {
        if (WakeDecision.isHeyWord(word)) {
            return "hey";
        }
        return WakeDecision.custom(name) ? WakeDecision.customClass(word, name) : WakeDecision.wordClass(word);
    }
}
