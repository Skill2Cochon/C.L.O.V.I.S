package app.clovis.pocket;

import java.util.List;
import java.util.Locale;

/**
 * Partie « étage 2 » de la ligne de journal {@code diag2} (1.26), pure : règle appliquée, les 3 premiers mots en classe
 * / confiance / début / fin, niveaux de calme, et le résultat de CHAQUE condition de la règle (sans s'arrêter à la
 * première qui échoue). Jamais un mot entendu : classes et nombres seulement. N'influe sur aucune décision.
 */
final class WakeDiag {
    static final String RULE_NAME = "nom";
    static final String RULE_HEY = "hey";
    static final String RULE_PHRASE = "formule";
    private static final int SHOWN_WORDS = 3;

    private WakeDiag() {
    }

    /** Mode hey, règle de la 1.25 ({@link WakeDecision#judgeHey}) : drapeaux H J C S Q, calme avant le 1er mot. */
    static String hey(List<WakeDecision.Word> words, short[] audio, WakeName name) {
        WakeName target = name == null ? WakeName.DEFAULT : name;
        List<WakeDecision.Word> heard = WakeDecision.heardWords(words);
        boolean h = !heard.isEmpty() && WakeDecision.isHeyWord(heard.get(0).text);
        int size = target.words.size();
        boolean j = heard.size() >= 1 + size;
        for (int k = 0; k < size && j; k++) {
            j = target.words.get(k).equals(heard.get(1 + k).text);
        }
        double conf = WakeDecision.wakeConfidenceOf(words, target);
        boolean c = WakeDecision.accepts(conf);
        boolean s = !heard.isEmpty() && heard.get(0).start >= WakeDecision.HEY_MIN_START_S;
        double[] lead = null;
        if (!heard.isEmpty()) {
            double end = j ? heard.get(size).end : heard.get(0).end;
            lead = WakeDecision.leadLevels(audio, heard.get(0).start, end);
        }
        boolean q = lead != null && lead[0] < lead[1];
        String tests = "H" + bit(h) + " J" + bit(j) + " C" + bit(c) + " S" + bit(s) + " Q" + bit(q);
        return line(RULE_HEY, heard, target, audio, lead, Double.NaN, tests);
    }

    /** Mode hey, empreinte « formule entière » ({@link PhraseRule}) : drapeaux a b c d e f, puis hey= (1.51). */
    static String phrase(List<WakeDecision.Word> words, short[] audio, WakeName name) {
        WakeName target = name == null ? WakeName.DEFAULT : name;
        return phrase(words, audio, name, PhraseRule.evaluate(words, audio, target));
    }

    /** 1.43 : comme {@link #phrase(List, short[], WakeName)} sur un rapport déjà calculé (une seule évaluation). */
    static String phrase(List<WakeDecision.Word> words, short[] audio, WakeName name, PhraseRule.Report report) {
        WakeName target = name == null ? WakeName.DEFAULT : name;
        String line = line(RULE_PHRASE, WakeDecision.heardWords(words), target, audio, report.lead, report.callStart,
                report.flags());
        // 1.51 : un champ hey= à chaque nom en 1er mot (nombres seulement) ; 1.55 : seuil= = seuil de confiance du nom
        // appliqué, en centièmes (80 ou 85)
        String cue = report.cue == null ? line : line + " " + HeyCue.field(report.cue, report.heyHeard);
        return cue + " seuil=" + Math.round(report.nameThreshold * 100);
    }

    /** Mode nom (1.14) : mots sans dates, drapeau C (confiance du nom ≥ 0,70). */
    static String name(List<String> texts, List<Double> confidences, WakeName name) {
        WakeName target = name == null ? WakeName.DEFAULT : name;
        StringBuilder out = new StringBuilder("règle=").append(RULE_NAME).append(" n=").append(texts.size());
        for (int i = 0; i < SHOWN_WORDS; i++) {
            out.append(" m").append(i + 1).append('=');
            if (i < texts.size() && i < confidences.size()) {
                out.append(PhraseRule.classOf(clean(texts.get(i)), target)).append('|')
                        .append(String.format(Locale.ROOT, "%.3f", confidences.get(i)));
            } else {
                out.append('-');
            }
        }
        double conf = WakeDecision.wakeConfidence(texts, confidences, target);
        return out.append(" tests=C").append(bit(WakeDecision.accepts(conf))).toString();
    }

    private static String line(String rule, List<WakeDecision.Word> heard, WakeName name, short[] audio, double[] lead,
                               double callStart, String tests) {
        StringBuilder out = new StringBuilder("règle=").append(rule).append(" n=").append(heard.size());
        for (int i = 0; i < SHOWN_WORDS; i++) {
            out.append(" m").append(i + 1).append('=');
            if (i < heard.size()) {
                WakeDecision.Word w = heard.get(i);
                out.append(PhraseRule.classOf(w.text, name)).append('|')
                        .append(String.format(Locale.ROOT, "%.3f|%.2f-%.2f", w.conf, w.start, w.end));
            } else {
                out.append('-');
            }
        }
        out.append(" calme=");
        if (lead == null) {
            out.append('-');
        } else {
            out.append(String.format(Locale.ROOT, "%.0f/%.0f", lead[0], lead[1]));
        }
        if (!Double.isNaN(callStart)) {
            out.append(String.format(Locale.ROOT, "@%.2f", callStart));
        }
        out.append(String.format(Locale.ROOT, " plancher=%.0f", audio == null ? 0.0 : WakeDecision.floorRms(audio)));
        return out.append(" tests=").append(tests).toString();
    }

    /**
     * Ligne {@code diag2} telle qu'elle part au journal : un passage refusé (le cas de la conversation ordinaire) ne
     * garde que les classes « hey / clovis (ou nom) / leurre / inconnu », sans le numéro du leurre (qui désigne un seul
     * mot d'une liste fixe et publique) ; un passage accepté garde le numéro, utile au réglage.
     */
    static String forLog(String diag, boolean accepted) {
        if (diag == null) {
            return "";
        }
        return accepted ? diag : diag.replaceAll("leurre n° \\d+", "leurre");
    }

    private static String clean(String text) {
        return text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
    }

    private static int bit(boolean value) {
        return value ? 1 : 0;
    }
}
